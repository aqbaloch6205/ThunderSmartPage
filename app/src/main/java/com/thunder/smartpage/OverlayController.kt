package com.thunder.smartpage

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.app.Service
import android.app.WallpaperManager
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.hardware.display.DisplayManager
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Parcel
import android.os.UserHandle
import android.util.TypedValue
import android.view.ContextThemeWrapper
import android.view.Display
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowInsets
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import kotlin.math.abs

/**
 * The -1 page: ONE full-screen, OPAQUE overlay window (blurred wallpaper + tint, never the launcher behind it, so no home-screen
 * icons shine through). Hidden off-screen to the left until the launcher starts a swipe; the launcher then sends progress and the
 * window's root view just translates (RenderThread, cheap). When open it takes touch + focus (keyboard works like in any window).
 * Safety nets: binder death, unbind, screen off, and a timeout if the launcher never sends END.
 */
internal class OverlayController(private val service: Service) {

    private val main = Handler(Looper.getMainLooper())
    private var root: PageRoot? = null
    private var wm: WindowManager? = null
    private var callback: IBinder? = null
    private var deathRecipient: IBinder.DeathRecipient? = null
    private var progress = 0f
    private var lastSent = -1f
    private var opened = false
    private var closing = false
    private var anim: ValueAnimator? = null
    private var wallpaper: Bitmap? = null
    private var wallpaperAt = 0L
    private var prepared: PageRoot? = null
    private var preparedAt = 0L
    private var dirty = false
    private var screenWidth = 1
    private var blurStep = -1
    private val warm = Runnable { prepare() }

    private val screenOff = object : BroadcastReceiver() {
        override fun onReceive(c: Context?, i: Intent?) {
            close(false)
        }
    }
    private val watchdog = Runnable { GlassLog.e("no END from the launcher, closing"); close(false) }

    fun isShowing() = root != null

    fun recordLaunch(pkg: String) {
        val prefs = service.getSharedPreferences(PageService.PREFS, Context.MODE_PRIVATE)
        val list = (prefs.getString(PageService.KEY_RECENT, "") ?: "").split(',').filter { it.isNotEmpty() && it != pkg }.toMutableList()
        list.add(0, pkg)
        while (list.size > PageService.MAX_RECENT) list.removeAt(list.size - 1)
        prefs.edit().putString(PageService.KEY_RECENT, list.joinToString(",")).apply()
        dirty = true
    }

    // ------------------------------------------------------------------ launcher -> us

    /** Builds the window ahead of time and keeps it GONE, so a swipe only has to show it. */
    fun prepare() {
        main.removeCallbacks(warm)
        if (root != null || searchContent != null || pickerContent != null) return
        if (prepared != null && !dirty && System.currentTimeMillis() - preparedAt < 60_000L) return
        discard()
        val display = service.getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)
        val wctx = service.createDisplayContext(display).createWindowContext(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, null)
        val themed = ContextThemeWrapper(wctx, android.R.style.Theme_DeviceDefault_DayNight)
        val manager = wctx.getSystemService(WindowManager::class.java)
        val metrics = manager.currentWindowMetrics
        screenWidth = metrics.bounds.width().coerceAtLeast(1)
        val top = metrics.windowInsets.getInsets(WindowInsets.Type.statusBars() or WindowInsets.Type.displayCutout()).top
        val bottom = metrics.windowInsets.getInsets(WindowInsets.Type.navigationBars()).bottom
        val blur = Build.VERSION.SDK_INT >= 31 && manager.isCrossWindowBlurEnabled

        val r = PageRoot(themed, top, bottom, blur)
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, HIDDEN_FLAGS, PixelFormat.TRANSLUCENT
        ).apply {
            title = "ThunderSmartPage"
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING
            setFitInsetsTypes(0)
            if (blur && Build.VERSION.SDK_INT >= 31) {
                flags = flags or WindowManager.LayoutParams.FLAG_BLUR_BEHIND
                blurBehindRadius = 0
            }
        }
        r.visibility = View.GONE
        try {
            manager.addView(r, lp)
        } catch (t: Throwable) {
            GlassLog.e("addView failed", t)
            return
        }
        wm = manager
        prepared = r
        preparedAt = System.currentTimeMillis()
        dirty = false
        loadWallpaper(r) // fallback background and the pill's base colour
    }

    private fun discard() {
        val r = prepared ?: return
        prepared = null
        r.content.release()
        try { wm?.removeViewImmediate(r) } catch (_: Throwable) { }
    }

    /** Everything away, including the hidden window. */
    fun reset() {
        closeSearch(false)
        closePicker(false)
        close(false)
        main.removeCallbacks(warm)
        discard()
    }

    // ------------------------------------------------------------------ home Search pill -> search only (no page)

    private var searchCb: IBinder? = null
    private var searchDeath: IBinder.DeathRecipient? = null
    private var searchContent: PageContent? = null

    /** The launcher's Search pill was tapped: its search opens straight over the home screen, growing out of the pill. */
    fun openSearch(cb: IBinder?, cx: Int, top: Int, w: Int, h: Int) {
        if (root != null || searchContent != null || pickerContent != null) { pingSearchGone(cb); return } // the page has its own search
        main.removeCallbacks(warm)
        if (prepared == null) prepare()
        val r = prepared
        if (r == null) { pingSearchGone(cb); return }
        searchCb = cb
        try {
            searchDeath = IBinder.DeathRecipient { main.post { closeSearch(false) } }.also { cb?.linkToDeath(it, 0) }
        } catch (_: Throwable) { }
        searchContent = r.content
        r.content.openSearchOverHome(cx, top, w, h) { state -> onSearchState(state) }
    }

    fun closeSearch(animated: Boolean) {
        val c = searchContent ?: return
        c.closeSearchOverHome(animated)
    }

    private fun onSearchState(state: Int) {
        notifySearch(searchCb, state)
        if (state == 2) {
            val dr = searchDeath
            if (dr != null) try { searchCb?.unlinkToDeath(dr, 0) } catch (_: Throwable) { }
            searchDeath = null
            searchCb = null
            searchContent = null
            dirty = true // the next swipe gets fresh numbers
        }
    }

    fun pingSearchGone(cb: IBinder?) = notifySearch(cb, 2)

    private fun notifySearch(cb: IBinder?, state: Int) {
        cb ?: return
        val data = Parcel.obtain()
        try {
            data.writeInterfaceToken(Proto.CB_DESCRIPTOR)
            data.writeInt(state)
            cb.transact(Proto.CB_SEARCH, data, null, IBinder.FLAG_ONEWAY)
        } catch (_: Throwable) {
        } finally {
            data.recycle()
        }
    }

    // ------------------------------------------------------------------ home edit bar "Widgets" -> the page's widget picker over home

    private var pickerCb: IBinder? = null
    private var pickerDeath: IBinder.DeathRecipient? = null
    private var pickerContent: PageContent? = null

    /** The launcher's edit bar asked for widgets: the same "Add widget" sheet as on the page, in its own window over the home screen. */
    fun openPicker(cb: IBinder?) {
        if (root != null || searchContent != null || pickerContent != null) { pingPickerGone(cb); return }
        main.removeCallbacks(warm)
        if (prepared == null) prepare()
        val r = prepared
        if (r == null) { pingPickerGone(cb); return }
        pickerCb = cb
        try {
            pickerDeath = IBinder.DeathRecipient { main.post { closePicker(false) } }.also { cb?.linkToDeath(it, 0) }
        } catch (_: Throwable) { }
        pickerContent = r.content
        r.content.openPickerOverHome({ state -> onPickerState(state) }, { provider, user -> notifyPickerAdd(pickerCb, provider, user, 0, 0) }, { id, sx, sy -> addThunderToHome(id, sx, sy) })
    }

    fun closePicker(animated: Boolean) {
        val c = pickerContent ?: return
        c.closePickerOverHome(animated)
    }

    private fun onPickerState(state: Int) {
        notifyPicker(pickerCb, state)
        if (state == 2) {
            val dr = pickerDeath
            if (dr != null) try { pickerCb?.unlinkToDeath(dr, 0) } catch (_: Throwable) { }
            pickerDeath = null
            pickerCb = null
            pickerContent = null
            dirty = true // a widget may have been added: rebuild the hidden page next time
        }
    }

    fun pingPickerGone(cb: IBinder?) = notifyPicker(cb, 2)

    /** A Thunder widget was chosen over home: the launcher binds our HomeWidgetProvider with the card's size, and the next widget id that
     *  shows up gets this card. False if the launcher could not be told. */
    private fun addThunderToHome(id: String, spanX: Int, spanY: Int): Boolean {
        // the liquid glass clock is its own provider: it draws the glass against the wallpaper behind it, every minute
        if (id == "glassclock") return notifyPickerAdd(pickerCb, ComponentName(service, LiquidGlassClockWidget::class.java), null, spanX, spanY)
        if (id == "nowplaying") return notifyPickerAdd(pickerCb, ComponentName(service, NowPlayingWidget::class.java), null, spanX, spanY)
        HomeWidgetProvider.setPending(service, id)
        val ok = notifyPickerAdd(pickerCb, ComponentName(service, HomeWidgetProvider::class.java), null, spanX, spanY)
        if (!ok) HomeWidgetProvider.clearPending(service)
        return ok
    }

    /** An Android widget was chosen over home: the launcher places it on its own pages. False if it could not be told. */
    private fun notifyPickerAdd(cb: IBinder?, provider: ComponentName, user: UserHandle?, spanX: Int, spanY: Int): Boolean {
        cb ?: return false
        val data = Parcel.obtain()
        return try {
            data.writeInterfaceToken(Proto.CB_DESCRIPTOR)
            data.writeString(provider.flattenToString())
            if (user != null) { data.writeInt(1); data.writeParcelable(user, 0) } else data.writeInt(0)
            data.writeInt(spanX) // 0 = the launcher works the size out from the provider (Android widgets)
            data.writeInt(spanY)
            cb.transact(Proto.CB_PICKER_ADD, data, null, IBinder.FLAG_ONEWAY)
            true
        } catch (_: Throwable) {
            false
        } finally {
            data.recycle()
        }
    }

    private fun notifyPicker(cb: IBinder?, state: Int) {
        cb ?: return
        val data = Parcel.obtain()
        try {
            data.writeInterfaceToken(Proto.CB_DESCRIPTOR)
            data.writeInt(state)
            cb.transact(Proto.CB_PICKER, data, null, IBinder.FLAG_ONEWAY)
        } catch (_: Throwable) {
        } finally {
            data.recycle()
        }
    }

    fun begin(cb: IBinder?) {
        closeSearch(false)
        closePicker(false)
        if (root != null) close(false)
        callback = cb
        try {
            deathRecipient = IBinder.DeathRecipient { main.post { reset() } }.also { cb?.linkToDeath(it, 0) }
        } catch (_: Throwable) {
        }
        main.removeCallbacks(warm)
        if (prepared == null) prepare() // a stale hidden window is still used: speed beats a minute-old battery number
        val r = prepared
        if (r == null) {
            notify(Proto.CB_CLOSED) { }
            return
        }
        prepared = null
        root = r
        opened = false
        closing = false
        progress = 0f
        lastSent = -1f
        blurStep = -1
        r.translationX = -screenWidth.toFloat()
        r.visibility = View.VISIBLE
        r.content.playIn()
        main.postDelayed(watchdog, 12000L)
        try {
            service.registerReceiver(screenOff, IntentFilter(Intent.ACTION_SCREEN_OFF), Context.RECEIVER_NOT_EXPORTED)
        } catch (_: Throwable) {
        }
        GlassLog.d("page begin")
    }

    fun scroll(p: Float) {
        if (root == null || closing) return
        main.removeCallbacks(watchdog)
        main.postDelayed(watchdog, 12000L)
        anim?.cancel()
        setProgress(p)
    }

    fun end(vx: Float, cancelled: Boolean) {
        main.removeCallbacks(watchdog)
        if (root == null || closing) return
        settle(!cancelled && (progress > 0.4f || vx > 900f))
    }

    fun close(animated: Boolean) {
        main.removeCallbacks(watchdog)
        val r = root ?: return
        if (closing && animated) return
        closing = true
        if (!animated) {
            anim?.cancel()
            remove()
            return
        }
        settle(false)
    }

    /** Back: search / water sheet first, then the page. */
    fun onBack() {
        if (closing) return
        val r = root ?: return
        if (!r.content.handleBack()) close(true)
    }

    // ------------------------------------------------------------------ motion

    private fun setProgress(p: Float) {
        val r = root ?: return
        progress = p.coerceIn(0f, 1f)
        val w = if (r.width > 0) r.width.toFloat() else screenWidth.toFloat()
        r.translationX = -(1f - progress) * w
        setBlur(r, progress)
        r.content.onProgress(progress)
        if (abs(progress - lastSent) > 0.002f || progress == 0f || progress == 1f) {
            lastSent = progress
            notify(Proto.CB_PROGRESS) { it.writeFloat(progress) }
        }
    }

    /** Frosted wallpaper behind the page, growing with the swipe. In steps: every change is a window relayout. */
    private fun setBlur(r: PageRoot, p: Float) {
        if (Build.VERSION.SDK_INT < 31 || !r.blur) return
        val step = (p * BLUR_STEPS + 0.5f).toInt()
        if (step == blurStep) return
        blurStep = step
        try {
            val lp = r.layoutParams as WindowManager.LayoutParams
            lp.blurBehindRadius = BLUR_RADIUS * step / BLUR_STEPS
            wm?.updateViewLayout(r, lp)
        } catch (t: Throwable) {
            GlassLog.e("blur update failed", t)
        }
    }

    private fun settle(open: Boolean) {
        anim?.cancel()
        val from = progress
        val to = if (open) 1f else 0f
        anim = ValueAnimator.ofFloat(from, to).apply {
            duration = if (open) 330L else 260L
            interpolator = DecelerateInterpolator(1.6f)
            addUpdateListener { setProgress(it.animatedValue as Float) }
            addListener(object : AnimatorListenerAdapter() {
                private var cancelled = false
                override fun onAnimationCancel(a: Animator) { cancelled = true }
                override fun onAnimationEnd(a: Animator) {
                    if (cancelled) return
                    if (open) onOpened() else remove()
                }
            })
            start()
        }
    }

    private fun onOpened() {
        val r = root ?: return
        if (opened) return
        opened = true
        // now it owns touches and focus (keyboard)
        try {
            val lp = r.layoutParams as WindowManager.LayoutParams
            lp.flags = lp.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE.inv() and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
            wm?.updateViewLayout(r, lp)
        } catch (t: Throwable) {
            GlassLog.e("updateViewLayout failed", t)
        }
        notify(Proto.CB_OPENED) { }
    }

    private fun remove() {
        val r = root ?: return
        anim?.cancel()
        anim = null
        root = null
        opened = false
        closing = false
        try { service.unregisterReceiver(screenOff) } catch (_: Throwable) { }
        val dr = deathRecipient
        if (dr != null) try { callback?.unlinkToDeath(dr, 0) } catch (_: Throwable) { }
        r.content.release()
        try { wm?.removeViewImmediate(r) } catch (_: Throwable) { }
        notify(Proto.CB_CLOSED) { }
        callback = null
        deathRecipient = null
        main.postDelayed(warm, 350L) // ready for the next swipe
        GlassLog.d("page removed")
    }

    private fun notify(code: Int, write: (Parcel) -> Unit) {
        val cb = callback ?: return
        val data = Parcel.obtain()
        try {
            data.writeInterfaceToken(Proto.CB_DESCRIPTOR)
            write(data)
            cb.transact(code, data, null, IBinder.FLAG_ONEWAY)
        } catch (_: Throwable) {
        } finally {
            data.recycle()
        }
    }

    // ------------------------------------------------------------------ wallpaper (blurred by being tiny, drawn once)

    private fun loadWallpaper(r: PageRoot) {
        val cached = wallpaper
        if (cached != null) r.setWallpaper(cached, false)
        if (cached != null && System.currentTimeMillis() - wallpaperAt < 60_000L) return
        Thread {
            try {
                val d = WallpaperManager.getInstance(service).drawable ?: return@Thread
                val w = 128
                val h = (w * 2.2f).toInt()
                val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                val c = Canvas(bmp)
                // centre-crop the wallpaper into the small bitmap
                val dw = d.intrinsicWidth.coerceAtLeast(1)
                val dh = d.intrinsicHeight.coerceAtLeast(1)
                val s = maxOf(w / dw.toFloat(), h / dh.toFloat())
                val nw = (dw * s).toInt()
                val nh = (dh * s).toInt()
                d.setBounds((w - nw) / 2, (h - nh) / 2, (w - nw) / 2 + nw, (h - nh) / 2 + nh)
                d.draw(c)
                wallpaper = bmp
                wallpaperAt = System.currentTimeMillis()
                main.post { if (root === r || prepared === r) r.setWallpaper(bmp, true) }
            } catch (t: Throwable) {
                GlassLog.d("wallpaper not available: $t")
            }
        }.start()
    }

    // ------------------------------------------------------------------ the window's root view

    private inner class PageRoot(ctx: Context, top: Int, bottom: Int, val blur: Boolean) : FrameLayout(ctx) {
        private val density = resources.displayMetrics.density
        private val night = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        private val primary = if (night) Color.WHITE else Color.rgb(27, 28, 32)
        private val secondary = if (night) Color.argb(170, 255, 255, 255) else Color.argb(150, 27, 28, 32)
        private val slop = ViewConfiguration.get(ctx).scaledTouchSlop
        private val baseColor = if (night) Color.rgb(14, 16, 22) else Color.rgb(236, 240, 248)
        private val wallView = ImageView(ctx).apply { scaleType = ImageView.ScaleType.CENTER_CROP; alpha = 0f }
        val content: PageContent

        private var closeDrag = false
        private var closeStartX = 0f
        private var closeStartY = 0f
        private var closeBaseX = 0f
        private var vt: VelocityTracker? = null

        init {
            isClickable = true
            isFocusable = true
            // with blur the launcher slides its icons away and only the frosted wallpaper stays behind; without it, stay opaque
            if (!blur) {
                setBackgroundColor(baseColor)
                addView(wallView, LayoutParams(-1, -1))
            }
            // tint over the wallpaper (keeps the cards readable)
            addView(View(ctx).apply { setBackgroundColor(if (night) Color.argb(if (blur) 80 else 170, 12, 14, 20) else Color.argb(if (blur) 45 else 185, 232, 236, 245)) }, LayoutParams(-1, -1))
            content = PageContent(
                ctx, night, primary, secondary, top, bottom, blur,
                PageService.recent(ctx).filter { ctx.packageManager.getLaunchIntentForPackage(it) != null }.take(5)
            ) { close(true) }
            addView(content.view, LayoutParams(-1, -1))
        }

        fun setWallpaper(b: Bitmap, fade: Boolean) {
            val average = Bitmap.createScaledBitmap(b, 1, 1, true).getPixel(0, 0)
            val toward = if (night) 0 else 255
            fun mix(v: Int) = (v + toward) / 2
            Motion.wallColor = Color.rgb(mix(Color.red(average)), mix(Color.green(average)), mix(Color.blue(average)))
            wallView.setImageBitmap(b)
            if (fade) wallView.animate().alpha(1f).setDuration(220).start() else wallView.alpha = 1f
        }

        override fun dispatchKeyEvent(event: KeyEvent): Boolean {
            if (event.keyCode == KeyEvent.KEYCODE_BACK) {
                if (event.action == KeyEvent.ACTION_UP) onBack()
                return true
            }
            return super.dispatchKeyEvent(event)
        }

        // closing swipe: finger moving left over the opened page
        override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
            if (!opened || closing) return false
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    closeStartX = ev.rawX
                    closeStartY = ev.rawY
                    closeDrag = false
                }
                MotionEvent.ACTION_MOVE -> if (!closeDrag) {
                    val dx = ev.rawX - closeStartX
                    val dy = ev.rawY - closeStartY
                    if (dx < -slop * 2f && abs(dx) > 1.6f * abs(dy)) {
                        closeDrag = true
                        closeBaseX = ev.rawX
                        vt?.recycle()
                        vt = VelocityTracker.obtain()
                    }
                }
            }
            return closeDrag
        }

        override fun onTouchEvent(ev: MotionEvent): Boolean {
            if (closeDrag) {
                vt?.addMovement(ev)
                when (ev.actionMasked) {
                    MotionEvent.ACTION_MOVE -> {
                        anim?.cancel()
                        setProgress(1f - (closeBaseX - ev.rawX) / width.toFloat().coerceAtLeast(1f))
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        vt?.computeCurrentVelocity(1000)
                        val vx = vt?.xVelocity ?: 0f
                        vt?.recycle()
                        vt = null
                        closeDrag = false
                        val keep = ev.actionMasked == MotionEvent.ACTION_CANCEL || (progress > 0.6f && vx > -900f)
                        if (keep) settle(true) else close(true)
                    }
                }
            }
            return true
        }
    }

    private companion object {
        const val BLUR_RADIUS = 90
        const val BLUR_STEPS = 12
        const val HIDDEN_FLAGS = WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
    }
}
