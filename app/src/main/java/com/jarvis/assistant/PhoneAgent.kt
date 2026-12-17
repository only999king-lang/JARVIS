package com.jarvis.assistant

import android.content.Context
import android.content.Intent
import android.net.Uri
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

    fun enabled(ctx: Context): Boolean {
        if (JarvisAccess.instance != null) return true
        return try {
            val v = Settings.Secure.getString(ctx.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: ""
            v.contains(ctx.packageName + "/", ignoreCase = true)
        } catch (e: Exception) { false }
    }

    fun cancel() { cancelFlag = true }

    fun start(ctx: Context, task: String, firstIntent: Intent?, kind: String? = null) {
        if (running) return
        val app = ctx.applicationContext
        running = true
        cancelFlag = false
        Thread {
            var result: String
            try {
                result = run(app, task, firstIntent, kind)
            } catch (e: Exception) {
                result = "Kaam beech mein ruk gaya: ${e.message ?: e.javaClass.simpleName}"
            }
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
            val r = playYoutube(acc0)
            if (r != null) return r
        }
        val history = ArrayList<String>()
        for (step in 1..12) {
            if (cancelFlag) return "Theek hai, ruk gaya."
            val acc = JarvisAccess.instance ?: return "Accessibility band ho gayi."
            val pkg = acc.currentPackage()
            if (blocked.any { pkg.contains(it, ignoreCase = true) }) {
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
            val prompt = "Task: $task\nApp: $pkg\nPichle actions: ${history.takeLast(6).joinToString("; ").ifEmpty { "koi nahi" }}\n" +
                "Screen par ye hai:\n$sb"
            val reply = try { AgentAi.ask(ctx, prompt) } catch (e: Exception) {
                return "AI se jawab nahi mila: ${e.message ?: "internet ya key check karo"}"
            }
            val j = parse(reply) ?: return "AI ka jawab samajh nahi aaya."
            val action = j.optString("action")
            val idx = j.optInt("index", -1)
            val node = nodes.firstOrNull { it.index == idx }
            when (action) {
                "done" -> return j.optString("say", "Ho gaya.")
                "fail" -> return j.optString("say", "Ye kaam nahi ho paya.")
                "tap" -> {
                    if (node == null) { history.add("tap galat index"); continue }
                    acc.click(node); history.add("tap '${node.label}'")
                }
                "type" -> {
                    if (node == null || !node.editable) { history.add("type galat index"); continue }
                    if (node.password) return "Ye password wali jagah hai, main yahan type nahi karunga."
                    acc.typeText(node, j.optString("text"), j.optBoolean("submit", true))
                    history.add("type '${j.optString("text")}'")
                }
                "scroll" -> { acc.swipe(j.optString("dir", "down") != "up"); history.add("scroll") }
                "back" -> { acc.back(); history.add("back") }
                "home" -> { acc.home(); history.add("home") }
                "wait" -> history.add("wait")
                else -> history.add("bekaar action")
            }
            Thread.sleep(1700)
        }
        return "12 step mein kaam poora nahi hua. Ek baar screen dekh lo."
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
    private fun playYoutube(acc0: JarvisAccess): String? {
        var tapped = 0
        var waited = 0
        while (waited < 14 && !cancelFlag) {
            val acc = JarvisAccess.instance ?: return "Accessibility band ho gayi."
            if (blocked.any { acc.currentPackage().contains(it, ignoreCase = true) }) return null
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
    private const val SYSTEM = """Tum ek Android phone control agent ho. Tumhe user ka task aur screen ki numbered list milegi.
Sirf EK action do, sirf JSON mein, aur kuch nahi:
{"action":"tap","index":N}
{"action":"type","index":N,"text":"...","submit":true}
{"action":"scroll","dir":"down"}
{"action":"back"} {"action":"home"} {"action":"wait"}
{"action":"done","say":"hinglish mein chhota jawab"}
{"action":"fail","say":"kyun nahi hua"}
Niyam: type sirf [text box] par. Password, OTP, CVV, UPI PIN kabhi mat likho. Payment ya paise bhejne ka kaam mat karo (fail do).
YouTube par: result list se pehla asli video tap karo; jab video chal rahi ho (Pause ya player dikhe) to done do.
Agar task poora ho gaya to done do. Agar atak gaye to scroll ya back try karo."""

    fun ask(ctx: Context, prompt: String): String {
        val groq = Prefs.get(ctx, "groq_key").trim()
        val gem = Prefs.get(ctx, "gemini_key").trim()
        val gm = Prefs.get(ctx, "groq_model", "llama-3.3-70b-versatile").ifBlank { "llama-3.3-70b-versatile" }
        val mm = Prefs.get(ctx, "gemini_model", "gemini-2.0-flash").ifBlank { "gemini-2.0-flash" }
        val msgs = listOf("user" to prompt)
        var err: Exception? = null
        if (groq.isNotEmpty()) {
            try { return AiEngine.groq(groq, gm, SYSTEM, msgs) } catch (e: Exception) { err = e }
        }
        if (gem.isNotEmpty()) {
            try { return AiEngine.gemini(gem, mm, SYSTEM, msgs) } catch (e: Exception) { err = e }
        }
        throw err ?: Exception("Groq ya Gemini key daalo (phone control ke liye internet AI chahiye)")
    }
}
