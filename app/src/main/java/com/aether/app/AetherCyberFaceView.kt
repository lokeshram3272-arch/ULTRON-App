package com.aether.app

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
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
 * Center cinematic crimson cybernetic AI mask/head HUD with glowing scarlet eyes/visor,
 * armored face plates, rotating HUD telemetry ring, and voice/state reactive energy.
 */
class AetherCyberFaceView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    enum class CyberState {
        ONLINE,
        LISTENING,
        THINKING,
        SPEAKING
    }

    private val backGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val scannerRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val innerScannerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val tickPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }

    private val helmetFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val helmetEdgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeJoin = Paint.Join.ROUND
        strokeCap = Paint.Cap.ROUND
    }
    private val armorSeamPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeJoin = Paint.Join.ROUND
        strokeCap = Paint.Cap.ROUND
    }
    private val circuitTracePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeJoin = Paint.Join.ROUND
        strokeCap = Paint.Cap.ROUND
    }

    private val eyeAuraPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val eyeGlowStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL_AND_STROKE
        strokeJoin = Paint.Join.ROUND
    }
    private val eyeCorePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val eyeHotspotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val vocalSlitPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val ripplePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
    }

    private val helmetPath = Path()
    private val crownPath = Path()
    private val jawPath = Path()
    private val circuitPath = Path()
    private val leftEyePath = Path()
    private val rightEyePath = Path()
    private val leftEyeInnerPath = Path()
    private val rightEyeInnerPath = Path()

    private val outerRingBounds = RectF()
    private val innerRingBounds = RectF()
    private val outerMatrix = Matrix()
    private val innerMatrix = Matrix()
    private var outerSweep: SweepGradient? = null
    private var innerSweep: SweepGradient? = null

    private var cx = 0f
    private var cy = 0f
    private var radius = 0f
    private var phase = 0f
    private var activeEnergy = 0f
    private var voiceAmplitude = 0f
    private var tapPulseFraction = 0f
    private var currentState = CyberState.ONLINE

    private val anim = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = DURATION_IDLE_MS
        repeatCount = ValueAnimator.INFINITE
        repeatMode = ValueAnimator.RESTART
        interpolator = LinearInterpolator()
        addUpdateListener {
            phase = it.animatedFraction
            invalidate()
        }
    }

    private var energyAnimator: ValueAnimator? = null
    private var tapAnimator: ValueAnimator? = null

    fun setState(state: CyberState) {
        if (currentState == state) return
        currentState = state

        anim.duration = when (state) {
            CyberState.ONLINE -> DURATION_IDLE_MS
            CyberState.LISTENING -> DURATION_LISTENING_MS
            CyberState.THINKING -> DURATION_THINKING_MS
            CyberState.SPEAKING -> DURATION_SPEAKING_MS
        }

        val targetEnergy = if (state == CyberState.ONLINE) 0f else 1f
        if (activeEnergy != targetEnergy) {
            energyAnimator?.cancel()
            energyAnimator = ValueAnimator.ofFloat(activeEnergy, targetEnergy).apply {
                duration = 320L
                interpolator = DecelerateInterpolator()
                addUpdateListener {
                    activeEnergy = it.animatedValue as Float
                    invalidate()
                }
                start()
            }
        }
        if (state == CyberState.ONLINE) {
            voiceAmplitude = 0f
        }
    }

    fun setVoiceAmplitude(amplitude: Float) {
        val clamped = amplitude.coerceIn(0f, 1f)
        voiceAmplitude = voiceAmplitude * 0.50f + clamped * 0.50f
        invalidate()
    }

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
        if (!anim.isStarted) {
            anim.start()
        } else if (anim.isPaused) {
            anim.resume()
        }
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility == VISIBLE) {
            if (isAttachedToWindow) {
                if (!anim.isStarted) anim.start() else if (anim.isPaused) anim.resume()
            }
        } else if (anim.isStarted && !anim.isPaused) {
            anim.pause()
        }
    }

    override fun onDetachedFromWindow() {
        anim.cancel()
        energyAnimator?.cancel()
        tapAnimator?.cancel()
        super.onDetachedFromWindow()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w <= 0 || h <= 0) return

        cx = w * 0.5f
        cy = h * 0.5f
        radius = minOf(w, h) * 0.48f

        backGlowPaint.shader = RadialGradient(
            cx, cy, radius * 0.96f,
            intArrayOf(
                Color.argb(130, 255, 30, 45),
                Color.argb(55, 255, 145, 0),
                Color.TRANSPARENT
            ),
            floatArrayOf(0.20f, 0.62f, 1f),
            Shader.TileMode.CLAMP
        )

        val outerR = radius * 0.90f
        outerRingBounds.set(cx - outerR, cy - outerR, cx + outerR, cy + outerR)
        scannerRingPaint.strokeWidth = (radius * 0.022f).coerceAtLeast(1.8f)
        scannerRingPaint.pathEffect = DashPathEffect(floatArrayOf(radius * 0.22f, radius * 0.14f), 0f)
        outerSweep = SweepGradient(
            cx, cy,
            intArrayOf(
                Color.argb(25, 255, 30, 45),
                Color.argb(185, 255, 30, 45),
                Color.argb(175, 255, 145, 0),
                Color.argb(25, 255, 30, 45)
            ),
            null
        )
        scannerRingPaint.shader = outerSweep

        val innerR = radius * 0.78f
        innerRingBounds.set(cx - innerR, cy - innerR, cx + innerR, cy + innerR)
        innerScannerPaint.strokeWidth = (radius * 0.028f).coerceAtLeast(2.2f)
        innerSweep = SweepGradient(
            cx, cy,
            intArrayOf(
                Color.TRANSPARENT,
                Color.argb(215, 255, 30, 45),
                Color.argb(210, 255, 145, 0),
                Color.TRANSPARENT
            ),
            floatArrayOf(0f, 0.35f, 0.70f, 1f)
        )
        innerScannerPaint.shader = innerSweep

        tickPaint.strokeWidth = (radius * 0.015f).coerceAtLeast(1.4f)
        ripplePaint.strokeWidth = (radius * 0.028f).coerceAtLeast(2f)

        helmetFillPaint.shader = LinearGradient(
            cx, cy - radius * 0.65f, cx, cy + radius * 0.70f,
            intArrayOf(
                Color.rgb(24, 16, 20),
                Color.rgb(12, 9, 12),
                Color.rgb(7, 6, 8)
            ),
            floatArrayOf(0f, 0.55f, 1f),
            Shader.TileMode.CLAMP
        )

        helmetEdgePaint.strokeWidth = (radius * 0.024f).coerceAtLeast(2f)
        armorSeamPaint.strokeWidth = (radius * 0.014f).coerceAtLeast(1.4f)
        circuitTracePaint.strokeWidth = (radius * 0.016f).coerceAtLeast(1.5f)
        eyeGlowStrokePaint.strokeWidth = (radius * 0.055f).coerceAtLeast(4f)
        vocalSlitPaint.strokeWidth = (radius * 0.022f).coerceAtLeast(1.8f)

        buildCyberMaskGeometry()
    }

    private fun buildCyberMaskGeometry() {
        val r = radius
        helmetPath.apply {
            reset()
            moveTo(cx, cy - r * 0.64f)
            lineTo(cx + r * 0.36f, cy - r * 0.50f)
            lineTo(cx + r * 0.52f, cy - r * 0.16f)
            lineTo(cx + r * 0.46f, cy + r * 0.18f)
            lineTo(cx + r * 0.31f, cy + r * 0.49f)
            lineTo(cx + r * 0.13f, cy + r * 0.64f)
            lineTo(cx - r * 0.13f, cy + r * 0.64f)
            lineTo(cx - r * 0.31f, cy + r * 0.49f)
            lineTo(cx - r * 0.46f, cy + r * 0.18f)
            lineTo(cx - r * 0.52f, cy - r * 0.16f)
            lineTo(cx - r * 0.36f, cy - r * 0.50f)
            close()
        }

        // Armored brow & nose bridge ridge
        crownPath.apply {
            reset()
            moveTo(cx - r * 0.36f, cy - r * 0.50f)
            lineTo(cx - r * 0.18f, cy - r * 0.25f)
            lineTo(cx, cy - r * 0.12f)
            lineTo(cx + r * 0.18f, cy - r * 0.25f)
            lineTo(cx + r * 0.36f, cy - r * 0.50f)

            moveTo(cx, cy - r * 0.64f)
            lineTo(cx, cy - r * 0.32f)
            lineTo(cx - r * 0.08f, cy - r * 0.19f)
            moveTo(cx, cy - r * 0.32f)
            lineTo(cx + r * 0.08f, cy - r * 0.19f)
        }

        // Cheekbone & angular mandible armor seams
        jawPath.apply {
            reset()
            moveTo(cx - r * 0.49f, cy + r * 0.02f)
            lineTo(cx - r * 0.26f, cy + r * 0.15f)
            lineTo(cx - r * 0.18f, cy + r * 0.36f)
            lineTo(cx - r * 0.11f, cy + r * 0.62f)

            moveTo(cx + r * 0.49f, cy + r * 0.02f)
            lineTo(cx + r * 0.26f, cy + r * 0.15f)
            lineTo(cx + r * 0.18f, cy + r * 0.36f)
            lineTo(cx + r * 0.11f, cy + r * 0.62f)

            // Nose/chin cybernetic vent frame
            moveTo(cx - r * 0.14f, cy + r * 0.28f)
            lineTo(cx + r * 0.14f, cy + r * 0.28f)
            moveTo(cx - r * 0.10f, cy + r * 0.52f)
            lineTo(cx + r * 0.10f, cy + r * 0.52f)
        }

        // Glowing temple & cheek circuit lines
        circuitPath.apply {
            reset()
            moveTo(cx - r * 0.38f, cy - r * 0.34f)
            lineTo(cx - r * 0.46f, cy - r * 0.14f)
            lineTo(cx - r * 0.38f, cy + r * 0.12f)

            moveTo(cx + r * 0.38f, cy - r * 0.34f)
            lineTo(cx + r * 0.46f, cy - r * 0.14f)
            lineTo(cx + r * 0.38f, cy + r * 0.12f)
        }

        // Razor-sharp menacing cybernetic eyes / visor slits
        leftEyePath.apply {
            reset()
            moveTo(cx - r * 0.36f, cy - r * 0.14f)
            lineTo(cx - r * 0.10f, cy - r * 0.02f)
            lineTo(cx - r * 0.14f, cy + r * 0.06f)
            lineTo(cx - r * 0.34f, cy - r * 0.02f)
            close()
        }
        rightEyePath.apply {
            reset()
            moveTo(cx + r * 0.36f, cy - r * 0.14f)
            lineTo(cx + r * 0.10f, cy - r * 0.02f)
            lineTo(cx + r * 0.14f, cy + r * 0.06f)
            lineTo(cx + r * 0.34f, cy - r * 0.02f)
            close()
        }

        leftEyeInnerPath.apply {
            reset()
            moveTo(cx - r * 0.32f, cy - r * 0.10f)
            lineTo(cx - r * 0.13f, cy - r * 0.01f)
            lineTo(cx - r * 0.15f, cy + r * 0.03f)
            lineTo(cx - r * 0.31f, cy - r * 0.03f)
            close()
        }
        rightEyeInnerPath.apply {
            reset()
            moveTo(cx + r * 0.32f, cy - r * 0.10f)
            lineTo(cx + r * 0.13f, cy - r * 0.01f)
            lineTo(cx + r * 0.15f, cy + r * 0.03f)
            lineTo(cx + r * 0.31f, cy - r * 0.03f)
            close()
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (radius <= 0f) return

        val breath = (sin(phase * 2.0 * PI) + 1.0).toFloat() * 0.5f
        val energyBoost = activeEnergy * 0.35f + voiceAmplitude * 0.30f

        // 1. Ambient crimson/amber energy aura behind cyber head
        val auraScale = 0.94f + breath * 0.06f + energyBoost * 0.12f
        backGlowPaint.alpha = (115 + breath * 45 + energyBoost * 90).toInt().coerceIn(0, 255)
        canvas.save()
        canvas.scale(auraScale, auraScale, cx, cy)
        canvas.drawCircle(cx, cy, radius * 0.95f, backGlowPaint)
        canvas.restore()

        // 2. Outer rotating segmented scanner ring + HUD calibration ticks
        outerMatrix.setRotate(-phase * 360f, cx, cy)
        outerSweep?.setLocalMatrix(outerMatrix)
        scannerRingPaint.alpha = (110 + activeEnergy * 110).toInt().coerceIn(0, 255)
        canvas.drawArc(outerRingBounds, 0f, 360f, false, scannerRingPaint)

        innerMatrix.setRotate(phase * 540f, cx, cy)
        innerSweep?.setLocalMatrix(innerMatrix)
        innerScannerPaint.alpha = (95 + activeEnergy * 135).toInt().coerceIn(0, 255)
        canvas.drawArc(innerRingBounds, 0f, 360f, false, innerScannerPaint)

        tickPaint.color = Color.argb((70 + activeEnergy * 115).toInt(), 255, 77, 77)
        val tickOut = radius * 0.96f
        val tickIn = radius * 0.92f
        val tickShift = phase * 90.0
        for (i in 0 until 20) {
            val a = Math.toRadians(i * 18.0 + tickShift)
            val cosA = cos(a).toFloat()
            val sinA = sin(a).toFloat()
            canvas.drawLine(
                cx + cosA * tickIn,
                cy + sinA * tickIn,
                cx + cosA * tickOut,
                cy + sinA * tickOut,
                tickPaint
            )
        }

        // 3. Armored dark cybernetic head plate
        canvas.drawPath(helmetPath, helmetFillPaint)
        helmetEdgePaint.color = Color.argb(
            (130 + breath * 35 + activeEnergy * 85).toInt().coerceIn(0, 255),
            255,
            (30 + activeEnergy * 45).toInt(),
            45
        )
        canvas.drawPath(helmetPath, helmetEdgePaint)

        armorSeamPaint.color = Color.argb(120, 95, 28, 36)
        canvas.drawPath(crownPath, armorSeamPaint)
        canvas.drawPath(jawPath, armorSeamPaint)

        circuitTracePaint.color = Color.argb(
            (95 + breath * 75 + energyBoost * 85).toInt().coerceIn(0, 255),
            255,
            if (activeEnergy > 0.4f) 115 else 35,
            if (activeEnergy > 0.4f) 20 else 45
        )
        canvas.drawPath(circuitPath, circuitTracePaint)

        // 4. Glowing Cybernetic Visor / Eyes (idle soft breath -> intense crimson/amber pulse)
        val eyePulse = 0.55f + breath * 0.30f + energyBoost
        val eyeGlowAlpha = (95 + eyePulse * 115).toInt().coerceIn(0, 255)
        eyeAuraPaint.color = Color.argb(
            (eyeGlowAlpha * 0.42f).toInt(),
            255,
            (30 + activeEnergy * 75).toInt(),
            20
        )
        val eyeGlowR = radius * (0.20f + activeEnergy * 0.05f + voiceAmplitude * 0.04f)
        canvas.drawCircle(cx - radius * 0.23f, cy - radius * 0.05f, eyeGlowR, eyeAuraPaint)
        canvas.drawCircle(cx + radius * 0.23f, cy - radius * 0.05f, eyeGlowR, eyeAuraPaint)

        eyeGlowStrokePaint.color = Color.argb(eyeGlowAlpha, 255, 30, 45)
        canvas.drawPath(leftEyePath, eyeGlowStrokePaint)
        canvas.drawPath(rightEyePath, eyeGlowStrokePaint)

        eyeCorePaint.color = Color.rgb(
            255,
            (77 + activeEnergy * 95 + voiceAmplitude * 55).toInt().coerceIn(0, 255),
            (45 + activeEnergy * 35).toInt().coerceIn(0, 255)
        )
        canvas.drawPath(leftEyePath, eyeCorePaint)
        canvas.drawPath(rightEyePath, eyeCorePaint)

        // Inner amber/white-hot optic slits
        eyeHotspotPaint.color = Color.argb(
            (175 + eyePulse * 70).toInt().coerceIn(0, 255),
            255,
            (180 + activeEnergy * 65).toInt().coerceIn(0, 255),
            (95 + activeEnergy * 115).toInt().coerceIn(0, 255)
        )
        canvas.drawPath(leftEyeInnerPath, eyeHotspotPaint)
        canvas.drawPath(rightEyeInnerPath, eyeHotspotPaint)

        // 5. Vocalizer grille bars on jaw (react to listening/speaking)
        val slitLevels = floatArrayOf(0.45f, 0.75f, 1.0f, 0.75f, 0.45f)
        val slitSpacing = radius * 0.048f
        val baseY = cy + rSlitCenterOffset()
        for (i in -2..2) {
            val factor = slitLevels[i + 2] * (0.25f + activeEnergy * 0.45f + voiceAmplitude * 0.55f)
            val halfH = radius * 0.075f * factor
            val x = cx + i * slitSpacing
            vocalSlitPaint.color = Color.argb(
                (85 + factor * 165).toInt().coerceIn(0, 255),
                255,
                (45 + activeEnergy * 100).toInt().coerceIn(0, 255),
                35
            )
            canvas.drawLine(x, baseY - halfH, x, baseY + halfH, vocalSlitPaint)
        }

        // 6. Tap shockwave ripple
        if (tapPulseFraction > 0f && tapPulseFraction < 1f) {
            val rippleR = radius * (0.42f + tapPulseFraction * 0.55f)
            ripplePaint.color = Color.argb(((1f - tapPulseFraction) * 210).toInt(), 255, 60, 45)
            canvas.drawCircle(cx, cy, rippleR, ripplePaint)
        }
    }

    private fun rSlitCenterOffset(): Float = radius * 0.40f

    private companion object {
        const val DURATION_IDLE_MS = 2800L
        const val DURATION_LISTENING_MS = 1250L
        const val DURATION_THINKING_MS = 850L
        const val DURATION_SPEAKING_MS = 1050L
    }
}
