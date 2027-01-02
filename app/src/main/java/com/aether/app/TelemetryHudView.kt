package com.aether.app

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.os.SystemClock
import android.util.AttributeSet
import android.view.View
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/**
 * Battery-friendly real-time telemetry dashboard drawn entirely on Canvas.
 *
 * - Pure #04070B background with thin #22D3EE (cyan) and #F97316 (amber) neon lines.
 * - Capped at 30 fps, paused whenever the overlay is hidden or the Activity is paused.
 * - All Paint/Path/geometry objects are allocated once; no per-frame views or layouts.
 * - Monospace readouts show real Battery %, RAM, Storage, Network state, and HH:mm:ss.
 */
class TelemetryHudView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    data class Metrics(
        val clock: String = "--:--:--",
        val batteryPct: Int = -1,
        val batteryCharging: Boolean = false,
        val ramUsedPct: Int = 0,
        val ramText: String = "-- / -- MB",
        val storageUsedPct: Int = 0,
        val storageText: String = "-- / -- GB",
        val network: String = "--",
        val cpuPct: Int = 0,
        val signalPct: Int = 50
    )

    private val d = resources.displayMetrics.density
    private val mono = Typeface.MONOSPACE

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#04070B") }
    private val gridPaint = linePaint("#22D3EE", 28, 0.8f * d)
    private val cyanPaint = linePaint("#22D3EE", 210, 1.2f * d)
    private val cyanBrightPaint = linePaint("#22D3EE", 255, 1.6f * d)
    private val cyanGlowPaint = linePaint("#22D3EE", 52, 4f * d)
    private val amberPaint = linePaint("#F97316", 220, 1.2f * d)
    private val amberGlowPaint = linePaint("#F97316", 65, 4f * d)
    private val amberSpokePaint = linePaint("#F97316", 46, 0.8f * d)
    private val cyanFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#22D3EE"); alpha = 38; style = Paint.Style.FILL
    }
    private val amberFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#F97316"); alpha = 24; style = Paint.Style.FILL
    }
    private val gaugeTrack = linePaint("#22D3EE", 32, 4f * d)

    private val titlePaint = textPaint("#22D3EE", 12.5f * d, Typeface.BOLD)
    private val labelPaint = textPaint("#22D3EE", 8.5f * d)
    private val valuePaint = textPaint("#F2FAFF", 15f * d, Typeface.BOLD)
    private val amberValuePaint = textPaint("#F97316", 14f * d, Typeface.BOLD)
    private val smallPaint = textPaint("#22D3EE", 9f * d)
    private val dimPaint = textPaint("#4E7C8A", 8f * d)

    private var metrics = Metrics()
    private var stateLabel = "SYSTEM ONLINE"
    private var voiceAmplitude = 0f

    // Animated values (smoothed toward real targets).
    private var animBattery = 0f
    private var animRam = 0f
    private var animStorage = 0f
    private var animCpu = 0f
    private var animSignal = 0f
    private var animEnergy = 0f
    private var phase = 0f
    private var sweepAngle = 0f
    private var metricsInitialized = false

    private var active = false
    private var lastFrameTime = 0L
    private val frameRunnable = object : Runnable {
        override fun run() {
            if (!active) return
            val now = SystemClock.uptimeMillis()
            val dt = (now - lastFrameTime).coerceIn(16L, 100L)
            lastFrameTime = now
            advance(dt)
            invalidate()
            val wait = (FRAME_INTERVAL_MS - (SystemClock.uptimeMillis() - now)).coerceAtLeast(8L)
            postDelayed(this, wait)
        }
    }

    // Region rects computed once per size change.
    private var pad = 0f
    private var headerBottom = 0f
    private var metricsTop = 0f
    private var metricsBottom = 0f
    private var radarTop = 0f
    private var radarBottom = 0f
    private var waveTop = 0f
    private var waveBottom = 0f
    private var barsTop = 0f
    private var barsBottom = 0f
    private var bottomTop = 0f
    private var bottomBottom = 0f

    private val nodeAngles = floatArrayOf(0.2f, 0.9f, 1.7f, 2.4f, 3.1f, 3.9f, 4.7f, 5.5f)
    private val nodeRadii = floatArrayOf(0.72f, 0.45f, 0.86f, 0.58f, 0.30f, 0.78f, 0.50f, 0.90f)
    private val barValues = FloatArray(BAR_COUNT) { 0.25f }

    init {
        setBackgroundColor(Color.parseColor("#04070B"))
    }

    fun setMetrics(m: Metrics) {
        metrics = m
        if (!metricsInitialized) {
            animBattery = (m.batteryPct.coerceAtLeast(0)).toFloat()
            animRam = m.ramUsedPct.toFloat()
            animStorage = m.storageUsedPct.toFloat()
            animCpu = m.cpuPct.toFloat()
            animSignal = m.signalPct.toFloat()
            metricsInitialized = true
        }
        if (active) invalidate()
    }

    fun setVoiceState(state: String, amplitude: Float) {
        stateLabel = state
        voiceAmplitude = amplitude.coerceIn(0f, 1f)
    }

    fun setActive(enabled: Boolean) {
        if (active == enabled) return
        active = enabled
        if (enabled) {
            lastFrameTime = SystemClock.uptimeMillis()
            post(frameRunnable)
        } else {
            removeCallbacks(frameRunnable)
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (active) {
            lastFrameTime = SystemClock.uptimeMillis()
            post(frameRunnable)
        }
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(frameRunnable)
        super.onDetachedFromWindow()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        pad = 14f * d
        val gap = 10f * d
        headerBottom = pad + 54f * d
        metricsTop = headerBottom + 6f * d
        metricsBottom = metricsTop + 84f * d
        val rem = (h.toFloat() - pad - metricsBottom - gap * 4f).coerceAtLeast(260f * d)
        radarTop = metricsBottom + gap
        radarBottom = radarTop + rem * 0.35f
        waveTop = radarBottom + gap
        waveBottom = waveTop + rem * 0.13f
        barsTop = waveBottom + gap
        barsBottom = barsTop + rem * 0.13f
        bottomTop = barsBottom + gap
        bottomBottom = h.toFloat() - pad
    }

    private fun advance(dtMs: Long) {
        val dt = dtMs / 1000f
        val targetEnergy = voiceAmplitude * 0.65f + when (stateLabel) {
            "SPEAKING" -> 0.52f
            "LISTENING" -> 0.34f
            "THINKING" -> 0.26f
            else -> 0.10f
        }
        animEnergy += (targetEnergy.coerceIn(0f, 1f) - animEnergy) * 0.12f
        animBattery += ((metrics.batteryPct.coerceAtLeast(0)).toFloat() - animBattery) * 0.10f
        animRam += (metrics.ramUsedPct.toFloat() - animRam) * 0.08f
        animStorage += (metrics.storageUsedPct.toFloat() - animStorage) * 0.08f
        animCpu += (metrics.cpuPct.toFloat() - animCpu) * 0.08f
        animSignal += (metrics.signalPct.toFloat() - animSignal) * 0.08f
        phase += dt * 2.4f
        sweepAngle = (sweepAngle + dt * 72f) % 360f
        for (i in barValues.indices) {
            val wave = (sin(phase * 2.1f + i * 0.46f) + 1f) * 0.5f
            val jitter = (sin(phase * 5.3f + i * 1.7f) + 1f) * 0.5f
            val target = (0.10f + animEnergy * (0.35f + wave * 0.45f) + jitter * 0.12f).coerceIn(0.06f, 1f)
            barValues[i] += (target - barValues[i]) * 0.18f
        }
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        canvas.drawPaint(bgPaint)
        drawGridAndFrame(canvas, w, h)
        drawHeader(canvas, w)
        drawMetricCards(canvas, w)
        drawRadarNodeMap(canvas, w)
        drawDualWaveforms(canvas, w)
        drawEqualizerBars(canvas, w)
        drawSpiderAndGauges(canvas, w)
    }

    private fun drawGridAndFrame(canvas: Canvas, w: Float, h: Float) {
        val step = 32f * d
        var x = pad
        while (x < w - pad) {
            canvas.drawLine(x, pad, x, h - pad, gridPaint)
            x += step
        }
        var y = pad
        while (y < h - pad) {
            canvas.drawLine(pad, y, w - pad, y, gridPaint)
            y += step
        }
        // Thin outer frame + corner brackets
        canvas.drawRect(pad, pad, w - pad, h - pad, gridPaint)
        val b = 12f * d
        canvas.drawLine(pad, pad, pad + b, pad, cyanPaint)
        canvas.drawLine(pad, pad, pad, pad + b, cyanPaint)
        canvas.drawLine(w - pad - b, pad, w - pad, pad, cyanPaint)
        canvas.drawLine(w - pad, pad, w - pad, pad + b, cyanPaint)
        canvas.drawLine(pad, h - pad, pad + b, h - pad, amberPaint)
        canvas.drawLine(pad, h - pad - b, pad, h - pad, amberPaint)
        canvas.drawLine(w - pad - b, h - pad, w - pad, h - pad, amberPaint)
        canvas.drawLine(w - pad, h - pad - b, w - pad, h - pad, amberPaint)
    }

    private fun drawHeader(canvas: Canvas, w: Float) {
        canvas.drawText("ULTRON // TELEMETRY CORE", pad + 10f * d, pad + 18f * d, titlePaint)
        val clock = metrics.clock
        canvas.drawText(clock, w - pad - 10f * d - smallPaint.measureText(clock),
            pad + 18f * d, amberValuePaint)

        val stateText = "● $stateLabel"
        canvas.drawText(stateText, pad + 10f * d, pad + 38f * d, smallPaint)

        val netText = "NET: ${metrics.network}"
        canvas.drawText(netText, w - pad - 10f * d - smallPaint.measureText(netText),
            pad + 38f * d, smallPaint)

        canvas.drawLine(pad, headerBottom, w - pad, headerBottom, cyanPaint)
        canvas.drawLine(pad, headerBottom + 2f * d, pad + (w - 2 * pad) * 0.22f, headerBottom + 2f * d, amberPaint)
    }

    private fun drawMetricCards(canvas: Canvas, w: Float) {
        val left = pad + 10f * d
        val right = w - pad - 10f * d
        val cardW = (right - left - 12f * d) / 2f
        val cardH = metricsBottom - metricsTop - 8f * d
        val cards = listOf(
            Quad(left, metricsTop, cardW, cardH, "BATTERY",
                if (metrics.batteryPct >= 0) "${metrics.batteryPct}%${if (metrics.batteryCharging) " ⚡" else ""}" else "--%",
                animBattery / 100f, true),
            Quad(left + cardW + 12f * d, metricsTop, cardW, cardH, "MEMORY / RAM",
                metrics.ramText, animRam / 100f, false),
            Quad(left, metricsTop + cardH + 8f * d, cardW, cardH, "STORAGE",
                metrics.storageText, animStorage / 100f, false),
            Quad(left + cardW + 12f * d, metricsTop + cardH + 8f * d, cardW, cardH, "NETWORK LINK",
                metrics.network, animSignal / 100f, true)
        )
        for (c in cards) {
            canvas.drawRect(c.x, c.y, c.x + c.w, c.y + c.h, gridPaint)
            canvas.drawText(c.label, c.x + 8f * d, c.y + 16f * d, labelPaint)
            val valueText = c.value
            val vp = if (c.amber) amberValuePaint else valuePaint
            val maxW = c.w - 16f * d
            val drawnW = vp.measureText(valueText)
            canvas.drawText(valueText, c.x + 8f * d, c.y + 39f * d, vp)
            val barY = c.y + c.h - 12f * d
            canvas.drawLine(c.x + 8f * d, barY, c.x + 8f * d + maxW, barY, gaugeTrack)
            canvas.drawLine(c.x + 8f * d, barY,
                c.x + 8f * d + maxW * c.progress.coerceIn(0f, 1f), barY,
                if (c.amber) amberPaint else cyanBrightPaint)
        }
    }

    private data class Quad(
        val x: Float, val y: Float, val w: Float, val h: Float,
        val label: String, val value: String, val progress: Float, val amber: Boolean
    )

    private fun drawRadarNodeMap(canvas: Canvas, w: Float) {
        val top = radarTop
        val bottom = radarBottom
        val cx = pad + 10f * d + min((bottom - top) * 0.46f, w * 0.22f)
        val cy = (top + bottom) * 0.5f
        val r = min((bottom - top) * 0.44f, w * 0.21f)

        canvas.drawText("RADAR // NODE MAP", pad + 10f * d, top + 12f * d, labelPaint)

        // Concentric rings + crosshair
        for (i in 1..3) {
            canvas.drawCircle(cx, cy, r * i / 3f, if (i == 3) cyanPaint else gridPaint)
        }
        canvas.drawLine(cx - r, cy, cx + r, cy, gridPaint)
        canvas.drawLine(cx, cy - r, cx, cy + r, gridPaint)

        // Rotating sweep line + soft wedge
        val sweepRad = Math.toRadians(sweepAngle.toDouble()).toFloat()
        canvas.drawArc(cx - r, cy - r, cx + r, cy + r, sweepAngle - 36f, 36f, true, amberFill)
        canvas.drawLine(cx, cy, cx + cos(sweepRad) * r, cy + sin(sweepRad) * r, amberPaint)
        canvas.drawCircle(cx, cy, 3f * d, cyanBrightPaint)

        // Pulsing glowing nodes
        for (i in nodeAngles.indices) {
            val angle = nodeAngles[i] + phase * 0.08f * (if (i % 2 == 0) 1f else -1f)
            val rr = r * nodeRadii[i]
            val nx = cx + cos(angle) * rr
            val ny = cy + sin(angle) * rr
            val pulse = (sin(phase * 2.6f + i * 0.9f) + 1f) * 0.5f
            val isAmber = i % 3 == 0
            canvas.drawCircle(nx, ny, (4f + pulse * 5f) * d,
                if (isAmber) amberGlowPaint else cyanGlowPaint)
            canvas.drawCircle(nx, ny, (1.8f + pulse * 1.2f) * d,
                if (isAmber) amberPaint else cyanBrightPaint)
        }

        // Right-hand node telemetry strip
        val infoLeft = cx + r + 20f * d
        val infoRight = w - pad - 10f * d
        if (infoRight - infoLeft > 70f * d) {
            val lineH = 18f * d
            val rows = listOf(
                "NODES  : 08 ACTIVE",
                "SWEEP  : ${sweepAngle.toInt()}°",
                "LOAD   : ${metrics.cpuPct}%",
                "SIGNAL : ${metrics.signalPct}%",
                "UPLINK : ${metrics.network}"
            )
            for (i in rows.indices) {
                canvas.drawText(rows[i], infoLeft, top + 30f * d + i * lineH,
                    if (i == 1) amberValuePaint else smallPaint)
            }
            val miniBarTop = top + 30f * d + rows.size * lineH + 4f * d
            val barMaxW = infoRight - infoLeft
            for (i in 0..3) {
                val by = miniBarTop + i * 10f * d
                canvas.drawLine(infoLeft, by, infoLeft + barMaxW, by, gaugeTrack)
                val frac = barValues[i * 4] * 0.8f + animEnergy * 0.2f
                canvas.drawLine(infoLeft, by, infoLeft + barMaxW * frac.coerceIn(0.06f, 1f), by,
                    if (i % 2 == 0) cyanBrightPaint else amberPaint)
            }
        }
    }

    private fun drawDualWaveforms(canvas: Canvas, w: Float) {
        val left = pad + 10f * d
        val right = w - pad - 10f * d
        val midY = (waveTop + waveBottom) * 0.5f
        val amp = (waveBottom - waveTop) * 0.36f * (0.35f + animEnergy * 0.85f)
        canvas.drawText("SIGNAL WAVEFORMS", left, waveTop + 10f * d, labelPaint)
        canvas.drawLine(left, midY, right, midY, gridPaint)

        val span = right - left
        val steps = 72
        var prevCyanX = left
        var prevCyanY = midY + sin(phase * 2f) * amp * 0.7f
        var prevAmberX = left
        var prevAmberY = midY + sin(phase * 1.4f + 1.1f) * amp * 0.55f
        for (i in 1..steps) {
            val t = i.toFloat() / steps
            val x = left + span * t
            val cy = midY + sin(t * 12f - phase * 3.2f) * amp * (0.65f + 0.35f * sin(t * 5f + phase))
            val ay = midY + sin(t * 8.5f - phase * 2.1f + 1.6f) * amp * 0.75f
            canvas.drawLine(prevCyanX, prevCyanY, x, cy, cyanPaint)
            canvas.drawLine(prevAmberX, prevAmberY, x, ay, amberPaint)
            prevCyanX = x; prevCyanY = cy
            prevAmberX = x; prevAmberY = ay
        }
        canvas.drawLine(left, waveBottom, right, waveBottom, gridPaint)
    }

    private fun drawEqualizerBars(canvas: Canvas, w: Float) {
        val left = pad + 10f * d
        val right = w - pad - 10f * d
        canvas.drawText("TELEMETRY SPECTRUM", left, barsTop + 10f * d, labelPaint)
        val baseY = barsBottom
        val maxH = barsBottom - barsTop - 16f * d
        val slot = (right - left) / BAR_COUNT
        val barW = (slot * 0.58f).coerceAtLeast(1.5f * d)
        for (i in barValues.indices) {
            val x = left + i * slot + (slot - barW) * 0.5f
            val bh = maxH * barValues[i]
            canvas.drawLine(x + barW * 0.5f, baseY, x + barW * 0.5f, baseY - bh,
                if (barValues[i] > 0.72f) amberGlowPaint else cyanGlowPaint)
            canvas.drawLine(x + barW * 0.5f, baseY, x + barW * 0.5f, baseY - bh,
                if (barValues[i] > 0.72f) amberPaint else cyanBrightPaint)
        }
        canvas.drawLine(left, baseY, right, baseY, gridPaint)
    }

    private fun drawSpiderAndGauges(canvas: Canvas, w: Float) {
        val left = pad + 10f * d
        val right = w - pad - 10f * d
        val centerY = (bottomTop + bottomBottom) * 0.5f + 6f * d
        val spiderR = min((bottomBottom - bottomTop) * 0.36f, (right - left) * 0.23f)
        val cx = left + spiderR + 12f * d
        canvas.drawText("CORE LOAD // HEX", left, bottomTop + 11f * d, labelPaint)

        val values = floatArrayOf(
            animCpu / 100f,
            animRam / 100f,
            animSignal / 100f,
            (animBattery / 100f).coerceIn(0f, 1f),
            (0.25f + animEnergy * 0.65f).coerceIn(0f, 1f),
            animStorage / 100f
        )
        val axes = listOf("CPU", "MEM", "SIG", "BAT", "NET", "I/O")

        // Hexagonal grid rings (3 levels)
        for (ring in 1..3) {
            val rr = spiderR * ring / 3f
            drawPolygon(canvas, cx, centerY, rr, if (ring == 3) cyanPaint else gridPaint)
        }
        for (i in 0..5) {
            val a = (-90f + i * 60f) * PI_F / 180f
            val ex = cx + cos(a) * spiderR
            val ey = centerY + sin(a) * spiderR
            canvas.drawLine(cx, centerY, ex, ey, gridPaint)
            val lx = cx + cos(a) * (spiderR + 12f * d)
            val ly = centerY + sin(a) * (spiderR + 11f * d)
            canvas.drawText(axes[i], lx - smallPaint.measureText(axes[i]) * 0.5f, ly + 3f * d, dimPaint)
        }
        // Animated value polygon
        var firstX = 0f; var firstY = 0f
        var prevX = 0f; var prevY = 0f
        for (i in 0..5) {
            val a = (-90f + i * 60f) * PI_F / 180f
            val rr = spiderR * values[i].coerceIn(0.06f, 1f)
            val px = cx + cos(a) * rr
            val py = centerY + sin(a) * rr
            if (i == 0) { firstX = px; firstY = py }
            else {
                canvas.drawLine(prevX, prevY, px, py, cyanBrightPaint)
                canvas.drawLine(cx, centerY, px, py, amberSpokePaint)
            }
            prevX = px; prevY = py
        }
        canvas.drawLine(prevX, prevY, firstX, firstY, cyanBrightPaint)
        // Small amber vertex dots
        for (i in 0..5) {
            val a = (-90f + i * 60f) * PI_F / 180f
            val rr = spiderR * values[i].coerceIn(0.06f, 1f)
            canvas.drawCircle(cx + cos(a) * rr, centerY + sin(a) * rr, 2.2f * d, amberPaint)
        }

        // Three circular arc gauges on the right
        val gaugeLeft = cx + spiderR + 28f * d
        val gaugeRight = right
        val gaugeW = gaugeRight - gaugeLeft
        if (gaugeW > 60f * d) {
            val gaugeR = min((bottomBottom - bottomTop) / 7.2f, gaugeW * 0.22f)
            val gcx = gaugeLeft + gaugeR + 6f * d
            val labels = listOf("CPU LOAD", "MEMORY", "SIGNAL")
            val vals = listOf(animCpu, animRam, animSignal)
            val step = (bottomBottom - bottomTop - 28f * d) / 3f
            for (i in 0..2) {
                val gcy = bottomTop + 26f * d + step * (i + 0.5f)
                canvas.drawArc(gcx - gaugeR, gcy - gaugeR, gcx + gaugeR, gcy + gaugeR,
                    135f, 270f, false, gaugeTrack)
                canvas.drawArc(gcx - gaugeR, gcy - gaugeR, gcx + gaugeR, gcy + gaugeR,
                    135f, 270f * (vals[i] / 100f).coerceIn(0f, 1f), false,
                    if (i == 0) amberPaint else cyanBrightPaint)
                val label = labels[i]
                val pct = "${vals[i].toInt()}%"
                val tx = gcx + gaugeR + 12f * d
                canvas.drawText(label, tx, gcy - 2f * d, labelPaint)
                canvas.drawText(pct, tx, gcy + 15f * d,
                    if (i == 0) amberValuePaint else valuePaint)
            }
        }
    }

    private fun drawPolygon(canvas: Canvas, cx: Float, cy: Float, radius: Float, paint: Paint) {
        var px = cx
        var py = cy - radius
        for (i in 1..5) {
            val a = (-90f + i * 60f) * PI_F / 180f
            val nx = cx + cos(a) * radius
            val ny = cy + sin(a) * radius
            canvas.drawLine(px, py, nx, ny, paint)
            px = nx; py = ny
        }
        canvas.drawLine(px, py, cx, cy - radius, paint)
    }

    private fun linePaint(color: String, alpha: Int, width: Float): Paint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = Color.parseColor(color)
            this.alpha = alpha
            this.style = Paint.Style.STROKE
            this.strokeWidth = width
            this.strokeCap = Paint.Cap.ROUND
        }

    private fun textPaint(color: String, size: Float, style: Int = Typeface.NORMAL): Paint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = Color.parseColor(color)
            this.textSize = size
            this.typeface = Typeface.create(mono, style)
        }

    private companion object {
        const val FRAME_INTERVAL_MS = 33L // ~30 fps, low battery drain
        const val BAR_COUNT = 28
        const val PI_F = 3.14159265f
    }
}
