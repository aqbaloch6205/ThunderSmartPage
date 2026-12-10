package com.thunder.smartpage

import android.app.Service
import android.content.res.Configuration
import android.graphics.Color
import android.hardware.display.DisplayManager
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.Gravity
import android.view.SurfaceControlViewHost
import android.view.View
import android.widget.FrameLayout
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Thunder widgets on the home screen, live: the launcher puts a SurfaceView over the widget and asks for a card ([Proto.ATTACH_CARD]).
 * The card is the same view as on the Smart page, hosted in a SurfaceControlViewHost, so it animates and takes taps; the launcher's UI
 * thread does none of the drawing.
 */
internal class HomeCards(private val service: Service) {

    private class Card(val host: SurfaceControlViewHost, val content: PageContent, val root: View)

    private val main = Handler(Looper.getMainLooper())
    private val cards = HashMap<Int, Card>() // main thread only

    /** Binder thread: waits (up to 3 s) for the card to be built on the main thread. */
    fun attach(widgetId: Int, token: IBinder, displayId: Int, w: Int, h: Int): SurfaceControlViewHost.SurfacePackage? {
        var out: SurfaceControlViewHost.SurfacePackage? = null
        val latch = CountDownLatch(1)
        main.post {
            try {
                out = create(widgetId, token, displayId, w, h)
            } catch (t: Throwable) {
                GlassLog.e("home card $widgetId failed", t)
            } finally {
                latch.countDown()
            }
        }
        latch.await(3, TimeUnit.SECONDS)
        return out
    }

    private fun create(widgetId: Int, token: IBinder, displayId: Int, w: Int, h: Int): SurfaceControlViewHost.SurfacePackage? {
        release(widgetId)
        // only the picture widgets get a live card (the liquid glass clock draws itself)
        val provider = android.appwidget.AppWidgetManager.getInstance(service).getAppWidgetInfo(widgetId)?.provider
        if (provider != null && provider.className != HomeWidgetProvider::class.java.name) return null
        val type = HomeWidgetProvider.typeFor(service, widgetId) ?: return null
        val display = (service.getSystemService(DisplayManager::class.java))?.getDisplay(displayId) ?: return null
        val ctx = service.createDisplayContext(display)
        val night = (ctx.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        val primary = if (night) Color.WHITE else Color.rgb(27, 28, 32)
        val secondary = if (night) Color.argb(170, 255, 255, 255) else Color.argb(150, 27, 28, 32)
        val recent = PageService.recent(ctx).filter { ctx.packageManager.getLaunchIntentForPackage(it) != null }.take(5)
        val content = PageContent(ctx, night, primary, secondary, 0, 0, false, recent, true) { }
        val card = content.liveCard(type) ?: run { content.release(); return null }
        val frame = FrameLayout(ctx)
        frame.addView(card, FrameLayout.LayoutParams(-1, -2, Gravity.CENTER_VERTICAL))
        val host = SurfaceControlViewHost(ctx, display, token)
        host.setView(frame, w, h)
        cards[widgetId] = Card(host, content, frame)
        GlassLog.i("home card $widgetId ($type) ${w}x$h")
        return host.surfacePackage
    }

    fun resize(widgetId: Int, w: Int, h: Int) {
        try { cards[widgetId]?.host?.relayout(w, h) } catch (t: Throwable) { GlassLog.e("home card resize failed", t) }
    }

    /** A tap the launcher saw on the widget: played into the card as a down + up. */
    fun tap(widgetId: Int, x: Float, y: Float) {
        val root = cards[widgetId]?.root ?: return
        val t = SystemClock.uptimeMillis()
        for ((action, time) in listOf(MotionEvent.ACTION_DOWN to t, MotionEvent.ACTION_UP to t + 40)) {
            val e = MotionEvent.obtain(t, time, action, x, y, 0)
            e.source = InputDevice.SOURCE_TOUCHSCREEN
            try { root.dispatchTouchEvent(e) } catch (err: Throwable) { GlassLog.e("home card tap failed", err) } finally { e.recycle() }
        }
    }

    fun release(widgetId: Int) {
        val c = cards.remove(widgetId) ?: return
        try { c.host.release() } catch (_: Throwable) { }
        try { c.content.release() } catch (_: Throwable) { }
    }

    fun releaseAll() {
        main.post { cards.keys.toList().forEach { release(it) } }
    }
}
