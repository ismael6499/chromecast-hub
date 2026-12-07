package com.nitsutech.casthub.ui;

import android.annotation.SuppressLint;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.util.AttributeSet;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;

import com.nitsutech.casthub.core.proto.RemoteMessages;

/**
 * Touchpad surface converting swipes into DPAD directions or virtual TV mouse pointer movement.
 */
public class TouchpadView extends View {
    public interface Listener {
        void onKey(int keyCode, int direction);
        default void onPointerMove(float dx, float dy) {}
        default void onPointerClick() {}
        default void onPointerScroll(float dy) {}
    }

    private static final float SWIPE_STEP_DP = 40f;
    private static final float TAP_SLOP_DP = 12f;
    private static final long LONG_PRESS_MS = 380L;

    private final float swipeStepPx;
    private final float tapSlopPx;
    private final Handler handler = new Handler(Looper.getMainLooper());

    private Listener listener;
    private boolean mouseMode;
    private float startX;
    private float startY;
    private float anchorX;
    private float anchorY;
    private float lastPointerX;
    private float lastPointerY;
    private boolean movedBeyondSlop;
    private boolean longPressActive;
    private boolean twoFingerTapCandidate;
    private int maxPointerCount;

    private final Runnable longPressRunnable = () -> {
        if (!mouseMode && !movedBeyondSlop && maxPointerCount == 1 && listener != null) {
            longPressActive = true;
            performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
            listener.onKey(RemoteMessages.KEYCODE_DPAD_CENTER, RemoteMessages.DIRECTION_START_LONG);
        }
    };

    public TouchpadView(Context context) {
        this(context, null);
    }

    public TouchpadView(Context context, AttributeSet attrs) {
        super(context, attrs);
        float density = context.getResources().getDisplayMetrics().density;
        this.swipeStepPx = SWIPE_STEP_DP * density;
        this.tapSlopPx = TAP_SLOP_DP * density;
    }

    public void setListener(Listener listener) {
        this.listener = listener;
    }

    public void setMouseMode(boolean mouseMode) {
        this.mouseMode = mouseMode;
    }

    @SuppressLint("ClickableViewAccessibility")
    @Override
    public boolean onTouchEvent(MotionEvent event) {
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                getParent().requestDisallowInterceptTouchEvent(true);
                startX = event.getX();
                startY = event.getY();
                anchorX = startX;
                anchorY = startY;
                lastPointerX = startX;
                lastPointerY = startY;
                movedBeyondSlop = false;
                longPressActive = false;
                twoFingerTapCandidate = false;
                maxPointerCount = 1;
                if (!mouseMode) {
                    handler.postDelayed(longPressRunnable, LONG_PRESS_MS);
                }
                return true;

            case MotionEvent.ACTION_POINTER_DOWN:
                handler.removeCallbacks(longPressRunnable);
                maxPointerCount = Math.max(maxPointerCount, event.getPointerCount());
                if (event.getPointerCount() == 2 && !movedBeyondSlop) {
                    twoFingerTapCandidate = true;
                }
                return true;

            case MotionEvent.ACTION_MOVE:
                if (maxPointerCount > 1 || longPressActive) {
                    return true;
                }
                float dxTotal = event.getX() - startX;
                float dyTotal = event.getY() - startY;
                if (!movedBeyondSlop && Math.hypot(dxTotal, dyTotal) > tapSlopPx) {
                    movedBeyondSlop = true;
                    handler.removeCallbacks(longPressRunnable);
                }
                if (mouseMode) {
                    float stepDx = event.getX() - lastPointerX;
                    float stepDy = event.getY() - lastPointerY;
                    if (Math.hypot(stepDx, stepDy) >= 6f && listener != null) {
                        listener.onPointerMove(stepDx * 2.2f, stepDy * 2.2f);
                        lastPointerX = event.getX();
                        lastPointerY = event.getY();
                    }
                    return true;
                }
                if (movedBeyondSlop) {
                    float dx = event.getX() - anchorX;
                    float dy = event.getY() - anchorY;
                    if (Math.abs(dx) >= swipeStepPx && Math.abs(dx) >= Math.abs(dy)) {
                        int key = dx > 0
                                ? RemoteMessages.KEYCODE_DPAD_RIGHT
                                : RemoteMessages.KEYCODE_DPAD_LEFT;
                        dispatchShort(key);
                        anchorX = event.getX();
                        anchorY = event.getY();
                    } else if (Math.abs(dy) >= swipeStepPx && Math.abs(dy) > Math.abs(dx)) {
                        int key = dy > 0
                                ? RemoteMessages.KEYCODE_DPAD_DOWN
                                : RemoteMessages.KEYCODE_DPAD_UP;
                        dispatchShort(key);
                        anchorX = event.getX();
                        anchorY = event.getY();
                    }
                }
                return true;

            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                handler.removeCallbacks(longPressRunnable);
                getParent().requestDisallowInterceptTouchEvent(false);
                if (longPressActive) {
                    longPressActive = false;
                    if (listener != null) {
                        listener.onKey(RemoteMessages.KEYCODE_DPAD_CENTER, RemoteMessages.DIRECTION_END_LONG);
                    }
                } else if (event.getActionMasked() == MotionEvent.ACTION_UP) {
                    if (twoFingerTapCandidate && maxPointerCount == 2) {
                        dispatchShort(RemoteMessages.KEYCODE_BACK);
                    } else if (!movedBeyondSlop && maxPointerCount == 1) {
                        if (mouseMode && listener != null) {
                            performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
                            listener.onPointerClick();
                        } else {
                            dispatchShort(RemoteMessages.KEYCODE_DPAD_CENTER);
                        }
                    }
                }
                return true;

            default:
                return super.onTouchEvent(event);
        }
    }

    private void dispatchShort(int keyCode) {
        performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
        if (listener != null) {
            listener.onKey(keyCode, RemoteMessages.DIRECTION_SHORT);
        }
    }
}
