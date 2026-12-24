package com.ainucleus.studio.data.trading

import android.util.Log
import com.google.gson.Gson
import com.google.gson.JsonObject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.TimeUnit

/**
 * عميل Twelve Data API لجلب أسعار XAU/USD (الذهب مقابل الدولار).
 *
 * - المخطط المجاني: 8 طلبات/دقيقة = طلب كل 7.5 ثانية.
 * - نطلب كل 2.5 دقيقة (150 ثانية) لكل فريم — آمن جداً ضمن الحد.
 * - 4 فريمات: 5min, 15min, 1h, 4h.
 * - endpoint: https://api.twelvedata.com/time_series
 *
 * لا يُضمّن مفتاح API في الكود — يُقرأ من SettingsRepository.
 */
class TwelveDataClient(
    private val apiKeyProvider: () -> String
) {
    private val client = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()
    private val gson = Gson()
    private val baseUrl = "https://api.twelvedata.com/time_series"

    // الفريمات المدعومة مع映射 إلى intervals في Twelve Data
    val supportedTimeframes = listOf(Timeframe.M5, Timeframe.M15, Timeframe.H1, Timeframe.H4)

    private val _candlesByTimeframe = MutableStateFlow<Map<Timeframe, List<Candle>>>(emptyMap())
    val candlesByTimeframe: StateFlow<Map<Timeframe, List<Candle>>> = _candlesByTimeframe.asStateFlow()

    private val _lastUpdate = MutableStateFlow(0L)
    val lastUpdate: StateFlow<Long> = _lastUpdate.asStateFlow()

    private val _status = MutableStateFlow<String>("غير متصل")
    val status: StateFlow<String> = _status.asStateFlow()

    @Volatile private var polling = false
    private var pollJob: Job? = null

    /**
     * يجلب شموع لفريم واحد من Twelve Data.
     */
    suspend fun fetchCandles(
        symbol: String = "XAU/USD",
        timeframe: Timeframe,
        outputsize: Int = 50
    ): Result<List<Candle>> = withContext(Dispatchers.IO) {
        val key = apiKeyProvider()
        if (key.isBlank()) {
            _status.value = "مفتاح API مفقود"
            return@withContext Result.failure(IllegalStateException("مفتاح Twelve Data API غير مُعد. ضعه في الإعدادات."))
        }

        val interval = when (timeframe) {
            Timeframe.M5 -> "5min"
            Timeframe.M15 -> "15min"
            Timeframe.H1 -> "1h"
            Timeframe.H4 -> "4h"
        }

        val url = "$baseUrl?symbol=${symbol.replace("/", "%2F")}&interval=$interval&outputsize=$outputsize&apikey=$key&format=JSON"
        Log.i(TAG, "Fetching $symbol $interval from Twelve Data")

        try {
            val req = Request.Builder().url(url).header("Accept", "application/json").build()
            client.newCall(req).execute().use { resp ->
                val body = resp.body?.string() ?: ""
                if (!resp.isSuccessful) {
                    val msg = "فشل الطلب: HTTP ${resp.code}"
                    _status.value = msg
                    return@withContext Result.failure(Exception(msg))
                }

                val json = gson.fromJson(body, JsonObject::class.java)

                // التحقق من رسائل الخطأ من Twelve Data
                if (json.has("status") && json.get("status").asString == "error") {
                    val msg = json.get("message")?.asString ?: "خطأ من Twelve Data"
                    _status.value = "خطأ: $msg"
                    return@withContext Result.failure(Exception(msg))
                }

                val values = json.getAsJsonArray("values") ?: run {
                    _status.value = "لا توجد بيانات"
                    return@withContext Result.failure(Exception("لا توجد قيم في الاستجابة"))
                }

                val candles = mutableListOf<Candle>()
                // Twelve Data يرجع البيانات بترتيب تنازلي (الأحدث أولاً) — نعكسها
                for (i in (values.size() - 1) downTo 0) {
                    val v = values[i].asJsonObject
                    try {
                        val datetime = v.get("datetime")?.asString ?: continue
                        val time = parseDateTime(datetime)
                        val open = v.get("open")?.asString?.toFloatOrNull() ?: continue
                        val high = v.get("high")?.asString?.toFloatOrNull() ?: continue
                        val low = v.get("low")?.asString?.toFloatOrNull() ?: continue
                        val close = v.get("close")?.asString?.toFloatOrNull() ?: continue
                        val volume = v.get("volume")?.asString?.toFloatOrNull() ?: 0f
                        candles.add(Candle(time, open, high, low, close, volume))
                    } catch (_: Exception) {}
                }

                Log.i(TAG, "Fetched ${candles.size} candles for $interval")
                Result.success(candles)
            }
        } catch (e: Exception) {
            Log.e(TAG, "fetch failed", e)
            _status.value = "خطأ شبكة: ${e.message}"
            Result.failure(e)
        }
    }

    /**
     * يجلب كل الفريمات الأربعة دفعة واحدة.
     */
    suspend fun fetchAllTimeframes(symbol: String = "XAU/USD"): Result<Map<Timeframe, List<Candle>>> = withContext(Dispatchers.IO) {
        val result = mutableMapOf<Timeframe, List<Candle>>()
        for (tf in supportedTimeframes) {
            val r = fetchCandles(symbol, tf)
            if (r.isSuccess) {
                result[tf] = r.getOrThrow()
            } else {
                _status.value = "فشل جلب ${tf.label}: ${r.exceptionOrNull()?.message}"
                return@withContext Result.failure(r.exceptionOrNull() ?: Exception("فشل غير معروف"))
            }
            // تأخير قصير بين الطلبات لتجنب Rate Limit
            delay(500)
        }
        _candlesByTimeframe.value = result
        _lastUpdate.value = System.currentTimeMillis()
        _status.value = "متصل — ${result.size} فريمات"
        Result.success(result)
    }

    /**
     * يبدأ جلب دوري كل 2.5 دقيقة (150 ثانية) لكل الفريمات.
     * هذا آمن ضمن المخطط المجاني (8 طلبات/دقيقة).
     */
    fun startPolling(scope: CoroutineScope, symbol: String = "XAU/USD", intervalSeconds: Long = 150) {
        stopPolling()
        polling = true
        pollJob = scope.launch {
            _status.value = "جارٍ الجلب الأول…"
            while (polling) {
                fetchAllTimeframes(symbol)
                if (!polling) break
                delay(intervalSeconds * 1000)
            }
        }
    }

    fun stopPolling() {
        polling = false
        pollJob?.cancel()
        pollJob = null
        _status.value = "متوقف"
    }

    fun isPolling(): Boolean = polling

    /**
     * يحلل تنسيق التاريخ من Twelve Data: "2025-01-02 01:00:00"
     */
    private fun parseDateTime(s: String): Long {
        return try {
            val sdf = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
            sdf.timeZone = TimeZone.getTimeZone("UTC")
            sdf.parse(s)?.time ?: System.currentTimeMillis()
        } catch (_: Exception) {
            try {
                val sdf = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US)
                sdf.timeZone = TimeZone.getTimeZone("UTC")
                sdf.parse(s)?.time ?: System.currentTimeMillis()
            } catch (_: Exception) {
                System.currentTimeMillis()
            }
        }
    }

    companion object { private const val TAG = "TwelveDataClient" }
}
