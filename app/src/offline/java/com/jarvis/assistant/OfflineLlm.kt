package com.jarvis.assistant

import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig

/**
 * On-device LLM through Google's LiteRT-LM. Needs a .litertlm model file (see the Models tab).
 * The engine is loaded once and reused; loading can take around 10 seconds.
 * CPU backend is used because it works on every phone.
 */
object OfflineLlm {
    const val SUPPORTED = true

    private var engine: Engine? = null
    private var loadedPath: String? = null

    @Synchronized
    fun generate(modelPath: String, prompt: String): String {
        var e = engine
        if (e == null || loadedPath != modelPath) {
            close()
            val fresh = Engine(EngineConfig(modelPath = modelPath, backend = Backend.CPU()))
            fresh.initialize()
            engine = fresh
            loadedPath = modelPath
            e = fresh
        }
        val conversation = e.createConversation()
        try {
            return conversation.sendMessage(prompt).text.toString().trim()
        } finally {
            conversation.close()
        }
    }

    @Synchronized
    fun close() {
        try {
            engine?.close()
        } catch (ex: Exception) {
            // ignore
        }
        engine = null
        loadedPath = null
    }
}
