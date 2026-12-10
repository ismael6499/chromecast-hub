package com.nitsutech.casthub.wear.ui;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Rect;
import android.util.AttributeSet;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;

import androidx.core.view.ViewCompat;

import com.nitsutech.casthub.core.proto.RemoteMessages;

import java.util.Collections;

/**
 * Compact circular touchpad for Wear OS supporting DPAD swipes and TV Mouse Pointer mode.
 */
public class WearTouchpadView extends View {
    public interface KeyListener {
        void onKey(int keyCode, int direction);
        default void onPointerMove(float dx, float dy) {}
        default void onPointerClick() {}
    }

    private static final float SWIPE_STEP_DP = 26f;
    private static final float MIN_FLICK_DP = 18f;
    private static final float TAP_SLOP_DP = 14f;

    private final float swipeStepPx;
    private final float minFlickPx;
    private final float tapSlopPx;
    private KeyListener listener;
    private boolean mouseMode;
    private float startX;
    private float startY;
    private float lastPointerX;
    private float lastPointerY;
    private boolean moved;
    private boolean swipeDispatched;

    public WearTouchpadView(Context context) {
        this(context, null);
    }

    public WearTouchpadView(Context context, AttributeSet attrs) {
        super(context, attrs);
        float d = context.getResources().getDisplayMetrics().density;
        swipeStepPx = SWIPE_STEP_DP * d;
        minFlickPx = MIN_FLICK_DP * d;
        tapSlopPx = Math.max(TAP_SLOP_DP * d, ViewConfiguration.get(context).getScaledTouchSlop());
    }

    public void setKeyListener(KeyListener listener) {
        this.listener = listener;
    }

    public void setMouseMode(boolean mouseMode) {
        this.mouseMode = mouseMode;
    }

    @Override
    public boolean canScrollHorizontally(int direction) {
        return true;
    }

    @Override
    public boolean canScrollVertically(int direction) {
        return true;
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        if (w > 0 && h > 0) {
            ViewCompat.setSystemGestureExclusionRects(
                    this, Collections.singletonList(new Rect(0, 0, w, h)));
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    @Override
    public boolean onTouchEvent(MotionEvent event) {
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                if (getParent() != null) {
                    getParent().requestDisallowInterceptTouchEvent(true);
                }
                startX = event.getX();
                startY = event.getY();
                lastPointerX = startX;
                lastPointerY = startY;
                moved = false;
                swipeDispatched = false;
                return true;
            case MotionEvent.ACTION_MOVE:
                if (getParent() != null) {
                    getParent().requestDisallowInterceptTouchEvent(true);
                }
                float dxT = event.getX() - startX;
                float dyT = event.getY() - startY;
                if (!moved && Math.hypot(dxT, dyT) > tapSlopPx) {
                    moved = true;
                }
                if (mouseMode) {
                    float stepDx = event.getX() - lastPointerX;
                    float stepDy = event.getY() - lastPointerY;
                    if (Math.hypot(stepDx, stepDy) >= 5f && listener != null) {
                        listener.onPointerMove(stepDx * 3.0f, stepDy * 3.0f);
                        lastPointerX = event.getX();
                        lastPointerY = event.getY();
                    }
                    return true;
                }
                if (moved && !swipeDispatched) {
                    if (Math.hypot(dxT, dyT) >= swipeStepPx) {
                        dispatchDirectionalSwipe(dxT, dyT);
                    }
                }
                return true;
            case MotionEvent.ACTION_UP:
                getParent().requestDisallowInterceptTouchEvent(false);
                if (!moved) {
                    if (mouseMode && listener != null) {
                        performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
                        listener.onPointerClick();
                    } else {
                        dispatch(RemoteMessages.KEYCODE_DPAD_CENTER);
                    }
                } else if (!mouseMode && !swipeDispatched) {
                    float dx = event.getX() - startX;
                    float dy = event.getY() - startY;
                    if (Math.hypot(dx, dy) >= minFlickPx) {
                        dispatchDirectionalSwipe(dx, dy);
                    }
                }
                return true;
            case MotionEvent.ACTION_CANCEL:
                getParent().requestDisallowInterceptTouchEvent(false);
                return true;
            default:
                return super.onTouchEvent(event);
        }
    }

    private void dispatchDirectionalSwipe(float dx, float dy) {
        swipeDispatched = true;
        if (Math.abs(dx) >= Math.abs(dy)) {
            dispatch(dx > 0 ? RemoteMessages.KEYCODE_DPAD_RIGHT : RemoteMessages.KEYCODE_DPAD_LEFT);
        } else {
            dispatch(dy > 0 ? RemoteMessages.KEYCODE_DPAD_DOWN : RemoteMessages.KEYCODE_DPAD_UP);
        }
    }

    private void dispatch(int keyCode) {
        performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
        if (listener != null) {
            listener.onKey(keyCode, RemoteMessages.DIRECTION_SHORT);
        }
    }
}
