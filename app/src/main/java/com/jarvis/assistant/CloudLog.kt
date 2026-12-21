package com.jarvis.assistant

import android.content.Context
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Keeps a short local record of every time something is sent to a cloud AI (never the content itself). */
object CloudLog {
    private const val FILE = "cloud_log.txt"
    private const val MAX_LINES = 150

    @Synchronized
    fun add(ctx: Context, provider: String, kind: String, chars: Int, app: String = "") {
        try {
            val f = File(ctx.filesDir, FILE)
            val t = SimpleDateFormat("dd MMM HH:mm:ss", Locale.ENGLISH).format(Date())
            val line = "$t  $provider  $kind  ${chars} chars" + (if (app.isNotEmpty()) "  app=$app" else "")
            val lines = (if (f.exists()) f.readLines() else emptyList()) + line
            f.writeText(lines.takeLast(MAX_LINES).joinToString("\n") + "\n")
        } catch (e: Exception) { }
    }

    @Synchronized
    fun read(ctx: Context): String {
        val f = File(ctx.filesDir, FILE)
        return if (f.exists()) f.readLines().reversed().joinToString("\n") else ""
    }

    @Synchronized
    fun clear(ctx: Context) {
        try { File(ctx.filesDir, FILE).delete() } catch (e: Exception) { }
    }
}
