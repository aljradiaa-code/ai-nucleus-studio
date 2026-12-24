package com.ainucleus.studio.data.knowledge

import android.content.Context
import android.net.Uri
import android.util.Log
import com.ainucleus.studio.data.db.entity.DocumentEntity

class TextExtractor(private val context: Context) {
    data class Page(val text: String, val pageNumber: Int, val heading: String? = null)
    data class ExtractionResult(val pages: List<Page>, val title: String?, val author: String?, val fileType: String)

    fun extract(uri: Uri, fileName: String, fileType: String): ExtractionResult {
        return try { when (fileType.lowercase()) {
            "pdf" -> extractPdf(uri, fileName)
            "txt" -> { val raw = readRaw(uri); ExtractionResult(splitByLines(raw), fileName, null, "txt") }
            "md" -> extractMarkdown(uri, fileName)
            "json" -> extractJson(uri, fileName)
            "docx" -> extractDocx(uri, fileName)
            "csv" -> { val raw = readRaw(uri); ExtractionResult(raw.split("\n\n").mapIndexed { i, s -> Page(s.trim(), i + 1) }.filter { it.text.isNotBlank() }, fileName, null, "csv") }
            else -> { val raw = readRaw(uri); ExtractionResult(splitByLines(raw), fileName, null, fileType) }
        } } catch (e: Exception) { Log.e(TAG, "extract failed", e); ExtractionResult(listOf(Page("تعذّر الاستخراج: ${e.message}", 1)), fileName, null, fileType) }
    }
    private fun extractPdf(uri: Uri, name: String): ExtractionResult { val pages = mutableListOf<Page>(); try { com.tom_roush.pdfbox.android.PDFBoxResourceLoader.init(context); context.contentResolver.openInputStream(uri)?.use { ins -> val doc = com.tom_roush.pdfbox.pdmodel.PDDocument.load(ins); doc.use { d -> val s = com.tom_roush.pdfbox.text.PDFTextStripper(); for (i in 1..d.numberOfPages) { s.startPage = i; s.endPage = i; val t = s.getText(d).trim(); if (t.isNotEmpty()) pages.add(Page(t, i)) } } } } catch (e: Exception) { pages.add(Page(readRaw(uri), 1)) }; return ExtractionResult(pages, name, null, "pdf") }
    private fun extractMarkdown(uri: Uri, name: String): ExtractionResult { val raw = readRaw(uri); val pages = mutableListOf<Page>(); val cur = StringBuilder(); var h: String? = null; var p = 1; for (line in raw.lines()) { if (line.startsWith("#")) { if (cur.isNotBlank()) { pages.add(Page(cur.toString().trim(), p++, h)); cur.clear() }; h = line.replace(Regex("^#+\\s*"), ""); cur.append(line).append('\n') } else cur.append(line).append('\n') }; if (cur.isNotBlank()) pages.add(Page(cur.toString().trim(), p, h)); return ExtractionResult(pages, name, null, "md") }
    private fun extractJson(uri: Uri, name: String): ExtractionResult { val raw = readRaw(uri); try { val arr = org.json.JSONArray(raw); val text = (0 until arr.length()).joinToString("\n\n") { arr[it].toString() }; return ExtractionResult(listOf(Page(text, 1, "JSON")), name, null, "json") } catch (_: Exception) { try { val obj = org.json.JSONObject(raw); val sb = StringBuilder(); for (k in obj.keys()) sb.append(k).append(": ").append(obj[k]).append("\n\n"); return ExtractionResult(listOf(Page(sb.toString().trim(), 1, "JSON")), name, null, "json") } catch (_: Exception) { return ExtractionResult(listOf(Page(raw, 1)), name, null, "json") } } }
    private fun extractDocx(uri: Uri, name: String): ExtractionResult { val tmp = java.io.File(context.cacheDir, "tmp.docx"); context.contentResolver.openInputStream(uri)?.use { it.copyTo(tmp.outputStream()) }; val pages = mutableListOf<Page>(); try { org.apache.poi.xwpf.usermodel.XWPFDocument(tmp.inputStream()).use { doc -> var pc = StringBuilder(); var h: String? = null; for (para in doc.paragraphs) { val t = para.text.trim(); if (t.isEmpty()) continue; val st = para.style ?: "Normal"; if (st.contains("Heading") || st.contains("Title")) { if (pc.isNotBlank()) { pages.add(Page(pc.toString().trim(), pages.size + 1, h)); pc = StringBuilder() }; h = t }; pc.append(t).append('\n'); if (pc.length > 2000) { pages.add(Page(pc.toString().trim(), pages.size + 1, h)); pc = StringBuilder() } }; if (pc.isNotBlank()) pages.add(Page(pc.toString().trim(), pages.size + 1, h)) } } catch (_: Exception) { pages.add(Page(readRaw(uri), 1)) } finally { tmp.delete() }; return ExtractionResult(pages, name, null, "docx") }
    private fun readRaw(uri: Uri): String = context.contentResolver.openInputStream(uri)?.use { it.bufferedReader().readText() } ?: ""
    private fun splitByLines(text: String, maxChars: Int = 2000): List<Page> { val pages = mutableListOf<Page>(); val sb = StringBuilder(); var p = 1; var h: String? = null; for (line in text.lines()) { if (line.length < 80 && line.trim().isNotEmpty() && line == line.uppercase()) h = line.trim(); sb.append(line).append('\n'); if (sb.length >= maxChars) { pages.add(Page(sb.toString().trim(), p++, h)); sb.clear(); h = null } }; if (sb.isNotBlank()) pages.add(Page(sb.toString().trim(), p, h)); return pages }
    companion object { private const val TAG = "TextExtractor" }
}
