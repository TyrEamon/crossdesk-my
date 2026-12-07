package cn.crossdesk.mobile;

import android.content.Context;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.Locale;

/**
 * Borderless performance readout for the black letterbox. The text stays on the margin, so it
 * never covers the remote picture, and the row set degrades by measured width rather than a
 * fixed breakpoint: the system font scale and longer bitrate strings decide what fits.
 */
final class SessionStatsHud extends LinearLayout {
    private static final int TEXT_SP = 10, PAD_DP = 4, MIN_WIDTH_DP = 44, ROWS = 6;
    private static final int COLOR = 0xFF9AA0A6;
    private static final int FULL = 0, COMPACT = 1, TIGHT = 2, HIDDEN = 3;

    private final MobileUi ui;
    private final TextView[] rows = new TextView[ROWS];
    private final Paint sizing = new Paint(Paint.ANTI_ALIAS_FLAG);
    private RemoteNetworkStatistics.Snapshot latest;
    private int mode = HIDDEN;

    SessionStatsHud(Context context, MobileUi ui) {
        super(context);
        this.ui = ui;
        setOrientation(VERTICAL);
        setGravity(Gravity.START);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        setClickable(false);
        setFocusable(false);
        sizing.setTypeface(Typeface.MONOSPACE);
        sizing.setTextSize(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, TEXT_SP,
                getResources().getDisplayMetrics()));
        for (int index = 0; index < ROWS; index++) {
            TextView row = ui.text("", TEXT_SP, false);
            row.setTextColor(COLOR);
            row.setTypeface(Typeface.MONOSPACE);
            row.setIncludeFontPadding(false);
            row.setSingleLine(true);
            row.setVisibility(GONE);
            rows[index] = row;
            addView(row);
        }
        setVisibility(GONE);
    }

    void setSnapshot(RemoteNetworkStatistics.Snapshot snapshot) {
        latest = snapshot;
        if (mode != HIDDEN) applyValues();
    }

    /**
     * Places the readout inside a letterbox margin.
     *
     * @return true when it is visible, false when no margin is wide enough for the numbers
     */
    boolean place(int left, int top, int right, int bottom, int width, int height) {
        int pad = ui.dp(PAD_DP), minimum = ui.dp(MIN_WIDTH_DP);
        int marginLeft = Math.max(0, left), marginTop = Math.max(0, top);
        int marginBottom = Math.max(0, height - bottom);
        boolean leftSide = marginLeft >= minimum + 2 * pad;
        boolean topSide = !leftSide && marginTop >= minimum + 2 * pad;
        boolean bottomSide = !leftSide && !topSide && marginBottom >= minimum + 2 * pad;
        // A side margin has the full height; a top or bottom margin only has its own band, so the
        // readout must fit vertically there or it would spill onto the picture.
        int available = leftSide ? marginLeft - 2 * pad : width - 2 * pad;
        int band = leftSide ? height : topSide ? marginTop : marginBottom;
        int chosen = leftSide || topSide || bottomSide ? pick(available) : HIDDEN;
        if (chosen == HIDDEN) {
            mode = HIDDEN;
            setVisibility(GONE);
            return false;
        }
        mode = chosen;
        show(chosen);
        applyValues();
        measure(MeasureSpec.makeMeasureSpec(available, MeasureSpec.AT_MOST),
                MeasureSpec.makeMeasureSpec(band, MeasureSpec.AT_MOST));
        int measuredHeight = getMeasuredHeight();
        if (getMeasuredWidth() > available || measuredHeight <= 0 || measuredHeight + 2 * pad > band) {
            mode = HIDDEN;
            setVisibility(GONE);
            return false;
        }
        // The readout hugs the top-left corner of the screen, matching the UU layout:
        // inside a side margin it clears the top edge, inside a top margin it sits
        // above the picture. Bottom margins keep it flush with the bottom edge.
        int y = bottomSide ? height - measuredHeight - pad : pad;
        y = Math.max(0, Math.min(y, Math.max(0, height - measuredHeight)));
        setX(pad);
        setY(y);
        setVisibility(VISIBLE);
        return true;
    }

    /** Width-driven row set; each step only drops rows, it never rewrites a number. */
    private int pick(int available) {
        if (available < ui.dp(MIN_WIDTH_DP)) return HIDDEN;
        if (widest(FULL) <= available) return FULL;
        if (widest(COMPACT) <= available) return COMPACT;
        if (widest(TIGHT) <= available) return TIGHT;
        return HIDDEN;
    }

    private float widest(int candidate) {
        float widest = 0;
        for (int index = 0; index < ROWS; index++) {
            if (!shown(candidate, index)) continue;
            widest = Math.max(widest, sizing.measureText(text(index, candidate)));
        }
        return widest;
    }

    private static boolean shown(int candidate, int index) {
        if (candidate == FULL) return true;
        if (candidate == COMPACT) return index != 4;   // drop the resolution line
        if (candidate == TIGHT) return index <= 3;     // fps, bitrate, RTT, loss
        return false;
    }

    private void show(int candidate) {
        for (int index = 0; index < ROWS; index++) {
            rows[index].setVisibility(shown(candidate, index) ? VISIBLE : GONE);
        }
    }

    private void applyValues() {
        for (int index = 0; index < ROWS; index++) rows[index].setText(text(index, mode));
    }

    /** One line of the readout; {@code candidate} only changes the compact spellings. */
    private String text(int index, int candidate) {
        RemoteNetworkStatistics.Snapshot snapshot = latest;
        if (snapshot == null) return "—";
        RemoteNetworkStatistics.Traffic video = video();
        switch (index) {
            case 0:
                return snapshot.fps + " fps";
            case 1: {
                long inbound = video == null ? -1 : video.inbound;
                if (inbound < 0) return "—";
                return candidate == TIGHT && inbound >= 1_000_000
                        ? String.format(Locale.ROOT, "%.0f Mbps", inbound / 1_000_000.0)
                        : RemoteNetworkStatistics.bitrate(inbound);
            }
            case 2: {
                String value = RemoteNetworkStatistics.latency(snapshot.rtt);
                return candidate == TIGHT ? value : value + " RTT";
            }
            case 3:
                return video == null ? "—" : RemoteNetworkStatistics.loss(video.loss);
            case 4:
                return snapshot.resolution();
            default:
                if (snapshot.report == null) return "—";
                return snapshot.report.mode == 0 ? "P2P" : snapshot.report.mode == 1 ? "TURN" : "—";
        }
    }

    private RemoteNetworkStatistics.Traffic video() {
        RemoteNetworkStatistics.Snapshot snapshot = latest;
        if (snapshot == null || snapshot.report == null) return null;
        return snapshot.report.traffic[0];
    }

    @Override public boolean onTouchEvent(MotionEvent event) {
        return false;   // the letterbox stays a pass-through area
    }
}