package com.nitsutech.casthub.ui;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Shader;
import android.util.AttributeSet;
import android.view.View;
import android.view.animation.DecelerateInterpolator;

/**
 * Draws a smooth vertical fill bar from bottom to top inside the clipped volume rocker capsule.
 */
public class VolumeLevelFillView extends View {
    private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint edgePaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    private float targetFraction;
    private float animatedFraction;
    private boolean muted;
    private ValueAnimator animator;
    private int lastGradientHeight = -1;
    private boolean lastGradientMuted;

    public VolumeLevelFillView(Context context) {
        this(context, null);
    }

    public VolumeLevelFillView(Context context, AttributeSet attrs) {
        super(context, attrs);
        edgePaint.setStrokeWidth(context.getResources().getDisplayMetrics().density * 1.5f);
    }

    public void setVolume(int level, int max, boolean isMuted) {
        float next = (max > 0 && level >= 0)
                ? Math.max(0f, Math.min(1f, level / (float) max))
                : 0f;
        if (Math.abs(next - targetFraction) < 0.005f && isMuted == muted) {
            return;
        }
        targetFraction = next;
        muted = isMuted;
        lastGradientHeight = -1;

        if (animator != null) {
            animator.cancel();
        }
        animator = ValueAnimator.ofFloat(animatedFraction, targetFraction);
        animator.setDuration(180L);
        animator.setInterpolator(new DecelerateInterpolator());
        animator.addUpdateListener(a -> {
            animatedFraction = (float) a.getAnimatedValue();
            invalidate();
        });
        animator.start();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        if (animatedFraction <= 0.005f) {
            return;
        }
        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0) {
            return;
        }
        float top = h * (1f - animatedFraction);
        if (lastGradientHeight != h || lastGradientMuted != muted) {
            int topColor = muted ? Color.parseColor("#64748B") : Color.parseColor("#6EC5E9");
            int midColor = muted ? Color.parseColor("#475569") : Color.parseColor("#4285B4");
            int bottomColor = muted ? Color.parseColor("#334155") : Color.parseColor("#2B6296");
            fillPaint.setShader(new LinearGradient(
                    0f, 0f, 0f, h,
                    new int[]{topColor, midColor, bottomColor},
                    new float[]{0f, 0.45f, 1f},
                    Shader.TileMode.CLAMP));
            edgePaint.setColor(muted ? Color.parseColor("#94A3B8") : Color.parseColor("#9BE2FF"));
            lastGradientHeight = h;
            lastGradientMuted = muted;
        }
        canvas.drawRect(0f, top, w, h, fillPaint);
        canvas.drawLine(0f, top, w, top, edgePaint);
    }
}
