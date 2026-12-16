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
import android.graphics.Rect;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.DisplayMetrics;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Tracks foreground app package, displays virtual mouse cursor + non-intrusive OSD, and injects gestures/text.
 */
public class CompanionAccessibilityService extends AccessibilityService {
    private static final String TAG = "CastHubA11y";
    private static volatile CompanionAccessibilityService instance;
    private static volatile String foregroundPackage = "";

    private static final int CURSOR_SIZE_PX = 80;
    private static final float CURSOR_TIP_OFFSET_PX = 16f;
    private static final long HOVER_DEBOUNCE_MS = 45L;
    private static final long HOVER_MIN_INTERVAL_MS = 90L;

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private WindowManager windowManager;
    private int screenWidth = 1920;
    private int screenHeight = 1080;

    private CursorOverlayView cursorView;
    private WindowManager.LayoutParams cursorParams;
    private float cursorX = 960f;
    private float cursorY = 540f;
    private boolean cursorVisible;
    private long lastHoverEvalMs;
    private final Rect lastHoveredBounds = new Rect();

    private TextView osdView;
    private final Runnable hideCursorRunnable = this::hideCursorOnMain;
    private final Runnable hideOsdRunnable = this::hideOsdOnMain;
    private final Runnable hoverFocusRunnable = this::updateHoverFocusOnMain;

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
        refreshScreenBounds();
        cursorX = screenWidth / 2f;
        cursorY = screenHeight / 2f;
    }

    private void refreshScreenBounds() {
        if (windowManager != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Rect bounds = windowManager.getCurrentWindowMetrics().getBounds();
            if (bounds.width() > 0 && bounds.height() > 0) {
                screenWidth = bounds.width();
                screenHeight = bounds.height();
                return;
            }
        }
        DisplayMetrics dm = getResources().getDisplayMetrics();
        screenWidth = Math.max(dm.widthPixels, 1280);
        screenHeight = Math.max(dm.heightPixels, 720);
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
        if (Looper.myLooper() == Looper.getMainLooper()) {
            return svc.injectTextOnMain(text);
        }
        AtomicBoolean applied = new AtomicBoolean(false);
        CountDownLatch latch = new CountDownLatch(1);
        svc.mainHandler.post(() -> {
            try {
                applied.set(svc.injectTextOnMain(text));
            } finally {
                latch.countDown();
            }
        });
        try {
            latch.await(250L, TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        return applied.get();
    }

    public static boolean performHomeAction() {
        CompanionAccessibilityService svc = instance;
        if (svc == null) return false;
        return svc.performGlobalAction(GLOBAL_ACTION_HOME);
    }

    private void moveCursorOnMain(float dx, float dy) {
        if (windowManager == null) return;
        refreshScreenBounds();
        cursorX = Math.max(4f, Math.min(screenWidth - 4f, cursorX + dx));
        cursorY = Math.max(4f, Math.min(screenHeight - 4f, cursorY + dy));
        ensureCursorOverlayOnMain();
        mainHandler.removeCallbacks(hideCursorRunnable);
        mainHandler.postDelayed(hideCursorRunnable, 5000L);

        long now = SystemClock.uptimeMillis();
        mainHandler.removeCallbacks(hoverFocusRunnable);
        if (now - lastHoverEvalMs >= HOVER_MIN_INTERVAL_MS) {
            updateHoverFocusOnMain();
        } else {
            mainHandler.postDelayed(hoverFocusRunnable, HOVER_DEBOUNCE_MS);
        }
    }

    private void updateHoverFocusOnMain() {
        lastHoverEvalMs = SystemClock.uptimeMillis();
        int x = Math.round(cursorX);
        int y = Math.round(cursorY);
        NodeHit hit = findNodeAtPoint(x, y);
        AccessibilityNodeInfo target = hit.focusable != null ? hit.focusable : hit.clickable;
        if (cursorView != null) {
            cursorView.setHoveringTarget(target != null);
        }
        if (target != null) {
            Rect bounds = new Rect();
            target.getBoundsInScreen(bounds);
            if (!bounds.equals(lastHoveredBounds)) {
                lastHoveredBounds.set(bounds);
                boolean focused = target.performAction(AccessibilityNodeInfo.ACTION_FOCUS);
                Log.d(TAG, "Hover focus at (" + x + "," + y + ") bounds=" + bounds + " ok=" + focused);
            }
        } else {
            lastHoveredBounds.setEmpty();
        }
        hit.recycle();
    }

    private void ensureCursorOverlayOnMain() {
        if (windowManager == null) return;
        int overlayX = Math.round(cursorX - CURSOR_TIP_OFFSET_PX);
        int overlayY = Math.round(cursorY - CURSOR_TIP_OFFSET_PX);

        if (!cursorVisible) {
            cursorView = new CursorOverlayView(this);
            cursorParams = new WindowManager.LayoutParams(
                    CURSOR_SIZE_PX, CURSOR_SIZE_PX,
                    WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                            | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                            | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                            | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                    PixelFormat.TRANSLUCENT);
            cursorParams.gravity = Gravity.TOP | Gravity.START;
            cursorParams.x = overlayX;
            cursorParams.y = overlayY;
            try {
                windowManager.addView(cursorView, cursorParams);
                cursorVisible = true;
            } catch (Exception ignored) {
            }
        } else if (cursorView != null && cursorParams != null) {
            cursorParams.x = overlayX;
            cursorParams.y = overlayY;
            try {
                windowManager.updateViewLayout(cursorView, cursorParams);
            } catch (Exception ignored) {
            }
        }
    }

    private void clickAtCursorOnMain() {
        refreshScreenBounds();
        ensureCursorOverlayOnMain();
        if (cursorView != null) {
            cursorView.triggerClickPulse();
        }
        mainHandler.removeCallbacks(hideCursorRunnable);
        mainHandler.postDelayed(hideCursorRunnable, 5000L);

        int x = Math.round(cursorX);
        int y = Math.round(cursorY);

        NodeHit hit = findNodeAtPoint(x, y);
        if (hit.clickable != null) {
            if (hit.clickable.isFocusable()) {
                hit.clickable.performAction(AccessibilityNodeInfo.ACTION_FOCUS);
            }
            boolean clicked = hit.clickable.performAction(AccessibilityNodeInfo.ACTION_CLICK);
            Log.d(TAG, "Click a11y at (" + x + "," + y + ") clicked=" + clicked
                    + " cls=" + hit.clickable.getClassName());
            if (clicked) {
                hit.recycle();
                return;
            }
        }

        if (hit.focusable != null) {
            hit.focusable.performAction(AccessibilityNodeInfo.ACTION_FOCUS);
        }

        Path p = new Path();
        p.moveTo(cursorX, cursorY);
        p.lineTo(Math.min(screenWidth - 1f, cursorX + 1f), Math.min(screenHeight - 1f, cursorY + 1f));
        GestureDescription.StrokeDescription stroke = new GestureDescription.StrokeDescription(p, 0, 80);
        GestureDescription gesture = new GestureDescription.Builder().addStroke(stroke).build();

        final AccessibilityNodeInfo fallbackNode = hit.focusable != null ? hit.focusable : hit.clickable;
        if (fallbackNode == hit.clickable) {
            hit.clickable = null;
        } else {
            hit.focusable = null;
        }
        hit.recycle();

        boolean dispatched = dispatchGesture(gesture, new GestureResultCallback() {
            @Override
            public void onCancelled(GestureDescription gestureDescription) {
                Log.d(TAG, "Gesture cancelled at (" + x + "," + y + ")");
                tryNodeFallbackClick(fallbackNode);
            }

            @Override
            public void onCompleted(GestureDescription gestureDescription) {
                Log.d(TAG, "Gesture completed at (" + x + "," + y + ")");
                if (fallbackNode != null) {
                    fallbackNode.recycle();
                }
            }
        }, mainHandler);

        if (!dispatched) {
            Log.d(TAG, "Gesture dispatch returned false at (" + x + "," + y + ")");
            tryNodeFallbackClick(fallbackNode);
        }
    }

    private void tryNodeFallbackClick(AccessibilityNodeInfo node) {
        if (node == null) return;
        try {
            node.performAction(AccessibilityNodeInfo.ACTION_FOCUS);
            if (!node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                node.performAction(AccessibilityNodeInfo.ACTION_SELECT);
            }
        } finally {
            node.recycle();
        }
    }

    private NodeHit findNodeAtPoint(int x, int y) {
        NodeHit hit = new NodeHit();
        long maxArea = Math.round(screenWidth * (double) screenHeight * 0.65);
        List<AccessibilityNodeInfo> roots = new ArrayList<>();
        try {
            List<AccessibilityWindowInfo> windows = getWindows();
            if (windows != null && !windows.isEmpty()) {
                List<AccessibilityWindowInfo> sorted = new ArrayList<>(windows);
                Collections.sort(sorted, (a, b) -> Integer.compare(b.getLayer(), a.getLayer()));
                for (AccessibilityWindowInfo w : sorted) {
                    if (w == null) continue;
                    if (w.getType() == AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY) {
                        continue;
                    }
                    AccessibilityNodeInfo root = w.getRoot();
                    if (root == null) continue;
                    CharSequence pkg = root.getPackageName();
                    if (pkg != null && getPackageName().contentEquals(pkg)) {
                        root.recycle();
                        continue;
                    }
                    roots.add(root);
                }
            }
        } catch (Exception ignored) {
        }
        if (roots.isEmpty()) {
            AccessibilityNodeInfo activeRoot = getRootInActiveWindow();
            if (activeRoot != null) {
                CharSequence pkg = activeRoot.getPackageName();
                if (pkg == null || !getPackageName().contentEquals(pkg)) {
                    roots.add(activeRoot);
                } else {
                    activeRoot.recycle();
                }
            }
        }

        Rect bounds = new Rect();
        for (AccessibilityNodeInfo root : roots) {
            searchNodeAtPoint(root, x, y, maxArea, bounds, hit);
            root.recycle();
            if (hit.clickable != null || hit.focusable != null) {
                break;
            }
        }
        return hit;
    }

    private void searchNodeAtPoint(
            AccessibilityNodeInfo node,
            int x,
            int y,
            long maxArea,
            Rect scratch,
            NodeHit hit) {
        if (node == null || !node.isVisibleToUser()) return;
        node.getBoundsInScreen(scratch);
        if (!scratch.contains(x, y)) return;

        long area = (long) Math.max(0, scratch.width()) * Math.max(0, scratch.height());
        CharSequence cls = node.getClassName();
        boolean isWebView = cls != null && cls.toString().contains("WebView");

        if (area > 0 && area <= maxArea && !isWebView && !node.isScrollable()) {
            if (isNodeClickable(node) && area < hit.bestClickableArea) {
                if (hit.clickable != null) {
                    hit.clickable.recycle();
                }
                hit.clickable = AccessibilityNodeInfo.obtain(node);
                hit.bestClickableArea = area;
            }
            if (node.isFocusable() && area < hit.bestFocusableArea) {
                if (hit.focusable != null) {
                    hit.focusable.recycle();
                }
                hit.focusable = AccessibilityNodeInfo.obtain(node);
                hit.bestFocusableArea = area;
            }
        }

        int count = node.getChildCount();
        for (int i = 0; i < count; i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child != null) {
                searchNodeAtPoint(child, x, y, maxArea, scratch, hit);
                child.recycle();
            }
        }
    }

    private static boolean isNodeClickable(AccessibilityNodeInfo node) {
        if (node.isClickable()) return true;
        List<AccessibilityNodeInfo.AccessibilityAction> actions = node.getActionList();
        if (actions != null) {
            for (AccessibilityNodeInfo.AccessibilityAction action : actions) {
                if (action.getId() == AccessibilityNodeInfo.ACTION_CLICK) {
                    return true;
                }
            }
        }
        return false;
    }

    private static final class NodeHit {
        AccessibilityNodeInfo clickable;
        AccessibilityNodeInfo focusable;
        long bestClickableArea = Long.MAX_VALUE;
        long bestFocusableArea = Long.MAX_VALUE;

        void recycle() {
            if (clickable != null) {
                clickable.recycle();
                clickable = null;
            }
            if (focusable != null) {
                focusable.recycle();
                focusable = null;
            }
        }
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
        mainHandler.removeCallbacks(hoverFocusRunnable);
        lastHoveredBounds.setEmpty();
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

    private boolean injectTextOnMain(String text) {
        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) {
            cm.setPrimaryClip(ClipData.newPlainText("CastHub", text));
        }
        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root == null) return false;
        boolean applied = false;
        AccessibilityNodeInfo focused = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT);
        if (focused != null) {
            try {
                if (focused.isEditable()) {
                    Bundle args = new Bundle();
                    args.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text);
                    applied = focused.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args);
                }
            } finally {
                focused.recycle();
            }
        }
        root.recycle();
        return applied;
    }

    private static final class CursorOverlayView extends View {
        private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint pulsePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path pointerPath = new Path();
        private boolean hoveringTarget;
        private boolean clickPulseActive;
        private final Runnable clearPulseRunnable = () -> {
            clickPulseActive = false;
            invalidate();
        };

        CursorOverlayView(Context context) {
            super(context);
            fillPaint.setColor(0xFF56CCF2);
            fillPaint.setStyle(Paint.Style.FILL);
            strokePaint.setColor(Color.WHITE);
            strokePaint.setStyle(Paint.Style.STROKE);
            strokePaint.setStrokeWidth(3f);
            pulsePaint.setColor(0xCCFFFFFF);
            pulsePaint.setStyle(Paint.Style.STROKE);
            pulsePaint.setStrokeWidth(4f);

            float o = CURSOR_TIP_OFFSET_PX;
            pointerPath.moveTo(o, o);
            pointerPath.lineTo(o, o + 44f);
            pointerPath.lineTo(o + 14f, o + 32f);
            pointerPath.lineTo(o + 24f, o + 50f);
            pointerPath.lineTo(o + 32f, o + 46f);
            pointerPath.lineTo(o + 22f, o + 28f);
            pointerPath.lineTo(o + 40f, o + 28f);
            pointerPath.close();
        }

        void setHoveringTarget(boolean hovering) {
            if (this.hoveringTarget != hovering) {
                this.hoveringTarget = hovering;
                fillPaint.setColor(hovering ? 0xFF69F0AE : 0xFF56CCF2);
                invalidate();
            }
        }

        void triggerClickPulse() {
            clickPulseActive = true;
            removeCallbacks(clearPulseRunnable);
            postDelayed(clearPulseRunnable, 180L);
            invalidate();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            if (hoveringTarget && !clickPulseActive) {
                pulsePaint.setColor(0x9969F0AE);
                canvas.drawCircle(CURSOR_TIP_OFFSET_PX, CURSOR_TIP_OFFSET_PX, 9f, pulsePaint);
            }
            if (clickPulseActive) {
                pulsePaint.setColor(0xEEFFFFFF);
                canvas.drawCircle(CURSOR_TIP_OFFSET_PX, CURSOR_TIP_OFFSET_PX, 13f, pulsePaint);
            }
            canvas.drawPath(pointerPath, fillPaint);
            canvas.drawPath(pointerPath, strokePaint);
        }
    }
}
