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
import android.view.animation.LinearInterpolator
import kotlin.math.PI
import kotlin.math.sin

/**
 * Dynamic crimson-red and amber radial aura rendered behind the Ultron portrait.
 * Glows faintly when online and pulses intensely during Listening, Thinking, and Speaking.
 */
class UltronAuraGlowView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private val idleGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val activeGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val eyeSpotPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    private var cx = 0f
    private var cy = 0f
    private var auraRadius = 0f
    private var phase = 0f
    private var activeBlend = 0f
    private var voiceAmplitude = 0f
    private var isActiveState = false

    private val pulseAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = 2800L
        repeatCount = ValueAnimator.INFINITE
        repeatMode = ValueAnimator.RESTART
        interpolator = LinearInterpolator()
        addUpdateListener {
            phase = it.animatedFraction
            invalidate()
        }
    }

    private var blendAnimator: ValueAnimator? = null

    fun setActive(active: Boolean) {
        if (isActiveState == active) return
        isActiveState = active
        pulseAnimator.duration = if (active) 950L else 2800L

        val target = if (active) 1f else 0f
        blendAnimator?.cancel()
        blendAnimator = ValueAnimator.ofFloat(activeBlend, target).apply {
            duration = 320L
            interpolator = DecelerateInterpolator()
            addUpdateListener {
                activeBlend = it.animatedValue as Float
                invalidate()
            }
            start()
        }
        if (!active) {
            voiceAmplitude = 0f
        }
    }

    fun setVoiceAmplitude(amplitude: Float) {
        val clamped = amplitude.coerceIn(0f, 1f)
        voiceAmplitude = voiceAmplitude * 0.5f + clamped * 0.5f
        invalidate()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (!pulseAnimator.isStarted) {
            pulseAnimator.start()
        } else if (pulseAnimator.isPaused) {
            pulseAnimator.resume()
        }
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility == VISIBLE) {
            if (isAttachedToWindow) {
                if (!pulseAnimator.isStarted) pulseAnimator.start() else if (pulseAnimator.isPaused) pulseAnimator.resume()
            }
        } else if (pulseAnimator.isStarted && !pulseAnimator.isPaused) {
            pulseAnimator.pause()
        }
    }

    override fun onDetachedFromWindow() {
        pulseAnimator.cancel()
        blendAnimator?.cancel()
        super.onDetachedFromWindow()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w <= 0 || h <= 0) return

        cx = w * 0.5f
        cy = h * 0.42f
        auraRadius = maxOf(w, h) * 0.54f

        idleGlowPaint.shader = RadialGradient(
            cx, cy, auraRadius,
            intArrayOf(
                Color.argb(120, 255, 30, 45),
                Color.argb(55, 185, 28, 28),
                Color.TRANSPARENT
            ),
            floatArrayOf(0.15f, 0.55f, 1f),
            Shader.TileMode.CLAMP
        )

        activeGlowPaint.shader = RadialGradient(
            cx, cy, auraRadius,
            intArrayOf(
                Color.argb(235, 255, 30, 45),
                Color.argb(155, 255, 77, 77),
                Color.argb(75, 255, 145, 0),
                Color.TRANSPARENT
            ),
            floatArrayOf(0.12f, 0.42f, 0.72f, 1f),
            Shader.TileMode.CLAMP
        )

        eyeSpotPaint.shader = RadialGradient(
            cx, cy, auraRadius * 0.46f,
            intArrayOf(
                Color.argb(180, 255, 145, 0),
                Color.argb(110, 255, 30, 45),
                Color.TRANSPARENT
            ),
            floatArrayOf(0.10f, 0.50f, 1f),
            Shader.TileMode.CLAMP
        )
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (auraRadius <= 0f) return

        val wave = (sin(phase * 2.0 * PI) + 1.0).toFloat() * 0.5f
        val idleScale = 0.95f + wave * 0.06f
        val activeScale = 0.98f + wave * 0.12f + voiceAmplitude * 0.10f
        val scale = idleScale + (activeScale - idleScale) * activeBlend

        canvas.save()
        canvas.scale(scale, scale, cx, cy)
        if (activeBlend < 1f) {
            idleGlowPaint.alpha = ((1f - activeBlend) * (105 + wave * 55)).toInt().coerceIn(0, 255)
            canvas.drawCircle(cx, cy, auraRadius, idleGlowPaint)
        }
        if (activeBlend > 0f) {
            activeGlowPaint.alpha = (activeBlend * (170 + wave * 75 + voiceAmplitude * 35)).toInt().coerceIn(0, 255)
            canvas.drawCircle(cx, cy, auraRadius, activeGlowPaint)
            eyeSpotPaint.alpha = (activeBlend * (120 + wave * 90)).toInt().coerceIn(0, 255)
            canvas.drawCircle(cx, cy, auraRadius * 0.46f, eyeSpotPaint)
        }
        canvas.restore()
    }
}
