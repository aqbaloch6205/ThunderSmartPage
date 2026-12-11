package com.thunder.smartpage

import android.content.ComponentName
import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.service.notification.NotificationListenerService

/**
 * What is playing right now, from the system's media sessions. Privileged (MEDIA_CONTENT_CONTROL, see the privapp xml); on a plain
 * install it falls back to [NowPlayingListener] once that notification access is allowed. Listeners get every change on the main thread.
 */
internal object NowPlaying {

    class State(
        val pkg: String,
        val title: String,
        val artist: String,
        val art: Bitmap?,
        val playing: Boolean,
        val position: Long,      // ms at [at]
        val at: Long,            // SystemClock.elapsedRealtime() of [position]
        val speed: Float,
        val duration: Long
    ) {
        /** Where playback is now, moving on from the last report while playing. */
        fun positionNow(): Long {
            if (!playing) return position
            val p = position + ((SystemClock.elapsedRealtime() - at) * speed).toLong()
            return if (duration > 0) p.coerceIn(0, duration) else p.coerceAtLeast(0)
        }
    }

    private val main = Handler(Looper.getMainLooper())
    private val listeners = LinkedHashSet<() -> Unit>()
    private var app: Context? = null
    private var msm: MediaSessionManager? = null
    private var controller: MediaController? = null
    var state: State? = null
        private set

    private val callback = object : MediaController.Callback() {
        override fun onPlaybackStateChanged(s: PlaybackState?) = refresh()
        override fun onMetadataChanged(m: MediaMetadata?) = refresh()
        override fun onSessionDestroyed() = pick()
    }

    private val sessions = MediaSessionManager.OnActiveSessionsChangedListener { pick() }

    /** Starts watching (once). Safe to call often: from the widget, the page, the service. */
    fun start(ctx: Context) {
        if (msm != null) return
        val c = ctx.applicationContext
        app = c
        val m = c.getSystemService(MediaSessionManager::class.java) ?: return
        val listener = ComponentName(c, NowPlayingListener::class.java)
        // privileged first (any component), then our notification listener if the person allowed it
        val ok = try { m.addOnActiveSessionsChangedListener(sessions, null, main); true } catch (_: SecurityException) {
            try { m.addOnActiveSessionsChangedListener(sessions, listener, main); true } catch (_: Throwable) { false }
        }
        if (!ok) { GlassLog.i("now playing: no media session access"); return }
        msm = m
        pick()
    }

    /** Tells the listeners to redraw without a change from the player (e.g. the widget style was switched). */
    fun poke() { for (l in listeners.toList()) try { l() } catch (_: Throwable) { } }

    fun addListener(l: () -> Unit) { listeners += l }
    fun removeListener(l: () -> Unit) { listeners -= l }

    private fun active(): List<MediaController> {
        val m = msm ?: return emptyList()
        val c = app ?: return emptyList()
        return try { m.getActiveSessions(null) } catch (_: SecurityException) {
            try { m.getActiveSessions(ComponentName(c, NowPlayingListener::class.java)) } catch (_: Throwable) { emptyList() }
        }
    }

    /** The session to show: one that is playing, else the most recent one that has a title. */
    private fun pick() {
        val list = active()
        val best = list.firstOrNull { it.playbackState?.state == PlaybackState.STATE_PLAYING }
            ?: list.firstOrNull { it.metadata?.getString(MediaMetadata.METADATA_KEY_TITLE) != null }
        if (best?.sessionToken != controller?.sessionToken) {
            controller?.unregisterCallback(callback)
            controller = best
            best?.registerCallback(callback, main)
        }
        refresh()
    }

    private fun refresh() {
        val c = controller
        val md = c?.metadata
        val ps = c?.playbackState
        state = if (c == null || md == null) null else State(
            pkg = c.packageName,
            title = md.getString(MediaMetadata.METADATA_KEY_TITLE) ?: md.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE) ?: "",
            artist = md.getString(MediaMetadata.METADATA_KEY_ARTIST) ?: md.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST)
                ?: md.getString(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE) ?: "",
            art = md.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART) ?: md.getBitmap(MediaMetadata.METADATA_KEY_ART)
                ?: md.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON),
            playing = ps?.state == PlaybackState.STATE_PLAYING,
            position = ps?.position ?: 0L,
            at = ps?.lastPositionUpdateTime?.takeIf { it > 0 } ?: SystemClock.elapsedRealtime(),
            speed = ps?.playbackSpeed?.takeIf { it > 0f } ?: 1f,
            duration = md.getLong(MediaMetadata.METADATA_KEY_DURATION)
        )
        for (l in listeners.toList()) try { l() } catch (t: Throwable) { GlassLog.e("now playing listener failed", t) }
    }

    fun playPause() {
        val c = controller ?: return
        if (c.playbackState?.state == PlaybackState.STATE_PLAYING) c.transportControls.pause() else c.transportControls.play()
    }
    fun next() { controller?.transportControls?.skipToNext() }
    fun previous() { controller?.transportControls?.skipToPrevious() }

    /** Opens the app that is playing. */
    fun openApp(ctx: Context) {
        val c = controller
        try {
            val pi = c?.sessionActivity
            if (pi != null) { pi.send(); return }
            val pkg = c?.packageName ?: return
            ctx.packageManager.getLaunchIntentForPackage(pkg)?.let { ctx.startActivity(it.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) }
        } catch (_: Throwable) { }
    }
}

/** Only for media-session access on a non-privileged install (Settings > Notification access). Reads no notifications. */
class NowPlayingListener : NotificationListenerService() {
    override fun onListenerConnected() { NowPlaying.start(this) }
}
