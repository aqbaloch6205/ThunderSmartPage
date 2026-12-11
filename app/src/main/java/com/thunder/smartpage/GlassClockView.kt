package com.thunder.smartpage

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.view.View
import java.util.concurrent.Executors

/**
 * The liquid glass clock as a card on the Smart page. Same glass as the home widget ([GlassClock]); what it bends is what the page
 * shows behind it: the wallpaper, frosted the way the page frosts it (tiny copy, scaled up), under the page's tint.
 * Redrawn on the minute while it is on screen, off the UI thread.
 */
internal class GlassClockView(context: Context, private val night: Boolean) : View(context) {

    private val main = Handler(Looper.getMainLooper())
    private var image: Bitmap? = null
    private var generation = 0
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val dst = Rect()

    private val tick = object : Runnable {
        override fun run() {
            render()
            main.postDelayed(this, 60_000L - System.currentTimeMillis() % 60_000L + 120L)
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        main.removeCallbacks(tick)
        main.post(tick)
    }

    /** The page opened (or came back): the clock comes into focus and settles, like on the home screen. */
    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility == VISIBLE) { if (image != null) intro() else introPending = true; render() } // render: the style may have changed
    }

    private var introPending = true
    private var intro: android.animation.ValueAnimator? = null
    private val ease = android.view.animation.PathInterpolator(0.2f, 0f, 0f, 1f)

    private fun intro() {
        introPending = false
        intro?.cancel()
        val d = resources.displayMetrics.density
        pivotX = width / 2f
        pivotY = height * 0.6f
        intro = android.animation.ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 820L
            startDelay = 90L
            addUpdateListener {
                val t = it.animatedFraction
                val e = ease.getInterpolation(t)
                val wobble = kotlin.math.exp(-5.5f * t) * kotlin.math.sin(t * 9.5f)
                scaleX = 0.9f + 0.1f * e + 0.025f * wobble
                scaleY = 0.9f + 0.1f * e - 0.02f * wobble
                translationY = 14f * d * (1f - e)
                alpha = 0.15f + 0.85f * ease.getInterpolation(minOf(1f, t * 1.6f))
                val b = 14f * d * (1f - ease.getInterpolation(minOf(1f, t * 1.3f)))
                setRenderEffect(if (b > 0.5f) android.graphics.RenderEffect.createBlurEffect(b, b, android.graphics.Shader.TileMode.DECAL) else null)
            }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(a: android.animation.Animator) {
                    scaleX = 1f; scaleY = 1f; translationY = 0f; alpha = 1f; setRenderEffect(null)
                }
            })
            start()
        }
    }

    override fun onDetachedFromWindow() {
        intro?.cancel()
        introPending = true
        main.removeCallbacks(tick)
        generation++
        super.onDetachedFromWindow()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        if (w > 0 && h > 0 && (w != oldw || h != oldh)) post { render() }
    }

    override fun onDraw(canvas: Canvas) {
        val b = image ?: return
        dst.set(0, 0, width, height)
        canvas.drawBitmap(b, null, dst, paint)
    }

    private fun render() {
        val w = width
        val h = height
        if (w <= 0 || h <= 0 || !isAttachedToWindow) return
        // where the card sits in the page (the page's own slide left out: the background slides with it)
        var x = 0f
        var y = 0f
        var v: View = this
        while (true) {
            val p = v.parent as? View ?: break
            x += v.left - p.scrollX
            y += v.top - p.scrollY
            v = p
        }
        val sw = v.width.coerceAtLeast(w)
        val sh = v.height.coerceAtLeast(h)
        val density = resources.displayMetrics.density
        val app = context.applicationContext
        val gen = ++generation
        worker.execute {
            val out = try {
                // the page's background: a tiny centre-cropped wallpaper (so already frosted), scaled up, then its tint
                val tw = 128
                val th = (tw * sh / sw.toFloat()).toInt().coerceAtLeast(1)
                val tiny = Bitmap.createBitmap(tw, th, Bitmap.Config.ARGB_8888)
                Canvas(tiny).apply {
                    scale(tw / sw.toFloat(), th / sh.toFloat())
                    Wallpaper.draw(app, this, sw, sh, 0.5f)
                }
                val back = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                Canvas(back).apply {
                    translate(-x, -y)
                    scale(sw / tw.toFloat(), sh / th.toFloat())
                    drawBitmap(tiny, 0f, 0f, Paint(Paint.FILTER_BITMAP_FLAG))
                    setMatrix(null)
                    drawColor(if (night) Color.argb(80, 12, 14, 20) else Color.argb(45, 232, 236, 245))
                }
                tiny.recycle()
                // on the soft page background the glass needs a little more body and a firmer shadow to read
                GlassClock.draw(app, back, density, if (night) 0.38f else 0.5f, if (night) 0.32f else 0.22f, GlassClockPrefs.defaultStyle(app), GlassClockPrefs.slogan(app)).also { back.recycle() }
            } catch (t: Throwable) {
                GlassLog.e("glass clock card failed", t)
                null
            }
            main.post {
                if (gen != generation || out == null) return@post
                image = out
                invalidate()
                if (introPending && windowVisibility == VISIBLE) intro()
            }
        }
    }

    companion object {
        private val worker = Executors.newSingleThreadExecutor()
    }
}
