package com.davidleeds.spectrumvideo

import android.content.Context
import java.util.Locale

/** App language: "auto" (follow phone), "ko" or "en". */
object Lang {
    var en = false
    var pref = "auto"

    fun init(ctx: Context) {
        pref = ctx.getSharedPreferences("svm", Context.MODE_PRIVATE).getString("lang", "auto") ?: "auto"
        en = when (pref) {
            "ko" -> false
            "en" -> true
            else -> Locale.getDefault().language != "ko"
        }
    }

    fun save(ctx: Context, p: String) {
        ctx.getSharedPreferences("svm", Context.MODE_PRIVATE).edit().putString("lang", p).apply()
    }
}

/** Pick the Korean or English text depending on the current app language. */
fun T(ko: String, en: String): String = if (Lang.en) en else ko
