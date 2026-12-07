package cn.crossdesk.mobile;

import android.content.Context;
import android.graphics.Rect;
import android.os.Build;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.Collections;
import java.util.List;

/**
 * Edge toolbar for the remote session. The entries sit in the black letterbox beside the
 * picture; when that letterbox disappears they collapse into a thin handle, so the remote
 * image is never resized to make room for chrome.
 */
final class SessionEdgeToolbar extends FrameLayout {
    interface Listener {
        void onEdgeAction(SessionAction action);

        /** True while a panel or the keyboard is open: the temporary rail must stay put. */
        boolean edgeBusy();
    }

    private static final int RAIL_DP = 60, BUTTON_DP = 56, ICON_DP = 22, EDGE_DP = 2;
    private static final int HANDLE_W_DP = 26, HANDLE_H_DP = 48;
    private static final int LABEL_COLOR = 0xFFC7CCD4;
    private static final long TEMP_COLLAPSE_MS = 4000;

    private final MobileUi ui;
    private final Listener listener;
    private final LinearLayout rail;
    private final FrameLayout handle;
    private final Rect video = new Rect();
    private final Runnable collapseTask = this::collapse;

    private String platform = "";
    private String linuxDesktop = "";
    private boolean viewOnly, zoomed, pictureInPicture, docked, expanded, bottomDock, enabled = true;
    private int containerWidth, containerHeight;
    private List<SessionAction> entries = List.of();

    SessionEdgeToolbar(Context context, MobileUi ui, Listener listener) {
        super(context);
        this.ui = ui;
        this.listener = listener;
        setClipChildren(false);
        rail = ui.column();
        rail.setVisibility(GONE);
        addView(rail, new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT));
        handle = new FrameLayout(context);
        handle.setBackground(ui.background(0x40000000, 10));
        handle.addView(ui.icon("collapse", LABEL_COLOR),
                new FrameLayout.LayoutParams(ui.dp(14), ui.dp(14), Gravity.CENTER));
        handle.setContentDescription(L10n.tr("操作"));
        handle.setClickable(true);
        handle.setFocusable(true);
        handle.setVisibility(GONE);
        handle.setOnClickListener(v -> expand());
        addView(handle, new LayoutParams(ui.dp(HANDLE_W_DP), ui.dp(HANDLE_H_DP)));
        rail.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> excludeEdge(v));
        handle.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> excludeEdge(v));
        setVisibility(GONE);
        rebuild();
    }

    void setPlatform(String platform, String linuxDesktop) {
        String nextDesktop = linuxDesktop == null ? "" : linuxDesktop;
        if (this.platform.equals(platform) && this.linuxDesktop.equals(nextDesktop)) return;
        this.platform = platform == null ? "" : platform;
        this.linuxDesktop = nextDesktop;
        rebuild();
    }

    void setViewOnly(boolean value) {
        if (viewOnly == value) return;
        viewOnly = value;
        rebuild();
    }

    /**
     * @param left/top/right/bottom visible video rectangle inside this overlay's coordinate space
     * @param width/height          overlay size, i.e. the safe area the session draws in
     */
    void setGeometry(int left, int top, int right, int bottom, int width, int height,
                     boolean zoomed, boolean pictureInPicture) {
        containerWidth = width;
        containerHeight = height;
        this.zoomed = zoomed;
        this.pictureInPicture = pictureInPicture;
        video.set(left, top, right, bottom);
        if (!enabled) {
            // Classic mode: the floating orb owns the session, the rail stays out of the way.
            setVisibility(GONE);
            removeCallbacks(collapseTask);
            return;
        }
        if (pictureInPicture) {
            setVisibility(GONE);
            removeCallbacks(collapseTask);
            return;
        }
        int railWidth = ui.dp(RAIL_DP);
        int railHeight = rail.getChildCount() == 0 ? 0 : rail.getChildAt(0).getHeight() * rail.getChildCount();
        boolean roomRight = width - right >= railWidth + ui.dp(EDGE_DP);
        boolean roomBottom = height - bottom >= Math.max(railHeight, ui.dp(BUTTON_DP)) + ui.dp(EDGE_DP);
        bottomDock = !roomRight && roomBottom;
        docked = !zoomed && (roomRight || roomBottom);
        if (docked) {
            expanded = false;
            removeCallbacks(collapseTask);
        }
        setVisibility(VISIBLE);
        place();
    }

    private void rebuild() {
        List<SessionAction> next = SessionAction.visible(platform, linuxDesktop, viewOnly);
        if (next.equals(entries)) return;
        entries = next;
        rail.removeAllViews();
        for (SessionAction action : next) rail.addView(button(action));
        place();
    }

    private View button(SessionAction action) {
        LinearLayout box = ui.column();
        box.setGravity(Gravity.CENTER);
        box.setMinimumWidth(ui.dp(BUTTON_DP));
        box.setMinimumHeight(ui.dp(BUTTON_DP));
        box.setPadding(ui.dp(4), ui.dp(6), ui.dp(4), ui.dp(6));
        box.addView(ui.icon(action.icon, LABEL_COLOR), ui.size(ICON_DP, ICON_DP));
        TextView label = ui.text(action.title(), 10, false);
        label.setTextColor(LABEL_COLOR);
        label.setGravity(Gravity.CENTER);
        label.setMaxLines(2);
        label.setAutoSizeTextTypeUniformWithConfiguration(8, 10, 1, android.util.TypedValue.COMPLEX_UNIT_SP);
        box.addView(label);
        box.setContentDescription(action.title());
        box.setClickable(true);
        box.setFocusable(true);
        box.setOnClickListener(v -> {
            listener.onEdgeAction(action);
            if (!docked) collapse();
        });
        box.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> excludeEdge(v));
        return box;
    }

    private void place() {
        if (getVisibility() != VISIBLE || containerWidth <= 0 || containerHeight <= 0) return;
        boolean horizontal = docked && bottomDock;
        rail.setOrientation(horizontal ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
        int count = rail.getChildCount();
        // Measure the entries first with no margins: the even spacing follows their real size.
        applySpacing(0, horizontal);
        measureRail();
        int each = count == 0 ? 0 : horizontal
                ? rail.getChildAt(0).getMeasuredWidth()
                : rail.getChildAt(0).getMeasuredHeight();
        // A docked rail spreads its entries across the whole letterbox, with the same gap at
        // both ends, so the column reads like the reference layout instead of a tight cluster.
        int band = horizontal ? containerWidth : video.height();
        int gap = docked && count > 1 ? Math.max(ui.dp(EDGE_DP), (band - count * each) / (count + 1)) : 0;
        if (gap > 0) {
            applySpacing(gap, horizontal);
            measureRail();
        }
        int railWidth = rail.getMeasuredWidth(), railHeight = rail.getMeasuredHeight();
        boolean showRail = docked || expanded;
        rail.setVisibility(showRail ? VISIBLE : GONE);
        handle.setVisibility(showRail ? GONE : VISIBLE);
        int handleY = clamp(video.top + (video.height() - ui.dp(HANDLE_H_DP)) / 2,
                0, containerHeight - ui.dp(HANDLE_H_DP));
        if (showRail) {
            // A docked rail uses the letterbox; a temporary rail may overlap the picture.
            int x = docked && bottomDock
                    ? 0
                    : Math.max(0, containerWidth - railWidth - ui.dp(EDGE_DP));
            int y;
            if (docked && bottomDock) {
                y = Math.max(0, containerHeight - railHeight - ui.dp(EDGE_DP));
            } else if (docked) {
                // The column spans the picture band from its top edge.
                y = clamp(video.top, 0, containerHeight - railHeight);
            } else {
                // The temporary rail opens level with its handle.
                y = clamp(handleY, 0, containerHeight - railHeight);
            }
            rail.setX(ymax(x, containerWidth, railWidth));
            rail.setY(Math.max(0, y));
        } else {
            handle.setX(Math.max(0, containerWidth - ui.dp(HANDLE_W_DP)));
            handle.setY(Math.max(0, handleY));
            excludeEdge(handle);
        }
    }

    private void measureRail() {
        rail.measure(MeasureSpec.makeMeasureSpec(containerWidth, MeasureSpec.AT_MOST),
                MeasureSpec.makeMeasureSpec(containerHeight, MeasureSpec.AT_MOST));
    }

    /**
     * Spreads the entries by their own margins, so the rail keeps wrapping its buttons while the
     * gaps grow. The trailing gap lives in the rail's padding to keep the last entry aligned.
     */
    private void applySpacing(int gap, boolean horizontal) {
        int right = horizontal ? gap : 0, bottom = horizontal ? 0 : gap;
        // Only touch layout params when they really change: setPadding/setLayoutParams always
        // request a new traversal, which would loop because place() runs from onLayout.
        if (rail.getPaddingRight() != right || rail.getPaddingBottom() != bottom) {
            rail.setPadding(0, 0, right, bottom);
        }
        int left = horizontal ? gap : 0, top = horizontal ? 0 : gap;
        for (int index = 0; index < rail.getChildCount(); index++) {
            View child = rail.getChildAt(index);
            LinearLayout.LayoutParams params = (LinearLayout.LayoutParams) child.getLayoutParams();
            if (params.leftMargin == left && params.topMargin == top
                    && params.rightMargin == 0 && params.bottomMargin == 0) continue;
            params.leftMargin = left;
            params.topMargin = top;
            params.rightMargin = 0;
            params.bottomMargin = 0;
            child.setLayoutParams(params);
        }
    }

    /**
     * Screen-space rectangle of a visible entry, in this overlay's coordinates. The control panel
     * anchors itself to the operate button instead of the legacy floating orb.
     */
    boolean actionRect(SessionAction action, Rect out) {
        if (getVisibility() != VISIBLE || rail.getVisibility() != VISIBLE) return false;
        int index = entries.indexOf(action);
        if (index < 0 || index >= rail.getChildCount()) return false;
        View button = rail.getChildAt(index);
        if (button.getWidth() <= 0 || button.getHeight() <= 0) return false;
        out.set(Math.round(rail.getX() + button.getLeft()), Math.round(rail.getY() + button.getTop()),
                Math.round(rail.getX() + button.getRight()), Math.round(rail.getY() + button.getBottom()));
        return !out.isEmpty();
    }

    /** Classic mode hides the rail entirely and leaves the floating orb in charge. */
    void setModeEnabled(boolean value) {
        if (enabled == value) return;
        enabled = value;
        if (!enabled) {
            setVisibility(GONE);
            removeCallbacks(collapseTask);
            expanded = false;
        }
    }

    /**
     * True when the point lands on a rail entry or the handle. The menu shield uses it so the
     * rail keeps working while a panel is open, without letting the rest of the overlay eat taps.
     */
    boolean touchHit(float x, float y) {
        if (getVisibility() != VISIBLE) return false;
        if (handle.getVisibility() == VISIBLE) {
            return inside(handle.getX(), handle.getY(), handle.getWidth(), handle.getHeight(), x, y);
        }
        for (int index = 0; index < rail.getChildCount(); index++) {
            View child = rail.getChildAt(index);
            // getX/getY carry the translation, so this matches where the button really is.
            if (inside(rail.getX() + child.getLeft(), rail.getY() + child.getTop(),
                    child.getWidth(), child.getHeight(), x, y)) return true;
        }
        return false;
    }

    private static boolean inside(float left, float top, int width, int height, float x, float y) {
        return x >= left && y >= top && x < left + width && y < top + height;
    }

    private void expand() {
        if (docked) return;
        expanded = true;
        place();
        scheduleCollapse();
    }

    private void collapse() {
        if (!expanded) return;
        if (listener.edgeBusy()) {
            postDelayed(collapseTask, 800);
            return;
        }
        expanded = false;
        removeCallbacks(collapseTask);
        place();
    }

    private void scheduleCollapse() {
        removeCallbacks(collapseTask);
        postDelayed(collapseTask, TEMP_COLLAPSE_MS);
    }

    /** Keep edge drags usable: the rail hugs an edge that the system also claims. */
    private static void excludeEdge(View view) {
        if (Build.VERSION.SDK_INT < 29 || view.getWidth() <= 0 || view.getHeight() <= 0) return;
        view.setSystemGestureExclusionRects(
                Collections.singletonList(new Rect(0, 0, view.getWidth(), view.getHeight())));
    }

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(value, Math.max(min, max)));
    }

    private static int ymax(int value, int width, int measured) {
        return Math.max(0, Math.min(value, Math.max(0, width - measured)));
    }

    @Override protected void onDetachedFromWindow() {
        removeCallbacks(collapseTask);
        super.onDetachedFromWindow();
    }
}