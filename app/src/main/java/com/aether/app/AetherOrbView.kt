package com.aether.app

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.SweepGradient
import android.util.AttributeSet
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.view.animation.LinearInterpolator
import kotlin.math.PI
import kotlin.math.sin

/**
 * Interactive 3D-like pulsing AI Core orb with multi-orbital energy rings and tap shockwave.
 * Speeds up dynamically when [setThinking] is active and pulses softly when Online.
 */
class AetherOrbView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val corePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
    }
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val outerDashedPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val innerHighlightPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(215, 232, 253, 255)
    }
    private val ripplePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
    }

    private val innerRingBounds = RectF()
    private val outerRingBounds = RectF()
    private val ringMatrix = Matrix()
    private val outerMatrix = Matrix()

    private var innerRingShader: SweepGradient? = null
    private var outerRingShader: SweepGradient? = null

    private var centerX = 0f
    private var centerY = 0f
    private var baseRadius = 0f
    private var phase = 0f
    private var tapPulseFraction = 0f
    private var isThinking = false

    private val animator = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = IDLE_DURATION_MS
        repeatCount = ValueAnimator.INFINITE
        repeatMode = ValueAnimator.RESTART
        interpolator = LinearInterpolator()
        addUpdateListener {
            phase = it.animatedFraction
            invalidate()
        }
    }

    private var tapAnimator: ValueAnimator? = null

    /** Switches between calm soft glow (Online) and high-energy faster rotation (Thinking...). */
    fun setThinking(thinking: Boolean) {
        if (isThinking == thinking) return
        isThinking = thinking
        animator.duration = if (thinking) THINKING_DURATION_MS else IDLE_DURATION_MS
        invalidate()
    }

    /** Triggers an expanding energy shockwave when the user taps the AI Core orb. */
    fun triggerTapPulse() {
        tapAnimator?.cancel()
        tapAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 620L
            interpolator = DecelerateInterpolator()
            addUpdateListener {
                tapPulseFraction = it.animatedFraction
                invalidate()
            }
            start()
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
        tapAnimator?.cancel()
        super.onDetachedFromWindow()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w <= 0 || h <= 0) return

        centerX = w / 2f
        centerY = h / 2f
        baseRadius = minOf(w, h) * 0.5f

        glowPaint.shader = RadialGradient(
            centerX,
            centerY,
            baseRadius * 0.98f,
            intArrayOf(
                Color.argb(180, 0, 229, 255),
                Color.argb(105, 37, 99, 235),
                Color.argb(55, 139, 92, 246),
                Color.TRANSPARENT
            ),
            floatArrayOf(0.15f, 0.48f, 0.76f, 1f),
            Shader.TileMode.CLAMP
        )

        val coreRadius = baseRadius * 0.44f
        corePaint.shader = RadialGradient(
            centerX - coreRadius * 0.28f,
            centerY - coreRadius * 0.28f,
            coreRadius * 1.25f,
            intArrayOf(
                Color.rgb(232, 253, 255),
                Color.rgb(0, 212, 255),
                Color.rgb(37, 99, 235),
                Color.rgb(30, 27, 75)
            ),
            floatArrayOf(0f, 0.36f, 0.74f, 1f),
            Shader.TileMode.CLAMP
        )

        rimPaint.strokeWidth = (baseRadius * 0.04f).coerceAtLeast(1.5f)
        rimPaint.shader = SweepGradient(
            centerX,
            centerY,
            intArrayOf(
                Color.argb(200, 165, 243, 252),
                Color.argb(140, 139, 92, 246),
                Color.argb(60, 37, 99, 235),
                Color.argb(200, 165, 243, 252)
            ),
            null
        )

        val innerRingRadius = baseRadius * 0.62f
        innerRingBounds.set(
            centerX - innerRingRadius,
            centerY - innerRingRadius,
            centerX + innerRingRadius,
            centerY + innerRingRadius
        )
        ringPaint.strokeWidth = (baseRadius * 0.075f).coerceAtLeast(2.2f)
        innerRingShader = SweepGradient(
            centerX,
            centerY,
            intArrayOf(
                Color.TRANSPARENT,
                Color.argb(225, 0, 229, 255),
                Color.argb(230, 139, 92, 246),
                Color.TRANSPARENT
            ),
            floatArrayOf(0.0f, 0.38f, 0.72f, 1.0f)
        )
        ringPaint.shader = innerRingShader

        val outerRingRadius = baseRadius * 0.80f
        outerRingBounds.set(
            centerX - outerRingRadius,
            centerY - outerRingRadius,
            centerX + outerRingRadius,
            centerY + outerRingRadius
        )
        outerDashedPaint.strokeWidth = (baseRadius * 0.045f).coerceAtLeast(1.5f)
        outerDashedPaint.pathEffect = DashPathEffect(
            floatArrayOf(baseRadius * 0.24f, baseRadius * 0.16f),
            0f
        )
        outerRingShader = SweepGradient(
            centerX,
            centerY,
            intArrayOf(
                Color.argb(30, 56, 189, 248),
                Color.argb(190, 56, 189, 248),
                Color.argb(190, 168, 85, 247),
                Color.argb(30, 56, 189, 248)
            ),
            null
        )
        outerDashedPaint.shader = outerRingShader
        ripplePaint.strokeWidth = (baseRadius * 0.055f).coerceAtLeast(1.8f)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (baseRadius <= 0f) return

        val wave = (sin(phase * 2.0 * PI) + 1.0).toFloat() * 0.5f
        val haloScale = if (isThinking) 0.88f + wave * 0.16f else 0.90f + wave * 0.09f

        // Ambient 3D halo
        glowPaint.alpha = if (isThinking) (185 + (wave * 70).toInt()) else (120 + (wave * 60).toInt())
        canvas.save()
        canvas.scale(haloScale, haloScale, centerX, centerY)
        canvas.drawCircle(centerX, centerY, baseRadius * 0.96f, glowPaint)
        canvas.restore()

        // Counter-rotating outer HUD telemetry ring
        outerRingShader?.let { shader ->
            outerMatrix.setRotate(-phase * 360f, centerX, centerY)
            shader.setLocalMatrix(outerMatrix)
        }
        outerDashedPaint.alpha = if (isThinking) 245 else 155
        canvas.drawArc(outerRingBounds, 0f, 360f, false, outerDashedPaint)

        // Forward-rotating inner plasma ring
        innerRingShader?.let { shader ->
            ringMatrix.setRotate(phase * 360f, centerX, centerY)
            shader.setLocalMatrix(ringMatrix)
        }
        ringPaint.alpha = if (isThinking) 250 else 190
        canvas.drawArc(innerRingBounds, 0f, 360f, false, ringPaint)

        // 3D core sphere + specular highlight + subtle rim light
        val coreScale = 0.94f + wave * (if (isThinking) 0.10f else 0.05f)
        canvas.save()
        canvas.scale(coreScale, coreScale, centerX, centerY)
        val coreRadius = baseRadius * 0.44f
        canvas.drawCircle(centerX, centerY, coreRadius, corePaint)
        canvas.drawCircle(centerX, centerY, coreRadius, rimPaint)
        canvas.drawCircle(
            centerX - baseRadius * 0.13f,
            centerY - baseRadius * 0.13f,
            baseRadius * 0.09f,
            innerHighlightPaint
        )
        canvas.restore()

        // Tap shockwave ripple
        if (tapPulseFraction > 0f && tapPulseFraction < 1f) {
            val rippleRadius = baseRadius * (0.45f + tapPulseFraction * 0.52f)
            ripplePaint.color = Color.argb(
                ((1f - tapPulseFraction) * 210).toInt(),
                0,
                229,
                255
            )
            canvas.drawCircle(centerX, centerY, rippleRadius, ripplePaint)
        }
    }

    private companion object {
        const val IDLE_DURATION_MS = 2600L
        const val THINKING_DURATION_MS = 950L
    }
}
