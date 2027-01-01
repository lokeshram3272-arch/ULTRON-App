package com.aether.app

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.util.AttributeSet
import android.view.View

/**
 * Soft dark radial and bottom-edge vignette that melts portrait borders seamlessly
 * into the pure #000000 / #050507 AMOLED background with zero harsh square edges.
 */
class UltronVignetteView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private val radialPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val bottomFadePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val topFadePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val radialMatrix = Matrix()

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w <= 0 || h <= 0) return

        val wf = w.toFloat()
        val hf = h.toFloat()
        val cx = wf * 0.5f
        val cy = hf * 0.44f
        val rx = wf * 0.50f
        val ry = hf * 0.50f

        val bg = Color.rgb(0, 0, 0)
        val gradient = RadialGradient(
            cx,
            cy,
            rx,
            intArrayOf(
                Color.TRANSPARENT,
                Color.TRANSPARENT,
                Color.argb(145, 0, 0, 0),
                Color.argb(242, 0, 0, 0),
                bg
            ),
            floatArrayOf(0f, 0.54f, 0.78f, 0.93f, 1f),
            Shader.TileMode.CLAMP
        )
        radialMatrix.setScale(1f, ry / rx, cx, cy)
        gradient.setLocalMatrix(radialMatrix)
        radialPaint.shader = gradient

        bottomFadePaint.shader = LinearGradient(
            0f,
            hf * 0.74f,
            0f,
            hf,
            intArrayOf(Color.TRANSPARENT, Color.argb(190, 0, 0, 0), bg),
            floatArrayOf(0f, 0.58f, 1f),
            Shader.TileMode.CLAMP
        )

        topFadePaint.shader = LinearGradient(
            0f,
            0f,
            0f,
            hf * 0.14f,
            intArrayOf(bg, Color.TRANSPARENT),
            null,
            Shader.TileMode.CLAMP
        )
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        canvas.drawRect(0f, 0f, w, h, radialPaint)
        canvas.drawRect(0f, 0f, w, h, topFadePaint)
        canvas.drawRect(0f, 0f, w, h, bottomFadePaint)
    }
}
