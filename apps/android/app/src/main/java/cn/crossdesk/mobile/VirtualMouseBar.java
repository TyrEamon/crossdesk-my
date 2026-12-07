package cn.crossdesk.mobile;

import android.annotation.SuppressLint;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.TextView;

/**
 * Virtual mouse for touch sessions. The expanded face is one vertical rounded body: the two
 * buttons share the upper half and the wheel straddles the seam between them, while the lower
 * half stays blank and carries the drag. Folding it turns the whole control into a small round
 * mouse badge, so it stops covering the picture.
 *
 * <p>Only the face changes here: the pointer, button and wheel semantics still go through
 * {@link RemoteMouseInput}.
 */
@SuppressLint("ViewConstructor")
final class VirtualMouseBar extends FrameLayout {
    /** Expanded footprint: body plus the strip that holds the collapse button. */
    static final int WIDTH_DP = 96, HEIGHT_DP = 180;
    private static final int BODY_DP = 96, BODY_HEIGHT_DP = 136;
    /** Strip above the body; also the collapse button's tap box. */
    private static final int STRIP_DP = 48, COLLAPSE_DP = 48;
    /** Upper half ends here: 46% of the body, matching the approved sketch. */
    private static final int TOP_HALF_DP = 62;
    private static final int WHEEL_WIDTH_DP = 26, WHEEL_HEIGHT_DP = 48;
    private static final int COLLAPSED_DP = 48, BADGE_DP = 36;
    private static final int FACE = 0xFFEDF0F4, EDGE = 0xFFD4DAE2;

    /** Lower half of the body; dragging it moves the bar. */
    final FrameLayout dragHandle;
    /** Round badge shown while collapsed; tapping it restores the body. */
    final FrameLayout toggle;
    final int pointerLift;

    private final RemoteMouseInput input;
    private final MobileUi ui;
    private final FrameLayout body;
    private final FrameLayout collapse;
    private final TextView[] keys = new TextView[3];
    private boolean collapsed;
    /** Set by the owner so it can persist the state and reposition after the footprint changes. */
    Runnable onCollapsedChanged;
    private int generation;

    VirtualMouseBar(MobileUi ui, RemoteMouseInput input) {
        super(ui.context);
        this.ui = ui;
        this.input = input;
        pointerLift = ui.dp(24);
        setClipChildren(false);
        setClipToPadding(false);

        body = new FrameLayout(ui.context);
        GradientDrawable shell = ui.background(Color.WHITE, 18);
        shell.setStroke(ui.dp(.5f), EDGE);
        body.setBackground(shell);
        body.setMotionEventSplittingEnabled(true);
        LayoutParams bodyParams = new LayoutParams(ui.dp(BODY_DP), ui.dp(BODY_HEIGHT_DP), Gravity.TOP | Gravity.LEFT);
        bodyParams.topMargin = ui.dp(STRIP_DP);
        addView(body, bodyParams);

        keys[0] = key(L10n.tr("鼠标左键，按住并拖动，松开结束拖拽"), 0);
        keys[1] = key(L10n.tr("鼠标滚轮，上下滑动，可滑出按键范围"), 1);
        keys[2] = key(L10n.tr("鼠标右键，按住并拖动，松开结束拖拽"), 2);

        // Buttons share the upper half; the wheel is added last so it sits above their seam.
        body.addView(keys[0], half(Gravity.LEFT));
        body.addView(keys[2], half(Gravity.RIGHT));
        View seam = new View(ui.context);
        seam.setBackground(ui.background(EDGE, 0));
        body.addView(seam, new LayoutParams(ui.dp(1), ui.dp(TOP_HALF_DP), Gravity.TOP | Gravity.CENTER_HORIZONTAL));
        LayoutParams wheelParams = new LayoutParams(ui.dp(WHEEL_WIDTH_DP), ui.dp(WHEEL_HEIGHT_DP),
                Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        wheelParams.topMargin = (ui.dp(TOP_HALF_DP) - ui.dp(WHEEL_HEIGHT_DP)) / 2;
        body.addView(keys[1], wheelParams);
        View split = new View(ui.context);
        split.setBackground(ui.background(EDGE, 0));
        LayoutParams splitParams = new LayoutParams(ui.dp(BODY_DP), ui.dp(1), Gravity.TOP);
        splitParams.topMargin = ui.dp(TOP_HALF_DP);
        body.addView(split, splitParams);

        dragHandle = new FrameLayout(ui.context);
        dragHandle.setContentDescription(L10n.tr("拖动虚拟鼠标"));
        View grip = new View(ui.context);
        grip.setBackground(ui.background(0x33303640, 2));
        FrameLayout.LayoutParams gripParams = new FrameLayout.LayoutParams(ui.dp(24), ui.dp(3),
                Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        gripParams.bottomMargin = ui.dp(14);
        dragHandle.addView(grip, gripParams);
        LayoutParams handleParams = new LayoutParams(ui.dp(BODY_DP),
                ui.dp(BODY_HEIGHT_DP - TOP_HALF_DP - 1), Gravity.TOP);
        handleParams.topMargin = ui.dp(TOP_HALF_DP + 1);
        body.addView(dragHandle, handleParams);

        collapse = new FrameLayout(ui.context);
        collapse.setContentDescription(L10n.tr("收起虚拟鼠标"));
        View closeFace = new View(ui.context);
        GradientDrawable closeShell = ui.background(0xF2FFFFFF, 15);
        closeShell.setStroke(ui.dp(.5f), EDGE);
        closeFace.setBackground(closeShell);
        collapse.addView(closeFace, new FrameLayout.LayoutParams(ui.dp(30), ui.dp(30), Gravity.CENTER));
        collapse.addView(ui.icon("close", 0xFF303640),
                new FrameLayout.LayoutParams(ui.dp(14), ui.dp(14), Gravity.CENTER));
        collapse.setClickable(true);
        collapse.setFocusable(true);
        addView(collapse, new LayoutParams(ui.dp(COLLAPSE_DP), ui.dp(COLLAPSE_DP), Gravity.TOP | Gravity.RIGHT));

        toggle = new FrameLayout(ui.context);
        toggle.setContentDescription(L10n.tr("展开虚拟鼠标"));
        View badge = new View(ui.context);
        GradientDrawable badgeShell = ui.background(0xF2FFFFFF, BADGE_DP / 2);
        badgeShell.setStroke(ui.dp(.5f), EDGE);
        badge.setBackground(badgeShell);
        toggle.addView(badge, new FrameLayout.LayoutParams(ui.dp(BADGE_DP), ui.dp(BADGE_DP), Gravity.CENTER));
        toggle.addView(ui.icon("mouse", 0xFF303640),
                new FrameLayout.LayoutParams(ui.dp(20), ui.dp(20), Gravity.CENTER));
        toggle.setClickable(true);
        toggle.setFocusable(true);
        toggle.setVisibility(GONE);
        addView(toggle, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));

        input.didCancel = this::resetTouches;
        setContentDescription(L10n.tr("虚拟鼠标"));
    }

    private LayoutParams half(int gravity) {
        return new LayoutParams(ui.dp(BODY_DP / 2), ui.dp(TOP_HALF_DP), Gravity.TOP | gravity);
    }

    boolean collapsed() { return collapsed; }

    /**
     * Folds the body into the round badge or restores it. The footprint shrinks with it, so the
     * owner is told to re-run its placement and save the choice.
     */
    void setCollapsed(boolean value) {
        if (collapsed == value) return;
        collapsed = value;
        cancelInput();
        body.setVisibility(value ? GONE : VISIBLE);
        collapse.setVisibility(value ? GONE : VISIBLE);
        toggle.setVisibility(value ? VISIBLE : GONE);
        // Mutate the instance the parent installed: swapping in a LinearLayout.LayoutParams
        // would make FrameLayout.onMeasure cast it to its own type and fail.
        android.view.ViewGroup.LayoutParams params = getLayoutParams();
        params.width = ui.dp(value ? COLLAPSED_DP : WIDTH_DP);
        params.height = ui.dp(value ? COLLAPSED_DP : HEIGHT_DP);
        setLayoutParams(params);
        if (onCollapsedChanged != null) onCollapsedChanged.run();
    }

    @SuppressLint("ClickableViewAccessibility") // Touch sends real down/up; performClick serves accessibility only.
    private TextView key(String description, int index) {
        TextView key = index == 1 ? new WheelKey(ui) : new TextView(ui.context);
        key.setGravity(Gravity.CENTER);
        key.setContentDescription(description);
        key.setClickable(true);
        key.setFocusable(true);
        highlight(key, index, false);
        key.setOnClickListener(v -> {
            if (index == 1) { ((WheelKey) key).advance(ui.dp(10)); input.scroll(-1); }
            else { input.virtualButton(index == 0, true); input.virtualButton(index == 0, false); }
        });
        if (index == 1) {
            key.setAccessibilityDelegate(new View.AccessibilityDelegate() {
                @Override public void onInitializeAccessibilityNodeInfo(View host, android.view.accessibility.AccessibilityNodeInfo info) {
                    super.onInitializeAccessibilityNodeInfo(host, info);
                    info.setScrollable(true);
                    info.addAction(android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD);
                    info.addAction(android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD);
                }
                @Override public boolean performAccessibilityAction(View host, int action, android.os.Bundle args) {
                    if (action == android.view.accessibility.AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
                            || action == android.view.accessibility.AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD) {
                        int direction = action == android.view.accessibility.AccessibilityNodeInfo.ACTION_SCROLL_FORWARD ? -1 : 1;
                        ((WheelKey) key).advance(-direction * ui.dp(10));
                        input.scroll(direction);
                        return true;
                    }
                    return super.performAccessibilityAction(host, action, args);
                }
            });
        }
        key.setOnTouchListener(new View.OnTouchListener() {
            int pointer = -1, startedGeneration;
            float lastX, lastY, remainder;

            @Override public boolean onTouch(View v, MotionEvent event) {
                int action = event.getActionMasked();
                if (action == MotionEvent.ACTION_DOWN) {
                    pointer = event.getPointerId(0);
                    startedGeneration = generation;
                    lastX = event.getRawX();
                    lastY = event.getRawY();
                    remainder = 0;
                    highlight(key, index, true);
                    if (index != 1) input.virtualButton(index == 0, true);
                    return true;
                }
                if (startedGeneration != generation || pointer == -1) return true;
                if (action == MotionEvent.ACTION_MOVE) {
                    int p = event.findPointerIndex(pointer);
                    if (p < 0) return true;
                    // Use screen coordinates even if another finger moves the bar.
                    float x = event.getRawX() + (event.getX(p) - event.getX());
                    float y = event.getRawY() + (event.getY(p) - event.getY());
                    float dx = x - lastX, dy = y - lastY;
                    lastX = x;
                    lastY = y;
                    if (index != 1) { input.drag(dx, dy); return true; }
                    ((WheelKey) key).advance(dy);
                    remainder += dy;
                    float step = ui.dp(10);
                    int ticks = (int) (remainder / step);
                    // Positive protocol wheel values scroll up; finger-down scrolls down.
                    for (int i = 0; i < Math.min(Math.abs(ticks), 32); i++) input.scroll(ticks > 0 ? -1 : 1);
                    remainder -= ticks * step;
                }
                if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL ||
                        (action == MotionEvent.ACTION_POINTER_UP && event.getPointerId(event.getActionIndex()) == pointer)) {
                    if (index != 1) input.virtualButton(index == 0, false);
                    pointer = -1;
                    remainder = 0;
                    highlight(key, index, false);
                }
                return true;
            }
        });
        return key;
    }

    /**
     * Paints one face of the body. The outer corners follow the shell radius, the inner ones stay
     * tight so the halves read as one body split by the seam.
     */
    private void highlight(TextView key, int index, boolean pressed) {
        key.setPressed(pressed);
        key.setTextColor(pressed ? Color.WHITE : 0xB8303640);
        GradientDrawable face = ui.background(pressed ? MobileUi.BLUE : FACE, 0);
        float outer = ui.dp(16), inner = ui.dp(3);
        float wheel = ui.dp(8);
        if (index == 1) {
            face.setCornerRadius(wheel);
            face.setStroke(ui.dp(.5f), pressed ? MobileUi.BLUE : EDGE);
        } else if (index == 0) {
            face.setCornerRadii(new float[]{outer, outer, inner, inner, inner, inner, inner, inner});
        } else {
            face.setCornerRadii(new float[]{inner, inner, outer, outer, inner, inner, inner, inner});
        }
        key.setBackground(face);
    }

    void cancelInput() {
        input.releaseAll();
    }

    private void resetTouches() {
        generation++;
        for (int i = 0; i < keys.length; i++) if (keys[i] != null) highlight(keys[i], i, false);
    }

    /** Flat, uniformly colored treads follow the finger, wrapping every 5 dp. */
    private static final class WheelKey extends TextView {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path clip = new Path();
        private final float density;
        private float phase = 2;

        WheelKey(MobileUi ui) {
            super(ui.context);
            density = getResources().getDisplayMetrics().density;
            clip.addRoundRect(new RectF(0, 0, 12, 24), 2, 2, Path.Direction.CW);
        }

        void advance(float distance) {
            phase = (phase + distance / density * .65f) % 5;
            invalidate();
        }

        @Override protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            canvas.save();
            canvas.translate((getWidth() - 12 * density) / 2f, (getHeight() - 24 * density) / 2f);
            canvas.scale(density, density);
            canvas.clipPath(clip);
            paint.setColor(getCurrentTextColor());
            for (int i = -1; i <= 6; i++) {
                float y = i * 5 + phase;
                canvas.drawRect(0, y, 12, y + 1.5f, paint);
            }
            canvas.restore();
        }
    }

    @Override protected void onDetachedFromWindow() { cancelInput(); super.onDetachedFromWindow(); }
    @Override public void onWindowFocusChanged(boolean focused) { super.onWindowFocusChanged(focused); if (!focused) cancelInput(); }
}