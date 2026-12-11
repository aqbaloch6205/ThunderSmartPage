package com.thunder.smartpage

import android.app.Activity
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Liquid glass clock style: long-press the widget -> widget settings (also opens once when it is added, can be skipped).
 * The choice is kept per widget and becomes the style of the Smart page card too.
 */
class GlassClockStyleActivity : Activity() {

    companion object {
        const val EXTRA_FROM_TAP = "from_tap"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val id = intent?.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID) ?: AppWidgetManager.INVALID_APPWIDGET_ID
        // back / outside tap keeps the widget with its current style
        setResult(RESULT_OK, Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id))
        val night = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        val fg = if (night) Color.WHITE else Color.rgb(24, 26, 32)
        val sub = if (night) Color.argb(170, 255, 255, 255) else Color.argb(150, 24, 26, 32)
        val accent = Color.rgb(90, 170, 255)
        val d = resources.displayMetrics.density
        val current = GlassClockPrefs.style(this, id)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((22 * d).toInt(), (22 * d).toInt(), (22 * d).toInt(), (16 * d).toInt())
            background = GradientDrawable().apply { cornerRadius = 28 * d; setColor(if (night) Color.rgb(28, 30, 38) else Color.rgb(246, 248, 252)) }
        }
        if (intent?.getBooleanExtra(EXTRA_FROM_TAP, false) == true) {
            // tapped on the home screen: the clock app first, the style under it
            root.addView(TextView(this).apply {
                text = "Open Clock"
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                gravity = Gravity.CENTER
                setPadding(0, (14 * d).toInt(), 0, (14 * d).toInt())
                background = GradientDrawable().apply { cornerRadius = 20 * d; setColor(accent) }
                setOnClickListener {
                    try { startActivity(Intent(android.provider.AlarmClock.ACTION_SHOW_ALARMS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (_: Throwable) { }
                    finish()
                }
            }, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = (18 * d).toInt() })
        }
        root.addView(TextView(this).apply {
            text = "Glass style"
            setTextColor(fg)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        })
        fun option(style: Int, title: String, desc: String) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding((18 * d).toInt(), (14 * d).toInt(), (18 * d).toInt(), (14 * d).toInt())
                background = GradientDrawable().apply {
                    cornerRadius = 20 * d
                    setColor(if (style == current) Color.argb(46, 90, 170, 255) else Color.argb(if (night) 22 else 14, 128, 128, 128))
                    if (style == current) setStroke((1.5f * d).toInt(), accent)
                }
                isClickable = true
                setOnClickListener { pick(id, style) }
            }
            row.addView(TextView(this).apply { text = title; setTextColor(fg); setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f); typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL) })
            row.addView(TextView(this).apply { text = desc; setTextColor(sub); setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f) })
            root.addView(row, LinearLayout.LayoutParams(-1, -2).apply { topMargin = (12 * d).toInt() })
        }
        option(GlassClock.STYLE_CLASSIC, "Classic glass", "Clear glass with bright refracting edges, like the Thunder lockscreen clock")
        option(GlassClock.STYLE_DOME, "Dome glass", "Rounded glass rods that magnify the wallpaper, with a glowing shadow")

        // signature line: chips, the picked one outlined
        root.addView(TextView(this).apply {
            text = "Signature"
            setTextColor(fg)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }, LinearLayout.LayoutParams(-2, -2).apply { topMargin = (20 * d).toInt() })
        val chips = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, (10 * d).toInt(), 0, (4 * d).toInt()) }
        val nowSlogan = GlassClockPrefs.slogan(this)
        for (s in listOf("") + GlassClockPrefs.SLOGANS) {
            val on = s == nowSlogan
            chips.addView(TextView(this).apply {
                text = if (s.isEmpty()) "Off" else s
                setTextColor(if (on) accent else fg)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
                setPadding((14 * d).toInt(), (9 * d).toInt(), (14 * d).toInt(), (9 * d).toInt())
                background = GradientDrawable().apply {
                    cornerRadius = 50 * d
                    setColor(if (on) Color.argb(40, 90, 170, 255) else Color.argb(if (night) 22 else 14, 128, 128, 128))
                    if (on) setStroke((1.5f * d).toInt(), accent)
                }
                setOnClickListener { GlassClockPrefs.setSlogan(this@GlassClockStyleActivity, s); pick(id, current) }
            }, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = (8 * d).toInt() })
        }
        root.addView(android.widget.HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(chips) })
        setContentView(root, android.view.ViewGroup.LayoutParams((resources.displayMetrics.widthPixels * 0.88f).toInt(), -2))
        window.setGravity(Gravity.CENTER)
    }

    private fun pick(id: Int, style: Int) {
        GlassClockPrefs.setStyle(this, id, style)
        val ids = AppWidgetManager.getInstance(this).getAppWidgetIds(ComponentName(this, LiquidGlassClockWidget::class.java))
        sendBroadcast(Intent(this, LiquidGlassClockWidget::class.java)
            .setAction(AppWidgetManager.ACTION_APPWIDGET_UPDATE)
            .putExtra(AppWidgetManager.EXTRA_APPWIDGET_IDS, ids)) // all: the signature is shared, the style is kept per widget
        setResult(RESULT_OK, Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id))
        finish()
    }
}

/** Glass style per widget; the last one picked is also the default (new widgets, the Smart page card). */
internal object GlassClockPrefs {
    private fun p(c: Context) = c.getSharedPreferences("glass_clock", Context.MODE_PRIVATE)
    fun style(c: Context, id: Int): Int = p(c).getInt("style_$id", defaultStyle(c))
    fun defaultStyle(c: Context): Int = p(c).getInt("style_default", GlassClock.STYLE_CLASSIC)
    val SLOGANS = listOf(
        "Beyond Limits.", "The Storm Begins Here.", "Power in Every Pulse.", "No Limits. No Compromise.",
        "Born to Be Different.", "Built to Break Limits.", "Redefine the Experience.", "More Than an OS.", "Thunder OS"
    )
    /** The signature line under the time; "" = none. Shared by every glass clock. */
    fun slogan(c: Context): String = p(c).getString("slogan", SLOGANS[0]) ?: ""
    fun setSlogan(c: Context, s: String) { p(c).edit().putString("slogan", s).apply() }
    fun setStyle(c: Context, id: Int, style: Int) {
        p(c).edit().putInt("style_$id", style).putInt("style_default", style).apply()
    }
}
