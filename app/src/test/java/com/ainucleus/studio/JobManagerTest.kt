package com.ainucleus.studio

import com.ainucleus.studio.core.jobs.JobKind
import com.ainucleus.studio.core.jobs.JobManager
import com.ainucleus.studio.core.jobs.JobStartResult
import com.ainucleus.studio.core.jobs.JobStatus
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class JobManagerTest {

    private fun started(result: JobStartResult): String =
        (result as JobStartResult.Started).jobId

    @Test
    fun startPreventsDuplicateActiveJobOfSameKind() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val manager = JobManager(scope = scope)
            val gate = CompletableDeferred<Unit>()
            val first = started(manager.start(JobKind.BACKTEST, "بدء") {
                gate.await()
                "تم"
            })
            val second = manager.start(JobKind.BACKTEST, "نسخة ثانية") { "لن تعمل" }
            assertTrue(second is JobStartResult.AlreadyActive)
            assertEquals(first, (second as JobStartResult.AlreadyActive).existing.id)

            gate.complete(Unit)
            val state = manager.awaitJob(first)
            assertEquals(JobStatus.COMPLETED, state.status)
            assertEquals("تم", state.resultSummary)
            assertEquals(1f, state.progress ?: 0f, 0.0001f)
            assertNotNull(state.startedAt)
            assertNotNull(state.finishedAt)
            assertNull(state.error)

            // بعد انتهاء المهمة يمكن بدء مهمة جديدة من النوع نفسه
            val third = started(manager.start(JobKind.BACKTEST) { "جديد" })
            assertEquals(JobStatus.COMPLETED, manager.awaitJob(third).status)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun evaluationGroupIsMutuallyExclusiveButDoesNotBlockOtherKinds() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val manager = JobManager(scope = scope)
            val evalGate = CompletableDeferred<Unit>()
            val btGate = CompletableDeferred<Unit>()
            val evalId = started(manager.start(JobKind.EVAL_VAL, "تحقق") {
                evalGate.await()
                "تم التحقق"
            })
            val conflict = manager.start(JobKind.EVAL_COMPREHENSION, "استيعاب") { "لن تعمل" }
            assertTrue(conflict is JobStartResult.AlreadyActive)
            assertEquals(evalId, (conflict as JobStartResult.AlreadyActive).existing.id)

            val btId = started(manager.start(JobKind.BACKTEST, "باكتيست") {
                btGate.await()
                "تم الباكتيست"
            })
            val btConflict = manager.start(JobKind.EVAL_RETRIEVAL, "استرجاع") { "لن تعمل" }
            assertTrue(btConflict is JobStartResult.AlreadyActive)
            assertEquals(evalId, (btConflict as JobStartResult.AlreadyActive).existing.id)

            evalGate.complete(Unit)
            btGate.complete(Unit)
            assertEquals(JobStatus.COMPLETED, manager.awaitJob(evalId).status)
            assertEquals(JobStatus.COMPLETED, manager.awaitJob(btId).status)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun cancelStopsRunningJobCooperatively() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val manager = JobManager(scope = scope)
            val startedFlow = CompletableDeferred<Unit>()
            var finallyRan = false
            val id = started(manager.start(JobKind.CHAT_GENERATION, "توليد") {
                startedFlow.complete(Unit)
                try {
                    while (true) {
                        ensureActive()
                        delay(10)
                    }
                    @Suppress("UNREACHABLE_CODE")
                    "لن يصل"
                } finally {
                    finallyRan = true
                }
            })
            startedFlow.await()
            assertTrue(manager.cancel(id))
            val state = manager.awaitJob(id)
            assertEquals(JobStatus.CANCELLED, state.status)
            assertNull(state.error)
            assertNotNull(state.finishedAt)
            assertTrue("يجب أن ينفذ finally عند الإلغاء", finallyRan)
            assertTrue(manager.jobs.value[id]?.status == JobStatus.CANCELLED)
            // الإلغاء المتكرر لمهمة منتهية لا يفعل شيئاً
            assertTrue(!manager.cancel(id))
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun failureCapturesErrorMessageAndStatus() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val manager = JobManager(scope = scope)
            val id = started(manager.start(JobKind.DISTILLATION, "تقطير") {
                throw IllegalStateException("boom-token")
            })
            val state = manager.awaitJob(id)
            assertEquals(JobStatus.FAILED, state.status)
            assertEquals("boom-token", state.error)
            assertTrue(state.message.contains("boom-token"))
            assertNotNull(state.finishedAt)
            val progress = state.progress
            assertTrue(progress == null || progress <= 1f)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun progressAndMessageUpdatesArePublished() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val manager = JobManager(scope = scope)
            val gate = CompletableDeferred<Unit>()
            val updated = CompletableDeferred<Unit>()
            val id = started(manager.start(JobKind.KNOWLEDGE_INDEXING, "بداية") {
                update(progress = 0.5f, message = "منتصف")
                updated.complete(Unit)
                gate.await()
                "نهاية"
            })
            updated.await()
            val mid = manager.job(id)!!
            assertEquals(0.5f, mid.progress ?: 0f, 0.0001f)
            assertEquals("منتصف", mid.message)
            gate.complete(Unit)
            val done = manager.awaitJob(id)
            assertEquals(1f, done.progress ?: 0f, 0.0001f)
            assertEquals("نهاية", done.message)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun historyKeepsOnlyNewestFinishedJobs() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            var now = 100L
            val manager = JobManager(scope = scope, clock = { now++ }, maxHistory = 2)
            val ids = (1..4).map { i ->
                started(manager.start(JobKind.BACKTEST, "مهمة $i") { "نتيجة $i" }).also {
                    manager.awaitJob(it)
                }
            }
            val finished = manager.jobs.value.values.filter { it.status.isFinished }
            assertEquals(2, finished.size)
            // الأحدث هما المهمتان 3 و4
            assertEquals(setOf(ids[2], ids[3]), finished.map { it.id }.toSet())
            assertTrue(manager.job(ids[0]) == null)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun cancelCompletedJobReturnsFalseAndKeepsCompletedState() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val manager = JobManager(scope = scope)
            val id = started(manager.start(JobKind.BACKTEST, "بداية") { "اكتمل" })
            val done = manager.awaitJob(id)
            assertEquals(JobStatus.COMPLETED, done.status)
            assertTrue(!manager.cancel(id))
            val after = manager.job(id)!!
            assertEquals(JobStatus.COMPLETED, after.status)
            assertEquals("اكتمل", after.resultSummary)
            assertEquals(1f, after.progress ?: 0f, 0.0001f)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun repeatedCancelWhileCancellingReturnsFalseWithoutCorruptingState() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val manager = JobManager(scope = scope)
            val startedFlow = CompletableDeferred<Unit>()
            val id = started(manager.start(JobKind.CHAT_GENERATION, "توليد") {
                startedFlow.complete(Unit)
                while (true) {
                    ensureActive()
                    delay(5)
                }
                @Suppress("UNREACHABLE_CODE")
                "لن يصل"
            })
            startedFlow.await()
            assertTrue(manager.cancel(id))
            // الطلب الثاني أثناء الإلغاء لا يعيد true ولا يترك الحالة عالقة
            assertTrue(!manager.cancel(id))
            val state = manager.awaitJob(id)
            assertEquals(JobStatus.CANCELLED, state.status)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun lateProgressUpdateAfterCompletionIsIgnored() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val manager = JobManager(scope = scope)
            var lateContext: JobManager.JobContext? = null
            val id = started(manager.start(JobKind.BACKTEST, "تشغيل") {
                lateContext = this
                "نتيجة نهائية"
            })
            val done = manager.awaitJob(id)
            assertEquals(JobStatus.COMPLETED, done.status)
            lateContext!!.update(progress = 0.1f, message = "تحديث متأخر")
            val after = manager.job(id)!!
            assertEquals(JobStatus.COMPLETED, after.status)
            assertEquals("نتيجة نهائية", after.message)
            assertEquals(1f, after.progress ?: 0f, 0.0001f)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun timestampsFollowClockOrder() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            var now = 1000L
            val manager = JobManager(scope = scope, clock = { now += 10; now })
            val id = started(manager.start(JobKind.EVAL_COMPREHENSION, "تقييم") { "تم" })
            val state = manager.awaitJob(id)
            assertTrue(state.queuedAt == state.createdAt)
            assertTrue((state.startedAt ?: 0L) >= state.queuedAt)
            assertTrue((state.finishedAt ?: 0L) >= (state.startedAt ?: 0L))
        } finally {
            scope.cancel()
        }
    }
}
