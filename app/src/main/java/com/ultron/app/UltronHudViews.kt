package com.ultron.app

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.util.AttributeSet
import android.view.View
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.min
import kotlin.math.sin

/**
 * Subtle desktop-style HUD backdrop: dark obsidian with faint radial lines and concentric guides.
 * Static (no per-frame cost) so the screen stays clean and snappy.
 */
class UltronHudBackdropView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    init { setWillNotDraw(false) }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val cx = w / 2f
        val cy = h * 0.27f
        val grad = RadialGradient(
            cx, cy, maxOf(w, h) * 0.9f,
            intArrayOf(Color.parseColor("#0C1C2E"), Color.parseColor("#080D16"), Color.parseColor("#05070C")),
            floatArrayOf(0f, 0.48f, 1f),
            Shader.TileMode.CLAMP
        )
        paint.shader = grad
        canvas.drawRect(0f, 0f, w, h, paint)

        paint.shader = null
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = dp(0.6f)
        paint.color = Color.parseColor("#12324A")
        paint.alpha = 55

        // Very subtle radial HUD lines from the core area.
        for (i in 0 until 16) {
            val angle = Math.toRadians(i * 22.5)
            val ca = cos(angle).toFloat()
            val sa = sin(angle).toFloat()
            val r1 = min(w, h) * 0.18f
            val r2 = maxOf(w, h) * 0.95f
            canvas.drawLine(
                cx + ca * r1, cy + sa * r1,
                cx + ca * r2, cy + sa * r2,
                paint
            )
        }

        // Faint concentric command rings.
        paint.alpha = 40
        val base = min(w, h)
        for (scale in floatArrayOf(0.32f, 0.52f, 0.78f, 1.08f)) {
            canvas.drawCircle(cx, cy, base * scale, paint)
        }

        // Corner brackets for a command-screen feel.
        paint.alpha = 70
        paint.strokeWidth = dp(1.2f)
        val pad = dp(10f)
        val len = dp(18f)
        canvas.drawLines(
            floatArrayOf(
                pad, pad + len, pad, pad, pad, pad, pad + len, pad,
                w - pad - len, pad, w - pad, pad, w - pad, pad, w - pad, pad + len,
                pad, h - pad - len, pad, h - pad, pad, h - pad, pad + len, h - pad,
                w - pad - len, h - pad, w - pad, h - pad, w - pad, h - pad, w - pad, h - pad - len
            ),
            paint
        )
    }

    private fun dp(v: Float): Float = v * resources.displayMetrics.density
}

/**
 * Animated sci-fi Ultron core HUD drawn around the central avatar:
 * concentric rotating arcs, tick marks, radial glow, and smooth color/pulse transitions.
 * - Idle / Listening: cyan + electric blue, slow rotation, soft pulse
 * - Thinking / Processing / Speaking: orange + amber, faster rotation, stronger pulse
 */
class UltronHudCoreView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private val cyan = Color.parseColor("#00D4FF")
    private val electricBlue = Color.parseColor("#0A84FF")
    private val orange = Color.parseColor("#FF7A00")
    private val amber = Color.parseColor("#FFB020")

    private var heat = 0f        // 0 = cyan/blue, 1 = orange/amber
    private var targetHeat = 0f
    private var phaseDeg = 0f
    private var lastTickMs = 0L

    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val arcPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val tickPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val nodePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }

    private val animator = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = 1_000_000L
        repeatCount = ValueAnimator.INFINITE
        addUpdateListener {
            val now = System.currentTimeMillis()
            val dt = if (lastTickMs == 0L) 0.016f else ((now - lastTickMs) / 1000f).coerceIn(0f, 0.05f)
            lastTickMs = now
            // Smooth color/speed/pulse interpolation (~250ms ease).
            heat += (targetHeat - heat) * (1f - exp(-dt.toDouble() * 4.5).toFloat())
            val degPerSec = 14f + heat * 48f
            phaseDeg = (phaseDeg + degPerSec * dt) % 360f
            invalidate()
        }
    }

    init { setWillNotDraw(false); animator.start() }

    /** Switches the HUD between cool (idle/listening) and hot (thinking/processing/speaking). */
    fun setHot(hot: Boolean) { targetHeat = if (hot) 1f else 0f }

    fun release() { animator.cancel() }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        animator.cancel()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cx = width / 2f
        val cy = height / 2f
        val maxR = min(width, height) / 2f - dp(3f)
        if (maxR <= 4f) return

        val primary = blend(cyan, orange, heat)
        val secondary = blend(electricBlue, amber, heat)
        val pulse = ((sin(System.currentTimeMillis() / (560.0 - heat.toDouble() * 260.0)) + 1.0) / 2.0).toFloat()
        val glowAlpha = 0.18f + heat * 0.16f + pulse * (0.10f + heat * 0.16f)

        // Radial glow halo around the avatar.
        glowPaint.shader = RadialGradient(
            cx, cy, maxR,
            intArrayOf(
                Color.TRANSPARENT,
                argb(primary, glowAlpha),
                argb(secondary, glowAlpha * 0.45f),
                Color.TRANSPARENT
            ),
            floatArrayOf(0.42f, 0.68f, 0.86f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawCircle(cx, cy, maxR, glowPaint)
        glowPaint.shader = null

        // Outer rotating segmented arcs.
        val rOuter = maxR * 0.96f
        arcPaint.strokeWidth = dp(2.4f)
        repeat(3) { i ->
            val start = phaseDeg + i * 120f
            arcPaint.color = argb(primary, 0.85f + pulse * 0.15f)
            canvas.drawArc(cx - rOuter, cy - rOuter, rOuter * 2f, rOuter * 2f, start, 62f, false, arcPaint)
        }

        // Mid counter-rotating accent arcs.
        val rMid = maxR * 0.87f
        arcPaint.strokeWidth = dp(1.5f)
        arcPaint.color = argb(secondary, 0.65f + heat * 0.25f)
        canvas.drawArc(cx - rMid, cy - rMid, rMid * 2f, rMid * 2f, -phaseDeg * 1.35f, 96f, false, arcPaint)
        canvas.drawArc(cx - rMid, cy - rMid, rMid * 2f, rMid * 2f, -phaseDeg * 1.35f + 190f, 42f, false, arcPaint)

        // Inner fine arcs (steady rotation).
        val rInner = maxR * 0.78f
        arcPaint.strokeWidth = dp(1.1f)
        arcPaint.color = argb(primary, 0.42f + pulse * 0.2f)
        repeat(4) { i ->
            val start = phaseDeg * 0.65f + i * 90f + 18f
            canvas.drawArc(cx - rInner, cy - rInner, rInner * 2f, rInner * 2f, start, 34f, false, arcPaint)
        }

        // Subtle tick ring around the perimeter.
        val rTick = maxR * 0.995f
        val tickRot = -phaseDeg * 0.22f
        for (i in 0 until 48) {
            val angle = Math.toRadians((i * 7.5f + tickRot).toDouble())
            val ca = cos(angle).toFloat()
            val sa = sin(angle).toFloat()
            val major = i % 4 == 0
            tickPaint.strokeWidth = dp(if (major) 1.4f else 0.8f)
            tickPaint.color = argb(if (major) primary else secondary, if (major) 0.6f else 0.28f)
            val len = dp(if (major) 6f else 3f)
            canvas.drawLine(
                cx + ca * rTick, cy + sa * rTick,
                cx + ca * (rTick - len), cy + sa * (rTick - len),
                tickPaint
            )
        }

        // Two glowing orbital nodes on the outer arcs.
        nodePaint.color = blend(electricBlue, amber, heat)
        val nodeR = maxR * 0.995f
        for (offset in floatArrayOf(62f, 182f)) {
            val angle = Math.toRadians((phaseDeg + offset).toDouble())
            val ca = cos(angle).toFloat()
            val sa = sin(angle).toFloat()
            nodePaint.alpha = (90 + pulse * 165).toInt()
            canvas.drawCircle(cx + ca * nodeR, cy + sa * nodeR, dp(2.2f + heat * 1.4f), nodePaint)
        }
    }

    private fun blend(c1: Int, c2: Int, ratio: Float): Int {
        val t = ratio.coerceIn(0f, 1f)
        return Color.rgb(
            (Color.red(c1) * (1f - t) + Color.red(c2) * t).toInt(),
            (Color.green(c1) * (1f - t) + Color.green(c2) * t).toInt(),
            (Color.blue(c1) * (1f - t) + Color.blue(c2) * t).toInt()
        )
    }

    private fun argb(color: Int, alpha: Float): Int =
        Color.argb((alpha.coerceIn(0f, 1f) * 255f).toInt(), Color.red(color), Color.green(color), Color.blue(color))

    private fun dp(v: Float): Float = v * resources.displayMetrics.density
}
