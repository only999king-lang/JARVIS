package com.jarvis.assistant

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.util.Base64
import java.io.ByteArrayOutputStream
import java.util.Locale
import java.util.concurrent.Executors

/**
 * Screen share. The user allows it once (Android shows its own permission box), then Jarvis can
 * grab the current screen on request and ask Gemini about it. Android always shows a "sharing
 * screen" indicator while this runs. Say stop / press "Band karo" to end it.
 */
class ScreenService : Service() {

    private var projection: MediaProjection? = null
    private var reader: ImageReader? = null
    private var display: VirtualDisplay? = null
    private var held: Image? = null
    private val lock = Any()
    private var frameThread: HandlerThread? = null
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private val io = Executors.newSingleThreadExecutor()

    @Volatile
    private var capturing = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        instance = this
        tts = TextToSpeech(this) { st ->
            if (st == TextToSpeech.SUCCESS) {
                ttsReady = true
                tts?.setPitch(0.9f)
                val r = tts?.setLanguage(Locale.forLanguageTag(Prefs.get(this, "tts_lang", "hi-IN")))
                if (r == TextToSpeech.LANG_MISSING_DATA || r == TextToSpeech.LANG_NOT_SUPPORTED) {
                    tts?.setLanguage(Locale("en", "IN"))
                }
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> if (intent != null) begin(intent)
            ACTION_CAPTURE -> {
                if (ready) {
                    capture("")
                } else {
                    showResult("Screen share band hai. Jarvis app kholkar 'screen dekho' bolo.")
                    stopSelf()
                }
            }
            ACTION_STOP -> {
                release()
                stopForeground(true)
                stopSelf()
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        release()
        tts?.shutdown()
        if (instance === this) instance = null
        super.onDestroy()
    }

    // ------------------------------------------------------------ start / stop

    @Suppress("DEPRECATION")
    private fun readData(intent: Intent): Intent? =
        if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra("data", Intent::class.java)
        else intent.getParcelableExtra("data")

    private fun begin(intent: Intent) {
        startFg()
        val data = readData(intent)
        if (data == null) {
            stopForeground(true)
            stopSelf()
            return
        }
        release()
        try {
            val code = intent.getIntExtra("code", 0)
            val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            val p = mpm.getMediaProjection(code, data)
            p.registerCallback(object : MediaProjection.Callback() {
                override fun onStop() {
                    release()
                    stopForeground(true)
                    stopSelf()
                }
            }, Handler(Looper.getMainLooper()))

            val dm = resources.displayMetrics
            val w = dm.widthPixels
            val h = dm.heightPixels
            val t = HandlerThread("jarvis-frames")
            t.start()
            frameThread = t
            val r = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 3)
            r.setOnImageAvailableListener(ImageReader.OnImageAvailableListener { rd ->
                val img = rd.acquireLatestImage()
                if (img != null) {
                    synchronized(lock) {
                        held?.close()
                        held = img
                    }
                }
            }, Handler(t.looper))
            reader = r
            display = p.createVirtualDisplay(
                "jarvis-screen", w, h, dm.densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, r.surface, null, null
            )
            projection = p
            ready = true
        } catch (e: Exception) {
            release()
            showResult("Screen share shuru nahi ho paya: ${e.message ?: e.javaClass.simpleName}")
            stopForeground(true)
            stopSelf()
        }
    }

    private fun release() {
        ready = false
        synchronized(lock) {
            held?.close()
            held = null
        }
        display?.release()
        display = null
        reader?.close()
        reader = null
        frameThread?.quitSafely()
        frameThread = null
        val p = projection
        projection = null
        try {
            p?.stop()
        } catch (e: Exception) {
            // already stopped
        }
    }

    // ------------------------------------------------------------ capture + ask

    /** Called from the app (after it moved itself to the background) or from the notification button. */
    fun capture(question: String) {
        if (!ready) {
            showResult("Screen share ON nahi hai.")
            return
        }
        if (capturing) return
        capturing = true
        io.execute {
            try {
                val b64 = grab() ?: throw IllegalStateException("screen ka frame nahi mila, dobara try karo")
                deliver(ask(b64, question))
            } catch (e: Exception) {
                deliver("Screen nahi dekh paya: ${e.message ?: e.javaClass.simpleName}")
            } finally {
                capturing = false
            }
        }
    }

    private fun grab(): String? {
        return synchronized(lock) {
            val img = held ?: return@synchronized null
            val plane = img.planes[0]
            val buf = plane.buffer
            buf.rewind()
            val pixelStride = plane.pixelStride
            val rowPadding = plane.rowStride - pixelStride * img.width
            val bmp = Bitmap.createBitmap(img.width + rowPadding / pixelStride, img.height, Bitmap.Config.ARGB_8888)
            bmp.copyPixelsFromBuffer(buf)
            val cropped = Bitmap.createBitmap(bmp, 0, 0, img.width, img.height)
            val longest = Math.max(cropped.width, cropped.height)
            val scaled = if (longest > 1024) {
                val ratio = 1024f / longest
                Bitmap.createScaledBitmap(cropped, (cropped.width * ratio).toInt(), (cropped.height * ratio).toInt(), true)
            } else {
                cropped
            }
            val out = ByteArrayOutputStream()
            scaled.compress(Bitmap.CompressFormat.JPEG, 80, out)
            Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
        }
    }

    private fun ask(b64: String, question: String): String {
        val key = Prefs.get(this, "gemini_key").trim()
        if (key.isEmpty()) return "Screen dekhne ke liye Gemini API key chahiye. Settings mein daalo."
        val model = Prefs.get(this, "gemini_model", "gemini-2.0-flash").ifBlank { "gemini-2.0-flash" }
        val name = Prefs.get(this, "user_name", "Boss")
        val system = "You are JARVIS, the personal assistant of $name. The user shared a screenshot of their phone screen. " +
            "Reply in Hinglish (Hindi in Roman letters mixed with English), in at most 4 short sentences, no markdown, no emojis. " +
            "Be honest if something is unreadable. Never repeat passwords, card numbers or OTPs aloud."
        val prompt = if (question.isBlank()) {
            "Is screen par kya hai? Short mein samjhao aur zaroori cheezein batao."
        } else {
            "User ne kaha: \"$question\". Screen dekhkar iska jawab do."
        }
        CloudLog.add(this, "gemini", "screen-photo (tumne manga)", b64.length)
        return AiEngine.geminiVision(key, model, system, prompt, b64)
    }

    private fun deliver(text: String) {
        lastResult = text
        showResult(text)
        if (ttsReady && Prefs.flag(this, "voice_out", true)) {
            val clean = text.filter { !Character.isSurrogate(it) && it !in "*_#`" }.take(1200)
            tts?.speak(clean, TextToSpeech.QUEUE_FLUSH, null, "screen")
        }
    }

    // ------------------------------------------------------------ notifications

    private fun nm(): NotificationManager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    private fun startFg() {
        nm().createNotificationChannel(NotificationChannel(CH_FG, "Screen share", NotificationManager.IMPORTANCE_LOW))
        val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        val look = PendingIntent.getService(this, 10, Intent(this, ScreenService::class.java).setAction(ACTION_CAPTURE), flags)
        val stop = PendingIntent.getService(this, 11, Intent(this, ScreenService::class.java).setAction(ACTION_STOP), flags)
        val icon = android.graphics.drawable.Icon.createWithResource(this, R.drawable.ic_stat)
        val n = Notification.Builder(this, CH_FG)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle("Jarvis screen share ON")
            .setContentText("'Dekho' dabao to Jarvis screen dekhkar batayega")
            .setOngoing(true)
            .addAction(Notification.Action.Builder(icon, "Dekho", look).build())
            .addAction(Notification.Action.Builder(icon, "Band karo", stop).build())
            .build()
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIF_FG, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        } else {
            startForeground(NOTIF_FG, n)
        }
    }

    private fun showResult(text: String) {
        nm().createNotificationChannel(NotificationChannel(CH_RES, "Jarvis jawab", NotificationManager.IMPORTANCE_HIGH))
        val open = PendingIntent.getActivity(
            this, 12,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val n = Notification.Builder(this, CH_RES)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle("Jarvis")
            .setContentText(text.take(100))
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        nm().notify(NOTIF_RES, n)
    }

    companion object {
        const val ACTION_START = "com.jarvis.assistant.SCREEN_START"
        const val ACTION_CAPTURE = "com.jarvis.assistant.SCREEN_CAPTURE"
        const val ACTION_STOP = "com.jarvis.assistant.SCREEN_STOP"
        private const val CH_FG = "jarvis_screen"
        private const val CH_RES = "jarvis_screen_result"
        private const val NOTIF_FG = 2
        private const val NOTIF_RES = 3

        @Volatile
        var ready = false

        @Volatile
        var instance: ScreenService? = null

        @Volatile
        var lastResult: String? = null
    }
}
