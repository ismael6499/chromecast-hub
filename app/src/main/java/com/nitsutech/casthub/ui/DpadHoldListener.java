package com.nitsutech.casthub.ui;

import android.annotation.SuppressLint;
import android.os.Handler;
import android.os.Looper;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;

import com.nitsutech.casthub.core.proto.RemoteMessages;

/**
 * Touch listener translating quick taps into SHORT key presses and long holds into START_LONG / END_LONG.
 */
public final class DpadHoldListener implements View.OnTouchListener {
    public interface KeyDispatcher {
        void sendKey(int keyCode, int direction);
    }

    private static final long LONG_PRESS_THRESHOLD_MS = 230L;

    private final int keyCode;
    private final KeyDispatcher dispatcher;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private boolean longStarted;
    private boolean pressed;

    private final Runnable startLongRunnable = new Runnable() {
        @Override
        public void run() {
            if (pressed && !longStarted) {
                longStarted = true;
                dispatcher.sendKey(keyCode, RemoteMessages.DIRECTION_START_LONG);
            }
        }
    };

    public DpadHoldListener(int keyCode, KeyDispatcher dispatcher) {
        this.keyCode = keyCode;
        this.dispatcher = dispatcher;
    }

    @SuppressLint("ClickableViewAccessibility")
    @Override
    public boolean onTouch(View v, MotionEvent event) {
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                pressed = true;
                longStarted = false;
                v.setPressed(true);
                v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
                handler.postDelayed(startLongRunnable, LONG_PRESS_THRESHOLD_MS);
                return true;

            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                handler.removeCallbacks(startLongRunnable);
                v.setPressed(false);
                if (pressed) {
                    pressed = false;
                    if (longStarted) {
                        longStarted = false;
                        dispatcher.sendKey(keyCode, RemoteMessages.DIRECTION_END_LONG);
                    } else if (event.getActionMasked() == MotionEvent.ACTION_UP) {
                        dispatcher.sendKey(keyCode, RemoteMessages.DIRECTION_SHORT);
                    }
                }
                return true;

            default:
                return false;
        }
    }
}
