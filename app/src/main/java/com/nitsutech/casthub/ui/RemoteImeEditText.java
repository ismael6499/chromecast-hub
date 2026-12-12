package com.nitsutech.casthub.ui;

import android.content.Context;
import android.util.AttributeSet;
import android.view.KeyEvent;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;
import android.view.inputmethod.InputConnectionWrapper;
import android.widget.EditText;

public class RemoteImeEditText extends EditText {
    private Runnable emptyBackspaceListener;

    public RemoteImeEditText(Context context, AttributeSet attrs) {
        super(context, attrs);
    }

    public void setEmptyBackspaceListener(Runnable listener) {
        emptyBackspaceListener = listener;
    }

    @Override
    public InputConnection onCreateInputConnection(EditorInfo outAttrs) {
        InputConnection target = super.onCreateInputConnection(outAttrs);
        if (target == null) {
            return null;
        }
        return new InputConnectionWrapper(target, true) {
            private boolean deleteFromRemoteIfEmpty() {
                if (length() != 0) {
                    return false;
                }
                if (emptyBackspaceListener != null) {
                    emptyBackspaceListener.run();
                }
                return true;
            }

            @Override
            public boolean deleteSurroundingText(int beforeLength, int afterLength) {
                if (beforeLength > 0 && deleteFromRemoteIfEmpty()) {
                    return true;
                }
                return super.deleteSurroundingText(beforeLength, afterLength);
            }

            @Override
            public boolean deleteSurroundingTextInCodePoints(int beforeLength, int afterLength) {
                if (beforeLength > 0 && deleteFromRemoteIfEmpty()) {
                    return true;
                }
                return super.deleteSurroundingTextInCodePoints(beforeLength, afterLength);
            }

            @Override
            public boolean sendKeyEvent(KeyEvent event) {
                if (event.getKeyCode() == KeyEvent.KEYCODE_DEL
                        && event.getAction() == KeyEvent.ACTION_DOWN
                        && deleteFromRemoteIfEmpty()) {
                    return true;
                }
                return super.sendKeyEvent(event);
            }
        };
    }
}
