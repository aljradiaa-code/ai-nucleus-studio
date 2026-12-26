package com.ainucleus.studio.data.knowledge

import android.content.Context
import android.net.Uri
import android.util.Log
import java.text.Normalizer

class TextExtractor(private val context: Context) {
    data class Page(val text: String, val pageNumber: Int, val heading: String? = null)
    data class ExtractionResult(
        val pages: List<Page>,
        val title: String?,
        val author: String?,
        val fileType: String,
        val warning: String? = null
    )

    fun extract(uri: Uri, fileName: String, fileType: String): ExtractionResult {
        return try {
            val res = when (fileType.lowercase()) {
                "pdf" -> extractPdf(uri, fileName)
                "txt" -> {
                    val pages = splitByLines(readRaw(uri))
                    ExtractionResult(pages, fileName, null, "txt", emptyWarning(pages))
                }
                "md" -> extractMarkdown(uri, fileName)
                "json" -> extractJson(uri, fileName)
                "docx" -> extractDocx(uri, fileName)
                "csv" -> {
                    val raw = readRaw(uri)
                    val pages = raw.split(Regex("\\n\\s*\\n")).mapIndexed { i, s -> Page(s.trim(), i + 1) }.filter { it.text.isNotBlank() }
                    ExtractionResult(pages, fileName, null, "csv", emptyWarning(pages))
                }
                else -> {
                    val raw = readRaw(uri)
                    val pages = splitByLines(raw)
                    ExtractionResult(pages, fileName, null, fileType, emptyWarning(pages))
                }
            }
            if (res.pages.isNotEmpty()) res.copy(pages = res.pages.map { it.copy(text = sanitizeExtractedText(it.text)) }.filter { it.text.isNotBlank() })
            else res
        } catch (e: Exception) {
            Log.e(TAG, "extract failed", e)
            ExtractionResult(emptyList(), fileName, null, fileType, "تعذّر الاستخراج: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    private fun extractPdf(uri: Uri, name: String): ExtractionResult {
        val pages = mutableListOf<Page>()
        var warning: String? = null
        try {
            com.tom_roush.pdfbox.android.PDFBoxResourceLoader.init(context)
            context.contentResolver.openInputStream(uri)?.use { ins ->
                val doc = com.tom_roush.pdfbox.pdmodel.PDDocument.load(ins)
                doc.use { d ->
                    val stripper = com.tom_roush.pdfbox.text.PDFTextStripper()
                    // ترتيب حسب الموضع يصلح معظم اضطراب اتجاه النص العربي في PDF
                    stripper.sortByPosition = true
                    stripper.lineSeparator = "\n"
                    for (i in 1..d.numberOfPages) {
                        val raw = try {
                            stripper.startPage = i
                            stripper.endPage = i
                            stripper.getText(d)
                        } catch (e: Exception) {
                            Log.w(TAG, "pdf page $i text extraction failed: ${e.message}")
                            ""
                        }
                        val t = sanitizeExtractedText(raw)
                        if (t.isNotEmpty()) pages.add(Page(t, i))
                    }
                }
            } ?: run { warning = "تعذّر فتح ملف PDF" }
        } catch (e: Exception) {
            Log.e(TAG, "pdf extract failed", e)
            warning = "فشل استخراج PDF: ${e.message ?: e.javaClass.simpleName}"
        }
        if (pages.isEmpty()) {
            if (warning == null) warning = "لم يُستخرج أي نص من PDF — قد يكون صوراً ممسوحة تحتاج OCR عربياً"
        } else {
            val total = pages.sumOf { it.text.length }
            if (total < pages.size * 40) {
                warning = "النص المستخرج من PDF قليل جداً ($total حرفاً في ${pages.size} صفحة) — قد يكون الملف صوراً أو بخطوط غير قابلة للاستخراج"
            }
            val arabicPresentation = pages.sumOf { p -> p.text.count { it in '\uFB50'..'\uFEFF' } }
            if (arabicPresentation > 0) {
                warning = "PDF يحتوي أشكال حروف عربية غير قياسية وقد لا يُستخرج نصه بترتيب صحيح — راجع المقاطع بعد الاستيراد"
            }
        }
        return ExtractionResult(pages, name, null, "pdf", warning)
    }

    private fun extractMarkdown(uri: Uri, name: String): ExtractionResult {
        val raw = readRaw(uri)
        val pages = mutableListOf<Page>()
        val cur = StringBuilder()
        var h: String? = null
        var p = 1
        for (line in raw.lines()) {
            if (line.startsWith("#")) {
                if (cur.isNotBlank()) { pages.add(Page(cur.toString().trim(), p++, h)); cur.clear() }
                h = line.replace(Regex("^#+\\s*"), "")
                cur.append(line).append('\n')
            } else cur.append(line).append('\n')
        }
        if (cur.isNotBlank()) pages.add(Page(cur.toString().trim(), p, h))
        return ExtractionResult(pages, name, null, "md", emptyWarning(pages))
    }

    private fun extractJson(uri: Uri, name: String): ExtractionResult {
        val raw = readRaw(uri)
        try {
            val arr = org.json.JSONArray(raw)
            val text = (0 until arr.length()).joinToString("\n\n") { arr[it].toString() }
            return ExtractionResult(listOf(Page(text, 1, "JSON")), name, null, "json")
        } catch (_: Exception) {
            try {
                val obj = org.json.JSONObject(raw)
                val sb = StringBuilder()
                for (k in obj.keys()) sb.append(k).append(": ").append(obj[k]).append("\n\n")
                return ExtractionResult(listOf(Page(sb.toString().trim(), 1, "JSON")), name, null, "json")
            } catch (_: Exception) {
                return ExtractionResult(listOf(Page(raw, 1)), name, null, "json")
            }
        }
    }

    private fun extractDocx(uri: Uri, name: String): ExtractionResult {
        val tmp = java.io.File(context.cacheDir, "tmp.docx")
        context.contentResolver.openInputStream(uri)?.use { it.copyTo(tmp.outputStream()) }
        val pages = mutableListOf<Page>()
        var warning: String? = null
        try {
            org.apache.poi.xwpf.usermodel.XWPFDocument(tmp.inputStream()).use { doc ->
                var pc = StringBuilder()
                var h: String? = null
                for (para in doc.paragraphs) {
                    val t = para.text.trim()
                    if (t.isEmpty()) continue
                    val st = para.style ?: "Normal"
                    if (st.contains("Heading") || st.contains("Title")) {
                        if (pc.isNotBlank()) { pages.add(Page(pc.toString().trim(), pages.size + 1, h)); pc = StringBuilder() }
                        h = t
                    }
                    pc.append(t).append('\n')
                    if (pc.length > 2000) { pages.add(Page(pc.toString().trim(), pages.size + 1, h)); pc = StringBuilder() }
                }
                if (pc.isNotBlank()) pages.add(Page(pc.toString().trim(), pages.size + 1, h))
            }
        } catch (e: Exception) {
            Log.e(TAG, "docx extract failed", e)
            pages.clear()
            warning = "فشل استخراج DOCX: ${e.message ?: e.javaClass.simpleName}"
        } finally {
            tmp.delete()
        }
        if (pages.isEmpty() && warning == null) warning = "لم يُستخرج أي نص من مستند DOCX"
        return ExtractionResult(pages, name, null, "docx", warning)
    }

    private fun readRaw(uri: Uri): String =
        context.contentResolver.openInputStream(uri)?.use { it.bufferedReader().readText() } ?: ""

    private fun splitByLines(text: String, maxChars: Int = 2000): List<Page> {
        val pages = mutableListOf<Page>()
        val sb = StringBuilder()
        var p = 1
        var h: String? = null
        for (line in text.lines()) {
            if (line.length < 80 && line.trim().isNotEmpty() && line == line.uppercase()) h = line.trim()
            sb.append(line).append('\n')
            if (sb.length >= maxChars) { pages.add(Page(sb.toString().trim(), p++, h)); sb.clear(); h = null }
        }
        if (sb.isNotBlank()) pages.add(Page(sb.toString().trim(), p, h))
        return pages
    }

    private fun emptyWarning(pages: List<Page>): String? =
        if (pages.isEmpty() || pages.all { it.text.isBlank() }) "الملف لا يحتوي نصاً قابلاً للاستخراج" else null

    companion object {
        private const val TAG = "TextExtractor"

        /**
         * تنظيف نص مستخرج: توحيد Unicode (NFKC) يحوّل أشكال الحروف العربية التصويرية
         * (ﻣﺮﺣﺒﺎ) إلى حروف قياسية (مرحبا)، وإزالة محارف الاتجاه غير المرئية وتطبيع المسافات.
         * دالة نقية قابلة للاختبار دون Android.
         */
        fun sanitizeExtractedText(raw: String): String {
            if (raw.isBlank()) return ""
            val nfkc = Normalizer.normalize(raw, Normalizer.Form.NFKC)
            return nfkc
                .replace("\r\n", "\n").replace('\r', '\n')
                .replace(Regex("[\\u200B\\u200E\\u200F\\u202A-\\u202E\\u2066-\\u2069\\uFEFF]"), "")
                .replace('\u00A0', ' ')
                .replace(Regex("[ \\t]+"), " ")
                .replace(Regex(" ?\\n ?"), "\n")
                .replace(Regex("\\n{3,}"), "\n\n")
                .trim()
        }
    }
}
