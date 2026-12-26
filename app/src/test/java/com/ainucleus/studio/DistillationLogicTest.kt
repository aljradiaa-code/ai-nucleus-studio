package com.ainucleus.studio

import com.ainucleus.studio.data.training.ArabicText
import com.ainucleus.studio.data.training.DistillParser
import com.ainucleus.studio.data.training.QualityGate
import org.junit.Assert.*
import org.junit.Test

class DistillationLogicTest {
    private val source = "مؤشر القوة النسبية RSI يقيس زخم السعر. عندما يتجاوز RSI مستوى 70 يُعتبر السوق في منطقة تشبع شرائي، وعندما ينخفض تحت 30 يكون في منطقة تشبع بيعي. تستخدم هذه القراءات لتأكيد نقاط الدخول والخروج في تداول الذهب."

    @Test fun arabicNormalizationUnifiesVariants() {
        assertEquals(ArabicText.normalize("إلى"), ArabicText.normalize("الى"))
        assertEquals(ArabicText.normalize("مُرتفعٌ"), ArabicText.normalize("مرتفع"))
        assertTrue(ArabicText.normalize("XAU/USD").contains("xau"))
        assertTrue(ArabicText.normalize("XAU/USD").contains("usd"))
    }

    @Test fun arabicNormalizationSeparatesLatinTermsFromAttachedPrefix() {
        assertEquals("و choch", ArabicText.normalize("وCHoCH"))
        assertTrue(ArabicText.tokens("ما الفرق بين BOS وCHoCH؟").contains("choch"))
        assertTrue(ArabicText.tokens("ما الفرق بين BOS وCHoCH؟").contains("bos"))
    }

    @Test fun tokenF1AndJaccardBehaveSanely() {
        val ref = "مؤشر RSI يقيس زخم السعر"
        assertEquals(1f, ArabicText.tokenF1(ref, ref), 0.001f)
        assertTrue(ArabicText.tokenF1(ref, "لا علاقة لهذا النص") < 0.2f)
        val a = setOf("rsi", "زخم", "السعر")
        assertEquals(1f, ArabicText.jaccard(a, a), 0.001f)
        assertEquals(0f, ArabicText.jaccard(a, setOf("ذهب", "فضة")))
    }

    @Test fun parserHandlesWrappedAndLooseJson() {
        val raw = """
            إليك الأمثلة:
            ```json
            {"examples":[
              {"prompt":"ما هو RSI؟","response":"مؤشر يقيس زخم السعر.","category":"مؤشرات"},
              {"question":"ماذا يعني تشبع شرائي؟","answer":"تجاوز RSI فوق 70.","category":"مؤشرات"}
            ]}
            ```
        """.trimIndent()
        val parsed = DistillParser.parse(raw)
        assertEquals(2, parsed.size)
        assertEquals("ما هو RSI؟", parsed[0].prompt)
        assertEquals("مؤشرات", parsed[0].category)
        assertEquals("ماذا يعني تشبع شرائي؟", parsed[1].prompt)

        val loose = "نص عادي {\"prompt\":\"س1\",\"response\":\"ج1\"} ثم {\"prompt\":\"س2\",\"response\":\"ج2\"}"
        val looseParsed = DistillParser.parse(loose)
        assertEquals(2, looseParsed.size)
        assertEquals("س2", looseParsed[1].prompt)
    }

    @Test fun parserReturnsEmptyOnGarbage() {
        assertTrue(DistillParser.parse("").isEmpty())
        assertTrue(DistillParser.parse("لا يوجد JSON هنا أبداً").isEmpty())
        assertTrue(DistillParser.parse("{\"examples\": []}").isEmpty())
    }

    @Test fun qualityGateAcceptsGroundedExample() {
        val prompt = "ما الذي يقيسه مؤشر القوة النسبية RSI؟"
        val response = "يقيس مؤشر RSI زخم السعر، فعندما يتجاوز 70 يكون السوق في منطقة تشبع شرائي وعندما ينخفض تحت 30 يكون في منطقة تشبع بيعي."
        val q = QualityGate.evaluate(prompt, response, source, emptyList(), threshold = 0.6f, language = "Arabic", category = "مؤشرات")
        assertTrue("يجب أن يُقبل المثال المرتكز: score=${q.score} flags=${q.flags}", q.accepted)
        assertTrue(q.grounded)
        assertTrue(q.score >= 0.6f)
        assertTrue(q.split == "train" || q.split == "val")
    }

    @Test fun qualityGateRejectsDuplicateAndOffTopic() {
        val prompt = "ما الذي يقيسه مؤشر القوة النسبية RSI؟"
        val q = QualityGate.evaluate(prompt, "جواب قصير", null, listOf(prompt), threshold = 0.6f)
        assertFalse(q.accepted)
        assertTrue(q.flags.contains(QualityGate.FLAG_TOO_SHORT))
        assertTrue(q.flags.contains(QualityGate.FLAG_DUPLICATE))

        val offTopic = QualityGate.evaluate(
            "ما الذي يقيسه مؤشر RSI؟",
            "الذهب معدن نفيس يتداول في الأسواق العالمية ويتأثر بالدولار وأسعار الفائدة والتضخم والعرض والطلب.",
            source, emptyList(), threshold = 0.6f
        )
        assertFalse(offTopic.accepted)
        assertTrue(offTopic.flags.contains(QualityGate.FLAG_LOW_GROUNDING))
        assertFalse(offTopic.grounded)
    }

    @Test fun splitIsDeterministicAndRoughlyBalanced() {
        val first = QualityGate.splitFor("مؤشرات|ما هو RSI؟")
        assertEquals(first, QualityGate.splitFor("مؤشرات|ما هو RSI؟"))
        var vals = 0
        for (i in 0 until 1000) if (QualityGate.splitFor("مؤشرات|سؤال رقم $i") == "val") vals++
        assertTrue("نسبة val يجب أن تكون قريبة من 10%: $vals", vals in 60..150)
    }

    @Test fun questionDetectionWorks() {
        assertTrue(QualityGate.looksLikeQuestion("ما هو Order Block؟"))
        assertTrue(QualityGate.looksLikeQuestion("اشرح Heikin Ashi"))
        assertTrue(QualityGate.looksLikeQuestion("How does RSI work"))
        assertFalse(QualityGate.looksLikeQuestion("الذهب معدن نفيس"))
    }
}
