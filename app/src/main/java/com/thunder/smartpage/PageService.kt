package com.thunder.smartpage

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.os.Binder
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Parcel
import android.provider.Settings

/**
 * Bound by the launcher. The launcher only forwards the swipe (BEGIN / SCROLL / END / CLOSE); the page itself is a window of THIS
 * process ([OverlayController]), so none of its drawing touches the launcher's UI thread.
 */
class PageService : Service() {

    private val main = Handler(Looper.getMainLooper())
    private lateinit var overlay: OverlayController
    private lateinit var cards: HomeCards

    override fun onCreate() {
        super.onCreate()
        // the page app lives as long as the launcher is bound to it: keep the now-playing widgets live from here
        try { NowPlayingWidget.Live.start(this) } catch (_: Throwable) { }
        overlay = OverlayController(this)
        cards = HomeCards(this)
    }

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onUnbind(intent: Intent?): Boolean {
        // the launcher went away: never leave a full-screen window behind
        main.post { overlay.reset() }
        return false
    }

    override fun onDestroy() {
        overlay.reset()
        cards.releaseAll()
        super.onDestroy()
    }

    private fun canShow() = Settings.canDrawOverlays(this) ||
        checkSelfPermission("android.permission.INTERNAL_SYSTEM_WINDOW") == android.content.pm.PackageManager.PERMISSION_GRANTED

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        overlay.reset() // theme / size changed: the hidden window is stale
    }

    /** Only system apps (the launcher) may drive the page. */
    private fun callerAllowed(): Boolean {
        val uid = Binder.getCallingUid()
        if (uid == android.os.Process.myUid()) return true
        val token = Binder.clearCallingIdentity()
        try {
            val pkgs = packageManager.getPackagesForUid(uid) ?: return false
            return pkgs.any {
                try {
                    (packageManager.getApplicationInfo(it, 0).flags and ApplicationInfo.FLAG_SYSTEM) != 0
                } catch (_: Throwable) {
                    false
                }
            }
        } finally {
            Binder.restoreCallingIdentity(token)
        }
    }

    private val binder = object : Binder() {
        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            if (code < Proto.BEGIN || code > Proto.TAP_CARD) return super.onTransact(code, data, reply, flags)
            if (!callerAllowed()) {
                GlassLog.e("refused caller uid ${getCallingUid()}")
                reply?.writeNoException()
                reply?.writeInt(0)
                return true
            }
            data.enforceInterface(Proto.DESCRIPTOR)
            when (code) {
                Proto.BEGIN -> {
                    val cb = data.readStrongBinder()
                    val ok = canShow()
                    if (ok) main.post { overlay.begin(cb) } else GlassLog.e("no overlay permission: neither SYSTEM_ALERT_WINDOW nor INTERNAL_SYSTEM_WINDOW granted")
                    reply?.writeNoException()
                    reply?.writeInt(if (ok) 1 else 0)
                }
                Proto.SCROLL -> {
                    val p = data.readFloat()
                    main.post { overlay.scroll(p) }
                }
                Proto.END -> {
                    val vx = data.readFloat()
                    val cancelled = data.readInt() != 0
                    main.post { overlay.end(vx, cancelled) }
                }
                Proto.CLOSE -> {
                    val animated = data.readInt() != 0
                    main.post { overlay.close(animated) }
                }
                Proto.RECORD -> {
                    val pkg = data.readString()
                    if (pkg != null) main.post { overlay.recordLaunch(pkg) }
                }
                Proto.PREPARE -> main.post { if (canShow()) overlay.prepare() }
                Proto.OPEN_SEARCH -> {
                    val cb = data.readStrongBinder()
                    val cx = data.readInt()
                    val top = data.readInt()
                    val w = data.readInt()
                    val h = data.readInt()
                    if (canShow()) main.post { overlay.openSearch(cb, cx, top, w, h) } else main.post { overlay.pingSearchGone(cb) }
                }
                Proto.CLOSE_SEARCH -> {
                    val animated = data.readInt() != 0
                    main.post { overlay.closeSearch(animated) }
                }
                Proto.OPEN_PICKER -> {
                    val cb = data.readStrongBinder()
                    if (canShow()) main.post { overlay.openPicker(cb) } else main.post { overlay.pingPickerGone(cb) }
                }
                Proto.CLOSE_PICKER -> {
                    val animated = data.readInt() != 0
                    main.post { overlay.closePicker(animated) }
                }
                Proto.ATTACH_CARD -> {
                    val id = data.readInt()
                    val token = data.readStrongBinder()
                    val display = data.readInt()
                    val w = data.readInt()
                    val h = data.readInt()
                    val pkg = cards.attach(id, token, display, w, h)
                    reply?.writeNoException()
                    if (pkg == null) reply?.writeInt(0) else { reply?.writeInt(1); reply?.writeParcelable(pkg, 0) }
                }
                Proto.RESIZE_CARD -> {
                    val id = data.readInt()
                    val w = data.readInt()
                    val h = data.readInt()
                    main.post { cards.resize(id, w, h) }
                }
                Proto.RELEASE_CARD -> {
                    val id = data.readInt()
                    main.post { cards.release(id) }
                }
                Proto.TAP_CARD -> {
                    val id = data.readInt()
                    val x = data.readFloat()
                    val y = data.readFloat()
                    main.post { cards.tap(id, x, y) }
                }
                Proto.SHOWING -> {
                    reply?.writeNoException()
                    reply?.writeInt(if (overlay.isShowing()) 1 else 0)
                }
            }
            return true
        }
    }

    companion object {
        const val PREFS = "thunder_glass_smart"
        const val KEY_RECENT = "recent"
        const val MAX_RECENT = 8

        fun recent(context: Context): List<String> =
            (context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_RECENT, "") ?: "")
                .split(',').filter { it.isNotEmpty() }
    }
}
