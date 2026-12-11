package com.thunder.smartpage

import android.util.Log

internal object GlassLog {
    const val TAG = "ThunderSmartPage"

    fun d(message: String) {
        if (Log.isLoggable(TAG, Log.DEBUG)) Log.d(TAG, message)
    }

    fun i(message: String) {
        Log.i(TAG, message)
    }

    fun e(message: String, t: Throwable? = null) {
        if (t == null) Log.e(TAG, message) else Log.e(TAG, message, t)
    }
}

/** Shared by the launcher side (engine) and this app: one hand-written Binder protocol, no AIDL tooling needed. */
internal object Proto {
    const val DESCRIPTOR = "com.thunder.smartpage.IPage"
    const val CB_DESCRIPTOR = "com.thunder.smartpage.IPageCallback"

    // launcher -> page service
    const val BEGIN = 1      // in: strong binder (callback). out: int 1 = ok, 0 = refused. Sync.
    const val SCROLL = 2     // in: float progress 0..1. Oneway.
    const val END = 3        // in: float velocityX (px/s), int cancelled. Oneway.
    const val CLOSE = 4      // in: int animated. Oneway.
    const val RECORD = 5     // in: string package (app opened from home). Oneway.
    const val SHOWING = 6    // out: int. Sync.

    const val PREPARE = 7    // build the (hidden) window ahead of the next swipe. Oneway.
    const val OPEN_SEARCH = 8  // in: strong binder (callback), int centreX, int top, int width, int height of the home Search pill (screen px). Oneway.
    const val CLOSE_SEARCH = 9 // in: int animated. Oneway.
    const val OPEN_PICKER = 10  // in: strong binder (callback). Opens the "Add widget" picker over the home screen. Oneway.
    const val CLOSE_PICKER = 11 // in: int animated. Oneway.
    const val ATTACH_CARD = 12  // in: int widgetId, strong binder hostToken, int displayId, int w, int h. out: int 1 + SurfacePackage, or 0. Sync.
    const val RESIZE_CARD = 13  // in: int widgetId, int w, int h. Oneway.
    const val RELEASE_CARD = 14 // in: int widgetId. Oneway.
    const val TAP_CARD = 15     // in: int widgetId, float x, float y (card px). Oneway.

    // page service -> launcher (callback binder)
    const val CB_PROGRESS = 1 // float 0..1
    const val CB_OPENED = 2
    const val CB_CLOSED = 3
    const val CB_SEARCH = 4   // int: 0 = search is closing (show the home pill again), 2 = search window gone
    const val CB_PICKER = 5   // int: 2 = picker window gone
    const val CB_PICKER_ADD = 6 // string flattened provider ComponentName, int hasUser, [UserHandle], int spanX, int spanY (0 = from the provider): put this widget on the home screen
}

/** Home screen size (cells) of each Thunder widget when it is put on a launcher page. */
internal object HomeWidgetSpecs {
    private val spans = mapOf(
        "toggles" to (4 to 2), "today" to (2 to 2), "recent" to (4 to 1), "water" to (2 to 2), "battery" to (2 to 2),
        "storage" to (4 to 2), "clock" to (4 to 2), "oemclock" to (4 to 2), "oemclockc" to (4 to 2), "glassclock" to (4 to 2), "nowplaying" to (4 to 2), "month" to (4 to 3),
        "volume" to (4 to 2), "stopwatch" to (4 to 2), "jf17" to (4 to 3), "network" to (2 to 2), "worldclock" to (4 to 2),
        "focus" to (4 to 2), "hijri" to (2 to 2)
    )

    fun spanOf(id: String): Pair<Int, Int> = spans[id] ?: (4 to 2)
}
