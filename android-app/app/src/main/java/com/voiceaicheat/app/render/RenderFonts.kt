package com.voiceaicheat.app.render

import android.content.Context
import android.graphics.Typeface

/**
 * Loads bundled DejaVuSans.ttf from assets/fonts/ once at app startup.
 * Falls back cleanly to Typeface.SANS_SERIF in JVM unit tests.
 */
object RenderFonts {
    @Volatile
    private var cached: Typeface? = null

    fun init(context: Context) {
        if (cached != null) return
        cached = try {
            Typeface.createFromAsset(context.assets, "fonts/DejaVuSans.ttf")
        } catch (_: Exception) {
            Typeface.SANS_SERIF
        }
    }

    val dejavu: Typeface
        get() = cached ?: Typeface.SANS_SERIF
}
