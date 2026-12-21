package com.ultron.app

import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.util.AttributeSet
import android.view.View
import kotlin.math.max
import kotlin.math.min
import kotlin.random.Random

class WaveformView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private val barCount = 28
    private val levels = FloatArray(barCount) { 0.15f }
    private val targets = FloatArray(barCount) { 0.2f }
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }

    private var phase = 0f
    private var active = true

    private val tick = object : Runnable {
        override fun run() {
            phase += 0.18f
            for (i in 0 until barCount) {
                if (Random.nextFloat() < 0.25f) {
                    targets[i] = if (active) (0.18f + Random.nextFloat() * 0.95f) else (0.08f + Random.nextFloat() * 0.18f)
                }
                val t = targets[i]
                levels[i] += (t - levels[i]) * 0.22f
                levels[i] = min(1f, max(0.06f, levels[i]))
            }
            invalidate()
            postDelayed(this, 40L)
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        removeCallbacks(tick)
        post(tick)
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(tick)
        super.onDetachedFromWindow()
    }

    fun setActive(isActive: Boolean) {
        active = isActive
        if (!isActive) {
            for (i in 0 until barCount) targets[i] = 0.12f
        }
    }

    fun pushLevel(amplitude: Float) {
        // amplitude ~0..1
        val a = min(1f, max(0f, amplitude))
        val center = barCount / 2
        for (i in 0 until barCount) {
            val dist = kotlin.math.abs(i - center).toFloat() / center.coerceAtLeast(1)
            val v = (a * (1.1f - dist)) + Random.nextFloat() * 0.08f
            targets[i] = max(targets[i] * 0.6f, min(1f, v))
        }
        active = true
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w > 0 && h > 0) {
            paint.shader = LinearGradient(
                0f, 0f, w.toFloat(), 0f,
                intArrayOf(0xFF4DD7FF.toInt(), 0xFF6F7CFF.toInt(), 0xFFB06CFF.toInt()),
                floatArrayOf(0f, 0.5f, 1f),
                Shader.TileMode.CLAMP
            )
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val gap = w * 0.012f
        val barW = ((w - gap * (barCount + 1)) / barCount).coerceAtLeast(4f)
        val mid = h / 2f
        val maxH = h * 0.42f
        val radius = barW / 2f
        var x = gap
        for (i in 0 until barCount) {
            val level = levels[i]
            val barH = max(6f, maxH * level)
            val top = mid - barH
            val bottom = mid + barH
            canvas.drawRoundRect(x, top, x + barW, bottom, radius, radius, paint)
            x += barW + gap
        }
    }
}
