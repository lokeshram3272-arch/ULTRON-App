package com.aether.app

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.util.AttributeSet
import android.view.View
import android.view.animation.DecelerateInterpolator

/**
 * Full-screen deep #03060E holographic HUD backdrop with subtle reticle geometry,
 * micro-grid, and dynamic cyan-to-orange ambient energy aura.
 */
class AetherHudBackdropView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private val coolAuraPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val warmAuraPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val dotGridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(18, 125, 211, 252)
    }
    private val hudLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.2f
        color = Color.argb(28, 0, 229, 255)
    }
    private val hudBracketPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2.0f
        color = Color.argb(55, 0, 229, 255)
    }

    private var gridStep = 56f
    private var warmth = 0f
    private var warmthAnimator: ValueAnimator? = null

    fun setWarmMode(warm: Boolean) {
        val target = if (warm) 1f else 0f
        if (warmth == target) return
        warmthAnimator?.cancel()
        warmthAnimator = ValueAnimator.ofFloat(warmth, target).apply {
            duration = 420L
            interpolator = DecelerateInterpolator()
            addUpdateListener {
                warmth = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    override fun onDetachedFromWindow() {
        warmthAnimator?.cancel()
        super.onDetachedFromWindow()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w <= 0 || h <= 0) return

        gridStep = resources.displayMetrics.density * 26f
        val cx = w * 0.5f
        val cy = h * 0.44f
        val radius = maxOf(w, h) * 0.55f

        coolAuraPaint.shader = RadialGradient(
            cx,
            cy,
            radius,
            intArrayOf(
                Color.argb(54, 0, 229, 255),
                Color.argb(28, 37, 99, 235),
                Color.TRANSPARENT
            ),
            floatArrayOf(0f, 0.45f, 1f),
            Shader.TileMode.CLAMP
        )

        warmAuraPaint.shader = RadialGradient(
            cx,
            cy,
            radius,
            intArrayOf(
                Color.argb(66, 255, 138, 0),
                Color.argb(30, 255, 61, 0),
                Color.TRANSPARENT
            ),
            floatArrayOf(0f, 0.45f, 1f),
            Shader.TileMode.CLAMP
        )
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        canvas.drawColor(Color.rgb(3, 6, 14))

        if (warmth < 1f) {
            coolAuraPaint.alpha = ((1f - warmth) * 255).toInt()
            canvas.drawRect(0f, 0f, w, h, coolAuraPaint)
        }
        if (warmth > 0f) {
            warmAuraPaint.alpha = (warmth * 255).toInt()
            canvas.drawRect(0f, 0f, w, h, warmAuraPaint)
        }

        // Subtle HUD micro-grid
        var y = gridStep * 0.5f
        while (y < h) {
            var x = gridStep * 0.5f
            while (x < w) {
                canvas.drawCircle(x, y, 1.2f, dotGridPaint)
                x += gridStep
            }
            y += gridStep
        }

        // Holographic crosshairs & concentric calibration rings centered behind core
        val cx = w * 0.5f
        val cy = h * 0.44f
        hudLinePaint.color = if (warmth > 0.5f) {
            Color.argb(32, 255, 160, 32)
        } else {
            Color.argb(28, 0, 229, 255)
        }

        canvas.drawLine(0f, cy, w, cy, hudLinePaint)
        canvas.drawLine(cx, h * 0.14f, cx, h * 0.74f, hudLinePaint)
        canvas.drawCircle(cx, cy, minOf(w, h) * 0.38f, hudLinePaint)
        canvas.drawCircle(cx, cy, minOf(w, h) * 0.48f, hudLinePaint)

        // Minimal corner reticle brackets
        val pad = resources.displayMetrics.density * 18f
        val len = resources.displayMetrics.density * 18f
        hudBracketPaint.color = if (warmth > 0.5f) {
            Color.argb(72, 255, 168, 38)
        } else {
            Color.argb(55, 0, 229, 255)
        }
        // Top-left & top-right subtle brackets
        canvas.drawLine(pad, pad * 3.4f, pad + len, pad * 3.4f, hudBracketPaint)
        canvas.drawLine(pad, pad * 3.4f, pad, pad * 3.4f + len, hudBracketPaint)
        canvas.drawLine(w - pad, pad * 3.4f, w - pad - len, pad * 3.4f, hudBracketPaint)
        canvas.drawLine(w - pad, pad * 3.4f, w - pad, pad * 3.4f + len, hudBracketPaint)
    }
}
