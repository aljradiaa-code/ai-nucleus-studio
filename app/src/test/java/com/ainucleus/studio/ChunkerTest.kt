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
    @Test fun chunksRespectCharacterBudgetAndKeepQaTogether() {
        val text = (1..12).joinToString("\n") { i ->
            "س$i: ما هو المفهوم رقم $i في تداول الذهب؟\nجواب المفهوم رقم $i هو شرح مختصر وعملي لتحليل السوق واتجاهه.".replace("س$i", "${i}) س$i")
        }
        val chunker = SemanticChunker()
        val chunks = chunker.chunk(listOf(TextExtractor.Page(text, 1, "فصل")), 1, 1)
        assertTrue(chunks.size > 1)
        assertTrue(chunks.all { it.content.length <= 600 })
        assertTrue(chunks.all { it.content.length >= 80 })
    }
    @Test fun sanitizePdfTextNormalizesArabicForms() {
        // م(أولي FEE3) ر(نهائي FEAE) ح(نهائي FEA2) ب(وسطي FE92) ا(معزول FE8D) = «مرحبا»
        val presentation = "\uFEE3\uFEAE\uFEA2\uFE92\uFE8D"
        assertEquals("مرحبا", TextExtractor.sanitizeExtractedText(presentation))
        // يُبقي فقرة واحدة بين الأسطر (سطران فارغان فأكثر → سطر فارغ واحد) ويزيل محارف الاتجاه والمسافات الزائدة
        assertEquals("سطر أول\n\nسطر ثاني", TextExtractor.sanitizeExtractedText("  سطر أول  \r\n\r\n\r\n سطر ثاني \u200F "))
        assertEquals("سطر أول\nسطر ثاني", TextExtractor.sanitizeExtractedText("سطر أول\r\nسطر ثاني"))
    }
}
