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
 * Soft radial black vignette + four directional edge fades that completely melt
 * the ultron.png portrait's square borders into the pure #000000 AMOLED canvas.
 */
class UltronVignetteView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private val radialPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val topFadePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val bottomFadePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val leftFadePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rightFadePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val radialMatrix = Matrix()

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w <= 0 || h <= 0) return

        val wf = w.toFloat()
        val hf = h.toFloat()
        val black = Color.rgb(0, 0, 0)

        // Elliptical radial falloff centered slightly above middle; reaches solid
        // black well before the bitmap boundary so no faint square edge survives.
        val cx = wf * 0.50f
        val cy = hf * 0.45f
        val rx = wf * 0.56f
        val ry = hf * 0.54f

        val gradient = RadialGradient(
            cx,
            cy,
            rx,
            intArrayOf(
                Color.TRANSPARENT,
                Color.TRANSPARENT,
                Color.argb(45, 0, 0, 0),
                Color.argb(140, 0, 0, 0),
                Color.argb(235, 0, 0, 0),
                Color.argb(253, 0, 0, 0),
                black
            ),
            floatArrayOf(0f, 0.40f, 0.58f, 0.72f, 0.84f, 0.92f, 0.98f),
            Shader.TileMode.CLAMP
        )
        radialMatrix.setScale(1f, ry / rx, cx, cy)
        gradient.setLocalMatrix(radialMatrix)
        radialPaint.shader = gradient

        topFadePaint.shader = LinearGradient(
            0f, 0f, 0f, hf * 0.16f,
            intArrayOf(black, Color.argb(120, 0, 0, 0), Color.TRANSPARENT),
            floatArrayOf(0f, 0.42f, 1f),
            Shader.TileMode.CLAMP
        )

        bottomFadePaint.shader = LinearGradient(
            0f, hf * 0.70f, 0f, hf,
            intArrayOf(Color.TRANSPARENT, Color.argb(150, 0, 0, 0), black),
            floatArrayOf(0f, 0.58f, 1f),
            Shader.TileMode.CLAMP
        )

        leftFadePaint.shader = LinearGradient(
            0f, 0f, wf * 0.15f, 0f,
            intArrayOf(black, Color.TRANSPARENT),
            null,
            Shader.TileMode.CLAMP
        )

        rightFadePaint.shader = LinearGradient(
            wf * 0.85f, 0f, wf, 0f,
            intArrayOf(Color.TRANSPARENT, black),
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
        canvas.drawRect(0f, 0f, w, h, leftFadePaint)
        canvas.drawRect(0f, 0f, w, h, rightFadePaint)
    }
}
