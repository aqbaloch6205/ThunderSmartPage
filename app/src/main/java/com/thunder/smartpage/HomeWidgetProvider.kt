package com.thunder.smartpage

import android.app.AlarmManager
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.provider.AlarmClock
import android.widget.RemoteViews

/**
 * Thunder widgets on the HOME screen. The launcher can't host this app's own views, so each one is a real Android widget of this
 * provider: the premium clocks are live (TextClock), every other card is a picture of the card drawn here ([PageContent.snapshotCard])
 * and redrawn every 30 minutes, when the widget is resized, and when it is tapped.
 *
 * Which card a widget id shows is kept in the "thunder_glass_smart" prefs: the picker saves the choice as "pending" just before it asks
 * the launcher to add this provider, and the first widget id that shows up without a card takes it.
 */
class HomeWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(context: Context, mgr: AppWidgetManager, ids: IntArray) {
        renderAll(context, mgr, ids)
    }

    override fun onAppWidgetOptionsChanged(context: Context, mgr: AppWidgetManager, id: Int, newOptions: android.os.Bundle?) {
        renderAll(context, mgr, intArrayOf(id))
    }

    override fun onDeleted(context: Context, ids: IntArray) {
        val e = prefs(context).edit()
        ids.forEach { e.remove(KEY_TYPE + it) }
        e.apply()
        scheduleTick(context)
    }

    override fun onDisabled(context: Context) {
        cancelTick(context)
    }

    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            ACTION_REFRESH -> {
                val id = intent.getIntExtra(EXTRA_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
                if (id != AppWidgetManager.INVALID_APPWIDGET_ID) renderAll(context, AppWidgetManager.getInstance(context), intArrayOf(id))
            }
            ACTION_TICK -> {
                val mgr = AppWidgetManager.getInstance(context)
                val ticking = allIds(context, mgr).filter { typeOf(context, it, false) in TICKING }
                if (ticking.isNotEmpty()) renderAll(context, mgr, ticking.toIntArray())
                scheduleTick(context)
            }
            else -> super.onReceive(context, intent)
        }
    }

    // ---- drawing

    private fun renderAll(context: Context, mgr: AppWidgetManager, ids: IntArray) {
        if (ids.isEmpty()) return
        val app = context.applicationContext
        val result = goAsync()
        var left = ids.size
        val one = {
            left--
            if (left <= 0) {
                scheduleTick(app)
                try { result.finish() } catch (_: Throwable) { }
            }
        }
        for (id in ids) {
            try {
                renderOne(app, mgr, id, one)
            } catch (t: Throwable) {
                GlassLog.e("home widget $id failed", t)
                one()
            }
        }
    }

    private fun renderOne(ctx: Context, mgr: AppWidgetManager, id: Int, finished: () -> Unit) {
        val type = typeOf(ctx, id, true)
        if (type == null) {
            mgr.updateAppWidget(id, message(ctx, "Thunder widget\nOpen Widgets in home edit mode and pick one"))
            finished()
            return
        }
        if (type == "oemclock" || type == "oemclockc") {
            mgr.updateAppWidget(id, clockViews(ctx, type == "oemclockc"))
            finished()
            return
        }
        val night = (ctx.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        val primary = if (night) Color.WHITE else Color.rgb(27, 28, 32)
        val secondary = if (night) Color.argb(170, 255, 255, 255) else Color.argb(150, 27, 28, 32)
        val recent = PageService.recent(ctx).filter { ctx.packageManager.getLaunchIntentForPackage(it) != null }.take(5)
        val content = PageContent(ctx, night, primary, secondary, 0, 0, false, recent, true) { }
        val designDp = if (HomeWidgetSpecs.spanOf(type).first >= 4) 340f else 164f
        val widthPx = (designDp * ctx.resources.displayMetrics.density).toInt()
        content.snapshotCard(type, widthPx) { bmp ->
            try {
                if (bmp == null) {
                    mgr.updateAppWidget(id, message(ctx, "This widget couldn't be drawn"))
                } else {
                    val rv = RemoteViews(ctx.packageName, R.layout.thunder_home_widget)
                    rv.setImageViewBitmap(R.id.hw_image, fit(bmp))
                    rv.setOnClickPendingIntent(R.id.hw_root, refreshIntent(ctx, id))
                    mgr.updateAppWidget(id, rv)
                }
            } catch (t: Throwable) {
                GlassLog.e("home widget $id: update failed", t)
            } finally {
                try { content.release() } catch (_: Throwable) { }
                finished()
            }
        }
    }

    /** A picture bigger than ~1.5 MB would make the update too large for the launcher: scale it down. */
    private fun fit(b: Bitmap): Bitmap {
        val max = 1_500_000f
        val size = b.width.toFloat() * b.height * 4
        if (size <= max) return b
        val k = Math.sqrt((max / size).toDouble()).toFloat()
        return Bitmap.createScaledBitmap(b, (b.width * k).toInt().coerceAtLeast(1), (b.height * k).toInt().coerceAtLeast(1), true)
    }

    private fun clockViews(ctx: Context, center: Boolean): RemoteViews {
        val night = (ctx.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        val primary = if (night) Color.WHITE else Color.rgb(27, 28, 32)
        val rv = RemoteViews(ctx.packageName, if (center) R.layout.thunder_home_clock_center else R.layout.thunder_home_clock_left)
        rv.setTextColor(R.id.hw_week, primary)
        rv.setTextColor(R.id.hw_time, primary)
        rv.setTextColor(R.id.hw_date, primary)
        val open = PendingIntent.getActivity(
            ctx, 0, Intent(AlarmClock.ACTION_SHOW_ALARMS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        rv.setOnClickPendingIntent(R.id.hw_root, open)
        return rv
    }

    private fun message(ctx: Context, text: String): RemoteViews {
        val night = (ctx.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        return RemoteViews(ctx.packageName, R.layout.thunder_home_widget).apply {
            setViewVisibility(R.id.hw_image, android.view.View.GONE)
            setViewVisibility(R.id.hw_text, android.view.View.VISIBLE)
            setTextViewText(R.id.hw_text, text)
            setTextColor(R.id.hw_text, if (night) Color.WHITE else Color.rgb(27, 28, 32))
        }
    }

    private fun refreshIntent(ctx: Context, id: Int): PendingIntent {
        val i = Intent(ctx, HomeWidgetProvider::class.java).setAction(ACTION_REFRESH)
            .setData(Uri.parse("thunder-widget://refresh/$id")).putExtra(EXTRA_ID, id)
        return PendingIntent.getBroadcast(ctx, id, i, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }

    // ---- once a minute for the cards that show the time (a widget can't be updated more often than every 30 minutes otherwise)

    private fun scheduleTick(ctx: Context) {
        val am = ctx.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        val mgr = AppWidgetManager.getInstance(ctx)
        val any = allIds(ctx, mgr).any { typeOf(ctx, it, false) in TICKING }
        val pi = tickIntent(ctx)
        if (!any) { am.cancel(pi); return }
        val next = (System.currentTimeMillis() / 60_000L + 1) * 60_000L
        try { am.setAndAllowWhileIdle(AlarmManager.RTC, next, pi) } catch (_: Throwable) { }
    }

    private fun cancelTick(ctx: Context) {
        (ctx.getSystemService(Context.ALARM_SERVICE) as? AlarmManager)?.cancel(tickIntent(ctx))
    }

    private fun tickIntent(ctx: Context): PendingIntent =
        PendingIntent.getBroadcast(
            ctx, 0, Intent(ctx, HomeWidgetProvider::class.java).setAction(ACTION_TICK),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

    companion object {
        private const val PREFS = "thunder_glass_smart"
        private const val KEY_TYPE = "hw_type_"
        private const val DEFAULT_TYPE = "oemclockc"
        private const val KEY_PENDING = "hw_pending"
        private const val KEY_PENDING_AT = "hw_pending_at"
        private const val PENDING_MAX_AGE = 2 * 60_000L
        private const val ACTION_REFRESH = "com.thunder.smartpage.HOME_WIDGET_REFRESH"
        private const val ACTION_TICK = "com.thunder.smartpage.HOME_WIDGET_TICK"
        private const val EXTRA_ID = "id"
        private val TICKING = setOf("clock", "worldclock")

        private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

        private fun allIds(ctx: Context, mgr: AppWidgetManager): List<Int> =
            mgr.getAppWidgetIds(ComponentName(ctx, HomeWidgetProvider::class.java)).toList()

        /** The picker chose [type]: the next widget of this provider that shows up gets it. */
        fun setPending(ctx: Context, type: String) {
            prefs(ctx).edit().putString(KEY_PENDING, type).putLong(KEY_PENDING_AT, System.currentTimeMillis()).apply()
        }

        /** The card of widget [id] (a widget without one takes the pending choice). */
        fun typeFor(ctx: Context, id: Int): String? = typeOf(ctx, id, true)

        fun clearPending(ctx: Context) {
            prefs(ctx).edit().remove(KEY_PENDING).remove(KEY_PENDING_AT).apply()
        }

        /** The card of widget [id]; with [assign] a widget that has none yet takes the pending choice. */
        private fun typeOf(ctx: Context, id: Int, assign: Boolean): String? {
            val p = prefs(ctx)
            p.getString(KEY_TYPE + id, null)?.let { return it }
            if (!assign) return null
            val pending = p.getString(KEY_PENDING, null)
            if (pending == null || System.currentTimeMillis() - p.getLong(KEY_PENDING_AT, 0L) > PENDING_MAX_AGE) {
                // no card was picked: this widget was placed by the launcher's default layout (first start), so it is the OEM clock
                p.edit().putString(KEY_TYPE + id, DEFAULT_TYPE).apply()
                return DEFAULT_TYPE
            }
            p.edit().putString(KEY_TYPE + id, pending).remove(KEY_PENDING).remove(KEY_PENDING_AT).apply()
            return pending
        }
    }
}
