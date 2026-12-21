package com.jarvis.assistant

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import org.json.JSONObject

/**
 * Phone agent: reads the screen through the accessibility service, asks the AI what to do next
 * (one small action at a time), does it, and repeats until done. Stops on "ruko".
 * Never works in bank / payment apps and never types into password fields.
 */
object PhoneAgent {
    @Volatile var running = false
    @Volatile private var cancelFlag = false
    @Volatile var lastResult: String? = null

    private val blocked = listOf(
        "paisa", "phonepe", "paytm", "bank", "bhim", "upi", "razorpay", "mobikwik", "amazonpay",
        "gpay", "nbu.paisa", "wallet", "finance", "credit", "loan"
    )

    /** Built-in payment/bank list plus the user's own list (Settings > Privacy), matched on package name or app name. */
    fun isBlocked(ctx: Context, pkg: String): Boolean {
        if (pkg.isEmpty()) return false
        if (blocked.any { pkg.contains(it, ignoreCase = true) }) return true
        val extra = Prefs.get(ctx, "agent_block").split(',', '\n', ';').map { it.trim().lowercase() }.filter { it.length >= 3 }
        if (extra.isEmpty()) return false
        val label = try {
            val pm = ctx.packageManager
            pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString().lowercase()
        } catch (e: Exception) { "" }
        return extra.any { pkg.lowercase().contains(it) || label.contains(it) }
    }

    fun enabled(ctx: Context): Boolean {
        if (JarvisAccess.instance != null) return true
        return try {
            val v = Settings.Secure.getString(ctx.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: ""
            v.contains(ctx.packageName + "/", ignoreCase = true)
        } catch (e: Exception) { false }
    }

    @Volatile var waitingConfirm = false
    @Volatile private var confirmAnswer: Boolean? = null

    fun cancel() {
        cancelFlag = true
        if (waitingConfirm) confirmAnswer = false
    }

    fun answer(yes: Boolean) { confirmAnswer = yes }

    /** Speaks a question and waits up to 60 seconds for haan / nahi. */
    private fun askUser(ctx: Context, question: String): Boolean {
        confirmAnswer = null
        waitingConfirm = true
        Speaker.say(ctx, question)
        lastResult = question
        var waited = 0
        while (confirmAnswer == null && waited < 600 && !cancelFlag) {
            Thread.sleep(100)
            waited++
        }
        waitingConfirm = false
        return confirmAnswer == true
    }

    fun start(ctx: Context, task: String, firstIntent: Intent?, kind: String? = null) {
        if (running) return
        val app = ctx.applicationContext
        running = true
        cancelFlag = false
        Thread {
            var result: String
            var wl: PowerManager.WakeLock? = null
            try {
                @Suppress("DEPRECATION")
                wl = (app.getSystemService(Context.POWER_SERVICE) as PowerManager)
                    .newWakeLock(PowerManager.SCREEN_DIM_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP, "jarvis:agent")
                wl.acquire(6 * 60 * 1000L)
            } catch (e: Exception) { }
            try {
                result = run(app, task, firstIntent, kind)
            } catch (e: Exception) {
                result = "Kaam beech mein ruk gaya: ${e.message ?: e.javaClass.simpleName}"
            }
            try { if (wl?.isHeld == true) wl.release() } catch (e: Exception) { }
            waitingConfirm = false
            running = false
            lastResult = result
            Speaker.say(app, result)
        }.start()
    }

    private fun run(ctx: Context, task: String, firstIntent: Intent?, kind: String?): String {
        val acc0 = JarvisAccess.instance ?: return "Accessibility ON nahi hai."
        if (firstIntent != null) {
            try { acc0.launch(firstIntent) } catch (e: Exception) { return "App khul nahi paya: ${e.message}" }
            Thread.sleep(3500)
        }
        if (kind == "youtube") {
            val r = playYoutube(ctx, acc0)
            if (r != null) return r
        }
        val history = ArrayList<String>()
        val maxSteps = if (kind == "generic") 28 else 14
        var visionTries = 0
        for (step in 1..maxSteps) {
            if (cancelFlag) return "Theek hai, ruk gaya."
            val acc = JarvisAccess.instance ?: return "Accessibility band ho gayi."
            val pkg = acc.currentPackage()
            if (isBlocked(ctx, pkg)) {
                return "Ye payment ya bank app hai, yahan main kaam nahi karunga. Aap khud karo."
            }
            val nodes = acc.snapshot()
            val sb = StringBuilder()
            for (n in nodes) {
                sb.append(n.index).append(": ").append(n.label)
                if (n.editable) sb.append(" [text box]")
                else if (n.clickable) sb.append(" [tap]")
                if (n.scrollable) sb.append(" [scroll]")
                sb.append('\n')
            }
            val hist = "Pichle actions: ${history.takeLast(8).joinToString("; ").ifEmpty { "koi nahi" }}"
            val readable = nodes.count { it.label.length > 1 }
            // Screens made of images / custom views (many social apps) have little readable text: use vision.
            val privacy = Prefs.flag(ctx, "privacy_mode", true)
            val useVision = !privacy && readable < 5 && visionTries < 12 && Prefs.get(ctx, "gemini_key").isNotBlank()
            val shot = if (useVision) acc.screenshotBase64() else null
            val reply = try {
                if (shot != null) {
                    visionTries++
                    AgentAi.askVision(ctx, pkg, "Task: $task\nApp: $pkg\n$hist\nScreen ki photo upar hai. Screen par kam text pada hai.\nPadhi hui list:\n$sb", shot)
                } else {
                    AgentAi.ask(ctx, pkg, "Task: $task\nApp: $pkg\n$hist\nScreen par ye hai:\n$sb")
                }
            } catch (e: Exception) {
                return "AI se jawab nahi mila: ${e.message ?: "internet ya key check karo"}"
            }
            val j = parse(reply)
            if (j == null) {
                history.add("jawab samajh nahi aaya")
                Thread.sleep(800)
                continue
            }
            val action = j.optString("action")
            val idx = j.optInt("index", -1)
            val node = nodes.firstOrNull { it.index == idx }
            when (action) {
                "done" -> return j.optString("say", "Ho gaya.")
                "fail" -> return j.optString("say", "Ye kaam nahi ho paya.")
                "ask" -> {
                    val q = j.optString("say", "Kya main ye karun?")
                    if (!askUser(ctx, q)) return if (cancelFlag) "Theek hai, ruk gaya." else "Theek hai, nahi kiya."
                    history.add("user ne haan bola: $q")
                }
                "tap" -> {
                    if (node == null) { history.add("tap galat index"); continue }
                    acc.click(node); history.add("tap '${node.label}'")
                }
                "long_press" -> {
                    if (node == null) { history.add("long_press galat index"); continue }
                    acc.longPress(node.bounds.exactCenterX(), node.bounds.exactCenterY()); history.add("long_press '${node.label}'")
                }
                "tap_xy" -> {
                    val x = j.optDouble("x", -1.0).toFloat()
                    val y = j.optDouble("y", -1.0).toFloat()
                    if (x < 0f || y < 0f) { history.add("tap_xy galat"); continue }
                    acc.tapFraction(x, y); history.add("tap_xy ${"%.2f".format(x)},${"%.2f".format(y)}")
                }
                "type" -> {
                    if (node == null || !node.editable) { history.add("type galat index"); continue }
                    if (node.password) return "Ye password wali jagah hai, main yahan type nahi karunga."
                    acc.typeText(node, j.optString("text"), j.optBoolean("submit", true))
                    history.add("type '${j.optString("text")}'")
                }
                "scroll" -> { acc.swipe(j.optString("dir", "down") != "up"); history.add("scroll ${j.optString("dir", "down")}") }
                "back" -> { acc.back(); history.add("back") }
                "home" -> { acc.home(); history.add("home") }
                "recents" -> { acc.recents(); history.add("recents") }
                "open_app" -> {
                    val f = Commands.findApp(ctx, j.optString("name"))
                    if (f == null) { history.add("app nahi mila: ${j.optString("name")}"); continue }
                    try { acc.launch(f.second) } catch (e: Exception) { history.add("app khula nahi"); continue }
                    history.add("open_app ${f.first}")
                    Thread.sleep(2000)
                }
                "wait" -> { history.add("wait"); Thread.sleep(1500) }
                else -> history.add("bekaar action")
            }
            Thread.sleep(1700)
        }
        return "$maxSteps step mein kaam poora nahi hua. Ek baar screen dekh lo, ya kaam ko chhota karke bolo."
    }

    // ---------- YouTube: pick the first real video without asking the AI ----------

    private val videoRx = Regex(
        "play video|\\d+\\s*(?:views?|lakh|crore)|\\b\\d+\\s*(?:minutes?|seconds?|hours?)\\b|वीडियो चलाएं|व्यू|मिनट|सेकंड",
        RegexOption.IGNORE_CASE
    )
    private val adRx = Regex("sponsored|\\bad\\b|advert|shorts|विज्ञापन|प्रायोजित|play all|playlist", RegexOption.IGNORE_CASE)
    private val watchRx = Regex(
        "minimi[sz]e|autoplay|subscribe|subscribed|comments?|up next|छोटा करें|ऑटोप्ले|सब्सक्राइब|टिप्पणी|show more|more videos|hide controls|pause|रोकें",
        RegexOption.IGNORE_CASE
    )

    private fun isWatchPage(nodes: List<JarvisAccess.UiNode>): Boolean =
        nodes.map { n -> watchRx.find(n.full)?.value?.lowercase() }.filterNotNull().distinct().size >= 2

    private fun findVideo(nodes: List<JarvisAccess.UiNode>): JarvisAccess.UiNode? =
        nodes.firstOrNull { it.full.length > 20 && videoRx.containsMatchIn(it.full) && !adRx.containsMatchIn(it.full) && !it.editable }

    /** Returns a spoken result when it finished by itself, or null to let the AI loop continue. */
    private fun playYoutube(ctx: Context, acc0: JarvisAccess): String? {
        var tapped = 0
        var waited = 0
        while (waited < 14 && !cancelFlag) {
            val acc = JarvisAccess.instance ?: return "Accessibility band ho gayi."
            if (isBlocked(ctx, acc.currentPackage())) return null
            val nodes = acc.snapshot()
            if (tapped > 0 && isWatchPage(nodes)) return "Video chal raha hai."
            val v = findVideo(nodes)
            if (v != null && tapped < 3) {
                acc.click(v)
                tapped++
                Thread.sleep(4000)
                waited += 4
                if (isWatchPage(acc.snapshot())) return "Video chal raha hai."
                Thread.sleep(2500)
                waited += 2
                if (isWatchPage(acc.snapshot())) return "Video chal raha hai."
                acc.swipe(true)
                Thread.sleep(900)
                continue
            }
            Thread.sleep(900)
            waited += 1
        }
        return null
    }

    private fun parse(s: String): JSONObject? {
        val a = s.indexOf('{')
        val b = s.lastIndexOf('}')
        if (a < 0 || b <= a) return null
        return try { JSONObject(s.substring(a, b + 1)) } catch (e: Exception) { null }
    }
}

/** Calls Groq, then Gemini, with the strict agent instructions. */
object AgentAi {
    private const val SYSTEM = """Tum ek Android phone control agent ho. Tumhe user ka task, app ka naam, pichle actions aur screen ki numbered list milegi.
Sirf EK action do, sirf JSON mein, aur kuch nahi:
{"action":"tap","index":N}
{"action":"long_press","index":N}
{"action":"tap_xy","x":0.5,"y":0.8}   (sirf jab list mein button nahi dikhta; x,y screen ke fraction 0 se 1)
{"action":"type","index":N,"text":"...","submit":true}
{"action":"scroll","dir":"down"}
{"action":"back"} {"action":"home"} {"action":"recents"} {"action":"wait"}
{"action":"open_app","name":"instagram"}
{"action":"ask","say":"user se haan/nahi poochne wala chhota sawal"}
{"action":"done","say":"hinglish mein chhota jawab"}
{"action":"fail","say":"kyun nahi hua"}
Niyam:
1. type sirf [text box] par. Password, OTP, CVV, UPI PIN kabhi mat likho. Payment ya paise bhejne ka kaam mat karo (fail do).
2. Koi bhi aisa kaam jo wapas nahi ho sakta ya dusron ko dikhta hai (post karna, comment, message ya reply bhejna, share, delete, follow/unfollow, block, kuch kharidna, account setting badalna) karne se PEHLE ek baar "ask" karo jisme saaf likho ki kya hone wala hai. User haan bole tabhi karo. Sirf dekhna, scroll, search, like ke bina padhna ke liye poochne ki zaroorat nahi.
3. Agar user kuch jaanna chahta hai (jaise "facebook pe kya hai", "last message kya aaya"), screen padho aur done ke say mein 1 se 3 vaakya mein bata do.
4. YouTube par: result list se pehla asli video tap karo; jab video chal rahi ho to done do.
5. Atak jao to scroll, back ya wait try karo. Popup (jaise Not now, Skip, Allow) ho to samajhdari se band karo, par kisi permission ya login ke liye mat maano.
6. Kaam poora hote hi done do. Zyada steps mat lo."""

    private fun keys(ctx: Context) = Triple(
        Prefs.get(ctx, "groq_key").trim(),
        Prefs.get(ctx, "gemini_key").trim(),
        Pair(
            Prefs.get(ctx, "groq_model", "llama-3.3-70b-versatile").ifBlank { "llama-3.3-70b-versatile" },
            Prefs.get(ctx, "gemini_model", "gemini-2.0-flash").ifBlank { "gemini-2.0-flash" }
        )
    )

    fun ask(ctx: Context, app: String, prompt: String): String {
        val (groq, gem, models) = keys(ctx)
        val msgs = listOf("user" to prompt)
        var err: Exception? = null
        if (groq.isNotEmpty()) {
            try {
                CloudLog.add(ctx, "groq", "agent-text", prompt.length, app)
                return AiEngine.groq(groq, models.first, SYSTEM, msgs)
            } catch (e: Exception) { err = e }
        }
        if (gem.isNotEmpty()) {
            try {
                CloudLog.add(ctx, "gemini", "agent-text", prompt.length, app)
                return AiEngine.gemini(gem, models.second, SYSTEM, msgs)
            } catch (e: Exception) { err = e }
        }
        throw err ?: Exception("Groq ya Gemini key daalo (phone control ke liye internet AI chahiye)")
    }

    /** Same, but Gemini also sees a screenshot. */
    fun askVision(ctx: Context, app: String, prompt: String, jpegBase64: String): String {
        val (_, gem, models) = keys(ctx)
        if (gem.isEmpty()) throw Exception("Screen photo ke liye Gemini key chahiye")
        CloudLog.add(ctx, "gemini", "agent-SCREEN-PHOTO", jpegBase64.length, app)
        return AiEngine.geminiVision(gem, models.second, SYSTEM, prompt, jpegBase64)
    }
}
