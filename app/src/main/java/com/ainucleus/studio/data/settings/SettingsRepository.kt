package com.ainucleus.studio.data.settings

import android.content.Context
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey

class SettingsRepository(context: Context) {
    private val prefs = try {
        val masterKey = MasterKey.Builder(context).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build()
        EncryptedSharedPreferences.create(context, "ainucleus_secure_prefs", masterKey, EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV, EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM)
    } catch (e: Exception) { context.getSharedPreferences("ainucleus_prefs", Context.MODE_PRIVATE) }

    var teacherApiUrl: String
        get() = prefs.getString(KEY_TEACHER_URL, "https://api.openai.com/v1/chat/completions") ?: ""
        set(v) { prefs.edit().putString(KEY_TEACHER_URL, v).apply() }
    var teacherApiKey: String
        get() = prefs.getString(KEY_TEACHER_KEY, "") ?: ""
        set(v) { prefs.edit().putString(KEY_TEACHER_KEY, v).apply() }
    var teacherModel: String
        get() = prefs.getString(KEY_TEACHER_MODEL, "gpt-4o-mini") ?: ""
        set(v) { prefs.edit().putString(KEY_TEACHER_MODEL, v).apply() }
    var contextLength: Int
        get() = prefs.getInt(KEY_CTX_LEN, 2048)
        set(v) { prefs.edit().putInt(KEY_CTX_LEN, v).apply() }
    var threadCount: Int
        get() = prefs.getInt(KEY_THREADS, 4)
        set(v) { prefs.edit().putInt(KEY_THREADS, v).apply() }
    var temperature: Float
        get() = prefs.getFloat(KEY_TEMP, 0.7f)
        set(v) { prefs.edit().putFloat(KEY_TEMP, v).apply() }
    var ragTopK: Int
        get() = prefs.getInt(KEY_RAG_K, 4)
        set(v) { prefs.edit().putInt(KEY_RAG_K, v).apply() }
    var ragEnabled: Boolean
        get() = prefs.getBoolean(KEY_RAG_ON, true)
        set(v) { prefs.edit().putBoolean(KEY_RAG_ON, v).apply() }
    /** التمثيلات الدلالية في الاسترجاع (افتراضياً false: استرجاع معجمي BM25 سريع أولاً). */
    var ragDenseEnabled: Boolean
        get() = prefs.getBoolean(KEY_RAG_DENSE, false)
        set(v) { prefs.edit().putBoolean(KEY_RAG_DENSE, v).apply() }
    var minAccuracyGate: Float
        get() = prefs.getFloat(KEY_GATE, 0.75f)
        set(v) { prefs.edit().putFloat(KEY_GATE, v.coerceIn(0f, 1f)).apply() }

    /** ترقية تلقائية للمرشح في مسار التعلّم (افتراضياً false: موافقة بشرية إلزامية). */
    var autoPromoteModel: Boolean
        get() = prefs.getBoolean(KEY_AUTO_PROMOTE, false)
        set(v) { prefs.edit().putBoolean(KEY_AUTO_PROMOTE, v).apply() }

    /** فحص SHA-256 وبنية GGUF قبل كل تحميل للنموذج (افتراضياً true — حماية من الملفات التالفة). */
    var verifyModelBeforeLoad: Boolean
        get() = prefs.getBoolean(KEY_VERIFY_BEFORE_LOAD, true)
        set(v) { prefs.edit().putBoolean(KEY_VERIFY_BEFORE_LOAD, v).apply() }

    // مفتاح Twelve Data API لجلب أسعار XAU/USD
    var twelveDataApiKey: String
        get() = prefs.getString(KEY_TWELVEDATA_KEY, "") ?: ""
        set(v) { prefs.edit().putString(KEY_TWELVEDATA_KEY, v).apply() }

    // مزود بيانات التداول: "twelvedata" (افتراضي لـ XAU/USD) أو "binance" (للعملات الرقمية)
    var dataProvider: String
        get() = prefs.getString(KEY_DATA_PROVIDER, "twelvedata") ?: "twelvedata"
        set(v) { prefs.edit().putString(KEY_DATA_PROVIDER, v).apply() }

    // رمز التداول: "XAU/USD" (افتراضي للذهب عبر Twelve Data) أو "BTCUSDT" (لـ Binance)
    var tradingSymbol: String
        get() = prefs.getString(KEY_TRADING_SYMBOL, "XAU/USD") ?: "XAU/USD"
        set(v) { prefs.edit().putString(KEY_TRADING_SYMBOL, v).apply() }

    // الفاصل الزمني لجلب السعر بالثواني — اختياري، افتراضي 150 (2.5 دقيقة)
    // للمخطط المجاني Twelve Data: 8 طلبات/دقيقة، فـ 150 ثانية آمن جداً.
    // يمكن تقليله لـ 30 ثانية إذا كان لديك مخطط مدفوع.
    var pollingIntervalSeconds: Int
        get() = prefs.getInt(KEY_POLLING_INTERVAL, 150)
        set(v) { prefs.edit().putInt(KEY_POLLING_INTERVAL, v.coerceIn(10, 3600)).apply() }

    // ===== صلاحية التنفيذ الذاتي للصفقات (منظومة التعلم الدائرية) =====
    /** هل يُسمح للنموذج المحلي بتنفيذ الصفقات تلقائياً؟ */
    var autoTradeEnabled: Boolean
        get() = prefs.getBoolean(KEY_AUTO_TRADE, false)
        set(v) { prefs.edit().putBoolean(KEY_AUTO_TRADE, v).apply() }

    /** حد الثقة الأدنى لتنفيذ صفقة آلية (0.0-1.0) */
    var autoTradeConfidenceGate: Float
        get() = prefs.getFloat(KEY_AUTO_TRADE_GATE, 0.6f)
        set(v) { prefs.edit().putFloat(KEY_AUTO_TRADE_GATE, v.coerceIn(0f, 1f)).apply() }

    /** تحليل الصفقات المغلقة بالـ LLM لاستخراج سبب النجاح/الفشل (حلقة التعلم) */
    var tradeFeedbackEnabled: Boolean
        get() = prefs.getBoolean(KEY_TRADE_FEEDBACK, true)
        set(v) { prefs.edit().putBoolean(KEY_TRADE_FEEDBACK, v).apply() }

    companion object {
        private const val KEY_TEACHER_URL = "teacher_url"; private const val KEY_TEACHER_KEY = "teacher_key"
        private const val KEY_TEACHER_MODEL = "teacher_model"; private const val KEY_CTX_LEN = "ctx_len"
        private const val KEY_THREADS = "threads"; private const val KEY_TEMP = "temp"
        private const val KEY_RAG_K = "rag_k"; private const val KEY_RAG_ON = "rag_on"; private const val KEY_RAG_DENSE = "rag_dense"; private const val KEY_GATE = "gate"
        private const val KEY_TWELVEDATA_KEY = "twelvedata_key"
        private const val KEY_DATA_PROVIDER = "data_provider"
        private const val KEY_TRADING_SYMBOL = "trading_symbol"
        private const val KEY_POLLING_INTERVAL = "polling_interval"
        private const val KEY_AUTO_TRADE = "auto_trade_enabled"
        private const val KEY_AUTO_TRADE_GATE = "auto_trade_gate"
        private const val KEY_TRADE_FEEDBACK = "trade_feedback_enabled"
        private const val KEY_AUTO_PROMOTE = "auto_promote_model"
        private const val KEY_VERIFY_BEFORE_LOAD = "verify_model_before_load"
    }
}
