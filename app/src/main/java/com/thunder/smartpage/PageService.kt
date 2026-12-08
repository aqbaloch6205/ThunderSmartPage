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

    override fun onCreate() {
        super.onCreate()
        overlay = OverlayController(this)
    }

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onUnbind(intent: Intent?): Boolean {
        // the launcher went away: never leave a full-screen window behind
        main.post { overlay.close(false) }
        return false
    }

    override fun onDestroy() {
        overlay.close(false)
        super.onDestroy()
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
            if (code < Proto.BEGIN || code > Proto.SHOWING) return super.onTransact(code, data, reply, flags)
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
                    val ok = Settings.canDrawOverlays(this@PageService) ||
                        checkSelfPermission("android.permission.INTERNAL_SYSTEM_WINDOW") == android.content.pm.PackageManager.PERMISSION_GRANTED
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
