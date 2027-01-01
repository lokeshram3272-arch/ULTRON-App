package com.aether.app

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.SweepGradient
import android.util.AttributeSet
import android.view.View
import android.view.animation.LinearInterpolator
import kotlin.math.PI
import kotlin.math.sin

/**
 * Custom futuristic glowing cyan-blue orb with continuous breathing pulse and orbital energy ring.
 */
class AetherOrbView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val corePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val innerHighlightPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(190, 224, 252, 255)
    }

    private val ringBounds = RectF()
    private val ringMatrix = Matrix()
    private var ringShader: SweepGradient? = null

    private var centerX = 0f
    private var centerY = 0f
    private var baseRadius = 0f
    private var phase = 0f
    private var isThinking = false

    private val animator = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = 2400L
        repeatCount = ValueAnimator.INFINITE
        repeatMode = ValueAnimator.RESTART
        interpolator = LinearInterpolator()
        addUpdateListener {
            phase = it.animatedFraction
            invalidate()
        }
    }

    /** Switches between calm idle pulse and faster energized thinking state. */
    fun setThinking(thinking: Boolean) {
        if (isThinking == thinking) return
        isThinking = thinking
        animator.duration = if (thinking) 1100L else 2400L
        invalidate()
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

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w <= 0 || h <= 0) return

        centerX = w / 2f
        centerY = h / 2f
        baseRadius = minOf(w, h) * 0.5f

        val outerGlowRadius = baseRadius * 0.98f
        glowPaint.shader = RadialGradient(
            centerX,
            centerY,
            outerGlowRadius,
            intArrayOf(
                Color.argb(175, 0, 229, 255),
                Color.argb(95, 37, 99, 235),
                Color.argb(25, 79, 70, 229),
                Color.TRANSPARENT
            ),
            floatArrayOf(0.18f, 0.52f, 0.78f, 1f),
            Shader.TileMode.CLAMP
        )

        val coreRadius = baseRadius * 0.46f
        corePaint.shader = RadialGradient(
            centerX - coreRadius * 0.18f,
            centerY - coreRadius * 0.18f,
            coreRadius * 1.1f,
            intArrayOf(
                Color.rgb(224, 252, 255),
                Color.rgb(0, 212, 255),
                Color.rgb(37, 99, 235),
                Color.rgb(17, 28, 58)
            ),
            floatArrayOf(0f, 0.42f, 0.80f, 1f),
            Shader.TileMode.CLAMP
        )

        val ringRadius = baseRadius * 0.68f
        ringBounds.set(
            centerX - ringRadius,
            centerY - ringRadius,
            centerX + ringRadius,
            centerY + ringRadius
        )
        ringPaint.strokeWidth = (baseRadius * 0.09f).coerceAtLeast(2.2f)
        ringShader = SweepGradient(
            centerX,
            centerY,
            intArrayOf(
                Color.TRANSPARENT,
                Color.argb(210, 0, 229, 255),
                Color.argb(220, 99, 102, 241),
                Color.TRANSPARENT
            ),
            floatArrayOf(0.0f, 0.35f, 0.70f, 1.0f)
        )
        ringPaint.shader = ringShader
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (baseRadius <= 0f) return

        val wave = (sin(phase * 2.0 * PI) + 1.0).toFloat() * 0.5f
        val pulseScale = if (isThinking) 0.88f + wave * 0.16f else 0.90f + wave * 0.10f

        glowPaint.alpha = if (isThinking) (175 + (wave * 80).toInt()) else (130 + (wave * 70).toInt())
        canvas.save()
        canvas.scale(pulseScale, pulseScale, centerX, centerY)
        canvas.drawCircle(centerX, centerY, baseRadius * 0.96f, glowPaint)
        canvas.restore()

        ringShader?.let { shader ->
            ringMatrix.setRotate(phase * 360f, centerX, centerY)
            shader.setLocalMatrix(ringMatrix)
        }
        ringPaint.alpha = if (isThinking) 245 else 185
        canvas.drawArc(ringBounds, 0f, 360f, false, ringPaint)

        val coreScale = 0.95f + wave * (if (isThinking) 0.10f else 0.06f)
        canvas.save()
        canvas.scale(coreScale, coreScale, centerX, centerY)
        canvas.drawCircle(centerX, centerY, baseRadius * 0.46f, corePaint)
        canvas.drawCircle(
            centerX - baseRadius * 0.12f,
            centerY - baseRadius * 0.12f,
            baseRadius * 0.10f,
            innerHighlightPaint
        )
        canvas.restore()
    }
}
