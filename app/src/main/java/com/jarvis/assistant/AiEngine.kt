package com.jarvis.assistant

import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/** Talks to Groq and Gemini with plain HTTPS (no external libraries). */
object AiEngine {
    class AiError(message: String) : Exception(message)

    private const val UA = "JarvisAndroid/0.1"

    private fun post(url: String, headers: Map<String, String>, body: String): String {
        val conn = URL(url).openConnection() as HttpURLConnection
        try {
            conn.requestMethod = "POST"
            conn.connectTimeout = 15000
            conn.readTimeout = 45000
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json")
            conn.setRequestProperty("User-Agent", UA)
            for ((k, v) in headers) conn.setRequestProperty(k, v)
            conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
            if (code !in 200..299) throw AiError("HTTP $code ${text.take(180)}")
            return text
        } finally {
            conn.disconnect()
        }
    }

    /** Plain HTTPS GET (weather, news). */
    fun get(url: String): String {
        val conn = URL(url).openConnection() as HttpURLConnection
        try {
            conn.requestMethod = "GET"
            conn.connectTimeout = 12000
            conn.readTimeout = 20000
            conn.setRequestProperty("User-Agent", UA)
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
            if (code !in 200..299) throw AiError("HTTP $code")
            return text
        } finally {
            conn.disconnect()
        }
    }

    /** msgs: list of (role, content) where role is "user" or "assistant". */
    fun groq(key: String, model: String, system: String, msgs: List<Pair<String, String>>): String {
        val arr = JSONArray()
        arr.put(JSONObject().put("role", "system").put("content", system))
        for ((r, c) in msgs) arr.put(JSONObject().put("role", r).put("content", c))
        val body = JSONObject()
            .put("model", model)
            .put("messages", arr)
            .put("temperature", 0.7)
            .put("max_tokens", 700)
            .toString()
        val res = post(
            "https://api.groq.com/openai/v1/chat/completions",
            mapOf("Authorization" to "Bearer $key"),
            body
        )
        return JSONObject(res).getJSONArray("choices").getJSONObject(0)
            .getJSONObject("message").getString("content").trim()
    }

    fun gemini(key: String, model: String, system: String, msgs: List<Pair<String, String>>): String {
        val contents = JSONArray()
        for ((r, c) in msgs) {
            contents.put(
                JSONObject()
                    .put("role", if (r == "assistant") "model" else "user")
                    .put("parts", JSONArray().put(JSONObject().put("text", c)))
            )
        }
        val body = JSONObject()
            .put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", system))))
            .put("contents", contents)
            .put("generationConfig", JSONObject().put("temperature", 0.7).put("maxOutputTokens", 700))
            .toString()
        val res = post(
            "https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent",
            mapOf("x-goog-api-key" to key),
            body
        )
        return extractGemini(res)
    }

    private fun extractGemini(res: String): String {
        val cands = JSONObject(res).optJSONArray("candidates")
        if (cands == null || cands.length() == 0) throw AiError("Gemini ne khali jawab diya")
        return cands.getJSONObject(0).getJSONObject("content").getJSONArray("parts")
            .getJSONObject(0).getString("text").trim()
    }

    /** Ask Gemini about an image (a JPEG, base64 encoded). Used for "screen dekho". */
    fun geminiVision(key: String, model: String, system: String, prompt: String, jpegBase64: String): String {
        val parts = JSONArray()
            .put(JSONObject().put("inline_data", JSONObject().put("mime_type", "image/jpeg").put("data", jpegBase64)))
            .put(JSONObject().put("text", prompt))
        val body = JSONObject()
            .put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", system))))
            .put("contents", JSONArray().put(JSONObject().put("role", "user").put("parts", parts)))
            .put("generationConfig", JSONObject().put("temperature", 0.4).put("maxOutputTokens", 500))
            .toString()
        val res = post(
            "https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent",
            mapOf("x-goog-api-key" to key),
            body
        )
        return extractGemini(res)
    }
}
