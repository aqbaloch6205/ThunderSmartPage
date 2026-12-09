package com.thunder.smartpage

import android.animation.TimeInterpolator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.RenderEffect
import android.graphics.RenderNode
import android.graphics.Shader
import android.view.View
import android.view.ViewOutlineProvider
import android.widget.LinearLayout
import kotlin.math.cos
import kotlin.math.exp

internal object Motion {
    /** Damped spring: a small overshoot, then rest. */
    val spring = TimeInterpolator { t -> if (t >= 1f) 1f else 1f - exp(-7f * t) * cos(8f * t) }

    /** Average colour of the wallpaper, set once it is loaded: the solid base under the frosted pill. */
    var wallColor: Int? = null
}

/** A pill that blurs the PAGE behind it (the cards scrolling under), not the wallpaper. */
/** [thick] = a stronger tint, for sheets that carry text and tiles. */
internal class FrostPill(context: Context, private val night: Boolean, private val corner: Float, private val thick: Boolean = false) : LinearLayout(context) {

    var scroller: View? = null
    var content: View? = null
    private val node = RenderNode("pill").apply {
        setRenderEffect(RenderEffect.createBlurEffect(36f, 36f, Shader.TileMode.CLAMP))
    }

    private val sheenPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val rect = RectF()

    init {
        setWillNotDraw(false)
        clipToOutline = true
        outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) = outline.setRoundRect(0, 0, view.width, view.height, corner)
        }
    }

    override fun onDraw(canvas: Canvas) {
        if (!canvas.isHardwareAccelerated || width == 0) return
        val s = scroller
        val c = content
        if (s != null && c != null) {
            node.setPosition(0, 0, width, height)
            val rec = node.beginRecording()
            try {
                rec.drawColor(Motion.wallColor ?: if (night) Color.rgb(30, 33, 42) else Color.rgb(190, 202, 218))
                rec.translate(s.left + c.left - x, s.top + c.top - s.scrollY - y)
                c.draw(rec)
            } finally {
                node.endRecording()
            }
            canvas.drawRenderNode(node)
        } else {
            // no page behind (over the home screen): the window's own blur is the glass, so this only adds a firmer tint
            canvas.drawColor(if (night) Color.argb(205, 22, 24, 32) else Color.argb(215, 244, 247, 253))
        }
        // Same recipe as the engine's dock glass: light tint over the blur, white sheen at the top, 1dp rim fading out downward.
        canvas.drawColor(
            if (thick) { if (night) Color.argb(150, 26, 28, 38) else Color.argb(150, 248, 250, 255) }
            else if (night) Color.argb(52, 30, 32, 42) else Color.argb(46, 255, 255, 255)
        )
        val w = width.toFloat()
        val h = height.toFloat()
        val d = resources.displayMetrics.density
        sheenPaint.shader = LinearGradient(0f, 0f, 0f, minOf(h * 0.55f, 32f * d), Color.argb(36, 255, 255, 255), Color.TRANSPARENT, Shader.TileMode.CLAMP)
        rect.set(0f, 0f, w, h)
        canvas.drawRoundRect(rect, corner, corner, sheenPaint)
        rimPaint.strokeWidth = d
        rimPaint.shader = LinearGradient(
            0f, 0f, 0f, h,
            intArrayOf(Color.argb(51, 255, 255, 255), Color.TRANSPARENT, Color.argb(15, 255, 255, 255)),
            floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP
        )
        rect.set(d / 2, d / 2, w - d / 2, h - d / 2)
        canvas.drawRoundRect(rect, corner - d / 2, corner - d / 2, rimPaint)
    }
}
