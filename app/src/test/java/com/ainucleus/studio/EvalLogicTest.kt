package com.ainucleus.studio

import com.ainucleus.studio.data.eval.EvalLogic
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EvalLogicTest {

    @Test
    fun pickIndicesIsDeterministicBoundedAndEvenlyDistributed() {
        assertTrue(EvalLogic.pickIndices(0, 10).isEmpty())
        assertTrue(EvalLogic.pickIndices(10, 0).isEmpty())
        assertTrue(EvalLogic.pickIndices(-3, 5).isEmpty())
        assertEquals(listOf(0, 1, 2, 3, 4), EvalLogic.pickIndices(5, 10))
        assertEquals(listOf(0), EvalLogic.pickIndices(50, 1))

        val picked = EvalLogic.pickIndices(100, 20)
        assertEquals(20, picked.size)
        assertEquals(20, picked.toSet().size)
        assertTrue(picked.all { it in 0 until 100 })
        assertEquals(picked, EvalLogic.pickIndices(100, 20))
        assertEquals(picked, picked.sorted())
        // يغطي بداية المجموعة ونهايتها تقريبًا
        assertEquals(0, picked.first())
        assertTrue(picked.last() >= 94)
    }

    @Test
    fun rejectedActualsAreEmptyErrorsOrNotLoadedMarkers() {
        assertTrue(EvalLogic.isRejectedActual(""))
        assertTrue(EvalLogic.isRejectedActual("   "))
        assertTrue(EvalLogic.isRejectedActual("[النموذج غير محمّل — حمّل النموذج أولاً]"))
        assertTrue(EvalLogic.isRejectedActual("[خطأ: timeout]"))
        assertFalse(EvalLogic.isRejectedActual("RAG هو استرجاع المعلومات"))
    }

    @Test
    fun keywordMatchNormalizesArabicDiacriticsAndAlefVariants() {
        val keywords = listOf("استرجاع", "مصادر")
        assertTrue(EvalLogic.keywordMatch(keywords, "يعتمد الـ RAG على استرجاعِ المعلومات"))
        assertTrue(EvalLogic.keywordMatch(listOf("أوزان"), "تعديل اوزان النموذج"))
        assertFalse(EvalLogic.keywordMatch(keywords, "الطقس مشمس اليوم"))
        assertFalse(EvalLogic.keywordMatch(keywords, ""))
        assertFalse(EvalLogic.keywordMatch(keywords, "[النموذج غير محمّل]"))
        // كلمات فارغة لا تُعد مطابقة تلقائية
        assertFalse(EvalLogic.keywordMatch(listOf("", "   "), "أي نص"))
    }

    @Test
    fun referenceMatchingAcceptsCloseParaphraseAndRejectsUnrelated() {
        val ref = "التقطير يعيد تدريب نموذج صغير على أمثلة عالية الجودة من نموذج معلم"
        assertTrue(EvalLogic.referenceMatchesText(ref, ref))
        assertTrue(EvalLogic.referenceMatchesText(ref, "التقطير يعيد تدريب نموذج صغير على أمثلة عالية الجودة"))
        assertTrue(EvalLogic.referenceMatchesText(ref, "إعادة تدريب نموذج صغير على أمثلة عالية الجودة من نموذج المعلم"))
        assertFalse(EvalLogic.referenceMatchesText(ref, "الطقس اليوم مشمس ودرجة الحرارة مرتفعة"))
        assertFalse(EvalLogic.referenceMatchesText(ref, ""))
        assertFalse(EvalLogic.referenceMatchesText(ref, "[خطأ: فشل التوليد]"))
        assertFalse(EvalLogic.referenceMatchesText("", ref))
    }
}
