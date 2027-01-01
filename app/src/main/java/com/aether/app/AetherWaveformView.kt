package com.aether.app

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import android.util.AttributeSet
import android.view.View
import android.view.animation.LinearInterpolator
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.sin

/**
 * Live crimson ECG / heartbeat-style waveform drawn directly below the cybernetic face HUD.
 * Pulses gently in idle mode and dances dynamically during Listening, Thinking, and Speaking.
 */
class AetherWaveformView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private val baselinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.5f
    }
    private val glowWavePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val coreWavePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    private val wavePath = Path()
    private var phase = 0f
    private var isActive = false
    private var isSpeaking = false
    private var liveAmplitude = 0f

    private val animator = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = 1600L
        repeatCount = ValueAnimator.INFINITE
        repeatMode = ValueAnimator.RESTART
        interpolator = LinearInterpolator()
        addUpdateListener {
            phase = it.animatedFraction
            invalidate()
        }
    }

    fun setMode(active: Boolean, speaking: Boolean) {
        isActive = active
        isSpeaking = speaking
        animator.duration = if (active) 950L else 1900L
        if (!active) {
            liveAmplitude = 0f
        }
        invalidate()
    }

    fun setAudioAmplitude(amplitude: Float) {
        val clamped = amplitude.coerceIn(0f, 1f)
        liveAmplitude = liveAmplitude * 0.45f + clamped * 0.55f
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

        val wf = w.toFloat()
        baselinePaint.shader = LinearGradient(
            0f, 0f, wf, 0f,
            intArrayOf(
                Color.TRANSPARENT,
                Color.argb(65, 255, 30, 45),
                Color.argb(65, 255, 30, 45),
                Color.TRANSPARENT
            ),
            floatArrayOf(0f, 0.20f, 0.80f, 1f),
            Shader.TileMode.CLAMP
        )

        glowWavePaint.strokeWidth = resources.displayMetrics.density * 5.2f
        glowWavePaint.shader = LinearGradient(
            0f, 0f, wf, 0f,
            intArrayOf(
                Color.TRANSPARENT,
                Color.argb(95, 255, 30, 45),
                Color.argb(115, 255, 145, 0),
                Color.argb(95, 255, 30, 45),
                Color.TRANSPARENT
            ),
            floatArrayOf(0f, 0.16f, 0.50f, 0.84f, 1f),
            Shader.TileMode.CLAMP
        )

        coreWavePaint.strokeWidth = resources.displayMetrics.density * 2.0f
        coreWavePaint.shader = LinearGradient(
            0f, 0f, wf, 0f,
            intArrayOf(
                Color.TRANSPARENT,
                Color.rgb(255, 30, 45),
                Color.rgb(255, 145, 0),
                Color.rgb(255, 30, 45),
                Color.TRANSPARENT
            ),
            floatArrayOf(0f, 0.16f, 0.50f, 0.84f, 1f),
            Shader.TileMode.CLAMP
        )
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val midY = h * 0.5f
        canvas.drawLine(0f, midY, w, midY, baselinePaint)

        wavePath.reset()
        val steps = 110
        val maxAmp = h * 0.40f

        for (i in 0..steps) {
            val t = i.toFloat() / steps
            val x = t * w
            val centerEnvelope = exp(-((t - 0.5f) / 0.28f).toDouble().pow(2.0)).toFloat()

            val yOffset = if (!isActive) {
                // Idle subtle sweeping ECG heartbeat spike across the line
                val pulsePos = (phase * 1.35f) - 0.175f
                val dist = t - pulsePos
                val qrsMain = exp(-((dist / 0.018f).toDouble().pow(2.0))).toFloat()
                val qrsDip = exp(-(((dist + 0.022f) / 0.012f).toDouble().pow(2.0))).toFloat()
                val qrsTail = exp(-(((dist - 0.026f) / 0.014f).toDouble().pow(2.0))).toFloat()
                val ecg = (qrsMain * 0.55f - qrsDip * 0.24f - qrsTail * 0.18f) * maxAmp
                val microRipple = sin((t * 10.0 + phase * 2.0) * PI).toFloat() * (maxAmp * 0.04f)
                ecg * centerEnvelope + microRipple * centerEnvelope
            } else {
                // Active dancing ECG / speech audio waveform
                val cadencedAmp = if (isSpeaking) {
                    0.55f + 0.45f * sin(phase * 2.0 * PI * 2.0).toFloat()
                } else {
                    (0.38f + liveAmplitude * 0.62f).coerceIn(0.35f, 1.0f)
                }
                val f1 = sin((t * 16.0 - phase * 4.0) * PI).toFloat()
                val f2 = sin((t * 29.0 + phase * 6.0) * PI).toFloat() * 0.60f
                val f3 = sin((t * 44.0 - phase * 8.0) * PI).toFloat() * 0.35f
                val sharpEcg = ((f1 + f2 + f3) / 1.95f) * maxAmp * cadencedAmp * centerEnvelope
                sharpEcg
            }

            val y = midY - yOffset
            if (i == 0) wavePath.moveTo(x, y) else wavePath.lineTo(x, y)
        }

        canvas.drawPath(wavePath, glowWavePaint)
        canvas.drawPath(wavePath, coreWavePaint)
    }
}
