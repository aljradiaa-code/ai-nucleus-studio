package com.ainucleus.studio.engine

import android.util.Log
import com.ainucleus.studio.engine.native_.NativeLlama
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

class LlmEngineImpl : LlmEngine {
    @Volatile private var loaded = false
    @Volatile private var loadedPath: String? = null

    override val backendName: String
        get() = if (NativeLlama.isAvailable()) "llama.cpp (Native)" else "Fallback Stub"

    override fun load(modelPath: String, contextLength: Int, threadCount: Int): Boolean {
        val file = File(modelPath)
        if (!file.exists()) {
            Log.e(TAG, "model file does not exist: $modelPath")
            return false
        }
        if (file.length() < 1024) {
            Log.e(TAG, "model file too small: ${file.length()} bytes")
            return false
        }
        if (loaded && loadedPath == modelPath) {
            Log.i(TAG, "model already loaded: $modelPath")
            return true
        }
        if (loaded) {
            Log.i(TAG, "unloading previous model before loading new one: $loadedPath")
            unload()
        }
        Log.i(TAG, "loading model: $modelPath (${file.length() / 1024 / 1024}MB), ctx=$contextLength, threads=$threadCount")

        if (!NativeLlama.isAvailable()) {
            loaded = true; loadedPath = modelPath
            return true
        }

        val safeCtx = contextLength.coerceAtMost(2048)
        val safeThreads = threadCount.coerceIn(1, 4)

        return try {
            val initOk = NativeLlama.init()
            if (!initOk) {
                Log.e(TAG, "nativeInit failed")
                return false
            }
            Log.i(TAG, "nativeInit OK, calling nativeLoad...")
            val loadOk = NativeLlama.load(modelPath, safeCtx, safeThreads)
            if (loadOk) {
                loaded = true; loadedPath = modelPath
                Log.i(TAG, "model loaded successfully")
                true
            } else {
                Log.e(TAG, "nativeLoad returned false")
                false
            }
        } catch (e: Throwable) {
            Log.e(TAG, "load failed with throwable: ${e.javaClass.name}: ${e.message}", e)
            false
        }
    }

    override fun generate(prompt: String, maxTokens: Int, temperature: Float, onToken: (String) -> Unit): String {
        if (!loaded) {
            Log.w(TAG, "generate called but model not loaded")
            return "[النموذج غير محمّل — اضغط تشغيل أولاً]"
        }
        if (!NativeLlama.isAvailable()) {
            val stub = "[رد رمزي — المكتبة الأصلية غير متوفرة]\nالاستفسار: ${prompt.take(200)}"
            return stub
        }

        return try {
            // البرومبت الخام يُغلَّف كرسالة مستخدم عبر قالب المحادثة —
            // نماذج Instruct لا تعطي رداً سليماً بدون قالب (سبب الردود المشوهة سابقاً)
            val templated = wrapSinglePrompt(prompt)
            Log.i(TAG, "generating, prompt length=${templated.length}, maxTokens=$maxTokens")
            val result = NativeLlama.generate(templated, maxTokens.coerceAtMost(1024), temperature, 0.95f)
            val cleaned = stripTemplateTokens(result)
            if (cleaned.isBlank() || cleaned == "[error]") {
                Log.e(TAG, "generate returned empty or error")
                "[خطأ في التوليد]"
            } else {
                Log.i(TAG, "generated ${cleaned.length} chars")
                cleaned
            }
        } catch (e: Throwable) {
            Log.e(TAG, "generate failed: ${e.javaClass.name}: ${e.message}", e)
            "[خطأ: ${e.message}]"
        }
    }

    override fun chat(messages: List<Pair<String, String>>, maxTokens: Int, temperature: Float): String {
        if (!loaded) return "[النموذج غير محمّل — اضغط تشغيل أولاً]"
        if (!NativeLlama.isAvailable()) return "[رد رمزي — المكتبة الأصلية غير متوفرة]"

        return try {
            val templated = applyTemplate(messages)
            Log.i(TAG, "chat: ${messages.size} messages, templated length=${templated.length}")
            val result = NativeLlama.generate(templated, maxTokens.coerceAtMost(1024), temperature, 0.95f)
            val cleaned = stripTemplateTokens(result)
            if (cleaned.isBlank() || cleaned == "[error]") "[خطأ في التوليد]" else cleaned
        } catch (e: Throwable) {
            Log.e(TAG, "chat failed: ${e.javaClass.name}: ${e.message}", e)
            "[خطأ: ${e.message}]"
        }
    }

    override fun chatStream(messages: List<Pair<String, String>>, maxTokens: Int, temperature: Float, onToken: (String) -> Unit): String {
        if (!loaded) return "[النموذج غير محمّل — اضغط تشغيل أولاً]"
        if (!NativeLlama.isAvailable()) return "[رد رمزي — المكتبة الأصلية غير متوفرة]"
        return try {
            val templated = applyTemplate(messages)
            Log.i(TAG, "chatStream: ${messages.size} messages, templated length=${templated.length}, maxTokens=$maxTokens")
            val raw = StringBuilder()
            var emitted = ""
            val result = NativeLlama.generateStream(templated, maxTokens.coerceAtMost(1024), temperature, 0.95f) { piece ->
                raw.append(piece)
                val cleaned = stripTemplateTokens(raw.toString())
                if (cleaned.length > emitted.length && cleaned.startsWith(emitted)) {
                    val delta = cleaned.substring(emitted.length)
                    emitted = cleaned
                    if (delta.isNotEmpty()) onToken(delta)
                }
            }
            val cleaned = stripTemplateTokens(result)
            if (cleaned.isBlank() || cleaned == "[error]") "[خطأ في التوليد]" else cleaned
        } catch (e: Throwable) {
            Log.e(TAG, "chatStream failed: ${e.javaClass.name}: ${e.message}", e)
            "[خطأ: ${e.message}]"
        }
    }

    override fun requestStop() {
        try { if (NativeLlama.isAvailable()) NativeLlama.requestStop() } catch (e: Throwable) { Log.e(TAG, "requestStop failed", e) }
    }

    /** يبني JSON للرسائل ويستدعي قالب المحادثة الأصلي من ملف GGUF */
    private fun applyTemplate(messages: List<Pair<String, String>>): String {
        // رسالة نظام افتراضية إن لم توجد — توجه النموذج للإجابة المباشرة
        val msgs = if (messages.none { it.first == "system" }) {
            listOf("system" to DEFAULT_SYSTEM) + messages
        } else messages
        val json = buildJsonMessages(msgs)
        val templated = NativeLlama.applyChatTemplate(json)
        if (templated.isNotBlank()) return templated
        // احتياط: قالب ChatML يدوي (نماذج Qwen)
        Log.w(TAG, "native template unavailable, using manual ChatML")
        return manualChatML(msgs)
    }

    /** يغلّف برومبت خاماً كرسالة مستخدم واحدة */
    private fun wrapSinglePrompt(prompt: String): String {
        val json = buildJsonMessages(listOf("system" to DEFAULT_SYSTEM, "user" to prompt))
        val templated = NativeLlama.applyChatTemplate(json)
        if (templated.isNotBlank()) return templated
        return manualChatML(listOf("system" to DEFAULT_SYSTEM, "user" to prompt))
    }

    override fun embed(text: String): FloatArray? {
        if (!loaded || !NativeLlama.isAvailable()) return null
        return try { NativeLlama.embed(text) } catch (e: Throwable) { Log.e(TAG, "embed failed", e); null }
    }

    override fun countTokens(text: String): Int {
        if (!loaded || !NativeLlama.isAvailable()) return (text.length / 4) + 1
        return try { NativeLlama.countTokens(text) } catch (e: Throwable) { (text.length / 4) + 1 }
    }

    override fun unload() {
        try { if (NativeLlama.isAvailable()) NativeLlama.unload() } catch (e: Throwable) { Log.e(TAG, "unload failed", e) }
        loaded = false; loadedPath = null
    }

    override val isLoaded: Boolean get() = loaded
    override val memoryMB: Long
        get() = if (NativeLlama.isAvailable()) try { NativeLlama.memoryMB() } catch (e: Throwable) { 0L } else 0L

    companion object {
        private const val TAG = "LlmEngineImpl"
        private const val DEFAULT_SYSTEM =
            "أنت مساعد ذكي يعمل محلياً على الجهاز. أجب بلغة المستخدم إجابة موجزة ومباشرة وصحيحة. لا تكرر الرموز ولا الحروف."

        private fun buildJsonMessages(messages: List<Pair<String, String>>): String {
            val arr = JSONArray()
            for ((role, content) in messages) {
                arr.put(JSONObject().put("role", role).put("content", content))
            }
            return arr.toString()
        }

        /** ChatML اليدوي — يستخدم إذا لم يتوفر قالب في بيانات GGUF */
        private fun manualChatML(messages: List<Pair<String, String>>): String = buildString {
            for ((role, content) in messages) {
                append("<|im_start|>").append(role).append("\n").append(content).append("<|im_end|>\n")
            }
            append("<|im_start|>assistant\n")
        }

        /** يزيل رموز القالب المتبقية من المخرجات */
        private fun stripTemplateTokens(text: String): String {
            return text
                .replace("<|im_start|>", "").replace("<|im_end|>", "")
                .replace("<|im_sep|>", "").replace("<|eot_id|>", "").replace("<|end_of_text|>", "")
                .replace("[INST]", "").replace("[/INST]", "").replace("<<sys>>", "").replace("<</sys>>", "")
                .trim()
        }
    }
}
