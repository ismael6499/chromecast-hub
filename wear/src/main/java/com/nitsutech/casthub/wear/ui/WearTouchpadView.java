package com.nitsutech.casthub.wear.ui;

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
 * Compact circular touchpad for Wear OS translating swipes into DPAD navigation and taps into OK.
 */
public class WearTouchpadView extends View {
    public interface KeyListener {
        void onKey(int keyCode, int direction);
    }

    private static final float SWIPE_STEP_DP = 28f;
    private static final float TAP_SLOP_DP = 10f;

    private final float swipeStepPx;
    private final float tapSlopPx;
    private KeyListener listener;
    private float startX;
    private float startY;
    private float anchorX;
    private float anchorY;
    private boolean moved;

    public WearTouchpadView(Context context) {
        this(context, null);
    }

    public WearTouchpadView(Context context, AttributeSet attrs) {
        super(context, attrs);
        float d = context.getResources().getDisplayMetrics().density;
        swipeStepPx = SWIPE_STEP_DP * d;
        tapSlopPx = TAP_SLOP_DP * d;
    }

    public void setKeyListener(KeyListener listener) {
        this.listener = listener;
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
                moved = false;
                return true;
            case MotionEvent.ACTION_MOVE:
                float dxT = event.getX() - startX;
                float dyT = event.getY() - startY;
                if (!moved && Math.hypot(dxT, dyT) > tapSlopPx) {
                    moved = true;
                }
                if (moved) {
                    float dx = event.getX() - anchorX;
                    float dy = event.getY() - anchorY;
                    if (Math.abs(dx) >= swipeStepPx && Math.abs(dx) >= Math.abs(dy)) {
                        dispatch(dx > 0 ? RemoteMessages.KEYCODE_DPAD_RIGHT : RemoteMessages.KEYCODE_DPAD_LEFT);
                        anchorX = event.getX();
                        anchorY = event.getY();
                    } else if (Math.abs(dy) >= swipeStepPx && Math.abs(dy) > Math.abs(dx)) {
                        dispatch(dy > 0 ? RemoteMessages.KEYCODE_DPAD_DOWN : RemoteMessages.KEYCODE_DPAD_UP);
                        anchorX = event.getX();
                        anchorY = event.getY();
                    }
                }
                return true;
            case MotionEvent.ACTION_UP:
                getParent().requestDisallowInterceptTouchEvent(false);
                if (!moved) {
                    dispatch(RemoteMessages.KEYCODE_DPAD_CENTER);
                }
                return true;
            case MotionEvent.ACTION_CANCEL:
                getParent().requestDisallowInterceptTouchEvent(false);
                return true;
            default:
                return super.onTouchEvent(event);
        }
    }

    private void dispatch(int keyCode) {
        performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
        if (listener != null) {
            listener.onKey(keyCode, RemoteMessages.DIRECTION_SHORT);
        }
    }
}
