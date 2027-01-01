package com.aether.app

import android.content.Context
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Shader
import android.util.AttributeSet
import androidx.appcompat.widget.AppCompatTextView

/**
 * Renders the header title with a cyan-to-electric-blue-to-violet horizontal gradient shader.
 */
class GradientTextView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : AppCompatTextView(context, attrs, defStyleAttr) {

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w > 0) {
            applyGradient(w.toFloat())
        }
    }

    override fun onTextChanged(
        text: CharSequence?,
        start: Int,
        lengthBefore: Int,
        lengthAfter: Int
    ) {
        super.onTextChanged(text, start, lengthBefore, lengthAfter)
        if (width > 0) {
            applyGradient(width.toFloat())
        }
    }

    private fun applyGradient(viewWidth: Float) {
        val textWidth = paint.measureText(text?.toString().orEmpty()).coerceAtLeast(viewWidth)
        paint.shader = LinearGradient(
            0f,
            0f,
            textWidth,
            0f,
            intArrayOf(
                Color.rgb(165, 243, 252),
                Color.rgb(0, 229, 255),
                Color.rgb(59, 130, 246),
                Color.rgb(167, 139, 250)
            ),
            null,
            Shader.TileMode.CLAMP
        )
        invalidate()
    }
}
