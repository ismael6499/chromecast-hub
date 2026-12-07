package com.nitsutech.casthub.tv.service;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.DisplayMetrics;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.TextView;

/**
 * Tracks foreground app package, displays virtual mouse cursor + non-intrusive OSD, and injects gestures/text.
 */
public class CompanionAccessibilityService extends AccessibilityService {
    private static volatile CompanionAccessibilityService instance;
    private static volatile String foregroundPackage = "";

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private WindowManager windowManager;
    private int screenWidth = 1920;
    private int screenHeight = 1080;

    private CursorOverlayView cursorView;
    private WindowManager.LayoutParams cursorParams;
    private float cursorX = 960f;
    private float cursorY = 540f;
    private boolean cursorVisible;

    private TextView osdView;
    private final Runnable hideCursorRunnable = this::hideCursorOnMain;
    private final Runnable hideOsdRunnable = this::hideOsdOnMain;

    public static boolean isConnected() {
        return instance != null;
    }

    public static String getForegroundPackage() {
        return foregroundPackage;
    }

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        instance = this;
        if (getApplication() instanceof com.nitsutech.casthub.tv.CompanionApp) {
            ((com.nitsutech.casthub.tv.CompanionApp) getApplication()).startCompanionService();
        }
        windowManager = (WindowManager) getSystemService(Context.WINDOW_SERVICE);
        DisplayMetrics dm = getResources().getDisplayMetrics();
        screenWidth = Math.max(dm.widthPixels, 1280);
        screenHeight = Math.max(dm.heightPixels, 720);
        cursorX = screenWidth / 2f;
        cursorY = screenHeight / 2f;
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        if (event == null) return;
        if (event.getEventType() == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
                && event.getPackageName() != null) {
            String pkg = event.getPackageName().toString();
            if (!pkg.equals(getPackageName())
                    && !pkg.contains("systemui")
                    && !pkg.contains("inputmethod")) {
                foregroundPackage = pkg;
            }
        }
    }

    @Override
    public void onInterrupt() {
    }

    @Override
    public void onDestroy() {
        hideCursorOnMain();
        hideOsdOnMain();
        if (instance == this) {
            instance = null;
        }
        super.onDestroy();
    }

    public static boolean moveCursor(float dx, float dy) {
        CompanionAccessibilityService svc = instance;
        if (svc == null) return false;
        svc.mainHandler.post(() -> svc.moveCursorOnMain(dx, dy));
        return true;
    }

    public static boolean clickAtCursor() {
        CompanionAccessibilityService svc = instance;
        if (svc == null) return false;
        svc.mainHandler.post(svc::clickAtCursorOnMain);
        return true;
    }

    public static boolean scrollAtCursor(float dy) {
        CompanionAccessibilityService svc = instance;
        if (svc == null) return false;
        svc.mainHandler.post(() -> svc.scrollAtCursorOnMain(dy));
        return true;
    }

    public static void hideCursor() {
        CompanionAccessibilityService svc = instance;
        if (svc != null) {
            svc.mainHandler.post(svc::hideCursorOnMain);
        }
    }

    public static boolean showOsd(String message) {
        CompanionAccessibilityService svc = instance;
        if (svc == null || message == null || message.trim().isEmpty()) return false;
        svc.mainHandler.post(() -> svc.showOsdOnMain(message.trim()));
        return true;
    }

    public static boolean injectText(String text) {
        CompanionAccessibilityService svc = instance;
        if (svc == null || text == null) return false;
        svc.mainHandler.post(() -> svc.injectTextOnMain(text));
        return true;
    }

    public static boolean performHomeAction() {
        CompanionAccessibilityService svc = instance;
        if (svc == null) return false;
        return svc.performGlobalAction(GLOBAL_ACTION_HOME);
    }

    private void moveCursorOnMain(float dx, float dy) {
        if (windowManager == null) return;
        cursorX = Math.max(12f, Math.min(screenWidth - 24f, cursorX + dx));
        cursorY = Math.max(12f, Math.min(screenHeight - 24f, cursorY + dy));

        if (!cursorVisible) {
            cursorView = new CursorOverlayView(this);
            cursorParams = new WindowManager.LayoutParams(
                    64, 64,
                    WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                            | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                            | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                    PixelFormat.TRANSLUCENT);
            cursorParams.gravity = Gravity.TOP | Gravity.START;
            cursorParams.x = Math.round(cursorX);
            cursorParams.y = Math.round(cursorY);
            try {
                windowManager.addView(cursorView, cursorParams);
                cursorVisible = true;
            } catch (Exception ignored) {
            }
        } else if (cursorView != null && cursorParams != null) {
            cursorParams.x = Math.round(cursorX);
            cursorParams.y = Math.round(cursorY);
            try {
                windowManager.updateViewLayout(cursorView, cursorParams);
            } catch (Exception ignored) {
            }
        }
        mainHandler.removeCallbacks(hideCursorRunnable);
        mainHandler.postDelayed(hideCursorRunnable, 5000L);
    }

    private void clickAtCursorOnMain() {
        Path p = new Path();
        p.moveTo(cursorX, cursorY);
        GestureDescription.StrokeDescription stroke = new GestureDescription.StrokeDescription(p, 0, 50);
        dispatchGesture(new GestureDescription.Builder().addStroke(stroke).build(), null, null);
        mainHandler.removeCallbacks(hideCursorRunnable);
        mainHandler.postDelayed(hideCursorRunnable, 5000L);
    }

    private void scrollAtCursorOnMain(float dy) {
        float endY = Math.max(40f, Math.min(screenHeight - 40f, cursorY + dy));
        Path p = new Path();
        p.moveTo(cursorX, cursorY);
        p.lineTo(cursorX, endY);
        GestureDescription.StrokeDescription stroke = new GestureDescription.StrokeDescription(p, 0, 220);
        dispatchGesture(new GestureDescription.Builder().addStroke(stroke).build(), null, null);
    }

    private void hideCursorOnMain() {
        mainHandler.removeCallbacks(hideCursorRunnable);
        if (cursorVisible && cursorView != null && windowManager != null) {
            try {
                windowManager.removeViewImmediate(cursorView);
            } catch (Exception ignored) {
            }
        }
        cursorView = null;
        cursorVisible = false;
    }

    private void showOsdOnMain(String message) {
        if (windowManager == null) return;
        hideOsdOnMain();

        TextView tv = new TextView(this);
        tv.setText(message);
        tv.setTextColor(Color.WHITE);
        tv.setTextSize(16f);
        tv.setPadding(36, 20, 36, 20);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0xE6161B24);
        bg.setCornerRadius(32f);
        bg.setStroke(2, 0xFF56CCF2);
        tv.setBackground(bg);

        WindowManager.LayoutParams params = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
                PixelFormat.TRANSLUCENT);
        params.gravity = Gravity.TOP | Gravity.END;
        params.x = 48;
        params.y = 48;

        try {
            windowManager.addView(tv, params);
            osdView = tv;
            mainHandler.postDelayed(hideOsdRunnable, 3500L);
        } catch (Exception ignored) {
        }
    }

    private void hideOsdOnMain() {
        mainHandler.removeCallbacks(hideOsdRunnable);
        if (osdView != null && windowManager != null) {
            try {
                windowManager.removeViewImmediate(osdView);
            } catch (Exception ignored) {
            }
            osdView = null;
        }
    }

    private void injectTextOnMain(String text) {
        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) {
            cm.setPrimaryClip(ClipData.newPlainText("CastHub", text));
        }
        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root == null) return;
        AccessibilityNodeInfo focused = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT);
        if (focused != null && focused.isEditable()) {
            Bundle args = new Bundle();
            args.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text);
            focused.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args);
            focused.recycle();
        }
        root.recycle();
    }

    private static final class CursorOverlayView extends View {
        private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path pointerPath = new Path();

        CursorOverlayView(Context context) {
            super(context);
            fillPaint.setColor(0xFF56CCF2);
            fillPaint.setStyle(Paint.Style.FILL);
            strokePaint.setColor(Color.WHITE);
            strokePaint.setStyle(Paint.Style.STROKE);
            strokePaint.setStrokeWidth(3f);

            pointerPath.moveTo(4f, 4f);
            pointerPath.lineTo(4f, 48f);
            pointerPath.lineTo(18f, 36f);
            pointerPath.lineTo(28f, 54f);
            pointerPath.lineTo(36f, 50f);
            pointerPath.lineTo(26f, 32f);
            pointerPath.lineTo(44f, 32f);
            pointerPath.close();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            canvas.drawPath(pointerPath, fillPaint);
            canvas.drawPath(pointerPath, strokePaint);
        }
    }
}
