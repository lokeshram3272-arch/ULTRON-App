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
import kotlin.math.cos
import kotlin.math.sin

/**
 * Full-scale rotating holographic AI Core orb with orbiting rings, tick markers,
 * live voice-reactive amplitude, and smooth Electric Blue/Cyan <-> Fiery Orange/Gold transitions.
 */
class AetherOrbView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    enum class CoreState {
        ONLINE,
        LISTENING,
        THINKING,
        SPEAKING
    }

    private val coolGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val warmGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val coolCorePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val warmCorePaint = Paint(Paint.ANTI_ALIAS_FLAG)

    private val coolRimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val warmRimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }

    private val coolInnerRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val warmInnerRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }

    private val coolDashedRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val warmDashedRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }

    private val tickPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val highlightPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ripplePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }

    private val innerRingBounds = RectF()
    private val middleRingBounds = RectF()
    private val innerMatrix = Matrix()
    private val middleMatrix = Matrix()

    private var coolInnerShader: SweepGradient? = null
    private var warmInnerShader: SweepGradient? = null
    private var coolMiddleShader: SweepGradient? = null
    private var warmMiddleShader: SweepGradient? = null

    private var centerX = 0f
    private var centerY = 0f
    private var baseRadius = 0f
    private var phase = 0f
    private var warmth = 0f
    private var voiceLevel = 0f
    private var tapPulseFraction = 0f
    private var currentState = CoreState.ONLINE

    private val spinAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = DURATION_ONLINE_MS
        repeatCount = ValueAnimator.INFINITE
        repeatMode = ValueAnimator.RESTART
        interpolator = LinearInterpolator()
        addUpdateListener {
            phase = it.animatedFraction
            invalidate()
        }
    }

    private var warmthAnimator: ValueAnimator? = null
    private var tapAnimator: ValueAnimator? = null

    fun setState(state: CoreState) {
        if (currentState == state) return
        currentState = state

        spinAnimator.duration = when (state) {
            CoreState.ONLINE -> DURATION_ONLINE_MS
            CoreState.LISTENING -> DURATION_LISTENING_MS
            CoreState.THINKING -> DURATION_THINKING_MS
            CoreState.SPEAKING -> DURATION_SPEAKING_MS
        }

        val targetWarmth = if (state == CoreState.ONLINE) 0f else 1f
        if (warmth != targetWarmth) {
            warmthAnimator?.cancel()
            warmthAnimator = ValueAnimator.ofFloat(warmth, targetWarmth).apply {
                duration = 420L
                interpolator = DecelerateInterpolator()
                addUpdateListener {
                    warmth = it.animatedValue as Float
                    invalidate()
                }
                start()
            }
        }
        if (state == CoreState.ONLINE) {
            voiceLevel = 0f
        }
    }

    fun setVoiceAmplitude(amplitude: Float) {
        val clamped = amplitude.coerceIn(0f, 1f)
        voiceLevel = voiceLevel * 0.55f + clamped * 0.45f
        invalidate()
    }

    fun triggerTapPulse() {
        tapAnimator?.cancel()
        tapAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 650L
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
        if (!spinAnimator.isStarted) {
            spinAnimator.start()
        } else if (spinAnimator.isPaused) {
            spinAnimator.resume()
        }
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility == VISIBLE) {
            if (isAttachedToWindow) {
                if (!spinAnimator.isStarted) spinAnimator.start() else if (spinAnimator.isPaused) spinAnimator.resume()
            }
        } else if (spinAnimator.isStarted && !spinAnimator.isPaused) {
            spinAnimator.pause()
        }
    }

    override fun onDetachedFromWindow() {
        spinAnimator.cancel()
        warmthAnimator?.cancel()
        tapAnimator?.cancel()
        super.onDetachedFromWindow()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w <= 0 || h <= 0) return

        centerX = w / 2f
        centerY = h / 2f
        baseRadius = minOf(w, h) * 0.5f

        coolGlowPaint.shader = RadialGradient(
            centerX, centerY, baseRadius * 0.98f,
            intArrayOf(
                Color.argb(190, 0, 229, 255),
                Color.argb(105, 37, 99, 235),
                Color.argb(35, 14, 165, 233),
                Color.TRANSPARENT
            ),
            floatArrayOf(0.14f, 0.48f, 0.78f, 1f),
            Shader.TileMode.CLAMP
        )

        warmGlowPaint.shader = RadialGradient(
            centerX, centerY, baseRadius * 0.98f,
            intArrayOf(
                Color.argb(215, 255, 196, 54),
                Color.argb(135, 255, 107, 0),
                Color.argb(45, 234, 88, 12),
                Color.TRANSPARENT
            ),
            floatArrayOf(0.14f, 0.48f, 0.78f, 1f),
            Shader.TileMode.CLAMP
        )

        val coreRadius = baseRadius * 0.36f
        coolCorePaint.shader = RadialGradient(
            centerX - coreRadius * 0.28f,
            centerY - coreRadius * 0.28f,
            coreRadius * 1.25f,
            intArrayOf(
                Color.rgb(232, 253, 255),
                Color.rgb(0, 229, 255),
                Color.rgb(37, 99, 235),
                Color.rgb(10, 22, 58)
            ),
            floatArrayOf(0f, 0.36f, 0.74f, 1f),
            Shader.TileMode.CLAMP
        )

        warmCorePaint.shader = RadialGradient(
            centerX - coreRadius * 0.28f,
            centerY - coreRadius * 0.28f,
            coreRadius * 1.25f,
            intArrayOf(
                Color.rgb(255, 251, 235),
                Color.rgb(253, 224, 71),
                Color.rgb(255, 107, 0),
                Color.rgb(88, 22, 4)
            ),
            floatArrayOf(0f, 0.36f, 0.74f, 1f),
            Shader.TileMode.CLAMP
        )

        val rimStroke = (baseRadius * 0.025f).coerceAtLeast(2f)
        coolRimPaint.strokeWidth = rimStroke
        coolRimPaint.color = Color.argb(190, 165, 243, 252)
        warmRimPaint.strokeWidth = rimStroke
        warmRimPaint.color = Color.argb(210, 254, 240, 138)

        val innerR = baseRadius * 0.54f
        innerRingBounds.set(centerX - innerR, centerY - innerR, centerX + innerR, centerY + innerR)
        val innerStroke = (baseRadius * 0.042f).coerceAtLeast(2.4f)
        coolInnerRingPaint.strokeWidth = innerStroke
        warmInnerRingPaint.strokeWidth = innerStroke

        coolInnerShader = SweepGradient(
            centerX, centerY,
            intArrayOf(
                Color.TRANSPARENT,
                Color.argb(235, 0, 229, 255),
                Color.argb(215, 59, 130, 246),
                Color.TRANSPARENT
            ),
            floatArrayOf(0f, 0.35f, 0.70f, 1f)
        )
        coolInnerRingPaint.shader = coolInnerShader

        warmInnerShader = SweepGradient(
            centerX, centerY,
            intArrayOf(
                Color.TRANSPARENT,
                Color.argb(245, 253, 224, 71),
                Color.argb(230, 255, 94, 0),
                Color.TRANSPARENT
            ),
            floatArrayOf(0f, 0.35f, 0.70f, 1f)
        )
        warmInnerRingPaint.shader = warmInnerShader

        val midR = baseRadius * 0.72f
        middleRingBounds.set(centerX - midR, centerY - midR, centerX + midR, centerY + midR)
        val midStroke = (baseRadius * 0.028f).coerceAtLeast(1.8f)
        val dashEffect = DashPathEffect(floatArrayOf(baseRadius * 0.18f, baseRadius * 0.11f), 0f)
        coolDashedRingPaint.strokeWidth = midStroke
        coolDashedRingPaint.pathEffect = dashEffect
        warmDashedRingPaint.strokeWidth = midStroke
        warmDashedRingPaint.pathEffect = dashEffect

        coolMiddleShader = SweepGradient(
            centerX, centerY,
            intArrayOf(
                Color.argb(35, 0, 229, 255),
                Color.argb(205, 56, 189, 248),
                Color.argb(185, 37, 99, 235),
                Color.argb(35, 0, 229, 255)
            ),
            null
        )
        coolDashedRingPaint.shader = coolMiddleShader

        warmMiddleShader = SweepGradient(
            centerX, centerY,
            intArrayOf(
                Color.argb(40, 255, 160, 32),
                Color.argb(225, 253, 224, 71),
                Color.argb(215, 255, 94, 0),
                Color.argb(40, 255, 160, 32)
            ),
            null
        )
        warmDashedRingPaint.shader = warmMiddleShader

        tickPaint.strokeWidth = (baseRadius * 0.015f).coerceAtLeast(1.5f)
        ripplePaint.strokeWidth = (baseRadius * 0.03f).coerceAtLeast(2f)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (baseRadius <= 0f) return

        val wave = (sin(phase * 2.0 * PI) + 1.0).toFloat() * 0.5f
        val reactiveBoost = voiceLevel * 0.14f
        val activeScale = if (currentState == CoreState.ONLINE) {
            0.91f + wave * 0.07f
        } else {
            0.90f + wave * 0.11f + reactiveBoost
        }

        // 1. Outer ambient glow (interpolated cool <-> warm)
        canvas.save()
        canvas.scale(activeScale, activeScale, centerX, centerY)
        if (warmth < 1f) {
            coolGlowPaint.alpha = ((1f - warmth) * (150 + wave * 65)).toInt().coerceIn(0, 255)
            canvas.drawCircle(centerX, centerY, baseRadius * 0.96f, coolGlowPaint)
        }
        if (warmth > 0f) {
            warmGlowPaint.alpha = (warmth * (175 + wave * 80)).toInt().coerceIn(0, 255)
            canvas.drawCircle(centerX, centerY, baseRadius * 0.96f, warmGlowPaint)
        }
        canvas.restore()

        // 2. Outer HUD radial tick markers (slowly rotating)
        val tickOuter = baseRadius * 0.88f
        val tickInner = baseRadius * 0.82f
        val tickAngleOffset = phase * 180.0
        tickPaint.color = if (warmth > 0.5f) {
            Color.argb(115, 255, 180, 50)
        } else {
            Color.argb(95, 56, 189, 248)
        }
        for (i in 0 until 24) {
            val angleRad = Math.toRadians(i * 15.0 + tickAngleOffset)
            val cosA = cos(angleRad).toFloat()
            val sinA = sin(angleRad).toFloat()
            val rIn = if (i % 3 == 0) tickInner - baseRadius * 0.03f else tickInner
            canvas.drawLine(
                centerX + cosA * rIn,
                centerY + sinA * rIn,
                centerX + cosA * tickOuter,
                centerY + sinA * tickOuter,
                tickPaint
            )
        }

        // 3. Counter-rotating segmented holographic ring
        middleMatrix.setRotate(-phase * 360f, centerX, centerY)
        if (warmth < 1f) {
            coolMiddleShader?.setLocalMatrix(middleMatrix)
            coolDashedRingPaint.alpha = ((1f - warmth) * 205).toInt()
            canvas.drawArc(middleRingBounds, 0f, 360f, false, coolDashedRingPaint)
        }
        if (warmth > 0f) {
            warmMiddleShader?.setLocalMatrix(middleMatrix)
            warmDashedRingPaint.alpha = (warmth * 235).toInt()
            canvas.drawArc(middleRingBounds, 0f, 360f, false, warmDashedRingPaint)
        }

        // 4. Fast inner energy sweep ring
        innerMatrix.setRotate(phase * 720f, centerX, centerY)
        if (warmth < 1f) {
            coolInnerShader?.setLocalMatrix(innerMatrix)
            coolInnerRingPaint.alpha = ((1f - warmth) * 225).toInt()
            canvas.drawArc(innerRingBounds, 0f, 360f, false, coolInnerRingPaint)
        }
        if (warmth > 0f) {
            warmInnerShader?.setLocalMatrix(innerMatrix)
            warmInnerRingPaint.alpha = (warmth * 245).toInt()
            canvas.drawArc(innerRingBounds, 0f, 360f, false, warmInnerRingPaint)
        }

        // 5. 3D glowing central core sphere
        val coreScale = 0.94f + wave * 0.06f + reactiveBoost * 0.6f
        val coreRadius = baseRadius * 0.36f
        canvas.save()
        canvas.scale(coreScale, coreScale, centerX, centerY)
        if (warmth < 1f) {
            coolCorePaint.alpha = ((1f - warmth) * 255).toInt()
            coolRimPaint.alpha = ((1f - warmth) * 195).toInt()
            canvas.drawCircle(centerX, centerY, coreRadius, coolCorePaint)
            canvas.drawCircle(centerX, centerY, coreRadius, coolRimPaint)
        }
        if (warmth > 0f) {
            warmCorePaint.alpha = (warmth * 255).toInt()
            warmRimPaint.alpha = (warmth * 215).toInt()
            canvas.drawCircle(centerX, centerY, coreRadius, warmCorePaint)
            canvas.drawCircle(centerX, centerY, coreRadius, warmRimPaint)
        }
        highlightPaint.color = if (warmth > 0.5f) {
            Color.argb(220, 255, 251, 235)
        } else {
            Color.argb(215, 232, 253, 255)
        }
        canvas.drawCircle(
            centerX - baseRadius * 0.10f,
            centerY - baseRadius * 0.10f,
            baseRadius * 0.075f,
            highlightPaint
        )
        canvas.restore()

        // 6. Tap shockwave ripple
        if (tapPulseFraction > 0f && tapPulseFraction < 1f) {
            val rippleR = baseRadius * (0.38f + tapPulseFraction * 0.58f)
            val alpha = ((1f - tapPulseFraction) * 215).toInt()
            ripplePaint.color = if (warmth > 0.5f) {
                Color.argb(alpha, 255, 180, 40)
            } else {
                Color.argb(alpha, 0, 229, 255)
            }
            canvas.drawCircle(centerX, centerY, rippleR, ripplePaint)
        }
    }

    private companion object {
        const val DURATION_ONLINE_MS = 3200L
        const val DURATION_LISTENING_MS = 1400L
        const val DURATION_THINKING_MS = 900L
        const val DURATION_SPEAKING_MS = 1150L
    }
}
