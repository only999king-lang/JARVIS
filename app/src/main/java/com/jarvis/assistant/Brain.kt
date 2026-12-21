package com.jarvis.assistant

import android.content.Context
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class Reply(val text: String, val source: String)

/** Decides what to do with a sentence: phone command first, otherwise AI (Groq -> Gemini fallback). */
class Brain(private val ctx: Context) {
    val mem = Memory(ctx)

    fun handle(input: String): Reply {
        val text = input.trim()
        val name = Prefs.get(ctx, "user_name", "Boss")

        val local = Commands.tryHandle(ctx, mem, text)
        if (local != null) return Reply(local, "device")

        val groqKey = Prefs.get(ctx, "groq_key").trim()
        val gemKey = Prefs.get(ctx, "gemini_key").trim()
        val system = systemPrompt(name)
        val msgs = ArrayList<Pair<String, String>>(mem.recent(12))
        msgs.add(Pair("user", text))

        val mode = Prefs.get(ctx, "mode", "auto")
        if (mode == "offline") {
            return try {
                offline(system, msgs, text)
            } catch (e: Exception) {
                Reply("$name, offline jawab nahi ban paya: ${(e.message ?: e.javaClass.simpleName).take(160)}", "error")
            }
        }
        if (groqKey.isEmpty() && gemKey.isEmpty()) {
            return try {
                offline(system, msgs, text)
            } catch (e: Exception) {
                Reply("$name, abhi koi AI key nahi hai. Settings mein Groq ya Gemini ki free API key daal do.", "none")
            }
        }

        val groqModel = Prefs.get(ctx, "groq_model", "llama-3.3-70b-versatile").ifBlank { "llama-3.3-70b-versatile" }
        val gemModel = Prefs.get(ctx, "gemini_model", "gemini-2.0-flash").ifBlank { "gemini-2.0-flash" }
        val order = if (Prefs.get(ctx, "primary", "groq") == "gemini") listOf("gemini", "groq") else listOf("groq", "gemini")

        val errors = StringBuilder()
        for (p in order) {
            try {
                if (p == "groq" && groqKey.isNotEmpty()) {
                    CloudLog.add(ctx, "groq", "chat", msgs.sumOf { it.second.length })
                    val r = AiEngine.groq(groqKey, groqModel, system, msgs)
                    mem.addPair(text, r)
                    return Reply(r, "groq")
                }
                if (p == "gemini" && gemKey.isNotEmpty()) {
                    CloudLog.add(ctx, "gemini", "chat", msgs.sumOf { it.second.length })
                    val r = AiEngine.gemini(gemKey, gemModel, system, msgs)
                    mem.addPair(text, r)
                    return Reply(r, "gemini")
                }
            } catch (e: Exception) {
                errors.append(p).append(": ").append(e.message ?: e.javaClass.simpleName).append(" | ")
            }
        }
        if (mode == "auto") {
            try {
                return offline(system, msgs, text)
            } catch (e: Exception) {
                errors.append("offline: ").append(e.message ?: e.javaClass.simpleName)
            }
        }
        return Reply(
            "$name, AI se connect nahi ho paya. Internet ya API key check karo. (${errors.toString().take(170)})",
            "error"
        )
    }

    /** Runs the on-device model. Throws a readable error if it is not set up. */
    private fun offline(system: String, msgs: List<Pair<String, String>>, text: String): Reply {
        if (!OfflineLlm.SUPPORTED) throw IllegalStateException("is APK mein offline engine nahi hai")
        val path = ModelStore.pathOf(ctx, Prefs.get(ctx, "offline_model"))
            ?: throw IllegalStateException("offline model chuna nahi hai (Models tab)")
        val sb = StringBuilder()
        sb.append("System: ").append(system.take(900)).append("\n")
        for ((r, c) in msgs.takeLast(7).dropLast(1)) {
            sb.append(if (r == "assistant") "Assistant: " else "User: ").append(c.take(400)).append("\n")
        }
        sb.append("User: ").append(text).append("\nAssistant:")
        val r = OfflineLlm.generate(path, sb.toString()).trim()
        if (r.isEmpty()) throw IllegalStateException("model ne khali jawab diya")
        mem.addPair(text, r)
        return Reply(r, "offline")
    }

    private fun systemPrompt(name: String): String {
        val now = SimpleDateFormat("EEEE, d MMMM yyyy, hh:mm a", Locale.ENGLISH).format(Date())
        val persona = when (Prefs.get(ctx, "persona", "jarvis")) {
            "friday" -> "Tone: warm, friendly and quick, like FRIDAY."
            "funny" -> "Tone: witty and playful with light humour, still useful."
            "serious" -> "Tone: strictly professional, short and factual."
            else -> "Tone: calm, polite, slightly witty, loyal, like Tony Stark's JARVIS."
        }
        val facts = mem.facts().take(30).joinToString("\n") { "- " + it.second }
        val sb = StringBuilder()
        sb.append("You are JARVIS, the personal AI assistant of $name, running as an Android app on their phone. ")
        sb.append(persona).append("\n")
        sb.append("Language: reply in Hinglish (Hindi written in Roman letters mixed with English) by default. ")
        sb.append("If the user writes pure English, reply in English. Address the user as \"$name\".\n")
        sb.append("Your replies are spoken aloud: keep them short (1 to 4 sentences) unless the user asks for detail. ")
        sb.append("Do not use markdown, bullet symbols, asterisks or emojis.\n")
        sb.append("Phone actions (torch, alarm, calls, opening apps, notes, battery) are done by the app itself when the user gives a direct command. ")
        sb.append("Never claim you performed a phone action yourself (opening apps, playing songs, calling, tapping). ")
        sb.append("If the user asks for such an action and you are answering instead of the app, say honestly that the command was not understood and suggest a clear form like: \"youtube kholo\", \"youtube pe arijit singh gana play karo\", \"karo: settings mein wifi kholo\". Never say \"kar diya\" or \"khol raha hu\".\n")
        sb.append("Current date and time: $now.\n")
        if (facts.isNotEmpty()) sb.append("Things you remember about the user:\n").append(facts).append("\n")
        return sb.toString()
    }
}
