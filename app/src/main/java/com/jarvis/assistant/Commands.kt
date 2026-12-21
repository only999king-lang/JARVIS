package com.jarvis.assistant

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.provider.AlarmClock
import android.provider.ContactsContract
import android.provider.Settings
import android.telephony.SmsManager
import android.util.Xml
import org.json.JSONObject
import org.xmlpull.v1.XmlPullParser
import java.io.StringReader
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Direct phone commands. They run on-device and work without internet.
 * Each handler returns a spoken reply, or null if the sentence is not for it.
 */
object Commands {
    private var torchOn = false

    private fun rx(p: String) = Regex(p, RegexOption.IGNORE_CASE)

    private fun launch(ctx: Context, i: Intent) {
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val acc = JarvisAccess.instance
        if (acc != null) {
            try {
                acc.launch(i)
                return
            } catch (e: Exception) {
                // fall back to the normal way below
            }
        }
        ctx.startActivity(i)
    }

    fun tryHandle(ctx: Context, mem: Memory, raw: String): String? {
        val s = Hinglish.normalize(raw).trim().trimEnd('.', '!', '?', ' ')
        if (s.isEmpty()) return null
        return try {
            agentConfirm(s) ?: agentStop(s) ?: taskReply(ctx, s) ?: pendingReply(ctx, s) ?: remember(mem, s) ?: notes(mem, s)
                ?: torch(ctx, s) ?: alarm(ctx, s)
                ?: reminder(ctx, s) ?: timer(ctx, s) ?: phoneControl(ctx, s) ?: sms(ctx, s) ?: battery(ctx, s) ?: volume(ctx, s)
                ?: clock(s) ?: calc(s) ?: weather(ctx, s) ?: news(ctx, s) ?: notifs(ctx, s)
                ?: call(ctx, s) ?: wifi(ctx, s) ?: systemNav(ctx, s) ?: openApp(ctx, s) ?: search(ctx, s) ?: appTask(ctx, s)
        } catch (e: CmdError) {
            e.message ?: "Ye kaam nahi ho paya."
        } catch (e: Exception) {
            "Ye kaam nahi ho paya: ${e.message ?: e.javaClass.simpleName}"
        }
    }


    // ---------- phone control (accessibility agent) ----------

    private class PendingTask(val task: String, val intent: Intent?, val ts: Long)

    @Volatile
    private var pendingTask: PendingTask? = null

    private fun agentStop(s: String): String? {
        if (!PhoneAgent.running) return null
        if (!rx("^(?:ruko|ruk\\s*jao|ruk|stop|band\\s*karo|cancel|bas)\\b").containsMatchIn(s)) return null
        PhoneAgent.cancel()
        return "Theek hai, ruk raha hu."
    }

    private fun accessNeeded(ctx: Context): String {
        try {
            launch(ctx, Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        } catch (e: Exception) { }
        return "Iske liye Accessibility permission chahiye. Settings khol di hai. Usme Jarvis chuno aur ON karo, phir wapas aakar dobara bolo."
    }

    private fun startTask(ctx: Context, task: String, intent: Intent?, say: String, kind: String? = null): String {
        if (!PhoneAgent.enabled(ctx)) return accessNeeded(ctx)
        if (PhoneAgent.running) return "Abhi ek kaam chal raha hai. Rokne ke liye ruko bolo."
        PhoneAgent.start(ctx, task, intent, kind)
        return say
    }

    private fun taskReply(ctx: Context, s: String): String? {
        val p = pendingTask ?: return null
        pendingTask = null
        if (System.currentTimeMillis() - p.ts > 90000) return null
        if (rx("^(?:haan|han|ha|yes|yeah|ok|okay|bhej\\s*do|bhejo|send|kar\\s*do|theek\\s*hai)\\b").containsMatchIn(s)) {
            return startTask(ctx, p.task, p.intent, "Theek hai, kar raha hu.")
        }
        if (rx("^(?:nahi|nahin|no|cancel|ruko|mat)\\b").containsMatchIn(s)) return "Theek hai, cancel kar diya."
        return null
    }

    private fun appIntent(ctx: Context, pkg: String): Intent? = ctx.packageManager.getLaunchIntentForPackage(pkg)

    private fun phoneControl(ctx: Context, s: String): String? {
        // 1) generic: "karo: <task>"
        rx("^(?:karo|task|agent|phone)\\s*:\\s*(.+)$").find(s)?.let {
            return startTask(ctx, it.groupValues[1].trim(), null, "Theek hai, koshish karta hu.")
        }

        // 2) WhatsApp message (asks for confirmation first)
        val wa = rx("^(?:whatsapp\\s+(?:pe|par|me|mein)?\\s*)(.+?)\\s+ko\\s+(?:message|msg|text)?\\s*(?:bhejo|send|karo)?\\s*(?:ki|[:,])\\s*(.+)$").find(s)
            ?: rx("^(.+?)\\s+ko\\s+whatsapp\\s*(?:pe|par|me|mein)?\\s*(?:message|msg|text)?\\s*(?:bhejo|send|karo)?\\s*(?:ki|[:,])\\s*(.+)$").find(s)
        if (wa != null) {
            val who = wa.groupValues[1].trim()
            val body = wa.groupValues[2].trim()
            if (body.isEmpty()) return null
            pendingTask = PendingTask(
                "WhatsApp mein '$who' ka chat kholo (search se dhoondho), message box mein '$body' type karo (submit false) aur Send button tap karo. Message bhej do to done do.",
                appIntent(ctx, "com.whatsapp"),
                System.currentTimeMillis()
            )
            return "$who ko WhatsApp par bhejun: $body. Bhejne ke liye haan bolo, rokne ke liye nahi."
        }

        // 3) YouTube play
        val yt = rx("\\b(?:youtube|yt)\\b")
        val verb = rx("\\b(?:play|chalao|chala|bajao|baja|sunao|suna|laga|lagao|dikhao|dikha)\\b")
        if (yt.containsMatchIn(s) && verb.containsMatchIn(s)) {
            val stop = setOf(
                "youtube", "yt", "me", "mein", "pe", "par", "on", "in", "play", "chalao", "chala", "bajao", "baja",
                "sunao", "suna", "laga", "lagao", "karo", "kar", "do", "dikhao", "dikha", "jarvis", "please", "ek", "aur"
            )
            val q = s.split(Regex("\\s+")).filter { it.lowercase(Locale.ROOT) !in stop }.joinToString(" ").trim()
            if (q.isEmpty()) return null
            val url = Uri.parse("https://www.youtube.com/results?search_query=" + Uri.encode(q))
            val i = Intent(Intent.ACTION_VIEW, url)
            if (appIntent(ctx, "com.google.android.youtube") != null) i.setPackage("com.google.android.youtube")
            val task = "YouTube par '$q' ki search results khuli hain. Pehla asli video (ad ya Shorts nahi) tap karke play karo. Jab video chalne lage (player ya Pause button dikhe) to done do."
            return startTask(ctx, task, i, "Theek hai, YouTube par $q play karta hu.", "youtube")
        }
        return null
    }

    // ---------- memory & notes ----------

    private fun remember(mem: Memory, s: String): String? {
        val m = rx("^(?:yaad\\s+rakh(?:o|na)?|remember(?:\\s+that)?)[:,\\s]+(.+)$").find(s) ?: return null
        mem.addFact(m.groupValues[1].trim())
        return "Yaad rakh liya."
    }

    private fun notes(mem: Memory, s: String): String? {
        if (rx("^(?:mere\\s+notes?|notes?\\s+dikha(?:o)?|show\\s+(?:my\\s+)?notes?|list\\s+notes?)$").containsMatchIn(s)) {
            val l = mem.notes()
            return if (l.isEmpty()) "Abhi koi note nahi hai." else "Tumhare notes: " + l.joinToString(". ") { it.second }
        }
        val m = rx("^(?:note|likh)(?:\\s+(?:kar|karo|down|lo|do))?(?:\\s+ki)?[:,\\s]+(.+)$").find(s) ?: return null
        mem.addNote(m.groupValues[1].trim())
        return "Note kar liya."
    }

    // ---------- torch ----------

    private fun torch(ctx: Context, s: String): String? {
        if (s.length > 40 || !rx("\\b(torch|tourch|flash\\s?light)\\b").containsMatchIn(s)) return null
        val off = rx("\\b(off|band|bund|bujha|bujhao|stop)\\b").containsMatchIn(s)
        val on = rx("\\b(on|chalu|jala|jalao|start|kholo)\\b").containsMatchIn(s)
        return setTorch(ctx, if (off) false else if (on) true else !torchOn)
    }

    private fun setTorch(ctx: Context, on: Boolean): String {
        val cm = ctx.getSystemService(Context.CAMERA_SERVICE) as CameraManager
        val id = cm.cameraIdList.firstOrNull {
            cm.getCameraCharacteristics(it).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
        } ?: return "Is phone mein flash nahi mila."
        cm.setTorchMode(id, on)
        torchOn = on
        return if (on) "Torch on kar di." else "Torch band kar di."
    }

    // ---------- alarm & timer ----------

    private fun alarm(ctx: Context, s: String): String? {
        if (!rx("\\balarm\\b").containsMatchIn(s)) return null
        val m = rx("(\\d{1,2})(?:[:.](\\d{2}))?\\s*(am|pm|baje)?").find(s)
            ?: return "Kitne baje ka alarm lagana hai? Jaise: subah 6 baje alarm lagao."
        var h = m.groupValues[1].toInt()
        val min = if (m.groupValues[2].isEmpty()) 0 else m.groupValues[2].toInt()
        val suf = m.groupValues[3].lowercase(Locale.ROOT)
        val low = s.lowercase(Locale.ROOT)
        val night = low.contains("raat") || low.contains("night")
        val pm = suf == "pm" || low.contains("shaam") || low.contains("evening") ||
            low.contains("dopahar") || low.contains("afternoon")
        val am = suf == "am" || low.contains("subah") || low.contains("morning")
        if (night) {
            if (h == 12) h = 0 else if (h in 5..11) h += 12
        } else if (pm && h < 12) {
            h += 12
        } else if (am && h == 12) {
            h = 0
        }
        if (h > 23 || min > 59) return "Time samajh nahi aaya, dobara bolo."
        val i = Intent(AlarmClock.ACTION_SET_ALARM)
            .putExtra(AlarmClock.EXTRA_HOUR, h)
            .putExtra(AlarmClock.EXTRA_MINUTES, min)
            .putExtra(AlarmClock.EXTRA_MESSAGE, "Jarvis")
            .putExtra(AlarmClock.EXTRA_SKIP_UI, true)
        launch(ctx, i)
        return "Alarm ${String.format(Locale.US, "%02d:%02d", h, min)} par set kar diya."
    }

    private fun timer(ctx: Context, s: String): String? {
        if (!rx("\\btimer\\b").containsMatchIn(s)) return null
        val m = rx("(\\d+)\\s*(seconds?|secs?|minutes?|mins?|minat|ghanta|ghante|hours?)").find(s)
            ?: return "Kitne der ka timer? Jaise: 5 minute ka timer."
        val n = m.groupValues[1].toInt()
        val u = m.groupValues[2].lowercase(Locale.ROOT)
        val secs = when {
            u.startsWith("sec") -> n
            u.startsWith("min") -> n * 60
            else -> n * 3600
        }
        launch(
            ctx,
            Intent(AlarmClock.ACTION_SET_TIMER)
                .putExtra(AlarmClock.EXTRA_LENGTH, secs)
                .putExtra(AlarmClock.EXTRA_SKIP_UI, true)
        )
        return "Timer shuru kar diya."
    }

    // ---------- battery, volume, time ----------

    private fun battery(ctx: Context, s: String): String? {
        if (s.length > 40 || !rx("\\b(battery|charge|charging)\\b").containsMatchIn(s)) return null
        val asks = rx("^battery$|kitni|kitna|percent|%|level|status|how much|kya|batao|bata|check|charging|charge")
        if (!asks.containsMatchIn(s)) return null
        val i = ctx.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = i?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = i?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        val st = i?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        if (level < 0 || scale <= 0) return "Battery ki jaankari nahi mil paayi."
        val pct = level * 100 / scale
        val charging = st == BatteryManager.BATTERY_STATUS_CHARGING || st == BatteryManager.BATTERY_STATUS_FULL
        return "Battery $pct percent hai" + if (charging) ", aur charge ho rahi hai." else "."
    }

    private fun volume(ctx: Context, s: String): String? {
        if (s.length > 40 || !rx("\\b(volume|awaaz|awaz|mute|silent)\\b").containsMatchIn(s)) return null
        val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val up = rx("\\b(up|badha|badhao|increase|zyada|jyada|tez|full|louder)\\b").containsMatchIn(s)
        val down = rx("\\b(down|kam|ghata|ghatao|decrease|dheema|low|softer)\\b").containsMatchIn(s)
        val mute = rx("\\b(mute|silent)\\b").containsMatchIn(s)
        return when {
            mute -> {
                am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_MUTE, AudioManager.FLAG_SHOW_UI)
                "Awaaz mute kar di."
            }
            up -> {
                repeat(3) { am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_RAISE, AudioManager.FLAG_SHOW_UI) }
                "Volume badha diya."
            }
            down -> {
                repeat(3) { am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_LOWER, AudioManager.FLAG_SHOW_UI) }
                "Volume kam kar diya."
            }
            else -> {
                am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_SAME, AudioManager.FLAG_SHOW_UI)
                "Volume slider khol diya."
            }
        }
    }

    private fun clock(s: String): String? {
        if (s.length > 40) return null
        val now = Date()
        if (rx("^(?:aaj\\s+ki\\s+|today'?s\\s+|what'?s\\s+(?:the\\s+)?|what\\s+is\\s+(?:the\\s+)?)?(?:date|tareekh|tarikh)(?:\\s+(?:kya|hai|today|batao))*$|kaun\\s+sa\\s+din|aaj\\s+kya\\s+din").containsMatchIn(s)) {
            return "Aaj ${SimpleDateFormat("EEEE, d MMMM yyyy", Locale.ENGLISH).format(now)} hai."
        }
        val timeAsk = "^(?:abhi\\s+|aaj\\s+|current\\s+)?(?:kya\\s+)?(?:the\\s+)?(?:time|samay)(?:\\s+(?:kya|hai|hua|batao|now|bata\\s+do))*$" +
            "|what'?s\\s+the\\s+time|what\\s+time\\s+is\\s+it|kitne\\s+baje|time\\s+kya"
        if (s.none { it.isDigit() } && rx(timeAsk).containsMatchIn(s)) {
            return "Abhi ${SimpleDateFormat("hh:mm a", Locale.ENGLISH).format(now)} ho rahe hain."
        }
        return null
    }

    // ---------- milestone 2: reminder, sms, calculator, weather, news, notifications ----------

    private class CmdError(message: String) : Exception(message)

    private class Pending(val who: String, val number: String, val body: String, val ts: Long)

    @Volatile
    private var pending: Pending? = null

    private fun unitSeconds(n: Int, u: String): Int {
        val x = u.lowercase(Locale.ROOT)
        return when {
            x.startsWith("sec") -> n
            x.startsWith("min") -> n * 60
            else -> n * 3600
        }
    }

    private fun reminder(ctx: Context, s: String): String? {
        val units = "seconds?|secs?|minutes?|mins?|minat|ghanta|ghante|hours?"
        val m1 = rx("^(\\d+)\\s*($units)\\s+(?:baad|mein|me|later)\\s+(?:mujhe\\s+)?(.+?)\\s*(?:yaad\\s+dila\\w*|remind\\s*me|bata\\w*)$").find(s)
        val m2 = rx("^remind\\s+me\\s+in\\s+(\\d+)\\s*($units)\\s+to\\s+(.+)$").find(s)
        val m = m1 ?: m2 ?: return null
        val secs = unitSeconds(m.groupValues[1].toInt(), m.groupValues[2])
        val what = m.groupValues[3].trim()
        launch(
            ctx,
            Intent(AlarmClock.ACTION_SET_TIMER)
                .putExtra(AlarmClock.EXTRA_LENGTH, secs)
                .putExtra(AlarmClock.EXTRA_MESSAGE, what)
                .putExtra(AlarmClock.EXTRA_SKIP_UI, true)
        )
        return "Theek hai, ${m.groupValues[1]} ${m.groupValues[2]} baad yaad dilaunga: $what."
    }

    private fun resolveContact(ctx: Context, target: String): Pair<String, String> {
        if (Regex("^[+\\d\\s-]{5,}$").matches(target)) {
            return Pair(target, target.replace(" ", "").replace("-", ""))
        }
        if (ctx.checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
            throw CmdError("Contacts ki permission chahiye. Doctor tab mein Permissions dabao.")
        }
        return lookupContact(ctx, target) ?: throw CmdError("$target naam ka contact nahi mila.")
    }

    private fun sms(ctx: Context, s: String): String? {
        val m = rx("^(.+?)\\s+ko\\s+(?:sms|message|msg|text)\\s*(?:bhejo|karo|send|kar\\s*do)?\\s*(?:ki|[:,])?\\s*(.+)$").find(s)
            ?: rx("^(?:sms|message|msg|text)\\s+(.+?)\\s*[:,]\\s*(.+)$").find(s)
            ?: return null
        val c = resolveContact(ctx, m.groupValues[1].trim())
        val body = m.groupValues[2].trim()
        if (body.isEmpty()) return null
        pending = Pending(c.first, c.second, body, System.currentTimeMillis())
        return "${c.first} (${c.second}) ko SMS bhejun: $body. Bhejne ke liye haan bolo, rokne ke liye nahi."
    }

    private fun pendingReply(ctx: Context, s: String): String? {
        val p = pending ?: return null
        pending = null
        if (System.currentTimeMillis() - p.ts > 90000) return null
        if (rx("^(?:haan|han|ha|yes|yeah|ok|okay|bhej\\s*do|bhejo|send|kar\\s*do|theek\\s*hai)\\b").containsMatchIn(s)) {
            if (ctx.checkSelfPermission(Manifest.permission.SEND_SMS) != PackageManager.PERMISSION_GRANTED) {
                return "SMS ki permission nahi hai. Doctor tab mein Permissions dabao."
            }
            sendSms(p.number, p.body)
            return "${p.who} ko SMS bhej diya."
        }
        if (rx("^(?:nahi|nahin|no|cancel|ruko|mat)\\b").containsMatchIn(s)) return "Theek hai, SMS cancel kar diya."
        return null
    }

    @Suppress("DEPRECATION")
    private fun sendSms(number: String, body: String) {
        val sm: SmsManager = SmsManager.getDefault()
        val parts = sm.divideMessage(body)
        sm.sendMultipartTextMessage(number, null, parts, null, null)
    }

    // --- calculator ---

    private class MathParser(private val s: String) {
        private var p = 0

        private fun skip() {
            while (p < s.length && s[p] == ' ') p++
        }

        fun parse(): Double {
            val v = expr()
            skip()
            if (p != s.length) throw IllegalArgumentException("bad expression")
            return v
        }

        private fun expr(): Double {
            var v = term()
            var go = true
            while (go) {
                skip()
                if (p < s.length && s[p] == '+') {
                    p++
                    v += term()
                } else if (p < s.length && s[p] == '-') {
                    p++
                    v -= term()
                } else {
                    go = false
                }
            }
            return v
        }

        private fun term(): Double {
            var v = factor()
            var go = true
            while (go) {
                skip()
                if (p < s.length && s[p] == '*') {
                    p++
                    v *= factor()
                } else if (p < s.length && s[p] == '/') {
                    p++
                    val d = factor()
                    if (d == 0.0) throw ArithmeticException("zero se divide nahi hota")
                    v /= d
                } else {
                    go = false
                }
            }
            return v
        }

        private fun factor(): Double {
            skip()
            if (p >= s.length) throw IllegalArgumentException("bad expression")
            if (s[p] == '-') {
                p++
                return -factor()
            }
            var v: Double
            if (s[p] == '(') {
                p++
                v = expr()
                skip()
                if (p >= s.length || s[p] != ')') throw IllegalArgumentException("bracket band nahi")
                p++
            } else {
                val st = p
                while (p < s.length && (s[p].isDigit() || s[p] == '.')) p++
                if (st == p) throw IllegalArgumentException("number nahi mila")
                v = s.substring(st, p).toDouble()
            }
            skip()
            if (p < s.length && s[p] == '%') {
                p++
                v /= 100.0
            }
            return v
        }
    }

    private fun calc(s: String): String? {
        var e = s.lowercase(Locale.ROOT)
        e = e.replace(Regex("^(?:calculate|calc|solve|hisab\\s+lagao|what\\s+is|whats|kitna\\s+hota\\s+hai)\\s+"), "")
        e = e.replace(Regex("\\s*(?:kitna\\s+hota\\s+hai|kitna\\s+hai|equals|=)\\s*$"), "")
        e = e.replace(Regex("\\bmultiplied\\s+by\\b|\\btimes\\b|\\binto\\b|\\bgunaa\\b|\\bguna\\b"), "*")
        e = e.replace(Regex("\\bdivided\\s+by\\b|\\bbhaag\\b|\\bby\\b"), "/")
        e = e.replace(Regex("\\bplus\\b|\\bjod\\b"), "+")
        e = e.replace(Regex("\\bminus\\b|\\bghata\\b"), "-")
        e = e.replace("×", "*").replace("÷", "/").replace(",", "")
        e = e.replace(Regex("(?<=\\d)\\s*x\\s*(?=\\d)"), "*")
        e = e.trim()
        if (!Regex("^[0-9+\\-*/().%\\s]+$").matches(e)) return null
        if (!e.any { it.isDigit() } || !Regex("[+\\-*/]").containsMatchIn(e)) return null
        val v = try {
            MathParser(e).parse()
        } catch (ex: ArithmeticException) {
            return "Zero se divide nahi ho sakta."
        } catch (ex: Exception) {
            return null
        }
        val text = if (v == Math.floor(v) && Math.abs(v) < 1e15) {
            v.toLong().toString()
        } else {
            String.format(Locale.US, "%.4f", v).trimEnd('0').trimEnd('.')
        }
        return "Jawab hai $text."
    }

    // --- weather (Open-Meteo, free, no key) ---

    private fun weatherText(code: Int): String = when (code) {
        0 -> "saaf aasman"
        1, 2 -> "halke baadal"
        3 -> "baadal chhaye hue"
        45, 48 -> "kohra"
        51, 53, 55, 56, 57 -> "boondabaandi"
        61, 63, 65, 66, 67 -> "barish"
        71, 73, 75, 77 -> "barfbaari"
        80, 81, 82 -> "baushaar"
        95, 96, 99 -> "toofan aur bijli"
        else -> "mausam mila-jula"
    }

    private fun weather(ctx: Context, s: String): String? {
        if (s.length > 60 || !rx("\\b(weather|mausam|temperature|barish|baarish)\\b").containsMatchIn(s)) return null
        val noise = setOf(
            "weather", "mausam", "temperature", "barish", "baarish", "kya", "hai", "ka", "ki", "ke", "mein", "me",
            "in", "of", "at", "today", "tomorrow", "kal", "aaj", "kaisa", "how", "is", "the", "what", "whats",
            "batao", "bata", "do", "abhi", "now", "forecast", "will", "be", "hoga", "rahega"
        )
        val words = s.lowercase(Locale.ROOT).split(Regex("[^a-z]+")).filter { it.isNotEmpty() && it !in noise }
        var city = words.joinToString(" ")
        if (city.isEmpty() || words.size > 3) city = Prefs.get(ctx, "home_city", "Delhi").ifBlank { "Delhi" }
        val tomorrow = rx("\\b(kal|tomorrow)\\b").containsMatchIn(s)

        val geo = JSONObject(AiEngine.get("https://geocoding-api.open-meteo.com/v1/search?count=1&name=" + Uri.encode(city)))
        val results = geo.optJSONArray("results")
        if (results == null || results.length() == 0) return "$city naam ki jagah nahi mili."
        val g = results.getJSONObject(0)
        val name = g.optString("name", city)
        val url = "https://api.open-meteo.com/v1/forecast?latitude=${g.getDouble("latitude")}&longitude=${g.getDouble("longitude")}" +
            "&current=temperature_2m,apparent_temperature,weather_code&daily=temperature_2m_max,temperature_2m_min," +
            "precipitation_probability_max,weather_code&timezone=auto&forecast_days=2"
        val w = JSONObject(AiEngine.get(url))
        val cur = w.getJSONObject("current")
        val daily = w.getJSONObject("daily")
        val i = if (tomorrow) 1 else 0
        val max = Math.round(daily.getJSONArray("temperature_2m_max").getDouble(i))
        val min = Math.round(daily.getJSONArray("temperature_2m_min").getDouble(i))
        val rain = daily.getJSONArray("precipitation_probability_max").optInt(i, 0)
        return if (tomorrow) {
            "$name mein kal ${weatherText(daily.getJSONArray("weather_code").getInt(1))}, " +
                "max $max aur min $min degree, barish ki sambhavna $rain percent."
        } else {
            "$name mein abhi ${Math.round(cur.getDouble("temperature_2m"))} degree hai " +
                "(mehsoos ${Math.round(cur.getDouble("apparent_temperature"))}), ${weatherText(cur.getInt("weather_code"))}. " +
                "Aaj max $max, min $min, barish ki sambhavna $rain percent."
        }
    }

    // --- news (Google News RSS) ---

    private fun news(ctx: Context, s: String): String? {
        if (s.length > 40 || !rx("\\b(news|khabar|khabrein|samachar)\\b").containsMatchIn(s)) return null
        val hindi = Prefs.get(ctx, "tts_lang", "hi-IN").startsWith("hi")
        val url = if (hindi) "https://news.google.com/rss?hl=hi&gl=IN&ceid=IN:hi" else "https://news.google.com/rss?hl=en-IN&gl=IN&ceid=IN:en"
        val xml = AiEngine.get(url)
        val parser = Xml.newPullParser()
        parser.setInput(StringReader(xml))
        val titles = ArrayList<String>()
        var inItem = false
        var ev = parser.eventType
        while (ev != XmlPullParser.END_DOCUMENT && titles.size < 5) {
            if (ev == XmlPullParser.START_TAG) {
                if (parser.name == "item") {
                    inItem = true
                } else if (inItem && parser.name == "title") {
                    titles.add(parser.nextText().substringBeforeLast(" - ").trim())
                }
            } else if (ev == XmlPullParser.END_TAG && parser.name == "item") {
                inItem = false
            }
            ev = parser.next()
        }
        if (titles.isEmpty()) return "Abhi khabrein nahi mil payi."
        return "Aaj ki badi khabrein. " + titles.mapIndexed { i, t -> "${i + 1}. $t" }.joinToString(". ")
    }

    // --- notifications ---

    private fun notifs(ctx: Context, s: String): String? {
        if (s.length > 50 || !rx("\\bnotifications?\\b").containsMatchIn(s)) return null
        if (!NotifService.enabled(ctx)) {
            launch(ctx, Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
            return "Notification access ON karna padega. Settings khol di, usme Jarvis ko allow karo."
        }
        if (NotifService.instance == null) return "Notification service abhi connect ho rahi hai, thodi der baad dobara pucho."
        val list = NotifService.recent(ctx)
        if (list.isEmpty()) return "Koi nayi notification nahi hai."
        return "Tumhari ${list.size} notifications hain. " + list.joinToString(". ")
    }

    // ---------- calls ----------

    private fun call(ctx: Context, s: String): String? {
        val m = rx("^(?:call|phone|dial)\\s+(.+)$").find(s)
            ?: rx("^(.+?)\\s+ko\\s+(?:call|phone|dial)(?:\\s+\\w+)*$").find(s)
            ?: return null
        val target = m.groupValues[1].trim()
        var number: String? = null
        var who = target
        if (Regex("^[+\\d\\s-]{5,}$").matches(target)) {
            number = target.replace(" ", "").replace("-", "")
        } else {
            if (ctx.checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
                return "Contacts ki permission chahiye. Doctor tab mein Permissions dabao."
            }
            val c = lookupContact(ctx, target) ?: return "$target naam ka contact nahi mila."
            who = c.first
            number = c.second
        }
        val uri = Uri.parse("tel:" + Uri.encode(number))
        return if (ctx.checkSelfPermission(Manifest.permission.CALL_PHONE) == PackageManager.PERMISSION_GRANTED) {
            launch(ctx, Intent(Intent.ACTION_CALL, uri))
            "$who ko call laga raha hu."
        } else {
            launch(ctx, Intent(Intent.ACTION_DIAL, uri))
            "$who ka number dialer mein khol diya. Seedha call ke liye Phone permission do."
        }
    }

    private fun lookupContact(ctx: Context, name: String): Pair<String, String>? {
        val c = ctx.contentResolver.query(
            ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
            arrayOf(
                ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                ContactsContract.CommonDataKinds.Phone.NUMBER
            ),
            ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME + " LIKE ?",
            arrayOf("%$name%"),
            null
        )
        c?.use {
            if (it.moveToFirst()) return Pair(it.getString(0), it.getString(1))
        }
        return null
    }

    // ---------- web, settings, apps ----------

    private fun search(ctx: Context, s: String): String? {
        val y = rx("^(?:youtube|play)\\s+(.+)$").find(s)
        if (y != null) {
            val q = y.groupValues[1].trim()
            launch(ctx, Intent(Intent.ACTION_VIEW, Uri.parse("https://www.youtube.com/results?search_query=" + Uri.encode(q))))
            return "YouTube par $q dhoondh raha hu."
        }
        val g = rx("^(?:google|search(?:\\s+for)?|dhundo|dhoondo)\\s+(.+)$").find(s) ?: return null
        val q = g.groupValues[1].trim()
        launch(ctx, Intent(Intent.ACTION_VIEW, Uri.parse("https://www.google.com/search?q=" + Uri.encode(q))))
        return "$q search kar raha hu."
    }

    private fun wifi(ctx: Context, s: String): String? {
        if (s.length > 40) return null
        if (rx("\\bwi-?fi\\b|\\bhotspot\\b").containsMatchIn(s)) {
            launch(ctx, Intent(Settings.Panel.ACTION_INTERNET_CONNECTIVITY))
            return "Android 10 ke baad app se wifi seedha on off nahi hota, isliye wifi panel khol diya."
        }
        if (rx("\\bbluetooth\\b").containsMatchIn(s)) {
            launch(ctx, Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
            return "Bluetooth settings khol di."
        }
        return null
    }

    private val knownApps = mapOf(
        "youtube" to "com.google.android.youtube", "whatsapp" to "com.whatsapp", "chrome" to "com.android.chrome",
        "instagram" to "com.instagram.android", "facebook" to "com.facebook.katana", "telegram" to "org.telegram.messenger",
        "spotify" to "com.spotify.music", "gmail" to "com.google.android.gm", "maps" to "com.google.android.apps.maps",
        "google maps" to "com.google.android.apps.maps", "play store" to "com.android.vending", "netflix" to "com.netflix.mediaclient",
        "snapchat" to "com.snapchat.android", "twitter" to "com.twitter.android", "hotstar" to "in.startv.hotstar",
        "amazon" to "in.amazon.mShop.android.shopping", "flipkart" to "com.flipkart.android", "google" to "com.google.android.googlequicksearchbox"
    )

    /** Finds an installed app by spoken name. Returns (label, launch intent) or null. */
    fun findApp(ctx: Context, name: String): Pair<String, Intent>? {
        val q = name.trim().lowercase(Locale.ROOT)
        if (q.isEmpty()) return null
        val pm = ctx.packageManager
        val kp = knownApps[q]
        if (kp != null) {
            val ki = pm.getLaunchIntentForPackage(kp)
            if (ki != null) return Pair(q.replaceFirstChar { it.uppercase() }, ki)
        }
        val main = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val apps = pm.queryIntentActivities(main, 0)
        val qn = q.replace(" ", "")
        var best: String? = null
        var bestLabel = ""
        var bestScore = 0
        for (a in apps) {
            val label = a.loadLabel(pm).toString()
            val l = label.lowercase(Locale.ROOT)
            val ln = l.replace(" ", "")
            val score = when {
                l == q || ln == qn -> 4
                l.startsWith(q) || ln.startsWith(qn) -> 3
                l.contains(q) || ln.contains(qn) -> 2
                qn.length >= 4 && qn.contains(ln) && ln.length >= 4 -> 1
                else -> 0
            }
            if (score > bestScore) {
                bestScore = score
                best = a.activityInfo.packageName
                bestLabel = label
            }
        }
        val pkg = best ?: return null
        val li = pm.getLaunchIntentForPackage(pkg) ?: return null
        return Pair(bestLabel, li)
    }

    private fun openApp(ctx: Context, s: String): String? {
        val tail = "(?:\\s+(?:karo|kar\\s*do|do|please|na|zara|jaldi))*"
        val m = rx("^(?:please\\s+|zara\\s+|jarvis\\s+)?(?:open|launch|kholo|khol|start)\\s+(.+?)" + tail + "$").find(s)
            ?: rx("^(?:please\\s+|zara\\s+|jarvis\\s+|mujhe\\s+)?(.+?)\\s+(?:open|kholo|khol(?:\\s+do)?|launch|chalu(?:\\s+karo)?|start)" + tail + "$").find(s)
            ?: return null
        var q = m.groupValues[1].trim().lowercase(Locale.ROOT)
        q = q.replace(Regex("^(?:the|mera|meri|mere|app|ye|yeh)\\s+"), "").replace(Regex("\\s+(?:app|application|ko|ka|ki)$"), "").trim()
        if (q.isEmpty() || q.length > 30 || q.split(" ").size > 3) return null
        val found = findApp(ctx, q)
            ?: return "$q naam ka app nahi mila. Home screen par jo naam dikhta hai wahi bolo, jaise: camera kholo."
        launch(ctx, found.second)
        return "${found.first} khol diya."
    }

    // ---------- any app, any task (universal agent) ----------

    private val appWords = listOf(
        "facebook", "instagram", "whatsapp", "telegram", "twitter", "snapchat", "linkedin", "pinterest", "reddit",
        "youtube", "chrome", "gmail", "maps", "spotify", "netflix", "amazon", "flipkart", "hotstar", "gallery",
        "settings", "camera", "contacts", "calendar", "photos", "files", "playstore", "play store"
    )
    private val taskVerbs = rx(
        "\\b(?:dekh\\w*|dikha\\w*|scroll|search|dhund\\w*|dhoond\\w*|like|comment|post|share|message|bhej\\w*|follow|unfollow|reels?|" +
            "stor(?:y|ies)|upload|play|chalao|check|read|padh\\w*|likh\\w*|type|delete|hata\\w*|save|download|karo|kar\\s*do|" +
            "reply|jawab|forward|block|mute|add|change|badlo|set|on|off|band|chalu|kholo\\s+aur|aur)\\b"
    )
    private val questionStart = rx("^(?:kya|kaun|kyu|kyun|kaise|what|who|why|how|when|which|is|are|do|does)\\b")

    private fun appTask(ctx: Context, s: String): String? {
        if (s.split(Regex("\\s+")).size < 3) return null
        if (questionStart.containsMatchIn(s)) return null
        val low = s.lowercase(Locale.ROOT)
        val app = appWords.firstOrNull { Regex("\\b" + Regex.escape(it) + "\\b").containsMatchIn(low) } ?: return null
        if (!taskVerbs.containsMatchIn(low)) return null
        val found = findApp(ctx, app)
        val task = "User ka kaam: \"$s\". Pehle $app app mein ye kaam karo."
        return startTask(ctx, task, found?.second, "Theek hai, $app mein karta hu. Rokne ke liye ruko bolo.", "generic")
    }

    // ---------- system navigation (needs Accessibility) ----------

    private fun systemNav(ctx: Context, s: String): String? {
        val acc = JarvisAccess.instance
        val need = { accessNeeded(ctx) }
        return when {
            rx("^(?:phone|screen|mobile)\\s+(?:lock|band)(?:\\s+(?:karo|kar\\s*do))?$").containsMatchIn(s) ||
                rx("^(?:lock\\s+(?:karo|kar\\s*do|phone|screen))$").containsMatchIn(s) -> {
                if (acc == null) need() else if (acc.lockScreen()) "Phone lock kar diya." else "Is phone par lock nahi ho paya."
            }
            rx("^(?:back|peeche)\\s*(?:jao|karo|chalo)?$").containsMatchIn(s) -> if (acc == null) need() else { acc.back(); "Back." }
            rx("^(?:home|ghar)\\s*(?:jao|chalo|screen)?$").containsMatchIn(s) -> if (acc == null) need() else { acc.home(); "Home par aa gaya." }
            rx("^(?:recent|recents|recent\\s+apps)(?:\\s+(?:kholo|dikhao))?$").containsMatchIn(s) -> if (acc == null) need() else { acc.recents(); "Recent apps." }
            rx("^(?:notification|notifications)\\s+(?:panel|bar)?\\s*(?:kholo|dikhao|khol\\s*do)$").containsMatchIn(s) -> if (acc == null) need() else { acc.notifications(); "Notification panel khol diya." }
            rx("^(?:quick\\s+settings|control\\s+center)(?:\\s+(?:kholo|dikhao))?$").containsMatchIn(s) -> if (acc == null) need() else { acc.quickSettings(); "Quick settings khol di." }
            else -> null
        }
    }

    // ---------- confirmation while the agent is waiting ----------

    private fun agentConfirm(s: String): String? {
        if (!PhoneAgent.waitingConfirm) return null
        if (rx("^(?:haan|han|ha|yes|yeah|ok|okay|kar\\s*do|karo|bhejo|bhej\\s*do|theek\\s*hai|post\\s*karo)\\b").containsMatchIn(s)) {
            PhoneAgent.answer(true)
            return "Theek hai."
        }
        if (rx("^(?:nahi|nahin|no|mat|cancel|ruko|stop|band)\\b").containsMatchIn(s)) {
            PhoneAgent.answer(false)
            return "Theek hai, nahi karta."
        }
        return null
    }
}
