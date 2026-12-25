package com.ainucleus.studio.data.diagnostics

import android.os.Build
import android.os.StatFs
import com.ainucleus.studio.AIApplication
import com.ainucleus.studio.BuildConfig
import com.ainucleus.studio.core.inference.InferenceGateway
import com.ainucleus.studio.core.inference.InferencePriority
import com.ainucleus.studio.core.jobs.JobManager
import com.ainucleus.studio.core.jobs.JobStatus
import com.ainucleus.studio.data.integrity.ModelIntegrityService
import com.ainucleus.studio.data.model.ModelRepository
import com.ainucleus.studio.data.pipeline.LearningPipelineService
import com.ainucleus.studio.data.settings.SettingsRepository
import com.ainucleus.studio.engine.native_.NativeLlama
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * خدمة التشخيص: تجمع لقطة شاملة عن الجهاز والمحرك والنموذج النشط وسلامة النماذج
 * والتخزين وقاعدة البيانات وإحصائيات بوابة الاستدلال والمهام وسجل الأعطال ومسار التعلّم،
 * ثم تمرّرها للمنطق النقي [DiagnosticsEvaluator] لتوليد الفحوصات وتقرير عربي قابل للمشاركة.
 * لا يتضمن التقرير أي مفاتيح API — فقط هل المفتاح مضبوط أم لا.
 */
class DiagnosticsService(
    private val app: AIApplication,
    private val modelRepo: ModelRepository,
    private val integrity: ModelIntegrityService,
    private val inference: InferenceGateway,
    private val jobManager: JobManager,
    private val settings: SettingsRepository,
    private val pipelineService: LearningPipelineService
) {

    suspend fun run(deepProbe: Boolean = false, onStage: (String) -> Unit = {}): DiagnosticsReport = withContext(Dispatchers.IO) {
        onStage("جمع معلومات النظام…")
        val now = System.currentTimeMillis()

        val am = app.getSystemService(android.content.Context.ACTIVITY_SERVICE) as? android.app.ActivityManager
        val mi = android.app.ActivityManager.MemoryInfo()
        am?.getMemoryInfo(mi)

        onStage("فحص النماذج وترويسات GGUF…")
        val models = app.database.modelDao().getAll()
        val healthPairs = models.map { it to integrity.lightCheck(it) }
        val summaries = healthPairs.map { (m, r) ->
            ModelHealthSummary(
                id = m.id,
                name = m.name,
                version = m.version,
                dbStatus = m.status,
                healthStatus = r.status,
                issues = r.issues.map { it.messageAr },
                loadable = r.loadable,
                fileSizeBytes = r.fileSize,
                sha256Short = (r.sha256Actual ?: r.sha256Expected)?.take(16),
                hashChecked = r.hashChecked,
                gguf = r.ggufInfo,
                lastVerifiedAt = m.lastVerifiedAt
            )
        }
        val activeSummary = models.firstOrNull { it.isActive }?.let { active -> summaries.firstOrNull { it.id == active.id } }

        onStage("فحص التخزين…")
        val modelsDir = File(app.filesDir, "models")
        val dirFiles = modelsDir.listFiles()?.filter { it.isFile } ?: emptyList()
        val referenced = buildSet {
            models.forEach { m -> if (m.filePath.isNotBlank()) add(File(m.filePath).canonicalPath) }
            runCatching { app.database.versionDao().getAll() }.getOrDefault(emptyList()).forEach { v ->
                v.filePath?.takeIf { it.isNotBlank() }?.let { add(File(it).canonicalPath) }
            }
        }
        val partial = dirFiles.filter { it.name.endsWith(".part") }.map { "${it.name} (${formatBytesAr(it.length())})" }
        val orphans = dirFiles
            .filter { it.name.endsWith(".gguf") && runCatching { it.canonicalPath }.getOrNull() !in referenced }
            .map { "${it.name} (${formatBytesAr(it.length())})" }
        val storage = try {
            val stat = StatFs(app.filesDir.absolutePath)
            StorageSnapshot(
                freeBytes = stat.availableBytes,
                totalBytes = stat.totalBytes,
                modelsDirBytes = dirFiles.sumOf { it.length() },
                fileCount = dirFiles.size,
                partialFiles = partial,
                orphanFiles = orphans
            )
        } catch (_: Throwable) {
            StorageSnapshot(0L, 0L, dirFiles.sumOf { it.length() }, dirFiles.size, partial, orphans)
        }

        onStage("قراءة قاعدة البيانات والمهام…")
        val db = DbSnapshot(
            models = runCatching { app.database.modelDao().countAll() }.getOrDefault(models.size),
            verifiedModels = runCatching { app.database.modelDao().countVerified() }.getOrDefault(0),
            candidates = runCatching { app.database.versionDao().countCandidates() }.getOrDefault(0),
            datasets = runCatching { app.database.trainingDao().countAllDatasets() }.getOrDefault(0),
            trainingExamples = runCatching { app.database.trainingDao().countAllExamples() }.getOrDefault(0),
            evaluations = runCatching { app.database.evalDao().countAll() }.getOrDefault(0),
            evolutionLogs = runCatching { app.database.evolutionDao().countAll() }.getOrDefault(0),
            openWeaknesses = runCatching { app.database.evolutionDao().countOpenWeaknesses() }.getOrDefault(0)
        )

        val jobValues = jobManager.jobs.value.values
        val activeJobs = jobValues.filter { it.isActive }.map { j ->
            val p = j.progress?.let { " (${(it * 100).toInt()}%)" } ?: ""
            "${j.kind.labelAr}: ${j.message}$p"
        }
        val failedJobs = jobValues.filter { it.status == JobStatus.FAILED }
            .sortedByDescending { it.finishedAt ?: it.createdAt }
            .take(5)
            .map { j -> "${j.kind.labelAr}: ${j.error ?: j.message}" }

        val crashLogs = listOf("crash_java.log", "crash_native.log").mapNotNull { name ->
            val f = File(app.filesDir, name)
            if (!f.exists() || !f.isFile) null else CrashLogInfo(
                name = name,
                sizeBytes = f.length(),
                entries = countCrashEntries(f),
                lastModified = f.lastModified()
            )
        }

        val metrics = inference.metrics.value
        val total = metrics.size
        val success = metrics.count { it.success }
        val inferenceStats = InferenceStats(
            totalRequests = total,
            successRate = if (total > 0) success.toFloat() / total else 1f,
            avgWaitMs = if (total > 0) metrics.sumOf { it.waitMs } / total else 0L,
            maxWaitMs = metrics.maxOfOrNull { it.waitMs } ?: 0L,
            avgRunMsByOperation = metrics.groupBy { it.operation.name }
                .mapValues { (_, list) -> list.sumOf { it.runMs } / list.size.coerceAtLeast(1) },
            recentFailures = metrics.filter { !it.success }.take(5).map { "${it.operation}: ${it.error ?: "خطأ"}" },
            queued = inference.queuedCount
        )

        val pipelineState = pipelineService.state.value
        val probeResult = if (deepProbe) runDeepProbe(onStage) else null

        val settingsSnapshot = SettingsSnapshot(
            contextLength = settings.contextLength,
            threadCount = settings.threadCount,
            temperature = settings.temperature,
            ragTopK = settings.ragTopK,
            ragEnabled = settings.ragEnabled,
            minAccuracyGate = settings.minAccuracyGate,
            autoPromoteModel = settings.autoPromoteModel,
            verifyModelBeforeLoad = settings.verifyModelBeforeLoad,
            teacherKeyConfigured = settings.teacherApiKey.isNotBlank(),
            twelveDataKeyConfigured = settings.twelveDataApiKey.isNotBlank()
        )

        val snapshot = DiagnosticsSnapshot(
            generatedAt = now,
            appVersion = BuildConfig.VERSION_NAME,
            versionCode = BuildConfig.VERSION_CODE,
            deviceManufacturer = Build.MANUFACTURER ?: "غير معروف",
            deviceModel = Build.MODEL ?: "غير معروف",
            androidVersion = Build.VERSION.RELEASE ?: "?",
            abi = Build.SUPPORTED_ABIS?.firstOrNull() ?: "?",
            cpuCores = Runtime.getRuntime().availableProcessors(),
            totalRamBytes = mi.totalMem,
            availRamBytes = mi.availMem,
            nativeAvailable = NativeLlama.isAvailable(),
            nativeError = NativeLlama.nativeError(),
            engineLoaded = inference.isLoaded,
            engineBackend = inference.backendName,
            enginePath = if (inference.isLoaded) models.firstOrNull { it.isActive }?.filePath else null,
            engineMemoryMB = inference.memoryMB,
            activeModel = activeSummary,
            models = summaries,
            settings = settingsSnapshot,
            inference = inferenceStats,
            storage = storage,
            db = db,
            activeJobs = activeJobs,
            recentFailedJobs = failedJobs,
            crashLogs = crashLogs,
            pipelineStage = pipelineState?.stage?.name,
            pipelineMessage = pipelineState?.message,
            pipelineWaiting = pipelineState?.isWaitingForCandidate ?: false,
            deepProbe = probeResult
        )

        onStage("تقييم الفحوصات وصياغة التقرير…")
        val checks = DiagnosticsEvaluator.evaluate(snapshot)
        val overall = DiagnosticsFormatter.overall(checks)
        val text = DiagnosticsFormatter.format(snapshot, checks, overall)
        try {
            File(app.filesDir, "diagnostics_report.txt").writeText(text)
        } catch (_: Exception) {
        }
        DiagnosticsReport(generatedAt = now, snapshot = snapshot, checks = checks, overall = overall, text = text)
    }

    private suspend fun runDeepProbe(onStage: (String) -> Unit): DeepProbeResult {
        if (!inference.isLoaded) {
            return DeepProbeResult(
                attempted = true, tokenizeOk = false, tokens = null,
                embedOk = false, embedDim = null, generateOk = false,
                generatedPreview = null, latencyMs = 0L, error = "المحرك غير محمّل"
            )
        }
        onStage("الفحص العميق: الترميز والتمثيلات…")
        val tokens = try {
            inference.countTokens("تشخيص المحرك المحلي", InferencePriority.EVALUATION)
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            null
        }
        val emb = try {
            inference.embed("اختبار تشخيصي", InferencePriority.EVALUATION)
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            null
        }
        onStage("الفحص العميق: توليد تجريبي…")
        val started = System.currentTimeMillis()
        var generated: String? = null
        var error: String? = null
        try {
            generated = inference.generate(
                prompt = "اكتب كلمة: تم",
                maxTokens = 8,
                temperature = 0f,
                priority = InferencePriority.CONTROL
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            error = t.message ?: t.javaClass.simpleName
        }
        val latency = System.currentTimeMillis() - started
        val cleaned = generated?.trim().orEmpty()
        val badMarkers = listOf("[خطأ", "[النموذج غير محمّل", "[رد رمزي", "[native not available]")
        val generateOk = cleaned.isNotBlank() && badMarkers.none { cleaned.contains(it) }
        if (!generateOk && error == null) error = cleaned.ifBlank { "مخرجات فارغة" }
        return DeepProbeResult(
            attempted = true,
            tokenizeOk = tokens != null && tokens > 0,
            tokens = tokens,
            embedOk = emb != null && emb.isNotEmpty(),
            embedDim = emb?.size,
            generateOk = generateOk,
            generatedPreview = cleaned.take(80).takeIf { it.isNotBlank() },
            latencyMs = latency,
            error = error
        )
    }

    private fun countCrashEntries(file: File): Int = try {
        val text = file.inputStream().buffered().use { input ->
            val bytes = input.readNBytes(2 * 1024 * 1024)
            String(bytes, Charsets.UTF_8)
        }
        val markers = Regex("===== (JAVA|NATIVE) CRASH").findAll(text).count()
        if (markers > 0) markers else if (text.isNotBlank()) 1 else 0
    } catch (_: Throwable) {
        if (file.length() > 0) 1 else 0
    }
}
