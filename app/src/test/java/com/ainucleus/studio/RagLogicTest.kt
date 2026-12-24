package com.ainucleus.studio

import com.ainucleus.studio.data.rag.RagService
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.sqrt

class RagLogicTest {
    @Test fun cosineSimilarityWorks() {
        val a = floatArrayOf(1f, 0f, 0f); val b = floatArrayOf(1f, 0f, 0f)
        assertEquals(1f, cosine(a, b), 0.001f)
        val c = floatArrayOf(0f, 1f, 0f)
        assertEquals(0f, cosine(a, c), 0.001f)
    }
    @Test fun promptContainsQuestionAndContext() {
        val prompt = RagService.buildPrompt("ما هو RAG؟", "[مصدر: فصل 1]\nRAG هو استرجاع معزز.")
        assertTrue(prompt.contains("ما هو RAG؟"))
        assertTrue(prompt.contains("RAG هو استرجاع معزز."))
        assertTrue(prompt.contains("المعرفة المسترجعة"))
    }
    @Test fun embeddingNormalization() {
        val e = FloatArray(64) { it.toFloat() }
        var norm = 0.0; for (v in e) norm += v * v
        val inv = (1.0 / sqrt(norm)).toFloat()
        val normalized = e.map { it * inv }
        var newNorm = 0.0; for (v in normalized) newNorm += v * v
        assertEquals(1.0, newNorm, 0.01)
    }
    private fun cosine(a: FloatArray, b: FloatArray): Float {
        if (a.isEmpty() || b.isEmpty() || a.size != b.size) return 0f
        var dot = 0.0; var na = 0.0; var nb = 0.0
        for (i in a.indices) { dot += a[i] * b[i]; na += a[i] * a[i]; nb += b[i] * b[i] }
        if (na == 0.0 || nb == 0.0) return 0f
        return (dot / (sqrt(na) * sqrt(nb))).toFloat()
    }
}
