package com.ainucleus.studio.data.trading

import android.content.Context
import android.net.Uri
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import kotlin.math.abs
import kotlin.math.roundToLong

/**
 * قارئ شموع CSV متسامح مع تنسيقات التصدير الشائعة (TradingView، MetaTrader، Twelve Data):
 *  - فواصل: `,` أو `;` أو Tab، مع دعم الحقول بين علامتي اقتباس.
 *  - ترويسة أسماء أعمدة أو ملف بلا ترويسة (الترتيب: time,open,high,low,close[,volume]).
 *  - أعمدة تاريخ ووقت منفصلة (مثل `<DATE>;<TIME>;...`) أو عمود وقت واحد.
 *  - تواريخ: `yyyy.MM.dd HH:mm[:ss]`, `yyyy-MM-dd HH:mm[:ss]`, ISO-8601، أرقام Unix (ثوان/مللي).
 *  - يتحقق من صحة OHLC ويتجاهل الصفوف التالفة، ثم يزيل التكرار ويرتب زمنيًا تصاعديًا.
 *
 * المنطق النقي في [parseLines] قابل للاختبار دون Android؛ [read]/[readCandles] يغلفان قراءة Uri فقط.
 */
class CsvReader {

    data class ParseResult(
        val candles: List<Candle>,
        val skippedRows: Int = 0,
        val error: String? = null
    )

    fun readCandles(uri: Uri, context: Context): List<Candle> {
        val result = read(uri, context)
        result.error?.let { throw IllegalArgumentException(it) }
        return result.candles
    }

    fun read(uri: Uri, context: Context): ParseResult {
        val stream = try {
            context.contentResolver.openInputStream(uri)
        } catch (e: Exception) {
            return ParseResult(emptyList(), 0, "تعذّر فتح الملف: ${e.message ?: e.javaClass.simpleName}")
        } ?: return ParseResult(emptyList(), 0, "تعذّر فتح الملف")
        return try {
            stream.bufferedReader(Charsets.UTF_8).useLines { lines -> parseLines(lines) }
        } catch (e: Exception) {
            ParseResult(emptyList(), 0, "تعذّر قراءة الملف: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    /** يحلّل أسطر CSV إلى شموع مرتبة زمنيًا. */
    fun parseLines(lines: Sequence<String>): ParseResult {
        val rows = lines
            .map { it.trimStart('\uFEFF').trim() }
            .filter { it.isNotBlank() }
            .iterator()
        if (!rows.hasNext()) return ParseResult(emptyList(), 0, "الملف فارغ")

        val firstLine = rows.next()
        val sep = detectSeparator(firstLine)
        val firstFields = splitLine(firstLine, sep)
        val hasHeader = firstFields.any { normalizeHeader(it) in ALL_HEADER_NAMES }

        val columns: Columns
        if (hasHeader) {
            columns = resolveColumns(firstFields)
                ?: return ParseResult(
                    emptyList(), 0,
                    "تعذّر التعرّف على أعمدة CSV. المطلوب: Date/Time و Open و High و Low و Close (و Volume اختياري)."
                )
        } else {
            if (firstFields.size < 5) {
                return ParseResult(emptyList(), 0, "الصف الأول لا يحتوي على 5 أعمدة على الأقل (Time,Open,High,Low,Close).")
            }
            columns = Columns(timeIndex = 0, clockIndex = -1, openIndex = 1, highIndex = 2, lowIndex = 3, closeIndex = 4, volumeIndex = 5)
        }

        var skipped = 0
        val parsed = ArrayList<Candle>()
        var firstData: String? = if (hasHeader) null else firstLine
        while (true) {
            val line = firstData ?: if (rows.hasNext()) rows.next() else break
            firstData = null
            val candle = parseRow(line, sep, columns)
            if (candle == null) skipped++ else parsed.add(candle)
        }

        if (parsed.isEmpty()) {
            return ParseResult(emptyList(), skipped, "لم يُعثر على صفوف شموع صالحة في الملف (تحقّق من التاريخ والأسعار).")
        }

        // آخر صف يفوز عند تكرار الطابع الزمني، ثم ترتيب تصاعدي لضمان تسلسل زمني سليم.
        val byTime = LinkedHashMap<Long, Candle>()
        for (c in parsed) byTime[c.time] = c
        return ParseResult(byTime.values.sortedBy { it.time }, skipped, null)
    }

    private data class Columns(
        val timeIndex: Int,
        val clockIndex: Int,
        val openIndex: Int,
        val highIndex: Int,
        val lowIndex: Int,
        val closeIndex: Int,
        val volumeIndex: Int
    )

    private fun parseRow(line: String, sep: Char, cols: Columns): Candle? {
        return try {
            val parts = splitLine(line, sep)
            val minCols = listOf(cols.timeIndex, cols.openIndex, cols.highIndex, cols.lowIndex, cols.closeIndex).maxOf { it } + 1
            if (parts.size < minCols) return null

            var timeText = parts[cols.timeIndex].trim()
            if (cols.clockIndex >= 0) {
                val clock = parts.getOrNull(cols.clockIndex)?.trim().orEmpty()
                if (clock.isNotEmpty() && !timeText.contains(':')) timeText = "$timeText $clock"
            }
            val time = parseTimestamp(timeText) ?: return null
            val open = parsePrice(parts[cols.openIndex]) ?: return null
            val high = parsePrice(parts[cols.highIndex]) ?: return null
            val low = parsePrice(parts[cols.lowIndex]) ?: return null
            val close = parsePrice(parts[cols.closeIndex]) ?: return null
            val volume = if (cols.volumeIndex in parts.indices) (parsePrice(parts[cols.volumeIndex]) ?: 0f).coerceAtLeast(0f) else 0f

            if (open <= 0f || high <= 0f || low <= 0f || close <= 0f) return null
            if (high < low) return null
            if (high < maxOf(open, close) || low > minOf(open, close)) return null

            Candle(time, open, high, low, close, volume)
        } catch (_: Exception) {
            null
        }
    }

    private fun detectSeparator(line: String): Char {
        val candidates = charArrayOf(';', ',', '\t')
        var best = ','
        var bestCount = -1
        for (c in candidates) {
            val n = countOutsideQuotes(line, c)
            if (n > bestCount) { bestCount = n; best = c }
        }
        return if (bestCount > 0) best else ','
    }

    private fun countOutsideQuotes(line: String, needle: Char): Int {
        var count = 0
        var inQuotes = false
        for (ch in line) {
            when {
                ch == '"' -> inQuotes = !inQuotes
                ch == needle && !inQuotes -> count++
            }
        }
        return count
    }

    private fun splitLine(line: String, sep: Char): List<String> {
        if (line.indexOf('"') < 0) return line.split(sep).map { it.trim() }
        val out = ArrayList<String>()
        val sb = StringBuilder()
        var inQuotes = false
        for (ch in line) {
            when {
                ch == '"' -> inQuotes = !inQuotes
                ch == sep && !inQuotes -> { out.add(sb.toString().trim()); sb.clear() }
                else -> sb.append(ch)
            }
        }
        out.add(sb.toString().trim())
        return out
    }

    private fun resolveColumns(fields: List<String>): Columns? {
        val names = fields.map { normalizeHeader(it) }
        fun indexOfAny(aliases: Set<String>): Int = names.indexOfFirst { it in aliases }

        val dtIdx = indexOfAny(HEADER_DATETIME)
        val dateIdx = indexOfAny(HEADER_DATE)
        val clockIdx = indexOfAny(HEADER_CLOCK)

        val timeIndex: Int
        var combineClock = -1
        when {
            dtIdx >= 0 -> timeIndex = dtIdx
            dateIdx >= 0 && clockIdx >= 0 && clockIdx != dateIdx -> { timeIndex = dateIdx; combineClock = clockIdx }
            dateIdx >= 0 -> timeIndex = dateIdx
            clockIdx >= 0 -> timeIndex = clockIdx
            else -> timeIndex = 0 // عمود أول افتراضي إن كانت أسماء الترويسة غير معروفة جزئيًا
        }

        val openIdx = indexOfAny(HEADER_OPEN)
        val highIdx = indexOfAny(HEADER_HIGH)
        val lowIdx = indexOfAny(HEADER_LOW)
        val closeIdx = indexOfAny(HEADER_CLOSE)
        if (openIdx < 0 || highIdx < 0 || lowIdx < 0 || closeIdx < 0) return null
        val volIdx = indexOfAny(HEADER_VOLUME)
        return Columns(timeIndex, combineClock, openIdx, highIdx, lowIdx, closeIdx, volIdx)
    }

    private fun normalizeHeader(raw: String): String =
        raw.trimStart('\uFEFF').trim().removeSurrounding("\"").trim()
            .lowercase().replace(Regex("\\s+"), " ")

    private fun parsePrice(raw: String): Float? {
        var s = raw.trim().removeSurrounding("\"").trim()
            .replace("\u00A0", "").replace(" ", "")
        if (s.isEmpty()) return null
        if (s.contains(',') && s.contains('.')) s = s.replace(",", "")
        else if (s.contains(',') && !s.contains('.')) s = s.replace(',', '.')
        return s.toFloatOrNull()?.takeIf { it.isFinite() }
    }

    private fun parseTimestamp(raw: String): Long? {
        val s = raw.trim().trim('"').trim()
        if (s.isEmpty()) return null

        s.toDoubleOrNull()?.let { numeric ->
            if (!numeric.isFinite()) return null
            val abs = abs(numeric)
            return when {
                abs >= 1e14 -> (numeric / 1000.0).roundToLong() // ميكروثانية
                abs >= 1e11 -> numeric.roundToLong()            // مللي ثانية
                else -> (numeric * 1000.0).roundToLong()        // ثوان
            }
        }

        // ISO-8601 مع منطقة زمنية (Z أو +03:00)
        runCatching { Instant.parse(s) }.getOrNull()?.let { return it.toEpochMilli() }
        runCatching { OffsetDateTime.parse(s).toInstant().toEpochMilli() }.getOrNull()?.let { return it }

        for (fmt in DATE_TIME_FORMATTERS) {
            runCatching { LocalDateTime.parse(s, fmt).toInstant(ZoneOffset.UTC).toEpochMilli() }.getOrNull()?.let { return it }
        }
        for (fmt in DATE_FORMATTERS) {
            runCatching { LocalDate.parse(s, fmt).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli() }.getOrNull()?.let { return it }
        }
        return null
    }

    companion object {
        private val HEADER_DATETIME = setOf(
            "datetime", "timestamp", "date time", "date_time", "gmt time", "local time",
            "open time", "time (utc)", "date (utc)", "utc time"
        )
        private val HEADER_DATE = setOf("date", "<date>", "day")
        private val HEADER_CLOCK = setOf("time", "<time>", "clock")
        private val HEADER_OPEN = setOf("open", "o", "open price", "<open>")
        private val HEADER_HIGH = setOf("high", "h", "high price", "<high>")
        private val HEADER_LOW = setOf("low", "l", "low price", "<low>")
        private val HEADER_CLOSE = setOf("close", "c", "close price", "<close>", "price")
        private val HEADER_VOLUME = setOf("volume", "vol", "v", "<volume>", "<vol>", "tickvol", "tick volume", "<tickvol>", "<tick volume>")

        private val ALL_HEADER_NAMES: Set<String> =
            HEADER_DATETIME + HEADER_DATE + HEADER_CLOCK + HEADER_OPEN + HEADER_HIGH + HEADER_LOW + HEADER_CLOSE + HEADER_VOLUME

        private val DATE_TIME_FORMATTERS: List<DateTimeFormatter> = listOf(
            "yyyy.MM.dd HH:mm:ss", "yyyy.MM.dd HH:mm",
            "yyyy-MM-dd HH:mm:ss", "yyyy-MM-dd HH:mm",
            "yyyy/MM/dd HH:mm:ss", "yyyy/MM/dd HH:mm",
            "dd.MM.yyyy HH:mm:ss", "dd.MM.yyyy HH:mm",
            "dd/MM/yyyy HH:mm:ss", "dd/MM/yyyy HH:mm",
            "MM/dd/yyyy HH:mm:ss", "MM/dd/yyyy HH:mm",
            "yyyy-MM-dd'T'HH:mm:ss", "yyyy-MM-dd'T'HH:mm",
            "yyyyMMdd HHmmss", "yyyyMMdd HH:mm:ss"
        ).map { DateTimeFormatter.ofPattern(it) }

        private val DATE_FORMATTERS: List<DateTimeFormatter> = listOf(
            "yyyy.MM.dd", "yyyy-MM-dd", "yyyy/MM/dd", "dd.MM.yyyy"
        ).map { DateTimeFormatter.ofPattern(it) }
    }
}
