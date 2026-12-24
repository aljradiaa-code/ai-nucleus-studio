package com.ainucleus.studio.data.knowledge

import com.ainucleus.studio.data.db.entity.ChunkEntity
import kotlin.math.min

class SemanticChunker(private val targetSize: Int = 800, private val overlap: Int = 80, private val maxChars: Int = 4000) {
    fun chunk(pages: List<TextExtractor.Page>, modelId: Long, documentId: Long, topic: String? = null): List<ChunkEntity> {
        val chunks = mutableListOf<ChunkEntity>(); var idx = 0; var buffer = StringBuilder(); var bufferWords = 0; var currentHeading: String? = null; var currentPage = 1
        fun flush(page: Int, heading: String?) { if (buffer.isBlank()) return; val text = buffer.toString().trim(); if (text.isEmpty()) { buffer.clear(); bufferWords = 0; return }; val words = text.split(Regex("\\s+")).filter { it.isNotBlank() }; val dedup = dedupeConsecutive(text); chunks.add(ChunkEntity(modelId = modelId, documentId = documentId, chunkIndex = idx++, content = dedup, heading = heading ?: currentHeading, chapter = currentHeading, pageNumber = page, topic = topic, tokenCount = (dedup.length / 4).coerceAtLeast(1), qualityScore = scoreQuality(dedup), isApproved = true)); val tail = words.takeLast(min(overlap, words.size)).joinToString(" "); buffer = StringBuilder(tail).append(' '); bufferWords = tail.split(Regex("\\s+")).size }
        for (page in pages) { currentPage = page.pageNumber; if (page.heading != null) { flush(currentPage, page.heading); currentHeading = page.heading }; val words = page.text.split(Regex("\\s+")).filter { it.isNotBlank() }; for (w in words) { buffer.append(w).append(' '); bufferWords++; if (bufferWords >= targetSize || buffer.length >= maxChars) flush(currentPage, currentHeading) }; if (bufferWords >= targetSize / 2) flush(currentPage, currentHeading) }
        flush(currentPage, currentHeading); return chunks
    }
    private fun dedupeConsecutive(text: String): String { val sentences = text.split(Regex("(?<=[.!?؟۔])\\s+")).filter { it.isNotBlank() }; val out = mutableListOf<String>(); var last: String? = null; for (s in sentences) { val n = s.trim(); if (n == last) continue; out.add(s); last = n }; return out.joinToString(" ") }
    private fun scoreQuality(text: String): Float = when (val len = text.length) { in 200..4000 -> 1.0f; in 50..200 -> 0.6f; in 1..50 -> 0.3f; else -> 0.5f }
}
