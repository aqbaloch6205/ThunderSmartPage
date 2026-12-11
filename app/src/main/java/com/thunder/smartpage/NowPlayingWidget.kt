package com.thunder.smartpage

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BlurMaskFilter
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.widget.RemoteViews
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * "Now playing" in Thunder glass: a frosted slab tinted by the album art (the art blurred and lit from inside, a bright rim, a top
 * sheen), the cover with a soft glow, title / artist, a thin live progress line and glass transport buttons.
 * The slab is a picture redrawn when the song changes; text, progress and buttons are real views so they stay crisp and tappable.
 */
/** Which backdrop the engine-glass widget gets: 1 (default) = glass tinted with the cover's colour, 0 = the blurred cover. Tap "THUNDER OS" to switch. */
internal object NpStyle {
    fun get(ctx: Context): Int = try { ctx.getSharedPreferences("now_playing", Context.MODE_PRIVATE).getInt("style", 1) } catch (_: Throwable) { 1 }
    fun toggle(ctx: Context) {
        try { ctx.getSharedPreferences("now_playing", Context.MODE_PRIVATE).edit().putInt("style", 1 - get(ctx)).apply() } catch (_: Throwable) { }
    }
}

class NowPlayingWidget : AppWidgetProvider() {

    override fun onEnabled(context: Context) = Live.start(context)

    override fun onUpdate(context: Context, mgr: AppWidgetManager, ids: IntArray) {
        Live.start(context)
        Live.push(context, ids)
    }

    override fun onAppWidgetOptionsChanged(context: Context, mgr: AppWidgetManager, id: Int, newOptions: Bundle?) {
        Live.start(context)
        Live.push(context, intArrayOf(id), force = true)
    }

    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            ACTION_PLAY, ACTION_NEXT, ACTION_PREV, ACTION_OPEN, ACTION_STYLE -> {
                Live.start(context)
                when (intent.action) {
                    ACTION_PLAY -> NowPlaying.playPause()
                    ACTION_NEXT -> NowPlaying.next()
                    ACTION_PREV -> NowPlaying.previous()
                    ACTION_STYLE -> { NpStyle.toggle(context); Live.push(context, Live.ids(context), force = true); NowPlaying.poke() }
                    ACTION_OPEN -> if (NowPlaying.state != null) NowPlaying.openApp(context) else openMusic(context)
                }
            }
            else -> super.onReceive(context, intent)
        }
    }

    private fun openMusic(ctx: Context) {
        try {
            ctx.startActivity(Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, Intent.CATEGORY_APP_MUSIC).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (_: Throwable) { }
    }

    companion object {
        private const val ACTION_PLAY = "com.thunder.smartpage.NP_PLAY"
        private const val ACTION_NEXT = "com.thunder.smartpage.NP_NEXT"
        private const val ACTION_PREV = "com.thunder.smartpage.NP_PREV"
        private const val ACTION_OPEN = "com.thunder.smartpage.NP_OPEN"
        private const val ACTION_STYLE = "com.thunder.smartpage.NP_STYLE"

        private fun action(ctx: Context, a: String, code: Int): PendingIntent = PendingIntent.getBroadcast(
            ctx, code, Intent(ctx, NowPlayingWidget::class.java).setAction(a),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        /**
         * The widget's views for [s] at [wPx] x [hPx]; also used by the Smart page card. [engineGlass]: the launcher's glass engine
         * draws live glass behind the widget, so no picture slab (the frost and refraction are real).
         */
        internal fun views(ctx: Context, s: NowPlaying.State?, wPx: Int, hPx: Int, engineGlass: Boolean = false): RemoteViews {
            val rv = RemoteViews(ctx.packageName, layoutFor(ctx, hPx))
            if (engineGlass) rv.setImageViewBitmap(R.id.np_bg, if (NpStyle.get(ctx) == 1) Slab.glassTint(ctx, s?.art, wPx, hPx) else Slab.tint(ctx, s?.art, wPx, hPx))
            else rv.setImageViewBitmap(R.id.np_bg, Slab.get(ctx, s?.art, s?.title, wPx, hPx))
            rv.setImageViewBitmap(R.id.np_art, Slab.cover(ctx, s?.art))
            if (s != null) {
                rv.setTextViewText(R.id.np_title, s.title.ifEmpty { "Unknown" })
                rv.setTextViewText(R.id.np_artist, s.artist.ifEmpty { appName(ctx, s.pkg) })
                rv.setTextViewText(R.id.np_app, appName(ctx, s.pkg))
                progress(ctx, rv, s, wPx, engineGlass)
                rv.setTextViewText(R.id.np_length, if (s.duration > 0) clock(s.duration) else "--:--")
                rv.setImageViewResource(R.id.np_play, if (s.playing) R.drawable.ic_np_pause else R.drawable.ic_np_play)
                rv.setContentDescription(R.id.np_play, if (s.playing) "Pause" else "Play")
            } else {
                rv.setTextViewText(R.id.np_title, "Nothing playing")
                rv.setTextViewText(R.id.np_artist, "Tap to open your music")
                rv.setTextViewText(R.id.np_app, "")
                if (engineGlass) {
                    rv.setImageViewBitmap(R.id.np_seek, Seek.blank())
                    rv.setContentDescription(R.id.np_seek, Seek.desc(null))
                } else rv.setImageViewBitmap(R.id.np_seek, Seek.draw(ctx, seekWidth(ctx, wPx), 0f, Color.WHITE))
                rv.setChronometer(R.id.np_elapsed, android.os.SystemClock.elapsedRealtime(), null, false)
                rv.setTextViewText(R.id.np_length, "--:--")
                rv.setImageViewResource(R.id.np_play, R.drawable.ic_np_play)
            }
            rv.setOnClickPendingIntent(R.id.np_root, action(ctx, ACTION_OPEN, 10))
            rv.setOnClickPendingIntent(R.id.np_play, action(ctx, ACTION_PLAY, 11))
            rv.setOnClickPendingIntent(R.id.np_next, action(ctx, ACTION_NEXT, 12))
            rv.setOnClickPendingIntent(R.id.np_prev, action(ctx, ACTION_PREV, 13))
            rv.setOnClickPendingIntent(R.id.np_brand, action(ctx, ACTION_STYLE, 14))
            return rv
        }

        /** Tall widgets get the full layout (brand line, cover, title, line, transport); short ones the compact one, which still has the cover. */
        internal fun layoutFor(ctx: Context, hPx: Int): Int =
            if (hPx < 150 * ctx.resources.displayMetrics.density) R.layout.widget_now_playing_compact else R.layout.widget_now_playing

        /** The glowing line (coloured by the cover) and the seconds: the Chronometer counts on by itself while playing. */
        internal fun progress(ctx: Context, rv: RemoteViews, s: NowPlaying.State, wPx: Int, engine: Boolean) {
            val now = s.positionNow()
            if (engine) {
                // the line itself is drawn live (AGSL) over this view, by the launcher's engine or by the Smart page card; it only
                // needs the player's clock, passed along in the description
                rv.setImageViewBitmap(R.id.np_seek, Seek.blank())
                rv.setContentDescription(R.id.np_seek, Seek.desc(s))
            } else {
                val f = if (s.duration > 0) (now.toFloat() / s.duration).coerceIn(0f, 1f) else 0f
                rv.setImageViewBitmap(R.id.np_seek, Seek.draw(ctx, seekWidth(ctx, wPx), f, Slab.accent(s.art)))
            }
            rv.setChronometer(R.id.np_elapsed, android.os.SystemClock.elapsedRealtime() - now, null, s.playing)
        }

        /** The line's width in the layout: widget minus padding, the two times and their margins. */
        private fun seekWidth(ctx: Context, wPx: Int): Int {
            val d = ctx.resources.displayMetrics.density
            return (wPx - (36 + 16 + 2 * 40) * d).toInt().coerceAtLeast((60 * d).toInt())
        }

        private fun clock(ms: Long): String {
            val t = ms / 1000
            return if (t >= 3600) "%d:%02d:%02d".format(t / 3600, t / 60 % 60, t % 60) else "%02d:%02d".format(t / 60, t % 60)
        }

        private fun appName(ctx: Context, pkg: String): String = try {
            ctx.packageManager.getApplicationLabel(ctx.packageManager.getApplicationInfo(pkg, 0)).toString()
        } catch (_: Throwable) { pkg }

        internal fun sizeOf(ctx: Context, id: Int): Pair<Int, Int> {
            val o = AppWidgetManager.getInstance(ctx).getAppWidgetOptions(id)
            val d = ctx.resources.displayMetrics.density
            val w = (o.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 320) * d).roundToInt().coerceAtLeast(120)
            val h = (o.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, 160) * d).roundToInt().coerceAtLeast(80)
            return w to h
        }
    }

    /** Keeps the widgets in step with the music: full update when the song or state changes, the progress line every few seconds. */
    internal object Live {
        private val main = Handler(Looper.getMainLooper())
        private var app: Context? = null
        private var lastKey: String? = null

        private val changed: () -> Unit = { app?.let { push(it, allIds(it)) } }

        private val tick = object : Runnable {
            override fun run() {
                val c = app ?: return
                val s = NowPlaying.state
                if (s == null || !s.playing) return
                val pm = c.getSystemService(PowerManager::class.java)
                if (pm?.isInteractive != false) {
                    val mgr = AppWidgetManager.getInstance(c)
                    for (id in allIds(c)) {
                        val (w, h) = sizeOf(c, id)
                        val rv = RemoteViews(c.packageName, layoutFor(c, h))
                        // re-sync the seconds too: the Chronometer drifts from the player over a long song
                        val glass = try { mgr.getAppWidgetOptions(id).getBoolean("thunder_glass", false) } catch (_: Throwable) { false }
                        progress(c, rv, s, w, glass)
                        try { mgr.partiallyUpdateAppWidget(id, rv) } catch (_: Throwable) { }
                    }
                }
                main.postDelayed(this, 4000L)
            }
        }

        fun start(ctx: Context) {
            val c = ctx.applicationContext
            if (app == null) {
                app = c
                NowPlaying.addListener(changed)
            }
            NowPlaying.start(c)
        }

        fun ids(c: Context) = allIds(c)

        private fun allIds(c: Context) = AppWidgetManager.getInstance(c).getAppWidgetIds(ComponentName(c, NowPlayingWidget::class.java))

        fun push(ctx: Context, ids: IntArray, force: Boolean = false) {
            if (ids.isEmpty()) return
            val s = NowPlaying.state
            val key = "${NpStyle.get(ctx)}|${s?.pkg}|${s?.title}|${s?.artist}|${s?.playing}|${s?.art?.generationId}|${s?.position}"
            if (!force && key == lastKey && ids.contentEquals(allIds(ctx))) return
            lastKey = key
            val mgr = AppWidgetManager.getInstance(ctx)
            for (id in ids) {
                val (w, h) = sizeOf(ctx, id)
                val glass = mgr.getAppWidgetOptions(id).getBoolean("thunder_glass", false)
                try { mgr.updateAppWidget(id, views(ctx, s, w, h, glass)) } catch (t: Throwable) { GlassLog.e("now playing $id failed", t) }
            }
            main.removeCallbacks(tick)
            if (s?.playing == true) main.postDelayed(tick, 4000L)
        }
    }
}

/** The glass slab and the cover, cached per song and size. */
internal object Slab {
    private var key: String? = null
    private var slab: Bitmap? = null

    fun get(ctx: Context, art: Bitmap?, title: String?, wIn: Int, hIn: Int): Bitmap {
        // under ~1.2 MB per update
        val k = min(1f, sqrt(1_200_000f / (wIn * hIn * 4f)))
        val w = (wIn * k).roundToInt().coerceAtLeast(1)
        val h = (hIn * k).roundToInt().coerceAtLeast(1)
        val id = "${art?.generationId}|${art?.width}|$title|$w|$h"
        slab?.let { if (id == key) return it }
        val d = ctx.resources.displayMetrics.density * k
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        val r = 28f * d
        val rect = RectF(0f, 0f, w.toFloat(), h.toFloat())

        // body: the art blurred to its colours (tiny, then scaled up), richer and darker so white text reads, else a Thunder blue
        val body = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        Canvas(body).apply {
            if (art != null) {
                val tiny = Bitmap.createScaledBitmap(art, 6, 6, true)
                val soft = Bitmap.createScaledBitmap(Bitmap.createScaledBitmap(tiny, 24, 24, true), w, h, true)
                val cm = ColorMatrix().apply { setSaturation(1.35f) }
                cm.postConcat(ColorMatrix(floatArrayOf(0.62f, 0f, 0f, 0f, 0f, 0f, 0.62f, 0f, 0f, 0f, 0f, 0f, 0.62f, 0f, 0f, 0f, 0f, 0f, 1f, 0f)))
                drawBitmap(soft, 0f, 0f, Paint(Paint.FILTER_BITMAP_FLAG).apply { colorFilter = ColorMatrixColorFilter(cm) })
            } else {
                drawPaint(Paint().apply {
                    shader = LinearGradient(0f, 0f, w.toFloat(), h.toFloat(), intArrayOf(Color.rgb(92, 88, 84), Color.rgb(58, 56, 54), Color.rgb(40, 38, 38)), null, Shader.TileMode.CLAMP)
                })
            }
            // light from inside, upper left (where the cover sits)
            drawPaint(Paint().apply {
                shader = RadialGradient(h * 0.5f, h * 0.45f, max(w, h) * 0.75f, Color.argb(70, 255, 255, 255), Color.TRANSPARENT, Shader.TileMode.CLAMP)
            })
            // gentle fall-off to the lower right
            drawPaint(Paint().apply {
                shader = LinearGradient(0f, 0f, w.toFloat(), h.toFloat(), Color.TRANSPARENT, Color.argb(70, 0, 0, 0), Shader.TileMode.CLAMP)
            })
        }
        val bp = Paint(Paint.ANTI_ALIAS_FLAG).apply { shader = BitmapShader(body, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP); alpha = 205 }
        c.drawRoundRect(rect, r, r, bp)

        // top sheen: the upper third of the glass catches the light
        c.drawRoundRect(rect, r, r, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(0f, 0f, 0f, h * 0.45f, Color.argb(46, 255, 255, 255), Color.TRANSPARENT, Shader.TileMode.CLAMP)
        })
        // rim: bright on the top-left edge, fading round to the bottom-right, plus a faint dark inner line under it for thickness
        val sw = max(1f, 1.3f * d)
        val inset = RectF(rect).apply { inset(sw / 2f, sw / 2f) }
        c.drawRoundRect(inset, r - sw / 2f, r - sw / 2f, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE; strokeWidth = sw
            shader = LinearGradient(0f, 0f, w.toFloat(), h.toFloat(),
                intArrayOf(Color.argb(200, 255, 255, 255), Color.argb(40, 255, 255, 255), Color.argb(120, 255, 255, 255)), floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP)
        })
        val inner = RectF(inset).apply { inset(sw, sw) }
        c.drawRoundRect(inner, r - sw * 1.5f, r - sw * 1.5f, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE; strokeWidth = sw * 0.8f; color = Color.argb(28, 0, 0, 0)
        })
        body.recycle()
        key = id
        slab = out
        return out
    }

    private var tintKey: String? = null
    private var tintBmp: Bitmap? = null

    /**
     * The widget's backdrop behind the engine's glass: the cover itself, blurred and filling the card (like ColorOS' player), a little
     * deeper and more saturated, with shade toward the bottom so the white text and buttons read. No cover: a Thunder blue wash.
     * Drawn small and stretched up (that is the blur); the engine's glass (blur, refraction, rim) sits on top of it.
     */
    fun tint(ctx: Context, art: Bitmap?, wIn: Int, hIn: Int): Bitmap {
        val d = ctx.resources.displayMetrics.density
        val k = 0.4f
        val w = (wIn * k).roundToInt().coerceAtLeast(8)
        val h = (hIn * k).roundToInt().coerceAtLeast(8)
        val id = "${art?.generationId}|${art?.width}|$w|$h"
        tintBmp?.let { if (id == tintKey) return it }
        val body = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val bc = Canvas(body)
        if (art != null) {
            // fill the card with the cover (centre crop), blurred by shrinking to a few pixels and stretching back, twice
            val s = max(w / art.width.toFloat(), h / art.height.toFloat())
            val fit = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            Canvas(fit).drawBitmap(art, Matrix().apply { setScale(s, s); postTranslate((w - art.width * s) / 2f, (h - art.height * s) / 2f) },
                Paint(Paint.FILTER_BITMAP_FLAG))
            val tiny = Bitmap.createScaledBitmap(fit, 56, max(4, (56f * h / w).roundToInt()), true)
            val mid = Bitmap.createScaledBitmap(tiny, 120, max(8, (120f * h / w).roundToInt()), true)
            val cm = ColorMatrix().apply { setSaturation(1.25f) }
            cm.postConcat(ColorMatrix(floatArrayOf(0.8f, 0f, 0f, 0f, 0f, 0f, 0.8f, 0f, 0f, 0f, 0f, 0f, 0.8f, 0f, 0f, 0f, 0f, 0f, 1f, 0f)))
            bc.drawBitmap(Bitmap.createScaledBitmap(mid, w, h, true), 0f, 0f, Paint(Paint.FILTER_BITMAP_FLAG).apply { colorFilter = ColorMatrixColorFilter(cm) })
            fit.recycle()
        } else {
            bc.drawPaint(Paint().apply {
                shader = LinearGradient(0f, 0f, w.toFloat(), h.toFloat(), Color.rgb(70, 120, 210), Color.rgb(28, 52, 110), Shader.TileMode.CLAMP)
            })
        }
        // shade toward the bottom (text and buttons sit there) and a little over the whole card
        bc.drawPaint(Paint().apply {
            shader = LinearGradient(0f, h * 0.2f, 0f, h.toFloat(), Color.argb(0, 0, 0, 0), Color.argb(110, 0, 0, 0), Shader.TileMode.CLAMP)
        })
        bc.drawColor(Color.argb(34, 0, 0, 0))

        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val r = 28f * d * k
        // a touch see-through so the glass still reads through it
        Canvas(out).drawRoundRect(RectF(0f, 0f, w.toFloat(), h.toFloat()), r, r, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = BitmapShader(body, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP); alpha = 215
        })
        body.recycle()
        tintKey = id
        tintBmp = out
        return out
    }

    private var glassKey: String? = null
    private var glassBmp: Bitmap? = null

    /** The other backdrop: clear glass with the cover's colour washed through it (top left to bottom right) and a little shade below. */
    fun glassTint(ctx: Context, art: Bitmap?, wIn: Int, hIn: Int): Bitmap {
        val d = ctx.resources.displayMetrics.density
        val k = 0.35f
        val w = (wIn * k).roundToInt().coerceAtLeast(8)
        val h = (hIn * k).roundToInt().coerceAtLeast(8)
        val id = "${art?.generationId}|${art?.width}|$w|$h"
        glassBmp?.let { if (id == glassKey) return it }
        val hsv = FloatArray(3)
        Color.colorToHSV(if (art == null) Color.rgb(70, 120, 210) else accent(art), hsv)
        hsv[1] = max(hsv[1], 0.45f)
        hsv[2] = hsv[2].coerceIn(0.55f, 0.8f)
        val c = Color.HSVToColor(hsv)
        val cr = Color.red(c); val cg = Color.green(c); val cb = Color.blue(c)
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val cv = Canvas(out)
        val r = 28f * d * k
        val rect = RectF(0f, 0f, w.toFloat(), h.toFloat())
        cv.drawRoundRect(rect, r, r, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(0f, 0f, w.toFloat(), h.toFloat(), Color.argb(120, cr, cg, cb), Color.argb(46, cr, cg, cb), Shader.TileMode.CLAMP)
        })
        cv.drawRoundRect(rect, r, r, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(0f, h * 0.45f, 0f, h.toFloat(), Color.TRANSPARENT, Color.argb(64, 0, 0, 0), Shader.TileMode.CLAMP)
        })
        cv.drawRoundRect(rect, r, r, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(0f, 0f, 0f, h * 0.35f, Color.argb(26, 255, 255, 255), Color.TRANSPARENT, Shader.TileMode.CLAMP)
        })
        glassKey = id
        glassBmp = out
        return out
    }

    private var accentKey: Int = Int.MIN_VALUE
    private var accentColor = Color.WHITE

    /**
     * The cover's light: its most vivid colour (saturation x brightness over a 12 x 12 sample), lifted so it glows on glass.
     * Warm white when there is no cover or it is grey.
     */
    fun accent(art: Bitmap?): Int {
        if (art == null) return Color.rgb(255, 236, 214)
        val key = art.generationId * 31 + art.width
        if (key == accentKey) return accentColor
        val small = Bitmap.createScaledBitmap(art, 12, 12, true)
        val hsv = FloatArray(3)
        var best = 0f
        var pick = Color.rgb(255, 236, 214)
        for (y in 0 until 12) for (x in 0 until 12) {
            Color.colorToHSV(small.getPixel(x, y), hsv)
            val score = hsv[1] * hsv[2]
            if (score > best) { best = score; pick = small.getPixel(x, y) }
        }
        if (best < 0.12f) pick = Color.rgb(255, 236, 214)
        Color.colorToHSV(pick, hsv)
        hsv[1] = hsv[1].coerceIn(0f, 0.75f)
        hsv[2] = max(hsv[2], 0.95f)
        accentKey = key
        accentColor = Color.HSVToColor(hsv)
        return accentColor
    }

    /** The cover: 56 dp, rounded, a soft inner shade at the bottom and a thin glass rim. No art: a glass note mark. */
    fun cover(ctx: Context, art: Bitmap?): Bitmap {
        val d = ctx.resources.displayMetrics.density
        val size = (56 * d).roundToInt()
        val out = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        val r = 14f * d
        val rect = RectF(0f, 0f, size.toFloat(), size.toFloat())
        if (art != null) {
            val s = max(size / art.width.toFloat(), size / art.height.toFloat())
            val m = Matrix().apply { setScale(s, s); postTranslate((size - art.width * s) / 2f, (size - art.height * s) / 2f) }
            c.drawRoundRect(rect, r, r, Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
                shader = BitmapShader(art, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).also { it.setLocalMatrix(m) }
            })
            c.drawRoundRect(rect, r, r, Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = LinearGradient(0f, size * 0.55f, 0f, size.toFloat(), Color.TRANSPARENT, Color.argb(60, 0, 0, 0), Shader.TileMode.CLAMP)
            })
        } else {
            c.drawRoundRect(rect, r, r, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(50, 255, 255, 255) })
            val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(225, 255, 255, 255) }
            val u = size / 100f
            c.drawCircle(42 * u, 66 * u, 11 * u, p)
            c.drawRect(49 * u, 28 * u, 54 * u, 66 * u, p)
            c.drawRoundRect(RectF(49 * u, 28 * u, 70 * u, 38 * u), 4 * u, 4 * u, p)
        }
        val sw = max(1f, 1f * d)
        c.drawRoundRect(RectF(rect).apply { inset(sw / 2f, sw / 2f) }, r, r, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE; strokeWidth = sw
            shader = LinearGradient(0f, 0f, size.toFloat(), size.toFloat(), Color.argb(170, 255, 255, 255), Color.argb(35, 255, 255, 255), Shader.TileMode.CLAMP)
        })
        return out
    }
}

/**
 * The ColorOS-style line: a faint track; the played part fades in from nothing and is white-hot at the head; and from the head a
 * warm flare in the cover's colour fans back along the line (a thin point far back, wide and bright at the head), like light
 * streaming through the glass, with a bright bloom at the head itself.
 */
internal object Seek {
    private val clear: Bitmap by lazy { Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888) }

    /** An empty picture for the line's view when the line is drawn live over it. */
    fun blank(): Bitmap = clear

    /** The player's clock for the live line: "tnp|position|at|speed|duration|playing|accent", read back by the engine in the launcher. */
    fun desc(s: NowPlaying.State?): String =
        if (s == null) "tnp|0|0|1|0|0|${Slab.accent(null) and 0xFFFFFF}"
        else "tnp|${s.position}|${s.at}|${s.speed}|${s.duration}|${if (s.playing) 1 else 0}|${Slab.accent(s.art) and 0xFFFFFF}"

    fun draw(ctx: Context, wPx: Int, f: Float, accent: Int): Bitmap {
        val d = ctx.resources.displayMetrics.density
        val w = wPx.coerceAtLeast(2)
        val h = (44 * d).roundToInt()
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        val cy = h / 2f
        val th = 4f * d
        val pad = th / 2f
        val track = RectF(pad, cy - th / 2f, w - pad, cy + th / 2f)
        c.drawRoundRect(track, th, th, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(60, 255, 255, 255) })
        if (f <= 0f) return out
        val head = pad + (w - 2 * pad) * f
        val ar = Color.red(accent); val ag = Color.green(accent); val ab = Color.blue(accent)
        // a lighter tone of the cover colour for the hot part
        val hr = (ar + 255) / 2; val hg = (ag + 255) / 2; val hb = (ab + 255) / 2
        val flare = min(head, 84f * d)
        val tail = head - flare
        // 1) the flare: a wedge, point at the back, wide at the head, softened
        val wedge = Path().apply {
            moveTo(tail, cy)
            lineTo(head, cy - 8f * d)
            lineTo(head, cy + 8f * d)
            close()
        }
        c.drawPath(wedge, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(tail, 0f, head, 0f,
                intArrayOf(Color.argb(0, ar, ag, ab), Color.argb(70, ar, ag, ab), Color.argb(190, hr, hg, hb)), floatArrayOf(0f, 0.6f, 1f), Shader.TileMode.CLAMP)
            maskFilter = BlurMaskFilter(4.5f * d, BlurMaskFilter.Blur.NORMAL)
        })
        // 2) the played line: invisible at the start, the cover's tone, white at the head
        c.drawRoundRect(RectF(pad, track.top, head, track.bottom), th, th, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(pad, 0f, head, 0f,
                intArrayOf(Color.argb(40, hr, hg, hb), Color.argb(200, hr, hg, hb), Color.WHITE), floatArrayOf(0f, 0.65f, 1f), Shader.TileMode.CLAMP)
        })
        // 3) bloom at the head
        val bloom = 11f * d
        c.drawCircle(head, cy, bloom, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = RadialGradient(head, cy, bloom, intArrayOf(Color.argb(235, 255, 255, 255), Color.argb(110, hr, hg, hb), Color.TRANSPARENT), floatArrayOf(0f, 0.4f, 1f), Shader.TileMode.CLAMP)
        })
        return out
    }
}
