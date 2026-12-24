package com.ainucleus.studio.data.trading

import android.util.Log
import com.google.gson.Gson
import com.google.gson.JsonObject
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.util.concurrent.TimeUnit

class BinanceWebSocket {
    private val client = OkHttpClient.Builder()
        .pingInterval(20, TimeUnit.SECONDS)
        .build()
    private val gson = Gson()
    private val sockets = mutableMapOf<String, WebSocket>()

    fun connect(symbol: String, timeframe: Timeframe, onCandle: (Candle) -> Unit, onError: (String) -> Unit) {
        val stream = symbol.lowercase() + "@kline_" + timeframe.binanceInterval
        val url = "wss://stream.binance.com:9443/ws/$stream"
        val req = Request.Builder().url(url).build()
        // إغلاق أي اتصال سابق لنفس الفريم فقط — للحفاظ على الفريمات الأربعة معًا
        try { sockets[stream]?.close(1000, "reconnect") } catch (_: Exception) {}
        sockets[stream] = client.newWebSocket(req, object : WebSocketListener() {
            override fun onMessage(webSocket: WebSocket, text: String) {
                try {
                    val obj = gson.fromJson(text, JsonObject::class.java)
                    val k = obj.getAsJsonObject("k") ?: return
                    val time = k.get("t")?.asLong ?: return
                    val open = k.get("o")?.asString?.toFloatOrNull() ?: return
                    val high = k.get("h")?.asString?.toFloatOrNull() ?: return
                    val low = k.get("l")?.asString?.toFloatOrNull() ?: return
                    val close = k.get("c")?.asString?.toFloatOrNull() ?: return
                    val volume = k.get("v")?.asString?.toFloatOrNull() ?: 0f
                    onCandle(Candle(time, open, high, low, close, volume))
                } catch (e: Exception) {
                    Log.e(TAG, "parse failed", e)
                }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                onError(t.message ?: "WebSocket error")
            }
        })
    }

    fun disconnect() {
        for (ws in sockets.values) {
            try { ws.close(1000, "disconnect") } catch (_: Exception) {}
        }
        sockets.clear()
    }

    companion object { private const val TAG = "BinanceWebSocket" }
}
