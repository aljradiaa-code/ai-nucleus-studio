package com.ainucleus.studio.data.knowledge

import com.ainucleus.studio.data.db.entity.ChunkEntity
import kotlin.math.max

/**
 * تقطيع معرفة بقياس الأحرف (وليس الكلمات) لإنتاج مقاطع دقيقة 300–600 حرف:
 *  - الهدف ~[targetSize] حرفاً (افتراضي 480) وسقف صارم [maxChars] (افتراضي 600).
 *  - يحافظ على وحدات السؤال/الجواب معاً ما أمكن (سطر السؤال يبدأ وحدة جديدة).
 *  - تداخل [overlap] حرفاً بين المقاطع المتجاورة لعدم فقدان السياق.
 *  - إزالة الجمل المتتالية المكررة وتنقية درجة الجودة.
 */
class SemanticChunker(
    private val targetSize: Int = 480,
    private val overlap: Int = 60,
    private val maxChars: Int = 600
) {
    fun chunk(pages: List<TextExtractor.Page>, modelId: Long, documentId: Long, topic: String? = null): List<ChunkEntity> {
        val chunks = mutableListOf<ChunkEntity>()
        var idx = 0
        var currentHeading: String? = null
        val target = targetSize.coerceAtLeast(60)
        val hardMax = max(maxChars, target)
        val ov = overlap.coerceIn(0, target / 2)

        for (page in pages) {
            if (page.heading != null) currentHeading = page.heading
            val units = splitUnits(page.text, hardMax)
            if (units.isEmpty()) continue

            var buffer = StringBuilder()
            var hasNew = false
            fun emit() {
                if (!hasNew) return
                val raw = buffer.toString().trim()
                buffer = StringBuilder()
                hasNew = false
                if (raw.isEmpty()) return
                val dedup = dedupeConsecutive(raw)
                if (dedup.isNotBlank()) {
                    chunks.add(
                        ChunkEntity(
                            modelId = modelId,
                            documentId = documentId,
                            chunkIndex = idx++,
                            content = dedup,
                            heading = page.heading ?: currentHeading,
                            chapter = currentHeading,
                            pageNumber = page.pageNumber,
                            topic = topic,
                            tokenCount = (dedup.length / 4).coerceAtLeast(1),
                            qualityScore = scoreQuality(dedup),
                            isApproved = true
                        )
                    )
                }
                val tail = tailOf(dedup, ov)
                if (tail.isNotEmpty()) buffer.append(tail)
            }

            for (unit in units) {
                val clean = unit.trim()
                if (clean.isEmpty()) continue
                val prefixLen = if (buffer.isEmpty()) 0 else 1
                if (hasNew && buffer.length + prefixLen + clean.length > target) emit()
                if (buffer.isNotEmpty() && buffer.length + 1 + clean.length > hardMax) {
                    if (hasNew) emit()
                    if (buffer.length + 1 + clean.length > hardMax) buffer.clear()
                }
                if (buffer.isNotEmpty()) buffer.append(' ')
                buffer.append(clean)
                hasNew = true
                if (buffer.length >= hardMax) emit()
            }
            emit()
        }
        return chunks
    }

    /** يقسم نص الصفحة إلى وحدات منطقية: سطور مستقلة، مع دمج السطور التابعة للسؤال ضمن حد hardMax. */
    private fun splitUnits(text: String, hardMax: Int): List<String> {
        val normalized = text.replace("\r\n", "\n").replace('\r', '\n')
        val rawUnits = mutableListOf<String>()
        for (line in normalized.split('\n')) {
            val t = line.trim()
            if (t.isEmpty()) continue
            if (t.length <= hardMax) rawUnits.add(t) else rawUnits.addAll(splitLong(t, hardMax))
        }
        if (rawUnits.isEmpty()) return emptyList()
        val merged = mutableListOf<String>()
        for (u in rawUnits) {
            val prev = merged.lastOrNull()
            if (prev != null && !looksLikeQuestionLine(u) && prev.length + 1 + u.length <= hardMax) {
                merged[merged.size - 1] = prev + " " + u
            } else {
                merged.add(u)
            }
        }
        return merged
    }

    private fun looksLikeQuestionLine(line: String): Boolean {
        val t = line.trim()
        if (t.endsWith("?") || t.endsWith("؟")) return true
        return Regex("^(?:س\\s*\\d*\\s*[\\).:\\-]|\\d+\\s*[\\).\\-])\\s*").containsMatchIn(t)
    }

    /** يقسم سطراً طويلاً إلى جمل ثم قطع كلمات لا تتجاوز hardMax. */
    private fun splitLong(text: String, hardMax: Int): List<String> {
        val sentences = text.split(Regex("(?<=[.!?؟۔؛])\\s+")).map { it.trim() }.filter { it.isNotEmpty() }
        val out = mutableListOf<String>()
        val sb = StringBuilder()
        fun flush() {
            val s = sb.toString().trim()
            if (s.isNotEmpty()) out.add(s)
            sb.clear()
        }
        for (sentence in sentences) {
            if (sentence.length > hardMax) {
                flush()
                var rest = sentence
                while (rest.length > hardMax) {
                    val cut = rest.lastIndexOf(' ', hardMax)
                    val at = if (cut > hardMax / 3) cut else hardMax
                    out.add(rest.substring(0, at).trim())
                    rest = rest.substring(at).trim()
                }
                if (rest.isNotEmpty()) sb.append(rest)
                continue
            }
            if (sb.isNotEmpty() && sb.length + 1 + sentence.length > hardMax) flush()
            if (sb.isNotEmpty()) sb.append(' ')
            sb.append(sentence)
        }
        flush()
        return out
    }

    /** ذيل التداخل من آخر words/أحرف المقطع دون قطع كلمة. */
    private fun tailOf(text: String, ov: Int): String {
        if (ov <= 0 || text.length <= ov) return ""
        val raw = text.takeLast(ov)
        val space = raw.indexOf(' ')
        return if (space in 0 until raw.length - 1) raw.substring(space + 1).trim() else raw.trim()
    }

    private fun dedupeConsecutive(text: String): String {
        val sentences = text.split(Regex("(?<=[.!?؟۔])\\s+")).filter { it.isNotBlank() }
        val out = mutableListOf<String>()
        var last: String? = null
        for (s in sentences) {
            val n = s.trim()
            if (n == last) continue
            out.add(s)
            last = n
        }
        return out.joinToString(" ")
    }

    private fun scoreQuality(text: String): Float = when (val len = text.length) {
        in 250..700 -> 1.0f
        in 80..250 -> 0.8f
        in 1..80 -> 0.45f
        in 701..1200 -> 0.8f
        else -> 0.55f
    }
}
