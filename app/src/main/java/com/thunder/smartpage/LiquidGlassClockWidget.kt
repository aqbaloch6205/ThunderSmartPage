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
import android.os.PowerManager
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
                val pm = context.getSystemService(PowerManager::class.java)
                // screen off: nothing to see, the alarm is due again the moment the screen comes back on
                if (ids.isNotEmpty() && (intent.action != ACTION_TICK || pm?.isInteractive != false)) render(context, ids)
                else schedule(context)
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
        val image = GlassClock.draw(ctx, back, dm.density * k)
        back.recycle()

        val rv = RemoteViews(ctx.packageName, R.layout.widget_glass_clock)
        rv.setImageViewBitmap(R.id.gc_image, image)
        rv.setContentDescription(R.id.gc_image, DateFormat.getTimeFormat(ctx).format(Date()))
        rv.setOnClickPendingIntent(
            R.id.gc_root,
            PendingIntent.getActivity(
                ctx, 0, Intent(AlarmClock.ACTION_SHOW_ALARMS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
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

        private const val DISPERSION = 0.06f
    private const val LX = -0.65f / 1.0012f
    private const val LY = -0.76f / 1.0012f

    /** [tint] = how much of the white glyph colour sits in the glass (engine lockscreen default 0.60); [shadowAlpha] = contact shadow. */
    fun draw(ctx: Context, back: Bitmap, density: Float, tint: Float = 0.42f, shadowAlpha: Float = 0.24f): Bitmap {
        val w = back.width
        val h = back.height
        val src = IntArray(w * h).also { back.getPixels(it, 0, w, 0, 0, w, h) }
        val out = IntArray(w * h)

        val is24 = DateFormat.is24HourFormat(ctx)
        val time = DateFormat.format(if (is24) "HH:mm" else "h:mm", System.currentTimeMillis()).toString()
        val date = DateFormat.format(DateFormat.getBestDateTimePattern(Locale.getDefault(), "EEEMMMd"), System.currentTimeMillis()).toString()

        // ColorOS 17 look: a small, crisp date line, then a big semi-bold time in liquid glass, measured from the real digit bounds
        val face = Typeface.create(Typeface.create("sans-serif", Typeface.NORMAL), 600, false)
        val tp = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = face; textAlign = Paint.Align.LEFT; letterSpacing = -0.035f }
        tp.textSize = h * 0.66f
        val dp = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.create(Typeface.create("sans-serif", Typeface.NORMAL), 500, false)
            textAlign = Paint.Align.LEFT
            letterSpacing = 0.01f
        }
        val tb = Rect()
        val db = Rect()
        val gap = 8f * density
        fun measure() {
            dp.textSize = (tp.textSize * 0.17f).coerceIn(12f * density, 22f * density)
            tp.getTextBounds(time, 0, time.length, tb)
            dp.getTextBounds(date, 0, date.length, db)
        }
        measure()
        // fit: time at most 86% of the width, the whole block at most 88% of the height
        for (i in 0 until 4) {
            val fitW = w * 0.86f / max(1, tb.width())
            val fitH = h * 0.88f / max(1f, db.height() + gap + tb.height())
            val f = min(fitW, fitH)
            if (f >= 0.999f) break
            tp.textSize *= f
            measure()
        }
        val timeH = tb.height().toFloat()
        val top = (h - (db.height() + gap + timeH)) / 2f
        val dateBase = top - db.top
        val timeBase = top + db.height() + gap - tb.top
        val cx = w / 2f - tb.exactCenterX()

        shadow(out, w, h, density, shadowAlpha) { c, p -> c.drawText(time, cx, timeBase, p.apply { set(tp) }) }
        glass(src, out, w, h, density, timeH, tint, timeBase + tb.top, timeH) { c, p -> c.drawText(time, cx, timeBase, p.apply { set(tp) }) }

        val result = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        result.setPixels(out, 0, w, 0, 0, w, h)
        // the date stays plain, bright and sharp (like ColorOS), with a soft shadow so it reads on light wallpapers
        Canvas(result).drawText(date, w / 2f - db.exactCenterX(), dateBase, dp.apply {
            color = Color.argb(240, 255, 255, 255)
            setShadowLayer(3f * density, 0f, 1f * density, Color.argb(70, 0, 0, 0))
        })
        return result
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

    /** Soft contact shadow under the glass, so it reads as a raised slab on any wallpaper. */
    private fun shadow(out: IntArray, w: Int, h: Int, density: Float, strength: Float, text: (Canvas, Paint) -> Unit) {
        val m = drawMask(w, h, 7f * density, text)
        val dy = (2.5f * density).roundToInt()
        for (y in 0 until h) {
            val sy = y - dy
            if (sy < 0) continue
            for (x in 0 until w) {
                val a = m[sy * w + x] * strength
                if (a > 0.004f) out[y * w + x] = Color.argb((a * 255).roundToInt(), 0, 0, 0)
            }
        }
    }

    private fun glass(src: IntArray, out: IntArray, w: Int, h: Int, density: Float, short: Float, tint: Float, glyphTop: Float, glyphH: Float, text: (Canvas, Paint) -> Unit) {
        val edge = max(1f, min(short * 0.18f, 9f * density))
        val refraction = min(short * 0.18f, 11f * density)
        val r = max(1, (edge * 0.25f).roundToInt())
        val sigma = sqrt(r * (r + 1f))
        val range = r * 1.7f
        val glyph = drawMask(w, h, 0f, text)
        val mask = drawMask(w, h, max(0.5f, (sigma - 0.5f) / 0.57735f), text)
        val width = min(edge, range * 0.9f)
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
            val tx = -ny
            val ty = nx
            val eb = bend * 3f
            val px = x.toFloat()
            val py = y.toFloat()
            for (ch in 0..2) {
                val k = when (ch) { 0 -> 1f + DISPERSION; 1 -> 1f; else -> 1f - DISPERSION }
                val sx = px + ox * k
                val sy = py + oy * k
                rgb[ch] = if (eb > 0.05f) {
                    val ax = tx * eb; val ay = ty * eb; val bx = nx * eb * 0.6f; val by = ny * eb * 0.6f
                    (sample(src, w, h, sx, sy, ch) + sample(src, w, h, sx + ax, sy + ay, ch) + sample(src, w, h, sx - ax, sy - ay, ch) +
                        sample(src, w, h, sx + bx, sy + by, ch) + sample(src, w, h, sx - bx, sy - by, ch)) * 0.2f
                } else sample(src, w, h, sx, sy, ch)
            }
            // glyph colour is white glass
            for (ch in 0..2) rgb[ch] = rgb[ch] + (1f - rgb[ch]) * tint

            val rimW = max(2.5f, width * 0.4f)
            val rimBand = smooth(-rimW, 0f, d) * smooth(2f, -0.5f, d) * strength
            val tl = (nx * LX + ny * LY).coerceIn(0f, 1f).pow(1.5f)
            val br = (-nx * LX - ny * LY).coerceIn(0f, 1f).pow(1.5f)
            val spec = tl + br * 0.85f
            // fluid sheen: the glass is lit from above, a little brighter at the top of each digit
            val sheen = 0.07f * (1f - ((y - glyphTop) / max(glyphH, 1f)).coerceIn(0f, 1f))
            val add = rimBand * (0.06f + 0.55f * spec) + bend * 0.16f * spec + 0.03f + sheen
            val r8 = ((rgb[0] + add).coerceIn(0f, 1f) * 255f)
            val g8 = ((rgb[1] + add).coerceIn(0f, 1f) * 255f)
            val b8 = ((rgb[2] + add).coerceIn(0f, 1f) * 255f)

            // src-over onto the shadow (straight colours)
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
