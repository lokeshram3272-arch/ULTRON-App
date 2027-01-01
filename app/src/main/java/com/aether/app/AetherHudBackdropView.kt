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
 * Pure AMOLED pitch-black (#000000 / #050507) cybernetic HUD backdrop with subtle crimson edge framing.
 */
class AetherHudBackdropView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private val idleAuraPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val intenseAuraPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val hudBracketPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.6f
    }

    private var intensity = 0f
    private var intensityAnimator: ValueAnimator? = null

    fun setActiveIntensity(active: Boolean) {
        val target = if (active) 1f else 0f
        if (intensity == target) return
        intensityAnimator?.cancel()
        intensityAnimator = ValueAnimator.ofFloat(intensity, target).apply {
            duration = 360L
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

        val cx = w * 0.5f
        val cy = h * 0.36f
        val radius = maxOf(w, h) * 0.48f

        idleAuraPaint.shader = RadialGradient(
            cx, cy, radius,
            intArrayOf(
                Color.argb(38, 255, 30, 45),
                Color.argb(14, 153, 27, 27),
                Color.TRANSPARENT
            ),
            floatArrayOf(0f, 0.45f, 1f),
            Shader.TileMode.CLAMP
        )

        intenseAuraPaint.shader = RadialGradient(
            cx, cy, radius,
            intArrayOf(
                Color.argb(72, 255, 30, 45),
                Color.argb(32, 255, 145, 0),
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

        canvas.drawColor(Color.rgb(0, 0, 0))

        if (intensity < 1f) {
            idleAuraPaint.alpha = ((1f - intensity) * 255).toInt()
            canvas.drawRect(0f, 0f, w, h, idleAuraPaint)
        }
        if (intensity > 0f) {
            intenseAuraPaint.alpha = (intensity * 255).toInt()
            canvas.drawRect(0f, 0f, w, h, intenseAuraPaint)
        }

        // Minimal screen-edge corner HUD brackets
        val pad = resources.displayMetrics.density * 16f
        val len = resources.displayMetrics.density * 14f
        val topY = pad * 3.8f
        val botY = h - pad * 5.0f
        hudBracketPaint.color = Color.argb((42 + intensity * 38).toInt(), 255, 77, 77)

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
