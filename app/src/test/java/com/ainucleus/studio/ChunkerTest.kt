package com.ainucleus.studio

import com.ainucleus.studio.data.knowledge.SemanticChunker
import com.ainucleus.studio.data.knowledge.TextExtractor
import org.junit.Assert.*
import org.junit.Test

class ChunkerTest {
    @Test fun chunkerProducesConnectedChunksWithOverlap() {
        val pages = listOf(
            TextExtractor.Page("عنوان الفصل الأول\n" + "هذا نص طويل ".repeat(150), 1, "عنوان الفصل الأول"),
            TextExtractor.Page("هذا نص في الصفحة الثانية ".repeat(120), 2, null)
        )
        val chunker = SemanticChunker(targetSize = 100, overlap = 10)
        val chunks = chunker.chunk(pages, modelId = 1, documentId = 1, topic = "اختبار")
        assertTrue(chunks.isNotEmpty())
        assertTrue(chunks.all { it.pageNumber in 1..2 })
        assertTrue(chunks.map { it.chunkIndex }.toSet().size == chunks.size)
        assertTrue(chunks.size > 1)
    }
    @Test fun duplicateConsecutiveSentencesRemoved() {
        val pages = listOf(TextExtractor.Page("السماء زرقاء. السماء زرقاء. الأرض كروية. الأرض كروية.", 1, null))
        val chunker = SemanticChunker(targetSize = 1000)
        val chunks = chunker.chunk(pages, 1, 1)
        assertEquals(1, chunks.first().content.split("السماء زرقاء").size - 1)
    }
    @Test fun qualityScoreInRange() {
        val pages = listOf(TextExtractor.Page("a".repeat(500), 1, "h"))
        val chunker = SemanticChunker()
        val chunks = chunker.chunk(pages, 1, 1)
        assertTrue(chunks.all { it.qualityScore in 0f..1f })
    }
}
