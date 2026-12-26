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
    @Test fun groundedContextTruncatesEachSource() {
        val long = "أ".repeat(1500)
        val ctx = RagService.buildGroundedContext(
            listOf(RagService.ContextSource(label = "S1 — فصل — صفحة 1", content = long)),
            perSourceChars = 600,
            maxTotalChars = 1800
        )
        assertTrue(ctx.startsWith("[S1 — فصل — صفحة 1]"))
        // الطول ≤ الترويسة + سطر جديد + 600 حرف
        assertTrue(ctx.length <= 600 + "[S1 — فصل — صفحة 1]\n".length)
        assertFalse(ctx.contains("أ".repeat(700)))
    }

    @Test fun groundedContextRespectsTotalBudgetAndStopsEarly() {
        val sources = (1..5).map { i ->
            RagService.ContextSource(label = "S$i — قسم$i — صفحة $i", content = "م$i".repeat(400))
        }
        val ctx = RagService.buildGroundedContext(sources, perSourceChars = 600, maxTotalChars = 1800)
        assertTrue("total length ${ctx.length} must fit budget", ctx.length <= 1800)
        assertTrue(ctx.contains("[S1"))
        assertTrue(ctx.contains("[S2"))
        assertFalse(ctx.contains("[S5"))
    }

    @Test fun groundedContextEmptyAndTinyBudgetsAreSafe() {
        assertEquals("", RagService.buildGroundedContext(emptyList()))
        assertEquals("", RagService.buildGroundedContext(listOf(RagService.ContextSource("S1", "نص")), maxTotalChars = 0))
        assertEquals("", RagService.buildGroundedContext(listOf(RagService.ContextSource("S1", "نص")), perSourceChars = 0))
        val tiny = RagService.buildGroundedContext(
            listOf(RagService.ContextSource("S1 — عنوان طويل جداً", "نص طويل جداً")),
            maxTotalChars = 5
        )
        assertEquals("", tiny)
    }

    @Test fun ragLimitsAllowFullDefinitions() {
        assertTrue(RagService.ANSWER_MAX_TOKENS in 256..512)
        assertTrue(RagService.PER_SOURCE_CHARS >= 1200)
        assertTrue(RagService.MAX_CONTEXT_CHARS in 2400..3600)
    }

    @Test fun literalAnswerExtractedFromQaUnit() {
        val content = "1) أساسيات تداول الذهب\nما الفرق بين BOS وCHoCH في الذهب؟\nBOS هو كسر الهيكل واستمرار الاتجاه، أما CHoCH فهو تغير الشخصية وانعكاس محتمل.\n2) ما هو FVG؟\nFVG هو فراغ سعري غير عادل."
        val q = "ما الفرق بين BOS وCHoCH في الذهب؟"
        val ans = RagService.extractLiteralAnswer(q, content)
        assertNotNull(ans)
        assertTrue(ans!!.contains("BOS هو كسر الهيكل"))
        assertFalse(ans.contains("FVG"))
    }

    @Test fun groundedPromptIncludesSourcesAndProfile() {
        val profile = com.ainucleus.studio.data.settings.SpecializationProfile(modelId = 1, modelName = "test", domain = "التداول", language = "العربية", subSpecializations = listOf("الذهب"))
        val p = RagService.buildGroundedPrompt("ما هو BOS؟", "[S1 — فصل — صفحة 1]\nBOS كسر الهيكل", profile)
        assertTrue(p.contains("التداول"))
        assertTrue(p.contains("[S1"))
        assertTrue(p.contains("ما هو BOS؟"))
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
