package com.jarvis.assistant

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.provider.OpenableColumns
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicBoolean

/** Offline model files: download (resumable), import from phone storage, list, delete. */
object ModelStore {

    class Cancelled : Exception("Download cancel ho gaya")

    fun dir(ctx: Context): File {
        val d = File(ctx.filesDir, "models")
        d.mkdirs()
        return d
    }

    fun list(ctx: Context): List<File> =
        (dir(ctx).listFiles() ?: emptyArray<File>())
            .filter { it.isFile && !it.name.endsWith(".part") }
            .sortedBy { it.name }

    private fun safeName(raw: String): String {
        val n = raw.substringAfterLast('/').replace(Regex("[^A-Za-z0-9._-]"), "_").trim('.', '_')
        return if (n.isEmpty()) "model.bin" else n.take(80)
    }

    fun pathOf(ctx: Context, name: String): String? {
        if (name.isBlank() || name != safeName(name)) return null
        val f = File(dir(ctx), name)
        return if (f.isFile) f.absolutePath else null
    }

    fun delete(ctx: Context, name: String): Boolean {
        if (name != safeName(name)) return false
        File(dir(ctx), name + ".part").delete()
        return File(dir(ctx), name).delete()
    }

    fun onWifi(ctx: Context): Boolean {
        val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
        return caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
    }

    /** Downloads with resume. Returns the saved file name. progress(done, total) total is -1 if unknown. */
    fun download(ctx: Context, url: String, cancel: AtomicBoolean, progress: (Long, Long) -> Unit): String {
        if (!url.startsWith("https://")) throw IOException("Sirf https link chalega")
        if (Prefs.flag(ctx, "wifi_only", true) && !onWifi(ctx)) {
            throw IOException("Wi-Fi nahi hai. Wi-Fi se jodo ya Models tab mein 'Sirf Wi-Fi par download' band karo.")
        }
        val u = URL(url)
        val name = safeName(u.path)
        val folder = dir(ctx)
        val part = File(folder, "$name.part")
        val target = File(folder, name)
        var existing = if (part.exists()) part.length() else 0L

        val c = u.openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 15000
            c.readTimeout = 30000
            c.setRequestProperty("User-Agent", "JarvisAndroid/0.1")
            if (existing > 0) c.setRequestProperty("Range", "bytes=$existing-")
            val code = c.responseCode
            if (code == 200 && existing > 0) {
                part.delete()
                existing = 0L
            }
            if (code != 200 && code != 206) {
                throw IOException(
                    if (code == 401 || code == 403) "HTTP $code: ye file login/permission maangti hai. Phone mein download karke 'File chuno' se import karo."
                    else "HTTP $code"
                )
            }
            val len = c.contentLengthLong
            val total = if (len > 0) len + existing else -1L
            if (total > 0 && folder.usableSpace < (total - existing) + 100L * 1024 * 1024) {
                throw IOException("Storage kam hai")
            }
            var done = existing
            var lastTick = 0L
            c.inputStream.use { input ->
                FileOutputStream(part, existing > 0).use { out ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        if (cancel.get()) throw Cancelled()
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        done += n
                        val now = System.currentTimeMillis()
                        if (now - lastTick > 500) {
                            lastTick = now
                            progress(done, total)
                        }
                    }
                }
            }
            progress(done, total)
            if (target.exists()) target.delete()
            if (!part.renameTo(target)) throw IOException("File save nahi ho payi")
            return name
        } finally {
            c.disconnect()
        }
    }

    /** Copies a file the user picked from phone storage. */
    fun importFrom(ctx: Context, uri: Uri, progress: (Long, Long) -> Unit): String {
        var display = ""
        var size = -1L
        ctx.contentResolver.query(uri, null, null, null, null)?.use { c ->
            if (c.moveToFirst()) {
                val ni = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                val si = c.getColumnIndex(OpenableColumns.SIZE)
                if (ni >= 0) display = c.getString(ni) ?: ""
                if (si >= 0 && !c.isNull(si)) size = c.getLong(si)
            }
        }
        val name = safeName(if (display.isEmpty()) "model.bin" else display)
        val target = File(dir(ctx), name)
        val part = File(dir(ctx), "$name.part")
        if (size > 0 && dir(ctx).usableSpace < size + 100L * 1024 * 1024) throw IOException("Storage kam hai")
        val input = ctx.contentResolver.openInputStream(uri) ?: throw IOException("File khul nahi payi")
        input.use { inp ->
            FileOutputStream(part).use { out ->
                val buf = ByteArray(256 * 1024)
                var done = 0L
                var lastTick = 0L
                while (true) {
                    val n = inp.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    done += n
                    val now = System.currentTimeMillis()
                    if (now - lastTick > 500) {
                        lastTick = now
                        progress(done, size)
                    }
                }
                progress(done, size)
            }
        }
        if (target.exists()) target.delete()
        if (!part.renameTo(target)) throw IOException("File save nahi ho payi")
        return name
    }
}
