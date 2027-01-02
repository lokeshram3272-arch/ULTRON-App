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
import android.view.animation.LinearInterpolator
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Animated 3D wireframe sphere + orbiting rings for the Ultron splash.
 * Pure Canvas (no OpenGL) so it runs on any device.
 */
class UltronWireframeView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private val amber = Color.parseColor("#FF9100")
    private val crimson = Color.parseColor("#FF2A2A")
    private val dimLine = Color.parseColor("#55FF5A1A")

    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(1.2f)
        color = amber
    }
    private val dimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(0.8f)
        color = dimLine
    }
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(1.4f)
        color = crimson
    }
    private val nodePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.parseColor("#FFCC66")
    }
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }

    private var rotY = 0f
    private var rotX = 0.35f
    private var pulse = 0f
    private val animator = ValueAnimator.ofFloat(0f, (2f * PI).toFloat()).apply {
        duration = 5200L
        repeatCount = ValueAnimator.INFINITE
        interpolator = LinearInterpolator()
        addUpdateListener {
            val v = it.animatedValue as Float
            rotY = v
            pulse = (sin(v * 1.4f) + 1f) / 2f
            invalidate()
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (!animator.isStarted) animator.start() else animator.resume()
    }

    override fun onDetachedFromWindow() {
        animator.pause()
        super.onDetachedFromWindow()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w <= 0 || h <= 0) return
        val cx = w / 2f
        val cy = h / 2f
        val r = minOf(w, h) * 0.42f
        glowPaint.shader = RadialGradient(
            cx, cy, r,
            intArrayOf(
                Color.argb(90, 255, 120, 30),
                Color.argb(35, 255, 60, 20),
                Color.TRANSPARENT
            ),
            floatArrayOf(0f, 0.45f, 1f),
            Shader.TileMode.CLAMP
        )
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cx = width / 2f
        val cy = height / 2f
        val baseR = minOf(width, height) * 0.30f
        val r = baseR * (0.96f + pulse * 0.06f)

        // Pulsing core glow
        glowPaint.alpha = (70 + pulse * 60).toInt()
        canvas.drawCircle(cx, cy, r * 1.45f, glowPaint)

        // Latitude rings
        for (lat in -2..2) {
            val latAngle = lat * (PI / 7.0)
            val ringR = (r * cos(latAngle)).toFloat()
            val yOff = (r * sin(latAngle)).toFloat()
            drawRing3D(canvas, cx, cy, ringR, yOff, rotY, rotX, if (lat == 0) linePaint else dimPaint)
        }
        // Longitude rings
        for (i in 0 until 6) {
            val lng = i * (PI / 6.0)
            drawLongitude(canvas, cx, cy, r, lng + rotY, rotX, dimPaint)
        }

        // Tilted orbiting rings
        drawOrbit(canvas, cx, cy, r * 1.28f, rotY * 1.2f, 0.55f, ringPaint)
        drawOrbit(canvas, cx, cy, r * 1.55f, -rotY * 0.8f, -0.95f, linePaint)

        // Orbiting nodes
        drawNode(canvas, cx, cy, r * 1.28f, rotY * 1.2f, 0.55f, rotY * 1.6f)
        drawNode(canvas, cx, cy, r * 1.28f, rotY * 1.2f, 0.55f, rotY * 1.6f + PI.toFloat())
        drawNode(canvas, cx, cy, r * 1.55f, -rotY * 0.8f, -0.95f, -rotY * 1.1f + 1f)

        // Core
        nodePaint.color = Color.argb((160 + pulse * 70).toInt(), 255, 120, 40)
        canvas.drawCircle(cx, cy, dp(3.5f), nodePaint)
    }

    private fun drawRing3D(
        canvas: Canvas, cx: Float, cy: Float, radius: Float, yOff: Float,
        rotY: Float, rotX: Float, paint: Paint
    ) {
        if (radius <= 1f) return
        val steps = 72
        var prevX = 0f; var prevY = 0f; var first = true
        for (i in 0..steps) {
            val a = (i.toFloat() / steps) * 2f * PI.toFloat()
            val x3 = radius * cos(a)
            val z3 = radius * sin(a)
            val xr = (x3 * cos(rotY) - z3 * sin(rotY)).toFloat()
            val zr = (x3 * sin(rotY) + z3 * cos(rotY)).toFloat()
            val yr = yOff
            val y2 = (yr * cos(rotX) - zr * sin(rotX)).toFloat()
            val x2 = cx + xr
            val yy = cy + y2
            if (!first) canvas.drawLine(prevX, prevY, x2, yy, paint)
            prevX = x2; prevY = yy; first = false
        }
    }

    private fun drawLongitude(
        canvas: Canvas, cx: Float, cy: Float, r: Float, lng: Double, rotX: Float, paint: Paint
    ) {
        val steps = 72
        var prevX = 0f; var prevY = 0f; var first = true
        for (i in 0..steps) {
            val lat = (i.toFloat() / steps) * PI.toFloat() - (PI.toFloat() / 2f)
            val x3 = (r * cos(lat) * cos(lng)).toFloat()
            val y3 = (r * sin(lat)).toFloat()
            val z3 = (r * cos(lat) * sin(lng)).toFloat()
            val y2 = (y3 * cos(rotX) - z3 * sin(rotX)).toFloat()
            val x2 = cx + x3
            val yy = cy + y2
            if (!first) canvas.drawLine(prevX, prevY, x2, yy, paint)
            prevX = x2; prevY = yy; first = false
        }
    }

    private fun drawOrbit(
        canvas: Canvas, cx: Float, cy: Float, radius: Float, spin: Float, tilt: Float, paint: Paint
    ) {
        val steps = 96
        var prevX = 0f; var prevY = 0f; var first = true
        for (i in 0..steps) {
            val a = (i.toFloat() / steps) * 2f * PI.toFloat() + spin
            val x3 = radius * cos(a)
            val z3 = radius * sin(a)
            val y3 = 0f
            val yTilt = (y3 * cos(tilt) - z3 * sin(tilt)).toFloat()
            val zTilt = (y3 * sin(tilt) + z3 * cos(tilt)).toFloat()
            val y2 = (yTilt * cos(0.35f) - zTilt * sin(0.35f)).toFloat()
            if (!first) canvas.drawLine(prevX, prevY, cx + x3, cy + y2, paint)
            prevX = cx + x3; prevY = cy + y2; first = false
        }
    }

    private fun drawNode(
        canvas: Canvas, cx: Float, cy: Float, radius: Float, spin: Float, tilt: Float, angle: Float
    ) {
        val x3 = radius * cos(angle)
        val z3 = radius * sin(angle)
        val yTilt = (-z3 * sin(tilt)).toFloat()
        val zTilt = (z3 * cos(tilt)).toFloat()
        val y2 = (yTilt * cos(0.35f) - zTilt * sin(0.35f)).toFloat()
        val depth = ((zTilt + radius) / (2f * radius)).coerceIn(0.2f, 1f)
        nodePaint.alpha = (120 + 135 * depth).toInt()
        canvas.drawCircle(cx + x3, cy + y2, dp(3f) * (0.7f + 0.5f * depth), nodePaint)
    }

    private fun dp(v: Float): Float = v * resources.displayMetrics.density
}
