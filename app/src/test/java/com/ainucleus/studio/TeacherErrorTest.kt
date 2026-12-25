package com.ainucleus.studio

import com.ainucleus.studio.data.teacher.TeacherApiException
import com.ainucleus.studio.data.teacher.TeacherErrorMessages
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

class TeacherErrorTest {
    private fun isArabic(text: String) = text.any { it in '\u0600'..'\u06FF' }

    @Test fun rateLimitMessageIsArabicAndNotRawJson() {
        val msg = TeacherErrorMessages.forStatus(429)
        assertTrue(isArabic(msg))
        assertTrue(msg.contains("429"))
        assertFalse(msg.contains("{"))
        assertFalse(msg.contains("error"))
    }

    @Test fun authAndServerErrorsAreMappedToArabicMessages() {
        for (code in listOf(400, 401, 403, 404, 408, 500, 502, 503)) {
            val msg = TeacherErrorMessages.forStatus(code)
            assertTrue("HTTP $code must be Arabic", isArabic(msg))
            assertTrue("HTTP $code should mention code", msg.contains(code.toString()))
        }
    }

    @Test fun describeTimeoutAndHostErrorsInArabic() {
        val timeout = TeacherErrorMessages.describe(SocketTimeoutException("timeout"))
        val host = TeacherErrorMessages.describe(UnknownHostException("api.example.com"))
        assertTrue(isArabic(timeout))
        assertTrue(isArabic(host))
        assertFalse(timeout.contains("timeout"))
        assertFalse(host.contains("api.example.com"))
    }

    @Test fun describeTeacherApiExceptionUsesStatusMessage() {
        val e = TeacherApiException(429, retryable = true, serverMessage = "{\"error\":{\"message\":\"rate limited\"}}")
        val msg = TeacherErrorMessages.describe(e)
        assertEquals(TeacherErrorMessages.forStatus(429), msg)
        assertFalse(msg.contains("rate limited"))
    }

    @Test fun describePreservesArabicBudgetExhaustionMessage() {
        val budget = "تم استهلاك ميزانية طلبات المعلم لهذه الجلسة (30). أعد فتح التطبيق أو اضغط «تصفير العدّاد»."
        assertEquals(budget, TeacherErrorMessages.describe(IOException(budget)))
    }

    @Test fun describeEnglishIoErrorBecomesGenericArabicMessage() {
        val msg = TeacherErrorMessages.describe(IOException("Connection reset"))
        assertTrue(isArabic(msg))
        assertFalse(msg.contains("Connection reset"))
    }
}
