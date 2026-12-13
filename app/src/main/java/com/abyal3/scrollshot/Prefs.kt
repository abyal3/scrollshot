package com.abyal3.scrollshot

import android.content.Context

class Prefs(context: Context) {
    private val sp = context.getSharedPreferences("scrollshot", Context.MODE_PRIVATE)

    var offerAfterScreenshot: Boolean
        get() = sp.getBoolean("offer", true)
        set(v) = sp.edit().putBoolean("offer", v).apply()

    var maxScreens: Int
        get() = sp.getInt("max_screens", 20)
        set(v) = sp.edit().putInt("max_screens", v).apply()

    var offerSeconds: Int
        get() = sp.getInt("offer_seconds", 6)
        set(v) = sp.edit().putInt("offer_seconds", v).apply()

    var saveDebugFrames: Boolean
        get() = sp.getBoolean("debug_frames", false)
        set(v) = sp.edit().putBoolean("debug_frames", v).apply()

    var githubToken: String
        get() = sp.getString("gh_token", "") ?: ""
        set(v) = sp.edit().putString("gh_token", v.trim()).apply()
}
