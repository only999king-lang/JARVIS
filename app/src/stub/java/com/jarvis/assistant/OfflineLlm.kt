package com.jarvis.assistant

/** Placeholder used by the normal APK. The real engine lives in src/offline and is built with -Poffline=true. */
object OfflineLlm {
    const val SUPPORTED = false

    fun generate(modelPath: String, prompt: String): String {
        throw IllegalStateException("Is APK mein offline engine nahi hai. 'Offline build' wali APK install karo.")
    }

    fun close() {}
}
