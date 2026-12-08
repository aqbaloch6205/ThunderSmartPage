package com.thunder.smartpage

import android.animation.TimeInterpolator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Outline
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
internal class FrostPill(context: Context, private val night: Boolean, private val corner: Float) : LinearLayout(context) {

    var scroller: View? = null
    var content: View? = null
    private val node = RenderNode("pill").apply {
        setRenderEffect(RenderEffect.createBlurEffect(48f, 48f, Shader.TileMode.CLAMP))
    }

    init {
        setWillNotDraw(false)
        clipToOutline = true
        outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) = outline.setRoundRect(0, 0, view.width, view.height, corner)
        }
    }

    override fun onDraw(canvas: Canvas) {
        val s = scroller ?: return
        val c = content ?: return
        if (!canvas.isHardwareAccelerated || width == 0) return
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
        canvas.drawColor(if (night) Color.argb(110, 30, 32, 42) else Color.argb(90, 248, 250, 255))
    }
}
