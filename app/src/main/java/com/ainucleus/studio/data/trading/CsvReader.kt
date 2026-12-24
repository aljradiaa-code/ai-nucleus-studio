package com.ainucleus.studio.data.trading

import android.content.Context
import android.net.Uri
import java.io.BufferedReader
import java.io.InputStreamReader
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

class CsvReader {
    /**
     * يقرأ شموع من ملف CSV. يدعم الفاصلين , و ;.
     * يدعم تنسيق التاريخ: yyyy.MM.dd HH:mm
     */
    fun readCandles(uri: Uri, context: Context): List<Candle> {
        val candles = mutableListOf<Candle>()
        val sdf = SimpleDateFormat("yyyy.MM.dd HH:mm", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
        val sdfAlt = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
        context.contentResolver.openInputStream(uri)?.use { input ->
            BufferedReader(InputStreamReader(input)).useLines { lines ->
                val it = lines.iterator()
                if (!it.hasNext()) return emptyList()
                val header = it.next()
                val sep = if (header.contains(';')) ';' else ','
                val cols = header.split(sep).map { c -> c.trim().lowercase() }
                val idxTime = cols.indexOfFirst { c -> c in listOf("time", "date", "datetime", "timestamp") }
                val idxOpen = cols.indexOfFirst { c -> c == "open" }.let { if (it < 0) cols.indexOf("o") else it }
                val idxHigh = cols.indexOfFirst { c -> c == "high" }.let { if (it < 0) cols.indexOf("h") else it }
                val idxLow = cols.indexOfFirst { c -> c == "low" }.let { if (it < 0) cols.indexOf("l") else it }
                val idxClose = cols.indexOfFirst { c -> c == "close" }.let { if (it < 0) cols.indexOf("c") else it }
                val idxVol = cols.indexOfFirst { c -> c == "volume" }.let { if (it < 0) cols.indexOf("v") else it }

                while (it.hasNext()) {
                    val line = it.next()
                    if (line.isBlank()) continue
                    val parts = line.split(sep)
                    if (parts.size < 5) continue
                    try {
                        val timeStr = parts.getOrNull(idxTime)?.trim() ?: ""
                        val time = try {
                            sdf.parse(timeStr)?.time ?: sdfAlt.parse(timeStr)?.time ?: timeStr.toLongOrNull() ?: System.currentTimeMillis()
                        } catch (_: Exception) { System.currentTimeMillis() }
                        val open = parts[idxOpen].trim().toFloat()
                        val high = parts[idxHigh].trim().toFloat()
                        val low = parts[idxLow].trim().toFloat()
                        val close = parts[idxClose].trim().toFloat()
                        val vol = if (idxVol in parts.indices) parts[idxVol].trim().toFloatOrNull() ?: 0f else 0f
                        candles.add(Candle(time, open, high, low, close, vol))
                    } catch (_: Exception) {}
                }
            }
        }
        return candles
    }
}
