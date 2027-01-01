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
 * Pure AMOLED #050507 cybernetic HUD backdrop with subtle crimson/amber aura and edge framing lines.
 */
class AetherHudBackdropView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private val idleAuraPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val intenseAuraPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val dotGridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(15, 255, 77, 77)
    }
    private val hudLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.1f
    }
    private val hudBracketPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.8f
    }

    private var gridStep = 56f
    private var intensity = 0f
    private var intensityAnimator: ValueAnimator? = null

    fun setActiveIntensity(active: Boolean) {
        val target = if (active) 1f else 0f
        if (intensity == target) return
        intensityAnimator?.cancel()
        intensityAnimator = ValueAnimator.ofFloat(intensity, target).apply {
            duration = 380L
            interpolator = DecelerateInterpolator()
            addUpdateListener {
                intensity = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    override fun onDetachedFromWindow() {
        intensityAnimator?.cancel()
        super.onDetachedFromWindow()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w <= 0 || h <= 0) return

        gridStep = resources.displayMetrics.density * 28f
        val cx = w * 0.5f
        val cy = h * 0.40f
        val radius = maxOf(w, h) * 0.52f

        idleAuraPaint.shader = RadialGradient(
            cx, cy, radius,
            intArrayOf(
                Color.argb(46, 255, 30, 45),
                Color.argb(20, 153, 27, 27),
                Color.TRANSPARENT
            ),
            floatArrayOf(0f, 0.45f, 1f),
            Shader.TileMode.CLAMP
        )

        intenseAuraPaint.shader = RadialGradient(
            cx, cy, radius,
            intArrayOf(
                Color.argb(72, 255, 30, 45),
                Color.argb(38, 255, 145, 0),
                Color.TRANSPARENT
            ),
            floatArrayOf(0f, 0.46f, 1f),
            Shader.TileMode.CLAMP
        )
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        // Pure AMOLED pitch-black base (#050507)
        canvas.drawColor(Color.rgb(5, 5, 7))

        if (intensity < 1f) {
            idleAuraPaint.alpha = ((1f - intensity) * 255).toInt()
            canvas.drawRect(0f, 0f, w, h, idleAuraPaint)
        }
        if (intensity > 0f) {
            intenseAuraPaint.alpha = (intensity * 255).toInt()
            canvas.drawRect(0f, 0f, w, h, intenseAuraPaint)
        }

        // Subtle crimson cyber micro-grid
        var y = gridStep * 0.5f
        while (y < h) {
            var x = gridStep * 0.5f
            while (x < w) {
                canvas.drawCircle(x, y, 1.1f, dotGridPaint)
                x += gridStep
            }
            y += gridStep
        }

        // Subtle HUD crosshairs & outer scanner arc
        val cx = w * 0.5f
        val cy = h * 0.40f
        hudLinePaint.color = Color.argb((22 + intensity * 20).toInt(), 255, 45, 60)
        canvas.drawLine(0f, cy, w, cy, hudLinePaint)
        canvas.drawLine(cx, h * 0.12f, cx, h * 0.72f, hudLinePaint)
        canvas.drawCircle(cx, cy, minOf(w, h) * 0.39f, hudLinePaint)

        // Subtle screen-edge corner HUD brackets
        val pad = resources.displayMetrics.density * 16f
        val len = resources.displayMetrics.density * 16f
        val topY = pad * 4.0f
        val botY = h - pad * 5.2f
        hudBracketPaint.color = Color.argb((48 + intensity * 38).toInt(), 255, 77, 77)

        canvas.drawLine(pad, topY, pad + len, topY, hudBracketPaint)
        canvas.drawLine(pad, topY, pad, topY + len, hudBracketPaint)
        canvas.drawLine(w - pad, topY, w - pad - len, topY, hudBracketPaint)
        canvas.drawLine(w - pad, topY, w - pad, topY + len, hudBracketPaint)

        canvas.drawLine(pad, botY, pad + len, botY, hudBracketPaint)
        canvas.drawLine(pad, botY, pad, botY - len, hudBracketPaint)
        canvas.drawLine(w - pad, botY, w - pad - len, botY, hudBracketPaint)
        canvas.drawLine(w - pad, botY, w - pad, botY - len, hudBracketPaint)
    }
}
