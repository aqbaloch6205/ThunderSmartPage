package com.thunder.smartpage

import android.view.WindowManager
import android.view.KeyEvent
import android.os.Build
import android.os.Bundle
import android.graphics.PixelFormat
import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.app.ActivityManager
import android.app.DownloadManager
import android.app.SearchManager
import android.appwidget.AppWidgetHost
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.content.ComponentName
import android.content.pm.ResolveInfo
import android.net.Uri
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.WindowInsetsAnimation
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.net.wifi.WifiManager
import android.os.BatteryManager
import android.os.Environment
import android.os.StatFs
import android.graphics.Outline
import android.view.ViewOutlineProvider
import android.media.AudioManager
import android.provider.AlarmClock
import android.provider.MediaStore
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.util.Calendar
import java.util.Locale

/**
 * Everything inside the smart page (see [OverlayController]): a greeting, 10 quick buttons, today (date + how far the year is), the apps
 * you opened last from home (only when there are any), a water counter, battery, storage and memory.
 *
 * Motion: the cards rise in one after the other while the panel is still sliding open ([playIn]); bars and rings fill from 0 and
 * the numbers count up; a card sinks a little under the finger; the list stretches at its ends. A fade under the status bar and
 * above the search pill keeps scrolled cards from running into them.
 * Cards are frosted (a plain translucent fill, no live backdrop sampling): seven glass cards made the page lag. The search pill searches
 * the installed apps while you type (best match first) and ends with "Search Google"; Back first closes the search, then the page.
 * Costs nothing while the page is closed: it is built when the panel is, and [release] lets go of the torch callback.
 */
internal class PageContent(
    private val activity: Context,
    private val night: Boolean,
    private val primary: Int,
    private val secondary: Int,
    private val insetTop: Int,
    private val insetBottom: Int,
    private val blur: Boolean,
    private val recentPkgs: List<String>,
    private val snap: Boolean = false, // true = only a card factory for home widget pictures: no page is built
    private val close: () -> Unit
) {
    private val density = activity.resources.displayMetrics.density
    private fun dp(v: Float) = v * density
    private fun dpi(v: Float) = (v * density + 0.5f).toInt()

    private val prefs = activity.getSharedPreferences("thunder_glass_smart", Context.MODE_PRIVATE)
    private val ease = PathInterpolator(0.2f, 0.9f, 0.25f, 1f)
    private val track = if (night) Color.argb(54, 255, 255, 255) else Color.argb(46, 60, 70, 90)
    private val blue = Color.rgb(10, 132, 255)

    private val items = ArrayList<View>()
    private val starters = ArrayList<(Long) -> Unit>()
    private val toggles = ArrayList<Toggle>()

    // widget layout: which widgets are on the page and in what order (edit screen); rebuilt by populate()
    private class Widget(val id: String, val title: String, val desc: String, val kind: Int, val color: Int, val onByDefault: Boolean = true)

    private val catalog = listOf(
        Widget("toggles", "Quick buttons", "Torch, internet, Bluetooth and your apps", Glyph.SETTINGS, Color.rgb(10, 132, 255)),
        Widget("today", "Today", "Date and how far the year is", Glyph.CALENDAR, Color.rgb(234, 67, 53)),
        Widget("recent", "Recent from home", "Apps you opened last", Glyph.TIMER, Color.rgb(255, 149, 0)),
        Widget("water", "Water", "Count cups against a daily goal", Glyph.DROP, Color.rgb(41, 168, 224)),
        Widget("battery", "Battery", "Level, charging and temperature", Glyph.BATTERY, Color.rgb(52, 199, 89)),
        Widget("storage", "Storage and memory", "How full your phone is", Glyph.STORAGE, Color.rgb(142, 90, 220)),
        Widget("clock", "Clock", "Large time with your time zone", Glyph.CLOCK, Color.rgb(0, 150, 160), false),
        Widget("oemclock", "Premium clock (left)", "ColorOS 17 style fluid clock: big two-tone time and date", Glyph.CLOCK, Color.rgb(88, 120, 255), false),
        Widget("oemclockc", "Premium clock (center)", "Same fluid clock, centered", Glyph.CLOCK, Color.rgb(120, 90, 255), false),
        Widget("nowplaying", "Now playing", "Glass slab tinted by the album art, with play, next and previous", Glyph.VOLUME, Color.rgb(255, 55, 120), false),
        Widget("glassclock", "Liquid glass clock", "Time and date made of liquid glass over your wallpaper", Glyph.CLOCK, Color.rgb(90, 170, 255), false),
        Widget("month", "Month calendar", "This month at a glance", Glyph.CALENDAR, Color.rgb(88, 86, 214), false),
        Widget("volume", "Volume", "Media, ringtone and alarm sliders", Glyph.VOLUME, Color.rgb(255, 45, 85), false),
        Widget("stopwatch", "Stopwatch", "Start, pause and reset", Glyph.TIMER, Color.rgb(175, 82, 222), false),
        Widget("jf17", "JF-17 Thunder", "JF-17 + J-10C, HUD, sound, 3 Rafales, S-400 strike + sunset flypast scenes", Glyph.TIMER, Color.rgb(1, 100, 60), false),
        Widget("network", "Network speed", "Live download and upload speed", Glyph.WIFI, Color.rgb(48, 176, 199), false),
        Widget("worldclock", "World clock", "Karachi, London, Dubai and New York", Glyph.CLOCK, Color.rgb(255, 159, 10), false),
        Widget("focus", "Focus timer", "15, 25 or 45 minutes of focus", Glyph.TIMER, Color.rgb(255, 69, 58), false),
        Widget("hijri", "Islamic date", "Hijri date, adjustable by a day", Glyph.CALENDAR, Color.rgb(0, 150, 100), false)
    )
    private val widgetViews = ArrayList<View>()

    // Android (system) widgets: the app is the host; each placed widget is "aw:<appWidgetId>" in the saved order
    private val awHost: AppWidgetHost? = try {
        AppWidgetHost(activity, AW_HOST_ID).also { it.startListening() }
    } catch (_: Throwable) {
        null
    }
    private var pageCol: LinearLayout? = null
    private var editing = false
    private var addPill: FrostPill? = null
    private var bubbleEditGlyph: View? = null
    private var bubbleDoneGlyph: View? = null
    private var sheetOverlay: FrameLayout? = null
    private var sheetView: View? = null

    // drag state (edit mode)
    private var dragHolder: EditHolder? = null
    private var dragStartScroll = 0
    private var dragStartLeft = 0
    private var dragStartTop = 0
    private var dragRawX = 0f
    private var dragRawY = 0f
    private var dropping = false
    private var flowView: FlowLayout? = null

    // drag from the add sheet onto the page
    private var sdSpec: TileSpec? = null
    private var sdSlot: Slot? = null
    private var sdGhost: View? = null
    private var sdGhostW = 0
    private var sdGhostH = 0
    private var sdX = 0f
    private var sdY = 0f
    private var sdArmed = false

    // torch
    private var torchOn = false
    private var torchId: String? = null
    private var torchCb: CameraManager.TorchCallback? = null
    private var torchToggle: Toggle? = null

    // water
    private var cups = 0
    private var waterText: TextView? = null
    private var waterSub: TextView? = null
    private fun goal() = prefs.getInt("water_goal", 8)
    private fun cupMl() = prefs.getInt("water_cup_ml", 250)
    private var waterBar: ThinBar? = null

    // search page (opens from the pill) and the water settings sheet
    private class AppEntry(val label: String, val lower: String, val pkg: String, val comp: ComponentName?, val ri: ResolveInfo?)

    @Volatile
    private var appCache: List<AppEntry>? = null
    private var loadingApps = false
    private var searching = false
    private var rootView: FrameLayout? = null
    private var pillView: View? = null
    private var bubbleView: View? = null
    private var scrollView: ScrollView? = null
    private var searchOverlay: FrameLayout? = null
    private var searchBar: View? = null
    private var searchBg: View? = null
    private var searchScroll: ScrollView? = null
    private var searchList: LinearLayout? = null
    private var searchEt: EditText? = null
    private var searchFromY = 0f
    // search opened over the HOME screen (from the launcher's Search pill): pill rect (centreX, top, width, height) in screen px
    private var searchExt: IntArray? = null
    private var searchState: ((Int) -> Unit)? = null

    // the "Add widget" sheet shown in its own window over the home screen (home edit bar -> Widgets)
    private var pickerHost: FrameLayout? = null
    private var pickerState: ((Int) -> Unit)? = null
    private var pickerAdd: ((ComponentName, android.os.UserHandle?) -> Boolean)? = null
    private var pickerAddThunder: ((String, Int, Int) -> Boolean)? = null
    private var revealAnim: ValueAnimator? = null
    private var revealF = 1f
    private var firstMatch: AppEntry? = null
    private var waterOverlay: FrameLayout? = null
    private var topInsetPx = 0
    private var bottomInsetPx = 0

    private val searchWindows = ArrayList<View>()

    val view: View = if (snap) View(activity) else build()

    // ---- public

    fun playIn() {
        starters.forEachIndexed { i, s -> s(260L + i * 70L) }
        toggles.forEach { it.refresh() }
        view.postDelayed({ loadApps() }, 700L)
    }

    /** True while the search page or the water settings are open (they own Back). */
    fun isSearching() = searching || waterOverlay != null || editing || sheetOverlay != null

    /** The launcher's home Search pill was tapped: the same search page, but straight over the home screen (no page). */
    fun openSearchOverHome(cx: Int, top: Int, w: Int, h: Int, state: (Int) -> Unit) {
        if (searching) return
        searchExt = intArrayOf(cx, top, w, h)
        searchState = state
        openSearch()
        if (!searching) finishOverHome()
    }

    /** [animated] = the field shrinks back into the pill; otherwise the window is gone at once. */
    fun closeSearchOverHome(animated: Boolean) {
        if (searching) closeSearch(if (animated) 0 else 2) else if (searchExt != null) finishOverHome()
    }

    /** Home edit bar -> Widgets: the same "Add widget" sheet, in a window of its own over the home screen. [state] gets 2 when it is gone. */
    fun openPickerOverHome(state: (Int) -> Unit, add: (ComponentName, android.os.UserHandle?) -> Boolean, addThunder: (String, Int, Int) -> Boolean) {
        if (pickerHost != null || sheetOverlay != null || searching) { state(2); return }
        val host = object : FrameLayout(activity) {
            override fun dispatchKeyEvent(event: KeyEvent): Boolean {
                if (event.keyCode == KeyEvent.KEYCODE_BACK) {
                    if (event.action == KeyEvent.ACTION_UP) closeAddSheet()
                    return true
                }
                return super.dispatchKeyEvent(event)
            }
        }
        host.isFocusable = true
        host.isFocusableInTouchMode = true
        if (!addSearchWindow(host)) { state(2); return }
        pickerHost = host
        pickerState = state
        pickerAdd = add
        pickerAddThunder = addThunder
        GlassLog.d("smart page: widget picker opened over home")
        showAddSheet()
        if (sheetOverlay == null) endPicker()
    }

    /** [animated] = the sheet slides down; otherwise the window is gone at once. */
    fun closePickerOverHome(animated: Boolean) {
        if (pickerHost == null) return
        if (animated && sheetOverlay != null) closeAddSheet() else endPicker()
    }

    private fun endPicker() {
        val host = pickerHost ?: return
        pickerHost = null
        sheetOverlay = null
        sheetView = null
        removeSearchWindow(host)
        val st = pickerState
        pickerState = null
        pickerAdd = null
        pickerAddThunder = null
        st?.invoke(2)
    }

    private fun finishOverHome() {
        searchExt = null
        val st = searchState
        searchState = null
        st?.invoke(2)
    }

    /** Back: the search page / water settings close first. True if it was consumed here. */
    fun handleBack(): Boolean {
        if (searching) {
            closeSearch()
            return true
        }
        if (waterOverlay != null) {
            closeWaterSettings()
            return true
        }
        if (sheetOverlay != null) {
            closeAddSheet()
            return true
        }
        if (editing) {
            setEditing(false)
            return true
        }
        return false
    }

    fun release() {
        try { awHost?.stopListening() } catch (_: Throwable) {}
        awWaiters.clear()
        awPreviews.clear()
        pool.shutdownNow()
        searching = false
        revealAnim?.cancel()
        if (pickerHost != null) endPicker()
        searchWindows.toList().forEach { removeSearchWindow(it) }
        if (searchExt != null) finishOverHome()
        try {
            (activity.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager)?.hideSoftInputFromWindow(view.windowToken, 0)
        } catch (_: Throwable) {
        }
        try {
            torchCb?.let { (activity.getSystemService(Context.CAMERA_SERVICE) as? CameraManager)?.unregisterTorchCallback(it) }
        } catch (_: Throwable) {
        }
        torchCb = null
    }

    // ---- building blocks

    private fun label(text: String, sp: Float, color: Int, medium: Boolean = false) = TextView(activity).apply {
        this.text = text
        setTextColor(color)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
        if (medium) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }

    private fun lp() = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)

    private fun card(): LinearLayout {
        val c = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dpi(18f), dpi(16f), dpi(18f), dpi(16f))
            background = frost(dp(28f), false)
            isClickable = true // so it gets the UP / CANCEL that ends the press effect
        }
        pressable(c)
        return c
    }

    /** Quiet translucent material: one flat fill and a barely visible hairline. [solid] = sheets that must stay readable. */
    private fun frost(radius: Float, solid: Boolean, opaque: Boolean = false): GradientDrawable {
        val fill = when {
            opaque && night -> Color.rgb(34, 36, 46)
            opaque -> Color.rgb(246, 248, 252)
            solid && night -> Color.argb(215, 36, 38, 48)
            solid -> Color.argb(205, 246, 248, 252)
            night -> Color.argb(105, 40, 43, 54)
            else -> Color.argb(105, 250, 251, 255)
        }
        return GradientDrawable().apply {
            cornerRadius = radius
            setColor(fill)
            setStroke(1, Color.argb(if (night) 28 else 45, 255, 255, 255))
        }
    }

    /** Squishes under the finger and wobbles back like a drop. */
    private fun pressable(v: View) {
        v.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> v.animate().scaleX(0.975f).scaleY(0.955f).setStartDelay(0).setDuration(110).setInterpolator(ease).start()
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL ->
                    v.animate().scaleX(1f).scaleY(1f).setStartDelay(0).setDuration(620).setInterpolator(Motion.spring).start()
            }
            false
        }
    }

    /** Swipe-linked: lower cards trail a little and catch up as the page arrives (no timers, so no delay). */
    fun onProgress(p: Float) {
        items.forEachIndexed { i, v -> v.translationX = -(1f - p) * dp(12f) * minOf(i, 6) }
    }

    private fun item(v: View): View {
        items += v
        return v
    }

    private fun header(kind: Int, color: Int, title: String): View {
        val row = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val badge = FrameLayout(activity).apply {
            background = GradientDrawable().apply { shape = GradientDrawable.RECTANGLE; cornerRadius = dp(8f); setColor(color) }
        }
        badge.addView(Glyph(activity, kind, Color.WHITE), FrameLayout.LayoutParams(dpi(18f), dpi(18f), Gravity.CENTER))
        row.addView(badge, LinearLayout.LayoutParams(dpi(26f), dpi(26f)))
        row.addView(
            label(title.uppercase(Locale.getDefault()), 12.5f, secondary, true).apply { letterSpacing = 0.08f },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginStart = dpi(10f) }
        )
        return row
    }

    private fun countUp(tv: TextView, target: Int, delay: Long, text: (Int) -> String) {
        tv.text = text(0)
        ValueAnimator.ofInt(0, target).apply {
            startDelay = delay
            duration = 900
            interpolator = ease
            addUpdateListener { tv.text = text(it.animatedValue as Int) }
            start()
        }
    }

    // ---- page

    private fun build(): View {
        val topInset = insetTop.coerceAtLeast(dpi(24f))
        val bottomInset = insetBottom

        val col = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false
            setPadding(dpi(16f), topInset + dpi(18f), dpi(16f), bottomInset + dpi(110f))
        }
        fun add(v: View, bottom: Float = 12f) {
            col.addView(item(v), lp().apply { bottomMargin = dpi(bottom) })
        }

        add(headerBlock(), 18f)
        pageCol = col
        // the widgets live in a flow grid (4 cells wide): small widgets sit side by side, big ones take the row
        val flow = FlowLayout().apply { clipChildren = false; clipToPadding = false }
        flowView = flow
        col.addView(flow, lp())
        populate(false)

        val scroll = ScrollView(activity).apply {
            isVerticalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_ALWAYS // stretches at the ends on Android 12+
            clipToPadding = false
            addView(col, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        scrollView = scroll
        bottomInsetPx = bottomInset
        topInsetPx = topInset

        val root = FrameLayout(activity)
        root.addView(scroll, FrameLayout.LayoutParams(-1, -1))

        // no tinted bands: the content itself fades out at the edges
        scroll.isVerticalFadingEdgeEnabled = true
        scroll.setFadingEdgeLength(topInset + dpi(20f))

        val pill = searchPill()
        pill.scroller = scroll
        pill.content = col
        val bubble = editBubble()
        bubble.scroller = scroll
        bubble.content = col
        val addP = addWidgetPill()
        addP.scroller = scroll
        addP.content = col
        scroll.setOnScrollChangeListener { _, _, _, _, _ -> pill.invalidate(); bubble.invalidate(); addP.invalidate() }
        items += pill
        items += bubble
        root.addView(
            pill,
            FrameLayout.LayoutParams(-1, dpi(52f), Gravity.BOTTOM).apply {
                marginStart = dpi(16f); marginEnd = dpi(16f + 52f + 10f); bottomMargin = bottomInset + dpi(14f)
            }
        )
        root.addView(
            addP,
            FrameLayout.LayoutParams(-1, dpi(52f), Gravity.BOTTOM).apply {
                marginStart = dpi(16f); marginEnd = dpi(16f + 52f + 10f); bottomMargin = bottomInset + dpi(14f)
            }
        )
        root.addView(
            bubble,
            FrameLayout.LayoutParams(dpi(52f), dpi(52f), Gravity.BOTTOM or Gravity.END).apply {
                marginEnd = dpi(16f); bottomMargin = bottomInset + dpi(14f)
            }
        )
        rootView = root
        return root
    }

    // ---- widget layout

    /** Widgets added in later versions start in "Available" (not on the page) so an existing page does not change by itself. */
    private fun migrateLayout() {
        val known = (prefs.getString("widget_known", null) ?: "").split(',').filter { it.isNotEmpty() }.toSet()
        val fresh = catalog.filter { it.id !in known && !it.onByDefault }.map { it.id }
        if (known.size == catalog.size && fresh.isEmpty()) return
        val off = layoutOff()
        off.addAll(fresh)
        prefs.edit().putString("widget_off", off.joinToString(",")).putString("widget_known", catalog.joinToString(",") { it.id }).apply()
    }

    private fun layoutOrder(): MutableList<String> {
        val saved = (prefs.getString("widget_order", null) ?: "").split(',').filter { id -> id.startsWith("aw:") || catalog.any { it.id == id } }.distinct()
        return (saved + catalog.map { it.id }.filter { it !in saved }).toMutableList()
    }

    private fun layoutOff(): MutableSet<String> =
        (prefs.getString("widget_off", null) ?: "").split(',').filter { it.isNotEmpty() }.toMutableSet()

    private fun saveLayout(order: List<String>, off: Set<String>) {
        prefs.edit().putString("widget_order", order.joinToString(",")).putString("widget_off", off.joinToString(",")).apply()
    }

    private fun buildWidget(id: String): View? = when (id) {
        "toggles" -> togglesCard()
        "today" -> todayCard()
        "recent" -> if (recentPkgs.isNotEmpty()) recentCard() else null
        "water" -> waterCard()
        "battery" -> batteryCard()
        "storage" -> donutRow()
        "clock" -> clockCard()
        "oemclock" -> premiumClockCard(false)
        "oemclockc" -> premiumClockCard(true)
        "glassclock" -> glassClockCard()
        "nowplaying" -> nowPlayingCard()
        "month" -> monthCard()
        "volume" -> volumeCard()
        "stopwatch" -> stopwatchCard()
        "jf17" -> jf17Card()
        "network" -> networkCard()
        "worldclock" -> worldClockCard()
        "focus" -> focusCard()
        "hijri" -> hijriCard()
        else -> if (id.startsWith("aw:")) id.substring(3).toIntOrNull()?.let { androidWidgetCard(it) } else null
    }

    /** (Re)builds the widget cards under the greeting from the saved order, skipping the ones switched off. */
    private fun populate(animate: Boolean, highlightId: String? = null) {
        val flow = flowView ?: return
        migrateLayout()
        widgetViews.forEach { items.remove(it) }
        flow.clearItems()
        widgetViews.clear()
        starters.clear()
        toggles.clear()
        waterText = null; waterSub = null; waterBar = null; torchToggle = null
        val off = layoutOff()
        for (id in layoutOrder()) {
            if (id in off) continue
            val v = buildWidget(id) ?: continue
            val h = EditHolder(id)
            h.addView(v, FrameLayout.LayoutParams(-1, ViewGroup.LayoutParams.WRAP_CONTENT))
            h.cols = (v.tag as? Int) ?: 4
            h.badge.bringToFront() // the badge must sit above the card or the card takes the tap
            widgetViews += h
            flow.addItem(h)
            if (editing) applyEdit(h, true, false)
        }
        items.addAll(minOf(1, items.size), widgetViews)
        if (animate) {
            widgetViews.forEachIndexed { i, v ->
                v.alpha = 0f
                v.translationY = dp(18f)
                v.animate().alpha(1f).translationY(0f).setStartDelay(i * 50L).setDuration(380).setInterpolator(ease).start()
            }
            starters.forEachIndexed { i, st -> st(120L + i * 60L) }
            toggles.forEach { it.refresh() }
        } else {
            starters.forEachIndexed { i, st -> st(100L + i * 40L) }
            toggles.forEach { it.refresh() }
        }
        if (highlightId != null) {
            widgetViews.firstOrNull { (it as? EditHolder)?.id == highlightId }?.let { v ->
                v.alpha = 0f
                v.scaleX = 0.85f
                v.scaleY = 0.85f
                v.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(420).setInterpolator(android.view.animation.OvershootInterpolator(1.6f)).start()
            }
        }
    }

    private fun onKeyboard(insets: WindowInsets) {
        val ime = insets.getInsets(WindowInsets.Type.ime()).bottom
        val sv = searchScroll ?: return
        val b = maxOf(ime, bottomInsetPx) + dpi(16f)
        if (sv.paddingBottom != b) sv.setPadding(sv.paddingLeft, sv.paddingTop, sv.paddingRight, b)
    }

    private fun headerBlock(): View {
        val cal = Calendar.getInstance()
        val h = cal.get(Calendar.HOUR_OF_DAY)
        val greeting = when {
            h < 5 -> "Good night"
            h < 12 -> "Good morning"
            h < 17 -> "Good afternoon"
            h < 22 -> "Good evening"
            else -> "Good night"
        }
        val col = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL; setPadding(dpi(6f), dpi(6f), dpi(56f), 0) }
        val date = java.text.SimpleDateFormat("EEEE, d MMMM", Locale.getDefault()).format(cal.time)
        col.addView(label(date.uppercase(Locale.getDefault()), 12.5f, secondary, true).apply { letterSpacing = 0.08f })
        col.addView(
            label(greeting, 34f, primary).apply { typeface = Typeface.create("sans-serif-light", Typeface.NORMAL) },
            lp().apply { topMargin = dpi(2f) }
        )
        return col
    }

    // ---- quick buttons

    private inner class Toggle(
        val kind: Int,
        val name: String,
        val state: (() -> Boolean)?,
        val tap: () -> Unit
    ) {
        val box = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL }
        private val circle = FrameLayout(activity)
        private val glyph = Glyph(activity, kind, primary)
        private val bg = GradientDrawable().apply { shape = GradientDrawable.OVAL }

        init {
            circle.background = bg
            circle.addView(glyph, FrameLayout.LayoutParams(dpi(24f), dpi(24f), Gravity.CENTER))
            box.addView(circle, LinearLayout.LayoutParams(dpi(48f), dpi(48f)))
            box.addView(
                label(name, 11f, secondary).apply { maxLines = 1; gravity = Gravity.CENTER },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dpi(6f) }
            )
            box.isClickable = true
            box.setOnClickListener {
                tap()
                refresh()
            }
            box.setOnTouchListener { v, e ->
                when (e.actionMasked) {
                    MotionEvent.ACTION_DOWN -> circle.animate().scaleX(0.88f).scaleY(0.88f).setDuration(80).start()
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL ->
                        circle.animate().scaleX(1f).scaleY(1f).setDuration(340).setInterpolator(android.view.animation.OvershootInterpolator(2.4f)).start()
                }
                false
            }
            refresh()
        }

        fun refresh() {
            val on = try { state?.invoke() ?: false } catch (_: Throwable) { false }
            bg.setColor(if (on) blue else if (night) Color.argb(46, 255, 255, 255) else Color.argb(120, 255, 255, 255))
            glyph.tint = if (on) Color.WHITE else primary
        }
    }

    private fun launch(intent: Intent): Boolean {
        return try {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            activity.startActivity(intent)
            close()
            if (searchExt != null) closeSearch(1)
            if (pickerHost != null) endPicker()
            true
        } catch (_: Throwable) {
            false
        }
    }

    private fun togglesCard(): View {
        val c = card()
        initTorch()
        val wifi = { (activity.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager)?.isWifiEnabled == true }
        val bt = { (activity.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter?.isEnabled == true }
        val all = listOf(
            Toggle(Glyph.TORCH, "Torch", { torchOn }) { toggleTorch() }.also { torchToggle = it },
            Toggle(Glyph.WIFI, "Internet", wifi) { launch(Intent(Settings.Panel.ACTION_INTERNET_CONNECTIVITY)) },
            Toggle(Glyph.BT, "Bluetooth", bt) { launch(Intent(Settings.ACTION_BLUETOOTH_SETTINGS)) },
            Toggle(Glyph.CALC, "Calculator", null) { launch(Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, Intent.CATEGORY_APP_CALCULATOR)) },
            Toggle(Glyph.CAMERA, "Camera", null) { launch(Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA)) },
            Toggle(Glyph.ALARM, "Alarm", null) { launch(Intent(AlarmClock.ACTION_SHOW_ALARMS)) },
            Toggle(Glyph.TIMER, "Timer", null) { launch(Intent(AlarmClock.ACTION_SHOW_TIMERS)) },
            Toggle(Glyph.CALENDAR, "Calendar", null) { launch(Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, Intent.CATEGORY_APP_CALENDAR)) },
            Toggle(Glyph.FOLDER, "Downloads", null) { launch(Intent(DownloadManager.ACTION_VIEW_DOWNLOADS)) },
            Toggle(Glyph.SETTINGS, "Settings", null) { launch(Intent(Settings.ACTION_SETTINGS)) }
        )
        toggles += all
        for (r in 0 until 2) {
            val row = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }
            for (i in 0 until 5) {
                row.addView(all[r * 5 + i].box, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            }
            c.addView(row, lp().apply { if (r == 1) topMargin = dpi(14f) })
        }
        return c
    }

    private fun initTorch() {
        try {
            val cm = activity.getSystemService(Context.CAMERA_SERVICE) as? CameraManager ?: return
            torchCb?.let { cm.unregisterTorchCallback(it) }
            torchCb = null
            torchId = cm.cameraIdList.firstOrNull {
                val ch = cm.getCameraCharacteristics(it)
                ch.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true &&
                    ch.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK
            }
            val cb = object : CameraManager.TorchCallback() {
                override fun onTorchModeChanged(cameraId: String, enabled: Boolean) {
                    if (cameraId == torchId) {
                        torchOn = enabled
                        torchToggle?.refresh()
                    }
                }
            }
            cm.registerTorchCallback(cb, null)
            torchCb = cb
        } catch (_: Throwable) {
        }
    }

    private fun toggleTorch() {
        try {
            val id = torchId ?: return
            (activity.getSystemService(Context.CAMERA_SERVICE) as? CameraManager)?.setTorchMode(id, !torchOn)
        } catch (_: Throwable) {
        }
    }

    // ---- cards

    private fun todayCard(): View {
        val c = card()
        val cal = Calendar.getInstance()
        val day = cal.get(Calendar.DAY_OF_YEAR)
        val total = cal.getActualMaximum(Calendar.DAY_OF_YEAR)
        val pct = day * 100 / total
        c.addView(header(Glyph.CALENDAR, Color.rgb(234, 67, 53), "Today"))
        val row = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        row.addView(label(cal.get(Calendar.DAY_OF_MONTH).toString(), READOUT_SP, primary).apply { typeface = Typeface.create("sans-serif-light", Typeface.NORMAL) })
        val side = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        side.addView(label(java.text.SimpleDateFormat("EEEE", Locale.getDefault()).format(cal.time), 20f, primary))
        side.addView(label(
            java.text.SimpleDateFormat("MMMM yyyy", Locale.getDefault()).format(cal.time) + "  ·  Week " + cal.get(Calendar.WEEK_OF_YEAR),
            13.5f, secondary
        ))
        row.addView(side, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginStart = dpi(14f) })
        c.addView(row, lp().apply { topMargin = dpi(8f) })
        val bar = ThinBar(activity, Color.rgb(255, 69, 58), track)
        starters += { d -> bar.animateTo(day / total.toFloat(), d) }
        c.addView(bar, LinearLayout.LayoutParams(-1, dpi(10f)).apply { topMargin = dpi(12f) })
        c.addView(label("Day $day of $total  ·  ${total - day} days left  ·  $pct% of the year", 12.5f, secondary), lp().apply { topMargin = dpi(10f) })
        c.setOnClickListener { openSettings(Intent(Settings.ACTION_DATE_SETTINGS)) }
        return c
    }

    private fun recentCard(): View {
        val c = card()
        c.addView(header(Glyph.TIMER, Color.rgb(255, 149, 0), "Recent from home"))
        val pm = activity.packageManager
        val row = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }
        for (p in recentPkgs) {
            val cell = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                isClickable = true
                setOnClickListener {
                    pm.getLaunchIntentForPackage(p)?.let { launch(it) }
                }
            }
            val icon = ImageView(activity).apply { try { setImageDrawable(pm.getApplicationIcon(p)) } catch (_: Throwable) { } }
            cell.addView(icon, LinearLayout.LayoutParams(dpi(50f), dpi(50f)))
            val name = try { pm.getApplicationLabel(pm.getApplicationInfo(p, 0)).toString() } catch (_: Throwable) { p }
            cell.addView(
                label(name, 11f, secondary).apply { maxLines = 1; gravity = Gravity.CENTER; ellipsize = android.text.TextUtils.TruncateAt.END },
                LinearLayout.LayoutParams(dpi(62f), ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dpi(6f) }
            )
            row.addView(cell, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        }
        c.addView(row, lp().apply { topMargin = dpi(12f) })
        return c
    }

    private fun waterCard(): View {
        val c = card()
        val cal = Calendar.getInstance()
        val today = cal.get(Calendar.YEAR) * 1000 + cal.get(Calendar.DAY_OF_YEAR)
        cups = if (prefs.getInt("water_day", 0) == today) prefs.getInt("water_cups", 0) else 0
        c.addView(header(Glyph.DROP, Color.rgb(41, 168, 224), "Water"))

        val row = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val big = label("$cups / ${goal()}", READOUT_SP, primary).apply { typeface = Typeface.create("sans-serif-light", Typeface.NORMAL) }
        waterText = big
        row.addView(big, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(roundButton("−", false) { addCups(-1) }, LinearLayout.LayoutParams(dpi(44f), dpi(44f)))
        row.addView(roundButton("+", true) { addCups(1) }, LinearLayout.LayoutParams(dpi(44f), dpi(44f)).apply { marginStart = dpi(10f) })
        c.addView(row, lp().apply { topMargin = dpi(6f) })

        val sub = label(waterLine(), 13.5f, secondary)
        waterSub = sub
        c.addView(sub, lp().apply { topMargin = dpi(2f) })
        val bar = ThinBar(activity, Color.rgb(41, 168, 224), track)
        waterBar = bar
        starters += { d -> bar.animateTo((cups / goal().toFloat()).coerceIn(0f, 1f), d) }
        c.addView(bar, LinearLayout.LayoutParams(-1, dpi(10f)).apply { topMargin = dpi(12f) })
        c.setOnClickListener { showWaterSettings() } // tap the card (not the buttons): goal and cup size
        return c
    }

    private fun waterLine() = "cups  ·  " + "%.2f".format(cups * cupMl() / 1000f) + " L of " + "%.1f".format(goal() * cupMl() / 1000f) + " L"

    private fun addCups(d: Int) {
        val next = (cups + d).coerceIn(0, WATER_MAX)
        if (next == cups) return
        cups = next
        val cal = Calendar.getInstance()
        prefs.edit().putInt("water_day", cal.get(Calendar.YEAR) * 1000 + cal.get(Calendar.DAY_OF_YEAR)).putInt("water_cups", cups).apply()
        waterText?.let {
            it.text = "$cups / ${goal()}"
            it.scaleX = 1.08f
            it.scaleY = 1.08f
            it.pivotX = 0f
            it.animate().scaleX(1f).scaleY(1f).setDuration(380).setInterpolator(android.view.animation.OvershootInterpolator(2.2f)).start()
        }
        waterSub?.text = waterLine()
        waterBar?.animateTo((cups / goal().toFloat()).coerceAtMost(1f), 0L)
        try {
            view.performHapticFeedback(android.view.HapticFeedbackConstants.CONTEXT_CLICK)
        } catch (_: Throwable) {
        }
    }

    private fun roundButton(text: String, filled: Boolean, onClick: () -> Unit): View = TextView(activity).apply {
        this.text = text
        gravity = Gravity.CENTER
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 24f)
        setTextColor(if (filled) Color.WHITE else Color.rgb(41, 168, 224))
        background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            if (filled) setColor(Color.rgb(41, 168, 224)) else { setColor(Color.argb(if (night) 30 else 90, 255, 255, 255)); setStroke(dpi(1.2f), Color.argb(120, 41, 168, 224)) }
        }
        isClickable = true
        setOnClickListener { onClick() }
        setOnTouchListener { v, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> v.animate().scaleX(0.86f).scaleY(0.86f).setDuration(70).start()
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL ->
                    v.animate().scaleX(1f).scaleY(1f).setDuration(340).setInterpolator(android.view.animation.OvershootInterpolator(2.6f)).start()
            }
            false
        }
    }

    private fun batteryCard(): View {
        val c = card()
        val i = activity.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = i?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = i?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        val pct = if (level >= 0 && scale > 0) level * 100 / scale else -1
        val status = i?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val charging = status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL
        val temp = (i?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) ?: 0) / 10f
        c.addView(header(Glyph.BATTERY, Color.rgb(52, 199, 89), "Battery"))
        val big = label(if (pct >= 0) "$pct%" else "-", READOUT_SP, primary).apply { typeface = Typeface.create("sans-serif-light", Typeface.NORMAL) }
        c.addView(big, lp().apply { topMargin = dpi(6f); bottomMargin = dpi(12f) })
        if (pct >= 0) starters += { d -> countUp(big, pct, d) { "$it%" } }
        val bar = ThinBar(activity, if (pct in 0..15 && !charging) Color.rgb(255, 69, 58) else Color.rgb(52, 199, 89), track)
        starters += { d -> bar.animateTo(if (pct >= 0) pct / 100f else 0f, d) }
        c.addView(bar, LinearLayout.LayoutParams(-1, dpi(10f)))
        c.addView(label((if (charging) "Charging" else "On battery") + "  ·  " + "%.1f".format(temp) + " °C", 13f, secondary), lp().apply { topMargin = dpi(10f) })
        c.setOnClickListener { openSettings(Intent(Intent.ACTION_POWER_USAGE_SUMMARY), Intent(Settings.ACTION_BATTERY_SAVER_SETTINGS)) }
        return c
    }

    // ---- extra widgets: clock, month calendar, volume, stopwatch

    private fun clockCard(): View {
        val c = card()
        c.addView(header(Glyph.CLOCK, Color.rgb(0, 150, 160), "Clock"))
        val t = android.widget.TextClock(activity).apply {
            format12Hour = "h:mm a"
            format24Hour = "HH:mm"
            setTextColor(primary)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, READOUT_SP)
            typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
        }
        c.addView(t, lp().apply { topMargin = dpi(6f) })
        val zone = java.util.TimeZone.getDefault()
        c.addView(label(zone.getDisplayName(zone.inDaylightTime(java.util.Date()), java.util.TimeZone.LONG, Locale.getDefault()), 13f, secondary), lp().apply { topMargin = dpi(2f) })
        c.setOnClickListener { launch(Intent(AlarmClock.ACTION_SHOW_ALARMS)) }
        return c
    }

    /** Now playing: the home widget's own views (RemoteViews applied here), kept in step with the music while the card is shown. */
    private fun nowPlayingCard(): View {
        val box = FrameLayout(activity).apply { tag = 4; isClickable = true }
        pressable(box)
        val hPx = dpi(194f)
        // the line is drawn live (AGSL) over the widget's line view and keeps its own state across redraws, so it glides
        val glow = SeekGlowView(activity)
        fun placeGlow(root: View) {
            val seek = root.findViewById<View>(R.id.np_seek) ?: return
            var x = 0; var y = 0
            var cur: View = seek
            while (cur !== root) { x += cur.left; y += cur.top; cur = cur.parent as? View ?: return }
            if (seek.width <= 0) return
            val old = glow.layoutParams as? FrameLayout.LayoutParams
            if (glow.parent != null && old != null && old.width == seek.width && old.height == seek.height && old.leftMargin == x && old.topMargin == y) return
            val lp = FrameLayout.LayoutParams(seek.width, seek.height).apply { leftMargin = x; topMargin = y }
            if (glow.parent == null) box.addView(glow, lp) else glow.layoutParams = lp
        }
        fun show() {
            val w = box.width.takeIf { it > 0 } ?: (activity.resources.displayMetrics.widthPixels - dpi(32f))
            // the page's own glass card, washed with the cover's colour (and a little darker by day, the text is white)
            val st = NowPlaying.state
            val acc = Slab.accent(st?.art)
            fun a(c: Int, al: Int) = Color.argb(al, Color.red(c), Color.green(c), Color.blue(c))
            box.background = android.graphics.drawable.LayerDrawable(arrayOf(
                frost(dp(28f), false),
                GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(a(acc, if (st != null) 34 else 16), a(acc, 10))).apply { cornerRadius = dp(28f) },
                GradientDrawable().apply { cornerRadius = dp(28f); setColor(if (night) Color.argb(30, 0, 0, 0) else Color.argb(80, 20, 22, 30)) }
            ))
            try {
                val v = NowPlayingWidget.views(activity, st, w, hPx, engineGlass = true).apply(activity, box)
                box.removeAllViews()
                box.addView(v, FrameLayout.LayoutParams(-1, hPx))
                if (st != null) glow.setState(st.position, st.at, st.speed, st.duration, st.playing, acc)
                else glow.setState(0L, 0L, 1f, 0L, false, acc)
                glow.visibility = View.VISIBLE
                // the widget's views are laid out after this; put the line over its line view then (and whenever it moves)
                v.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
                    try { placeGlow(v) } catch (t: Throwable) { GlassLog.e("now playing line failed", t) }
                }
            } catch (t: Throwable) { GlassLog.e("now playing card failed", t) }
        }
        val changed: () -> Unit = { show() }
        box.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) {
                NowPlayingWidget.Live.start(activity)
                NowPlaying.addListener(changed)
                show()
            }
            override fun onViewDetachedFromWindow(v: View) {
                NowPlaying.removeListener(changed)
            }
        })
        box.minimumHeight = hPx
        show()
        return box
    }

    /** Liquid glass clock: the time is glass over the page's own background (see [GlassClockView]). No card around it. */
    private fun glassClockCard(): View {
        val v = GlassClockView(activity, night).apply {
            isClickable = true
            tag = 4
            // same sheet as on home: open Clock, or change the glass style
            setOnClickListener { launch(Intent(activity, GlassClockStyleActivity::class.java).putExtra(GlassClockStyleActivity.EXTRA_FROM_TAP, true)) }
        }
        pressable(v)
        return FrameLayout(activity).apply {
            tag = 4
            addView(v, FrameLayout.LayoutParams(-1, dpi(150f)))
        }
    }

    /** ColorOS 17 style fluid clock: date line, big two-tone time (hour solid, minutes softer). No card, the page shows through. */
    private fun premiumClockCard(center: Boolean): View {
        // OnePlus / ColorOS style: weekday on top, a big light time, the date under it
        val c = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dpi(6f), dpi(4f), dpi(6f), dpi(4f))
            isClickable = true
            tag = 4
            if (center) gravity = Gravity.CENTER_HORIZONTAL
        }
        val shadow = Color.argb(if (night) 70 else 30, 0, 0, 0)
        fun clockText(f12: String, f24: String, sp: Float, family: String) = android.widget.TextClock(activity).apply {
            format12Hour = f12
            format24Hour = f24
            setTextColor(primary)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
            includeFontPadding = false
            typeface = Typeface.create(family, Typeface.NORMAL)
            setShadowLayer(dp(6f), 0f, dp(1f), shadow)
            if (center) gravity = Gravity.CENTER_HORIZONTAL
        }
        c.addView(clockText("EEEE", "EEEE", 36f, "sans-serif"), lp())
        c.addView(clockText("hh:mm", "HH:mm", 96f, "sans-serif-light"), lp().apply { topMargin = -dpi(6f) })
        c.addView(clockText("MMM d", "MMM d", 20f, "sans-serif"), lp())
        c.setOnClickListener { launch(Intent(AlarmClock.ACTION_SHOW_ALARMS)) }
        return c
    }

    private fun monthCard(): View {
        val c = card()
        val now = Calendar.getInstance()
        c.addView(header(Glyph.CALENDAR, Color.rgb(88, 86, 214), java.text.SimpleDateFormat("MMMM yyyy", Locale.getDefault()).format(now.time)))
        val first = (now.clone() as Calendar).apply { set(Calendar.DAY_OF_MONTH, 1) }
        val fdw = now.firstDayOfWeek
        val offset = (first.get(Calendar.DAY_OF_WEEK) - fdw + 7) % 7
        val days = now.getActualMaximum(Calendar.DAY_OF_MONTH)
        val today = now.get(Calendar.DAY_OF_MONTH)
        val names = java.text.DateFormatSymbols.getInstance().shortWeekdays
        fun cell(text: String, color: Int, mark: Boolean, medium: Boolean): View = TextView(activity).apply {
            this.text = text
            gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            setTextColor(color)
            if (medium) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }
        val head = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }
        for (i in 0 until 7) {
            val d = ((fdw - 1 + i) % 7) + 1
            head.addView(cell(names[d].take(1).uppercase(Locale.getDefault()), secondary, false, true), LinearLayout.LayoutParams(0, dpi(26f), 1f))
        }
        c.addView(head, lp().apply { topMargin = dpi(10f) })
        val rows = (offset + days + 6) / 7
        for (r in 0 until rows) {
            val row = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }
            for (col in 0 until 7) {
                val day = r * 7 + col - offset + 1
                val v: View = when {
                    day !in 1..days -> View(activity)
                    day == today -> FrameLayout(activity).apply {
                        // round marker on a square so it never turns into an oval
                        addView(
                            cell(day.toString(), Color.WHITE, false, true).apply {
                                background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(blue) }
                            },
                            FrameLayout.LayoutParams(dpi(30f), dpi(30f), Gravity.CENTER)
                        )
                    }
                    else -> cell(day.toString(), primary, false, false)
                }
                row.addView(v, LinearLayout.LayoutParams(0, dpi(34f), 1f))
            }
            c.addView(row, lp())
        }
        c.setOnClickListener { launch(Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, Intent.CATEGORY_APP_CALENDAR)) }
        return c
    }

    private fun volumeCard(): View {
        val c = card()
        c.addView(header(Glyph.VOLUME, Color.rgb(255, 45, 85), "Volume"))
        val am = activity.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        var first = true
        fun slider(title: String, stream: Int) {
            val max = try { am?.getStreamMaxVolume(stream) ?: 0 } catch (_: Throwable) { 0 }
            if (am == null || max <= 0) return
            val cur = try { am.getStreamVolume(stream) } catch (_: Throwable) { 0 }
            val pct = label("${cur * 100 / max}%", 13.5f, secondary)
            val head = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            head.addView(label(title, 14.5f, primary), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            head.addView(pct)
            c.addView(head, lp().apply { topMargin = dpi(if (first) 12f else 14f) })
            first = false
            val sl = GlassSlider(activity, blue, track, Color.argb(235, 255, 255, 255)).apply {
                this.max = max
                progress = cur
                onChange = { p ->
                    try { am.setStreamVolume(stream, p, 0) } catch (_: Throwable) {}
                    pct.text = "${p * 100 / max}%"
                }
            }
            c.addView(sl, LinearLayout.LayoutParams(-1, dpi(36f)).apply { topMargin = dpi(8f) })
        }
        slider("Media", AudioManager.STREAM_MUSIC)
        slider("Ringtone", AudioManager.STREAM_RING)
        slider("Alarm", AudioManager.STREAM_ALARM)
        return c
    }

    private fun stopwatchCard(): View {
        val c = card()
        c.addView(header(Glyph.TIMER, Color.rgb(175, 82, 222), "Stopwatch"))
        fun now() = android.os.SystemClock.elapsedRealtime()
        // saved as (running, time already counted, moment it was last started) so it keeps going while the page is closed
        var running = prefs.getBoolean("sw_running", false)
        var acc = prefs.getLong("sw_acc", 0L)
        var started = prefs.getLong("sw_start", 0L)
        if (running && started > now()) { running = false; acc = 0L } // rebooted
        fun elapsed() = if (running) acc + (now() - started) else acc
        fun save() = prefs.edit().putBoolean("sw_running", running).putLong("sw_acc", acc).putLong("sw_start", started).apply()
        val big = label("", READOUT_SP, primary).apply { typeface = Typeface.create("sans-serif-light", Typeface.NORMAL) }
        fun show() {
            val ms = elapsed()
            val cs = (ms / 10) % 100
            val sec = (ms / 1000) % 60
            val min = ms / 60000
            big.text = String.format(Locale.US, "%02d:%02d.%02d", min, sec, cs)
        }
        show()
        c.addView(big, lp().apply { topMargin = dpi(6f) })
        val tick = object : Runnable {
            override fun run() {
                if (!running || !big.isAttachedToWindow) return
                show()
                big.postDelayed(this, 40L)
            }
        }
        fun pillButton(text: String, color: Int, filled: Boolean) = label(text, 15f, if (filled) Color.WHITE else color, true).apply {
            gravity = Gravity.CENTER
            isClickable = true
            background = GradientDrawable().apply {
                cornerRadius = dp(22f)
                if (filled) setColor(color) else { setColor(Color.TRANSPARENT); setStroke(dpi(1.5f), color) }
            }
        }
        val purple = Color.rgb(175, 82, 222)
        val toggle = pillButton(if (running) "Pause" else "Start", purple, true)
        val reset = pillButton("Reset", purple, false)
        toggle.setOnClickListener {
            if (running) { acc = elapsed(); running = false }
            else { started = now(); running = true; big.post(tick) }
            toggle.text = if (running) "Pause" else "Start"
            save(); show()
        }
        reset.setOnClickListener {
            running = false; acc = 0L; started = 0L
            toggle.text = "Start"
            save(); show()
        }
        val row = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }
        row.addView(toggle, LinearLayout.LayoutParams(0, dpi(44f), 1f).apply { marginEnd = dpi(6f) })
        row.addView(reset, LinearLayout.LayoutParams(0, dpi(44f), 1f).apply { marginStart = dpi(6f) })
        c.addView(row, lp().apply { topMargin = dpi(12f) })
        if (running) big.post(tick)
        return c
    }

    // ---- more widgets: JF-17 Thunder, network speed, world clock, focus timer, Islamic date

    private fun pillBtn(text: String, color: Int, filled: Boolean) = label(text, 15f, if (filled) Color.WHITE else color, true).apply {
        gravity = Gravity.CENTER
        isClickable = true
        background = GradientDrawable().apply {
            cornerRadius = dp(22f)
            if (filled) setColor(color) else { setColor(Color.TRANSPARENT); setStroke(dpi(1.5f), color) }
        }
    }

    private fun lightType(tv: TextView) = tv.apply { typeface = Typeface.create("sans-serif-light", Typeface.NORMAL) }

    private fun jf17Card(): View {
        val c = card()
        c.background = GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(Color.rgb(5, 38, 31), Color.rgb(10, 66, 50), Color.rgb(9, 30, 52))).apply {
            cornerRadius = dp(28f)
            setStroke(1, Color.argb(60, 255, 255, 255))
        }
        c.addView(label("PAKISTAN AIR FORCE", 11.5f, Color.rgb(120, 220, 160), true).apply { letterSpacing = 0.12f })
        val jet = JetView(activity)
        c.addView(jet, LinearLayout.LayoutParams(-1, dpi(200f)).apply { topMargin = dpi(6f) })
        c.addView(label("JF-17 Thunder", 24f, Color.WHITE, true))
        fun chip(t: String) = label(t, 12f, Color.WHITE, true).apply {
            setPadding(dpi(10f), dpi(5f), dpi(10f), dpi(5f))
            background = GradientDrawable().apply { cornerRadius = dp(14f); setColor(Color.argb(40, 255, 255, 255)) }
        }
        val row = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }
        row.addView(chip("Mach 1.6"))
        row.addView(chip("Single engine"), LinearLayout.LayoutParams(-2, -2).apply { marginStart = dpi(8f) })
        row.addView(chip("Pak–China"), LinearLayout.LayoutParams(-2, -2).apply { marginStart = dpi(8f) })
        c.addView(row, lp().apply { topMargin = dpi(10f) })
        c.setOnClickListener {
            jet.surge() // tap = afterburner
            try { c.performHapticFeedback(android.view.HapticFeedbackConstants.CONTEXT_CLICK) } catch (_: Throwable) {}
        }
        return c
    }

    private fun networkCard(): View {
        val c = card()
        val teal = Color.rgb(48, 176, 199)
        c.addView(header(Glyph.WIFI, teal, "Network"))
        fun speed(bps: Float): String =
            if (bps >= 1_000_000f) String.format(Locale.US, "%.1f MB/s", bps / 1e6f) else String.format(Locale.US, "%d KB/s", (bps / 1000f).toInt())
        fun size(b: Long): String =
            if (b >= 1_000_000_000L) String.format(Locale.US, "%.2f GB", b / 1e9) else String.format(Locale.US, "%d MB", b / 1_000_000L)
        val down = lightType(label("0 KB/s", 28f, primary))
        val up = lightType(label("0 KB/s", 28f, primary))
        fun column(title: String, v: TextView) = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            addView(label(title, 12.5f, secondary, true).apply { letterSpacing = 0.06f })
            addView(v)
        }
        val row = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }
        row.addView(column("↓  DOWNLOAD", down), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(column("↑  UPLOAD", up), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        c.addView(row, lp().apply { topMargin = dpi(8f) })
        val spark = SparkView(activity, teal)
        c.addView(spark, LinearLayout.LayoutParams(-1, dpi(34f)).apply { topMargin = dpi(12f) })
        val total = label("", 12.5f, secondary)
        c.addView(total, lp().apply { topMargin = dpi(10f) })
        var lastRx = android.net.TrafficStats.getTotalRxBytes()
        var lastTx = android.net.TrafficStats.getTotalTxBytes()
        var lastT = android.os.SystemClock.elapsedRealtime()
        fun showTotal(rx: Long, tx: Long) {
            if (rx >= 0L && tx >= 0L) total.text = "Since boot  ·  ↓ " + size(rx) + "   ↑ " + size(tx)
        }
        showTotal(lastRx, lastTx)
        val tick = object : Runnable {
            override fun run() {
                if (!c.isAttachedToWindow) return
                val rx = android.net.TrafficStats.getTotalRxBytes()
                val tx = android.net.TrafficStats.getTotalTxBytes()
                val t = android.os.SystemClock.elapsedRealtime()
                val dt = Math.max(1L, t - lastT)
                if (rx >= 0L && lastRx >= 0L) {
                    val v = Math.max(0f, (rx - lastRx) * 1000f / dt)
                    down.text = speed(v)
                    spark.push(v)
                }
                if (tx >= 0L && lastTx >= 0L) up.text = speed(Math.max(0f, (tx - lastTx) * 1000f / dt))
                lastRx = rx; lastTx = tx; lastT = t
                showTotal(rx, tx)
                c.postDelayed(this, 1000L)
            }
        }
        c.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) {
                lastRx = android.net.TrafficStats.getTotalRxBytes()
                lastTx = android.net.TrafficStats.getTotalTxBytes()
                lastT = android.os.SystemClock.elapsedRealtime()
                c.removeCallbacks(tick)
                c.postDelayed(tick, 1000L)
            }

            override fun onViewDetachedFromWindow(v: View) {
                c.removeCallbacks(tick)
            }
        })
        c.setOnClickListener { openSettings(Intent("android.settings.DATA_USAGE_SETTINGS"), Intent(Settings.ACTION_WIRELESS_SETTINGS)) }
        return c
    }

    private fun worldClockCard(): View {
        val c = card()
        c.addView(header(Glyph.CLOCK, Color.rgb(255, 159, 10), "World clock"))
        val now = System.currentTimeMillis()
        val local = java.util.TimeZone.getDefault()
        fun cell(city: String, id: String): View {
            val tz = java.util.TimeZone.getTimeZone(id)
            val diff = (tz.getOffset(now) - local.getOffset(now)) / 3600000f
            val a = Math.abs(diff)
            val rel = if (a < 0.01f) "Same as you" else (if (diff > 0) "+" else "−") + (if (a % 1f == 0f) a.toInt().toString() else String.format(Locale.US, "%.1f", a)) + "h"
            val col = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
            col.addView(label(city, 13f, secondary, true))
            col.addView(android.widget.TextClock(activity).apply {
                timeZone = id
                format12Hour = "h:mm a"
                format24Hour = "HH:mm"
                setTextColor(primary)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 26f)
                typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
            })
            col.addView(label(rel, 12f, secondary))
            return col
        }
        fun rowOf(a: View, b: View) = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(a, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(b, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        }
        c.addView(rowOf(cell("Karachi", "Asia/Karachi"), cell("London", "Europe/London")), lp().apply { topMargin = dpi(10f) })
        c.addView(rowOf(cell("Dubai", "Asia/Dubai"), cell("New York", "America/New_York")), lp().apply { topMargin = dpi(14f) })
        c.setOnClickListener { launch(Intent(AlarmClock.ACTION_SHOW_ALARMS)) }
        return c
    }

    private fun focusCard(): View {
        val c = card()
        val red = Color.rgb(255, 69, 58)
        c.addView(header(Glyph.TIMER, red, "Focus"))
        fun now() = android.os.SystemClock.elapsedRealtime()
        var lenMin = prefs.getInt("focus_len", 25)
        var running = prefs.getBoolean("focus_running", false)
        var endAt = prefs.getLong("focus_end", 0L)
        var left = prefs.getLong("focus_left", lenMin * 60_000L)
        if (running && endAt - now() > lenMin * 60_000L + 2000L) { running = false; left = lenMin * 60_000L } // rebooted
        fun remaining(): Long = if (running) Math.max(0L, endAt - now()) else left
        fun save() = prefs.edit().putInt("focus_len", lenMin).putBoolean("focus_running", running).putLong("focus_end", endAt).putLong("focus_left", left).apply()
        val big = lightType(label("", READOUT_SP, primary))
        val state = label("", 13f, secondary)
        val bar = ThinBar(activity, red, track)
        val toggle = pillBtn(if (running) "Pause" else "Start", red, true)
        val reset = pillBtn("Reset", red, false)
        fun show() {
            val ms = remaining()
            val total = lenMin * 60_000L
            val s = (ms + 999L) / 1000L
            big.text = String.format(Locale.US, "%02d:%02d", s / 60, s % 60)
            bar.animateTo(if (total > 0L) 1f - ms.toFloat() / total else 0f, 0L)
            state.text = when {
                running -> "Focusing…"
                ms == 0L -> "Time's up, nice work"
                ms < total -> "Paused"
                else -> "Ready"
            }
        }
        val tick = object : Runnable {
            override fun run() {
                if (!c.isAttachedToWindow) return
                if (running && remaining() == 0L) {
                    running = false; left = 0L; save()
                    toggle.text = "Start"
                    for (i in 0 until 3) c.postDelayed({ try { c.performHapticFeedback(android.view.HapticFeedbackConstants.CONFIRM) } catch (_: Throwable) {} }, i * 240L)
                }
                show()
                if (running) c.postDelayed(this, 500L)
            }
        }
        val topRow = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        topRow.addView(big)
        topRow.addView(state, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dpi(14f) })
        c.addView(topRow, lp().apply { topMargin = dpi(6f) })
        c.addView(bar, LinearLayout.LayoutParams(-1, dpi(8f)).apply { topMargin = dpi(10f) })
        val presets = listOf(15, 25, 45)
        val chips = ArrayList<TextView>()
        fun styleChips() {
            chips.forEachIndexed { i, t ->
                val sel = presets[i] == lenMin
                t.setTextColor(if (sel) Color.WHITE else red)
                t.background = GradientDrawable().apply {
                    cornerRadius = dp(17f)
                    if (sel) setColor(red) else { setColor(Color.TRANSPARENT); setStroke(dpi(1.2f), red) }
                }
            }
        }
        val chipRow = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }
        for ((i, m) in presets.withIndex()) {
            val t = label("$m min", 13.5f, red, true).apply {
                gravity = Gravity.CENTER
                isClickable = true
                setOnClickListener {
                    if (!running) { lenMin = m; left = m * 60_000L; save(); styleChips(); show() }
                }
            }
            chips += t
            chipRow.addView(t, LinearLayout.LayoutParams(0, dpi(34f), 1f).apply { if (i > 0) marginStart = dpi(8f) })
        }
        styleChips()
        c.addView(chipRow, lp().apply { topMargin = dpi(14f) })
        toggle.setOnClickListener {
            if (running) { left = remaining(); running = false }
            else {
                if (left <= 0L) left = lenMin * 60_000L
                endAt = now() + left
                running = true
                c.removeCallbacks(tick)
                c.post(tick)
            }
            toggle.text = if (running) "Pause" else "Start"
            save(); show()
        }
        reset.setOnClickListener {
            running = false; left = lenMin * 60_000L
            c.removeCallbacks(tick)
            toggle.text = "Start"
            save(); show()
        }
        val row = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }
        row.addView(toggle, LinearLayout.LayoutParams(0, dpi(44f), 1f).apply { marginEnd = dpi(6f) })
        row.addView(reset, LinearLayout.LayoutParams(0, dpi(44f), 1f).apply { marginStart = dpi(6f) })
        c.addView(row, lp().apply { topMargin = dpi(12f) })
        show()
        c.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) {
                c.removeCallbacks(tick)
                c.post(tick)
            }

            override fun onViewDetachedFromWindow(v: View) {
                c.removeCallbacks(tick)
            }
        })
        return c
    }

    private fun hijriCard(): View {
        val c = card()
        val green = Color.rgb(0, 150, 100)
        c.addView(header(Glyph.CALENDAR, green, "Islamic date"))
        val months = arrayOf(
            "Muharram", "Safar", "Rabi' al-awwal", "Rabi' al-thani", "Jumada al-awwal", "Jumada al-thani",
            "Rajab", "Sha'ban", "Ramadan", "Shawwal", "Dhu al-Qi'dah", "Dhu al-Hijjah"
        )
        // moon sighting can differ by a day from the calculated calendar: the person can nudge it (starts at -1 in Pakistan)
        var adj = if (prefs.contains("hijri_adj")) prefs.getInt("hijri_adj", 0) else if (Locale.getDefault().country == "PK") -1 else 0
        val big = lightType(label("", READOUT_SP, primary))
        val month = label("", 20f, primary)
        val sub = label("", 13.5f, secondary)
        fun show() {
            val cal = android.icu.util.IslamicCalendar()
            cal.calculationType = android.icu.util.IslamicCalendar.CalculationType.ISLAMIC_UMALQURA
            cal.timeInMillis = System.currentTimeMillis() + adj * 86_400_000L
            big.text = cal.get(android.icu.util.Calendar.DAY_OF_MONTH).toString()
            month.text = months[cal.get(android.icu.util.Calendar.MONTH).coerceIn(0, 11)]
            val note = if (adj == 0) "Umm al-Qura" else "adjusted " + (if (adj > 0) "+" else "−") + Math.abs(adj) + " day"
            sub.text = cal.get(android.icu.util.Calendar.YEAR).toString() + " AH  ·  " + note
        }
        show()
        val row = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        row.addView(big)
        val side = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        side.addView(month)
        side.addView(sub)
        row.addView(side, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dpi(14f) })
        c.addView(row, lp().apply { topMargin = dpi(8f) })
        fun nudge(by: Int) {
            adj = (adj + by).coerceIn(-2, 2)
            prefs.edit().putInt("hijri_adj", adj).apply()
            show()
        }
        val minus = pillBtn("−1 day", green, false).apply { setOnClickListener { nudge(-1) } }
        val plus = pillBtn("+1 day", green, false).apply { setOnClickListener { nudge(1) } }
        val btns = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }
        btns.addView(minus, LinearLayout.LayoutParams(0, dpi(38f), 1f).apply { marginEnd = dpi(6f) })
        btns.addView(plus, LinearLayout.LayoutParams(0, dpi(38f), 1f).apply { marginStart = dpi(6f) })
        c.addView(btns, lp().apply { topMargin = dpi(12f) })
        return c
    }

    private fun donutRow(): View {
        val st = StatFs(Environment.getDataDirectory().path)
        val total = st.blockCountLong * st.blockSizeLong
        val free = st.availableBlocksLong * st.blockSizeLong
        val used = (total - free).coerceAtLeast(0L)
        val mi = ActivityManager.MemoryInfo()
        (activity.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager)?.getMemoryInfo(mi)
        val mUsed = (mi.totalMem - mi.availMem).coerceAtLeast(0L)

        val row = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL; clipChildren = false }
        row.addView(
            donutCard(Glyph.STORAGE, Color.rgb(10, 110, 230), "Storage", if (total > 0) used.toFloat() / total else 0f,
                "${gb(used)} of ${gb(total)}", "${gb(free)} free",
                Intent(Settings.ACTION_INTERNAL_STORAGE_SETTINGS), Intent(Settings.ACTION_MEMORY_CARD_SETTINGS)),
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dpi(6f) }
        )
        row.addView(
            donutCard(Glyph.MEMORY, Color.rgb(255, 149, 0), "Memory", if (mi.totalMem > 0) mUsed.toFloat() / mi.totalMem else 0f,
                "${gb(mUsed)} of ${gb(mi.totalMem)}", "${gb(mi.availMem)} free",
                Intent(Settings.ACTION_DEVICE_INFO_SETTINGS), Intent(Settings.ACTION_SETTINGS)),
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dpi(6f) }
        )
        return row
    }

    private fun donutCard(kind: Int, color: Int, title: String, fraction: Float, line1: String, line2: String, vararg settings: Intent): View {
        val c = card()
        c.setOnClickListener { openSettings(*settings) }
        c.setPadding(dpi(14f), dpi(16f), dpi(14f), dpi(16f))
        c.addView(header(kind, color, title))
        val d = Donut(activity, fraction, color, track, primary, secondary)
        starters += { delay -> d.start(delay) }
        c.addView(d, LinearLayout.LayoutParams(dpi(104f), dpi(104f)).apply { gravity = Gravity.CENTER_HORIZONTAL; topMargin = dpi(12f); bottomMargin = dpi(10f) })
        c.addView(label(line1, 12.5f, primary).apply { gravity = Gravity.CENTER; maxLines = 1 }, lp())
        c.addView(label(line2, 12f, secondary).apply { gravity = Gravity.CENTER; maxLines = 1 }, lp())
        return c
    }

    private fun gb(bytes: Long) = "%.1f GB".format(bytes / 1_000_000_000.0)

    // ---- edit bubble and edit screen

    // ---- in-page edit mode: drag cards to reorder, x to remove, bottom sheet to add

    /** A widget card plus its remove badge. In edit mode it swallows touches: long-press drags it, the badge removes it. */
    private inner class EditHolder(val id: String) : FrameLayout(activity) {
        var editMode = false
        var cols = 4
        var wiggle: ObjectAnimator? = null
        var downRawX = 0f
        var downRawY = 0f
        private var downX = 0f
        private var downY = 0f
        private var toBadge = false
        var dragging = false
        private val slop = ViewConfiguration.get(activity).scaledTouchSlop
        val badge = TextView(activity).apply {
            text = "×"
            gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
            setTextColor(Color.WHITE)
            includeFontPadding = false
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.rgb(70, 74, 86))
                setStroke(dpi(1.5f), Color.WHITE)
            }
            visibility = View.GONE
            isClickable = true
            setOnClickListener { removeWidget(this@EditHolder) }
        }
        private val longPress = Runnable { startDrag(this) }

        init {
            addView(badge, LayoutParams(dpi(28f), dpi(28f), Gravity.TOP or Gravity.END))
        }

        private fun hitBadge(x: Float, y: Float) = x > badge.left - dp(12f) && x < badge.right + dp(12f) && y < badge.bottom + dp(12f)

        override fun onInterceptTouchEvent(e: MotionEvent): Boolean {
            if (!editMode) return false
            if (e.actionMasked == MotionEvent.ACTION_DOWN) toBadge = hitBadge(e.x, e.y)
            return !toBadge
        }

        override fun onTouchEvent(e: MotionEvent): Boolean {
            if (!editMode) return super.onTouchEvent(e)
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.x; downY = e.y; downRawX = e.rawX; downRawY = e.rawY
                    dragging = false
                    postDelayed(longPress, 260L)
                }
                MotionEvent.ACTION_MOVE -> {
                    if (dragging) dragMove(e.rawX, e.rawY)
                    else if (Math.abs(e.x - downX) > slop || Math.abs(e.y - downY) > slop) removeCallbacks(longPress)
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    removeCallbacks(longPress)
                    if (dragging) dropDrag()
                }
            }
            return true
        }
    }

    private fun applyEdit(h: EditHolder, on: Boolean, animate: Boolean) {
        h.editMode = on
        val card = h.getChildAt(0) ?: return
        h.wiggle?.cancel()
        h.wiggle = null
        if (on) {
            h.badge.visibility = View.VISIBLE
            if (animate) { h.badge.alpha = 0f; h.badge.animate().alpha(1f).setDuration(220).start() } else h.badge.alpha = 1f
            card.animate().scaleX(0.95f).scaleY(0.95f).setDuration(if (animate) 240L else 0L).setInterpolator(ease).start()
            h.wiggle = ObjectAnimator.ofFloat(card, View.ROTATION, -0.6f, 0.6f).apply {
                duration = 130L + (Math.random() * 50).toLong()
                repeatCount = ValueAnimator.INFINITE
                repeatMode = ValueAnimator.REVERSE
                start()
                currentPlayTime = (Math.random() * 130).toLong()
            }
        } else {
            h.badge.visibility = View.GONE
            card.rotation = 0f
            card.animate().scaleX(1f).scaleY(1f).setDuration(if (animate) 240L else 0L).setInterpolator(ease).start()
        }
    }

    /** Bubble: pencil opens edit mode, tick (same spot) leaves it. The search pill is swapped for "Add widget" meanwhile. */
    private fun setEditing(on: Boolean) {
        if (editing == on) return
        if (on && (searching || waterOverlay != null)) return
        editing = on
        widgetViews.forEach { (it as? EditHolder)?.let { h -> applyEdit(h, on, true) } }
        val pill = pillView
        val add = addPill
        bubbleEditGlyph?.visibility = if (on) View.GONE else View.VISIBLE
        bubbleDoneGlyph?.visibility = if (on) View.VISIBLE else View.GONE
        if (on) {
            loadAndroidWidgets(null) // ready by the time the picker's Android tab is opened
            pill?.isClickable = false
            pill?.animate()?.alpha(0f)?.setDuration(160)?.withEndAction { if (editing) pill?.visibility = View.INVISIBLE }?.start()
            add?.visibility = View.VISIBLE
            add?.alpha = 0f
            add?.animate()?.alpha(1f)?.setDuration(220)?.setStartDelay(80)?.start()
            try { view.performHapticFeedback(android.view.HapticFeedbackConstants.CONTEXT_CLICK) } catch (_: Throwable) {}
        } else {
            closeAddSheet()
            add?.animate()?.alpha(0f)?.setStartDelay(0)?.setDuration(140)?.withEndAction { if (!editing) add?.visibility = View.INVISIBLE }?.start()
            pill?.visibility = View.VISIBLE
            pill?.isClickable = true
            pill?.animate()?.alpha(1f)?.setStartDelay(60)?.setDuration(220)?.start()
        }
    }

    /** Round glass button next to the search pill: pencil = edit widgets, tick = done. */
    private fun editBubble(): FrostPill {
        val b = FrostPill(activity, night, dp(26f)).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            isClickable = true
            contentDescription = "Edit widgets"
            setOnClickListener { setEditing(!editing) }
        }
        pressable(b)
        val pencil = Glyph(activity, Glyph.EDIT, secondary)
        val tick = Glyph(activity, Glyph.CHECK, blue).apply { visibility = View.GONE }
        b.addView(pencil, LinearLayout.LayoutParams(dpi(22f), dpi(22f)))
        b.addView(tick, LinearLayout.LayoutParams(dpi(24f), dpi(24f)))
        bubbleEditGlyph = pencil
        bubbleDoneGlyph = tick
        bubbleView = b
        return b
    }

    /** Takes the place of the search pill in edit mode. */
    private fun addWidgetPill(): FrostPill {
        val p = FrostPill(activity, night, dp(26f)).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            isClickable = true
            visibility = View.INVISIBLE
            setOnClickListener { showAddSheet() }
        }
        pressable(p)
        p.addView(Glyph(activity, Glyph.PLUS, blue), LinearLayout.LayoutParams(dpi(20f), dpi(20f)))
        p.addView(
            label("Add widget", 16f, blue, true),
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginStart = dpi(10f) }
        )
        addPill = p
        return p
    }

    // ---- remove

    private fun removeWidget(h: EditHolder) {
        val flow = flowView ?: return
        if (dragHolder != null || sdSpec != null) return
        if (!widgetViews.contains(h)) return
        h.isEnabled = false
        h.animate().alpha(0f).scaleX(0.8f).scaleY(0.8f).setDuration(200).withEndAction {
            h.wiggle?.cancel()
            // the cards after it slide into the gap (and the one beside it moves over)
            flow.reflow(null) { flow.removeItem(h) }
            widgetViews.remove(h)
            items.remove(h)
            val order = layoutOrder()
            if (h.id.startsWith("aw:")) {
                h.id.substring(3).toIntOrNull()?.let { n -> try { awHost?.deleteAppWidgetId(n) } catch (_: Throwable) {} }
                order.remove(h.id)
                saveLayout(order, layoutOff())
            } else {
                saveLayout(order, layoutOff().apply { add(h.id) })
            }
        }.start()
        try { view.performHapticFeedback(android.view.HapticFeedbackConstants.CONTEXT_CLICK) } catch (_: Throwable) {}
    }

    // ---- the flow grid

    /** Drop marker: shows where a widget dragged out of the sheet will land. */
    private inner class Slot(val cols: Int, private val heightPx: Int) : View(activity) {
        init {
            background = GradientDrawable().apply {
                cornerRadius = dp(24f)
                setColor(Color.argb(if (night) 46 else 34, 10, 132, 255))
                setStroke(dpi(2f), Color.argb(150, 10, 132, 255), dp(8f), dp(6f))
            }
        }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), heightPx)
        }
    }

    /**
     * Places its children left to right in a 4-cell-wide grid and starts a new row when the next one does not fit,
     * so two half-width widgets sit side by side. The order is [order] (not the child order), so cards can be
     * reordered while one is being dragged; [reflow] animates everything that moves.
     */
    private inner class FlowLayout : ViewGroup(activity) {
        val order = ArrayList<View>()
        private val gap = dpi(12f)
        private val pos = HashMap<View, IntArray>()
        private var pending: HashMap<View, FloatArray>? = null

        private fun colsOf(v: View): Int = when (v) {
            is EditHolder -> v.cols
            is Slot -> v.cols
            else -> 4
        }.coerceIn(1, 4)

        fun addItem(v: View, at: Int = order.size) {
            order.add(at.coerceIn(0, order.size), v)
            addView(v, ViewGroup.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }

        fun removeItem(v: View) {
            order.remove(v)
            pos.remove(v)
            removeView(v)
        }

        fun clearItems() {
            order.clear()
            pos.clear()
            pending = null
            removeAllViews()
        }

        fun moveItem(v: View, at: Int) {
            order.remove(v)
            order.add(at.coerceIn(0, order.size), v)
        }

        /** Runs [change] (add, remove or move cards) and slides every other card from where it was to where it now is. */
        fun reflow(skip: View?, change: () -> Unit) {
            val before = HashMap<View, FloatArray>()
            for (c in order) if (c !== skip && c.parent === this) before[c] = floatArrayOf(c.left + c.translationX, c.top + c.translationY)
            change()
            pending = before
            requestLayout()
        }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val w = MeasureSpec.getSize(widthMeasureSpec)
            val unit = (w + gap) / 4f
            var used = 0
            var y = 0
            var rowH = 0
            pos.clear()
            for (c in order) {
                if (c.visibility == View.GONE) continue
                val cols = colsOf(c)
                if (used + cols > 4) {
                    y += rowH + gap
                    rowH = 0
                    used = 0
                }
                val cw = (cols * unit - gap).toInt()
                c.measure(MeasureSpec.makeMeasureSpec(cw, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
                pos[c] = intArrayOf((used * unit).toInt(), y)
                rowH = Math.max(rowH, c.measuredHeight)
                used += cols
            }
            setMeasuredDimension(w, y + rowH)
        }

        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            for (c in order) {
                val p = pos[c] ?: continue
                c.layout(p[0], p[1], p[0] + c.measuredWidth, p[1] + c.measuredHeight)
            }
            pending?.let { m ->
                pending = null
                for ((c, o) in m) {
                    if (c.parent !== this) continue
                    val dx = o[0] - c.left
                    val dy = o[1] - c.top
                    if (Math.abs(dx) < 1f && Math.abs(dy) < 1f) continue
                    c.animate().cancel()
                    c.translationX = dx
                    c.translationY = dy
                    c.animate().translationX(0f).translationY(0f).setDuration(240).setInterpolator(ease).start()
                }
            }
            // the card under the finger keeps following it after the grid moved
            dragHolder?.let { h -> if (!dropping) dragTranslate(h) }
        }
    }

    /**
     * Which slot (0 = first) a card dropped with its centre at ([cx], [cy]) (flow coordinates) lands in:
     * next to the nearest other card, before it when above it or left of its middle, after it otherwise.
     */
    private fun slotAt(cx: Float, cy: Float, exclude: View?): Int {
        val flow = flowView ?: return 0
        val others = flow.order.filter { it !== exclude }
        if (others.isEmpty()) return 0
        var best: View? = null
        var bestDist = Float.MAX_VALUE
        var bestCenter = Float.MAX_VALUE
        for (o in others) {
            val dx = Math.max(Math.max(o.left - cx, 0f), cx - o.right)
            val dy = Math.max(Math.max(o.top - cy, 0f), cy - o.bottom)
            val d = Math.hypot(dx.toDouble(), dy.toDouble()).toFloat()
            val c = Math.hypot((cx - (o.left + o.right) / 2f).toDouble(), (cy - (o.top + o.bottom) / 2f).toDouble()).toFloat()
            if (d < bestDist - 0.5f || (Math.abs(d - bestDist) <= 0.5f && c < bestCenter)) {
                best = o
                bestDist = d
                bestCenter = c
            }
        }
        val o = best ?: return others.size
        val i = others.indexOf(o)
        val before = when {
            cy < o.top -> true
            cy > o.bottom -> false
            else -> cx < (o.left + o.right) / 2f
        }
        return if (before) i else i + 1
    }

    // ---- drag to reorder (anywhere in the grid)

    private fun startDrag(h: EditHolder) {
        val sv = scrollView ?: return
        if (!editing || dragHolder != null || sdSpec != null || flowView == null) return
        if (!widgetViews.contains(h)) return
        dragHolder = h
        dropping = false
        h.dragging = true
        dragStartScroll = sv.scrollY
        dragStartLeft = h.left
        dragStartTop = h.top
        dragRawX = h.downRawX
        dragRawY = h.downRawY
        h.parent?.requestDisallowInterceptTouchEvent(true)
        h.translationZ = dp(10f)
        h.getChildAt(0)?.animate()?.scaleX(1f)?.scaleY(1f)?.setDuration(160)?.start()
        h.wiggle?.cancel()
        h.getChildAt(0)?.rotation = 0f
        try { h.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS) } catch (_: Throwable) {}
        h.post(dragTick)
    }

    private val dragTick = object : Runnable {
        override fun run() {
            val h = dragHolder ?: return
            if (dropping) return
            val sv = scrollView ?: return
            val loc = IntArray(2)
            sv.getLocationOnScreen(loc)
            val y = dragRawY - loc[1]
            val step = dpi(9f)
            if (y < topInsetPx + dpi(60f)) sv.scrollBy(0, -step)
            else if (y > sv.height - bottomInsetPx - dpi(150f)) sv.scrollBy(0, step)
            updateDrag()
            h.postDelayed(this, 16L)
        }
    }

    private fun dragMove(rawX: Float, rawY: Float) {
        dragRawX = rawX
        dragRawY = rawY
        updateDrag()
    }

    /** The dragged card follows the finger (also while the page scrolls or the grid reflows under it). */
    private fun dragTranslate(h: EditHolder) {
        val sv = scrollView ?: return
        h.translationX = dragStartLeft + (dragRawX - h.downRawX) - h.left
        h.translationY = dragStartTop + (dragRawY - h.downRawY) + (sv.scrollY - dragStartScroll) - h.top
    }

    private fun updateDrag() {
        val h = dragHolder ?: return
        val flow = flowView ?: return
        if (dropping) return
        dragTranslate(h)
        val cx = h.left + h.translationX + h.width / 2f
        val cy = h.top + h.translationY + h.height / 2f
        val to = slotAt(cx, cy, h)
        if (to != flow.order.indexOf(h)) {
            flow.reflow(h) { flow.moveItem(h, to) }
            try { h.performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK) } catch (_: Throwable) {}
        }
    }

    private fun dropDrag() {
        val h = dragHolder ?: return
        h.removeCallbacks(dragTick)
        dropping = true
        h.getChildAt(0)?.animate()?.scaleX(0.95f)?.scaleY(0.95f)?.setDuration(200)?.start()
        h.animate().translationX(0f).translationY(0f).setDuration(200).setInterpolator(ease).withEndAction { commitOrder(h) }.start()
    }

    private fun commitOrder(h: EditHolder) {
        val flow = flowView
        val list = flow?.order?.filterIsInstance<EditHolder>() ?: widgetViews.filterIsInstance<EditHolder>()
        dragHolder = null
        dropping = false
        h.dragging = false
        h.translationX = 0f
        h.translationY = 0f
        h.translationZ = 0f
        widgetViews.forEach { items.remove(it) }
        widgetViews.clear()
        widgetViews.addAll(list)
        items.addAll(minOf(1, items.size), widgetViews)
        val off = layoutOff()
        saveLayout(list.map { it.id } + layoutOrder().filter { it in off }, off)
        h.getChildAt(0)?.let { card ->
            card.rotation = 0f
            h.wiggle = ObjectAnimator.ofFloat(card, View.ROTATION, -0.6f, 0.6f).apply {
                duration = 130L + (Math.random() * 50).toLong()
                repeatCount = ValueAnimator.INFINITE
                repeatMode = ValueAnimator.REVERSE
                start()
            }
        }
    }

    // ---- drag from the add sheet onto the page

    /** A tile of the add sheet: a tap adds the widget at the end, hold and drag puts it where you let go. */
    private inner class DragTile(private val t: TileSpec) : LinearLayout(activity) {
        private var lastX = 0f
        private var lastY = 0f
        private var downX = 0f
        private var downY = 0f
        private var started = false
        private val slop = ViewConfiguration.get(activity).scaledTouchSlop
        private val hold = Runnable {
            if (startSheetDrag(t, lastX, lastY)) {
                started = true
                parent?.requestDisallowInterceptTouchEvent(true)
                releaseTap()
            }
        }

        /** Lets go of the tap (no squish left behind, no click on release) once the drag has taken over. */
        private fun releaseTap() {
            val c = MotionEvent.obtain(0L, 0L, MotionEvent.ACTION_CANCEL, 0f, 0f, 0)
            super.dispatchTouchEvent(c)
            c.recycle()
        }

        override fun dispatchTouchEvent(e: MotionEvent): Boolean {
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    started = false
                    downX = e.rawX; downY = e.rawY
                    lastX = e.rawX; lastY = e.rawY
                    postDelayed(hold, 280L)
                }
                MotionEvent.ACTION_MOVE -> {
                    lastX = e.rawX; lastY = e.rawY
                    if (started) {
                        moveSheetDrag(e.rawX, e.rawY)
                        return true
                    }
                    if (Math.abs(e.rawX - downX) > slop || Math.abs(e.rawY - downY) > slop) removeCallbacks(hold)
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    removeCallbacks(hold)
                    if (started) {
                        started = false
                        endSheetDrag(e.actionMasked == MotionEvent.ACTION_CANCEL)
                        return true
                    }
                }
            }
            return super.dispatchTouchEvent(e)
        }
    }

    private fun startSheetDrag(spec: TileSpec, rawX: Float, rawY: Float): Boolean {
        val root = rootView ?: return false
        val flow = flowView ?: return false
        if (sdSpec != null || dragHolder != null || sheetOverlay == null || pickerHost != null) return false // no page to drop on over home
        sdSpec = spec
        sdX = rawX
        sdY = rawY
        sdArmed = false
        // the sheet slides away so the whole page is free to drop onto
        sheetView?.let { s -> s.animate().translationY((s.height + dpi(40f)).toFloat()).setDuration(260).setInterpolator(ease).setUpdateListener { s.invalidate() }.start() }
        sheetOverlay?.let { ov ->
            ValueAnimator.ofFloat(120f, 0f).apply {
                duration = 220
                addUpdateListener { ov.setBackgroundColor(Color.argb((it.animatedValue as Float).toInt(), 0, 0, 0)) }
                start()
            }
        }
        // the widget under the finger
        val gw = widthOf(spec.cols)
        val gh = spec.heightPx
        sdGhostW = gw
        sdGhostH = gh
        val ghost = FrameLayout(activity).apply {
            background = GradientDrawable().apply {
                cornerRadius = dp(24f)
                setColor(if (night) Color.argb(230, 44, 48, 60) else Color.argb(240, 255, 255, 255))
                setStroke(dpi(2f), blue)
            }
            clipToOutline = true
            elevation = dp(14f)
            addView(spec.preview(), FrameLayout.LayoutParams(-1, -1))
        }
        root.addView(ghost, FrameLayout.LayoutParams(gw, gh))
        val sc = Math.min(1f, dp(240f) / gw)
        ghost.scaleX = sc
        ghost.scaleY = sc
        sdGhost = ghost
        // the gap on the page where it will land
        val slot = Slot(spec.cols, gh)
        sdSlot = slot
        val loc = IntArray(2)
        flow.getLocationOnScreen(loc)
        val idx = slotAt(rawX - loc[0], rawY - loc[1], null)
        flow.reflow(null) { flow.addItem(slot, idx) }
        slot.alpha = 0f
        slot.animate().alpha(1f).setDuration(180).start()
        placeGhost()
        try { view.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS) } catch (_: Throwable) {}
        root.post(sdTick)
        return true
    }

    private fun placeGhost() {
        val g = sdGhost ?: return
        val root = rootView ?: return
        val rl = IntArray(2)
        root.getLocationOnScreen(rl)
        g.translationX = sdX - rl[0] - sdGhostW / 2f
        g.translationY = sdY - rl[1] - sdGhostH / 2f
    }

    private fun moveSheetDrag(rawX: Float, rawY: Float) {
        if (sdSpec == null) return
        sdX = rawX
        sdY = rawY
        placeGhost()
        updateSlot()
    }

    private fun updateSlot() {
        val flow = flowView ?: return
        val slot = sdSlot ?: return
        val loc = IntArray(2)
        flow.getLocationOnScreen(loc)
        val idx = slotAt(sdX - loc[0], sdY - loc[1], slot)
        if (idx != flow.order.indexOf(slot)) {
            flow.reflow(null) { flow.moveItem(slot, idx) }
            try { view.performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK) } catch (_: Throwable) {}
        }
    }

    /** Page scrolls while the finger is near its top or bottom edge; the lower edge only once the finger has left the sheet's area. */
    private val sdTick = object : Runnable {
        override fun run() {
            if (sdSpec == null) return
            val sv = scrollView ?: return
            val loc = IntArray(2)
            sv.getLocationOnScreen(loc)
            val y = sdY - loc[1]
            val lowZone = sv.height - bottomInsetPx - dpi(150f)
            if (y < lowZone) sdArmed = true
            val step = dpi(9f)
            if (y < topInsetPx + dpi(60f)) sv.scrollBy(0, -step)
            else if (sdArmed && y > lowZone) sv.scrollBy(0, step)
            updateSlot()
            rootView?.postDelayed(this, 16L)
        }
    }

    private fun endSheetDrag(cancel: Boolean) {
        val spec = sdSpec ?: return
        if (!cancel) updateSlot()
        val flow = flowView
        val root = rootView
        val slot = sdSlot
        val ghost = sdGhost
        val ov = sheetOverlay
        val idx = if (flow != null && slot != null) flow.order.indexOf(slot).coerceAtLeast(0) else -1
        sdSpec = null
        sdSlot = null
        sdGhost = null
        root?.removeCallbacks(sdTick)
        ghost?.animate()?.alpha(0f)?.scaleX(0.6f)?.scaleY(0.6f)?.setDuration(160)?.withEndAction { root?.removeView(ghost) }?.start()
        // the sheet is done either way
        sheetOverlay = null
        sheetView = null
        if (ov != null) ov.post { root?.removeView(ov) }
        if (cancel || idx < 0) {
            if (flow != null && slot != null) flow.reflow(null) { flow.removeItem(slot) }
        } else {
            if (flow != null && slot != null) flow.removeItem(slot)
            spec.onDrop(idx)
        }
    }

    // ---- add (bottom sheet)

    /** Small drawn preview of a widget for the picker, so people see what they are adding. */
    private fun widgetPreview(w: Widget): View {
        val box = FrameLayout(activity).apply {
            background = GradientDrawable().apply { cornerRadius = dp(16f); setColor(Color.argb(if (night) 46 else 34, Color.red(w.color), Color.green(w.color), Color.blue(w.color))) }
        }
        val inner = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dpi(14f), 0, dpi(14f), 0) }
        fun light(text: String, sp: Float) = label(text, sp, primary).apply { typeface = Typeface.create("sans-serif-light", Typeface.NORMAL) }
        fun bar(frac: Float, color: Int): View {
            val r = LinearLayout(activity).apply { background = GradientDrawable().apply { cornerRadius = dp(3f); setColor(track) } }
            r.addView(View(activity).apply { background = GradientDrawable().apply { cornerRadius = dp(3f); setColor(color) } }, LinearLayout.LayoutParams(0, -1, frac))
            r.addView(View(activity), LinearLayout.LayoutParams(0, -1, 1f - frac))
            return r
        }
        fun dot(size: Float, color: Int, ring: Boolean = false, round: Boolean = true) = View(activity).apply {
            background = GradientDrawable().apply {
                if (round) shape = GradientDrawable.OVAL else cornerRadius = dp(5f)
                if (ring) { setColor(Color.TRANSPARENT); setStroke(dpi(4f), color) } else setColor(color)
            }
            layoutParams = LinearLayout.LayoutParams(dpi(size), dpi(size)).apply { marginEnd = dpi(6f) }
        }
        val faint = Color.argb(if (night) 70 else 60, 128, 132, 145)
        fun rowOf(vararg v: View) = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; v.forEach { addView(it) } }
        when (w.id) {
            "toggles" -> {
                inner.addView(rowOf(dot(18f, blue), dot(18f, faint), dot(18f, faint), dot(18f, faint)))
                inner.addView(rowOf(dot(18f, faint), dot(18f, faint), dot(18f, faint), dot(18f, faint)), lp().apply { topMargin = dpi(6f) })
            }
            "today" -> { inner.addView(light("9", 34f)); inner.addView(bar(0.95f, Color.rgb(255, 69, 58)), LinearLayout.LayoutParams(-1, dpi(6f))) }
            "recent" -> inner.addView(rowOf(dot(26f, Color.rgb(255, 149, 0), false, false), dot(26f, faint, false, false), dot(26f, faint, false, false), dot(26f, faint, false, false)))
            "water" -> { inner.addView(light("3 / 8", 26f)); inner.addView(bar(0.4f, w.color), LinearLayout.LayoutParams(-1, dpi(6f)).apply { topMargin = dpi(4f) }) }
            "battery" -> { inner.addView(light("82%", 26f)); inner.addView(bar(0.82f, w.color), LinearLayout.LayoutParams(-1, dpi(6f)).apply { topMargin = dpi(4f) }) }
            "storage" -> inner.addView(rowOf(dot(38f, Color.rgb(10, 110, 230), true), dot(38f, Color.rgb(255, 149, 0), true)))
            "clock" -> inner.addView(light("7:42", 34f))
            "oemclock", "oemclockc" -> {
                if (w.id == "oemclockc") inner.gravity = Gravity.CENTER
                inner.addView(label("Tue, Sep 17", 11f, secondary, true))
                inner.addView(rowOf(
                    label("09", 40f, primary, true).apply { typeface = Typeface.create("sans-serif-medium", Typeface.BOLD); includeFontPadding = false },
                    label(":", 40f, Color.argb(179, Color.red(primary), Color.green(primary), Color.blue(primary)), true).apply { includeFontPadding = false },
                    label("30", 40f, Color.argb(179, Color.red(primary), Color.green(primary), Color.blue(primary)), true).apply { typeface = Typeface.create("sans-serif-medium", Typeface.BOLD); includeFontPadding = false }
                ))
            }
            "nowplaying" -> {
                val row = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
                row.addView(View(activity).apply {
                    background = GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(Color.rgb(255, 90, 140), Color.rgb(120, 70, 255))).apply { cornerRadius = dp(10f) }
                }, LinearLayout.LayoutParams(dpi(44f), dpi(44f)))
                val col = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL; setPadding(dpi(10f), 0, 0, 0) }
                col.addView(label("THUNDER OS", 8f, secondary, true).apply { letterSpacing = 0.2f })
                col.addView(label("Midnight Drive", 13f, primary, true))
                col.addView(label("Thunder Waves", 11f, secondary))
                col.addView(bar(0.4f, Color.rgb(255, 150, 90)), LinearLayout.LayoutParams(-1, dpi(3f)).apply { topMargin = dpi(6f) })
                row.addView(col, LinearLayout.LayoutParams(0, -2, 1f))
                inner.addView(row)
            }
            "glassclock" -> {
                inner.gravity = Gravity.CENTER
                inner.addView(label("Tue, Sep 17", 10f, Color.WHITE, true).apply { setShadowLayer(dp(3f), 0f, dp(1f), Color.argb(90, 0, 0, 0)) })
                inner.addView(label("09:41", 38f, Color.argb(235, 255, 255, 255), true).apply {
                    typeface = Typeface.create(Typeface.create("sans-serif", Typeface.NORMAL), 800, false)
                    includeFontPadding = false
                    setShadowLayer(dp(5f), 0f, dp(2f), Color.argb(80, 0, 0, 0))
                })
            }
            "month" -> {
                for (r in 0 until 3) inner.addView(rowOf(*Array(7) { dot(6f, if (r == 1 && it == 3) blue else faint) }), lp().apply { topMargin = dpi(if (r == 0) 0f else 5f) })
            }
            "volume" -> {
                inner.addView(bar(0.7f, blue), LinearLayout.LayoutParams(-1, dpi(10f)))
                inner.addView(bar(0.3f, blue), LinearLayout.LayoutParams(-1, dpi(10f)).apply { topMargin = dpi(8f) })
            }
            "stopwatch" -> inner.addView(light("00:12.4", 24f))
            "jf17" -> inner.addView(JetView(activity), LinearLayout.LayoutParams(-1, -1))
            "network" -> { inner.addView(light("↓ 2.4 MB/s", 20f)); inner.addView(light("↑ 310 KB/s", 14f)) }
            "worldclock" -> inner.addView(light("5:42 PM", 24f))
            "focus" -> inner.addView(light("25:00", 30f))
            "hijri" -> inner.addView(light("17", 32f))
        }
        box.addView(inner, FrameLayout.LayoutParams(-1, -1))
        return box
    }

    /** [cols] x [heightPx] is the size the widget will take on the page; [onDrop] gets the slot (0 = first) it was dropped into. */
    private class TileSpec(
        val title: String,
        val desc: String,
        val preview: () -> View,
        val cols: Int,
        val heightPx: Int,
        val onDrop: (Int) -> Unit,
        val onClick: () -> Unit
    )

    private fun showAddSheet() {
        val root = pickerHost ?: rootView ?: return
        val overHome = pickerHost != null
        if (sheetOverlay != null) return
        val ov = FrameLayout(activity).apply {
            isClickable = true
            setOnClickListener { closeAddSheet() }
        }
        val r = dp(32f)
        // glass like the search pill: the page behind it, blurred; it runs 40dp past the screen so only the top corners show
        val sheet = FrostPill(activity, night, r, true).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dpi(18f), dpi(10f), dpi(18f), bottomInsetPx + dpi(16f) + dpi(40f))
            isClickable = true
            if (!overHome) { scroller = scrollView; content = pageCol } // over home there is no page behind: the window blur is the glass
        }
        sheet.addView(
            View(activity).apply {
                background = GradientDrawable().apply { cornerRadius = dp(2f); setColor(Color.argb(if (night) 110 else 90, 128, 132, 145)) }
            },
            LinearLayout.LayoutParams(dpi(36f), dpi(4f)).apply { gravity = Gravity.CENTER_HORIZONTAL }
        )
        sheet.addView(label("Add widget", 22f, primary, true), lp().apply { topMargin = dpi(16f); marginStart = dpi(4f) })
        sheet.addView(label(if (overHome) "Tap a widget to put it on your home screen" else "Tap to add, or hold a widget and drag it onto your page", 13.5f, secondary), lp().apply { topMargin = dpi(2f); marginStart = dpi(4f); bottomMargin = dpi(12f) })

        val tileBg = if (night) Color.argb(46, 255, 255, 255) else Color.argb(150, 255, 255, 255)
        val grid = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        val sv = ScrollView(activity).apply {
            isVerticalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            addView(grid, ViewGroup.LayoutParams(-1, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        val maxH = (activity.resources.displayMetrics.heightPixels * 0.52f).toInt()

        fun tile(t: TileSpec): View {
            val tile = DragTile(t).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dpi(10f), dpi(10f), dpi(10f), dpi(12f))
                background = GradientDrawable().apply {
                    cornerRadius = dp(24f)
                    setColor(tileBg)
                    setStroke(1, Color.argb(if (night) 26 else 40, 128, 132, 145))
                }
                isClickable = true
                setOnClickListener { t.onClick() }
            }
            pressable(tile)
            val pv = FrameLayout(activity)
            pv.addView(t.preview(), FrameLayout.LayoutParams(-1, -1))
            pv.addView(
                label("+", 20f, Color.WHITE, true).apply {
                    gravity = Gravity.CENTER
                    includeFontPadding = false
                    background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(blue) }
                },
                FrameLayout.LayoutParams(dpi(26f), dpi(26f), Gravity.TOP or Gravity.END).apply { topMargin = dpi(6f); marginEnd = dpi(6f) }
            )
            tile.addView(pv, LinearLayout.LayoutParams(-1, dpi(84f)))
            tile.addView(label(t.title, 15.5f, primary, true).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END }, lp().apply { topMargin = dpi(10f); marginStart = dpi(4f) })
            tile.addView(
                label(t.desc, 12.5f, secondary).apply { minLines = 2; maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END },
                lp().apply { topMargin = dpi(2f); marginStart = dpi(4f) }
            )
            return tile
        }

        var gen = 0
        fun message(text: String) {
            grid.removeAllViews()
            grid.addView(label(text, 15f, secondary).apply { gravity = Gravity.CENTER }, LinearLayout.LayoutParams(-1, dpi(96f)))
        }

        /** Tiles go in two columns; [batched] adds a few rows per frame so a long list never freezes the page. */
        fun fill(tiles: List<TileSpec>, empty: String, batched: Boolean) {
            val mine = ++gen
            if (tiles.isEmpty()) { message(empty); return }
            grid.removeAllViews()
            val rows = tiles.chunked(2)
            fun addRow(pair: List<TileSpec>) {
                val line = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }
                for ((idx, t) in pair.withIndex()) {
                    line.addView(tile(t), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { if (idx == 0) marginEnd = dpi(6f) else marginStart = dpi(6f) })
                }
                if (pair.size == 1) line.addView(View(activity), LinearLayout.LayoutParams(0, 1, 1f).apply { marginStart = dpi(6f) })
                grid.addView(line, lp().apply { bottomMargin = dpi(12f) })
            }
            if (!batched) { rows.forEach { addRow(it) }; return }
            var next = 0
            val step = object : Runnable {
                override fun run() {
                    if (mine != gen || sheetOverlay == null) return
                    var n = 0
                    while (n < 2 && next < rows.size) { addRow(rows[next++]); n++ }
                    if (next < rows.size) grid.postOnAnimation(this)
                }
            }
            step.run()
        }

        fun pageTiles(): List<TileSpec> {
            val off = layoutOff()
            // over home every Thunder widget can be put on the home screen (again, any number of times); on the page only the ones switched off
            val ids = if (overHome) catalog.map { it.id } else layoutOrder().filter { it in off }
            return ids.map { id ->
                val w = catalog.first { it.id == id }
                TileSpec(
                    w.title,
                    if (id == "recent" && recentPkgs.isEmpty()) "Shows after you open an app from home" else w.desc,
                    { widgetPreview(w) },
                    4,
                    dpi(112f),
                    { at -> addWidgetFromSheet(id, at) },
                    { addWidgetFromSheet(id) }
                )
            }
        }

        fun androidTiles(list: List<AwEntry>): List<TileSpec> = list.map { e ->
            val cells = awCells(e.info)
            TileSpec(e.title, e.app + "  ·  " + cells.first + "×" + cells.second, {
                val img = ImageView(activity).apply {
                    scaleType = ImageView.ScaleType.FIT_CENTER
                    setPadding(dpi(8f), dpi(8f), dpi(8f), dpi(8f))
                }
                // the preview is decoded on a worker thread; the tile shows up at once
                val cached = awPreviews[e.info.provider.flattenToString()]
                if (cached != null) img.setImageDrawable(cached.constantState?.newDrawable() ?: cached)
                else bg {
                    val d = previewOf(e)
                    ui.post { if (d != null) img.setImageDrawable(d.constantState?.newDrawable() ?: d) }
                }
                FrameLayout(activity).apply {
                    background = GradientDrawable().apply { cornerRadius = dp(16f); setColor(Color.argb(if (night) 40 else 30, 128, 132, 145)) }
                    addView(img, FrameLayout.LayoutParams(-1, -1))
                }
            }, cells.first, heightOf(cells.second), { at -> addAndroidWidget(e.info, at) }, { addAndroidWidget(e.info) })
        }

        var tab = 0
        val chips = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }
        val chipViews = ArrayList<TextView>()
        fun show(t: Int) {
            tab = t
            chipViews.forEachIndexed { i, c ->
                val sel = i == t
                c.setTextColor(if (sel) Color.WHITE else primary)
                c.background = GradientDrawable().apply { cornerRadius = dp(18f); setColor(if (sel) blue else tileBg) }
            }
            gen++
            if (t == 0) fill(pageTiles(), "Every widget is already on your page.", false)
            else {
                val ready = awEntries
                if (ready != null) fill(androidTiles(ready), "No Android widgets found.", true)
                else {
                    message("Loading widgets…")
                    loadAndroidWidgets { if (tab == 1 && sheetOverlay === ov) fill(androidTiles(awEntries ?: emptyList()), "No Android widgets found.", true) }
                }
            }
            val pages = pageTiles().size
            val lpv = sv.layoutParams as LinearLayout.LayoutParams
            lpv.height = if (t == 1 || pages > 4) maxH else ViewGroup.LayoutParams.WRAP_CONTENT
            sv.layoutParams = lpv
            sv.scrollTo(0, 0)
        }
        for ((i, name) in listOf("Thunder widgets", "Android widgets").withIndex()) {
            val c = label(name, 14f, primary, true).apply {
                gravity = Gravity.CENTER
                isClickable = true
                setOnClickListener { if (tab != i) show(i) }
            }
            chipViews += c
            chips.addView(c, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dpi(36f)).apply { marginEnd = dpi(8f) }.also { c.setPadding(dpi(16f), 0, dpi(16f), 0) })
        }
        sheet.addView(chips, lp().apply { bottomMargin = dpi(14f) })
        sheet.addView(sv, LinearLayout.LayoutParams(-1, ViewGroup.LayoutParams.WRAP_CONTENT))
        show(0)

        ov.addView(sheet, FrameLayout.LayoutParams(-1, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM).apply { bottomMargin = -dpi(40f) })
        root.addView(ov, FrameLayout.LayoutParams(-1, -1))
        sheetOverlay = ov
        sheetView = sheet
        sheet.translationY = dp(700f)
        sheet.animate().translationY(0f).setDuration(380).setInterpolator(ease).setUpdateListener { sheet.invalidate() }.start()
        ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 260
            addUpdateListener { ov.setBackgroundColor(Color.argb((it.animatedFraction * 120f).toInt(), 0, 0, 0)) }
            start()
        }
    }

    private fun closeAddSheet() {
        val ov = sheetOverlay ?: return
        val sheet = sheetView
        sheetOverlay = null
        sheetView = null
        ov.isClickable = false
        if (sheet != null) sheet.animate().translationY((sheet.height + dpi(40f)).toFloat()).setDuration(240).setInterpolator(ease).setUpdateListener { sheet.invalidate() }.start()
        ov.animate().alpha(0f).setDuration(260).withEndAction { if (pickerHost != null) endPicker() else rootView?.removeView(ov) }.start()
    }

    // ---- Android widgets

    private fun appLabel(pkg: String): String = try {
        activity.packageManager.getApplicationLabel(activity.packageManager.getApplicationInfo(pkg, 0)).toString()
    } catch (_: Throwable) {
        pkg
    }

    private class AwEntry(val info: AppWidgetProviderInfo, val title: String, val app: String, val cols: Int, val rows: Int)

    private val pool: java.util.concurrent.ExecutorService by lazy { java.util.concurrent.Executors.newFixedThreadPool(4) }
    private val ui = android.os.Handler(android.os.Looper.getMainLooper())

    /** Runs [r] on one of the worker threads (quietly nothing once the page has been released). */
    private fun bg(r: () -> Unit) {
        try { pool.execute { try { r() } catch (_: Throwable) {} } } catch (_: Throwable) {}
    }
    @Volatile
    private var awEntries: List<AwEntry>? = null
    private var awLoading = false
    private val awWaiters = ArrayList<() -> Unit>()
    private val awPreviews = java.util.concurrent.ConcurrentHashMap<String, android.graphics.drawable.Drawable>()

    /** Lists the installed Android widgets on a worker thread (and warms their previews on four more), then calls [done] on the main thread. */
    private fun loadAndroidWidgets(done: (() -> Unit)?) {
        if (awEntries != null) { done?.invoke(); return }
        if (done != null) awWaiters += done
        if (awLoading) return
        awLoading = true
        bg {
            val list = try {
                androidProviders().map { info ->
                    val pkg = info.provider.packageName
                    val cols = ((info.minWidth / density + 30f) / 70f).toInt().coerceAtLeast(1)
                    val rows = ((info.minHeight / density + 30f) / 70f).toInt().coerceAtLeast(1)
                    val title = try { info.loadLabel(activity.packageManager) ?: pkg } catch (_: Throwable) { pkg }
                    AwEntry(info, title, appLabel(pkg), cols, rows)
                }
            } catch (_: Throwable) {
                emptyList()
            }
            list.forEach { e -> bg { previewOf(e) } }
            ui.post {
                awEntries = list
                awLoading = false
                val w = awWaiters.toList()
                awWaiters.clear()
                w.forEach { it() }
            }
        }
    }

    private fun previewOf(e: AwEntry): android.graphics.drawable.Drawable? {
        val key = e.info.provider.flattenToString()
        awPreviews[key]?.let { return it }
        val d = try { e.info.loadPreviewImage(activity, 0) ?: e.info.loadIcon(activity, 0) } catch (_: Throwable) { null }
        if (d != null) awPreviews[key] = d
        return d
    }

    private fun androidProviders(): List<AppWidgetProviderInfo> = try {
        AppWidgetManager.getInstance(activity).installedProviders
            .filter { it.provider.packageName != activity.packageName && (it.widgetCategory and AppWidgetProviderInfo.WIDGET_CATEGORY_HOME_SCREEN) != 0 }
            .sortedBy { appLabel(it.provider.packageName).lowercase(Locale.getDefault()) }
    } catch (_: Throwable) {
        emptyList()
    }

    /**
     * Frame around an Android widget. A list inside the widget (messages, tasks...) scrolls under the finger instead of the page:
     * the page lets go while the list under the finger can still move that way, and takes over again at its end or on a sideways swipe.
     */
    private inner class WidgetBox : FrameLayout(activity) {
        private var target: View? = null
        private var downX = 0f
        private var downY = 0f
        private var lastY = 0f
        private val slop = ViewConfiguration.get(activity).scaledTouchSlop

        private fun scrollableAt(v: View, x: Int, y: Int): View? {
            if (v.visibility != View.VISIBLE) return null
            val loc = IntArray(2)
            v.getLocationOnScreen(loc)
            if (x < loc[0] || x > loc[0] + v.width || y < loc[1] || y > loc[1] + v.height) return null
            if (v is ViewGroup) for (i in v.childCount - 1 downTo 0) scrollableAt(v.getChildAt(i), x, y)?.let { return it }
            return if (v.canScrollVertically(1) || v.canScrollVertically(-1)) v else null
        }

        override fun dispatchTouchEvent(e: MotionEvent): Boolean {
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.x; downY = e.y; lastY = e.y
                    target = scrollableAt(this, e.rawX.toInt(), e.rawY.toInt())
                    if (target != null) parent?.requestDisallowInterceptTouchEvent(true)
                }
                MotionEvent.ACTION_MOVE -> target?.let { t ->
                    val dy = e.y - lastY
                    lastY = e.y
                    val sideways = Math.abs(e.x - downX) > Math.abs(e.y - downY) && Math.abs(e.x - downX) > slop
                    val canMove = when {
                        dy > 0f -> t.canScrollVertically(-1)
                        dy < 0f -> t.canScrollVertically(1)
                        else -> true
                    }
                    parent?.requestDisallowInterceptTouchEvent(canMove && !sideways)
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> target = null
            }
            return super.dispatchTouchEvent(e)
        }
    }

    // ---- grid sizes: the page is 4 cells wide with 12dp gaps; a widget takes its own cells

    private fun pageW(): Int = (flowView?.width ?: 0).takeIf { it > 0 } ?: (activity.resources.displayMetrics.widthPixels - dpi(32f))
    private fun unitPx(): Float = (pageW() + dpi(12f)) / 4f
    private fun widthOf(cols: Int): Int = (cols * unitPx() - dpi(12f)).toInt()
    private fun heightOf(rows: Int): Int = (unitPx() * 0.94f * rows).toInt().coerceAtMost(dpi(380f))

    /** Cells (columns, rows) the widget takes on the page: its default size, else its minimum. */
    private fun awCells(info: AppWidgetProviderInfo): Pair<Int, Int> {
        val cols = (if (Build.VERSION.SDK_INT >= 31 && info.targetCellWidth > 0) info.targetCellWidth else ((info.minWidth / density + 30f) / 70f).toInt()).coerceIn(1, 4)
        val rows = (if (Build.VERSION.SDK_INT >= 31 && info.targetCellHeight > 0) info.targetCellHeight else ((info.minHeight / density + 30f) / 70f).toInt()).coerceIn(1, 5)
        return Pair(cols, rows)
    }

    /** A placed Android widget as a page card: the widget's own view, sized in grid cells (the card's tag is its column count). */
    private fun androidWidgetCard(id: Int): View? {
        val host = awHost ?: return null
        val info = try { AppWidgetManager.getInstance(activity).getAppWidgetInfo(id) } catch (_: Throwable) { null } ?: return null
        val hv = try { host.createView(activity, id, info) } catch (_: Throwable) { return null }
        val cells = awCells(info)
        val wPx = widthOf(cells.first)
        val hPx = heightOf(cells.second)
        val box = WidgetBox().apply {
            // no frame behind it: the widget draws its own background, exactly as on the home screen
            clipToOutline = true
            outlineProvider = object : android.view.ViewOutlineProvider() {
                override fun getOutline(v: View, outline: android.graphics.Outline) = outline.setRoundRect(0, 0, v.width, v.height, dp(24f))
            }
        }
        box.addView(hv, FrameLayout.LayoutParams(-1, -1))
        try {
            val wDp = (wPx / density).toInt()
            val hDp = (hPx / density).toInt()
            hv.updateAppWidgetSize(Bundle(), wDp, hDp, wDp, hDp)
        } catch (_: Throwable) {
        }
        return FrameLayout(activity).apply {
            tag = cells.first
            addView(box, FrameLayout.LayoutParams(-1, hPx))
        }
    }

    /** Binds a new widget id to [info], puts it at the end of the page and opens its setup screen if it needs one. */
    private fun addAndroidWidget(info: AppWidgetProviderInfo, at: Int = -1) {
        if (pickerHost != null) {
            // over home: the LAUNCHER places and hosts the widget (current home page, else the page with room, else a new page)
            if (sheetOverlay == null) return // a second tap while the sheet is already closing
            val send = pickerAdd
            if (send != null && send(info.provider, info.profile)) {
                closeAddSheet()
                return
            }
            // the launcher could not be reached: keep the widget on the smart page instead of losing the tap
        }
        val host = awHost ?: return
        val id = try { host.allocateAppWidgetId() } catch (_: Throwable) { return }
        val bound = try { AppWidgetManager.getInstance(activity).bindAppWidgetIdIfAllowed(id, info.provider) } catch (_: Throwable) { false }
        placeInOrder("aw:$id", at)
        closeAddSheet()
        if (!bound) {
            // no BIND_APPWIDGET: the system asks the person once; the widget shows up the next time the page opens
            launch(Intent(AppWidgetManager.ACTION_APPWIDGET_BIND)
                .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id)
                .putExtra(AppWidgetManager.EXTRA_APPWIDGET_PROVIDER, info.provider))
            return
        }
        populate(false, "aw:$id")
        if (at < 0) scrollView?.let { sv -> sv.postDelayed({ sv.smoothScrollTo(0, pageCol?.height ?: 0) }, 120L) }
        val needsSetup = info.configure != null && (info.widgetFeatures and AppWidgetProviderInfo.WIDGET_FEATURE_CONFIGURATION_OPTIONAL) == 0
        if (needsSetup) {
            launch(Intent(AppWidgetManager.ACTION_APPWIDGET_CONFIGURE).setComponent(info.configure).putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id))
        }
    }

    private fun addWidgetFromSheet(id: String, at: Int = -1) {
        if (pickerHost != null) {
            if (sheetOverlay == null) return
            // over home: the widget goes onto the home screen as a real Android widget (see HomeWidgetProvider): a live clock, or a
            // picture of the card that is redrawn now and then
            val send = pickerAddThunder
            val span = HomeWidgetSpecs.spanOf(id)
            if (send != null && send(id, span.first, span.second)) {
                closeAddSheet()
                return
            }
            // the launcher could not be reached: keep it on the Smart page instead of losing the tap
            try { android.widget.Toast.makeText(activity, "Added to the Smart page", android.widget.Toast.LENGTH_SHORT).show() } catch (_: Throwable) { }
        }
        placeInOrder(id, at)
        closeAddSheet()
        populate(false, id)
        if (at < 0) scrollView?.let { sv -> sv.postDelayed({ sv.smoothScrollTo(0, pageCol?.height ?: 0) }, 120L) }
    }

    /**
     * Home widgets: draws the card [id] off-screen at [widthPx] and hands the picture over once the count-ups and bars have
     * reached their end values. Only for an instance made with snap = true. [done] gets null if the card could not be built.
     */
    fun snapshotCard(id: String, widthPx: Int, done: (android.graphics.Bitmap?) -> Unit) {
        val v = try { buildWidget(id) } catch (t: Throwable) { GlassLog.e("home widget: building $id failed", t); null }
        if (v == null) { done(null); return }
        starters.forEach { try { it(0L) } catch (_: Throwable) { } }
        ui.postDelayed({
            try {
                v.measure(
                    View.MeasureSpec.makeMeasureSpec(widthPx, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
                )
                val h = v.measuredHeight.coerceAtLeast(1)
                v.layout(0, 0, widthPx, h)
                val bmp = android.graphics.Bitmap.createBitmap(widthPx, h, android.graphics.Bitmap.Config.ARGB_8888)
                v.draw(Canvas(bmp))
                done(bmp)
            } catch (t: Throwable) {
                GlassLog.e("home widget: drawing $id failed", t)
                done(null)
            }
        }, 1100L)
    }

    /** Home widgets, live: the real card [id], with its animations started. For an instance made with snap = true. */
    fun liveCard(id: String): View? {
        val v = try { buildWidget(id) } catch (t: Throwable) { GlassLog.e("home widget: building $id failed", t); null } ?: return null
        starters.forEachIndexed { i, st -> try { st(120L + i * 60L) } catch (_: Throwable) { } }
        toggles.forEach { try { it.refresh() } catch (_: Throwable) { } }
        return v
    }

    /** Puts [id] on the page: at the end ([at] < 0) or in front of the card now in slot [at]. */
    private fun placeInOrder(id: String, at: Int) {
        val order = layoutOrder()
        order.remove(id)
        val holders = widgetViews.filterIsInstance<EditHolder>().filter { it.id != id }
        val pos = if (at >= 0 && at < holders.size) order.indexOf(holders[at].id) else -1
        if (pos >= 0) order.add(pos, id) else order.add(id)
        saveLayout(order, layoutOff().apply { remove(id) })
    }

    // ---- search page

    private fun searchPill(): FrostPill {
        val pill = FrostPill(activity, night, dp(26f)).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dpi(20f), 0, dpi(12f), 0)
            isClickable = true
            setOnClickListener { openSearch() }
        }
        pressable(pill)
        pill.addView(Glyph(activity, Glyph.SEARCH, secondary), LinearLayout.LayoutParams(dpi(22f), dpi(22f)))
        pill.addView(
            label("Search apps and web", 16f, secondary),
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginStart = dpi(14f) }
        )
        pillView = pill
        return pill
    }

    /**
     * The pill opens into a search page: the field glides from the pill to the top while the page fades in, the keyboard comes up
     * (it can't hide the field) and the results appear under it as you type. Closing plays it backwards.
     */
    private fun openSearch() {
        if (searching) return
        val ext = searchExt
        val root = rootView
        val pill = pillView
        if (ext == null && (root == null || pill == null)) return
        searching = true
        GlassLog.d("smart page: search page opened" + if (ext != null) " (over home)" else "")
        loadApps()

        val barTop = topInsetPx + dpi(10f)
        if (ext == null) {
            val rl = IntArray(2)
            val pl = IntArray(2)
            root!!.getLocationInWindow(rl)
            pill!!.getLocationInWindow(pl)
            searchFromY = (pl[1] - rl[1] - barTop).toFloat()
        } else {
            // centre of the field starts on the centre of the home pill
            searchFromY = ext[1] + ext[3] / 2f - (barTop + dpi(52f) / 2f)
        }

        // search is its own window: Back closes it, and the keyboard has a normal focused window to talk to
        val ov = object : FrameLayout(activity) {
            override fun dispatchKeyEventPreIme(event: KeyEvent): Boolean {
                if (event.keyCode != KeyEvent.KEYCODE_BACK) return super.dispatchKeyEventPreIme(event)
                if (event.action == KeyEvent.ACTION_UP) closeSearch()
                return true
            }
        }
        ov.setWindowInsetsAnimationCallback(object : WindowInsetsAnimation.Callback(WindowInsetsAnimation.Callback.DISPATCH_MODE_CONTINUE_ON_SUBTREE) {
            override fun onProgress(insets: WindowInsets, runningAnimations: MutableList<WindowInsetsAnimation>): WindowInsets {
                onKeyboard(insets)
                return insets
            }
        })
        ov.setOnApplyWindowInsetsListener { v, insets ->
            onKeyboard(insets)
            v.onApplyWindowInsets(insets)
        }
        val bg = View(activity).apply {
            setBackgroundColor(if (night) Color.argb(if (blur) 110 else 244, 14, 16, 22) else Color.argb(if (blur) 70 else 246, 232, 236, 244))
            alpha = 0f
            isClickable = true
            if (ext != null) setOnClickListener { closeSearch() }
        }
        ov.addView(bg, FrameLayout.LayoutParams(-1, -1))

        val list = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        val sv = ScrollView(activity).apply {
            isVerticalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_ALWAYS
            clipToPadding = false
            setPadding(dpi(16f), 0, dpi(16f), bottomInsetPx + dpi(16f))
            alpha = 0f
            addView(list, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        ov.addView(sv, FrameLayout.LayoutParams(-1, -1).apply { topMargin = barTop + dpi(52f) + dpi(14f) })

        val bar = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dpi(20f), 0, dpi(6f), 0)
            // Dock-style glass: light tint, hairline rim; the page behind it is already blurred.
            background = GradientDrawable().apply {
                cornerRadius = dp(26f)
                setColor(if (night) Color.argb(120, 34, 36, 46) else Color.argb(135, 250, 251, 255))
                setStroke(dpi(1f), Color.argb(if (night) 40 else 90, 255, 255, 255))
            }
        }
        bar.addView(Glyph(activity, Glyph.SEARCH, secondary), LinearLayout.LayoutParams(dpi(22f), dpi(22f)))
        val et = EditText(activity).apply {
            background = null
            hint = "Search apps and web"
            setHintTextColor(secondary)
            setTextColor(primary)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            isSingleLine = true
            imeOptions = EditorInfo.IME_ACTION_SEARCH
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            setPadding(0, 0, 0, 0)
            setOnEditorActionListener { _, id, _ ->
                if (id == EditorInfo.IME_ACTION_SEARCH) {
                    openBest()
                    true
                } else {
                    false
                }
            }
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, st: Int, c: Int, a: Int) {}
                override fun onTextChanged(s: CharSequence?, st: Int, b: Int, c: Int) {}
                override fun afterTextChanged(s: Editable?) {
                    updateResults(s?.toString().orEmpty())
                }
            })
        }
        bar.addView(et, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dpi(14f) })
        bar.addView(
            label("Cancel", 15f, blue, true).apply {
                gravity = Gravity.CENTER
                setPadding(dpi(12f), 0, dpi(12f), 0)
                isClickable = true
                setOnClickListener { closeSearch() }
            },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT)
        )
        ov.addView(
            bar,
            FrameLayout.LayoutParams(-1, dpi(52f), Gravity.TOP).apply { marginStart = dpi(16f); marginEnd = dpi(16f); topMargin = barTop }
        )

        searchOverlay = ov
        searchBar = bar
        searchBg = bg
        searchScroll = sv
        searchList = list
        searchEt = et
        if (!addSearchWindow(ov)) {
            searching = false
            return
        }
        updateResults("")

        // the field glides up from the pill, the page fades in behind it, the results rise in
        if (ext == null) {
            pill!!.animate().cancel()
            pill.alpha = 0f
            bubbleView?.alpha = 0f
            bar.translationY = searchFromY
            // the field stretches like liquid on the way up and settles with a small wobble
            bar.scaleX = 0.9f
            bar.scaleY = 1.18f
            bar.animate().translationY(0f).scaleX(1f).scaleY(1f).setDuration(620).setInterpolator(Motion.spring).start()
        } else {
            morphFromPill(bar, ext)
        }
        bg.animate().alpha(1f).setDuration(300).setInterpolator(ease).start()
        sv.translationY = dp(18f)
        sv.animate().alpha(1f).translationY(0f).setStartDelay(100).setDuration(560).setInterpolator(Motion.spring).start()

        // keyboard: asked for twice (the first can come before the field has window focus)
        val imm = activity.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        et.requestFocus()
        ov.postDelayed({ if (searching) { et.requestFocus(); imm?.showSoftInput(et, InputMethodManager.SHOW_IMPLICIT) } }, 120L)
        ov.postDelayed({ if (searching && imm?.isActive(et) != true) imm?.showSoftInput(et, 0) }, 420L)
    }

    /** [mode] 0 = animated (back into the pill / pill position), 1 = quick fade (an app is opening), 2 = gone at once. */
    private fun closeSearch(mode: Int = 0) {
        if (!searching) return
        searching = false
        val ov = searchOverlay ?: return
        val bar = searchBar
        val bg = searchBg
        val sv = searchScroll
        val pill = pillView
        val from = searchFromY
        val ext = searchExt
        try {
            (activity.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager)?.hideSoftInputFromWindow(searchEt?.windowToken ?: view.windowToken, 0)
        } catch (_: Throwable) {
        }
        searchEt?.clearFocus()
        searchOverlay = null
        searchBar = null
        searchBg = null
        searchScroll = null
        searchList = null
        searchEt = null
        if (ext != null) {
            // home pill shows again while the field is still shrinking into it
            searchState?.invoke(0)
            val done = {
                revealAnim?.cancel()
                removeSearchWindow(ov)
                finishOverHome()
            }
            if (mode == 2) { done(); return }
            if (mode == 1) {
                ov.animate().alpha(0f).setDuration(160).withEndAction { done() }.start()
                return
            }
            sv?.animate()?.alpha(0f)?.setStartDelay(0)?.setDuration(120)?.start()
            if (bar != null) {
                for (i in 0 until (bar as ViewGroup).childCount) bar.getChildAt(i).animate().alpha(0f).setStartDelay(0).setDuration(110).start()
                revealTo(bar, 0f, 340L)
                bar.animate().translationY(from).setStartDelay(0).setDuration(360).setInterpolator(ease).start()
            }
            bg?.animate()?.alpha(0f)?.setStartDelay(0)?.setDuration(300)?.withEndAction { done() }?.start() ?: done()
            return
        }
        sv?.animate()?.alpha(0f)?.setStartDelay(0)?.setDuration(130)?.start()
        bar?.animate()?.translationY(from)?.setDuration(340)?.setInterpolator(ease)?.start()
        pill?.animate()?.alpha(1f)?.setStartDelay(200)?.setDuration(160)?.start()
        bubbleView?.animate()?.alpha(1f)?.setStartDelay(200)?.setDuration(160)?.start()
        bg?.animate()?.alpha(0f)?.setDuration(300)?.withEndAction {
            removeSearchWindow(ov)
            pill?.alpha = 1f
            bubbleView?.alpha = 1f
        }?.start() ?: run {
            removeSearchWindow(ov)
            pill?.alpha = 1f
            bubbleView?.alpha = 1f
        }
    }

    // ---- over the home screen: the Search pill grows into the field (container transform)

    /**
     * The field is clipped to a rounded rect that starts as the home pill (same centre, same size) and grows to the full field
     * while the field itself glides up with a spring; its content fades in once there is room. No scaling, so the corners and the
     * text never distort.
     */
    private fun morphFromPill(bar: View, ext: IntArray) {
        val screenW = activity.resources.displayMetrics.widthPixels
        val barW = (screenW - dpi(32f)).toFloat()
        val barH = dpi(52f).toFloat()
        val pillW = ext[2].toFloat().coerceIn(dpi(60f).toFloat(), barW)
        val pillH = ext[3].toFloat().coerceIn(dpi(30f).toFloat(), barH)
        val cx = ext[0] - dpi(16f).toFloat()
        val l0 = cx - pillW / 2f
        val r0 = cx + pillW / 2f
        val t0 = (barH - pillH) / 2f
        val b0 = t0 + pillH
        bar.clipToOutline = true
        bar.outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(v: View, o: Outline) {
                val f = revealF
                val l = l0 * (1f - f)
                val r = r0 + (barW - r0) * f
                val t = t0 * (1f - f)
                val b = b0 + (barH - b0) * f
                o.setRoundRect(l.toInt(), t.toInt(), r.toInt(), b.toInt(), (b - t) / 2f)
            }
        }
        revealF = 0f
        bar.invalidateOutline()
        bar.translationY = searchFromY
        bar.animate().translationY(0f).setStartDelay(0).setDuration(620).setInterpolator(Motion.spring).start()
        revealTo(bar, 1f, 420L)
        if (bar is ViewGroup) for (i in 0 until bar.childCount) {
            val c = bar.getChildAt(i)
            c.alpha = 0f
            c.animate().alpha(1f).setStartDelay(120).setDuration(240).setInterpolator(ease).start()
        }
    }

    private fun revealTo(bar: View, target: Float, ms: Long) {
        revealAnim?.cancel()
        revealAnim = ValueAnimator.ofFloat(revealF, target).apply {
            duration = ms
            interpolator = ease
            addUpdateListener {
                revealF = it.animatedValue as Float
                bar.invalidateOutline()
            }
            start()
        }
    }

    private fun addSearchWindow(ov: View): Boolean {
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            title = "ThunderSmartSearch"
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING
            setFitInsetsTypes(0)
            if (blur && Build.VERSION.SDK_INT >= 31) {
                flags = flags or WindowManager.LayoutParams.FLAG_BLUR_BEHIND
                blurBehindRadius = 90
            }
        }
        return try {
            activity.getSystemService(WindowManager::class.java).addView(ov, lp)
            searchWindows.add(ov)
            true
        } catch (t: Throwable) {
            GlassLog.e("search window failed", t)
            false
        }
    }

    private fun removeSearchWindow(ov: View) {
        if (!searchWindows.remove(ov)) return
        try {
            activity.getSystemService(WindowManager::class.java).removeViewImmediate(ov)
        } catch (_: Throwable) {
        }
    }

    private fun loadApps() {
        if (appCache != null || loadingApps) return
        loadingApps = true
        Thread {
            val pm = activity.packageManager
            var list: List<AppEntry> = try {
                pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0).mapNotNull { ri ->
                    val ai = ri.activityInfo ?: return@mapNotNull null
                    val name = ri.loadLabel(pm)?.toString() ?: return@mapNotNull null
                    AppEntry(name, name.lowercase(Locale.getDefault()), ai.packageName, ComponentName(ai.packageName, ai.name), ri)
                }.distinctBy { it.comp }
            } catch (_: Throwable) {
                emptyList()
            }
            if (list.isEmpty()) {
                // package visibility can hide the launcher activities: fall back to every app that has a launch intent
                list = try {
                    pm.getInstalledApplications(0).mapNotNull { ai ->
                        if (pm.getLaunchIntentForPackage(ai.packageName) == null) return@mapNotNull null
                        val name = pm.getApplicationLabel(ai).toString()
                        AppEntry(name, name.lowercase(Locale.getDefault()), ai.packageName, null, null)
                    }
                } catch (_: Throwable) {
                    emptyList()
                }
            }
            GlassLog.d("smart page: ${list.size} apps loaded for search")
            appCache = list
            view.post { if (searching) updateResults(searchEt?.text?.toString().orEmpty()) }
        }.start()
    }

    /** Best match first: name starts with the query, then a word starts with it, then it appears anywhere. */
    private fun rank(name: String, q: String): Int = when {
        name.startsWith(q) -> 0
        name.contains(" $q") -> 1
        else -> 2
    }

    private fun resultsCard() = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        background = frost(dp(24f), false)
        setPadding(0, dpi(6f), 0, dpi(6f))
    }

    private fun updateResults(q: String) {
        val list = searchList ?: return
        val query = q.trim()
        list.removeAllViews()
        if (query.isEmpty()) {
            firstMatch = null
            if (recentPkgs.isNotEmpty()) {
                list.addView(
                    label("RECENT", 12.5f, secondary, true).apply { letterSpacing = 0.08f; setPadding(dpi(8f), 0, 0, dpi(8f)) },
                    lp()
                )
                val card = resultsCard()
                for (p in recentPkgs) card.addView(pkgRow(p))
                list.addView(card, lp())
            }
            return
        }
        val lower = query.lowercase(Locale.getDefault())
        val cache = appCache
        val matches = (cache ?: emptyList())
            .filter { it.lower.contains(lower) }
            .sortedWith(compareBy({ rank(it.lower, lower) }, { it.lower }))
            .take(MAX_APP_RESULTS)
        firstMatch = matches.firstOrNull()
        GlassLog.d("smart page: search '$query' -> ${matches.size} apps (of ${cache?.size ?: -1})")
        val card = resultsCard()
        for (m in matches) card.addView(appRow(m))
        card.addView(webRow(query))
        list.addView(card, lp())
    }

    private fun iconRow(icon: View, text: String, onClick: () -> Unit): View {
        val row = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dpi(16f), dpi(8f), dpi(16f), dpi(8f))
            isClickable = true
            setOnClickListener { onClick() }
        }
        row.addView(icon, LinearLayout.LayoutParams(dpi(40f), dpi(40f)))
        row.addView(
            label(text, 16f, primary).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dpi(14f) }
        )
        return row
    }

    private fun appIcon(m: AppEntry) = ImageView(activity).apply {
        try {
            setImageDrawable(m.ri?.loadIcon(activity.packageManager) ?: activity.packageManager.getApplicationIcon(m.pkg))
        } catch (_: Throwable) {
        }
    }

    private fun appRow(m: AppEntry): View = iconRow(appIcon(m), m.label) { openApp(m) }

    private fun pkgRow(pkg: String): View {
        val pm = activity.packageManager
        val name = try { pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString() } catch (_: Throwable) { pkg }
        val icon = ImageView(activity).apply { try { setImageDrawable(pm.getApplicationIcon(pkg)) } catch (_: Throwable) { } }
        return iconRow(icon, name) { pm.getLaunchIntentForPackage(pkg)?.let { launch(it) } }
    }

    private fun webRow(q: String): View {
        val badge = FrameLayout(activity).apply {
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(blue) }
        }
        badge.addView(Glyph(activity, Glyph.SEARCH, Color.WHITE), FrameLayout.LayoutParams(dpi(20f), dpi(20f), Gravity.CENTER))
        return iconRow(badge, "Search Google for “$q”") { webSearch(q) }
    }

    private fun openApp(m: AppEntry) {
        val i = if (m.comp != null) {
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setComponent(m.comp).addFlags(Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        } else {
            activity.packageManager.getLaunchIntentForPackage(m.pkg) ?: return
        }
        launch(i)
    }

    /** Keyboard "search" key: the best app if there is one, otherwise the web. */
    private fun openBest() {
        val q = searchEt?.text?.toString()?.trim().orEmpty()
        if (q.isEmpty()) return
        val m = firstMatch
        if (m != null) openApp(m) else webSearch(q)
    }

    private fun webSearch(q: String) {
        if (!launch(Intent(Intent.ACTION_WEB_SEARCH).putExtra(SearchManager.QUERY, q))) {
            launch(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.google.com/search?q=" + Uri.encode(q))))
        }
    }

    // ---- every card opens its own settings

    private fun openSettings(vararg intents: Intent) {
        for (i in intents) if (launch(i)) return
    }

    // ---- water settings (goal and cup size)

    private fun showWaterSettings() {
        val root = rootView ?: return
        if (waterOverlay != null) return
        val ov = FrameLayout(activity).apply {
            isClickable = true
            setOnClickListener { closeWaterSettings() }
        }
        val card = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dpi(22f), dpi(20f), dpi(22f), dpi(16f))
            background = frost(dp(30f), true, true)
            isClickable = true
        }
        card.addView(header(Glyph.DROP, Color.rgb(41, 168, 224), "Water settings"))
        val cupSizes = intArrayOf(100, 150, 200, 250, 300, 350, 500)
        val goalText = label("", 22f, primary)
        val cupText = label("", 22f, primary)
        fun refresh() {
            goalText.text = "${goal()} cups"
            cupText.text = "${cupMl()} ml"
            refreshWater()
        }
        fun stepRow(title: String, value: TextView, minus: () -> Unit, plus: () -> Unit): View {
            val row = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            val left = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
            left.addView(label(title, 13.5f, secondary))
            left.addView(value)
            row.addView(left, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            row.addView(roundButton("−", false) { minus(); refresh() }, LinearLayout.LayoutParams(dpi(44f), dpi(44f)))
            row.addView(roundButton("+", true) { plus(); refresh() }, LinearLayout.LayoutParams(dpi(44f), dpi(44f)).apply { marginStart = dpi(10f) })
            return row
        }
        card.addView(
            stepRow("Daily goal", goalText,
                { prefs.edit().putInt("water_goal", (goal() - 1).coerceAtLeast(1)).apply() },
                { prefs.edit().putInt("water_goal", (goal() + 1).coerceAtMost(WATER_MAX)).apply() }),
            lp().apply { topMargin = dpi(16f) }
        )
        card.addView(
            stepRow("Cup size", cupText,
                { val i = cupSizes.indexOfFirst { it >= cupMl() }.coerceAtLeast(0); prefs.edit().putInt("water_cup_ml", cupSizes[(i - 1).coerceAtLeast(0)]).apply() },
                { val i = cupSizes.indexOfFirst { it > cupMl() }; prefs.edit().putInt("water_cup_ml", if (i < 0) cupSizes.last() else cupSizes[i]).apply() }),
            lp().apply { topMargin = dpi(14f) }
        )
        card.addView(
            label("Done", 16f, blue, true).apply {
                gravity = Gravity.CENTER
                isClickable = true
                setOnClickListener { closeWaterSettings() }
            },
            LinearLayout.LayoutParams(-1, dpi(44f)).apply { topMargin = dpi(14f) }
        )
        refresh()
        ov.addView(
            card,
            FrameLayout.LayoutParams(-1, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER).apply { marginStart = dpi(24f); marginEnd = dpi(24f) }
        )
        root.addView(ov, FrameLayout.LayoutParams(-1, -1))
        waterOverlay = ov
        card.alpha = 0f
        card.scaleX = 0.92f
        card.scaleY = 0.92f
        card.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(380).setInterpolator(android.view.animation.OvershootInterpolator(1.4f)).start()
        ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 260
            addUpdateListener { ov.setBackgroundColor(Color.argb((it.animatedFraction * 150f).toInt(), 0, 0, 0)) }
            start()
        }
    }

    private fun closeWaterSettings() {
        val ov = waterOverlay ?: return
        waterOverlay = null
        ov.isClickable = false
        ov.animate().alpha(0f).setDuration(200).withEndAction { rootView?.removeView(ov) }.start()
    }

    /** Goal or cup size changed: redraw the water card. */
    private fun refreshWater() {
        waterText?.text = "$cups / ${goal()}"
        waterSub?.text = waterLine()
        waterBar?.animateTo((cups / goal().toFloat()).coerceIn(0f, 1f), 0L)
    }

    // ---- views

    /** Chunky pill slider: the fill is the value, a small grip marks the end. Drag anywhere on it. */
    private class GlassSlider(context: Context, private val accent: Int, private val trackColor: Int, private val gripColor: Int) : View(context) {
        var max = 100
        var progress = 0
            set(v) { field = v.coerceIn(0, max); invalidate() }
        var onChange: ((Int) -> Unit)? = null
        private val d = resources.displayMetrics.density
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val rect = RectF()
        private val clip = Path()

        override fun onDraw(c: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            rect.set(0f, 0f, w, h)
            clip.reset()
            clip.addRoundRect(rect, h / 2f, h / 2f, Path.Direction.CW)
            c.save()
            c.clipPath(clip)
            paint.color = trackColor
            c.drawRect(rect, paint)
            val x = w * (if (max > 0) progress / max.toFloat() else 0f)
            paint.color = accent
            c.drawRect(0f, 0f, x, h, paint)
            c.restore()
            if (x > 22f * d) {
                paint.color = gripColor
                rect.set(x - 12f * d, h / 2f - 8f * d, x - 8f * d, h / 2f + 8f * d)
                c.drawRoundRect(rect, 2f * d, 2f * d, paint)
            }
        }

        private var downX = 0f
        private var downY = 0f
        private var startP = 0
        private var dragging = false
        private val slop = android.view.ViewConfiguration.get(context).scaledTouchSlop

        private fun setTo(v: Float) {
            if (width <= 0) return
            val p = Math.round(v).coerceIn(0, max)
            if (p != progress) {
                progress = p
                onChange?.invoke(p)
            }
        }

        // A touch alone never changes the system volume (scrolling the page over the slider used to
        // snap it to the finger and could silence media). Only a clear horizontal drag does, relative to the start.
        override fun onTouchEvent(e: MotionEvent): Boolean {
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { downX = e.x; downY = e.y; startP = progress; dragging = false }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.x - downX
                    val dy = e.y - downY
                    if (!dragging && Math.abs(dx) > slop * 1.5f && Math.abs(dx) > Math.abs(dy) * 1.5f) {
                        dragging = true
                        parent?.requestDisallowInterceptTouchEvent(true)
                    }
                    if (dragging && width > 0) setTo(startP + dx / width * max)
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { dragging = false; parent?.requestDisallowInterceptTouchEvent(false) }
            }
            return true
        }
    }

    /** Thin rounded bar that fills (and refills) with a smooth ease. */
    private class ThinBar(context: Context, private val color: Int, private val trackColor: Int) : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val r = RectF()
        private var shown = 0f
        private var anim: ValueAnimator? = null

        fun animateTo(target: Float, delay: Long) {
            anim?.cancel()
            anim = ValueAnimator.ofFloat(shown, target.coerceIn(0f, 1f)).apply {
                startDelay = delay
                duration = 800
                interpolator = PathInterpolator(0.2f, 0.9f, 0.25f, 1f)
                addUpdateListener { shown = it.animatedValue as Float; invalidate() }
                start()
            }
        }

        override fun onDraw(canvas: Canvas) {
            val h = height.toFloat()
            paint.color = trackColor
            r.set(0f, 0f, width.toFloat(), h)
            canvas.drawRoundRect(r, h / 2, h / 2, paint)
            if (shown <= 0.001f) return
            paint.color = color
            r.set(0f, 0f, (width * shown).coerceAtLeast(h), h)
            canvas.drawRoundRect(r, h / 2, h / 2, paint)
        }
    }

    /**
     * Synthesized sound effects (no audio files). 32 kHz, soft-clipped, with a small reverb on the big ones:
     * launch, lock tone, boom, whistle, jet flyby (doppler), afterburner, radar ping, crackles, cinematic hit,
     * riser, rumble, chime.
     */
    private class JetSfx {
        private val rate = 32000
        // v8: PCM lives in one process-wide bank (generated once, only when sound is on).
        // AudioTracks are created per play and released right after, never kept around.
        private val tracks = HashMap<String, android.media.AudioTrack>()   // voices that are playing right now
        private val main = android.os.Handler(android.os.Looper.getMainLooper())
        private companion object {
            val bank = HashMap<String, ShortArray>()
            @Volatile var building = false
        }
        private val rng = java.util.Random(11)
        private val tp = (2.0 * Math.PI).toFloat()

        private fun ex(x: Float) = Math.exp(x.toDouble()).toFloat()
        private fun sn(x: Float) = Math.sin(x.toDouble()).toFloat()
        private fun th(x: Float) = Math.tanh(x.toDouble()).toFloat()
        private fun c01(x: Float) = if (x < 0f) 0f else if (x > 1f) 1f else x
        private fun nz() = rng.nextFloat() * 2f - 1f

        fun prepare() {
            synchronized(bank) {
                if (building || bank.isNotEmpty()) return
                building = true
            }
            Thread {
                try {
                    // rocket motor ignition + whoosh (rising band-pass noise, crackle)
                    var a1 = 0f; var a2 = 0f; var ph = 0f
                    gen("launch", 1.7f, 0.9f, 0.18f) { tt ->
                        val n = nz()
                        a1 += (0.03f + 0.5f * c01(tt / 1.1f)) * (n - a1)
                        a2 += 0.02f * (n - a2)
                        ph += tp * (55f + 40f * tt) / rate
                        val env = Math.min(1f, tt / 0.03f) * ex(-Math.max(0f, tt - 0.05f) * 1.5f)
                        val crackle = if (rng.nextFloat() > 0.994f) nz() * 0.8f else 0f
                        ((a1 - a2) * 3.2f + a2 * 1.6f + sn(ph) * 0.3f + crackle) * env
                    }
                    make1("beep", 0.14f, 0.5f) { tt ->
                        val env = Math.min(1f, tt / 0.004f) * Math.min(1f, (0.14f - tt) / 0.03f)
                        (sn(tp * 1500f * tt) + 0.25f * sn(tp * 3000f * tt)) * env * 0.5f
                    }
                    // missile lock: accelerating beeps, then a solid tone
                    gen("lock", 1.4f, 0.55f) { tt ->
                        val gate = if (tt > 0.85f) 1f else {
                            val per = 0.26f - 0.19f * (tt / 0.85f)
                            if ((tt % per) / per < 0.55f) 1f else 0f
                        }
                        sn(tp * 1800f * tt) * gate * 0.5f
                    }
                    // big explosion: crack + sub thump + closing rumble + debris + reverb tail
                    var l1 = 0f; var tph = 0f
                    gen("boom", 3.0f, 1.0f, 0.3f) { tt ->
                        val n = nz()
                        l1 += (0.2f * ex(-tt * 1.5f) + 0.012f) * (n - l1)
                        tph += tp * (24f + 55f * ex(-tt * 5f)) / rate
                        val crack = if (tt < 0.012f) n * 1.2f else 0f
                        val thump = sn(tph) * ex(-tt * 1.5f) * 1.1f
                        val rumble = l1 * 4.4f * ex(-tt * 0.9f) * (1f - ex(-tt * 40f))
                        val deb = if (tt > 0.3f && rng.nextFloat() > 0.9965f) nz() * 0.7f * ex(-(tt - 0.3f) * 1.2f) else 0f
                        crack + thump + rumble + deb
                    }
                    // falling whistle
                    var wp = 0f; var wl = 0f
                    gen("whistle", 1.3f, 0.5f) { tt ->
                        val f = 1500f - 1250f * (tt / 1.3f)
                        wp += tp * (f + 18f * sn(tp * 9f * tt)) / rate
                        wl += 0.3f * (nz() - wl)
                        (sn(wp) * 0.22f + wl * 0.08f) * (1f - tt / 1.3f)
                    }
                    // jet flyby: doppler sweep + turbine whine
                    var f1 = 0f; var f2 = 0f; var wh = 0f
                    gen("flyby", 3.2f, 0.9f, 0.12f) { tt ->
                        val n = nz()
                        val pr = c01(tt / 3.2f)
                        f1 += (0.5f - 0.44f * pr) * (n - f1)
                        f2 += 0.02f * (n - f2)
                        val env = ex(-Math.pow(((tt - 1.5f) / 0.75f).toDouble(), 2.0).toFloat())
                        val fr = 1100f - 600f * c01((tt - 1.0f) / 1.0f)
                        wh += tp * fr / rate
                        ((f1 - f2) * 3f + sn(wh) * 0.12f + sn(wh * 2f) * 0.06f) * env
                    }
                    // afterburner roar
                    var b1 = 0f; var bp = 0f
                    gen("burner", 1.5f, 0.8f, 0.1f) { tt ->
                        val n = nz()
                        b1 += 0.12f * (n - b1)
                        bp += tp * 70f / rate
                        val env = Math.min(1f, tt / 0.12f) * ex(-Math.max(0f, tt - 0.2f) * 1.6f)
                        val crk = if (rng.nextFloat() > 0.99f) nz() * 0.6f else 0f
                        (b1 * 3.2f + sn(bp) * 0.35f + crk) * env
                    }
                    // radar ping with echoes
                    gen("radar", 1.3f, 0.5f) { tt ->
                        fun ping(x: Float): Float = if (x < 0f) 0f else sn(tp * 880f * x) * ex(-x * 7f)
                        (ping(tt) + 0.4f * ping(tt - 0.3f) + 0.2f * ping(tt - 0.6f)) * 0.6f
                    }
                    // secondary explosions
                    crack("crack1", 0.09f, 1f)
                    crack("crack2", 0.06f, 0.9f)
                    crack("crack3", 0.13f, 1f)
                    // cinematic impact: sub drop + short blast, long reverb
                    var sp = 0f; var c1 = 0f
                    gen("cinehit", 3.2f, 1.0f, 0.45f) { tt ->
                        val n = nz()
                        c1 += (0.25f * ex(-tt * 3f) + 0.01f) * (n - c1)
                        sp += tp * (28f + 80f * ex(-tt * 4f)) / rate
                        sn(sp) * ex(-tt * 0.9f) * 1.3f + c1 * 3.5f * ex(-tt * 1.8f) + (if (tt < 0.01f) n else 0f)
                    }
                    // riser: swelling noise + sweeping tone, cut dead at the end
                    var r1 = 0f; var rp = 0f
                    gen("riser", 1.5f, 0.7f) { tt ->
                        val u = tt / 1.5f
                        val n = nz()
                        r1 += (0.05f + 0.5f * u) * (n - r1)
                        rp += tp * (180f + 1300f * u * u) / rate
                        (r1 * 2.2f + sn(rp) * 0.25f) * (u * u * u) * (if (tt > 1.46f) 0f else 1f)
                    }
                    // chime: three bell notes
                    gen("chime", 1.5f, 0.45f, 0.25f) { tt ->
                        fun bell(f: Float, x: Float): Float = if (x < 0f) 0f else (sn(tp * f * x) + 0.4f * sn(tp * f * 2.76f * x)) * ex(-x * 4.5f)
                        bell(660f, tt) + bell(880f, tt - 0.12f) + bell(1320f, tt - 0.24f)
                    }
                    // fire rumble: low noise + crackles (aftermath)
                    var m1 = 0f
                    gen("rumble", 3.0f, 0.7f, 0.2f) { tt ->
                        m1 += 0.02f * (nz() - m1)
                        val env = Math.min(1f, tt / 0.3f) * ex(-tt * 0.55f)
                        val crk = if (rng.nextFloat() > 0.997f) nz() * 0.8f else 0f
                        (m1 * 5f + crk) * env
                    }
                    // RWR: missile-launch warning (fast alternating chirps)
                    gen("rwr", 1.3f, 0.5f) { tt ->
                        val per = 0.16f
                        val on = if ((tt % per) / per < 0.6f) 1f else 0f
                        val f = if (((tt / per).toInt() and 1) == 0) 1250f else 1650f
                        val tail = if (tt > 1.2f) (1.3f - tt) / 0.1f else 1f
                        (sn(tp * f * tt) + 0.3f * sn(tp * f * 2f * tt)) * on * tail * 0.5f
                    }
                    // chaff / flare dispenser: hiss + crackle, four pops
                    var fl1 = 0f
                    gen("flare", 1.6f, 0.6f, 0.1f) { tt ->
                        val n = nz()
                        fl1 += 0.6f * (n - fl1)
                        var s = 0f
                        for (i in 0..3) {
                            val x = tt - 0.05f - i * 0.17f
                            if (x >= 0f) s += (n - fl1) * 1.6f * ex(-x * 3.5f) * (1f - ex(-x * 80f))
                        }
                        s * 0.5f + (if (rng.nextFloat() > 0.996f) nz() * 0.5f * ex(-tt * 1.5f) else 0f)
                    }
                    // radio: mic click, short squelch, roger beep
                    var rl = 0f
                    gen("radio", 0.4f, 0.4f) { tt ->
                        val n = nz()
                        rl += 0.5f * (n - rl)
                        val click = if (tt < 0.012f) n else 0f
                        val sq = if (tt < 0.2f) (n - rl * 0.3f) * 0.22f * (1f - tt / 0.2f) else 0f
                        val bp = if (tt > 0.22f && tt < 0.32f) sn(tp * 1100f * tt) * 0.3f else 0f
                        click + sq + bp
                    }
                    // air-burst (interceptor detonating on a flare)
                    var pp1 = 0f
                    gen("pop", 1.6f, 0.9f, 0.2f) { tt ->
                        val n = nz()
                        pp1 += (0.3f * ex(-tt * 4f) + 0.02f) * (n - pp1)
                        (if (tt < 0.01f) n else 0f) + pp1 * 3.5f * ex(-tt * 3f) + sn(tp * (70f - 30f * tt) * tt) * 0.5f * ex(-tt * 5f)
                    }
                    // engine bed (seamless loop): low rumble + spool + turbine whine
                    var e1 = 0f; var e2 = 0f
                    genLoop("engine", 2.0f, 0.5f) { tt ->
                        val n = nz()
                        e1 += 0.07f * (n - e1)
                        e2 += 0.012f * (n - e2)
                        val mod = 1f + 0.12f * sn(tp * 3f * tt)
                        (e1 * 1.8f + e2 * 3.2f + 0.16f * sn(tp * 84f * tt) + 0.09f * sn(tp * 168f * tt) + 0.05f * sn(tp * 1260f * tt)) * mod
                    }
                } catch (_: Throwable) {
                } finally { building = false }
            }.start()
        }

        private fun crack(name: String, k: Float, vol: Float) {
            var lp = 0f
            gen(name, 0.8f, vol, 0.25f) { tt ->
                val n = nz()
                lp += k * (n - lp)
                (if (tt < 0.008f) n else 0f) + lp * 4f * ex(-tt * 5f) + sn(tp * 60f * tt) * 0.5f * ex(-tt * 8f)
            }
        }

        private fun make1(name: String, secs: Float, vol: Float, f: (Float) -> Float) = gen(name, secs, vol, 0f, f)

        private fun reverb(a: FloatArray, mix: Float): FloatArray {
            val out = a.copyOf()
            val delays = floatArrayOf(0.0297f, 0.0371f, 0.0411f, 0.0437f)
            for (dsec in delays) {
                val dl = (dsec * rate).toInt()
                val buf = FloatArray(dl)
                var idx = 0
                for (i in a.indices) {
                    val y = buf[idx]
                    buf[idx] = a[i] + y * 0.74f
                    idx++
                    if (idx >= dl) idx = 0
                    out[i] += y * mix * 0.5f
                }
            }
            return out
        }

        private fun gen(name: String, secs: Float, vol: Float, rev: Float = 0f, f: (Float) -> Float) {
            val n = (rate * secs).toInt()
            var a = FloatArray(n)
            for (i in 0 until n) a[i] = f(i / rate.toFloat())
            if (rev > 0f) a = reverb(a, rev)
            val fade = (rate * 0.05f).toInt()
            val s = ShortArray(n)
            for (i in 0 until n) {
                var v = a[i]
                if (i > n - fade) v *= (n - i).toFloat() / fade
                s[i] = (th(v * 1.1f) * 30000f * vol).toInt().toShort()
            }
            store(name, s, n)
        }

        /** Seamless loop: renders a little extra and cross-fades the tail into the head. */
        private fun genLoop(name: String, secs: Float, vol: Float, f: (Float) -> Float) {
            val n = (rate * secs).toInt()
            val x = (rate * 0.12f).toInt()
            val a = FloatArray(n + x)
            for (i in 0 until n + x) a[i] = f(i / rate.toFloat())
            val s = ShortArray(n)
            for (i in 0 until n) {
                var v = a[i]
                if (i < x) {
                    val u = i / x.toFloat()
                    v = a[i] * u + a[n + i] * (1f - u)
                }
                s[i] = (th(v * 1.1f) * 30000f * vol).toInt().toShort()
            }
            store(name, s, n)
        }

        private fun store(name: String, s: ShortArray, n: Int) {
            synchronized(bank) { bank[name] = s }
        }

        fun has(name: String): Boolean = synchronized(bank) { bank.containsKey(name) }

        fun anyPlaying(): Boolean = synchronized(tracks) { tracks.isNotEmpty() }

        private fun newTrack(s: ShortArray): android.media.AudioTrack? {
            return try {
                val tr = android.media.AudioTrack.Builder()
                    .setAudioAttributes(
                        android.media.AudioAttributes.Builder()
                            .setUsage(android.media.AudioAttributes.USAGE_GAME)
                            .setContentType(android.media.AudioAttributes.CONTENT_TYPE_SONIFICATION)
                            .build()
                    )
                    .setAudioFormat(
                        android.media.AudioFormat.Builder()
                            .setEncoding(android.media.AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(rate)
                            .setChannelMask(android.media.AudioFormat.CHANNEL_OUT_MONO)
                            .build()
                    )
                    .setBufferSizeInBytes(s.size * 2)
                    .setTransferMode(android.media.AudioTrack.MODE_STATIC)
                    .build()
                tr.write(s, 0, s.size)
                tr
            } catch (_: Throwable) { null }
        }

        private fun drop(name: String) {
            val tr = synchronized(tracks) { tracks.remove(name) } ?: return
            try { tr.stop() } catch (_: Throwable) {}
            try { tr.release() } catch (_: Throwable) {}
        }

        fun playLoop(name: String, vol: Float = 1f) {
            val s = synchronized(bank) { bank[name] } ?: return
            drop(name)
            val tr = newTrack(s) ?: return
            try {
                tr.setLoopPoints(0, s.size, -1)
                tr.setVolume(vol)
                tr.play()
            } catch (_: Throwable) {
                try { tr.release() } catch (_: Throwable) {}
                return
            }
            synchronized(tracks) { tracks[name] = tr }
        }

        fun vol(name: String, v: Float) {
            val tr = synchronized(tracks) { tracks[name] } ?: return
            try { tr.setVolume(v) } catch (_: Throwable) {}
        }

        fun play(name: String, vol: Float = 1f) {
            val s = synchronized(bank) { bank[name] } ?: return
            val busy = synchronized(tracks) { tracks.size - (if (tracks.containsKey(name)) 1 else 0) }
            if (busy >= 8) return
            drop(name)
            val tr = newTrack(s) ?: return
            try {
                tr.setVolume(vol)
                tr.play()
            } catch (_: Throwable) {
                try { tr.release() } catch (_: Throwable) {}
                return
            }
            synchronized(tracks) { tracks[name] = tr }
            val ms = s.size * 1000L / rate + 200L
            main.postDelayed({
                val cur = synchronized(tracks) { tracks[name] }
                if (cur === tr) drop(name)
            }, ms)
        }

        fun stop(name: String) { drop(name) }

        /** Stops and frees every voice (widget hidden, screen off, sound off, detached). The PCM bank stays. */
        fun release() {
            main.removeCallbacksAndMessages(null)
            val all = synchronized(tracks) { val l = ArrayList(tracks.values); tracks.clear(); l }
            for (tr in all) {
                try { tr.stop() } catch (_: Throwable) {}
                try { tr.release() } catch (_: Throwable) {}
            }
        }
    }

    /**
     * Side-view JF-17 Thunder in a sky (sun glow, mountains, parallax clouds, speed streaks) with a green HUD.
     * Scene I: a J-10C wingman flies behind, THREE Rafales ahead. Tap = afterburner + launch, alternating J-10C (PL-15)
     * and JF-17 (PL-5): lock tone, missile, slow-mo impact, screen shake, explosion, the Rafale tumbles down; when all
     * three are down a new flight flies in. Scene II: cinematic S-400 strike (dusk, lock, missile, chain explosions,
     * BDA pass). Scene III: sunset flypast, tap = break + re-form. Dots (bottom right) switch scene, sound icon top right.
     */
    private class JetView(context: Context) : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val body = Path()
        private val wing = Path()
        private val stab = Path()
        private val intake = Path()
        private val canopy = Path()
        private val rBody = Path()
        private val rCanopy = Path()
        private val rWing = Path()
        private val rCanard = Path()
        private val rIntake = Path()
        private val skyPath = Path()
        private val hills = Path()
        private val tmp = Path()
        private val rect = RectF()
        private var skyShader: android.graphics.Shader? = null
        private var phase = 0f
        private var boost = 0f
        private var anim: ValueAnimator? = null
        private var lastNs = 0L
        // 0 idle, 1 missile flying, 2 explosion + falling wreck, 3 new Rafales flying in
        private var state = 0
        private var t = 0f
        private var rx = 0f
        private var ry = 0f
        private var hx = 0f
        private var hy = 0f
        private var captured = false
        private var tg = 0                       // current target (0..2)
        private var kills = 0
        private val alive = booleanArrayOf(true, true, true)
        private val txs = FloatArray(3)
        private val tys = FloatArray(3)
        private val tsz = FloatArray(3)
        private val slotX = floatArrayOf(0.80f, 0.57f, 0.86f)
        private val slotY = floatArrayOf(0.30f, 0.14f, 0.61f)
        private val slotS = floatArrayOf(1.0f, 0.86f, 0.92f)
        // scenes
        private var scene = 0
        private val dotX = FloatArray(3)
        private var dotY = 0f
        private var downHit = -1
        private var vig: android.graphics.Shader? = null
        private var s2Sky: android.graphics.Shader? = null
        private var s2Ground: android.graphics.Shader? = null
        private var fpSky: android.graphics.Shader? = null
        private var fpGlow: android.graphics.Shader? = null
        private var fpSun: android.graphics.Shader? = null
        // S-400 scene
        private var s2t = 0f
        private var s2done = false
        private var shakeAmp = 0f
        private val vxs = floatArrayOf(0.13f, 0.31f, 0.50f, 0.68f, 0.86f)
        private val vHit = floatArrayOf(388f, 362f, 290f, 312f, 338f)
        private val vKind = intArrayOf(2, 1, 0, 0, 0)
        private val NP = 420
        private val ptype = IntArray(NP)
        private val ptx = FloatArray(NP)
        private val pty = FloatArray(NP)
        private val pvxs = FloatArray(NP)
        private val pvy = FloatArray(NP)
        private val psz = FloatArray(NP)
        private val plife = FloatArray(NP)
        private val pmax = FloatArray(NP)
        private var pNext = 0
        private val rkx = FloatArray(8)
        private val rky = FloatArray(8)
        private val rkvxs = FloatArray(8)
        private val rkvy = FloatArray(8)
        private val rkl = FloatArray(8)
        private val rkd = FloatArray(8)
        private var mpx = 0f
        private var mpy = 0f
        private var mpa = 0f
        // flypast scene
        private var fpTimer = 0f
        private val fdx = floatArrayOf(0.14f, -0.02f, -0.02f, -0.18f, -0.18f)
        private val fdy = floatArrayOf(0f, -0.12f, 0.13f, -0.22f, 0.24f)
        private val fbx = floatArrayOf(0.12f, 0.04f, 0.04f, -0.06f, -0.06f)
        private val fby = floatArrayOf(-0.08f, -0.12f, 0.12f, -0.10f, 0.10f)
        private val fsc = floatArrayOf(1.0f, 0.9f, 0.92f, 0.82f, 0.84f)
        private val fType = intArrayOf(0, 1, 1, 0, 0)
        private val fOrder = intArrayOf(3, 4, 1, 2, 0)
        private val fjx = FloatArray(5)
        private val fjy = FloatArray(5)
        private val fjr = FloatArray(5)
        private val j10Body = Path()
        private val j10Canopy = Path()
        private val j10Wing = Path()
        private val j10Canard = Path()
        private val j10Intake = Path()
        private var shooter = 0   // 0 = JF-17 (PL-5), 1 = J-10C (PL-15)
        private var nextShot = 1
        private var soundOn = false
        private val sfx = JetSfx()
        // per-engagement variation (re-rolled on every tap)
        private val vr = java.util.Random()
        private var mvDir = 1f          // +1 dive, -1 climb during the break
        private var rollDir = 1f
        private var rollN = 1f          // 1 = 360, 2 = fast double roll
        private var evAmp = 0.06f
        private var camStyle = 0
        private var camSign = 1f
        private var wreckVx = 0.9f
        private var wreckG = 0.03f
        private var wreckSpin = 3.2f
        private var bulge = 0.05f
        private var arcMul = 1f
        private var jinkAmp = 0f
        private var jinkPh = 0f
        private var jink = 0f
        private var sRoll = 1f
        private fun sgn() = if (vr.nextBoolean()) 1f else -1f
        private var idle = 0f                 // scene I: idle time before the auto mission starts the next engagement
        private var engineOn = false
        private var engFrame = 0
        // S-400 scene: SAM interceptors + the JF-17's flares
        private val icx = FloatArray(3)
        private val icy = FloatArray(3)
        private val ica = FloatArray(3)
        private val icage = FloatArray(3)
        private val icst = IntArray(3)        // 0 waiting, 1 flying, 2 gone
        private val ilaunch = floatArrayOf(104f, 124f, 144f)
        private val ivh = intArrayOf(3, 4, 2)
        private val salvoAt = floatArrayOf(134f, 154f, 174f)
        private val fcx = FloatArray(8)
        private val fcy = FloatArray(8)
        private val fcvx = FloatArray(8)
        private val fcvy = FloatArray(8)
        private val fcl = FloatArray(8)
        private var flNext = 0
        private var sL = 0f
        private var sT = 0f
        private var sR = 0f
        private var sB = 0f
        private var downOnIcon = false
        private val cloudX = floatArrayOf(0.10f, 0.45f, 0.80f, 0.30f, 0.65f)
        private val cloudY = floatArrayOf(0.22f, 0.60f, 0.36f, 0.78f, 0.12f)
        private val cloudS = floatArrayOf(1.0f, 1.4f, 0.8f, 1.1f, 0.7f)
        private val streakX = floatArrayOf(0.12f, 0.38f, 0.66f, 0.90f, 0.52f)
        private val streakY = floatArrayOf(0.18f, 0.34f, 0.74f, 0.86f, 0.12f)
        // v8: fully dynamic layouts + real manoeuvre paths
        private val slotXt = floatArrayOf(0.80f, 0.57f, 0.86f)
        private val slotYt = floatArrayOf(0.30f, 0.14f, 0.61f)
        private val slotSt = floatArrayOf(1.0f, 0.86f, 0.92f)
        private var jbx = 0.5f
        private var jby = 0.5f
        private var jbxT = 0.5f
        private var jbyT = 0.5f
        private var wmx = 0.2f
        private var wmy = 0.74f
        private var wmxT = 0.2f
        private var wmyT = 0.74f
        private var acx = 0f            // flare release point (screen px) of the current engagement
        private var acy = 0f
        private var manKind = 0         // 0 barrel roll on an arc, 1 loop, 2 S-weave with roll
        private var manX = 1f
        private var manA = 0.12f
        private var pOx = 0f
        private var pOy = 0f
        private var pPitch = 0f
        private var pRoll = 0f
        private var pScale = 1f
        private val vxs0 = floatArrayOf(0.13f, 0.31f, 0.50f, 0.68f, 0.86f)
        private val salvoKind = intArrayOf(0, 1, 2)
        private var s2jy = 0.30f
        private var s2dir = 1f
        private val fdxT = FloatArray(5)
        private val fdyT = FloatArray(5)
        private val fjRd = FloatArray(5)
        private val fjRs = FloatArray(5)
        private var fpCx = 0.52f
        private var fpCy = 0.46f
        private var fpCxT = 0.52f
        private var fpCyT = 0.46f
        private var fpCamZ = 0f
        private var fpTilt = 3f
        private var fpPan = 0f
        private var sunGlow: android.graphics.Shader? = null
        private var vigI: android.graphics.Shader? = null
        private var cgH = -1f
        private var cgTop = 0
        private var cgBot = 0
        private var cgTopS: android.graphics.Shader? = null
        private var cgBotS: android.graphics.Shader? = null

        init {
            // ---- JF-17 (units: 100 long, tail 3 .. nose 100, nose to the right) ----
            body.moveTo(100f, 22.5f)
            body.quadTo(96f, 20f, 90f, 19f)
            body.lineTo(83f, 17.7f)
            body.lineTo(60f, 16.5f)
            body.lineTo(30f, 16.8f)
            body.lineTo(27f, 16.8f)
            body.lineTo(15f, 2.5f)
            body.lineTo(11.5f, 2.5f)
            body.lineTo(9.5f, 17f)
            body.lineTo(5f, 17.6f)
            body.lineTo(3f, 18.6f)
            body.lineTo(3f, 25.8f)
            body.lineTo(8f, 26.4f)
            body.lineTo(30f, 27.4f)
            body.lineTo(52f, 29f)
            body.lineTo(66f, 28.4f)
            body.lineTo(80f, 26f)
            body.lineTo(92f, 24.2f)
            body.close()
            wing.moveTo(66f, 24f); wing.lineTo(42f, 23.6f); wing.lineTo(23f, 29.4f); wing.lineTo(39f, 29.6f); wing.close()
            stab.moveTo(19f, 22.6f); stab.lineTo(6f, 25.4f); stab.lineTo(9.5f, 26.2f); stab.lineTo(22f, 24.4f); stab.close()
            intake.moveTo(52f, 21f); intake.lineTo(63f, 20.6f); intake.lineTo(66f, 23f); intake.lineTo(64f, 27.8f); intake.lineTo(52.5f, 28.6f); intake.close()
            canopy.moveTo(83.5f, 17.7f); canopy.quadTo(80f, 12.4f, 72f, 12.6f); canopy.quadTo(65f, 12.9f, 61.5f, 16.6f); canopy.close()

            // ---- Rafale (same orientation) ----
            rBody.moveTo(100f, 20.5f)
            rBody.quadTo(95f, 18.5f, 88f, 17.2f)
            rBody.lineTo(76f, 16f)
            rBody.lineTo(54f, 15.6f)
            rBody.lineTo(42f, 14.6f)
            rBody.lineTo(28f, 14.4f)
            rBody.lineTo(23f, 4f)
            rBody.lineTo(18.5f, 4f)
            rBody.lineTo(16.5f, 15f)
            rBody.lineTo(7f, 16f)
            rBody.lineTo(3f, 17.5f)
            rBody.lineTo(3f, 23.5f)
            rBody.lineTo(8f, 24.4f)
            rBody.lineTo(28f, 25.4f)
            rBody.lineTo(52f, 27f)
            rBody.lineTo(68f, 26.8f)
            rBody.lineTo(84f, 24.4f)
            rBody.lineTo(95f, 22.2f)
            rBody.close()
            rCanopy.moveTo(86f, 17.4f); rCanopy.quadTo(82f, 12.6f, 74f, 12.8f); rCanopy.quadTo(68f, 13f, 64f, 15.8f); rCanopy.close()
            rWing.moveTo(72f, 23f); rWing.lineTo(44f, 22.6f); rWing.lineTo(12f, 27.6f); rWing.lineTo(38f, 27.8f); rWing.close()
            rCanard.moveTo(78f, 18f); rCanard.lineTo(69f, 13.6f); rCanard.lineTo(73f, 18.6f); rCanard.close()
            rIntake.moveTo(60f, 19.5f); rIntake.lineTo(70f, 19f); rIntake.lineTo(72f, 22f); rIntake.lineTo(70f, 26.6f); rIntake.lineTo(60.5f, 26.8f); rIntake.close()

            // ---- J-10C: delta wing + canards, chin intake ----
            j10Body.moveTo(100f, 21f)
            j10Body.quadTo(96f, 19f, 90f, 18.2f)
            j10Body.lineTo(80.5f, 16.6f)
            j10Body.lineTo(62f, 15.5f)
            j10Body.lineTo(40f, 15f)
            j10Body.lineTo(30f, 14.8f)
            j10Body.lineTo(25f, 4f)
            j10Body.lineTo(19f, 3f)
            j10Body.lineTo(16.5f, 15f)
            j10Body.lineTo(8f, 16f)
            j10Body.lineTo(3f, 17.4f)
            j10Body.lineTo(3f, 23.2f)
            j10Body.lineTo(9f, 24f)
            j10Body.lineTo(30f, 25f)
            j10Body.lineTo(55f, 27f)
            j10Body.lineTo(70f, 28.4f)
            j10Body.lineTo(80f, 27f)
            j10Body.lineTo(92f, 23.4f)
            j10Body.close()
            j10Canopy.moveTo(80.5f, 16.6f); j10Canopy.quadTo(76f, 11.4f, 68f, 11.6f); j10Canopy.quadTo(62f, 11.9f, 59f, 15.6f); j10Canopy.close()
            j10Wing.moveTo(70f, 23f); j10Wing.lineTo(40f, 22.6f); j10Wing.lineTo(8f, 28.6f); j10Wing.lineTo(38f, 28.9f); j10Wing.close()
            j10Canard.moveTo(82f, 19f); j10Canard.lineTo(74f, 14.4f); j10Canard.lineTo(78f, 19.6f); j10Canard.close()
            j10Intake.moveTo(62f, 22.5f); j10Intake.lineTo(76f, 22f); j10Intake.lineTo(80f, 25f); j10Intake.lineTo(78f, 28f); j10Intake.lineTo(63f, 28.2f); j10Intake.close()
            soundOn = try { context.getSharedPreferences("jet_sfx", Context.MODE_PRIVATE).getBoolean("sfx_on_v8", false) } catch (_: Throwable) { false }
            rollSlots(true, true)
            fpRandom(true)
        }

        /** New random spots for the three Rafales, the J-10C and the JF-17 (snap = jump there, otherwise glide). */
        private fun rollSlots(snapSlots: Boolean, snapJet: Boolean) {
            val upper = vr.nextInt(3)   // which Rafale sits in the low band
            for (i in 0..2) {
                var tries = 0
                while (true) {
                    val x = 0.50f + vr.nextFloat() * 0.40f
                    val y = if (i == upper) 0.60f + vr.nextFloat() * 0.12f else 0.10f + vr.nextFloat() * 0.20f
                    var ok = true
                    for (j in 0 until i) {
                        val dx = x - slotXt[j]
                        val dy = (y - slotYt[j]) * 1.6f
                        if (dx * dx + dy * dy < 0.04f) ok = false
                    }
                    tries++
                    if (ok || tries > 24) { slotXt[i] = x; slotYt[i] = y; break }
                }
                slotSt[i] = 0.78f + vr.nextFloat() * 0.28f
                if (snapSlots) { slotX[i] = slotXt[i]; slotY[i] = slotYt[i]; slotS[i] = slotSt[i] }
            }
            jbxT = 0.36f + vr.nextFloat() * 0.18f
            jbyT = 0.40f + vr.nextFloat() * 0.12f
            wmxT = 0.12f + vr.nextFloat() * 0.20f
            wmyT = 0.66f + vr.nextFloat() * 0.12f
            if (snapJet) { jbx = jbxT; jby = jbyT; wmx = wmxT; wmy = wmyT }
        }

        /** Scene III: new formation shape, break directions, per-jet rolls and camera mood. */
        private fun fpRandom(snap: Boolean) {
            val dxs: FloatArray
            val dys: FloatArray
            when (vr.nextInt(5)) {
                0 -> { dxs = floatArrayOf(0.14f, -0.02f, -0.02f, -0.18f, -0.18f); dys = floatArrayOf(0f, -0.12f, 0.13f, -0.22f, 0.24f) }
                1 -> { dxs = floatArrayOf(0.18f, 0.09f, 0f, -0.09f, -0.18f); dys = floatArrayOf(-0.20f, -0.10f, 0f, 0.10f, 0.20f) }
                2 -> { dxs = floatArrayOf(0.04f, 0f, 0f, 0f, 0f); dys = floatArrayOf(0f, -0.13f, 0.13f, -0.26f, 0.26f) }
                3 -> { dxs = floatArrayOf(0.16f, 0f, 0f, -0.14f, -0.28f); dys = floatArrayOf(0f, -0.15f, 0.15f, 0f, 0f) }
                else -> { dxs = floatArrayOf(0.20f, 0.08f, -0.04f, -0.16f, -0.28f); dys = floatArrayOf(0f, 0.05f, -0.05f, 0.06f, -0.06f) }
            }
            val perm = intArrayOf(0, 1, 2, 3, 4)
            for (i in 4 downTo 1) { val j = vr.nextInt(i + 1); val tv = perm[i]; perm[i] = perm[j]; perm[j] = tv }
            val mirror = sgn()
            for (i in 0..4) {
                fdxT[i] = dxs[perm[i]] + (vr.nextFloat() - 0.5f) * 0.03f
                fdyT[i] = dys[perm[i]] * mirror + (vr.nextFloat() - 0.5f) * 0.03f
            }
            for (i in 0..4) {
                val sg = if (fdyT[i] > 0.04f) 1f else if (fdyT[i] < -0.04f) -1f else sgn()
                val by = sg * (0.06f + vr.nextFloat() * 0.14f)
                val fin = (fdyT[i] + by).coerceIn(-0.34f, 0.36f)
                fby[i] = fin - fdyT[i]
                fbx[i] = (vr.nextFloat() - 0.35f) * 0.26f
                fjRd[i] = if (fType[i] == 0 && vr.nextFloat() < 0.8f) sgn() * (if (vr.nextInt(4) == 0) 2f else 1f) else 0f
                fjRs[i] = vr.nextFloat() * 0.35f
            }
            fpCamZ = vr.nextFloat()
            fpTilt = sgn() * (2f + vr.nextFloat() * 3f)
            fpPan = sgn() * vr.nextFloat()
            fpCxT = 0.44f + vr.nextFloat() * 0.14f
            fpCyT = 0.42f + vr.nextFloat() * 0.10f
            if (snap) {
                for (i in 0..4) { fdx[i] = fdxT[i]; fdy[i] = fdyT[i] }
                fpCx = fpCxT; fpCy = fpCyT
            }
        }

        /** Scene I: where the JF-17 is (offset from its base spot), how it is rolled/pitched, while it breaks (t 6..52). */
        private fun jetPose(tt: Float, w: Float, h: Float) {
            pOx = 0f; pOy = 0f; pPitch = 0f; pRoll = 0f; pScale = 1f
            if (state != 5) return
            val u = c01((tt - 6f) / 46f)
            val e = ease(u)
            val sp = sinf(3.14159f * u)
            when (manKind) {
                1 -> {
                    val th = 6.2832f * e
                    val r = h * 0.17f
                    pOx = r * sinf(th)
                    pOy = mvDir * r * (1f - cosf(th))
                    pPitch = mvDir * th * 57.2958f
                    pScale = 1f - 0.42f * sp
                }
                2 -> {
                    pOy = mvDir * h * manA * sinf(6.2832f * u)
                    pOx = manX * w * 0.05f * sp
                    pRoll = 6.2832f * rollN * rollDir * e
                    pPitch = 14f * mvDir * cosf(6.2832f * u)
                }
                else -> {
                    pOy = mvDir * h * manA * sp
                    pOx = manX * w * 0.06f * sp
                    pRoll = 6.2832f * rollN * rollDir * e
                    pPitch = 12f * mvDir * cosf(3.14159f * u)
                }
            }
        }

        private var audioChkAt = 0L
        private var audioChkRes = false

        /** Another app (TikTok, music, a video...) is playing: stay completely silent, never mix in. */
        private fun otherAudioPlaying(): Boolean {
            if (sfx.anyPlaying()) return false
            val nowMs = android.os.SystemClock.uptimeMillis()
            if (nowMs - audioChkAt < 800L) return audioChkRes
            audioChkAt = nowMs
            val am = context.getSystemService(Context.AUDIO_SERVICE) as? android.media.AudioManager
            audioChkRes = am != null && am.isMusicActive
            return audioChkRes
        }

        private fun play(n: String, vol: Float = 1f) { if (soundOn && active && !otherAudioPlaying()) sfx.play(n, vol) }

        private fun toggleSound() {
            soundOn = !soundOn
            try { context.getSharedPreferences("jet_sfx", Context.MODE_PRIVATE).edit().putBoolean("sfx_on_v8", soundOn).apply() } catch (_: Throwable) {}
            if (soundOn) { sfx.prepare(); postDelayed({ play("radio", 0.6f) }, 400L) }
            else { sfx.release(); engineOn = false }
            invalidate()
        }

        private fun hitTest(x: Float, y: Float): Int {
            val d = resources.displayMetrics.density
            if (x >= sL && x <= sR && y >= sT && y <= sB) return 0
            for (i in 0..2) if (Math.abs(x - dotX[i]) <= 9f * d && y >= dotY - 14f * d) return i + 1
            return -1
        }

        override fun onTouchEvent(e: android.view.MotionEvent): Boolean {
            val d = resources.displayMetrics.density
            if (height < 80f * d) return false
            val hit = hitTest(e.x, e.y)
            when (e.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN -> { downHit = hit; return hit >= 0 }
                android.view.MotionEvent.ACTION_UP -> {
                    if (downHit >= 0 && downHit == hit) {
                        val id = downHit
                        downHit = -1
                        if (id == 0) toggleSound() else setScene(id - 1)
                        return true
                    }
                    downHit = -1
                }
                android.view.MotionEvent.ACTION_CANCEL -> downHit = -1
            }
            return downHit >= 0
        }

        private fun nextAlive(): Int {
            for (i in 0..2) if (alive[i]) return i
            return 0
        }

        /** The chosen Rafale fires first (RWR warning), the JF-17 pops flares, the missile is decoyed, then the JF-17 hits it. */
        private fun startEngage() {
            // random target among the live Rafales
            var n = 0
            for (i in 0..2) if (alive[i]) n++
            if (n > 0) {
                var pick = vr.nextInt(n)
                for (i in 0..2) if (alive[i]) { if (pick == 0) { tg = i; break }; pick-- }
            }
            mvDir = sgn()
            rollDir = sgn()
            rollN = if (vr.nextInt(4) == 0) 2f else 1f
            manKind = vr.nextInt(3)
            manX = sgn()
            manA = 0.09f + vr.nextFloat() * 0.07f
            acx = width * jbx
            acy = height * jby
            evAmp = 0.04f + vr.nextFloat() * 0.05f
            camStyle = vr.nextInt(3)
            camSign = sgn()
            wreckVx = 0.3f + vr.nextFloat() * 1.4f
            wreckG = 0.02f + vr.nextFloat() * 0.03f
            wreckSpin = (2f + vr.nextFloat() * 3f) * sgn()
            bulge = (0.02f + vr.nextFloat() * 0.08f) * sgn()
            arcMul = (0.5f + vr.nextFloat()) * sgn()
            jinkAmp = vr.nextFloat() * 0.05f
            jinkPh = vr.nextFloat() * 6.28f
            if (!alive[tg]) tg = nextAlive()
            shooter = nextShot
            nextShot = 1 - nextShot
            state = 5
            t = 0f
            idle = 0f
            play("radio", 0.5f)
            play("rwr", 0.8f)
        }

        /** Engine bed: loops only while sound is on AND the widget is really on screen (animation running). */
        private fun engineTick() {
            if (!(soundOn && active)) {
                if (engineOn) { sfx.stop("engine"); engineOn = false }
                return
            }
            if (!engineOn) {
                if (!sfx.has("engine")) return
                engFrame++
                if (engFrame % 20 != 0) return
                if (otherAudioPlaying()) return   // somebody else is playing: do not pile on
                sfx.playLoop("engine", 0.2f)
                engineOn = true
                return
            }
            engFrame++
            if (engFrame % 4 == 0) sfx.vol("engine", 0.16f + 0.32f * boost)
        }

        /** S-400 scene clock: the JF-17 runs the SAM gauntlet (100..230 real frames) before the strike clock carries on. */
        private fun mtime(rt: Float): Float =
            if (rt < 100f) rt else if (rt < 230f) 100f + (rt - 100f) * (50f / 130f) else rt - 80f

        /** Tap: afterburner, and (scene I) fire at the next Rafale, (II) replay, (III) break the formation. */
        fun surge() {
            boost = 1f
            when (scene) {
                0 -> {
                    play("burner", 0.45f)
                    if (state == 0) startEngage()
                }
                1 -> if (s2done) { startS400(); play("chime", 0.5f) }
                else -> fpTap()
            }
        }

        override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
            super.onSizeChanged(w, h, ow, oh)
            val r = 16f * resources.displayMetrics.density
            skyPath.reset()
            skyPath.addRoundRect(RectF(0f, 0f, w.toFloat(), h.toFloat()), r, r, Path.Direction.CW)
            skyShader = android.graphics.LinearGradient(
                0f, 0f, 0f, h.toFloat(),
                intArrayOf(Color.rgb(8, 26, 66), Color.rgb(28, 86, 160), Color.rgb(112, 184, 226), Color.rgb(246, 198, 150)),
                floatArrayOf(0f, 0.5f, 0.86f, 1f),
                android.graphics.Shader.TileMode.CLAMP
            )
            val wf = w.toFloat()
            val hf = h.toFloat()
            sunGlow = android.graphics.RadialGradient(wf * 0.14f, hf * 0.3f, hf * 0.55f, Color.argb(120, 255, 236, 190), Color.argb(0, 255, 236, 190), android.graphics.Shader.TileMode.CLAMP)
            vigI = android.graphics.RadialGradient(wf * 0.5f, hf * 0.5f, wf * 0.62f,
                intArrayOf(Color.argb(0, 0, 0, 0), Color.argb(0, 0, 0, 0), Color.argb(130, 0, 0, 0)),
                floatArrayOf(0f, 0.55f, 1f), android.graphics.Shader.TileMode.CLAMP)
            vig = android.graphics.RadialGradient(
                wf * 0.5f, hf * 0.5f, wf * 0.62f,
                intArrayOf(Color.argb(0, 0, 0, 0), Color.argb(0, 0, 0, 0), Color.argb(150, 0, 0, 0)),
                floatArrayOf(0f, 0.5f, 1f), android.graphics.Shader.TileMode.CLAMP
            )
            s2Sky = grad(-30f * resources.displayMetrics.density, hf * 0.78f,
                intArrayOf(Color.rgb(6, 8, 28), Color.rgb(26, 24, 70), Color.rgb(108, 52, 100), Color.rgb(214, 96, 84), Color.rgb(255, 160, 84)),
                floatArrayOf(0f, 0.35f, 0.62f, 0.86f, 1f))
            s2Ground = grad(hf * 0.78f, hf, intArrayOf(Color.rgb(98, 62, 56), Color.rgb(44, 26, 36)), floatArrayOf(0f, 1f))
            fpSky = grad(0f, hf * 0.82f,
                intArrayOf(Color.rgb(24, 16, 64), Color.rgb(92, 36, 108), Color.rgb(222, 92, 84), Color.rgb(255, 164, 92), Color.rgb(255, 206, 130)),
                floatArrayOf(0f, 0.3f, 0.58f, 0.82f, 1f))
            fpGlow = android.graphics.RadialGradient(wf * 0.72f, hf * 0.62f, hf * 0.95f,
                intArrayOf(Color.argb(150, 255, 190, 90), Color.argb(60, 255, 120, 60), Color.argb(0, 255, 100, 60)),
                floatArrayOf(0f, 0.35f, 1f), android.graphics.Shader.TileMode.CLAMP)
            fpSun = android.graphics.RadialGradient(wf * 0.72f, hf * 0.62f, hf * 0.15f,
                intArrayOf(Color.rgb(255, 248, 214), Color.rgb(255, 214, 120), Color.rgb(255, 150, 70)),
                floatArrayOf(0f, 0.6f, 1f), android.graphics.Shader.TileMode.CLAMP)
        }

        // ---- v8: animation + sound only while the widget is really visible on a lit screen ----
        private var active = false
        private var screenOn = true
        private var powerSave = false
        private val visR = android.graphics.Rect()
        private val scrollL = android.view.ViewTreeObserver.OnScrollChangedListener { evalActive() }
        private val layoutL = android.view.ViewTreeObserver.OnGlobalLayoutListener { evalActive() }

        private fun onScreen(): Boolean {
            if (!isAttachedToWindow || !isShown || windowVisibility != View.VISIBLE || width <= 0 || height <= 0) return false
            if (!getGlobalVisibleRect(visR)) return false
            return visR.height() * 2 >= height && visR.width() * 2 >= width
        }

        private fun evalActive() {
            val a = screenOn && onScreen()
            if (a == active) return
            active = a
            if (a) startAnim() else stopAnim()
        }

        override fun onWindowVisibilityChanged(visibility: Int) {
            super.onWindowVisibilityChanged(visibility)
            if (isAttachedToWindow) evalActive()
        }

        override fun onVisibilityChanged(changedView: View, visibility: Int) {
            super.onVisibilityChanged(changedView, visibility)
            if (isAttachedToWindow) evalActive()
        }

        override fun onScreenStateChanged(screenState: Int) {
            super.onScreenStateChanged(screenState)
            screenOn = screenState == View.SCREEN_STATE_ON
            if (isAttachedToWindow) evalActive()
        }

        /** 60 fps only while something is happening; idle ambience runs at ~30 fps (~20 in battery saver). */
        private fun frameGap(busy: Boolean): Long =
            if (busy) (if (powerSave) 28000000L else 14000000L) else (if (powerSave) 45000000L else 28000000L)

        private fun stopAnim() {
            anim?.cancel()
            anim = null
            lastNs = 0L
            engineOn = false
            sfx.release()
        }

        override fun onAttachedToWindow() {
            super.onAttachedToWindow()
            val pm = context.getSystemService(Context.POWER_SERVICE) as? android.os.PowerManager
            screenOn = pm?.isInteractive ?: true
            viewTreeObserver.addOnScrollChangedListener(scrollL)
            viewTreeObserver.addOnGlobalLayoutListener(layoutL)
            evalActive()
        }

        private fun startAnim() {
            anim?.cancel()
            lastNs = 0L
            powerSave = (context.getSystemService(Context.POWER_SERVICE) as? android.os.PowerManager)?.isPowerSaveMode ?: false
            if (soundOn) sfx.prepare()
            anim = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 1000
                repeatCount = ValueAnimator.INFINITE
                interpolator = android.view.animation.LinearInterpolator()
                addUpdateListener {
                    val now = System.nanoTime()
                    val busy = boost > 0.02f || when (scene) { 0 -> state != 0; 1 -> !s2done; else -> fpTimer > 0f }
                    if (lastNs != 0L && now - lastNs < frameGap(busy)) return@addUpdateListener
                    val sd = when (scene) {
                        0 -> if (state == 1 && t > 30f) 0.35f else if (state == 2 && t < 12f) 0.5f else if (state == 5 && t > 52f && t < 66f) 0.55f else 1f // slow-mo at impact
                        1 -> if (mtime(s2t) in 288f..332f) 0.35f else 1f
                        else -> 1f
                    }
                    val dt = (if (lastNs == 0L) 1f else Math.min(3f, (now - lastNs) / 16666667f)) * sd
                    lastNs = now
                    phase += (0.0035f + boost * 0.02f) * dt
                    boost = Math.max(0f, boost - 0.014f * dt)
                    val kl = Math.min(1f, 0.02f * dt)
                    for (i in 0..2) {
                        slotX[i] += (slotXt[i] - slotX[i]) * kl
                        slotY[i] += (slotYt[i] - slotY[i]) * kl
                        slotS[i] += (slotSt[i] - slotS[i]) * kl
                    }
                    jbx += (jbxT - jbx) * kl; jby += (jbyT - jby) * kl
                    wmx += (wmxT - wmx) * kl; wmy += (wmyT - wmy) * kl
                    if (state == 1 || state == 5) jink += (jinkAmp * sinf(t * 0.15f + jinkPh) - jink) * Math.min(1f, 0.1f * dt)
                    else if (state != 2) jink += (0f - jink) * Math.min(1f, 0.05f * dt)
                    when (state) {
                        0 -> { idle += dt }
                        5 -> {
                            val t0 = t
                            t += dt
                            if (t0 < 16f && t >= 16f) {
                                play("flare", 0.9f)
                                jetPose(16f, width.toFloat(), height.toFloat())
                                acx = width * jbx + pOx
                                acy = height * jby + pOy
                            }
                            if (t0 < 60f && t >= 60f) { play("pop", 0.9f); play("crack1", 0.6f) }
                            if (t >= 78f) { state = 1; t = 0f; play("radio", 0.5f); play("launch"); play("lock", 0.6f) }
                        }
                        1 -> { t += dt; if (t >= 40f) { state = 2; t = 0f; alive[tg] = false; kills++; sfx.stop("lock"); play("boom"); play("whistle") } }
                        2 -> { t += dt; if (t >= 90f) {
                            if (kills >= 3) { state = 3; t = 0f; for (i in 0..2) alive[i] = true; kills = 0; tg = 0; rollSlots(true, false); play("flyby", 0.5f) }
                            else { state = 0; t = 0f; idle = 0f; tg = nextAlive(); rollSlots(false, false) }
                        } }
                        3 -> { t += dt; if (t >= 95f) { state = 0; t = 0f; idle = 0f } }
                    }
                    if (scene == 1) stepS400(dt) else if (scene == 2) stepFly(dt)
                    engineTick()
                    invalidate()
                }
                start()
            }
        }

        override fun onDetachedFromWindow() {
            try {
                if (viewTreeObserver.isAlive) {
                    viewTreeObserver.removeOnScrollChangedListener(scrollL)
                    viewTreeObserver.removeOnGlobalLayoutListener(layoutL)
                }
            } catch (_: Throwable) {}
            active = false
            stopAnim()
            super.onDetachedFromWindow()
        }

        private fun lin(x0: Float, y0: Float, x1: Float, y1: Float, a: Int, b: Int) =
            android.graphics.LinearGradient(x0, y0, x1, y1, a, b, android.graphics.Shader.TileMode.CLAMP)

        // ===================== shared helpers =====================
        private val rnd = java.util.Random(5)
        private val grainRnd = java.util.Random(9)
        private fun rf() = rnd.nextFloat()
        private fun sinf(x: Float) = Math.sin(x.toDouble()).toFloat()
        private fun cosf(x: Float) = Math.cos(x.toDouble()).toFloat()
        private fun c01(x: Float) = if (x < 0f) 0f else if (x > 1f) 1f else x
        private fun ease(x: Float): Float { val u = c01(x); return u * u * (3f - 2f * u) }
        private fun lerp(a: Float, b: Float, u: Float) = a + (b - a) * u
        private fun al(f: Float, max: Int): Int = (c01(f) * max).toInt()

        private fun grad(y0: Float, y1: Float, cols: IntArray, pos: FloatArray): android.graphics.Shader =
            android.graphics.LinearGradient(0f, y0, 0f, y1, cols, pos, android.graphics.Shader.TileMode.CLAMP)

        private fun setScene(n: Int) {
            if (n == scene) return
            scene = n
            state = 0; t = 0f; idle = 0f
            sfx.stop("lock"); sfx.stop("rwr")
            if (soundOn) sfx.prepare()
            if (n == 1) startS400()
            if (n == 2) { fpTimer = 0f; fpRandom(true) }
            play("chime", 0.5f)
            invalidate()
        }

        private fun startS400() {
            s2t = 0f; s2done = false; shakeAmp = 0f
            for (i in 0 until NP) plife[i] = 0f
            for (i in rkl.indices) rkl[i] = 0f
            for (i in 0..2) icst[i] = 0
            for (i in 0..7) fcl[i] = 0f
            flNext = 0
            sRoll = sgn()
            camSign = sgn()
            s2jy = 0.28f + vr.nextFloat() * 0.14f
            s2dir = sgn()
            for (i in 0..2) salvoKind[i] = vr.nextInt(3)
            for (i in 0..4) vxs[i] = vxs0[i] + (vr.nextFloat() - 0.5f) * 0.07f
            for (i in 2 downTo 1) { val j = vr.nextInt(i + 1); val tmpv = ivh[i]; ivh[i] = ivh[j]; ivh[j] = tmpv }
        }

        /** Dots (bottom right) to switch scene + sound icon (top right). */
        private fun drawControls(c: Canvas, w: Float, h: Float, d: Float, hc: Int, hcDim: Int) {
            val m = 9f * d
            val ix = w - 36f * d
            val iy = m + 6f * d
            sL = ix - 16f * d; sR = ix + 16f * d; sT = 0f; sB = iy + 16f * d
            paint.style = Paint.Style.FILL
            paint.color = if (soundOn) hc else hcDim
            rect.set(ix - 7f * d, iy - 2.5f * d, ix - 3.5f * d, iy + 2.5f * d)
            c.drawRect(rect, paint)
            tmp.reset()
            tmp.moveTo(ix - 3.5f * d, iy - 2.5f * d); tmp.lineTo(ix + 1f * d, iy - 6f * d)
            tmp.lineTo(ix + 1f * d, iy + 6f * d); tmp.lineTo(ix - 3.5f * d, iy + 2.5f * d); tmp.close()
            c.drawPath(tmp, paint)
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 1.1f * d
            if (soundOn) {
                rect.set(ix - 2f * d, iy - 4f * d, ix + 4f * d, iy + 4f * d)
                c.drawArc(rect, -50f, 100f, false, paint)
                rect.set(ix - 3f * d, iy - 8f * d, ix + 8f * d, iy + 8f * d)
                c.drawArc(rect, -50f, 100f, false, paint)
            } else {
                c.drawLine(ix + 3f * d, iy - 3.5f * d, ix + 9f * d, iy + 3.5f * d, paint)
                c.drawLine(ix + 9f * d, iy - 3.5f * d, ix + 3f * d, iy + 3.5f * d, paint)
            }
            dotY = h - m - 3f * d
            for (i in 0..2) {
                dotX[i] = w - m - 10f * d - (2 - i) * 15f * d
                paint.style = if (i == scene) Paint.Style.FILL else Paint.Style.STROKE
                paint.strokeWidth = 1.1f * d
                paint.color = if (i == scene) hc else hcDim
                c.drawCircle(dotX[i], dotY, 3.4f * d, paint)
            }
            paint.style = Paint.Style.FILL
        }

        private fun drawText(c: Canvas, s: String, x: Float, y: Float, size: Float, color: Int, align: Paint.Align, spacing: Float = 0f) {
            paint.style = Paint.Style.FILL
            paint.typeface = Typeface.MONOSPACE
            paint.textSize = size
            paint.textAlign = align
            paint.letterSpacing = spacing
            paint.color = color
            c.drawText(s, x, y, paint)
            paint.letterSpacing = 0f
            paint.textAlign = Paint.Align.LEFT
            paint.typeface = Typeface.DEFAULT
        }

        /** Film look: vignette, grain, colour grade, letterbox bars. */
        private fun cinematicOverlay(c: Canvas, w: Float, h: Float, d: Float, bar: Float, gradeTop: Int, gradeBot: Int) {
            paint.style = Paint.Style.FILL
            if (cgH != h || cgTop != gradeTop || cgBot != gradeBot) {
                cgH = h; cgTop = gradeTop; cgBot = gradeBot
                cgTopS = grad(0f, h * 0.55f, intArrayOf(gradeTop, 0), floatArrayOf(0f, 1f))
                cgBotS = grad(h * 0.45f, h, intArrayOf(0, gradeBot), floatArrayOf(0f, 1f))
            }
            paint.shader = cgTopS
            c.drawRect(0f, 0f, w, h * 0.55f, paint)
            paint.shader = cgBotS
            c.drawRect(0f, h * 0.45f, w, h, paint)
            paint.shader = vig
            c.drawRect(0f, 0f, w, h, paint)
            paint.shader = null
            for (i in 0 until 42) {
                val gx = grainRnd.nextFloat() * w
                val gy = grainRnd.nextFloat() * h
                paint.color = if (i % 3 == 0) Color.argb(30, 0, 0, 0) else Color.argb(26, 255, 255, 255)
                c.drawRect(gx, gy, gx + 1.3f * d, gy + 1.3f * d, paint)
            }
            paint.color = Color.BLACK
            c.drawRect(0f, 0f, w, bar, paint)
            c.drawRect(0f, h - bar, w, h, paint)
        }

        // ===================== SCENE II : S-400 strike =====================
        private fun jetX(tt: Float, w: Float) =
            w * (if (tt < 102f) -0.16f + 0.30f * ease((tt - 78f) / 24f) else 0.14f + 0.18f * (tt - 102f) / 98f)
        private fun jetY(tt: Float, h: Float) = h * s2jy + sinf(tt * 0.03f) * h * 0.01f

        /** 0..1 bump around each flare salvo: the JF-17 dips into a break turn. */
        private fun evade01(rt: Float): Float {
            var e = 0f
            for (i in 0..2) {
                val x = rt - (salvoAt[i] - 8f)
                if (x > 0f && x < 34f) e = Math.max(e, sinf(3.14159f * x / 34f))
            }
            return e
        }

        private fun evIdx(rt: Float): Int {
            for (i in 0..2) {
                val x = rt - (salvoAt[i] - 8f)
                if (x > 0f && x < 34f) return i
            }
            return -1
        }
        private fun evU(rt: Float, i: Int) = (rt - (salvoAt[i] - 8f)) / 34f

        /** Roll angle (rad) during each flare salvo (kind 0 single roll, 1 loop = no roll, 2 double roll). */
        private fun evRoll(rt: Float): Float {
            val i = evIdx(rt)
            if (i < 0) return 0f
            val e = ease(evU(rt, i))
            return when (salvoKind[i]) { 1 -> 0f; 2 -> 12.5664f * sRoll * e; else -> 6.2832f * sRoll * e }
        }
        private fun evLoopDeg(rt: Float): Float {
            val i = evIdx(rt)
            if (i < 0 || salvoKind[i] != 1) return 0f
            return 360f * s2dir * ease(evU(rt, i))
        }
        private fun evOffX(rt: Float, h: Float): Float {
            val i = evIdx(rt)
            if (i < 0 || salvoKind[i] != 1) return 0f
            return h * 0.13f * sinf(6.2832f * ease(evU(rt, i)))
        }
        private fun evOffY(rt: Float, h: Float): Float {
            val i = evIdx(rt)
            if (i < 0) return 0f
            val u = evU(rt, i)
            return if (salvoKind[i] == 1) s2dir * h * 0.13f * (1f - cosf(6.2832f * ease(u))) else s2dir * h * 0.07f * sinf(3.14159f * u)
        }
        private fun evScale(rt: Float): Float {
            val i = evIdx(rt)
            if (i < 0 || salvoKind[i] != 1) return 1f
            return 1f - 0.4f * sinf(3.14159f * evU(rt, i))
        }

        private fun releaseFlares(x: Float, y: Float, len: Float, k: Float) {
            for (n in 0 until 3) {
                val i = flNext
                flNext = (flNext + 1) % 8
                fcx[i] = x - len * 0.30f
                fcy[i] = y + len * 0.06f
                fcvx[i] = -k * (1.1f + rf() * 0.8f)
                fcvy[i] = k * (0.5f + rf() * 1.0f)
                fcl[i] = 70f
            }
        }

        private fun detonate(n: Int, k: Float) {
            val x = icx[n]
            val y = icy[n]
            for (q in 0 until 12) {
                val a = rf() * 6.2832f
                val sp = k * (0.8f + rf() * 2.4f)
                spawn(2, x, y, cosf(a) * sp, sinf(a) * sp, k * (1.2f + rf()), 22f + rf() * 12f)
            }
            for (q in 0 until 3) spawn(1, x, y, (rf() - 0.5f) * k, (rf() - 0.5f) * k, k * (6f + rf() * 5f), 20f)
            spawn(0, x, y, 0f, -k * 0.2f, k * 8f, 70f)
            shakeAmp = Math.max(shakeAmp, 3f * resources.displayMetrics.density)
            play("pop", 0.8f)
        }

        private fun spawn(type: Int, x: Float, y: Float, vx: Float, vy: Float, size: Float, life: Float) {
            val i = pNext
            pNext = (pNext + 1) % NP
            ptype[i] = type; ptx[i] = x; pty[i] = y; pvxs[i] = vx; pvy[i] = vy; psz[i] = size; plife[i] = life; pmax[i] = life
        }

        private fun launchRocket(x: Float, y: Float, k: Float, delay: Float) {
            for (i in rkl.indices) {
                if (rkl[i] > 0f) continue
                val a = -1.5708f + (rf() - 0.5f) * 1.0f
                val sp = k * (3.0f + rf() * 2.0f)
                rkx[i] = x; rky[i] = y; rkvxs[i] = cosf(a) * sp; rkvy[i] = sinf(a) * sp
                rkl[i] = 40f + rf() * 34f
                rkd[i] = delay
                return
            }
        }

        private fun burst(i: Int, k: Float) {
            val x = rkx[i]
            val y = rky[i]
            for (n in 0 until 14) {
                val a = n * 0.4488f + rf() * 0.3f
                val sp = k * (1.5f + rf() * 2.5f)
                spawn(2, x, y, cosf(a) * sp, sinf(a) * sp, k * (1.3f + rf()), 26f + rf() * 14f)
            }
            for (n in 0 until 3) spawn(1, x, y, (rf() - 0.5f) * k, (rf() - 0.5f) * k, k * (5f + rf() * 4f), 22f)
            spawn(0, x, y, 0f, -k * 0.4f, k * 8f, 90f)
            shakeAmp = Math.max(shakeAmp, 2.5f * resources.displayMetrics.density)
            play(if (rf() < 0.34f) "crack1" else if (rf() < 0.5f) "crack2" else "crack3", 0.45f)
        }

        private fun explode(i: Int, w: Float, gy: Float, k: Float) {
            val primary = i == 2
            val x = w * vxs[i]
            val y = gy - 16f * k
            val sz = if (primary) 1.45f else 1f
            for (n in 0 until (if (primary) 36 else 22)) {
                val a = rf() * 6.2832f
                val sp = k * (0.6f + rf() * 3.0f) * sz
                spawn(1, x, y, cosf(a) * sp, sinf(a) * sp - k * 0.9f, k * (5f + rf() * 8f) * sz, 26f + rf() * 30f)
            }
            for (n in 0 until 10) {
                spawn(0, x + (rf() - 0.5f) * k * 26f, y - rf() * k * 10f, (rf() - 0.5f) * k * 0.8f, -k * (0.5f + rf() * 1.3f), k * (8f + rf() * 9f) * sz, 110f + rf() * 90f)
            }
            for (n in 0 until 24) {
                val a = rf() * 6.2832f
                val sp = k * (1.8f + rf() * 5f) * sz
                spawn(2, x, y, cosf(a) * sp, sinf(a) * sp - k * 2f, k * (1.1f + rf() * 1.5f), 34f + rf() * 30f)
            }
            for (n in 0 until 8) {
                val a = -3.14159f * (0.15f + rf() * 0.7f)
                val sp = k * (2f + rf() * 4f) * sz
                spawn(3, x, y, cosf(a) * sp, sinf(a) * sp, k * (1.2f + rf() * 2.2f), 80f)
            }
            shakeAmp = (if (primary) 12f else 5.5f) * resources.displayMetrics.density
            if (vKind[i] == 0) {
                val cnt = if (primary) 2 else 3
                for (n in 0 until cnt) launchRocket(x, gy - 40f * k, k, 6f + n * 10f + rf() * 8f)
            }
            if (primary) { play("cinehit", 1f); play("boom", 0.9f) }
            else play(if (i == 3) "crack1" else if (i == 4) "boom" else "crack3", if (i == 4) 0.55f else 0.85f)
        }

        private fun missilePos(u: Float, w: Float, h: Float, gy: Float, k: Float) {
            val x0 = jetX(200f, w) + w * 0.05f
            val y0 = jetY(200f, h) + h * 0.02f
            val x2 = w * vxs[2]
            val y2 = gy - 22f * k
            val x1 = x0 + (x2 - x0) * 0.55f
            val y1 = y0 - h * 0.04f
            fun bez(a: Float, b: Float, e: Float, s: Float) = (1f - s) * (1f - s) * a + 2f * (1f - s) * s * b + s * s * e
            val e1 = u * (0.35f + 0.65f * u)
            val u2 = Math.min(1f, u + 0.02f)
            val e2 = u2 * (0.35f + 0.65f * u2)
            mpx = bez(x0, x1, x2, e1); mpy = bez(y0, y1, y2, e1)
            mpa = Math.atan2((bez(y0, y1, y2, e2) - mpy).toDouble(), (bez(x0, x1, x2, e2) - mpx).toDouble()).toFloat()
        }

        private fun stepS400(dt: Float) {
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f) return
            val k = w / 340f
            val gy = h * 0.78f
            val r0 = s2t
            s2t += dt
            val r1 = s2t
            val t0 = mtime(r0)
            val t1 = mtime(r1)
            // ---- air defence: SAM launches, flares, interceptors fooled by the decoys ----
            val jx0 = jetX(t1, w) + evOffX(r1, h)
            val jy0 = jetY(t1, h) + evOffY(r1, h)
            val jlen = w * 0.20f
            for (n in 0..2) {
                if (r0 < ilaunch[n] && r1 >= ilaunch[n]) {
                    icx[n] = w * vxs[ivh[n]] - 8f * k
                    icy[n] = gy - 60f * k
                    ica[n] = -1.26f
                    icage[n] = 0f
                    icst[n] = 1
                    play("launch", 0.7f)
                    if (n == 0) { play("rwr", 0.8f); play("radio", 0.5f) }
                    for (q in 0 until 6) spawn(1, icx[n], icy[n], (rf() - 0.5f) * k, rf() * k * 0.8f, k * (3f + rf() * 3f), 14f)
                    for (q in 0 until 5) spawn(5, icx[n], icy[n], (rf() - 0.5f) * k * 0.6f, -rf() * k * 0.4f, k * (5f + rf() * 4f), 60f + rf() * 30f)
                }
            }
            for (sI in 0..2) if (r0 < salvoAt[sI] && r1 >= salvoAt[sI]) { releaseFlares(jx0, jy0, jlen, k); play("flare", 0.9f) }
            for (q in 0 until 8) {
                if (fcl[q] <= 0f) continue
                fcl[q] -= dt
                fcx[q] += fcvx[q] * dt
                fcy[q] += fcvy[q] * dt
                fcvx[q] *= 0.985f
                fcvy[q] += 0.02f * k * dt
                if (rf() < 0.8f * dt) spawn(5, fcx[q], fcy[q], 0f, 0f, k * (1.6f + rf()), 34f)
            }
            for (n in 0..2) {
                if (icst[n] != 1) continue
                icage[n] += dt
                val age = icage[n]
                var tx = jx0 + jlen * 0.12f
                var ty = jy0
                var decoyed = false
                if (r1 >= ilaunch[n] + 28f) {
                    var best = -1
                    var bl = 0f
                    for (q in 0 until 8) if (fcl[q] > bl) { bl = fcl[q]; best = q }
                    if (best >= 0) { tx = fcx[best]; ty = fcy[best]; decoyed = true }
                }
                val des = Math.atan2((ty - icy[n]).toDouble(), (tx - icx[n]).toDouble()).toFloat()
                var da = des - ica[n]
                while (da > 3.14159f) da -= 6.28318f
                while (da < -3.14159f) da += 6.28318f
                val turn = 0.075f * dt
                ica[n] += if (da > turn) turn else if (da < -turn) -turn else da
                val sp = k * (1.4f + Math.min(2.6f, age * 0.12f))
                icx[n] += cosf(ica[n]) * sp * dt
                icy[n] += sinf(ica[n]) * sp * dt
                if (rf() < 0.85f) spawn(5, icx[n] - cosf(ica[n]) * k * 5f, icy[n] - sinf(ica[n]) * k * 5f, 0f, 0f, k * (1.6f + rf()), 40f)
                spawn(1, icx[n] - cosf(ica[n]) * k * 4f, icy[n] - sinf(ica[n]) * k * 4f, 0f, 0f, k * 1.6f, 6f)
                val ddx = tx - icx[n]
                val ddy = ty - icy[n]
                if ((decoyed && ddx * ddx + ddy * ddy < 49f * k * k) || age > 84f) { icst[n] = 2; detonate(n, k) }
            }
            // sound + event cues
            if (t0 < 3f && t1 >= 3f) play("radar", 0.6f)
            if (t0 < 92f && t1 >= 92f) play("flyby", 0.45f)
            if (t0 < 150f && t1 >= 150f) play("lock", 0.8f)
            if (t0 < 202f && t1 >= 202f) { play("launch", 0.8f); play("riser", 0.9f) }
            if (t0 < 330f && t1 >= 330f) play("rumble", 0.7f)
            if (t0 < 452f && t1 >= 452f) { play("flyby", 1f); play("burner", 0.7f) }
            if (t0 < 548f && t1 >= 548f) play("chime", 0.8f)
            if (t1 >= 650f) s2done = true
            for (i in 0..4) if (t0 < vHit[i] && t1 >= vHit[i]) explode(i, w, gy, k)
            // missile in flight + its trail
            if (t1 >= 200f && t1 < 290f) {
                missilePos(c01((t1 - 200f) / 90f), w, h, gy, k)
                spawn(0, mpx - cosf(mpa) * k * 6f, mpy - sinf(mpa) * k * 6f, 0f, 0f, k * (2.2f + rf() * 1.2f), 46f)
                spawn(1, mpx - cosf(mpa) * k * 8f, mpy - sinf(mpa) * k * 8f, 0f, 0f, k * 2.4f, 8f)
            }
            // cooking-off rockets
            for (i in rkl.indices) {
                if (rkl[i] <= 0f) continue
                if (rkd[i] > 0f) {
                    rkd[i] -= dt
                    if (rkd[i] <= 0f) play("launch", 0.4f)
                    continue
                }
                rkx[i] += rkvxs[i] * dt; rky[i] += rkvy[i] * dt; rkvy[i] += 0.02f * k * dt
                rkl[i] -= dt
                spawn(0, rkx[i], rky[i], 0f, 0f, k * (1.6f + rf()), 36f)
                if (rf() < 0.6f) spawn(2, rkx[i], rky[i], (rf() - 0.5f) * k, rf() * k, k * 1.2f, 12f)
                if (rkl[i] <= 0f) burst(i, k)
            }
            // fires + smoke columns on destroyed vehicles
            for (i in 0..4) {
                val since = t1 - vHit[i]
                if (since < 0f) continue
                val x = w * vxs[i]
                val inten = if (since < 200f) 1f else Math.max(0.35f, 1f - (since - 200f) / 400f)
                if (rf() < 0.55f * inten * dt) spawn(1, x + (rf() - 0.5f) * k * 30f, gy - k * (10f + rf() * 16f), (rf() - 0.5f) * k * 0.5f, -k * (0.5f + rf() * 0.9f), k * (4f + rf() * 5f), 26f + rf() * 20f)
                if (rf() < 0.28f * dt) spawn(0, x + (rf() - 0.5f) * k * 24f, gy - k * (24f + rf() * 10f), (rf() - 0.2f) * k * 0.5f, -k * (0.6f + rf() * 0.6f), k * (6f + rf() * 5f), 120f + rf() * 80f)
                if (rf() < 0.1f * dt) spawn(4, x + (rf() - 0.5f) * k * 20f, gy - k * 20f, (rf() - 0.5f) * k * 1.2f, -k * (1.2f + rf() * 1.6f), k * 1.1f, 60f + rf() * 40f)
            }
            // particles
            val damp = Math.pow(0.985, dt.toDouble()).toFloat()
            for (i in 0 until NP) {
                if (plife[i] <= 0f) continue
                plife[i] -= dt
                ptx[i] += pvxs[i] * dt; pty[i] += pvy[i] * dt
                when (ptype[i]) {
                    0 -> { pvxs[i] *= damp; pvy[i] = pvy[i] * damp - 0.004f * k * dt }
                    1 -> { pvxs[i] *= 0.97f; pvy[i] -= 0.012f * k * dt }
                    2 -> pvy[i] += 0.16f * k * dt
                    3 -> pvy[i] += 0.22f * k * dt
                    else -> { pvy[i] += 0.02f * k * dt; pvxs[i] *= damp }
                }
                if ((ptype[i] == 2 || ptype[i] == 3) && pty[i] > gy + 4f * k) {
                    pty[i] = gy + 4f * k; pvy[i] *= -0.3f; pvxs[i] *= 0.6f
                }
            }
            shakeAmp *= Math.pow(0.93, dt.toDouble()).toFloat()
        }

        private fun soot(r: Int, g: Int, b: Int, f: Float): Int =
            Color.rgb((r + (28 - r) * f).toInt(), (g + (26 - g) * f).toInt(), (b + (24 - b) * f).toInt())

        /** One S-400 vehicle at x on the ground. kind 0 = launcher, 1 = radar, 2 = command post. since < 0 = intact. */
        private fun drawVehicle(c: Canvas, x: Float, gy: Float, k: Float, kind: Int, since: Float, idx: Int) {
            val dead = c01(since / 25f)
            val burning = since >= 0f
            c.save()
            c.translate(x, gy)
            c.scale(k, k)
            if (burning) c.rotate(-2.5f * dead)
            paint.style = Paint.Style.FILL
            paint.shader = null
            // ground shadow
            paint.color = Color.argb(80, 0, 0, 0)
            rect.set(-32f, -2.5f, 34f, 2.5f)
            c.drawOval(rect, paint)
            // chassis + wheels
            paint.color = soot(48, 56, 38, dead)
            rect.set(-28f, -13f, 22f, -7f)
            c.drawRect(rect, paint)
            for (i in 0..3) {
                val wx = when (i) { 0 -> -20f; 1 -> -9f; 2 -> 4f; else -> 15f }
                paint.color = Color.rgb(22, 22, 24)
                c.drawCircle(wx, -5.4f, 5.4f, paint)
                paint.color = soot(78, 80, 82, dead)
                c.drawCircle(wx, -5.4f, 2.2f, paint)
            }
            // cab
            tmp.reset()
            tmp.moveTo(19f, -7f); tmp.lineTo(19f, -20f); tmp.lineTo(24.5f, -23f); tmp.lineTo(30f, -18f); tmp.lineTo(30f, -7f); tmp.close()
            paint.color = soot(76, 90, 56, dead)
            c.drawPath(tmp, paint)
            tmp.reset()
            tmp.moveTo(22f, -20.5f); tmp.lineTo(25f, -21.8f); tmp.lineTo(28.5f, -18f); tmp.lineTo(22f, -18f); tmp.close()
            paint.color = soot(120, 150, 170, dead)
            c.drawPath(tmp, paint)
            when (kind) {
                0 -> {
                    paint.color = soot(40, 46, 32, dead)
                    rect.set(-28f, -17f, 19f, -13f)
                    c.drawRect(rect, paint)
                    val elev = if (!burning) 72f else 72f - 42f * ease(since / 32f)
                    c.save()
                    c.translate(-22f, -16f)
                    c.rotate(-elev)
                    paint.color = soot(84, 98, 62, dead)
                    rect.set(0f, -4.6f, 46f, 4.6f)
                    c.drawRoundRect(rect, 2f, 2f, paint)
                    paint.color = soot(118, 132, 92, dead)
                    rect.set(0f, -4.6f, 46f, -2.6f)
                    c.drawRoundRect(rect, 1f, 1f, paint)
                    paint.color = soot(38, 42, 30, dead)
                    rect.set(43f, -4.8f, 46.6f, 4.8f)
                    c.drawRect(rect, paint)
                    for (b in 1..3) {
                        rect.set(b * 11f, -4.6f, b * 11f + 1.2f, 4.6f)
                        c.drawRect(rect, paint)
                    }
                    c.restore()
                    paint.color = soot(36, 40, 28, dead)
                    c.drawCircle(-22f, -16f, 2.2f, paint)
                }
                1 -> {
                    paint.color = soot(40, 46, 32, dead)
                    rect.set(-28f, -17f, 19f, -13f)
                    c.drawRect(rect, paint)
                    rect.set(-16f, -30f, -11f, -17f)
                    c.drawRect(rect, paint)
                    val tilt = if (!burning) -12f else -12f - 58f * ease(since / 34f)
                    c.save()
                    c.translate(-13f, -30f)
                    c.rotate(tilt)
                    paint.color = soot(112, 122, 102, dead)
                    rect.set(-3.2f, -27f, 3.2f, 1f)
                    c.drawRoundRect(rect, 1f, 1f, paint)
                    paint.color = soot(52, 58, 48, dead)
                    for (b in 0..4) {
                        rect.set(-3.2f, -25f + b * 5.2f, 3.2f, -24f + b * 5.2f)
                        c.drawRect(rect, paint)
                    }
                    c.restore()
                    if (!burning && ((phase * 160f).toInt() % 2 == 0)) {
                        paint.color = Color.rgb(255, 70, 60)
                        c.drawCircle(-13f, -32f, 1.4f, paint)
                    }
                }
                else -> {
                    paint.color = soot(70, 82, 52, dead)
                    rect.set(-26f, -33f, 14f, -12f)
                    c.drawRoundRect(rect, 1.5f, 1.5f, paint)
                    paint.color = soot(48, 56, 38, dead)
                    rect.set(-27f, -35f, 15f, -33f)
                    c.drawRect(rect, paint)
                    paint.color = soot(54, 64, 40, dead)
                    rect.set(-20f, -29f, -8f, -20f)
                    c.drawRect(rect, paint)
                    paint.color = if (burning) Color.rgb(20, 20, 20) else Color.rgb(255, 214, 130)
                    rect.set(2f, -29f, 9f, -23f)
                    c.drawRect(rect, paint)
                    paint.style = Paint.Style.STROKE
                    paint.strokeWidth = 0.9f
                    paint.color = soot(40, 46, 32, dead)
                    c.drawLine(-6f, -35f, -6f, -54f, paint)
                    c.drawLine(-10f, -48f, -2f, -48f, paint)
                    paint.style = Paint.Style.FILL
                }
            }
            // outline hint
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 0.6f
            paint.color = Color.argb(110, 10, 14, 8)
            rect.set(-28f, -13f, 22f, -7f)
            c.drawRect(rect, paint)
            paint.style = Paint.Style.FILL
            // fire glow on the wreck
            if (burning) {
                val g = (1f - Math.min(1f, since / 500f) * 0.4f) * (0.75f + 0.25f * sinf(phase * 500f + idx))
                paint.color = Color.argb((70 * g).toInt(), 255, 120, 40)
                c.drawCircle(0f, -14f, 38f, paint)
                paint.color = Color.argb((80 * g).toInt(), 255, 170, 60)
                c.drawCircle(0f, -12f, 22f, paint)
                paint.color = Color.argb((60 * g).toInt(), 255, 110, 30)
                rect.set(-60f, -3f, 60f, 6f)
                c.drawOval(rect, paint)
            }
            c.restore()
        }

        private fun drawS400World(c: Canvas, w: Float, h: Float, d: Float, k: Float, gy: Float, tt: Float, rt: Float) {
            paint.style = Paint.Style.FILL
            paint.shader = s2Sky
            c.drawRect(-30f * d, -30f * d, w + 30f * d, gy + 2f, paint)
            paint.shader = android.graphics.RadialGradient(w * 0.08f, gy, w * 0.75f, Color.argb(170, 255, 150, 70), Color.argb(0, 255, 150, 70), android.graphics.Shader.TileMode.CLAMP)
            c.drawRect(-30f * d, -30f * d, w + 30f * d, gy + 2f, paint)
            paint.shader = null
            // stars
            for (i in 0 until 28) {
                val sx = ((sinf(i * 12.9898f) * 43758.55f) % 1f + 1f) % 1f * w
                val sy = ((sinf(i * 78.233f) * 24634.63f) % 1f + 1f) % 1f * gy * 0.6f
                val tw = 0.5f + 0.5f * sinf(phase * 300f + i * 1.7f)
                paint.color = Color.argb((40 + 90 * tw).toInt(), 255, 244, 230)
                c.drawCircle(sx, sy, (0.5f + (i % 3) * 0.3f) * d, paint)
            }
            // moon
            paint.color = Color.argb(34, 255, 240, 220)
            c.drawCircle(w * 0.80f, h * 0.20f, 14f * k, paint)
            paint.color = Color.argb(230, 244, 238, 224)
            c.drawCircle(w * 0.80f, h * 0.20f, 6.5f * k, paint)
            // mountains
            for (layer in 0..1) {
                val amp = h * (if (layer == 0) 0.15f else 0.075f)
                val base = gy + 1f
                hills.reset()
                hills.moveTo(-10f * d, gy + 4f)
                var x = -10f * d
                while (x <= w + 10f * d) {
                    val a = x / w * (if (layer == 0) 7f else 12f) + layer * 2f
                    hills.lineTo(x, base - amp * (0.4f + 0.35f * sinf(a) + 0.25f * sinf(a * 2.3f + 1f)))
                    x += 7f * d
                }
                hills.lineTo(w + 10f * d, gy + 4f)
                hills.close()
                paint.color = if (layer == 0) Color.rgb(64, 34, 78) else Color.rgb(42, 22, 52)
                c.drawPath(hills, paint)
            }
            // ground
            paint.shader = s2Ground
            c.drawRect(-30f * d, gy, w + 30f * d, h + 40f * d, paint)
            paint.shader = null
            paint.color = Color.argb(60, 255, 150, 90)
            c.drawRect(-30f * d, gy, w + 30f * d, gy + 1.2f * d, paint)
            // rocks
            for (i in 0 until 9) {
                val rx0 = ((sinf(i * 4.1f) * 9137.3f) % 1f + 1f) % 1f * w
                val ry0 = gy + (4f + ((sinf(i * 7.7f) * 5123.1f) % 1f + 1f) % 1f * (h * 0.11f))
                paint.color = Color.argb(150, 26, 16, 26)
                rect.set(rx0, ry0, rx0 + (4f + (i % 3) * 3f) * k, ry0 + 2.5f * k)
                c.drawOval(rect, paint)
            }
            // berms behind the vehicles
            paint.color = Color.argb(150, 58, 36, 44)
            for (i in 0..4) {
                rect.set(w * vxs[i] - 38f * k, gy - 6f * k, w * vxs[i] + 38f * k, gy + 3f * k)
                c.drawOval(rect, paint)
            }
            // radar beam while the radar is alive
            if (tt < vHit[1]) {
                val px0 = w * vxs[1] - 13f * k
                val py0 = gy - 44f * k
                val a = (-50f + 32f * sinf(tt * 0.045f)) * 0.017453f
                val da = 0.13f
                val len = 150f * k
                tmp.reset()
                tmp.moveTo(px0, py0)
                tmp.lineTo(px0 + len * cosf(a - da), py0 + len * sinf(a - da))
                tmp.lineTo(px0 + len * cosf(a + da), py0 + len * sinf(a + da))
                tmp.close()
                paint.shader = lin(px0, py0, px0 + len * cosf(a), py0 + len * sinf(a), Color.argb(70, 120, 255, 170), Color.argb(0, 120, 255, 170))
                c.drawPath(tmp, paint)
                paint.shader = null
            }
            // vehicles
            for (i in 0..4) {
                val off = (((i * 37) % 5) - 2) * 0.7f * k
                drawVehicle(c, w * vxs[i], gy + off, k, vKind[i], tt - vHit[i], i)
            }
            // approaching JF-17 + launch
            if (tt in 80f..440f) {
                val len = w * 0.20f
                val ev = evade01(rt)
                val jx = jetX(tt, w) + evOffX(rt, h)
                val jy = jetY(tt, h) + evOffY(rt, h)
                val bst = 0.35f + (if (tt in 196f..225f) 0.65f else 0f) + 0.5f * ev
                drawJF(c, jx, jy, len / 100f * evScale(rt), (if (tt > 200f) 4f else -1f) + 10f * ev * s2dir + evLoopDeg(rt), bst, tt < 200f, true, evRoll(rt))
                if (tt in 200f..208f) {
                    paint.color = Color.argb(al(1f - (tt - 200f) / 8f, 230), 255, 230, 150)
                    c.drawCircle(jx + w * 0.05f, jy + h * 0.02f, (5f + (tt - 200f)) * k, paint)
                }
            }
            // flares
            paint.style = Paint.Style.FILL
            for (q in 0 until 8) {
                if (fcl[q] <= 0f) continue
                val f = fcl[q] / 70f
                val fr = (2.6f + sinf(phase * 900f + q * 1.7f)) * k
                paint.color = Color.argb(al(f, 110), 255, 170, 70)
                c.drawCircle(fcx[q], fcy[q], fr * 3.4f, paint)
                paint.color = Color.argb(al(f * 2f, 255), 255, 246, 210)
                c.drawCircle(fcx[q], fcy[q], fr, paint)
            }
            // SAM interceptors
            for (n in 0..2) {
                if (icst[n] != 1) continue
                c.save()
                c.translate(icx[n], icy[n])
                c.rotate(ica[n] * 57.29578f)
                c.scale(k * 0.55f, k * 0.55f)
                c.translate(-37f, -32.2f)
                paint.shader = lin(24f, 0f, 4f, 0f, Color.rgb(255, 205, 90), Color.argb(0, 255, 90, 0))
                rect.set(2f, 30.6f, 25f, 33.8f)
                c.drawOval(rect, paint)
                paint.shader = null
                drawMissile(c)
                c.restore()
                paint.color = Color.argb(110, 255, 220, 140)
                c.drawCircle(icx[n] - cosf(ica[n]) * 7f * k, icy[n] - sinf(ica[n]) * 7f * k, 3.4f * k, paint)
            }
            // lock brackets
            if (tt in 150f..290f) {
                val bx = w * vxs[2]
                val by = gy - 18f * k
                val s = lerp(36f * k, 16f * k, ease((tt - 150f) / 50f))
                val q = 6f * k
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = 1.2f * d
                paint.color = if (tt < 200f) Color.argb(220, 110, 255, 170) else if (((tt / 5f).toInt() % 2) == 0) Color.rgb(255, 90, 80) else Color.argb(220, 110, 255, 170)
                c.drawLine(bx - s, by - s, bx - s + q, by - s, paint); c.drawLine(bx - s, by - s, bx - s, by - s + q, paint)
                c.drawLine(bx + s, by - s, bx + s - q, by - s, paint); c.drawLine(bx + s, by - s, bx + s, by - s + q, paint)
                c.drawLine(bx - s, by + s, bx - s + q, by + s, paint); c.drawLine(bx - s, by + s, bx - s, by + s - q, paint)
                c.drawLine(bx + s, by + s, bx + s - q, by + s, paint); c.drawLine(bx + s, by + s, bx + s, by + s - q, paint)
                paint.style = Paint.Style.FILL
            }
            // missile
            if (tt in 200f..290f) {
                c.save()
                c.translate(mpx, mpy)
                c.rotate(mpa * 57.29578f)
                c.scale(k * 0.5f, k * 0.5f)
                c.translate(-37f, -32.2f)
                paint.shader = lin(24f, 0f, 4f, 0f, Color.rgb(255, 205, 90), Color.argb(0, 255, 90, 0))
                rect.set(4f, 30.6f, 25f, 33.8f)
                c.drawOval(rect, paint)
                paint.shader = null
                drawMissile(c)
                c.restore()
                paint.color = Color.argb(90, 255, 200, 120)
                c.drawCircle(mpx - cosf(mpa) * 8f * k, mpy - sinf(mpa) * 8f * k, 4f * k, paint)
            }
            // shock rings + fireballs
            for (i in 0..4) {
                val since = tt - vHit[i]
                if (since < 0f || since > 44f) continue
                val big = if (i == 2) 1.4f else 1f
                val f = since / 44f
                val ex0 = w * vxs[i]
                val ey0 = gy - 16f * k
                paint.style = Paint.Style.FILL
                paint.color = Color.argb(al(1f - f, 90), 255, 150, 70)
                rect.set(ex0 - (10f + since * 3.6f) * k * big, gy - 3f * k, ex0 + (10f + since * 3.6f) * k * big, gy + 4f * k)
                c.drawOval(rect, paint)
                paint.color = Color.argb(al(1f - f, 230), 255, 170, 60)
                c.drawCircle(ex0, ey0, (10f + 28f * f) * k * big, paint)
                paint.color = Color.argb(al(1f - f * f, 255), 255, 240, 200)
                c.drawCircle(ex0, ey0, 14f * (1f - f) * k * big, paint)
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = 1.6f * d
                paint.color = Color.argb(al(1f - f, 210), 255, 240, 220)
                c.drawCircle(ex0, ey0, (8f + since * 2.5f) * k * big, paint)
                paint.style = Paint.Style.FILL
            }
            // particles
            for (i in 0 until NP) {
                if (plife[i] <= 0f) continue
                val f = plife[i] / pmax[i]
                when (ptype[i]) {
                    0 -> {
                        paint.color = Color.argb((130f * f * Math.min(1f, (1f - f) * 6f)).toInt(), 34, 32, 38)
                        c.drawCircle(ptx[i], pty[i], psz[i] * (1f + (1f - f) * 2.2f), paint)
                    }
                    1 -> {
                        paint.color = if (f > 0.6f) Color.argb(al(f * 1.6f, 255), 255, 236, 170) else if (f > 0.3f) Color.argb(al(f * 2.2f, 255), 255, 150, 40) else Color.argb(al(f * 3f, 255), 205, 60, 20)
                        c.drawCircle(ptx[i], pty[i], psz[i] * (0.4f + 0.9f * f), paint)
                    }
                    2 -> {
                        paint.color = Color.argb(al(f * 1.4f, 255), 255, 222, 140)
                        c.drawCircle(ptx[i], pty[i], psz[i] * f + 0.5f, paint)
                    }
                    3 -> {
                        c.save()
                        c.translate(ptx[i], pty[i])
                        c.rotate((pmax[i] - plife[i]) * 11f)
                        paint.color = Color.argb(al(f * 2f, 255), 28, 26, 28)
                        rect.set(-psz[i], -psz[i] * 0.5f, psz[i], psz[i] * 0.5f)
                        c.drawRect(rect, paint)
                        c.restore()
                    }
                    5 -> {
                        paint.color = Color.argb((120f * f * Math.min(1f, (1f - f) * 6f)).toInt(), 236, 226, 224)
                        c.drawCircle(ptx[i], pty[i], psz[i] * (1f + (1f - f) * 1.8f), paint)
                    }
                    else -> {
                        paint.color = Color.argb(al(f * 1.5f, 255), 255, 150, 60)
                        c.drawCircle(ptx[i], pty[i], psz[i], paint)
                    }
                }
            }
            // cooking-off rockets
            paint.style = Paint.Style.STROKE
            paint.strokeCap = Paint.Cap.ROUND
            paint.strokeWidth = 1.6f * k
            for (i in rkl.indices) {
                if (rkl[i] <= 0f || rkd[i] > 0f) continue
                paint.color = Color.argb(240, 255, 240, 200)
                c.drawLine(rkx[i] - rkvxs[i] * 2.5f, rky[i] - rkvy[i] * 2.5f, rkx[i], rky[i], paint)
            }
            paint.style = Paint.Style.FILL
            // egress pass (BDA)
            if (tt in 452f..512f) {
                val p = (tt - 452f) / 60f
                val len = w * 0.5f
                val jx = lerp(-0.4f * w, 1.4f * w, p)
                val jy = h * 0.38f
                paint.color = Color.argb(40, 255, 255, 255)
                rect.set(jx - len * 1.3f, jy - 1.5f * k, jx, jy + 1.5f * k)
                c.drawRect(rect, paint)
                drawJF(c, jx, jy, len / 100f, -3f, 1f, false, true)
            }
        }

        private fun drawS400(c: Canvas, w: Float, h: Float, d: Float) {
            val k = w / 340f
            val gy = h * 0.78f
            val rt = s2t
            val tt = mtime(rt)
            val bar = Math.max(4f * d, h * 0.11f * ease(tt / 40f))
            val z = when {
                tt < 90f -> 1f + 0.05f * tt / 90f
                tt < 200f -> 1.05f
                tt < 290f -> 1.05f + 0.27f * ease((tt - 200f) / 90f)
                tt < 400f -> 1.32f
                else -> 1.32f - 0.22f * ease((tt - 400f) / 120f)
            }
            val evc = evade01(rt)
            val fol = ease((tt - 70f) / 25f) * (1f - ease((tt - 200f) / 60f))
            var pvX = lerp(w * 0.5f + sinf(tt * 0.01f) * w * 0.01f, jetX(tt, w), 0.5f * fol)
            pvX = lerp(pvX, w * vxs[2], 0.75f * ease((tt - 200f) / 80f))
            val pvY = lerp(h * 0.62f, h * 0.45f, evc * 0.6f)
            val dutch = sinf(rt * 0.02f) * 1.5f - 5f * evc * camSign + (if (tt in 290f..350f) 3f * (1f - (tt - 290f) / 60f) else 0f)
            c.save()
            if (shakeAmp > 0.3f) c.translate(sinf(tt * 2.3f) * shakeAmp, cosf(tt * 3.1f) * shakeAmp)
            c.translate(pvX, pvY)
            c.rotate(dutch)
            c.scale(z + 0.1f * evc, z + 0.1f * evc)
            c.translate(-pvX, -pvY)
            drawS400World(c, w, h, d, k, gy, tt, rt)
            c.restore()

            // flashes + anamorphic streak
            paint.style = Paint.Style.FILL
            if (tt in 290f..304f) {
                val f = 1f - (tt - 290f) / 14f
                paint.color = Color.argb((255 * f * f).toInt(), 255, 250, 235)
                c.drawRect(0f, 0f, w, h, paint)
            }
            for (i in 0..4) {
                if (i == 2) continue
                val s = tt - vHit[i]
                if (s in 0f..6f) {
                    paint.color = Color.argb((70 * (1f - s / 6f)).toInt(), 255, 220, 170)
                    c.drawRect(0f, 0f, w, h, paint)
                }
            }
            if (tt in 290f..362f) {
                val a = 1f - (tt - 290f) / 72f
                val sx = pvX + (w * vxs[2] - pvX) * z
                val sy = pvY + (gy - 16f * k - pvY) * z
                c.save()
                c.translate(sx, sy)
                c.scale(1f, 0.02f)
                paint.shader = android.graphics.RadialGradient(0f, 0f, w * 0.62f, Color.argb(al(a, 220), 170, 210, 255), Color.argb(0, 170, 210, 255), android.graphics.Shader.TileMode.CLAMP)
                c.drawCircle(0f, 0f, w * 0.62f, paint)
                paint.shader = null
                c.restore()
            }

            cinematicOverlay(c, w, h, d, bar, Color.argb(46, 0, 70, 110), Color.argb(44, 255, 120, 40))
            val warn = rt >= 104f && rt <= 232f
            if (warn) {
                paint.style = Paint.Style.FILL
                paint.shader = null
                paint.color = Color.argb((34 * (0.5f + 0.5f * sinf(rt * 0.5f))).toInt(), 255, 30, 30)
                c.drawRect(0f, 0f, w, h, paint)
            }

            // title card
            if (tt in 8f..95f) {
                val a = if (tt < 28f) (tt - 8f) / 20f else if (tt > 70f) (95f - tt) / 25f else 1f
                drawText(c, "SCENE II", w * 0.5f, h * 0.43f, 8f * d, Color.argb(al(a, 200), 255, 255, 255), Paint.Align.CENTER, 0.5f)
                drawText(c, "S-400 STRIKE", w * 0.5f, h * 0.43f + 20f * d, 17f * d, Color.argb(al(a, 255), 255, 255, 255), Paint.Align.CENTER, 0.22f)
            }
            // captions in the bars
            val capSize = 7.5f * d
            val white = Color.argb(215, 235, 240, 245)
            val sec = (rt / 60f).toInt()
            drawText(c, "CAM 02  ·  DUSK  ·  S-400 SITE", 12f * d, bar * 0.5f + 3f * d, capSize, Color.argb(150, 235, 240, 245), Paint.Align.LEFT)
            val rec = ((tt / 30f).toInt() % 2) == 0
            if (rec) { paint.style = Paint.Style.FILL; paint.color = Color.rgb(255, 60, 50); c.drawCircle(15f * d, h - bar * 0.5f, 2.6f * d, paint) }
            drawText(c, String.format(Locale.US, "REC  T+%02d:%02d", sec, (rt % 60f).toInt()), 22f * d, h - bar * 0.5f + 3f * d, capSize, white, Paint.Align.LEFT)
            val cap = when {
                warn -> "SAM LAUNCH  ·  FLARES  ·  EVADING"
                tt < 90f -> "AIR DEFENCE BATTERY  ·  RADAR ACTIVE"
                tt < 200f -> "JF-17  ·  STANDOFF RUN  ·  LOCKING"
                tt < 290f -> String.format(Locale.US, "MISSILE AWAY  ·  IMPACT %.1f s", (290f - tt) / 60f)
                tt < 330f -> "DIRECT HIT"
                tt < 452f -> "SECONDARY EXPLOSIONS"
                tt < 548f -> "BDA PASS"
                else -> ""
            }
            if (cap.isNotEmpty()) drawText(c, cap, w * 0.5f, h - bar * 0.5f + 3f * d, capSize, if (warn) Color.argb(240, 255, 96, 84) else Color.argb(235, 255, 214, 120), Paint.Align.CENTER)
            if (tt >= 548f) {
                val a = (tt - 548f) / 30f
                drawText(c, "TARGET DESTROYED", w * 0.5f, h - bar - 24f * d, 12f * d, Color.argb(al(a, 255), 255, 214, 90), Paint.Align.CENTER, 0.2f)
                drawText(c, "S-400 BATTERY NEUTRALISED", w * 0.5f, h - bar - 11f * d, 7.5f * d, Color.argb(al(a, 220), 235, 240, 245), Paint.Align.CENTER, 0.15f)
                if (s2done) drawText(c, "TAP TO REPLAY", w * 0.5f, h - bar * 0.5f + 3f * d, capSize, Color.argb(160 + (60 * sinf(phase * 300f)).toInt(), 110, 255, 170), Paint.Align.CENTER)
            }
            drawControls(c, w, h, d, Color.argb(205, 110, 255, 170), Color.argb(110, 110, 255, 170))
        }

        // ===================== SCENE III : sunset flypast =====================
        private fun stepFly(dt: Float) {
            val kf = Math.min(1f, 0.012f * dt)
            for (i in 0..4) {
                fdx[i] += (fdxT[i] - fdx[i]) * kf
                fdy[i] += (fdyT[i] - fdy[i]) * kf
            }
            fpCx += (fpCxT - fpCx) * kf
            fpCy += (fpCyT - fpCy) * kf
            if (fpTimer > 0f) {
                fpTimer += dt
                if (fpTimer > 230f) fpTimer = 0f
            }
        }

        private fun fpTap() {
            if (fpTimer == 0f) {
                fpTimer = 1f
                fpRandom(false)
                play("flyby", 1f)
                play("burner", 0.6f)
            }
        }

        private fun drawFlypast(c: Canvas, w: Float, h: Float, d: Float) {
            val k = w / 340f
            val bar = Math.max(4f * d, h * 0.09f)
            val hz = h * 0.80f
            val tTap = fpTimer / 230f
            val amt = if (fpTimer <= 0f) 0f else 0.5f - 0.5f * cosf(tTap * 6.2832f)
            // cinematic camera: drift always, push/pull + dutch tilt + pan while the formation breaks
            val fzz = 1.06f + 0.02f * sinf(phase * 35f) + (0.08f * fpCamZ - 0.03f) * amt
            val fdut = sinf(phase * 22f) * 1.1f + fpTilt * amt
            val fpx = w * 0.5f + sinf(phase * 28f) * w * 0.015f + fpPan * w * 0.08f * amt
            val fpy = h * 0.5f
            c.save()
            c.translate(fpx, fpy)
            c.rotate(fdut)
            c.scale(fzz, fzz)
            c.translate(-fpx, -fpy)
            paint.style = Paint.Style.FILL
            paint.shader = fpSky
            c.drawRect(-10f * d, -10f * d, w + 10f * d, h + 10f * d, paint)
            paint.shader = fpGlow
            c.drawRect(-10f * d, -10f * d, w + 10f * d, h + 10f * d, paint)
            val sx = w * 0.72f
            val sy = h * 0.62f
            val sr = h * 0.15f
            // god rays
            for (r in 0..6) {
                val a = (-90f + (r - 3) * 14f + sinf(phase * 40f + r) * 2f) * 0.017453f
                val a2 = a + 0.045f
                val len = w * 1.2f
                tmp.reset()
                tmp.moveTo(sx, sy)
                tmp.lineTo(sx + len * cosf(a), sy + len * sinf(a))
                tmp.lineTo(sx + len * cosf(a2), sy + len * sinf(a2))
                tmp.close()
                paint.color = Color.argb(20, 255, 214, 150)
                c.drawPath(tmp, paint)
            }
            paint.shader = fpSun
            c.drawCircle(sx, sy, sr, paint)
            paint.shader = null
            // lit cloud streaks
            for (i in cloudX.indices) {
                val speed = 0.4f + (i % 3) * 0.3f
                val p = ((cloudX[i] - phase * speed) % 1.3f + 1.3f) % 1.3f - 0.15f
                val cw = w * 0.4f * cloudS[i]
                val ch = 5f * k * cloudS[i]
                val x = p * w
                val y = h * (0.14f + cloudY[i] * 0.42f)
                paint.color = Color.argb(70, 255, 140, 120)
                rect.set(x, y, x + cw, y + ch); c.drawOval(rect, paint)
                paint.color = Color.argb(60, 255, 210, 160)
                rect.set(x + cw * 0.1f, y - ch * 0.4f, x + cw * 0.8f, y + ch * 0.3f); c.drawOval(rect, paint)
            }
            // birds
            paint.style = Paint.Style.STROKE
            paint.strokeCap = Paint.Cap.ROUND
            paint.strokeWidth = 1.1f * k
            paint.color = Color.argb(190, 34, 16, 44)
            for (i in 0..5) {
                val bx = (((i * 0.21f + 0.1f) - phase * (1.2f + (i % 2) * 0.5f)) % 1.1f + 1.1f) % 1.1f * w
                val by = h * (0.30f + 0.07f * i) + sinf(phase * 30f + i) * 3f * k
                val fl = sinf(phase * 420f + i * 2f) * 2.2f * k
                c.drawLine(bx - 5f * k, by - fl, bx, by + 1f * k, paint)
                c.drawLine(bx + 5f * k, by - fl, bx, by + 1f * k, paint)
            }
            paint.style = Paint.Style.FILL
            // mountains
            for (layer in 0..2) {
                val amp = h * (0.17f - 0.04f * layer)
                val base = hz + h * 0.03f * layer
                val freq = 5f + layer * 3f
                val spd = 1.5f + layer * 3f
                hills.reset()
                hills.moveTo(-8f * d, h)
                var x = -8f * d
                while (x <= w + 8f * d) {
                    val a = x / w * freq - phase * spd
                    hills.lineTo(x, base - amp * (0.5f + 0.32f * sinf(a) + 0.18f * sinf(a * 2.6f + 1f)))
                    x += 8f * d
                }
                hills.lineTo(w + 8f * d, h)
                hills.close()
                paint.color = when (layer) { 0 -> Color.rgb(136, 58, 96); 1 -> Color.rgb(90, 40, 86); else -> Color.rgb(48, 24, 60) }
                c.drawPath(hills, paint)
            }
            // flag on a pole (foreground)
            val fx = w * 0.10f
            val fTop = h * 0.56f
            paint.color = Color.rgb(24, 14, 30)
            rect.set(0f, h * 0.90f, w, h)
            c.drawRect(rect, paint)
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 1.6f * k
            paint.color = Color.rgb(36, 22, 40)
            c.drawLine(fx, h * 0.90f, fx, fTop - 3f * k, paint)
            paint.style = Paint.Style.FILL
            c.save()
            c.translate(fx, fTop)
            c.skew(0f, 0.06f * sinf(phase * 70f))
            paint.color = Color.rgb(246, 244, 240)
            rect.set(0f, 0f, 7.5f * k, 20f * k); c.drawRect(rect, paint)
            paint.color = Color.rgb(16, 112, 62)
            rect.set(7.5f * k, 0f, 30f * k, 20f * k); c.drawRect(rect, paint)
            paint.color = Color.rgb(246, 244, 240)
            c.drawCircle(19f * k, 10f * k, 5.2f * k, paint)
            paint.color = Color.rgb(16, 112, 62)
            c.drawCircle(20.6f * k, 9.3f * k, 4.4f * k, paint)
            paint.color = Color.rgb(246, 244, 240)
            c.drawCircle(23.6f * k, 7.4f * k, 1.3f * k, paint)
            paint.color = Color.argb(46, 255, 140, 60)
            rect.set(0f, 0f, 30f * k, 20f * k); c.drawRect(rect, paint)
            c.restore()

            // formation
            val cx = w * fpCx
            val cy = h * fpCy
            val bst = 0.3f + boost * 0.7f + amt * 0.7f
            for (i in 0..4) {
                val bx = fdx[i] * w + fbx[i] * w * amt
                val by = fdy[i] * h + fby[i] * h * amt
                fjx[i] = cx + bx
                fjy[i] = cy + by + sinf(phase * 160f + i * 1.7f) * h * 0.012f
                fjr[i] = -2f + sinf(phase * 120f + i) * 1.2f + fby[i] * 70f * amt
            }
            // smoke trails (green / white)
            paint.style = Paint.Style.STROKE
            paint.strokeCap = Paint.Cap.ROUND
            paint.strokeJoin = Paint.Join.ROUND
            for (i in 0..4) {
                val len = w * 0.22f * fsc[i]
                val tx = fjx[i] - len * 0.47f
                val ty = fjy[i] + len * 0.032f
                val green = fType[i] == 0
                val r = if (green) 30 else 246
                val g = if (green) 160 else 246
                val b = if (green) 90 else 246
                tmp.reset()
                tmp.moveTo(tx, ty)
                for (s in 1..12) {
                    tmp.lineTo(tx - s * w * 0.065f, ty + sinf(s * 0.7f + phase * 60f + i * 1.3f) * k * (0.4f + s * 0.13f))
                }
                paint.strokeWidth = 8f * k * fsc[i]
                paint.shader = lin(tx, 0f, tx - w * 0.78f, 0f, Color.argb(80, r, g, b), Color.argb(0, r, g, b))
                c.drawPath(tmp, paint)
                paint.strokeWidth = 3.2f * k * fsc[i]
                paint.shader = lin(tx, 0f, tx - w * 0.78f, 0f, Color.argb(225, r, g, b), Color.argb(0, r, g, b))
                c.drawPath(tmp, paint)
                paint.shader = null
            }
            paint.style = Paint.Style.FILL
            // jets, farthest first
            for (n in 0..4) {
                val i = fOrder[n]
                val len = w * 0.22f * fsc[i]
                if (fType[i] == 0) {
                    val rr = if (fjRd[i] != 0f) 6.2832f * fjRd[i] * ease((tTap - fjRs[i]) / 0.4f) else 0f
                    drawJF(c, fjx[i], fjy[i], len / 100f, fjr[i], bst, false, false, rr)
                }
                else drawJ10(c, fjx[i], fjy[i], len, fjr[i], false)
            }
            // sun flare
            c.save()
            c.translate(sx, sy)
            c.scale(1f, 0.025f)
            paint.shader = android.graphics.RadialGradient(0f, 0f, w * 0.7f, Color.argb(150, 255, 220, 170), Color.argb(0, 255, 220, 170), android.graphics.Shader.TileMode.CLAMP)
            c.drawCircle(0f, 0f, w * 0.7f, paint)
            paint.shader = null
            c.restore()
            val fl = floatArrayOf(0.35f, 0.62f, 0.95f, 1.35f)
            val fr = floatArrayOf(6f, 10f, 4f, 14f)
            for (i in 0..3) {
                paint.color = Color.argb(if (i % 2 == 0) 26 else 18, if (i % 2 == 0) 255 else 120, if (i % 2 == 0) 160 else 255, if (i % 2 == 0) 120 else 200)
                c.drawCircle(sx + (w * 0.5f - sx) * fl[i], sy + (h * 0.5f - sy) * fl[i], fr[i] * k, paint)
            }

            c.restore()
            cinematicOverlay(c, w, h, d, bar, Color.argb(40, 60, 10, 90), Color.argb(46, 255, 110, 40))
            drawText(c, "SCENE III  ·  FLYPAST  ·  GOLDEN HOUR", 12f * d, bar * 0.5f + 3f * d, 7.5f * d, Color.argb(190, 255, 224, 190), Paint.Align.LEFT, 0.05f)
            val prompt = if (fpTimer == 0f) "TAP  ·  BREAK FORMATION" else "BREAK  ·  RE-FORM"
            drawText(c, prompt, w * 0.5f, h - bar * 0.5f + 3f * d, 7.5f * d, Color.argb(215, 255, 214, 120), Paint.Align.CENTER, 0.1f)
            drawControls(c, w, h, d, Color.argb(215, 255, 214, 150), Color.argb(120, 255, 214, 150))
        }

        /** JF-17 side view centred at cx,cy; sc = px per unit (100 units long). */
        /** JF-17 with a real roll: a squashed side view blended with a top/belly planform so it never collapses into a line. */
        private fun drawJF(c: Canvas, cx: Float, cy: Float, sc: Float, pitch: Float, bst: Float, rail: Boolean, trail: Boolean, roll: Float = 0f) {
            val cr = cosf(roll)
            if (roll == 0f || cr > 0.995f) { drawJFSide(c, cx, cy, sc, pitch, bst, rail, trail); return }
            val sr = sinf(roll)
            if (Math.abs(sr) > 0.07f) {
                c.save()
                c.translate(cx, cy)
                c.rotate(pitch)
                c.scale(sc, sc)
                c.translate(-50f, -19f)
                drawJFTop(c, sr, bst)
                c.restore()
            }
            val fy = if (cr >= 0f) Math.max(cr, 0.03f) else Math.min(cr, -0.03f)
            c.save()
            c.translate(cx, cy)
            c.rotate(pitch)
            c.translate(0f, 3f * sc)
            c.scale(1f, fy)
            c.translate(0f, -3f * sc)
            c.rotate(-pitch)
            drawJFSide(c, 0f, 0f, sc, pitch, bst, rail, trail)
            c.restore()
        }

        /** Top (sr > 0) or belly (sr < 0) planform in jet units, centre line y = 22. */
        private fun drawJFTop(c: Canvas, sr: Float, bst: Float) {
            val a = al(Math.abs(sr) * 1.4f - 0.1f, 255)
            if (a < 6) return
            val lit = sr > 0f
            val r0 = if (lit) 196 else 118
            val g0 = if (lit) 208 else 130
            val b0 = if (lit) 224 else 148
            paint.shader = null
            paint.style = Paint.Style.FILL
            // afterburner
            paint.color = Color.argb(a * 8 / 10, 255, 190, 90)
            rect.set(-14f - 20f * bst, 21f, 4f, 23f)
            c.drawOval(rect, paint)
            // tailplanes
            paint.color = Color.argb(a, r0 - 30, g0 - 30, b0 - 30)
            tmp.reset(); tmp.moveTo(16f, 20f); tmp.lineTo(5f, 12f); tmp.lineTo(2.5f, 12f); tmp.lineTo(4.5f, 20.5f); tmp.close()
            c.drawPath(tmp, paint)
            tmp.reset(); tmp.moveTo(16f, 24f); tmp.lineTo(5f, 32f); tmp.lineTo(2.5f, 32f); tmp.lineTo(4.5f, 23.5f); tmp.close()
            c.drawPath(tmp, paint)
            // wings
            paint.color = Color.argb(a, r0, g0, b0)
            tmp.reset(); tmp.moveTo(68f, 19.6f); tmp.lineTo(40f, -4f); tmp.lineTo(30f, -4f); tmp.lineTo(30f, 19.2f); tmp.close()
            c.drawPath(tmp, paint)
            tmp.reset(); tmp.moveTo(68f, 24.4f); tmp.lineTo(40f, 48f); tmp.lineTo(30f, 48f); tmp.lineTo(30f, 24.8f); tmp.close()
            c.drawPath(tmp, paint)
            // fuselage
            paint.color = Color.argb(a, r0 - 20, g0 - 20, b0 - 20)
            tmp.reset()
            tmp.moveTo(100f, 22f); tmp.lineTo(92f, 19.8f); tmp.lineTo(70f, 18.2f); tmp.lineTo(30f, 18.6f); tmp.lineTo(5f, 19.4f); tmp.lineTo(3f, 22f)
            tmp.lineTo(5f, 24.6f); tmp.lineTo(30f, 25.4f); tmp.lineTo(70f, 25.8f); tmp.lineTo(92f, 24.2f); tmp.close()
            c.drawPath(tmp, paint)
            if (lit) {
                paint.color = Color.argb(a, 40, 80, 130)
                rect.set(64f, 20.4f, 82f, 23.6f)
                c.drawOval(rect, paint)
            }
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 0.5f
            paint.color = Color.argb(a * 6 / 10, 20, 30, 42)
            c.drawPath(tmp, paint)
            paint.style = Paint.Style.FILL
        }

        private fun drawJFSide(c: Canvas, cx: Float, cy: Float, sc: Float, pitch: Float, bst: Float, rail: Boolean, trail: Boolean) {
            c.save()
            c.translate(cx, cy)
            c.rotate(pitch)
            c.scale(sc, sc)
            c.translate(-50f, -19f)

            if (trail) {
                paint.shader = lin(3f, 0f, -260f, 0f, Color.argb(120, 255, 255, 255), Color.argb(0, 255, 255, 255))
                rect.set(-260f, 21.2f, 3f, 23.2f)
                c.drawRoundRect(rect, 1f, 1f, paint)
            }
            // afterburner: halo, flame, hot core, shock diamonds
            val flick = 0.78f + 0.22f * Math.sin(phase * 700.0).toFloat()
            val fl = (14f + 20f * bst) * flick
            paint.shader = android.graphics.RadialGradient(3f, 22.2f, 9f + 8f * bst, Color.argb(110, 255, 160, 60), Color.argb(0, 255, 120, 0), android.graphics.Shader.TileMode.CLAMP)
            rect.set(-8f, 12f, 14f, 32f)
            c.drawOval(rect, paint)
            paint.shader = lin(3f, 0f, 3f - fl, 0f, Color.rgb(255, 205, 90), Color.argb(0, 255, 90, 0))
            rect.set(3f - fl, 20.1f, 4f, 24.3f)
            c.drawOval(rect, paint)
            paint.shader = lin(3f, 0f, 3f - fl * 0.6f, 0f, Color.argb(240, 190, 225, 255), Color.argb(0, 120, 180, 255))
            rect.set(3f - fl * 0.6f, 21.2f, 4f, 23.2f)
            c.drawOval(rect, paint)
            paint.shader = null
            paint.color = Color.argb((120 + 100 * bst).toInt().coerceAtMost(235), 255, 245, 220)
            for (k in 0..2) {
                val x = 3f - fl * (0.2f + 0.22f * k)
                rect.set(x - 1.6f, 21.5f, x + 1.6f, 22.9f)
                c.drawOval(rect, paint)
            }

            paint.shader = lin(0f, 22f, 0f, 27f, Color.rgb(150, 164, 182), Color.rgb(88, 100, 118))
            c.drawPath(stab, paint)
            // centreline fuel tank on a pylon
            paint.color = Color.rgb(70, 78, 92)
            c.drawRect(65f, 28f, 67f, 29.4f, paint)
            paint.shader = lin(0f, 29f, 0f, 32.4f, Color.rgb(214, 222, 232), Color.rgb(98, 110, 128))
            rect.set(58f, 29f, 82f, 32.4f)
            c.drawRoundRect(rect, 1.7f, 1.7f, paint)
            paint.shader = null

            // fuselage
            paint.shader = android.graphics.LinearGradient(
                0f, 2f, 0f, 29f,
                intArrayOf(Color.rgb(226, 234, 242), Color.rgb(160, 176, 194), Color.rgb(100, 114, 134), Color.rgb(70, 82, 100)),
                floatArrayOf(0f, 0.45f, 0.8f, 1f),
                android.graphics.Shader.TileMode.CLAMP
            )
            c.drawPath(body, paint)
            paint.shader = null
            // spine highlight
            paint.style = Paint.Style.STROKE
            paint.strokeCap = Paint.Cap.ROUND
            paint.strokeWidth = 0.7f
            paint.color = Color.argb(150, 255, 255, 255)
            c.drawLine(30f, 17.4f, 60f, 17.1f, paint)
            paint.style = Paint.Style.FILL
            // nozzle
            paint.color = Color.rgb(54, 60, 70)
            rect.set(2f, 18.8f, 7f, 25.8f)
            c.drawRoundRect(rect, 1.2f, 1.2f, paint)
            paint.color = Color.argb((90 + 150 * bst).toInt().coerceAtMost(240), 255, 170, 70)
            rect.set(1.8f, 20.4f, 3.8f, 24.2f)
            c.drawOval(rect, paint)

            paint.style = Paint.Style.STROKE
            paint.strokeJoin = Paint.Join.ROUND
            paint.strokeWidth = 0.6f
            paint.color = Color.argb(130, 20, 30, 42)
            c.drawPath(body, paint)
            paint.strokeWidth = 0.4f
            paint.color = Color.argb(70, 20, 30, 42)
            c.drawLine(8f, 21.2f, 50f, 21.4f, paint)
            c.drawLine(66f, 21.4f, 91f, 22f, paint)
            c.drawLine(40f, 17f, 41f, 27.4f, paint)
            c.drawLine(88f, 19f, 88.5f, 24.4f, paint)
            c.drawLine(100f, 22.5f, 104f, 22.5f, paint)
            paint.style = Paint.Style.FILL

            paint.color = Color.argb(215, 16, 22, 34)
            c.drawPath(intake, paint)
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 0.5f
            paint.color = Color.argb(150, 200, 215, 230)
            c.drawLine(52f, 21f, 63f, 20.6f, paint)
            paint.style = Paint.Style.FILL

            paint.shader = lin(0f, 12.5f, 0f, 17.7f, Color.rgb(120, 180, 232), Color.rgb(18, 44, 82))
            c.drawPath(canopy, paint)
            paint.shader = null
            paint.color = Color.argb(150, 255, 255, 255)
            rect.set(70f, 13.6f, 78f, 15.0f)
            c.drawOval(rect, paint)
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 0.5f
            paint.color = Color.argb(160, 20, 30, 42)
            c.drawPath(canopy, paint)
            c.drawLine(71.5f, 12.7f, 72.5f, 17.3f, paint)
            paint.style = Paint.Style.FILL

            // fin flash + roundel
            paint.color = Color.rgb(27, 138, 75)
            rect.set(12.4f, 6f, 17.6f, 12.4f)
            c.drawRoundRect(rect, 0.8f, 0.8f, paint)
            paint.color = Color.WHITE
            c.drawCircle(15f, 9.2f, 1.4f, paint)
            paint.color = Color.rgb(27, 138, 75)
            c.drawCircle(15.6f, 8.9f, 1.15f, paint)
            c.drawCircle(36f, 22.2f, 2.1f, paint)
            paint.color = Color.WHITE
            c.drawCircle(36f, 22.2f, 0.9f, paint)

            // wing + vortex streak off the tip
            paint.shader = lin(0f, 23.5f, 0f, 29.8f, Color.rgb(196, 208, 222), Color.rgb(108, 122, 142))
            c.drawPath(wing, paint)
            paint.shader = lin(23f, 0f, -40f, 0f, Color.argb(110, 255, 255, 255), Color.argb(0, 255, 255, 255))
            rect.set(-40f, 29.1f, 23f, 29.7f)
            c.drawRect(rect, paint)
            paint.shader = null
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 0.5f
            paint.color = Color.argb(140, 20, 30, 42)
            c.drawPath(wing, paint)
            paint.color = Color.argb(200, 245, 250, 255)
            c.drawLine(66f, 24f, 42f, 23.6f, paint)
            paint.style = Paint.Style.FILL

            // rail, and the missile while it is still on it
            paint.color = Color.rgb(52, 58, 68)
            rect.set(27f, 29.5f, 45f, 30.9f)
            c.drawRoundRect(rect, 0.5f, 0.5f, paint)
            if (rail) drawMissile(c)
            c.restore() // end jet transform
            paint.style = Paint.Style.FILL
            paint.shader = null
        }

        /** Missile body in JF-17 units (tail 24, nose 57.5, centre y 32.2). */
        private fun drawMissile(c: Canvas) {
            paint.style = Paint.Style.FILL
            paint.shader = lin(0f, 31f, 0f, 33.4f, Color.rgb(240, 244, 248), Color.rgb(150, 160, 174))
            rect.set(24f, 31f, 50f, 33.4f)
            c.drawRoundRect(rect, 1.1f, 1.1f, paint)
            paint.shader = null
            tmp.reset()
            tmp.moveTo(50f, 31f); tmp.lineTo(57.5f, 32.2f); tmp.lineTo(50f, 33.4f); tmp.close()
            paint.color = Color.rgb(60, 66, 78)
            c.drawPath(tmp, paint)
            paint.color = Color.rgb(200, 50, 44)
            c.drawRect(43f, 31f, 44.6f, 33.4f, paint)
            paint.color = Color.rgb(96, 106, 122)
            tmp.reset()
            tmp.moveTo(24.5f, 31f); tmp.lineTo(22f, 29.2f); tmp.lineTo(28.5f, 31f); tmp.close()
            tmp.moveTo(24.5f, 33.4f); tmp.lineTo(22f, 35.2f); tmp.lineTo(28.5f, 33.4f); tmp.close()
            tmp.moveTo(45.5f, 31f); tmp.lineTo(44f, 29.8f); tmp.lineTo(48f, 31f); tmp.close()
            tmp.moveTo(45.5f, 33.4f); tmp.lineTo(44f, 34.6f); tmp.lineTo(48f, 33.4f); tmp.close()
            c.drawPath(tmp, paint)
        }

        /** PL-15 in J-10C units (centre 34, 30.15, tail 7, nose 58). */
        private fun drawPL15(c: Canvas) {
            paint.style = Paint.Style.FILL
            paint.shader = lin(0f, 29.3f, 0f, 31f, Color.rgb(246, 248, 250), Color.rgb(158, 168, 182))
            rect.set(10f, 29.3f, 50f, 31f)
            c.drawRoundRect(rect, 0.8f, 0.8f, paint)
            paint.shader = null
            tmp.reset()
            tmp.moveTo(50f, 29.3f); tmp.lineTo(58f, 30.15f); tmp.lineTo(50f, 31f); tmp.close()
            paint.color = Color.rgb(58, 64, 76)
            c.drawPath(tmp, paint)
            paint.color = Color.rgb(200, 50, 44)
            c.drawRect(44f, 29.3f, 45.4f, 31f, paint)
            paint.color = Color.rgb(96, 106, 122)
            tmp.reset()
            tmp.moveTo(10.5f, 29.3f); tmp.lineTo(7f, 27.3f); tmp.lineTo(16f, 29.3f); tmp.close()
            tmp.moveTo(10.5f, 31f); tmp.lineTo(7f, 33f); tmp.lineTo(16f, 31f); tmp.close()
            tmp.moveTo(38f, 29.3f); tmp.lineTo(36.5f, 28f); tmp.lineTo(42f, 29.3f); tmp.close()
            tmp.moveTo(38f, 31f); tmp.lineTo(36.5f, 32.3f); tmp.lineTo(42f, 31f); tmp.close()
            c.drawPath(tmp, paint)
        }

        /** J-10C of [len] px centred at x,y; [missile] = PL-15 still on the rail. */
        private fun drawJ10(c: Canvas, x: Float, y: Float, len: Float, rot: Float, missile: Boolean) {
            val s = len / 100f
            c.save()
            c.translate(x, y)
            c.rotate(rot)
            c.scale(s, s)
            c.translate(-50f, -19f)
            paint.style = Paint.Style.FILL
            val fl = 10f + 3f * Math.sin(phase * 600.0).toFloat() + 8f * boost
            paint.shader = lin(3f, 0f, 3f - fl, 0f, Color.rgb(255, 196, 96), Color.argb(0, 255, 90, 0))
            rect.set(3f - fl, 19.4f, 4f, 21.8f)
            c.drawOval(rect, paint)
            paint.shader = lin(0f, 3f, 0f, 28f, Color.rgb(212, 220, 230), Color.rgb(104, 118, 138))
            c.drawPath(j10Body, paint)
            paint.shader = lin(0f, 22.6f, 0f, 28.9f, Color.rgb(190, 200, 214), Color.rgb(100, 114, 134))
            c.drawPath(j10Wing, paint)
            paint.shader = null
            paint.color = Color.rgb(150, 162, 178)
            c.drawPath(j10Canard, paint)
            paint.color = Color.argb(215, 16, 22, 34)
            c.drawPath(j10Intake, paint)
            paint.shader = lin(0f, 11.6f, 0f, 16.6f, Color.rgb(250, 214, 150), Color.rgb(48, 60, 90))
            c.drawPath(j10Canopy, paint)
            paint.shader = null
            paint.color = Color.rgb(27, 138, 75)
            c.drawCircle(50f, 19.8f, 2.2f, paint)
            paint.color = Color.WHITE
            c.drawCircle(50f, 19.8f, 0.9f, paint)
            paint.color = Color.rgb(27, 138, 75)
            c.drawRect(20f, 6f, 22.4f, 12f, paint)
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 0.6f
            paint.strokeJoin = Paint.Join.ROUND
            paint.color = Color.argb(130, 20, 30, 42)
            c.drawPath(j10Body, paint)
            paint.style = Paint.Style.FILL
            if (missile) {
                paint.color = Color.rgb(52, 58, 68)
                c.drawRect(28f, 28.5f, 34f, 29.4f, paint)
                drawPL15(c)
            }
            c.restore()
        }

        /** Rafale of [len] px centred at x,y; [dark] = burnt wreck. */
        private fun drawRafale(c: Canvas, x: Float, y: Float, len: Float, rot: Float, dark: Boolean, flame: Boolean) {
            val s = len / 100f
            c.save()
            c.translate(x, y)
            c.rotate(rot)
            c.scale(s, s)
            c.translate(-50f, -19f)
            paint.style = Paint.Style.FILL
            if (flame) {
                val fl = 9f + 3f * Math.sin(phase * 600.0).toFloat()
                paint.shader = lin(3f, 0f, 3f - fl, 0f, Color.rgb(255, 190, 90), Color.argb(0, 255, 90, 0))
                rect.set(3f - fl, 19.6f, 4f, 21.6f)
                c.drawOval(rect, paint)
                paint.shader = null
            }
            val top = if (dark) Color.rgb(96, 96, 100) else Color.rgb(216, 222, 230)
            val bot = if (dark) Color.rgb(30, 30, 34) else Color.rgb(112, 126, 146)
            paint.shader = lin(0f, 4f, 0f, 27f, top, bot)
            c.drawPath(rBody, paint)
            paint.shader = lin(0f, 22.6f, 0f, 27.8f, if (dark) Color.rgb(70, 70, 74) else Color.rgb(190, 200, 214), bot)
            c.drawPath(rWing, paint)
            paint.shader = null
            paint.color = if (dark) Color.rgb(60, 60, 64) else Color.rgb(150, 162, 178)
            c.drawPath(rCanard, paint)
            paint.color = Color.argb(215, 16, 22, 34)
            c.drawPath(rIntake, paint)
            paint.shader = lin(0f, 12.8f, 0f, 17.4f, if (dark) Color.rgb(60, 60, 64) else Color.rgb(250, 214, 150), if (dark) Color.rgb(20, 20, 24) else Color.rgb(60, 70, 96))
            c.drawPath(rCanopy, paint)
            paint.shader = null
            if (!dark) {
                // French roundel
                paint.color = Color.rgb(30, 60, 160); c.drawCircle(46f, 20.2f, 2.5f, paint)
                paint.color = Color.WHITE; c.drawCircle(46f, 20.2f, 1.7f, paint)
                paint.color = Color.rgb(210, 40, 40); c.drawCircle(46f, 20.2f, 0.8f, paint)
                // tail stripes
                paint.color = Color.rgb(30, 60, 160); c.drawRect(19.5f, 6.5f, 20.5f, 12.5f, paint)
                paint.color = Color.rgb(210, 40, 40); c.drawRect(21f, 6.5f, 22f, 12.5f, paint)
            }
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 0.6f
            paint.strokeJoin = Paint.Join.ROUND
            paint.color = Color.argb(130, 20, 30, 42)
            c.drawPath(rBody, paint)
            paint.style = Paint.Style.FILL
            c.restore()
        }

        // ---- scene I: incoming missile from the target Rafale, flares, decoyed ----
        private var camX = 0f
        private var camY = 0f
        private var camZ = 1f
        private var camR = 0f
        /** Screen position of a scene point under the scene-I camera (so HUD brackets stay on the jets). */
        private fun camMx(x: Float, y: Float) = camX + camZ * (cosf(camR) * (x - camX) - sinf(camR) * (y - camY))
        private fun camMy(x: Float, y: Float) = camY + camZ * (sinf(camR) * (x - camX) + cosf(camR) * (y - camY))

        private fun flX(i: Int, age: Float, bx: Float, d: Float) = bx - age * (1.5f + 0.25f * i) * d
        private fun flY(i: Int, age: Float, by: Float, d: Float) = by + age * (0.2f + 0.3f * i) * d + age * age * 0.004f * d

        /** Position (in mpx/mpy) of the Rafale's missile at tau frames: aims at the JF-17, then swings onto flare #2. */
        private fun emAt(tau: Float, sx: Float, sy: Float, jx: Float, jy: Float, bx: Float, by: Float, h: Float, d: Float) {
            val p = c01(tau / 60f)
            val age = Math.max(0f, tau - 19f)
            val fx = flX(1, age, bx, d)
            val fy = flY(1, age, by, d)
            val dv = ease((tau - 22f) / 14f)
            val ax = lerp(jx, fx, dv)
            val ay = lerp(jy, fy, dv)
            val e = p * (0.45f + 0.55f * p)
            mpx = sx + (ax - sx) * e
            mpy = sy + (ay - sy) * e + sinf(3.14159f * p) * h * bulge
        }

        override fun onDraw(c: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return
            val d = resources.displayMetrics.density
            if (scene != 0 && h > 80f * d) {
                c.save()
                c.clipPath(skyPath)
                if (scene == 1) drawS400(c, w, h, d) else drawFlypast(c, w, h, d)
                c.restore()
                return
            }
            c.save()
            c.clipPath(skyPath)
            c.save() // scene layer (screen shake on impact)
            if (state == 2 && t < 26f) {
                val k = (1f - t / 26f) * 5f * d
                c.translate(Math.sin(t * 2.3).toFloat() * k, Math.cos(t * 3.1).toFloat() * k)
            }
            // cinematic camera: slow drift, push-in on the shot, follow + dutch tilt on the break
            run {
                val evc = if (state == 5) Math.sin(Math.PI * ((t - 6f) / 46f).coerceIn(0f, 1f)).toFloat() else 0f
                val ck = when (state) {
                    1 -> ease(t / 40f)
                    2 -> 1f - ease(t / 70f)
                    else -> 0f
                }
                val gain = when (camStyle) { 0 -> 0.15f; 1 -> 0.25f; else -> 0.10f }
                val evZ = when (camStyle) { 0 -> 0.09f; 1 -> 0.02f; else -> 0.28f }
                val zz = 1.04f + 0.02f * sinf(phase * 40f) + gain * ck + evZ * evc - (if (manKind == 1) 0.2f * evc else 0f)
                var ppx = lerp(w * 0.5f + sinf(phase * 30f) * w * 0.02f, rx, ck * 0.8f)
                var ppy = lerp(h * 0.5f, ry, ck * 0.8f)
                if (camStyle == 1) { ppx = lerp(ppx, rx, evc * 0.5f); ppy = lerp(ppy, ry, evc * 0.5f) }
                val dut = sinf(phase * 25f) * 1.2f - evc * (if (camStyle == 2) 9f else 5f) * camSign
                camX = ppx; camY = ppy; camZ = zz
                camR = dut * 0.017453f
                c.translate(ppx, ppy)
                c.rotate(dut)
                c.scale(zz, zz)
                c.translate(-ppx, -ppy)
            }
            // sky + sun glow
            paint.style = Paint.Style.FILL
            paint.shader = skyShader
            c.drawRect(-10f * d, -10f * d, w + 10f * d, h + 10f * d, paint)
            paint.shader = sunGlow
            c.drawRect(-10f * d, -10f * d, w + 10f * d, h + 10f * d, paint)
            paint.shader = null
            // distant mountains (two layers, slow parallax)
            for (layer in 0..1) {
                val amp = h * (if (layer == 0) 0.07f else 0.045f)
                val baseY = h * (if (layer == 0) 0.90f else 0.97f)
                val freq = if (layer == 0) 9f else 14f
                val spd = if (layer == 0) 4f else 9f
                hills.reset()
                hills.moveTo(0f, h)
                var x = 0f
                while (x <= w + 8f * d) {
                    val a = x / w * freq - phase * spd
                    val y = baseY - amp * (0.55f + 0.3f * Math.sin(a.toDouble()).toFloat() + 0.15f * Math.sin(a * 2.7 + 1.0).toFloat())
                    hills.lineTo(x, y)
                    x += 8f * d
                }
                hills.lineTo(w + 8f * d, h)
                hills.close()
                paint.color = if (layer == 0) Color.argb(120, 40, 70, 120) else Color.argb(190, 14, 34, 64)
                c.drawPath(hills, paint)
            }
            // clouds
            for (i in cloudX.indices) {
                val speed = 0.5f + (i % 3) * 0.35f
                val p = ((cloudX[i] - phase * speed) % 1.2f + 1.2f) % 1.2f - 0.1f
                val cw = w * 0.16f * cloudS[i]
                val ch = h * 0.07f * cloudS[i]
                val x = p * w
                val y = cloudY[i] * h
                paint.color = Color.argb(34 + 18 * (i % 3), 255, 255, 255)
                rect.set(x, y, x + cw, y + ch); c.drawOval(rect, paint)
                rect.set(x + cw * 0.25f, y - ch * 0.55f, x + cw * 0.75f, y + ch * 0.6f); c.drawOval(rect, paint)
                rect.set(x - cw * 0.3f, y + ch * 0.25f, x + cw * 0.5f, y + ch * 1.1f); c.drawOval(rect, paint)
            }
            // speed streaks
            paint.style = Paint.Style.STROKE
            paint.strokeCap = Paint.Cap.ROUND
            paint.strokeWidth = 1.2f * d
            for (i in streakX.indices) {
                val sp = 1.4f + (i % 3) * 0.5f
                val p = ((streakX[i] - phase * sp) % 1f + 1f) % 1f
                paint.color = Color.argb(50 + 20 * (i % 3), 255, 255, 255)
                c.drawLine(p * w, streakY[i] * h, p * w + w * 0.07f, streakY[i] * h, paint)
            }
            paint.style = Paint.Style.FILL

            val len = Math.min(w * 0.5f, h * 2.5f)
            val sc = len / 100f
            val wave = phase * 2.0 * Math.PI * 1.3
            jetPose(t, w, h)
            val cx = w * jbx + pOx
            val shake = Math.sin(phase * 900.0).toFloat() * boost * 0.8f * d
            val ev = if (state == 5) Math.sin(Math.PI * ((t - 6f) / 46f).coerceIn(0f, 1f)).toFloat() else 0f
            val cy = h * jby + Math.sin(wave).toFloat() * h * 0.03f + shake + pOy
            val pitch = -2f + Math.sin(wave + 1.0).toFloat() * 1.3f + pPitch
            val rl = len * 0.36f

            // ---- three Rafales (slots; a new flight slides in once all are down) ----
            for (i in 0..2) {
                var ax = w * slotX[i]
                if (state == 3) {
                    val u = ((t - i * 12f) / 55f).coerceIn(0f, 1f)
                    ax += (1f - u) * (1f - u) * w * 0.4f
                }
                txs[i] = ax
                tys[i] = h * slotY[i] + Math.sin(wave * 1.7 + i * 2.1).toFloat() * h * 0.02f + (if (i == tg) jink * h else 0f)
                tsz[i] = rl * slotS[i]
            }
            if (!alive[tg] && state != 2) tg = nextAlive()
            rx = txs[tg]
            ry = tys[tg]
            if (state != 2) captured = false
            for (i in 0..2) {
                if (!alive[i]) continue
                val rr = Math.sin(wave * 1.3 + 2.0 + i * 1.3).toFloat() * 1.5f - 1f
                drawRafale(c, txs[i], tys[i], tsz[i], rr, false, true)
            }
            // ---- J-10C wingman (behind, lower left) ----
            val jl = len * 0.42f
            val jx = w * wmx
            val jy = h * wmy + Math.sin(wave * 0.9 + 1.0).toFloat() * h * 0.015f
            val jRot = Math.sin(wave * 1.1 + 0.5).toFloat() * 1.2f - 1f
            drawJ10(c, jx, jy, jl, jRot, !(state in 1..2 && shooter == 1))

            drawJF(c, cx, cy, sc * pScale, pitch, boost + ev * 0.6f, state == 0 || state == 3 || state == 5 || shooter != 0, true, pRoll)

            // ---- enemy shot: the target Rafale fires, the JF-17 pops flares, the missile is decoyed ----
            if (state == 5) {
                val bx = acx - len * 0.30f
                val by = acy + len * 0.06f
                val sx0 = rx - tsz[tg] * 0.28f
                val sy0 = ry + tsz[tg] * 0.06f
                val jxn = cx + len * 0.12f
                paint.style = Paint.Style.FILL
                for (i in 0..4) {
                    val age = t - (16f + i * 3f)
                    if (age < 0f) continue
                    val life = 1f - age / 50f
                    if (life <= 0f) continue
                    for (k in 1..7) {
                        val a2 = age - k * 2.2f
                        if (a2 < 0f) break
                        paint.color = Color.argb((70 * life * (1f - k / 8f)).toInt(), 235, 235, 235)
                        c.drawCircle(flX(i, a2, bx, d), flY(i, a2, by, d), (2.2f + k * 0.5f) * d, paint)
                    }
                    val fx2 = flX(i, age, bx, d)
                    val fy2 = flY(i, age, by, d)
                    val fr = (3.2f + 1.2f * sinf(phase * 900f + i * 2f)) * d
                    paint.color = Color.argb((120 * life).toInt(), 255, 170, 60)
                    c.drawCircle(fx2, fy2, fr * 2.6f, paint)
                    paint.color = Color.argb((255 * Math.min(1f, life * 2f)).toInt(), 255, 244, 200)
                    c.drawCircle(fx2, fy2, fr, paint)
                }
                if (t < 60f) {
                    emAt(t - 1.5f, sx0, sy0, jxn, cy, bx, by, h, d)
                    val ppx = mpx
                    val ppy = mpy
                    emAt(t, sx0, sy0, jxn, cy, bx, by, h, d)
                    val px = mpx
                    val py = mpy
                    for (k in 1..14) {
                        val tau = t - k * 1.8f
                        if (tau < 0f) break
                        emAt(tau, sx0, sy0, jxn, cy, bx, by, h, d)
                        paint.color = Color.argb((190 * (1f - k / 15f)).toInt(), 255, 255, 255)
                        c.drawCircle(mpx, mpy, Math.max(0.6f, 2.8f - k * 0.14f) * d, paint)
                    }
                    val ang = (Math.atan2((py - ppy).toDouble(), (px - ppx).toDouble()) * 180.0 / Math.PI).toFloat()
                    val ms = sc * 0.7f
                    c.save()
                    c.translate(px, py)
                    c.rotate(ang)
                    c.scale(ms, ms)
                    c.translate(-37f, -32.2f)
                    paint.shader = lin(24f, 0f, 12f, 0f, Color.rgb(255, 205, 90), Color.argb(0, 255, 90, 0))
                    rect.set(12f, 31.2f, 25f, 33.2f)
                    c.drawOval(rect, paint)
                    paint.shader = null
                    drawMissile(c)
                    c.restore()
                    if (t < 6f) {
                        paint.color = Color.argb((230 * (1f - t / 6f)).toInt(), 255, 230, 150)
                        c.drawCircle(sx0, sy0, (4f + t * 2f) * d, paint)
                    }
                } else {
                    emAt(60f, sx0, sy0, jxn, cy, bx, by, h, d)
                    val f = ((t - 60f) / 18f).coerceIn(0f, 1f)
                    if (f < 1f) {
                        paint.color = Color.argb((220 * (1f - f)).toInt(), 255, 140, 40)
                        c.drawCircle(mpx, mpy, (5f + f * 26f) * d, paint)
                        paint.color = Color.argb((255 * (1f - f)).toInt(), 255, 240, 190)
                        c.drawCircle(mpx, mpy, (2f + 9f * (1f - f)) * d, paint)
                        paint.style = Paint.Style.STROKE
                        paint.strokeWidth = 1.3f * d
                        paint.color = Color.argb((200 * (1f - f)).toInt(), 255, 255, 255)
                        c.drawCircle(mpx, mpy, (4f + f * 38f) * d, paint)
                        paint.style = Paint.Style.FILL
                    }
                }
            }

            // ---- missile in flight (screen space) ----
            if (state == 1) {
                var sx = 0f
                var sy = 0f
                if (shooter == 0) {
                    val rp = Math.toRadians(pitch.toDouble())
                    val lx = (37f - 50f) * sc
                    val ly = (32.2f - 19f) * sc
                    sx = cx + (lx * Math.cos(rp) - ly * Math.sin(rp)).toFloat()
                    sy = cy + (lx * Math.sin(rp) + ly * Math.cos(rp)).toFloat()
                } else {
                    sx = jx + (34f - 50f) * (jl / 100f)
                    sy = jy + (30.15f - 19f) * (jl / 100f)
                }
                val tx = rx
                val ty = ry
                val arc = (if (shooter == 0) 0.08f else 0.12f) * arcMul
                fun mx(u: Float): Float { val e = u * u * 0.8f + u * 0.2f; return sx + (tx - sx) * e }
                fun my(u: Float): Float { val e = u * u * 0.8f + u * 0.2f; return sy + (ty - sy) * e - Math.sin(Math.PI * u).toFloat() * h * arc }
                val u = (t / 40f).coerceIn(0f, 1f)
                val tn = if (shooter == 0) 14 else 20
                for (k in 1..tn) {
                    val uu = u - k * 0.022f
                    if (uu < 0f) break
                    paint.color = Color.argb((190 * (1f - k / (tn + 1f))).toInt(), 255, 255, 255)
                    c.drawCircle(mx(uu), my(uu), Math.max(0.6f, 2.8f - k * 0.12f) * d, paint)
                }
                val px = mx(u)
                val py = my(u)
                val u2 = Math.min(1f, u + 0.02f)
                val ang = (Math.atan2((my(u2) - py).toDouble(), (mx(u2) - px).toDouble()) * 180.0 / Math.PI).toFloat()
                if (shooter == 0) {
                    val ms = sc * 0.8f
                    c.save()
                    c.translate(px, py)
                    c.rotate(ang)
                    c.scale(ms, ms)
                    c.translate(-37f, -32.2f)
                    paint.shader = lin(24f, 0f, 12f, 0f, Color.rgb(255, 205, 90), Color.argb(0, 255, 90, 0))
                    rect.set(12f, 31.2f, 25f, 33.2f)
                    c.drawOval(rect, paint)
                    paint.shader = null
                    drawMissile(c)
                    c.restore()
                } else {
                    val ms = (jl / 100f) * 1.15f
                    c.save()
                    c.translate(px, py)
                    c.rotate(ang)
                    c.scale(ms, ms)
                    c.translate(-34f, -30.15f)
                    paint.shader = lin(10f, 0f, -6f, 0f, Color.rgb(255, 210, 100), Color.argb(0, 255, 90, 0))
                    rect.set(-6f, 29.2f, 11f, 31.1f)
                    c.drawOval(rect, paint)
                    paint.shader = null
                    drawPL15(c)
                    c.restore()
                }
                // launch flash at the rail
                if (t < 5f) {
                    paint.color = Color.argb((230 * (1f - t / 5f)).toInt(), 255, 230, 150)
                    c.drawCircle(sx, sy, (4f + t * 2f) * d, paint)
                }
            }

            // ---- explosion and falling wreck ----
            if (state == 2) {
                if (!captured) { hx = rx; hy = ry; captured = true }
                // wreck tumbles down trailing black smoke and fire
                val wx = hx + t * wreckVx * d
                val wy = hy + t * t * wreckG * d
                for (k in 1..10) {
                    val tt = t - k * 2.5f
                    if (tt < 0f) break
                    paint.color = Color.argb((150 * (1f - k / 11f)).toInt(), 40, 40, 44)
                    c.drawCircle(hx + tt * wreckVx * d, hy + tt * tt * wreckG * d, (4f + k * 0.6f) * d, paint)
                }
                drawRafale(c, wx, wy, tsz[tg], t * wreckSpin, true, false)
                paint.color = Color.argb(210, 255, 140, 40)
                c.drawCircle(wx, wy, (3f + 1.5f * Math.sin(phase * 800.0).toFloat()) * d, paint)
                // blast
                if (t < 36f) {
                    val f = t / 36f
                    paint.color = Color.argb((220 * (1f - f)).toInt(), 255, 120, 30)
                    c.drawCircle(hx, hy, (8f + t * 0.9f) * d, paint)
                    paint.color = Color.argb((255 * (1f - f)).toInt(), 255, 235, 150)
                    c.drawCircle(hx, hy, (3f + 9f * (1f - f)) * d, paint)
                    paint.style = Paint.Style.STROKE
                    paint.strokeWidth = 1.5f * d
                    paint.color = Color.argb((200 * (1f - f)).toInt(), 255, 255, 255)
                    c.drawCircle(hx, hy, (6f + t * 1.7f) * d, paint)
                    for (k in 0..7) {
                        val a = k * Math.PI / 4.0 + 0.3
                        val r0 = (6f + t * 0.8f) * d
                        val r1 = (10f + t * 1.6f) * d
                        c.drawLine(hx + (Math.cos(a) * r0).toFloat(), hy + (Math.sin(a) * r0).toFloat(), hx + (Math.cos(a) * r1).toFloat(), hy + (Math.sin(a) * r1).toFloat(), paint)
                    }
                    paint.style = Paint.Style.FILL
                }
            }

            c.restore() // end scene layer
            if (state == 5) {
                paint.style = Paint.Style.FILL
                paint.shader = null
                paint.color = Color.argb((38 * (0.5f + 0.5f * sinf(t * 0.55f))).toInt(), 255, 30, 30)
                c.drawRect(0f, 0f, w, h, paint)
                if (t >= 60f && t < 66f) {
                    paint.color = Color.argb((120 * (1f - (t - 60f) / 6f)).toInt(), 255, 245, 220)
                    c.drawRect(0f, 0f, w, h, paint)
                }
            }
            // impact flash
            if (state == 2 && t < 5f) {
                paint.color = Color.argb((200 * (1f - t / 5f)).toInt(), 255, 255, 255)
                c.drawRect(0f, 0f, w, h, paint)
            }
            // cinematic vignette + letterbox bars
            paint.shader = vigI
            c.drawRect(0f, 0f, w, h, paint)
            paint.shader = null
            paint.color = Color.BLACK
            c.drawRect(0f, 0f, w, 4f * d, paint)
            c.drawRect(0f, h - 4f * d, w, h, paint)

            // ---- HUD ----
            val hc = Color.argb(205, 110, 255, 170)
            val hcDim = Color.argb(110, 110, 255, 170)
            paint.style = Paint.Style.STROKE
            paint.strokeCap = Paint.Cap.ROUND
            paint.strokeWidth = 1.3f * d
            paint.color = hc
            val m = 9f * d
            val b = 12f * d
            c.drawLine(m, m, m + b, m, paint); c.drawLine(m, m, m, m + b, paint)
            c.drawLine(w - m, m, w - m - b, m, paint); c.drawLine(w - m, m, w - m, m + b, paint)
            c.drawLine(m, h - m, m + b, h - m, paint); c.drawLine(m, h - m, m, h - m - b, paint)
            c.drawLine(w - m, h - m, w - m - b, h - m, paint); c.drawLine(w - m, h - m, w - m, h - m - b, paint)
            val fx = camMx(cx + len * 0.5f + 14f * d, cy)
            val fyy = camMy(cx + len * 0.5f + 14f * d, cy)
            paint.strokeWidth = 1.1f * d
            c.drawCircle(fx, fyy, 4.5f * d, paint)
            c.drawLine(fx - 10f * d, fyy, fx - 4.5f * d, fyy, paint)
            c.drawLine(fx + 4.5f * d, fyy, fx + 10f * d, fyy, paint)
            c.drawLine(fx, fyy - 4.5f * d, fx, fyy - 8f * d, paint)

            if (h > 80f * d) {
                // target brackets (current target bright, the others dim)
                for (i in 0..2) {
                    if (!alive[i]) continue
                    val cur = i == tg && (state == 0 || state == 1 || state == 5)
                    if (state == 3) continue
                    paint.color = if (cur && state == 1 && ((phase * 120f).toInt() % 2 == 0)) Color.rgb(255, 90, 80) else if (cur) hc else hcDim
                    paint.strokeWidth = (if (cur) 1.2f else 0.8f) * d
                    val bx = (tsz[i] * 0.5f + 5f * d) * camZ
                    val by = 11f * d * camZ
                    val k = (if (cur) 5f else 3.5f) * d
                    val x0 = camMx(txs[i], tys[i])
                    val y0 = camMy(txs[i], tys[i])
                    c.drawLine(x0 - bx, y0 - by, x0 - bx + k, y0 - by, paint); c.drawLine(x0 - bx, y0 - by, x0 - bx, y0 - by + k, paint)
                    c.drawLine(x0 + bx, y0 - by, x0 + bx - k, y0 - by, paint); c.drawLine(x0 + bx, y0 - by, x0 + bx, y0 - by + k, paint)
                    c.drawLine(x0 - bx, y0 + by, x0 - bx + k, y0 + by, paint); c.drawLine(x0 - bx, y0 + by, x0 - bx, y0 + by - k, paint)
                    c.drawLine(x0 + bx, y0 + by, x0 + bx - k, y0 + by, paint); c.drawLine(x0 + bx, y0 + by, x0 + bx, y0 + by - k, paint)
                }
                // scrolling speed / altitude tapes
                val top = h * 0.24f
                val range = h * 0.52f
                val step = range / 8f
                val off = (phase * h * 3f) % step
                paint.strokeWidth = 1f * d
                paint.color = hcDim
                for (i in 0..7) {
                    val y = top + i * step + off
                    val tl = if (i % 2 == 0) 7f * d else 4f * d
                    c.drawLine(m + 4f * d, y, m + 4f * d + tl, y, paint)
                    val y2 = top + i * step + (step - off)
                    val y2c = if (y2 > top + range) y2 - range else y2
                    c.drawLine(w - m - 4f * d, y2c, w - m - 4f * d - tl, y2c, paint)
                }
                paint.style = Paint.Style.FILL
                paint.typeface = Typeface.MONOSPACE
                paint.textSize = 9.5f * d
                paint.color = hc
                paint.textAlign = Paint.Align.LEFT
                val mach = 1.6f + boost * 0.3f
                c.drawText(String.format(Locale.US, "M %.2f", mach), m + 14f * d, h * 0.5f + 3.5f * d, paint)
                paint.textAlign = Paint.Align.RIGHT
                val alt = 32000 + (Math.sin(wave) * 120.0).toInt()
                c.drawText(alt.toString(), w - m - 14f * d, h * 0.5f + 3.5f * d, paint)
                paint.textSize = 7.5f * d
                paint.color = hcDim
                paint.textAlign = Paint.Align.LEFT
                c.drawText("MACH", m + 14f * d, h * 0.5f - 8f * d, paint)
                paint.textAlign = Paint.Align.RIGHT
                c.drawText("ALT FT", w - m - 14f * d, h * 0.5f - 8f * d, paint)
                // target details (top left)
                paint.textAlign = Paint.Align.LEFT
                paint.textSize = 7.5f * d
                val tx0 = m + 20f * d
                paint.color = hc
                c.drawText("TGT  RAFALE " + (tg + 1) + "/3", tx0, m + 10f * d, paint)
                paint.color = hcDim
                val rngKm = when (state) {
                    1 -> 38f * (1f - (t / 40f).coerceIn(0f, 1f))
                    else -> 38f + Math.sin(wave * 2.0).toFloat() * 0.6f
                }
                val l2 = when (state) {
                    1 -> String.format(Locale.US, "LOCK  RNG %.1f KM", rngKm)
                    5 -> if (t < 16f) "WARNING  MISSILE LAUNCH" else if (t < 60f) "FLARES  EVADING" else "MISSILE DECOYED"
                    2 -> "KILL CONFIRMED"
                    3 -> "NEW CONTACT"
                    else -> String.format(Locale.US, "RNG %.1f KM", rngKm)
                }
                if (state == 5) paint.color = Color.rgb(255, 96, 84)
                c.drawText(l2, tx0, m + 19f * d, paint)
                paint.color = hcDim
                c.drawText(if (state == 2) "SPD 0  FALLING" else "SPD M1.4  ALT 31K", tx0, m + 28f * d, paint)
                paint.textAlign = Paint.Align.CENTER
                paint.textSize = 7f * d
                paint.color = hcDim
                c.drawText("J-10C", jx, jy + 17f * d, paint)
                paint.textAlign = Paint.Align.CENTER
                paint.textSize = 8.5f * d
                paint.color = hc
                c.drawText("HDG 270", w * 0.5f, m + 8f * d, paint)
                val blink = ((phase * 90f).toInt() % 2) == 0
                val who = if (state == 0) (if (nextShot == 1) "J-10C" else "JF-17") else (if (shooter == 1) "J-10C" else "JF-17")
                val fox = if (shooter == 1) "FOX-3" else "FOX-2"
                when (state) {
                    0 -> { paint.color = hcDim; c.drawText(who + " RDY  TAP TO FIRE", w * 0.5f, h - m - 1f * d, paint) }
                    1 -> if (blink) c.drawText(who + "  " + fox + " AWAY", w * 0.5f, h - m - 1f * d, paint)
                    5 -> if (blink) { paint.color = Color.rgb(255, 96, 84); c.drawText("WARNING  EVADING  FLARES", w * 0.5f, h - m - 1f * d, paint) }
                    2 -> if (blink) { paint.color = Color.rgb(255, 210, 90); c.drawText(if (kills >= 3) "ALL 3 RAFALES DOWN" else "SPLASH " + kills + " OF 3", w * 0.5f, h - m - 1f * d, paint) }
                    else -> { paint.color = hcDim; c.drawText("RELOADING", w * 0.5f, h - m - 1f * d, paint) }
                }
                paint.textAlign = Paint.Align.LEFT
                paint.typeface = Typeface.DEFAULT
                drawControls(c, w, h, d, hc, hcDim)
                // kill pips (under the sound icon)
                paint.style = Paint.Style.FILL
                for (i in 0..2) {
                    paint.color = if (!alive[i]) Color.argb(235, 255, 210, 90) else hcDim
                    val px0 = w - 36f * d - 12f * d + i * 9f * d
                    rect.set(px0, m + 22f * d, px0 + 6f * d, m + 25f * d)
                    c.drawRect(rect, paint)
                }
            }
            paint.style = Paint.Style.FILL
            paint.shader = null
            c.restore()
        }
    }

    /** Little bar history (newest on the right) for the network widget. */
    private class SparkView(context: Context, private val color: Int) : View(context) {
        private val vals = FloatArray(30)
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val r = RectF()

        fun push(v: Float) {
            System.arraycopy(vals, 1, vals, 0, vals.size - 1)
            vals[vals.size - 1] = v
            invalidate()
        }

        override fun onDraw(c: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            val n = vals.size
            val slot = w / n
            val bw = slot * 0.62f
            var max = 100_000f
            for (v in vals) if (v > max) max = v
            for (i in 0 until n) {
                val bh = Math.max(bw, vals[i] / max * h)
                val a = 70 + 185 * i / (n - 1)
                paint.color = (color and 0x00FFFFFF) or (a shl 24)
                val x = i * slot + (slot - bw) / 2f
                r.set(x, h - bh, x + bw, h)
                c.drawRoundRect(r, bw / 2f, bw / 2f, paint)
            }
        }
    }

    /** Ring that sweeps from 0 to its value, with the percentage counting up in the middle. */
    private class Donut(
        context: Context,
        private val fraction: Float,
        private val color: Int,
        private val trackColor: Int,
        private val textColor: Int,
        private val subColor: Int
    ) : View(context) {
        private val d = resources.displayMetrics
        private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
        private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
        private val r = RectF()
        private var shown = 0f

        fun start(delay: Long) {
            ValueAnimator.ofFloat(0f, 1f).apply {
                startDelay = delay
                duration = 1000
                interpolator = PathInterpolator(0.2f, 0.9f, 0.25f, 1f)
                addUpdateListener { shown = it.animatedValue as Float; invalidate() }
                start()
            }
        }

        override fun onDraw(canvas: Canvas) {
            val s = minOf(width, height).toFloat()
            val sw = s * 0.105f
            val cx = width / 2f
            val cy = height / 2f
            val rad = s / 2f - sw / 2f - 1f
            r.set(cx - rad, cy - rad, cx + rad, cy + rad)
            ring.strokeWidth = sw
            ring.color = trackColor
            canvas.drawArc(r, 0f, 360f, false, ring)
            val sweep = 360f * fraction.coerceIn(0f, 1f) * shown
            if (sweep > 0.5f) {
                ring.color = color
                canvas.drawArc(r, -90f, sweep, false, ring)
            }
            val pct = (fraction * 100f * shown).toInt()
            text.color = textColor
            text.textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 26f, d)
            text.typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
            canvas.drawText("$pct%", cx, cy + text.textSize * 0.12f, text)
            text.color = subColor
            text.textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 10.5f, d)
            text.typeface = Typeface.DEFAULT
            canvas.drawText("USED", cx, cy + text.textSize * 0.12f + TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 16f, d), text)
        }
    }

    /** Small line icons drawn on a 24 x 24 grid (no resources). */
    private class Glyph(context: Context, private val kind: Int, tint0: Int) : View(context) {
        var tint: Int = tint0
            set(v) {
                field = v
                stroke.color = v
                fill.color = v
                invalidate()
            }
        private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE; strokeWidth = 1.9f; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND; color = tint0
        }
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL; color = tint0 }
        private val r = RectF()
        private val p = Path()

        override fun onDraw(c: Canvas) {
            val s = minOf(width, height) / 24f
            c.save()
            c.translate((width - 24f * s) / 2f, (height - 24f * s) / 2f)
            c.scale(s, s)
            when (kind) {
                TORCH -> {
                    r.set(8.5f, 2.5f, 15.5f, 7f); c.drawRoundRect(r, 1.2f, 1.2f, stroke)
                    r.set(9.5f, 7f, 14.5f, 21f); c.drawRoundRect(r, 2f, 2f, stroke)
                    c.drawCircle(12f, 12.5f, 1.5f, fill)
                }
                WIFI -> {
                    for (rad in floatArrayOf(4f, 8f, 12f)) {
                        r.set(12f - rad, 19f - rad, 12f + rad, 19f + rad)
                        c.drawArc(r, 225f, 90f, false, stroke)
                    }
                    c.drawCircle(12f, 19f, 1.3f, fill)
                }
                BT -> {
                    p.reset()
                    p.moveTo(7f, 8f); p.lineTo(17f, 16f); p.lineTo(12f, 20.5f); p.lineTo(12f, 3.5f); p.lineTo(17f, 8f); p.lineTo(7f, 16f)
                    c.drawPath(p, stroke)
                }
                CALC -> {
                    r.set(5f, 3f, 19f, 21f); c.drawRoundRect(r, 2.5f, 2.5f, stroke)
                    r.set(8f, 6f, 16f, 9.2f); c.drawRoundRect(r, 0.8f, 0.8f, stroke)
                    for (cx in floatArrayOf(9f, 12f, 15f)) for (cy in floatArrayOf(13f, 17f)) c.drawCircle(cx, cy, 1.1f, fill)
                }
                CAMERA -> {
                    r.set(3f, 7f, 21f, 20f); c.drawRoundRect(r, 3f, 3f, stroke)
                    c.drawCircle(12f, 13.5f, 3.6f, stroke)
                    p.reset(); p.moveTo(8.5f, 7f); p.lineTo(9.7f, 4.5f); p.lineTo(14.3f, 4.5f); p.lineTo(15.5f, 7f)
                    c.drawPath(p, stroke)
                }
                ALARM -> {
                    c.drawCircle(12f, 13.5f, 7f, stroke)
                    c.drawLine(12f, 9.5f, 12f, 13.5f, stroke); c.drawLine(12f, 13.5f, 15f, 15.5f, stroke)
                    c.drawLine(4f, 6f, 7f, 3.5f, stroke); c.drawLine(20f, 6f, 17f, 3.5f, stroke)
                }
                TIMER -> {
                    c.drawCircle(12f, 13.5f, 7.2f, stroke)
                    c.drawLine(10f, 2.8f, 14f, 2.8f, stroke); c.drawLine(12f, 2.8f, 12f, 6.2f, stroke)
                    c.drawLine(12f, 13.5f, 15f, 9.8f, stroke)
                }
                CALENDAR -> {
                    r.set(4f, 5f, 20f, 20f); c.drawRoundRect(r, 3f, 3f, stroke)
                    c.drawLine(4f, 10f, 20f, 10f, stroke)
                    c.drawLine(8f, 3f, 8f, 6.8f, stroke); c.drawLine(16f, 3f, 16f, 6.8f, stroke)
                    for (cx in floatArrayOf(8.5f, 12f, 15.5f)) c.drawCircle(cx, 13.5f, 1f, fill)
                    for (cx in floatArrayOf(8.5f, 12f)) c.drawCircle(cx, 17f, 1f, fill)
                }
                FOLDER -> {
                    p.reset()
                    p.moveTo(3f, 7f); p.lineTo(9f, 7f); p.lineTo(11f, 9.5f); p.lineTo(21f, 9.5f); p.lineTo(21f, 19f); p.lineTo(3f, 19f); p.close()
                    c.drawPath(p, stroke)
                }
                SETTINGS -> {
                    c.drawLine(4f, 7f, 20f, 7f, stroke); c.drawLine(4f, 12f, 20f, 12f, stroke); c.drawLine(4f, 17f, 20f, 17f, stroke)
                    c.drawCircle(9f, 7f, 2.2f, fill); c.drawCircle(15f, 12f, 2.2f, fill); c.drawCircle(8f, 17f, 2.2f, fill)
                }
                DROP -> {
                    p.reset()
                    p.moveTo(12f, 3.5f)
                    p.cubicTo(12f, 3.5f, 5.5f, 10.5f, 5.5f, 14.8f)
                    p.cubicTo(5.5f, 18.4f, 8.4f, 21f, 12f, 21f)
                    p.cubicTo(15.6f, 21f, 18.5f, 18.4f, 18.5f, 14.8f)
                    p.cubicTo(18.5f, 10.5f, 12f, 3.5f, 12f, 3.5f)
                    p.close()
                    c.drawPath(p, fill)
                }
                BATTERY -> {
                    r.set(3.5f, 7.5f, 19f, 16.5f); c.drawRoundRect(r, 2.2f, 2.2f, stroke)
                    r.set(20.2f, 10.5f, 21.8f, 13.5f); c.drawRoundRect(r, 0.6f, 0.6f, fill)
                    r.set(5.8f, 9.8f, 13.5f, 14.2f); c.drawRoundRect(r, 0.8f, 0.8f, fill)
                }
                STORAGE -> {
                    r.set(6f, 3.5f, 18f, 8f); c.drawOval(r, stroke)
                    c.drawLine(6f, 5.75f, 6f, 18.2f, stroke); c.drawLine(18f, 5.75f, 18f, 18.2f, stroke)
                    r.set(6f, 8.75f, 18f, 13.25f); c.drawArc(r, 0f, 180f, false, stroke)
                    r.set(6f, 14f, 18f, 18.5f); c.drawArc(r, 0f, 180f, false, stroke)
                }
                MEMORY -> {
                    r.set(6.5f, 6.5f, 17.5f, 17.5f); c.drawRoundRect(r, 2f, 2f, stroke)
                    r.set(9.5f, 9.5f, 14.5f, 14.5f); c.drawRoundRect(r, 0.8f, 0.8f, fill)
                    for (v in floatArrayOf(9.5f, 12f, 14.5f)) {
                        c.drawLine(v, 3.5f, v, 6.5f, stroke); c.drawLine(v, 17.5f, v, 20.5f, stroke)
                        c.drawLine(3.5f, v, 6.5f, v, stroke); c.drawLine(17.5f, v, 20.5f, v, stroke)
                    }
                }
                SEARCH -> {
                    c.drawCircle(10.5f, 10.5f, 5.8f, stroke)
                    c.drawLine(14.8f, 14.8f, 20f, 20f, stroke)
                }
                CLOCK -> {
                    c.drawCircle(12f, 12f, 8.5f, stroke)
                    c.drawLine(12f, 7f, 12f, 12f, stroke); c.drawLine(12f, 12f, 15.6f, 14.2f, stroke)
                }
                VOLUME -> {
                    p.reset()
                    p.moveTo(4f, 9.5f); p.lineTo(8f, 9.5f); p.lineTo(13f, 5.5f); p.lineTo(13f, 18.5f); p.lineTo(8f, 14.5f); p.lineTo(4f, 14.5f); p.close()
                    c.drawPath(p, stroke)
                    r.set(9f, 8.5f, 17f, 15.5f); c.drawArc(r, -55f, 110f, false, stroke)
                    r.set(8f, 5f, 21f, 19f); c.drawArc(r, -50f, 100f, false, stroke)
                }
                PLUS -> {
                    c.drawLine(12f, 5f, 12f, 19f, stroke); c.drawLine(5f, 12f, 19f, 12f, stroke)
                }
                CHECK -> {
                    p.reset(); p.moveTo(5f, 12.5f); p.lineTo(10f, 17.5f); p.lineTo(19f, 7f)
                    c.drawPath(p, stroke)
                }
                EDIT -> {
                    p.reset()
                    p.moveTo(4.5f, 19.5f); p.lineTo(5.6f, 14.8f); p.lineTo(15.4f, 5f); p.lineTo(19f, 8.6f); p.lineTo(9.2f, 18.4f); p.close()
                    c.drawPath(p, stroke)
                    c.drawLine(13f, 7.4f, 16.6f, 11f, stroke)
                }
            }
            c.restore()
        }

        companion object {
            const val TORCH = 0
            const val WIFI = 1
            const val BT = 2
            const val CALC = 3
            const val CAMERA = 4
            const val ALARM = 5
            const val TIMER = 6
            const val CALENDAR = 7
            const val FOLDER = 8
            const val SETTINGS = 9
            const val DROP = 10
            const val BATTERY = 11
            const val STORAGE = 12
            const val MEMORY = 13
            const val SEARCH = 14
            const val EDIT = 15
            const val PLUS = 16
            const val CHECK = 17
            const val CLOCK = 18
            const val VOLUME = 19
        }
    }

    private companion object {
        const val WATER_MAX = 20
        const val AW_HOST_ID = 0x7351
        const val READOUT_SP = 44f // every big number (day, cups, battery, clock, stopwatch)
        const val MAX_APP_RESULTS = 5
    }
}
