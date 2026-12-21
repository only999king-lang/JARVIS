package com.jarvis.assistant

import android.content.Context
import org.json.JSONObject
import org.vosk.Model
import org.vosk.Recognizer
import org.vosk.android.RecognitionListener
import org.vosk.android.SpeechService
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.ZipInputStream

/**
 * Offline Hindi speech recognition with Vosk. The model (about 42 MB) is downloaded once from the
 * official Vosk site, unzipped into app storage, and then works without internet.
 */
object OfflineVoice {
    const val MODEL_URL = "https://alphacephei.com/vosk/models/vosk-model-small-hi-0.22.zip"
    const val MODEL_DIR = "vosk-hi"

    private var model: Model? = null
    private var service: SpeechService? = null

    fun modelDir(ctx: Context): File = File(ctx.filesDir, MODEL_DIR)

    /** The unzipped folder holds the model files directly (am/, conf/, graph/ ...). */
    fun ready(ctx: Context): Boolean {
        val d = modelDir(ctx)
        return File(d, "am").isDirectory && File(d, "graph").isDirectory
    }

    /** Blocking download + unzip. Call from a background thread. */
    fun download(ctx: Context, progress: (Long, Long) -> Unit) {
        val tmp = File(ctx.cacheDir, "vosk-hi.zip")
        val conn = URL(MODEL_URL).openConnection() as HttpURLConnection
        conn.connectTimeout = 15000
        conn.readTimeout = 30000
        conn.connect()
        if (conn.responseCode !in 200..299) throw Exception("Download failed: HTTP ${conn.responseCode}")
        val total = conn.contentLengthLong
        conn.inputStream.use { input ->
            FileOutputStream(tmp).use { out ->
                val buf = ByteArray(64 * 1024)
                var done = 0L
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    done += n
                    progress(done, total)
                }
            }
        }
        val target = modelDir(ctx)
        target.deleteRecursively()
        target.mkdirs()
        ZipInputStream(tmp.inputStream()).use { zin ->
            var e = zin.nextEntry
            while (e != null) {
                // zip holds a top-level folder (vosk-model-small-hi-0.22/...); strip it
                val parts = e.name.split('/').drop(1).filter { it.isNotEmpty() }
                if (parts.isNotEmpty() && !e.isDirectory) {
                    val f = File(target, parts.joinToString("/"))
                    if (!f.canonicalPath.startsWith(target.canonicalPath)) throw Exception("Bad zip entry")
                    f.parentFile?.mkdirs()
                    FileOutputStream(f).use { zin.copyTo(it) }
                }
                zin.closeEntry()
                e = zin.nextEntry
            }
        }
        tmp.delete()
        if (!ready(ctx)) throw Exception("Model unzip ke baad files nahi mili")
    }

    fun isListening(): Boolean = service != null

    /** Starts listening. Callbacks run on Vosk's thread. */
    fun start(ctx: Context, onPartial: (String) -> Unit, onFinal: (String) -> Unit, onError: (String) -> Unit) {
        stop()
        try {
            val m = model ?: Model(modelDir(ctx).absolutePath).also { model = it }
            val rec = Recognizer(m, 16000.0f)
            val s = SpeechService(rec, 16000.0f)
            s.startListening(object : RecognitionListener {
                override fun onPartialResult(hypothesis: String?) {
                    val t = JSONObject(hypothesis ?: "{}").optString("partial")
                    if (t.isNotBlank()) onPartial(t)
                }
                override fun onResult(hypothesis: String?) {}
                override fun onFinalResult(hypothesis: String?) {
                    service = null
                    val t = JSONObject(hypothesis ?: "{}").optString("text")
                    if (t.isNotBlank()) onFinal(t) else onError("silence")
                }
                override fun onError(e: Exception?) {
                    service = null
                    onError(e?.message ?: "voice error")
                }
                override fun onTimeout() {
                    service = null
                    onError("timeout")
                }
            })
            service = s
        } catch (e: Exception) {
            service = null
            onError(e.message ?: "offline voice start nahi hua")
        }
    }

    fun stop() {
        service?.stop()
        service?.shutdown()
        service = null
    }

    fun release() {
        stop()
        model?.close()
        model = null
    }
}
