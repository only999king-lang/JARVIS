package com.jarvis.assistant

import android.content.Context
import android.speech.tts.TextToSpeech
import java.util.Locale

/** Small standalone voice used by the phone agent (works when the app screen is not open). */
object Speaker {
    private var tts: TextToSpeech? = null
    @Volatile private var ready = false
    private var pendingText: String? = null

    fun say(ctx: Context, text: String) {
        if (!Prefs.flag(ctx, "voice_out", true)) return
        val app = ctx.applicationContext
        val t = tts
        if (t != null && ready) {
            t.speak(text, TextToSpeech.QUEUE_FLUSH, null, "agent")
            return
        }
        pendingText = text
        if (t == null) {
            tts = TextToSpeech(app) { st ->
                if (st == TextToSpeech.SUCCESS) {
                    tts?.setPitch(0.9f)
                    tts?.setLanguage(Locale.forLanguageTag(Prefs.get(app, "tts_lang", "hi-IN")))
                    ready = true
                    pendingText?.let { tts?.speak(it, TextToSpeech.QUEUE_FLUSH, null, "agent") }
                    pendingText = null
                }
            }
        }
    }
}
