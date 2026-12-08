package com.thunder.smartpage

import android.animation.TimeInterpolator
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Matrix
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.view.View
import android.view.ViewGroup
import kotlin.math.cos
import kotlin.math.exp

/**
 * Liquid glass background: bends a small (so already soft) copy of the wallpaper near the rounded edge and lights the rim.
 * One shader pass per card, no live capture. Without a wallpaper bitmap it is clear glass over the window blur.
 */
internal class LiquidGlass(private val radius: Float, private val tint: Int, private val density: Float) : Drawable() {

    private val shader = RuntimeShader(AGSL)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { shader = this@LiquidGlass.shader }
    private var image: Bitmap? = null
    private var imageShader: BitmapShader? = null

    override fun draw(canvas: Canvas) {
        val view = callback as? View ?: return
        val w = bounds.width().toFloat()
        val h = bounds.height().toFloat()
        if (w <= 0f || h <= 0f) return
        // position inside the window (the page's own slide is left out: the glass travels with the page)
        var x = 0f
        var y = 0f
        var v = view
        while (true) {
            val p = v.parent as? View ?: break
            x += v.left + v.translationX - p.scrollX
            y += v.top + v.translationY - p.scrollY
            v = p
        }
        val bmp = backdrop
        if (bmp !== image || imageShader == null) {
            image = bmp
            imageShader = BitmapShader(bmp ?: EMPTY, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
                .apply { filterMode = BitmapShader.FILTER_MODE_LINEAR }
        }
        val source = imageShader!!
        if (bmp != null && v.width > 0) {
            source.setLocalMatrix(Matrix().apply { setScale(v.width / bmp.width.toFloat(), v.height / bmp.height.toFloat()) })
        }
        shader.setInputShader("image", source)
        shader.setFloatUniform("hasImage", if (bmp != null) 1f else 0f)
        shader.setFloatUniform("size", w, h)
        shader.setFloatUniform("origin", x, y)
        shader.setFloatUniform("radius", minOf(radius, w / 2f, h / 2f))
        shader.setFloatUniform("edge", 22f * density)
        shader.setFloatUniform("px", density)
        shader.setColorUniform("tint", tint)
        canvas.drawRect(bounds, paint)
    }

    override fun getOutline(outline: Outline) = outline.setRoundRect(bounds, radius)
    override fun setAlpha(alpha: Int) { paint.alpha = alpha }
    override fun setColorFilter(colorFilter: ColorFilter?) { paint.colorFilter = colorFilter }
    @Deprecated("Deprecated in Java")
    override fun getOpacity() = PixelFormat.TRANSLUCENT

    companion object {
        var backdrop: Bitmap? = null
        private val EMPTY: Bitmap by lazy { Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888) }

        /** Redraws every glass background under [v] (after a scroll or a move). */
        fun refresh(v: View) {
            (v.background as? LiquidGlass)?.invalidateSelf()
            if (v is ViewGroup) for (i in 0 until v.childCount) refresh(v.getChildAt(i))
        }

        /** Damped spring: overshoots a little, then settles. */
        val spring = TimeInterpolator { t -> if (t >= 1f) 1f else 1f - exp(-6f * t) * cos(10f * t) }

        private const val AGSL = """
            uniform shader image;
            uniform float hasImage;
            uniform float2 size;
            uniform float2 origin;
            uniform float radius;
            uniform float edge;
            uniform float px;
            layout(color) uniform half4 tint;

            float box(float2 p) {
                float2 q = abs(p) - size * 0.5 + radius;
                return length(max(q, 0.0)) + min(max(q.x, q.y), 0.0) - radius;
            }

            half4 main(float2 c) {
                float2 p = c - size * 0.5;
                float d = box(p);
                float cover = clamp(0.5 - d, 0.0, 1.0);
                float2 g = float2(box(p + float2(1.0, 0.0)) - box(p - float2(1.0, 0.0)),
                                  box(p + float2(0.0, 1.0)) - box(p - float2(0.0, 1.0)));
                float2 n = g / max(length(g), 0.001);
                float bend = clamp(1.0 + d / edge, 0.0, 1.0);
                bend *= bend;
                float2 at = origin + c - n * bend * edge * 1.6;
                half4 base = image.eval(at);
                half3 glass = mix(base.rgb, tint.rgb, tint.a);
                float a = mix(tint.a, 1.0, hasImage);
                glass = mix(tint.rgb, glass, hasImage);
                float rim = clamp(1.0 + d / (1.6 * px), 0.0, 1.0);
                float lit = pow(abs(dot(n, float2(0.6, 0.8))), 3.0);
                float shine = rim * (0.12 + 0.6 * lit) + bend * lit * 0.12;
                float outA = clamp(a + shine, 0.0, 1.0);
                half3 col = min(glass * a + half3(shine), half3(outA));
                return half4(col, outA) * cover;
            }
        """
    }
}
