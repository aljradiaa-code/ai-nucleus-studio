package com.ainucleus.studio

import com.ainucleus.studio.data.trading.CsvReader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneOffset

class CsvReaderTest {

    private fun parse(vararg lines: String) = CsvReader().parseLines(lines.asSequence())

    @Test
    fun parsesMt5StyleHeaderWithSeparateDateAndTime() {
        val res = parse(
            "<DATE>;<TIME>;<OPEN>;<HIGH>;<LOW>;<CLOSE>;<TICKVOL>",
            "2024.01.02;10:00:00;100.5;101.0;99.5;100.8;123",
            "2024.01.02;10:05:00;100.8;101.2;100.1;101.1;456"
        )
        assertNull(res.error)
        assertEquals(2, res.candles.size)
        val expectedTime = LocalDateTime.of(2024, 1, 2, 10, 0).toInstant(ZoneOffset.UTC).toEpochMilli()
        assertEquals(expectedTime, res.candles[0].time)
        assertEquals(100.5f, res.candles[0].open, 0.001f)
        assertEquals(101.0f, res.candles[0].high, 0.001f)
        assertEquals(99.5f, res.candles[0].low, 0.001f)
        assertEquals(100.8f, res.candles[0].close, 0.001f)
        assertEquals(123f, res.candles[0].volume, 0.001f)
        assertEquals(456f, res.candles[1].volume, 0.001f)
    }

    @Test
    fun parsesIsoTradingViewCsvAndSkipsInvalidRows() {
        val res = parse(
            "time,open,high,low,close,Volume",
            "2024-01-02T10:05:00Z,101,102,100,101.5,20",
            "2024-01-02T10:00:00Z,100,101,99,100.5,10",
            "2024-01-02T10:01:00Z,100,98,99,100,10",   // high < low
            "bad-date,100,101,99,100,10",              // تاريخ غير صالح
            "2024-01-02T10:10:00Z,100,101,99,100.5,10"
        )
        assertNull(res.error)
        assertEquals(3, res.candles.size)
        assertEquals(2, res.skippedRows)
        // مرتبة تصاعديًا رغم ورودها بترتيب مختلف
        assertTrue(res.candles[0].time < res.candles[1].time)
        assertTrue(res.candles[1].time < res.candles[2].time)
        assertEquals(100.5f, res.candles[0].close, 0.001f)
        assertEquals(101.5f, res.candles[1].close, 0.001f)
    }

    @Test
    fun parsesHeaderlessFiveColumnCsvWithUnixSeconds() {
        val res = parse(
            "1700000000,10,12,9,11,5",
            "1700000060,11,13,10,12,6"
        )
        assertNull(res.error)
        assertEquals(2, res.candles.size)
        assertEquals(1700000000000L, res.candles[0].time)
        assertEquals(1700000060000L, res.candles[1].time)
        assertEquals(10f, res.candles[0].open, 0.001f)
        assertEquals(12f, res.candles[0].high, 0.001f)
        assertEquals(9f, res.candles[0].low, 0.001f)
        assertEquals(11f, res.candles[0].close, 0.001f)
        assertEquals(5f, res.candles[0].volume, 0.001f)
    }

    @Test
    fun handlesSemicolonDecimalCommasAndQuotedFields() {
        val res = parse(
            "Date;Open;High;Low;Close;Volume",
            "\"2024-01-02 10:00\";\"100,5\";\"101,5\";\"99,5\";\"101,0\";\"1 234,5\"",
            "2024-01-02 10:05;101,0;102,0;100,0;101,25;200"
        )
        assertNull(res.error)
        assertEquals(2, res.candles.size)
        assertEquals(100.5f, res.candles[0].open, 0.001f)
        assertEquals(101.5f, res.candles[0].high, 0.001f)
        assertEquals(101.0f, res.candles[0].close, 0.001f)
        assertEquals(1234.5f, res.candles[0].volume, 0.01f)
        assertEquals(101.25f, res.candles[1].close, 0.001f)
    }

    @Test
    fun duplicateTimestampsKeepLastRowAndTimezoneOffsetsAreRespected() {
        val res = parse(
            "time,open,high,low,close",
            "2024-01-02T10:00:00Z,100,101,99,100.5",
            "2024-01-02T13:00:00+03:00,100,101,99,100.9", // نفس الطابع الزمني
            "2024-01-02T10:00:00Z,100,102,98,101.7"       // الأخير يفوز
        )
        assertNull(res.error)
        assertEquals(1, res.candles.size)
        assertEquals(101.7f, res.candles[0].close, 0.001f)
        assertEquals(102f, res.candles[0].high, 0.001f)
    }

    @Test
    fun rejectsInvalidOhlcAndNonPositivePrices() {
        val res = parse(
            "Date,Open,High,Low,Close",
            "2024-01-02,100,101,99,100",       // صالح
            "2024-01-03,100,101.5,99,102",     // close > high
            "2024-01-04,-5,10,9,9",            // سعر سالب
            "2024-01-05,100,99,98,99",         // open > high
            "2024-01-06,100,101,100.5,99"      // low > close
        )
        assertNull(res.error)
        assertEquals(1, res.candles.size)
        assertEquals(4, res.skippedRows)
    }

    @Test
    fun emptyOrHeaderOnlyFileReturnsArabicError() {
        val empty = parse()
        assertNotNull(empty.error)
        assertTrue(empty.candles.isEmpty())
        assertTrue(empty.error!!.contains("فارغ"))

        val headerOnly = parse("Date,Open,High,Low,Close")
        assertNotNull(headerOnly.error)
        assertTrue(headerOnly.candles.isEmpty())
    }

    @Test
    fun unknownHeaderWithoutRequiredColumnsReturnsError() {
        val res = parse(
            "foo,bar,baz",
            "1,2,3"
        )
        assertNotNull(res.error)
        assertTrue(res.candles.isEmpty())
    }
}
