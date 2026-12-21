package com.jarvis.assistant

import android.content.Context

/** Simple key/value settings (API keys, persona, voice language...). Stored in app-private storage. */
object Prefs {
    private fun sp(c: Context) = c.getSharedPreferences("jarvis", Context.MODE_PRIVATE)

    fun get(c: Context, k: String, d: String = ""): String = sp(c).getString(k, d) ?: d

    fun put(c: Context, k: String, v: String) {
        sp(c).edit().putString(k, v).apply()
    }

    fun flag(c: Context, k: String, d: Boolean): Boolean = get(c, k, if (d) "1" else "0") == "1"
}
