package com.thunder.smartpage

import android.app.AlarmManager
import android.app.PendingIntent
import android.app.WallpaperManager
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Shader
import android.graphics.Typeface
import android.os.Bundle
import android.provider.AlarmClock
import android.text.format.DateFormat
import android.widget.RemoteViews
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * "Liquid glass clock": the time is a slab of liquid glass over the home wallpaper, the same look as the engine's lockscreen clock
 * (ClockGlassShader: edge refraction with RGB dispersion, softened edge samples, two-sided specular rim, glyph tint).
 *
 * The widget can't run a shader in the launcher, so the glass is worked out here once a minute (CPU, only the glyph pixels) against
 * the part of the wallpaper that is really behind the widget. The engine reports where the widget sits on the screen and the
 * wallpaper's scroll offset through the widget's options ([OPT_RECT], [OPT_SCREEN], [OPT_WP_X]); until that arrives the wallpaper
 * is centered, like the stock home screen.
 */
class LiquidGlassClockWidget : AppWidgetProvider() {

    override fun onUpdate(context: Context, mgr: AppWidgetManager, ids: IntArray) = render(context, ids)

    override fun onAppWidgetOptionsChanged(context: Context, mgr: AppWidgetManager, id: Int, newOptions: Bundle?) =
        render(context, intArrayOf(id))

    override fun onDisabled(context: Context) {
        (context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager)?.cancel(tickIntent(context))
        Wallpaper.drop()
    }

    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            ACTION_TICK, Intent.ACTION_TIME_CHANGED, Intent.ACTION_TIMEZONE_CHANGED, Intent.ACTION_LOCALE_CHANGED -> {
                val ids = AppWidgetManager.getInstance(context).getAppWidgetIds(ComponentName(context, LiquidGlassClockWidget::class.java))
                // never skip: a tick due while the phone slept fires as it wakes, so the right minute is up when the screen shows
                if (ids.isNotEmpty()) render(context, ids) else schedule(context)
            }
            else -> super.onReceive(context, intent)
        }
    }

    private fun render(context: Context, ids: IntArray) {
        if (ids.isEmpty()) return
        val app = context.applicationContext
        val result = goAsync()
        worker.execute {
            val mgr = AppWidgetManager.getInstance(app)
            try {
                for (id in ids) {
                    try {
                        mgr.updateAppWidget(id, views(app, mgr, id))
                    } catch (t: Throwable) {
                        GlassLog.e("glass clock $id failed", t)
                    }
                }
            } finally {
                schedule(app)
                try { result.finish() } catch (_: Throwable) { }
            }
        }
    }

    private fun views(ctx: Context, mgr: AppWidgetManager, id: Int): RemoteViews {
        val o = mgr.getAppWidgetOptions(id)
        val dm = ctx.resources.displayMetrics
        val screen = o.getIntArray(OPT_SCREEN)?.takeIf { it.size == 2 && it[0] > 0 } ?: intArrayOf(dm.widthPixels, dm.heightPixels)
        val rect = o.getIntArray(OPT_RECT)?.takeIf { it.size == 4 && it[2] > 0 && it[3] > 0 } ?: run {
            // not reported yet: size from the launcher's options (portrait = min width x max height), placed near the top
            val w = (o.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 300) * dm.density).roundToInt().coerceAtLeast(64)
            val h = (o.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, 160) * dm.density).roundToInt().coerceAtLeast(64)
            intArrayOf((screen[0] - w) / 2, (screen[1] * 0.12f).roundToInt(), w, h)
        }
        val wpX = o.getFloat(OPT_WP_X, 0.5f).coerceIn(0f, 1f)
        // keep the picture under ~1.5 MB so the update is never too big for the launcher
        val k = min(1f, sqrt(1_500_000f / (rect[2] * rect[3] * 4f)))
        val w = (rect[2] * k).roundToInt().coerceAtLeast(1)
        val h = (rect[3] * k).roundToInt().coerceAtLeast(1)

        val back = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        Canvas(back).apply {
            scale(k, k)
            translate(-rect[0].toFloat(), -rect[1].toFloat())
            Wallpaper.draw(ctx, this, screen[0], screen[1], wpX)
        }
        val image = GlassClock.draw(ctx, back, dm.density * k, style = GlassClockPrefs.style(ctx, id), slogan = GlassClockPrefs.slogan(ctx))
        back.recycle()

        val rv = RemoteViews(ctx.packageName, R.layout.widget_glass_clock)
        rv.setImageViewBitmap(R.id.gc_image, image)
        rv.setContentDescription(R.id.gc_image, DateFormat.getTimeFormat(ctx).format(Date()))
        // tap: the clock's own sheet (open Clock, glass style): many launchers show no "widget settings" on long-press
        rv.setOnClickPendingIntent(
            R.id.gc_root,
            PendingIntent.getActivity(
                ctx, id,
                Intent(ctx, GlassClockStyleActivity::class.java)
                    .setData(android.net.Uri.parse("thunder://glassclock/$id"))
                    .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id)
                    .putExtra(GlassClockStyleActivity.EXTRA_FROM_TAP, true)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
        )
        return rv
    }

    companion object {
        /** Engine -> widget options (merged by the system, delivered with onAppWidgetOptionsChanged). Screen px. */
        const val OPT_RECT = "thunder_rect"        // IntArray x, y, w, h of the widget on the screen
        const val OPT_SCREEN = "thunder_screen"    // IntArray screen w, h
        const val OPT_WP_X = "thunder_wp_x"        // Float wallpaper x offset 0..1 of that page (0.5 = centered)

        private const val ACTION_TICK = "com.thunder.smartpage.GLASS_CLOCK_TICK"
        private val worker = Executors.newSingleThreadExecutor()

        private fun tickIntent(ctx: Context): PendingIntent = PendingIntent.getBroadcast(
            ctx, 1, Intent(ctx, LiquidGlassClockWidget::class.java).setAction(ACTION_TICK),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        /** Next whole minute. Exact when allowed (USE_EXACT_ALARM), so the minute flips on time. */
        private fun schedule(ctx: Context) {
            val am = ctx.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
            val ids = AppWidgetManager.getInstance(ctx).getAppWidgetIds(ComponentName(ctx, LiquidGlassClockWidget::class.java))
            val pi = tickIntent(ctx)
            if (ids.isEmpty()) { am.cancel(pi); return }
            val next = (System.currentTimeMillis() / 60_000L + 1) * 60_000L + 150L
            try {
                if (am.canScheduleExactAlarms()) am.setExactAndAllowWhileIdle(AlarmManager.RTC, next, pi)
                else am.setAndAllowWhileIdle(AlarmManager.RTC, next, pi)
            } catch (_: Throwable) {
                try { am.setAndAllowWhileIdle(AlarmManager.RTC, next, pi) } catch (_: Throwable) { }
            }
        }
    }
}

/** The home wallpaper, decoded once per wallpaper id, drawn the way the home screen draws it (cover + page scroll offset). */
internal object Wallpaper {
    private var id = Int.MIN_VALUE
    private var image: Bitmap? = null
    private var colors: IntArray? = null

    fun drop() { image = null; colors = null; id = Int.MIN_VALUE }

    @Synchronized
    fun draw(ctx: Context, c: Canvas, sw: Int, sh: Int, wpX: Float) {
        val wm = WallpaperManager.getInstance(ctx)
        val now = try { wm.getWallpaperId(WallpaperManager.FLAG_SYSTEM) } catch (_: Throwable) { -1 }
        if (now != id) {
            id = now
            image = load(wm, max(sw, sh))
            colors = palette(wm)
        }
        val img = image
        if (img != null) {
            val s = max(sw / img.width.toFloat(), sh / img.height.toFloat())
            val dw = img.width * s
            val dh = img.height * s
            val m = Matrix().apply { setScale(s, s); postTranslate(-(dw - sw) * wpX, (sh - dh) / 2f) }
            c.drawBitmap(img, m, Paint(Paint.FILTER_BITMAP_FLAG))
            return
        }
        // live wallpaper or no access: a soft gradient in the wallpaper's own colours
        val p = colors ?: intArrayOf(Color.rgb(40, 52, 92), Color.rgb(120, 70, 140), Color.rgb(20, 24, 36))
        c.drawPaint(Paint().apply {
            shader = LinearGradient(0f, 0f, sw * 0.4f, sh.toFloat(), p, null, Shader.TileMode.CLAMP)
        })
    }

    private fun load(wm: WallpaperManager, target: Int): Bitmap? = try {
        if (wm.getWallpaperInfo(WallpaperManager.FLAG_SYSTEM) != null) null
        else wm.getWallpaperFile(WallpaperManager.FLAG_SYSTEM)?.use { f ->
            val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFileDescriptor(f.fileDescriptor, null, o)
            if (o.outWidth <= 0) return@use null
            o.inSampleSize = 1
            while (max(o.outWidth, o.outHeight) / (o.inSampleSize * 2) >= target) o.inSampleSize *= 2
            o.inJustDecodeBounds = false
            BitmapFactory.decodeFileDescriptor(f.fileDescriptor, null, o)
        }
    } catch (t: Throwable) {
        GlassLog.i("glass clock: wallpaper not readable (${t.javaClass.simpleName}), gradient instead")
        null
    }

    private fun palette(wm: WallpaperManager): IntArray? = try {
        wm.getWallpaperColors(WallpaperManager.FLAG_SYSTEM)?.let { wc ->
            listOfNotNull(wc.primaryColor, wc.secondaryColor ?: wc.primaryColor, wc.tertiaryColor ?: wc.primaryColor).map { it.toArgb() }.toIntArray()
        }
    } catch (_: Throwable) { null }
}

/** CPU port of the engine's ClockGlassShader, run once per minute on the glyph pixels only. */
internal object GlassClock {


    /** [tint] = how much of the white glyph colour sits in the glass (engine lockscreen default 0.60); [shadowAlpha] = contact shadow. */
    fun draw(ctx: Context, back: Bitmap, density: Float, tint: Float = 0.42f, shadowAlpha: Float = 0.24f, style: Int = STYLE_CLASSIC, slogan: String? = null): Bitmap {
        val w = back.width
        val h = back.height
        val src = IntArray(w * h).also { back.getPixels(it, 0, w, 0, 0, w, h) }
        val out = IntArray(w * h)

        val is24 = DateFormat.is24HourFormat(ctx)
        val time = DateFormat.format(if (is24) "HH:mm" else "h:mm", System.currentTimeMillis()).toString()
        val date = DateFormat.format(DateFormat.getBestDateTimePattern(Locale.getDefault(), "EEEMMMd"), System.currentTimeMillis()).toString()

        // ColorOS 17 look: a small, crisp date line, then a big semi-bold time in liquid glass, measured from the real digit bounds
        val face = Typeface.create(Typeface.create("sans-serif", Typeface.NORMAL), 650, false)
        val tp = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = face; textAlign = Paint.Align.LEFT; letterSpacing = -0.035f }
        tp.textSize = h * 0.66f
        val dp = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.create(Typeface.create("sans-serif", Typeface.NORMAL), 700, false)
            textAlign = Paint.Align.LEFT
            letterSpacing = 0.01f
        }
        // signature line under the time (OnePlus "Never Settle" style): small, wide-tracked capitals
        val sig = slogan?.trim()?.takeIf { it.isNotEmpty() }?.uppercase(Locale.getDefault())
        val sp = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.create(Typeface.create("sans-serif", Typeface.NORMAL), 500, false)
            textAlign = Paint.Align.LEFT
            letterSpacing = 0.32f
        }
        val tb = Rect()
        val db = Rect()
        val sb = Rect()
        val gap = 8f * density
        val gap2 = if (sig != null) 12f * density else 0f
        fun measure() {
            dp.textSize = (tp.textSize * 0.23f).coerceIn(16f * density, 30f * density)
            tp.getTextBounds(time, 0, time.length, tb)
            dp.getTextBounds(date, 0, date.length, db)
            if (sig != null) {
                sp.textSize = (dp.textSize * 0.5f).coerceIn(9f * density, 13f * density)
                sp.getTextBounds("HX", 0, 2, sb) // cap height only, so every slogan sits the same
                sb.left = 0; sb.right = sp.measureText(sig).toInt()
            } else sb.setEmpty()
        }
        measure()
        // fit: time at most 86% of the width, the whole block at most 88% of the height
        for (i in 0 until 4) {
            val fitW = min(w * 0.86f / max(1, tb.width()), if (sig != null) w * 0.92f / max(1, sb.width()) else 9f)
            val fitH = h * 0.88f / max(1f, db.height() + gap + tb.height() + gap2 + sb.height())
            val f = min(fitW, fitH)
            if (f >= 0.999f) break
            tp.textSize *= f
            measure()
        }
        val timeH = tb.height().toFloat()
        val top = (h - (db.height() + gap + timeH + gap2 + sb.height())) / 2f
        val dateBase = top - db.top
        val timeBase = top + db.height() + gap - tb.top
        val cx = w / 2f - tb.exactCenterX()

        val dx = w / 2f - db.exactCenterX()
        val both: (Canvas, Paint) -> Unit = { c, p -> c.drawText(date, dx, dateBase, p.apply { set(dp) }); c.drawText(time, cx, timeBase, p.apply { set(tp) }) }
        val timeOnly: (Canvas, Paint) -> Unit = { c, p -> c.drawText(time, cx, timeBase, p.apply { set(tp) }) }
        val dateOnly: (Canvas, Paint) -> Unit = { c, p -> c.drawText(date, dx, dateBase, p.apply { set(dp) }) }
        if (style == STYLE_DOME) {
            shadow(out, w, h, density, shadowAlpha, both)
            glass(src, out, w, h, density, tp.textSize * 0.062f, tint, timeBase + tb.top, timeH, timeOnly)
            glass(src, out, w, h, density, dp.textSize * 0.075f, tint, dateBase + db.top, db.height().toFloat(), dateOnly)
        } else {
            softShadow(out, w, h, density, shadowAlpha, both)
            glassClassic(src, out, w, h, density, timeH, tint, timeBase + tb.top, timeH, timeOnly)
            // the date's strokes are thin: same clear glass as the time (no extra white, that made it look printed), edges tuned to its size
            glassClassic(src, out, w, h, density, db.height() * 1.25f, tint * 0.85f, dateBase + db.top, db.height().toFloat(), dateOnly)
        }
        val result = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        result.setPixels(out, 0, w, 0, 0, w, h)
        if (sig != null) {
            // tracking adds space after the last letter too: centre on the visible text
            val textW = sp.measureText(sig) - sp.letterSpacing * sp.textSize
            val sy = timeBase + gap2 + sb.height()
            val sx = (w - textW) / 2f
            val c = Canvas(result)
            sp.color = Color.argb(215, 255, 255, 255)
            sp.setShadowLayer(3f * density, 0f, 1f * density, Color.argb(80, 0, 0, 0))
            c.drawText(sig, sx, sy, sp)
            // two hairlines fading out to the sides
            val lineY = sy - sb.height() / 2f
            val len = 22f * density
            val pad = 10f * density
            val lp = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeWidth = max(1f, 0.8f * density) }
            for (side in listOf(-1f, 1f)) {
                val x0 = if (side < 0) sx - pad else sx + textW + pad
                val x1 = x0 + side * len
                lp.shader = android.graphics.LinearGradient(x0, 0f, x1, 0f, Color.argb(170, 255, 255, 255), Color.TRANSPARENT, android.graphics.Shader.TileMode.CLAMP)
                c.drawLine(x0, lineY, x1, lineY, lp)
            }
        }
        return result
    }

    const val STYLE_CLASSIC = 0 // engine lockscreen glass: clear body, refraction + rim at the edges (v3)
    const val STYLE_DOME = 1    // rounded glass rods: lens refraction across the stroke, Fresnel, caustic (v4)

    /** Soft contact shadow (classic style). */
    private fun softShadow(out: IntArray, w: Int, h: Int, density: Float, strength: Float, text: (Canvas, Paint) -> Unit) {
        val m = drawMask(w, h, 7f * density, text)
        val dy = (2.5f * density).roundToInt()
        for (y in dy until h) for (x in 0 until w) {
            val a = m[(y - dy) * w + x] * strength
            if (a > 0.004f) out[y * w + x] = Color.argb((a * 255).roundToInt(), 0, 0, 0)
        }
    }

    /** The engine's ClockGlassShader, as in v3: edge refraction with dispersion, softened edge samples, two-sided rim, white tint. */
    private fun glassClassic(src: IntArray, out: IntArray, w: Int, h: Int, density: Float, short: Float, tint: Float, glyphTop: Float, glyphH: Float, text: (Canvas, Paint) -> Unit) {
        val edge = max(1f, min(short * 0.18f, 9f * density))
        val refraction = min(short * 0.18f, 11f * density)
        val r = max(1, (edge * 0.25f).roundToInt())
        val sigma = sqrt(r * (r + 1f))
        val range = r * 1.7f
        val glyph = drawMask(w, h, 0f, text)
        val mask = drawMask(w, h, max(0.5f, (sigma - 0.5f) / 0.57735f), text)
        val width = min(edge, range * 0.9f)
        val rimW = max(2.5f, width * 0.4f)
        val lx = -0.65f / 1.0012f
        val ly = -0.76f / 1.0012f
        fun dist(x: Int, y: Int): Float = (0.5f - mask[y.coerceIn(0, h - 1) * w + x.coerceIn(0, w - 1)]) * 2f * range
        val rgb = FloatArray(3)
        for (y in 0 until h) for (x in 0 until w) {
            val i = y * w + x
            val ga = glyph[i]
            if (ga <= 0.001f) continue
            val d = dist(x, y)
            var nx = dist(x + 2, y) - dist(x - 2, y)
            var ny = dist(x, y + 2) - dist(x, y - 2)
            val len = sqrt(nx * nx + ny * ny)
            val strength = smooth(0.05f, 0.4f, len)
            nx /= max(len, 1e-4f); ny /= max(len, 1e-4f)
            val band = (1f + d / max(width, 1f)).coerceIn(0f, 1f) * smooth(2f, -0.5f, d)
            val bend = band * band * strength
            val ox = -nx * refraction * bend
            val oy = -ny * refraction * bend
            val tx = -ny; val ty = nx
            val eb = bend * 3f
            for (ch in 0..2) {
                val k = when (ch) { 0 -> 1.06f; 1 -> 1f; else -> 0.94f }
                val sx = x + ox * k
                val sy = y + oy * k
                rgb[ch] = if (eb > 0.05f) {
                    val ax = tx * eb; val ay = ty * eb; val bx = nx * eb * 0.6f; val by = ny * eb * 0.6f
                    (sample(src, w, h, sx, sy, ch) + sample(src, w, h, sx + ax, sy + ay, ch) + sample(src, w, h, sx - ax, sy - ay, ch) +
                        sample(src, w, h, sx + bx, sy + by, ch) + sample(src, w, h, sx - bx, sy - by, ch)) * 0.2f
                } else sample(src, w, h, sx, sy, ch)
            }
            for (ch in 0..2) rgb[ch] = rgb[ch] + (1f - rgb[ch]) * tint
            val rimBand = smooth(-rimW, 0f, d) * smooth(2f, -0.5f, d) * strength
            val tl = (nx * lx + ny * ly).coerceIn(0f, 1f).pow(1.5f)
            val br = (-nx * lx - ny * ly).coerceIn(0f, 1f).pow(1.5f)
            val spec = tl + br * 0.85f
            val sheen = 0.07f * (1f - ((y - glyphTop) / max(glyphH, 1f)).coerceIn(0f, 1f))
            val add = rimBand * (0.06f + 0.55f * spec) + bend * 0.16f * spec + 0.03f + sheen
            put(out, i, ga, (rgb[0] + add) * 255f, (rgb[1] + add) * 255f, (rgb[2] + add) * 255f)
        }
    }

    /** src-over of one glass pixel onto what is already there (shadow / caustic), straight colours. */
    private fun put(out: IntArray, i: Int, ga: Float, r8: Float, g8: Float, b8: Float) {
        val dst = out[i]
        val da = (dst ushr 24) / 255f
        val oa = ga + da * (1f - ga)
        val f = da * (1f - ga)
        val rr = (r8.coerceIn(0f, 255f) * ga + Color.red(dst) * f) / oa
        val gg = (g8.coerceIn(0f, 255f) * ga + Color.green(dst) * f) / oa
        val bb = (b8.coerceIn(0f, 255f) * ga + Color.blue(dst) * f) / oa
        out[i] = Color.argb((oa * 255f).roundToInt(), rr.roundToInt().coerceIn(0, 255), gg.roundToInt().coerceIn(0, 255), bb.roundToInt().coerceIn(0, 255))
    }

    private fun drawMask(w: Int, h: Int, blurRadius: Float, text: (Canvas, Paint) -> Unit): FloatArray {
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val filter = if (blurRadius > 0f) BlurMaskFilter(blurRadius, BlurMaskFilter.Blur.NORMAL) else null
        text(c, object : Paint(Paint.ANTI_ALIAS_FLAG) {
            // the text callback copies the font paint in with set(); keep our colour and blur afterwards
            override fun set(src: Paint) { super.set(src); color = Color.WHITE; maskFilter = filter }
        })
        val px = IntArray(w * h)
        bmp.getPixels(px, 0, w, 0, 0, w, h)
        bmp.recycle()
        return FloatArray(w * h) { (px[it] ushr 24) / 255f }
    }

    /**
     * Under the glass: a soft drop shadow, and inside it a faint caustic, the light the glass focuses onto the wall below it.
     * That pair is what makes the digits look lifted off the wallpaper instead of printed on it.
     */
    private fun shadow(out: IntArray, w: Int, h: Int, density: Float, strength: Float, text: (Canvas, Paint) -> Unit) {
        val sh = drawMask(w, h, 9f * density, text)
        val ca = drawMask(w, h, 3f * density, text)
        val sdy = (5f * density).roundToInt()
        val sdx = (1.5f * density).roundToInt()
        val cdy = (2.5f * density).roundToInt()
        val cdx = (1f * density).roundToInt()
        for (y in 0 until h) for (x in 0 until w) {
            val sx = x - sdx; val sy = y - sdy
            val sa = if (sx in 0 until w && sy in 0 until h) sh[sy * w + sx] * strength else 0f
            val cx = x - cdx; val cy = y - cdy
            // caustic: a thin bright crescent where the offset glyph sticks out below its own shadow core
            val ci = if (cx in 0 until w && cy in 0 until h) (ca[cy * w + cx] - ca[y * w + x]).coerceAtLeast(0f) * 0.55f else 0f
            if (sa < 0.004f && ci < 0.004f) continue
            // white light over black shadow, as one straight-alpha pixel
            val a = (sa + ci - sa * ci).coerceIn(0f, 1f)
            val v = (ci / max(a, 1e-4f) * 255f).roundToInt().coerceIn(0, 255)
            out[y * w + x] = Color.argb((a * 255f).roundToInt(), v, v, v)
        }
    }

    /**
     * Each stroke is a rounded glass rod: a height dome from the glyph's distance field, a real 3D normal from it, refraction (with
     * dispersion) that follows the slope so the stroke magnifies and bends what's behind it, a light frost, Fresnel brightening toward
     * the rim, a key specular top-left, a softer kick bottom-right, an inner shade along the lower edge and a crisp outline.
     */
    private fun glass(src: IntArray, out: IntArray, w: Int, h: Int, density: Float, stroke: Float, tint: Float, glyphTop: Float, glyphH: Float, text: (Canvas, Paint) -> Unit) {
        val r = max(1, (stroke * 0.9f).roundToInt())        // blur ~ half a stroke: the dome spans the whole stroke
        val sigma = sqrt(r * (r + 1f))
        val range = r * 1.7f
        val bevel = max(2f, stroke * 1.05f)                  // depth (in px) at which the dome is flat on top
        val refr = stroke * 1.15f                            // how far the steepest slope bends the view
        val glyph = drawMask(w, h, 0f, text)
        val mask = drawMask(w, h, max(0.5f, (sigma - 0.5f) / 0.57735f), text)
        fun dist(x: Int, y: Int): Float = (0.5f - mask[y.coerceIn(0, h - 1) * w + x.coerceIn(0, w - 1)]) * 2f * range
        // light and half vector for a viewer straight in front
        val lx = -0.48f; val ly = -0.62f; val lz = 0.62f
        val hl = sqrt(lx * lx + ly * ly + (lz + 1f) * (lz + 1f))
        val hx = lx / hl; val hy = ly / hl; val hz = (lz + 1f) / hl
        val rgb = FloatArray(3)

        for (y in 0 until h) for (x in 0 until w) {
            val i = y * w + x
            val ga = glyph[i]
            if (ga <= 0.001f) continue
            val d = dist(x, y)
            var gx = (dist(x + 1, y) - dist(x - 1, y)) * 0.5f
            var gy = (dist(x, y + 1) - dist(x, y - 1)) * 0.5f
            val gl = sqrt(gx * gx + gy * gy)
            gx /= max(gl, 1e-4f); gy /= max(gl, 1e-4f)              // outward direction in the plane
            val t = (-d / bevel).coerceIn(0f, 1f)                    // 0 at the rim, 1 where the dome flattens
            val slope = 2f * (1f - t) * 1.35f * smooth(0.02f, 0.25f, gl)
            // 3D normal of the dome
            var nx = gx * slope; var ny = gy * slope; var nz = 1f
            val nl = sqrt(nx * nx + ny * ny + nz * nz)
            nx /= nl; ny /= nl; nz /= nl

            // refraction: pull the view inward along the slope, a bit more for red, less for blue
            val ox = -nx * refr
            val oy = -ny * refr
            val frost = 0.8f + (1f - nz) * 4f
            for (ch in 0..2) {
                val k = when (ch) { 0 -> 1.09f; 1 -> 1f; else -> 0.91f }
                val sx = x + ox * k
                val sy = y + oy * k
                rgb[ch] = (sample(src, w, h, sx, sy, ch) * 2f + sample(src, w, h, sx + frost, sy, ch) + sample(src, w, h, sx - frost, sy, ch) +
                    sample(src, w, h, sx, sy + frost, ch) + sample(src, w, h, sx, sy - frost, ch)) / 6f
            }
            // glass body: a little milky white, more toward the rim (Fresnel)
            val fresnel = (1f - nz).pow(1.4f)
            val body = (tint * 0.55f + fresnel * 0.55f).coerceIn(0f, 0.85f)
            for (ch in 0..2) rgb[ch] = rgb[ch] + (1f - rgb[ch]) * body

            val ndh = (nx * hx + ny * hy + nz * hz).coerceAtLeast(0f)
            val key = ndh.pow(36f) * 0.95f + ndh.pow(8f) * 0.12f
            val kick = (nx * 0.55f + ny * 0.62f + nz * 0.56f).coerceAtLeast(0f).pow(14f) * 0.35f * (1f - t)
            val sheen = 0.06f * (1f - ((y - glyphTop) / max(glyphH, 1f)).coerceIn(0f, 1f))
            val outline = smooth(-1.6f, -0.2f, d) * smooth(0.6f, -0.2f, d) * 0.22f
            val shade = (gy.coerceAtLeast(0f) * (1f - t)).pow(1.5f) * 0.16f   // lower inner edge, away from the light
            val add = key + kick + sheen + outline
            val r8 = ((rgb[0] * (1f - shade) + add).coerceIn(0f, 1f) * 255f)
            val g8 = ((rgb[1] * (1f - shade) + add).coerceIn(0f, 1f) * 255f)
            val b8 = ((rgb[2] * (1f - shade) + add).coerceIn(0f, 1f) * 255f)

            // src-over onto shadow / caustic (straight colours)
            val dst = out[i]
            val da = (dst ushr 24) / 255f
            val oa = ga + da * (1f - ga)
            val f = da * (1f - ga)
            val rr = (r8 * ga + Color.red(dst) * f) / oa
            val gg = (g8 * ga + Color.green(dst) * f) / oa
            val bb = (b8 * ga + Color.blue(dst) * f) / oa
            out[i] = Color.argb((oa * 255f).roundToInt(), rr.roundToInt().coerceIn(0, 255), gg.roundToInt().coerceIn(0, 255), bb.roundToInt().coerceIn(0, 255))
        }
    }

    /** Bilinear read of one channel (0 = r, 1 = g, 2 = b), clamped to the edge like the shader's CLAMP tile mode. */
    private fun sample(src: IntArray, w: Int, h: Int, fx: Float, fy: Float, ch: Int): Float {
        val x = fx.coerceIn(0f, (w - 1).toFloat())
        val y = fy.coerceIn(0f, (h - 1).toFloat())
        val x0 = x.toInt(); val y0 = y.toInt()
        val x1 = min(x0 + 1, w - 1); val y1 = min(y0 + 1, h - 1)
        val ax = x - x0; val ay = y - y0
        val shift = 16 - ch * 8
        fun c(px: Int, py: Int) = ((src[py * w + px] shr shift) and 0xFF) / 255f
        val top = c(x0, y0) + (c(x1, y0) - c(x0, y0)) * ax
        val bot = c(x0, y1) + (c(x1, y1) - c(x0, y1)) * ax
        return top + (bot - top) * ay
    }

    /** GLSL smoothstep, also for edge0 > edge1 like AGSL. */
    private fun smooth(e0: Float, e1: Float, x: Float): Float {
        if (abs(e1 - e0) < 1e-6f) return if (x < e0) 0f else 1f
        val t = ((x - e0) / (e1 - e0)).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }
}
