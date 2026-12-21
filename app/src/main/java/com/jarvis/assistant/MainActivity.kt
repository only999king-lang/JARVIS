package com.jarvis.assistant

import android.Manifest
import android.app.Activity
import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.media.projection.MediaProjectionManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.StatFs
import android.provider.Settings
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.webkit.JavascriptInterface
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import java.util.concurrent.Executors

class MainActivity : Activity() {

    private lateinit var web: WebView
    private lateinit var brain: Brain
    private var tts: TextToSpeech? = null
    private var recognizer: SpeechRecognizer? = null
    private val main = Handler(Looper.getMainLooper())
    private val io = Executors.newCachedThreadPool()
    private var pageReady = false
    private var conversation = false
    private var utteranceCounter = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        brain = Brain(applicationContext)
        conversation = Prefs.flag(this, "conversation", false)

        window.statusBarColor = Color.parseColor("#02060D")
        window.navigationBarColor = Color.parseColor("#02060D")

        web = WebView(this)
        web.setBackgroundColor(Color.parseColor("#02060D"))
        web.settings.javaScriptEnabled = true
        web.settings.domStorageEnabled = true
        web.addJavascriptInterface(Bridge(), "Android")
        web.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView?, url: String?) {
                pageReady = true
                js("setConversation(${if (conversation) "true" else "false"})")
                if (intent?.getBooleanExtra("listen", false) == true) {
                    intent.removeExtra("listen")
                    main.postDelayed({ startListening() }, 400)
                }
            }
        }
        setContentView(web)
        web.loadUrl("file:///android_asset/index.html")

        initTts()
        try {
            startForegroundService(Intent(this, JarvisService::class.java))
        } catch (e: Exception) {
            toast("Background service start nahi hui: ${e.message}")
        }
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent?.getBooleanExtra("listen", false) == true) {
            intent.removeExtra("listen")
            startListening()
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        recognizer?.destroy()
        tts?.shutdown()
    }

    // ------------------------------------------------------------ helpers

    private fun js(code: String) {
        runOnUiThread { if (pageReady) web.evaluateJavascript(code, null) }
    }

    private fun q(s: String): String = JSONObject.quote(s)

    private fun setState(s: String) = js("setState(${q(s)})")

    private fun toast(msg: String) = js("toast(${q(msg)})")

    // ------------------------------------------------------------ text to speech

    private fun initTts() {
        tts = TextToSpeech(this) { status ->
            if (status == TextToSpeech.SUCCESS) {
                tts?.setPitch(0.9f)
                applyTtsLang()
                tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) {
                        setState("speaking")
                    }

                    override fun onDone(utteranceId: String?) {
                        afterSpeaking()
                    }

                    @Deprecated("Deprecated in Java")
                    override fun onError(utteranceId: String?) {
                        afterSpeaking()
                    }
                })
            }
        }
    }

    private fun applyTtsLang() {
        val t = tts ?: return
        val tag = Prefs.get(this, "tts_lang", "hi-IN")
        val r = t.setLanguage(Locale.forLanguageTag(tag))
        if (r == TextToSpeech.LANG_MISSING_DATA || r == TextToSpeech.LANG_NOT_SUPPORTED) {
            t.setLanguage(Locale("en", "IN"))
            toast("Ye awaaz language is phone mein nahi hai. English voice use ho rahi hai.")
        }
    }

    private fun cleanForSpeech(text: String): String {
        val sb = StringBuilder()
        for (ch in text) {
            if (Character.isSurrogate(ch)) continue
            if (ch in "*_#`>~|") continue
            sb.append(ch)
        }
        return sb.toString().replace(Regex("https?://\\S+"), "link").take(1500)
    }

    private fun speak(text: String) {
        if (!Prefs.flag(this, "voice_out", true)) {
            setState("idle")
            if (conversation) startListening()
            return
        }
        val t = tts
        if (t == null) {
            setState("idle")
            return
        }
        utteranceCounter++
        t.speak(cleanForSpeech(text), TextToSpeech.QUEUE_FLUSH, null, "u$utteranceCounter")
    }

    private fun afterSpeaking() {
        setState("idle")
        if (conversation) main.post { startListening() }
    }

    // ------------------------------------------------------------ speech to text

    private fun startListening() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 1)
            toast("Mic ki permission do, phir mic dobara dabao.")
            return
        }
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            toast("Is phone mein speech recognition service nahi mili. Google app update/enable karo.")
            return
        }
        tts?.stop()
        if (Prefs.get(this, "voice_engine", "google") == "offline") {
            if (!OfflineVoice.ready(this)) {
                toast("Offline voice ka model abhi nahi hai. Settings mein 'Offline voice download' dabao.")
                return
            }
            recognizer?.destroy()
            OfflineVoice.start(
                this,
                onPartial = { t -> runOnUiThread { js("onPartial(${q(t)})") } },
                onFinal = { t -> runOnUiThread { js("onHeard(${q(t)})"); processText(t) } },
                onError = { e -> runOnUiThread {
                    setState("idle")
                    if (e != "silence" && e != "timeout") toast("Offline voice: $e")
                } }
            )
            setState("listening")
            return
        }
        recognizer?.destroy()
        val r = SpeechRecognizer.createSpeechRecognizer(this)
        r.setRecognitionListener(listener)
        recognizer = r
        val i = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
        i.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
        i.putExtra(RecognizerIntent.EXTRA_LANGUAGE, Prefs.get(this, "stt_lang", "hi-IN"))
        i.putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
        i.putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, packageName)
        r.startListening(i)
        setState("listening")
    }

    private fun stopListening() {
        recognizer?.cancel()
        OfflineVoice.stop()
        setState("idle")
    }

    private val listener = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) {}
        override fun onBeginningOfSpeech() {}
        override fun onBufferReceived(buffer: ByteArray?) {}
        override fun onEndOfSpeech() {}
        override fun onEvent(eventType: Int, params: Bundle?) {}

        override fun onRmsChanged(rmsdB: Float) {
            val level = ((rmsdB + 2f) / 12f).coerceIn(0f, 1f)
            js("onLevel($level)")
        }

        override fun onPartialResults(partialResults: Bundle?) {
            val t = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
            if (!t.isNullOrBlank()) js("onPartial(${q(t)})")
        }

        override fun onResults(results: Bundle?) {
            val t = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
            if (t.isNullOrBlank()) {
                setState("idle")
                return
            }
            js("onHeard(${q(t)})")
            processText(t)
        }

        override fun onError(error: Int) {
            setState("idle")
            if (error == SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS) {
                toast("Mic permission nahi hai.")
            } else if (error == SpeechRecognizer.ERROR_NETWORK || error == SpeechRecognizer.ERROR_NETWORK_TIMEOUT) {
                toast("Google voice recognition ko internet chahiye. Offline voice aage ke milestone mein aayegi.")
            }
            if (conversation) {
                conversation = false
                js("setConversation(false)")
            }
        }
    }

    // ------------------------------------------------------------ main flow

    private var pendingScreenQuestion: String? = null

    // ------------------------------------------------------------ offline models

    private val dlCancel = java.util.concurrent.atomic.AtomicBoolean(false)

    @Volatile
    private var modelBusy = false

    private fun modelProgress(state: String, name: String, done: Long, total: Long, msg: String) {
        val o = JSONObject().put("state", state).put("name", name).put("done", done).put("total", total).put("msg", msg)
        js("onModelProgress(${q(o.toString())})")
    }

    private fun downloadModel(url: String) {
        if (modelBusy) {
            toast("Pehle wala download/import chal raha hai.")
            return
        }
        modelBusy = true
        dlCancel.set(false)
        io.execute {
            try {
                modelProgress("downloading", "", 0, -1, "")
                val name = ModelStore.download(this, url, dlCancel) { d, t -> modelProgress("downloading", "", d, t, "") }
                modelProgress("done", name, 0, 0, "")
            } catch (e: ModelStore.Cancelled) {
                modelProgress("cancelled", "", 0, 0, "Download rok diya. Dobara dabaoge to wahin se aage badhega.")
            } catch (e: Exception) {
                modelProgress("error", "", 0, 0, e.message ?: e.javaClass.simpleName)
            } finally {
                modelBusy = false
            }
        }
    }

    private fun importModel(uri: Uri) {
        if (modelBusy) {
            toast("Pehle wala download/import chal raha hai.")
            return
        }
        modelBusy = true
        io.execute {
            try {
                modelProgress("downloading", "", 0, -1, "")
                val name = ModelStore.importFrom(this, uri) { d, t -> modelProgress("downloading", "", d, t, "") }
                modelProgress("done", name, 0, 0, "")
            } catch (e: Exception) {
                modelProgress("error", "", 0, 0, e.message ?: e.javaClass.simpleName)
            } finally {
                modelBusy = false
            }
        }
    }

    private fun isScreenAsk(text: String): Boolean {
        val t = Hinglish.normalize(text).lowercase(Locale.ROOT)
        if (!Regex("\\b(screen|skrin)\\b").containsMatchIn(t)) return false
        if (Regex("brightness|lock|record|shot|timeout|rotate|\\boff\\b|\\bon\\b").containsMatchIn(t)) return false
        return Regex("dekh|padh|batao|bata|kya|read|explain|samjh|see|look|likha|translate|summar|what").containsMatchIn(t)
    }

    private fun requestScreenShare() {
        val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        startActivityForResult(mpm.createScreenCaptureIntent(), REQ_SCREEN)
    }

    private fun askScreen(question: String) {
        if (Prefs.get(this, "gemini_key").isBlank()) {
            js("onReply(${q("Screen dekhne ke liye Gemini API key chahiye. Settings mein daal do.")},'none')")
            return
        }
        if (ScreenService.ready) {
            runScreenCapture(question)
        } else {
            pendingScreenQuestion = question
            js("onReply(${q("Pehle screen share allow karna padega. Android ka box aayega, 'Start now' dabao.")},'device')")
            requestScreenShare()
        }
    }

    private fun runScreenCapture(question: String) {
        setState("idle")
        js("onReply(${q("Theek hai, 3 second mein screen dekhta hu. Jo app dekhni hai wo khol lo, main jawab bolkar bataunga.")},'device')")
        main.postDelayed({ moveTaskToBack(true) }, 700)
        main.postDelayed({
            val svc = ScreenService.instance
            if (svc != null) svc.capture(question) else toast("Screen share band ho gaya hai.")
        }, 3300)
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_MODEL) {
            val uri = data?.data
            if (resultCode == RESULT_OK && uri != null) importModel(uri)
            return
        }
        if (requestCode != REQ_SCREEN) return
        val question = pendingScreenQuestion
        pendingScreenQuestion = null
        if (resultCode != RESULT_OK || data == null) {
            toast("Screen share allow nahi kiya.")
            return
        }
        val i = Intent(this, ScreenService::class.java)
            .setAction(ScreenService.ACTION_START)
            .putExtra("code", resultCode)
            .putExtra("data", data)
        startForegroundService(i)
        if (question != null) {
            main.postDelayed({ runScreenCapture(question) }, 1500)
        } else {
            toast("Screen share ON hai. Ab 'screen dekho' bolo.")
        }
    }

    override fun onResume() {
        super.onResume()
        val r = ScreenService.lastResult
        if (r != null) {
            ScreenService.lastResult = null
            js("onReply(${q(r)},'screen')")
        }
        val a = PhoneAgent.lastResult
        if (a != null) {
            PhoneAgent.lastResult = null
            js("onReply(${q(a)},'agent')")
        }
    }

    private fun processText(text: String) {
        if (isScreenAsk(text)) {
            runOnUiThread { askScreen(text) }
            return
        }
        setState("thinking")
        io.execute {
            val r = try {
                brain.handle(text)
            } catch (e: Exception) {
                Reply("Error aaya: ${e.message ?: e.javaClass.simpleName}", "error")
            }
            js("onReply(${q(r.text)},${q(r.source)})")
            runOnUiThread { speak(r.text) }
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        js("onPermissionsChanged()")
    }

    // ------------------------------------------------------------ doctor

    private fun doctorJson(): String {
        val checks = JSONArray()
        fun add(name: String, ok: Boolean, note: String) {
            checks.put(JSONObject().put("name", name).put("ok", ok).put("note", note))
        }
        fun granted(p: String) = checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED

        val am = getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val mi = ActivityManager.MemoryInfo()
        am.getMemoryInfo(mi)
        val ramGb = mi.totalMem / 1073741824.0
        val tier: String
        val advice: String
        when {
            ramGb < 2.5 -> {
                tier = "LOW"
                advice = "Sirf cloud AI + phone commands. Offline AI model is phone pe nahi chalega."
            }
            ramGb < 5.5 -> {
                tier = "MID"
                advice = "Chhota offline model (lagbhag 1B, Q4) chal sakta hai, dheere. Cloud AI best rahega."
            }
            ramGb < 7.5 -> {
                tier = "HIGH"
                advice = "3B tak ka offline model achhe se chalega."
            }
            else -> {
                tier = "ULTRA"
                advice = "7 se 8B ka offline model possible hai."
            }
        }
        val free = StatFs(Environment.getDataDirectory().path).availableBytes / 1073741824.0

        val device = JSONObject()
            .put("model", "${Build.MANUFACTURER} ${Build.MODEL}")
            .put("android", "${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
            .put("ram", String.format(Locale.US, "%.1f GB", ramGb))
            .put("free", String.format(Locale.US, "%.1f GB", free))
            .put("tier", tier)
            .put("advice", advice)

        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val caps = cm.getNetworkCapabilities(cm.activeNetwork)
        val online = caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true

        add("Internet", online, if (online) "Connected" else "Internet nahi hai, sirf phone commands chalenge")
        val gk = Prefs.get(this, "groq_key").isNotBlank()
        val gm = Prefs.get(this, "gemini_key").isNotBlank()
        add("Groq key", gk, if (gk) "Set hai" else "Settings mein daalo (console.groq.com)")
        add("Gemini key", gm, if (gm) "Set hai" else "Settings mein daalo (aistudio.google.com)")
        add("Microphone", granted(Manifest.permission.RECORD_AUDIO), "Voice ke liye zaroori")
        add("Speech recognition", SpeechRecognizer.isRecognitionAvailable(this), "Google app/Speech service chahiye")
        val hi = tts?.isLanguageAvailable(Locale("hi", "IN")) ?: TextToSpeech.LANG_NOT_SUPPORTED
        add("Hindi voice", hi >= TextToSpeech.LANG_AVAILABLE, "Nahi mili to Settings > TTS se Google Hindi voice download karo")
        add("Contacts", granted(Manifest.permission.READ_CONTACTS), "Naam se call karne ke liye")
        add("Phone call", granted(Manifest.permission.CALL_PHONE), "Seedha call lagane ke liye")
        add("SMS", granted(Manifest.permission.SEND_SMS), "SMS bhejne ke liye (bhejne se pehle Jarvis confirm poochta hai)")
        add("Notification access", NotifService.enabled(this), "Notifications padhne ke liye. Button dabakar Jarvis ko allow karo")
        if (Build.VERSION.SDK_INT >= 33) {
            add("Notifications", granted(Manifest.permission.POST_NOTIFICATIONS), "Talk/Stop buttons ke liye")
        }
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        add(
            "Battery unrestricted",
            pm.isIgnoringBatteryOptimizations(packageName),
            "Background mein zinda rakhne ke liye. Vivo pe Autostart bhi ON karo"
        )
        add("Torch", packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_FLASH), "Flash hardware")
        add("Offline AI engine", OfflineLlm.SUPPORTED, if (OfflineLlm.SUPPORTED) "Is APK mein hai" else "Normal APK mein nahi hai (offline build chahiye)")
        add("Floating orb", Orb.canShow(this) && Prefs.flag(this, "orb_on", false), "Kisi bhi app ke upar Jarvis ka button. Dabane par bolo, kaam ke dauran dabao to ruk jata hai. (Doctor mein button se ON karo)")
        add("Accessibility (tap/type)", PhoneAgent.enabled(this), "ON ho to Jarvis doosre apps mein tap aur type kar sakta hai (jaise YouTube play). Settings > Accessibility > Jarvis")
        add("Screen share", ScreenService.ready, "ON ho to 'screen dekho' bolne par Jarvis screen dekhta hai (Gemini key chahiye)")

        return JSONObject().put("device", device).put("checks", checks).toString()
    }

    // ------------------------------------------------------------ bridge to the web UI

    inner class Bridge {
        @JavascriptInterface
        fun send(text: String) {
            processText(text)
        }

        @JavascriptInterface
        fun listen() {
            runOnUiThread { startListening() }
        }

        @JavascriptInterface
        fun stopListening() {
            runOnUiThread { this@MainActivity.stopListening() }
        }

        @JavascriptInterface
        fun stopSpeaking() {
            runOnUiThread {
                tts?.stop()
                setState("idle")
            }
        }

        @JavascriptInterface
        fun setConversation(on: Boolean) {
            conversation = on
            Prefs.put(this@MainActivity, "conversation", if (on) "1" else "0")
        }

        @JavascriptInterface
        fun getSettings(): String {
            val o = JSONObject()
            for (k in SETTING_KEYS) o.put(k, Prefs.get(this@MainActivity, k, DEFAULTS[k] ?: ""))
            return o.toString()
        }

        @JavascriptInterface
        fun saveSettings(json: String) {
            val o = JSONObject(json)
            for (k in SETTING_KEYS) {
                if (o.has(k)) Prefs.put(this@MainActivity, k, o.optString(k, "").trim())
            }
            runOnUiThread { applyTtsLang() }
        }

        @JavascriptInterface
        fun testKeys() {
            io.execute {
                val res = JSONObject()
                val gk = Prefs.get(this@MainActivity, "groq_key").trim()
                val gm = Prefs.get(this@MainActivity, "gemini_key").trim()
                val sys = "Reply with the single word OK."
                val ping = listOf(Pair("user", "ping"))
                res.put(
                    "groq",
                    if (gk.isEmpty()) "key nahi hai" else try {
                        AiEngine.groq(gk, Prefs.get(this@MainActivity, "groq_model", DEFAULTS["groq_model"]!!), sys, ping)
                        "ok"
                    } catch (e: Exception) {
                        e.message ?: "error"
                    }
                )
                res.put(
                    "gemini",
                    if (gm.isEmpty()) "key nahi hai" else try {
                        AiEngine.gemini(gm, Prefs.get(this@MainActivity, "gemini_model", DEFAULTS["gemini_model"]!!), sys, ping)
                        "ok"
                    } catch (e: Exception) {
                        e.message ?: "error"
                    }
                )
                js("onTest(${q(res.toString())})")
            }
        }

        @JavascriptInterface
        fun getHistory(): String {
            val out = JSONArray()
            val all = brain.mem.recent(60)
            for ((r, c) in all) out.put(JSONObject().put("role", r).put("text", c))
            return out.toString()
        }

        @JavascriptInterface
        fun clearHistory() {
            brain.mem.clearMessages()
        }

        @JavascriptInterface
        fun getFacts(): String {
            val out = JSONArray()
            for ((id, t) in brain.mem.facts()) out.put(JSONObject().put("id", id).put("text", t))
            return out.toString()
        }

        @JavascriptInterface
        fun addFact(text: String) {
            if (text.isNotBlank()) brain.mem.addFact(text.trim())
        }

        @JavascriptInterface
        fun deleteFact(id: String) {
            brain.mem.deleteFact(id.toLongOrNull() ?: return)
        }

        @JavascriptInterface
        fun getNotes(): String {
            val out = JSONArray()
            for ((id, t) in brain.mem.notes()) out.put(JSONObject().put("id", id).put("text", t))
            return out.toString()
        }

        @JavascriptInterface
        fun deleteNote(id: String) {
            brain.mem.deleteNote(id.toLongOrNull() ?: return)
        }

        @JavascriptInterface
        fun doctor(): String = doctorJson()

        @JavascriptInterface
        fun requestPermissions() {
            runOnUiThread {
                val need = ArrayList<String>()
                val all = ArrayList<String>()
                all.add(Manifest.permission.RECORD_AUDIO)
                all.add(Manifest.permission.READ_CONTACTS)
                all.add(Manifest.permission.CALL_PHONE)
                all.add(Manifest.permission.SEND_SMS)
                if (Build.VERSION.SDK_INT >= 33) all.add(Manifest.permission.POST_NOTIFICATIONS)
                for (p in all) {
                    if (checkSelfPermission(p) != PackageManager.PERMISSION_GRANTED) need.add(p)
                }
                if (need.isEmpty()) {
                    toast("Saari permissions pehle se mili hui hain.")
                } else {
                    this@MainActivity.requestPermissions(need.toTypedArray(), 2)
                }
            }
        }

        @JavascriptInterface
        fun openBatterySettings() {
            runOnUiThread {
                try {
                    startActivity(
                        Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
                            .setData(Uri.parse("package:$packageName"))
                    )
                } catch (e: Exception) {
                    startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                }
            }
        }

        @JavascriptInterface
        fun openAppSettings() {
            runOnUiThread {
                startActivity(
                    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
                        .setData(Uri.parse("package:$packageName"))
                )
            }
        }

        @JavascriptInterface
        fun toggleScreen() {
            runOnUiThread {
                if (ScreenService.ready) {
                    startService(Intent(this@MainActivity, ScreenService::class.java).setAction(ScreenService.ACTION_STOP))
                    toast("Screen share band kar diya.")
                } else {
                    pendingScreenQuestion = null
                    requestScreenShare()
                }
            }
        }

        @JavascriptInterface
        fun getModelState(): String {
            val installed = JSONArray()
            for (f in ModelStore.list(this@MainActivity)) {
                installed.put(
                    JSONObject().put("name", f.name)
                        .put("size", String.format(Locale.US, "%.2f GB", f.length() / 1073741824.0))
                )
            }
            return JSONObject()
                .put("engine", OfflineLlm.SUPPORTED)
                .put("active", Prefs.get(this@MainActivity, "offline_model"))
                .put("mode", Prefs.get(this@MainActivity, "mode", "auto"))
                .put("wifiOnly", Prefs.flag(this@MainActivity, "wifi_only", true))
                .put("busy", modelBusy)
                .put("installed", installed)
                .toString()
        }

        @JavascriptInterface
        fun downloadModel(url: String) {
            this@MainActivity.downloadModel(url.trim())
        }

        @JavascriptInterface
        fun cancelDownload() {
            dlCancel.set(true)
        }

        @JavascriptInterface
        fun pickModelFile() {
            runOnUiThread {
                val i = Intent(Intent.ACTION_OPEN_DOCUMENT)
                    .addCategory(Intent.CATEGORY_OPENABLE)
                    .setType("*/*")
                startActivityForResult(i, REQ_MODEL)
            }
        }

        @JavascriptInterface
        fun setActiveModel(name: String) {
            Prefs.put(this@MainActivity, "offline_model", name)
        }

        @JavascriptInterface
        fun deleteModel(name: String) {
            if (Prefs.get(this@MainActivity, "offline_model") == name) Prefs.put(this@MainActivity, "offline_model", "")
            io.execute {
                OfflineLlm.close()
                ModelStore.delete(this@MainActivity, name)
            }
        }

        @JavascriptInterface
        fun testOffline() {
            io.execute {
                val res = try {
                    val path = ModelStore.pathOf(this@MainActivity, Prefs.get(this@MainActivity, "offline_model"))
                        ?: throw IllegalStateException("pehle koi model 'Use' karo")
                    val t0 = System.currentTimeMillis()
                    val out = OfflineLlm.generate(path, "User: Say hello in one short sentence.\nAssistant:")
                    "ok (${(System.currentTimeMillis() - t0) / 1000}s): ${out.take(120)}"
                } catch (e: Throwable) {
                    e.message ?: e.javaClass.simpleName
                }
                js("onOfflineTest(${q(res)})")
            }
        }

        @JavascriptInterface
        fun openUrl(url: String) {
            runOnUiThread {
                try {
                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                } catch (e: Exception) {
                    toast("Browser khul nahi paya: ${e.message ?: ""}")
                }
            }
        }

        @JavascriptInterface
        fun toggleOrb() {
            runOnUiThread {
                if (!Orb.canShow(this@MainActivity)) {
                    toast("Pehle 'Display over other apps' allow karo, phir wapas aakar dobara dabao.")
                    try {
                        startActivity(
                            Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))
                        )
                    } catch (e: Exception) {
                        startActivity(Intent(Settings.ACTION_SETTINGS))
                    }
                    return@runOnUiThread
                }
                val on = !Prefs.flag(this@MainActivity, "orb_on", false)
                Prefs.put(this@MainActivity, "orb_on", if (on) "1" else "0")
                startForegroundService(Intent(this@MainActivity, JarvisService::class.java))
                toast(if (on) "Floating orb ON" else "Floating orb OFF")
            }
        }

        @JavascriptInterface
        fun getCloudLog(): String = CloudLog.read(this@MainActivity)

        @JavascriptInterface
        fun clearCloudLog() {
            CloudLog.clear(this@MainActivity)
        }

        @JavascriptInterface
        fun getVoiceState(): String {
            val o = JSONObject()
                .put("ready", OfflineVoice.ready(this@MainActivity))
                .put("engine", Prefs.get(this@MainActivity, "voice_engine", "google"))
            return o.toString()
        }

        @JavascriptInterface
        fun setVoiceEngine(v: String) {
            val e = if (v == "offline") "offline" else "google"
            Prefs.put(this@MainActivity, "voice_engine", e)
            runOnUiThread { toast(if (e == "offline") "Offline voice ON" else "Google voice ON") }
        }

        @JavascriptInterface
        fun downloadVoice() {
            if (modelBusy) { toast("Download chal raha hai."); return }
            modelBusy = true
            io.execute {
                try {
                    modelProgress("downloading", "Offline voice (Hindi)", 0, 0, "Download shuru...")
                    OfflineVoice.download(this@MainActivity) { done, total ->
                        modelProgress("downloading", "Offline voice (Hindi)", done, total, "")
                    }
                    modelProgress("ready", "Offline voice (Hindi)", 0, 0, "Ho gaya. Ab Settings mein Offline voice ON karo.")
                } catch (e: Exception) {
                    modelProgress("error", "Offline voice (Hindi)", 0, 0, e.message ?: "download fail")
                } finally {
                    modelBusy = false
                }
            }
        }

        @JavascriptInterface
        fun openAccessibilitySettings() {
            runOnUiThread {
                try {
                    startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                } catch (e: Exception) {
                    startActivity(Intent(Settings.ACTION_SETTINGS))
                }
            }
        }

        @JavascriptInterface
        fun openNotificationAccess() {
            runOnUiThread {
                try {
                    startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                } catch (e: Exception) {
                    startActivity(Intent(Settings.ACTION_SETTINGS))
                }
            }
        }

        @JavascriptInterface
        fun getModels(): String {
            val am = getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
            val mi = ActivityManager.MemoryInfo()
            am.getMemoryInfo(mi)
            val ram = mi.totalMem / 1073741824.0
            val free = StatFs(Environment.getDataDirectory().path).availableBytes / 1073741824.0
            // Android reports a bit less than the printed RAM (a 4 GB phone shows about 3.7), so allow 0.4 GB.
            val fits = MODEL_CATALOG.filter { it.minRam <= ram + 0.4 && it.sizeGb * 1.5 <= free }
            val rec = fits.filter { it.minRam <= ram - 0.5 }.maxByOrNull { it.minRam }
            val out = JSONArray()
            for (m in MODEL_CATALOG) {
                val status: String
                val why: String
                if (m.sizeGb * 1.5 > free) {
                    status = "no"
                    why = "Storage kam hai"
                } else if (m.minRam > ram + 0.4) {
                    status = "no"
                    why = "RAM kam hai (kam se kam ${m.minRam.toInt()} GB chahiye). Zabardasti chalane par crash ho sakta hai"
                } else if (m === rec) {
                    status = "recommended"
                    why = "Is phone ke liye best"
                } else if (m.minRam <= ram - 0.5) {
                    status = "ok"
                    why = "Chalega, par recommended se halka"
                } else {
                    status = "slow"
                    why = "Chal jayega par dheere"
                }
                out.put(
                    JSONObject()
                        .put("name", m.name)
                        .put("size", String.format(Locale.US, "%.1f GB", m.sizeGb))
                        .put("minRam", String.format(Locale.US, "%.0f GB RAM", m.minRam))
                        .put("status", status)
                        .put("why", why)
                        .put("note", m.note)
                        .put("page", m.page)
                        .put("file", m.file)
                )
            }
            return JSONObject()
                .put("ram", String.format(Locale.US, "%.1f GB", ram))
                .put("free", String.format(Locale.US, "%.1f GB", free))
                .put("models", out)
                .toString()
        }

        @JavascriptInterface
        fun openTtsSettings() {
            runOnUiThread {
                try {
                    startActivity(Intent("com.android.settings.TTS_SETTINGS"))
                } catch (e: Exception) {
                    startActivity(Intent(Settings.ACTION_SETTINGS))
                }
            }
        }
    }

    companion object {
        const val REQ_SCREEN = 77
        const val REQ_MODEL = 78

        val SETTING_KEYS = listOf(
            "user_name", "persona", "primary", "groq_key", "groq_model",
            "gemini_key", "gemini_model", "tts_lang", "stt_lang", "voice_out", "home_city",
            "mode", "offline_model", "wifi_only", "privacy_mode", "agent_block"
        )
        val DEFAULTS = mapOf(
            "user_name" to "Boss",
            "persona" to "jarvis",
            "primary" to "groq",
            "groq_model" to "llama-3.3-70b-versatile",
            "gemini_model" to "gemini-2.0-flash",
            "tts_lang" to "hi-IN",
            "stt_lang" to "hi-IN",
            "voice_out" to "1",
            "home_city" to "Delhi",
            "mode" to "auto",
            "offline_model" to "",
            "wifi_only" to "1",
            "privacy_mode" to "1",
            "agent_block" to ""
        )

        class ModelInfo(
            val name: String,
            val sizeGb: Double,
            val minRam: Double,
            val note: String,
            val page: String = "",
            val file: String = ""
        )

        val MODEL_CATALOG = listOf(
            ModelInfo(
                "Gemma 3 1B IT (int4)", 0.53, 3.0,
                "Google ka model, 4GB phone ke liye sahi. Hugging Face par login + license accept karke browser se download karo.",
                page = "https://huggingface.co/litert-community/Gemma3-1B-IT",
                file = "gemma3-1b-it-int4.litertlm"
            ),
            ModelInfo("Qwen2.5 0.5B Instruct (Q4)", 0.4, 2.0, "Bahut halka. Simple sawaal, commands."),
            ModelInfo("Llama 3.2 1B Instruct (Q4)", 0.8, 3.0, "Chhota aur tez. Basic baatein achhi."),
            ModelInfo("Qwen2.5 1.5B Instruct (Q4)", 1.1, 4.0, "Hindi/Hinglish chhote models mein sabse behtar."),
            ModelInfo("Gemma 2 2B Instruct (Q4)", 1.6, 5.0, "Accha balance, thoda bhaari."),
            ModelInfo("Llama 3.2 3B Instruct (Q4)", 2.0, 6.0, "Kaafi smart. 6GB+ phone chahiye."),
            ModelInfo("Phi-3.5 mini 3.8B (Q4)", 2.4, 6.0, "Reasoning achhi, English zyada strong."),
            ModelInfo("Llama 3.1 8B Instruct (Q4)", 4.9, 10.0, "Sabse smart. Sirf 8GB+ phone, flagship level.")
        )
    }
}
