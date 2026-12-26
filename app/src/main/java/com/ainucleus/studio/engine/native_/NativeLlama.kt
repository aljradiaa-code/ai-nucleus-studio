package com.ainucleus.studio.engine.native_

import android.util.Log

/**
 * جسر JNI لمكتبة llama.cpp.
 * يحمّل المكتبات الأصلية: omp، ggml، llama، ainucleus_jni.
 * يُعلن _nativeAvailable و _nativeError قبل كتلة init.
 */
class NativeLlama private constructor() {
    companion object {
        private const val TAG = "NativeLlama"

        @Volatile private var _nativeAvailable = false
        @Volatile private var _nativeError: String? = null

        init {
            loadNativeChain()
        }

        /**
         * يحمل سلسلة المكتبات الأصلية بالترتيب مع تشخيص دقيق لأي فشل.
         * مع الربط الصريح (DT_NEEDED في libainucleus_jni.so) فإن تحميل
         * ainucleus_jni وحده يكفي نظرياً — لكن الترتيب الصريح يعطي رسائل
         * خطأ أدقّ إذا نقصت مكتبة ما.
         */
        private fun loadNativeChain() {
            val libs = arrayOf(
                "omp" to "OpenMP",
                "ggml" to "GGML",
                "llama" to "llama.cpp",
                "ainucleus_jni" to "جسر JNI"
            )
            val loaded = mutableListOf<String>()
            for ((lib, label) in libs) {
                try {
                    System.loadLibrary(lib)
                    loaded.add(lib)
                } catch (e: UnsatisfiedLinkError) {
                    val err = "فشل تحميل lib$lib.so ($label): ${e.message}"
                    _nativeAvailable = false
                    _nativeError = err
                    Log.w(TAG, err)
                    return
                } catch (e: Throwable) {
                    val err = "فشل تحميل lib$lib.so ($label): ${e.message}"
                    _nativeAvailable = false
                    _nativeError = err
                    Log.w(TAG, err)
                    return
                }
            }
            _nativeAvailable = true
            _nativeError = null
            Log.i(TAG, "Native libraries loaded successfully: $loaded")
        }

        fun isAvailable(): Boolean = _nativeAvailable
        fun nativeError(): String? = _nativeError
        val nativeAvailable: Boolean get() = _nativeAvailable
        val nativeErrorVal: String? get() = _nativeError

        @JvmStatic external fun nativeInit(): Boolean
        @JvmStatic external fun nativeSetCrashLogPath(dirPath: String)
        @JvmStatic external fun nativeLoad(path: String, ctxLen: Int, threads: Int): Boolean
        @JvmStatic external fun nativeGenerate(prompt: String, maxTokens: Int, temp: Float, topP: Float): String
        @JvmStatic external fun nativeGenerateStream(prompt: String, maxTokens: Int, temp: Float, topP: Float, callback: kotlin.jvm.functions.Function1<String, Any?>): Int
        @JvmStatic external fun nativeRequestStop()
        @JvmStatic external fun nativeApplyChatTemplate(jsonMessages: String): String
        @JvmStatic external fun nativeEmbed(text: String): FloatArray?
        @JvmStatic external fun nativeCountTokens(text: String): Int
        @JvmStatic external fun nativeUnload()
        @JvmStatic external fun nativeMemoryMB(): Long

        // Kotlin convenience wrappers
        fun init(): Boolean {
            if (!_nativeAvailable) return false
            return try { nativeInit() } catch (e: Throwable) { Log.e(TAG, "init failed", e); false }
        }

        /** يحدد مكان كتابة سجل الأعطال الأصلية (SIGSEGV/SIGABRT) للعرض من الإعدادات */
        fun setCrashLogPath(dirPath: String) {
            if (!_nativeAvailable) return
            try { nativeSetCrashLogPath(dirPath) } catch (e: Throwable) { Log.e(TAG, "setCrashLogPath failed", e) }
        }

        fun load(path: String, ctxLen: Int, threads: Int): Boolean {
            if (!_nativeAvailable) return false
            return try { nativeInit() && nativeLoad(path, ctxLen, threads) } catch (e: Throwable) { Log.e(TAG, "load failed", e); false }
        }

        fun generate(prompt: String, maxTokens: Int, temp: Float, topP: Float): String {
            if (!_nativeAvailable) return "[native not available]"
            return try { nativeGenerate(prompt, maxTokens, temp, topP) } catch (e: Throwable) { Log.e(TAG, "generate failed", e); "[error]" }
        }

        /** توليد بثّي: يستدعي [onToken] لكل قطعة نصية مكتملة UTF-8 ويعيد النص الكامل. */
        fun generateStream(prompt: String, maxTokens: Int, temp: Float, topP: Float, onToken: (String) -> Unit): String {
            if (!_nativeAvailable) return "[native not available]"
            val sb = StringBuilder()
            return try {
                val callback = object : kotlin.jvm.functions.Function1<String, Any?> {
                    override fun invoke(piece: String): Any? {
                        if (piece.isNotEmpty()) {
                            sb.append(piece)
                            try { onToken(piece) } catch (_: Throwable) {}
                        }
                        return null
                    }
                }
                nativeGenerateStream(prompt, maxTokens, temp, topP, callback)
                sb.toString()
            } catch (e: Throwable) {
                Log.e(TAG, "generateStream failed", e)
                sb.toString().ifEmpty { "[error]" }
            }
        }

        /** يطلب إيقاف التوليد الجاري (تعاوني). */
        fun requestStop() {
            if (!_nativeAvailable) return
            try { nativeRequestStop() } catch (e: Throwable) { Log.e(TAG, "requestStop failed", e) }
        }

        /**
         * يطبّق قالب المحادثة المدمج في النموذج (ChatML لـ Qwen2.5).
         * jsonMessages بصيغة [{"role":"system","content":".."},{"role":"user","content":".."}]
         * يعيد البرومبت المنسّق أو نصاً فارغاً إن لم يتوفر قالب.
         */
        fun applyChatTemplate(jsonMessages: String): String {
            if (!_nativeAvailable) return ""
            return try { nativeApplyChatTemplate(jsonMessages) } catch (e: Throwable) { Log.e(TAG, "applyChatTemplate failed", e); "" }
        }

        fun embed(text: String): FloatArray? {
            if (!_nativeAvailable) return null
            return try { nativeEmbed(text) } catch (e: Throwable) { Log.e(TAG, "embed failed", e); null }
        }

        fun countTokens(text: String): Int {
            if (!_nativeAvailable) return (text.length / 4) + 1
            return try { nativeCountTokens(text) } catch (e: Throwable) { Log.e(TAG, "countTokens failed", e); (text.length / 4) + 1 }
        }

        fun unload() {
            if (!_nativeAvailable) return
            try { nativeUnload() } catch (e: Throwable) { Log.e(TAG, "unload failed", e) }
        }

        fun memoryMB(): Long {
            if (!_nativeAvailable) return 0L
            return try { nativeMemoryMB() } catch (e: Throwable) { Log.e(TAG, "memoryMB failed", e); 0L }
        }
    }
}
