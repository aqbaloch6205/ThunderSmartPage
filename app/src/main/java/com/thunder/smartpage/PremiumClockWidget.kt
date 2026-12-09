package com.thunder.smartpage

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.provider.AlarmClock
import android.util.SizeF
import android.util.TypedValue
import android.widget.RemoteViews

/**
 * "Premium clock": ColorOS 17 style fluid clock as a real Android widget, so it works on the home screen (stock widget host)
 * and on the smart page. The time is drawn by TextClock views inside RemoteViews, so it ticks without any service or alarm.
 * The launcher picks one of three sizes (small / medium / large) by the room the widget has.
 */
open class PremiumClockWidget : AppWidgetProvider() {

    protected open val layoutRes: Int = R.layout.widget_premium_clock

    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        for (id in ids) push(context, manager, id)
    }

    override fun onAppWidgetOptionsChanged(context: Context, manager: AppWidgetManager, id: Int, newOptions: Bundle?) {
        push(context, manager, id)
    }

    private fun push(context: Context, manager: AppWidgetManager, id: Int) {
        val sized = mapOf(
            SizeF(110f, 110f) to build(context, 40f, 13f),
            SizeF(180f, 110f) to build(context, 68f, 16f),
            SizeF(250f, 170f) to build(context, 92f, 18f),
            SizeF(250f, 260f) to build(context, 110f, 20f)
        )
        try {
            manager.updateAppWidget(id, RemoteViews(sized))
        } catch (t: Throwable) {
            GlassLog.e("premium clock update failed", t)
            manager.updateAppWidget(id, build(context, 68f, 16f))
        }
    }

    private fun build(context: Context, timeSp: Float, dateSp: Float): RemoteViews {
        val rv = RemoteViews(context.packageName, layoutRes)
        for (v in intArrayOf(R.id.pc_hour, R.id.pc_colon, R.id.pc_minute)) rv.setTextViewTextSize(v, TypedValue.COMPLEX_UNIT_SP, timeSp)
        rv.setTextViewTextSize(R.id.pc_date, TypedValue.COMPLEX_UNIT_SP, dateSp)
        val open = PendingIntent.getActivity(
            context, 0,
            Intent(AlarmClock.ACTION_SHOW_ALARMS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        rv.setOnClickPendingIntent(R.id.pc_root, open)
        return rv
    }
}

/** Same clock, everything centered (the date line and the time sit in the middle of the widget). */
class PremiumClockCenterWidget : PremiumClockWidget() {
    override val layoutRes: Int = R.layout.widget_premium_clock_center
}
