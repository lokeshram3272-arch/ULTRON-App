package com.aether.app

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.util.AttributeSet
import android.view.View
import android.view.animation.LinearInterpolator
import kotlin.math.PI
import kotlin.math.sin

/**
 * Glowing three-dot crimson/amber wave indicator displayed inside the "Soch raha hoon..." bubble.
 */
class ThinkingDotsView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private val dotColors = intArrayOf(
        Color.rgb(255, 30, 45),
        Color.rgb(255, 77, 77),
        Color.rgb(255, 145, 0)
    )

    private val haloPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var phase = 0f

    private val animator = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = 1000L
        repeatCount = ValueAnimator.INFINITE
        repeatMode = ValueAnimator.RESTART
        interpolator = LinearInterpolator()
        addUpdateListener {
            phase = it.animatedFraction
            invalidate()
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (!animator.isStarted) {
            animator.start()
        } else if (animator.isPaused) {
            animator.resume()
        }
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility == VISIBLE) {
            if (isAttachedToWindow) {
                if (!animator.isStarted) animator.start() else if (animator.isPaused) animator.resume()
            }
        } else if (animator.isStarted && !animator.isPaused) {
            animator.pause()
        }
    }

    override fun onDetachedFromWindow() {
        animator.cancel()
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (width <= 0 || height <= 0) return

        val cy = height / 2f
        val baseRadius = (height * 0.19f).coerceAtLeast(3f)
        val spacing = width / 3f

        for (i in 0 until 3) {
            val shifted = (phase + i * 0.22f) % 1f
            val wave = (sin(shifted * 2.0 * PI) + 1.0).toFloat() * 0.5f
            val radius = baseRadius * (0.72f + wave * 0.48f)
            val cx = spacing * (i + 0.5f)
            val color = dotColors[i]

            haloPaint.color = color
            haloPaint.alpha = (35 + wave * 75).toInt()
            canvas.drawCircle(cx, cy, radius * 1.9f, haloPaint)

            dotPaint.color = color
            dotPaint.alpha = (115 + wave * 140).toInt()
            canvas.drawCircle(cx, cy, radius, dotPaint)
        }
    }
}
