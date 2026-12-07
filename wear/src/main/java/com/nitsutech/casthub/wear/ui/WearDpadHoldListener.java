package com.nitsutech.casthub.wear.ui;

import android.annotation.SuppressLint;
import android.os.Handler;
import android.os.Looper;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;

import com.nitsutech.casthub.core.proto.RemoteMessages;

/**
 * Wear D-Pad touch listener supporting short clicks and hold-to-repeat long presses.
 */
public final class WearDpadHoldListener implements View.OnTouchListener {
    public interface Dispatcher {
        void onKey(int keyCode, int direction);
    }

    private final int keyCode;
    private final Dispatcher dispatcher;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private boolean pressed;
    private boolean longStarted;

    private final Runnable longRunnable = new Runnable() {
        @Override
        public void run() {
            if (pressed && !longStarted) {
                longStarted = true;
                dispatcher.onKey(keyCode, RemoteMessages.DIRECTION_START_LONG);
            }
        }
    };

    public WearDpadHoldListener(int keyCode, Dispatcher dispatcher) {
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
                handler.postDelayed(longRunnable, 230L);
                return true;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                handler.removeCallbacks(longRunnable);
                v.setPressed(false);
                if (pressed) {
                    pressed = false;
                    if (longStarted) {
                        longStarted = false;
                        dispatcher.onKey(keyCode, RemoteMessages.DIRECTION_END_LONG);
                    } else if (event.getActionMasked() == MotionEvent.ACTION_UP) {
                        dispatcher.onKey(keyCode, RemoteMessages.DIRECTION_SHORT);
                    }
                }
                return true;
            default:
                return false;
        }
    }
}
