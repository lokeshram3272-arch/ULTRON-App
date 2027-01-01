package com.aether.app

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.util.AttributeSet
import android.view.View

/**
 * Ambient deep-space HUD backdrop with cyan/violet radial glows and subtle reticle geometry.
 */
class AetherHudBackdropView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private val topGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val bottomGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val dotGridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(20, 125, 211, 252)
    }
    private val arcPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.2f
        color = Color.argb(24, 56, 189, 248)
    }

    private var gridStep = 56f

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w <= 0 || h <= 0) return

        gridStep = resources.displayMetrics.density * 26f

        topGlowPaint.shader = RadialGradient(
            w * 0.22f,
            h * 0.10f,
            maxOf(w, h) * 0.58f,
            intArrayOf(
                Color.argb(48, 0, 229, 255),
                Color.argb(24, 37, 99, 235),
                Color.TRANSPARENT
            ),
            floatArrayOf(0f, 0.45f, 1f),
            Shader.TileMode.CLAMP
        )

        bottomGlowPaint.shader = RadialGradient(
            w * 0.85f,
            h * 0.82f,
            maxOf(w, h) * 0.52f,
            intArrayOf(
                Color.argb(42, 139, 92, 246),
                Color.argb(18, 79, 70, 229),
                Color.TRANSPARENT
            ),
            floatArrayOf(0f, 0.50f, 1f),
            Shader.TileMode.CLAMP
        )
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        canvas.drawColor(Color.rgb(5, 8, 17))
        canvas.drawRect(0f, 0f, w, h, topGlowPaint)
        canvas.drawRect(0f, 0f, w, h, bottomGlowPaint)

        // Subtle HUD micro-grid
        var y = gridStep * 0.5f
        while (y < h) {
            var x = gridStep * 0.5f
            while (x < w) {
                canvas.drawCircle(x, y, 1.3f, dotGridPaint)
                x += gridStep
            }
            y += gridStep
        }

        // Faint HUD concentric arc accents
        val cx = w * 0.18f
        val cy = h * 0.12f
        canvas.drawCircle(cx, cy, w * 0.36f, arcPaint)
        canvas.drawCircle(cx, cy, w * 0.54f, arcPaint)
    }
}
