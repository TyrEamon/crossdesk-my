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
 * Borderless performance readout for the black letterbox, in the order the remote app uses:
 * session clock, connection mode, frame rate, video bitrate, RTT, frame latency, loss,
 * resolution, the phone's access network and the acknowledged quality step.
 *
 * <p>Rows are chosen from a fixed worst-case width budget for the current geometry, so a longer
 * bitrate or a five-digit clock cannot make the readout change shape every second. The complete
 * rectangle is measured against the same margin box (width and height) before it is shown.
 */
final class SessionStatsHud extends LinearLayout {
    private static final int TEXT_SP = 10, PAD_DP = 4, MIN_WIDTH_DP = 44;
    private static final int COLOR = 0xFF9AA0A6;
    private static final int DURATION = 0, MODE = 1, FPS = 2, BITRATE = 3, RTT = 4, FRAME = 5,
            LOSS = 6, RESOLUTION = 7, NETWORK = 8, QUALITY = 9, ROWS = 10;
    private static final int FULL = 0, COMPACT = 1, TIGHT = 2, MINIMAL = 3, HIDDEN = 4;

    private final MobileUi ui;
    private final TextView[] rows = new TextView[ROWS];
    private final Paint sizing = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final String[] qualityLabels = {L10n.tr("低"), L10n.tr("中"), L10n.tr("高")};
    private RemoteNetworkStatistics.Snapshot latest;
    private int mode = HIDDEN;
    private long sessionMillis = -1;
    private String network = "";
    private int quality = -1;
    private int available = -1, band = -1;
    private boolean rebalance = true;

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

    /** Runs every second off the native statistics tick; it never restarts the clock. */
    void setSnapshot(RemoteNetworkStatistics.Snapshot snapshot) {
        latest = snapshot;
        if (mode != HIDDEN) {
            applyValues();
            if (exceedsWidth()) rebalance = true;
        }
    }

    /** Length of the desktop session in ms, or -1 before it is ready. */
    void setSessionMillis(long millis) {
        if (sessionMillis == millis) return;
        sessionMillis = millis;
        if (mode != HIDDEN) applyValues();
    }

    /** Access network of the phone itself; empty hides the row. */
    void setNetwork(String value) {
        String next = value == null ? "" : value;
        if (network.equals(next)) return;
        network = next;
        rebalance = true;
        if (mode != HIDDEN) applyValues();
    }

    /** Quality step the remote acknowledged, or -1 while nothing is confirmed. */
    void setQuality(int value) {
        int next = value >= 0 && value < qualityLabels.length ? value : -1;
        if (quality == next) return;
        quality = next;
        rebalance = true;
        if (mode != HIDDEN) applyValues();
    }

    /**
     * Places the readout inside a letterbox margin.
     *
     * @return true when it is visible, false when no margin is wide or tall enough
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
        if (!leftSide && !topSide && !bottomSide) return hide();
        if (rebalance || available != this.available || band != this.band) {
            this.available = available;
            this.band = band;
            mode = choose(available, band);
            rebalance = false;
        }
        if (mode == HIDDEN) return hide();
        while (true) {
            show(mode);
            applyValues();
            measure(MeasureSpec.makeMeasureSpec(available, MeasureSpec.AT_MOST),
                    MeasureSpec.makeMeasureSpec(band, MeasureSpec.AT_MOST));
            int measuredHeight = getMeasuredHeight();
            boolean fits = getMeasuredWidth() <= available && measuredHeight > 0
                    && measuredHeight + 2 * pad <= band;
            if (fits) break;
            if (mode >= MINIMAL) {
                this.mode = HIDDEN;
                return hide();
            }
            mode++;
        }
        int measuredHeight = getMeasuredHeight();
        // The readout hugs the top-left corner of the screen, matching the remote app layout:
        // inside a side margin it clears the top edge, inside a top margin it sits above the
        // picture. Bottom margins keep it flush with the bottom edge.
        int y = bottomSide ? height - measuredHeight - pad : pad;
        y = Math.max(0, Math.min(y, Math.max(0, height - measuredHeight)));
        setX(pad);
        setY(y);
        setVisibility(VISIBLE);
        return true;
    }

    private boolean hide() {
        mode = HIDDEN;
        setVisibility(GONE);
        return false;
    }

    /** First tier whose worst-case strings fit the whole margin box. */
    private int choose(int available, int band) {
        if (available < ui.dp(MIN_WIDTH_DP)) return HIDDEN;
        for (int candidate = FULL; candidate <= MINIMAL; candidate++) {
            if (!anyRow(candidate)) continue;
            show(candidate);
            for (int index = 0; index < ROWS; index++) rows[index].setText(budget(index, candidate));
            measure(MeasureSpec.makeMeasureSpec(available, MeasureSpec.AT_MOST),
                    MeasureSpec.makeMeasureSpec(band, MeasureSpec.AT_MOST));
            int measuredHeight = getMeasuredHeight();
            if (getMeasuredWidth() <= available && measuredHeight > 0
                    && measuredHeight + 2 * ui.dp(PAD_DP) <= band) return candidate;
        }
        return HIDDEN;
    }

    private boolean anyRow(int candidate) {
        for (int index = 0; index < ROWS; index++) if (shown(candidate, index, quality, network)) return true;
        return false;
    }

    /** Worst-case width for a row: it never shrinks or grows with the live numbers. */
    private String budget(int index, int candidate) {
        switch (index) {
            case DURATION:
                return "88:88:88";
            case MODE:
                return "TURN";
            case FPS:
                return "888 fps";
            case BITRATE:
                return candidate >= TIGHT ? "888 Mbps" : "888.8 Mbps";
            case RTT:
                return candidate >= TIGHT ? "8888 ms" : "8888 ms RTT";
            case FRAME:
                return "8888 ms frm.";
            case LOSS:
                return "100.0% loss";
            case RESOLUTION:
                return "8888 × 8888";
            case NETWORK:
                return widestOf("Wi-Fi", L10n.tr("移动网络"), L10n.tr("以太网"));
            default:
                return widestOf(qualityLabels);
        }
    }

    private String widestOf(String... candidates) {
        String widest = "";
        float width = -1;
        for (String candidate : candidates) {
            float measured = sizing.measureText(candidate);
            if (measured > width) {
                width = measured;
                widest = candidate;
            }
        }
        return widest;
    }

    static boolean shown(int candidate, int index, int quality, String network) {
        if (index == QUALITY) return candidate == FULL && quality >= 0;
        if (index == NETWORK) return candidate <= COMPACT && !network.isEmpty();
        switch (candidate) {
            case FULL:
                return true;
            case COMPACT:
                return true;
            case TIGHT:
                return index == DURATION || index == FPS || index == BITRATE || index == RTT
                        || index == LOSS || index == RESOLUTION;
            default:
                return index == FPS || index == BITRATE || index == LOSS;
        }
    }

    private void show(int candidate) {
        for (int index = 0; index < ROWS; index++) {
            rows[index].setVisibility(shown(candidate, index, quality, network) ? VISIBLE : GONE);
        }
    }

    private void applyValues() {
        for (int index = 0; index < ROWS; index++) rows[index].setText(text(index, mode));
    }

    private boolean exceedsWidth() {
        if (available <= 0) return false;
        for (int index = 0; index < ROWS; index++) {
            if (rows[index].getVisibility() != VISIBLE) continue;
            if (rows[index].getPaint().measureText(rows[index].getText().toString()) > available) return true;
        }
        return false;
    }

    /** One line of the readout; {@code candidate} only changes the compact spellings. */
    private String text(int index, int candidate) {
        RemoteNetworkStatistics.Snapshot snapshot = latest;
        switch (index) {
            case DURATION:
                return clock(sessionMillis);
            case NETWORK:
                return network.isEmpty() ? "—" : network;
            case QUALITY:
                return quality >= 0 ? qualityLabels[quality] : "—";
            default:
                break;
        }
        if (snapshot == null) return "—";
        RemoteNetworkStatistics.Traffic video = video();
        switch (index) {
            case MODE:
                if (snapshot.report == null) return "—";
                return snapshot.report.mode == 0 ? "P2P" : snapshot.report.mode == 1 ? "TURN" : "—";
            case FPS:
                return snapshot.fps + " fps";
            case BITRATE: {
                long inbound = video == null ? -1 : video.inbound;
                if (inbound < 0) return "—";
                return candidate >= TIGHT && inbound >= 1_000_000
                        ? String.format(Locale.ROOT, "%.0f Mbps", inbound / 1_000_000.0)
                        : RemoteNetworkStatistics.bitrate(inbound);
            }
            case RTT: {
                String value = RemoteNetworkStatistics.latency(snapshot.rtt);
                return candidate >= TIGHT || "—".equals(value) ? value : value + " RTT";
            }
            case FRAME: {
                String value = RemoteNetworkStatistics.latency(snapshot.latency);
                return "—".equals(value) ? value : value + " frm.";
            }
            case LOSS:
                return video == null ? "—" : RemoteNetworkStatistics.loss(video.loss);
            default:
                return resolution(snapshot.width, snapshot.height);
        }
    }

    static String clock(long millis) {
        if (millis < 0) return "—";
        long seconds = millis / 1000;
        return String.format(Locale.ROOT, "%02d:%02d:%02d", seconds / 3600, (seconds / 60) % 60, seconds % 60);
    }

    /** Standard frames get their marketing name, anything else keeps the real pixel size. */
    static String resolution(int width, int height) {
        if (width <= 0 || height <= 0) return "—";
        int longEdge = Math.max(width, height), shortEdge = Math.min(width, height);
        if (longEdge == 3840 && shortEdge == 2160) return "4K";
        if (longEdge == 2560 && shortEdge == 1440) return "1440P";
        if (longEdge == 1920 && shortEdge == 1080) return "1080P";
        if (longEdge == 1280 && shortEdge == 720) return "720P";
        return width + " × " + height;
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