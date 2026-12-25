package com.ainucleus.studio.data.integrity

import com.ainucleus.studio.AIApplication
import com.ainucleus.studio.data.db.entity.EvolutionLogEntity
import com.ainucleus.studio.data.db.entity.ModelEntity
import com.ainucleus.studio.data.db.entity.ModelVersionEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * خدمة سلامة النماذج: تفحص الملف فعلياً (SHA-256 + ترويسة GGUF) وتزامن النتيجة مع قاعدة البيانات،
 * وتحفظ ذاكرة مؤقتة لحقائق الملف (بصمة + GGUF) مرتبطة بالحجم ووقت التعديل حتى لا يُعاد حساب
 * البصمة عند كل تحميل داخل الجلسة نفسها — أي تغيّر في الملف يُبطل الذاكرة تلقائياً.
 */
class ModelIntegrityService(private val app: AIApplication) {

    private data class CachedFacts(
        val size: Long,
        val lastModified: Long,
        val sha256: String,
        val gguf: GgufInspector.GgufInspection
    )

    private val factsCache = ConcurrentHashMap<String, CachedFacts>()

    /**
     * فحص كامل: SHA-256 + بنية GGUF.
     * @param useCache إن true يُعاد استخدام البصمة المحسوبة سابقاً إن لم يتغير الحجم/وقت التعديل.
     * @param persist يحدّث حالة النموذج/بصمته/رسالة الخطأ في قاعدة البيانات.
     * @param logEvent يسجّل حدث فحص في سجل التطور حتى لو لم تتغير الحالة.
     */
    suspend fun verify(
        model: ModelEntity,
        useCache: Boolean = false,
        persist: Boolean = true,
        logEvent: Boolean = false,
        onProgress: ((Float) -> Unit)? = null
    ): ModelHealthReport = withContext(Dispatchers.IO) {
        val report = evaluate(model, useCache, onProgress)
        if (persist) persistReport(model, report, logEvent)
        report
    }

    /** فحص سريع للعرض: بنية GGUF + الحجم/الوجود، دون إعادة حساب SHA-256 (إلا إن كانت محسوبة في الذاكرة). */
    fun lightCheck(model: ModelEntity): ModelHealthReport {
        val now = System.currentTimeMillis()
        if (model.status != "verified" && model.status != "corrupted" && model.status != "missing") {
            return ModelIntegrity.check(model, FileProbe(false), now)
        }
        if (model.filePath.isBlank()) return ModelIntegrity.check(model, FileProbe(false), now)
        val file = File(model.filePath)
        if (!file.exists() || !file.isFile) return ModelIntegrity.check(model, FileProbe(false), now)
        val cached = factsCache[file.absolutePath]?.takeIf { it.size == file.length() && it.lastModified == file.lastModified() }
        val gguf = cached?.gguf ?: GgufInspector.inspect(file)
        val probe = FileProbe(
            exists = true,
            size = file.length(),
            sha256 = cached?.sha256,
            gguf = gguf
        )
        return ModelIntegrity.check(model, probe, now)
    }

    /** فحص ملف مرشح/إصدار مستقل مقابل بصمته المسجلة (يُستدعى قبل تحميل المرشح للتقويم والترقية). */
    suspend fun verifyVersionFile(
        version: ModelVersionEntity,
        onProgress: ((Float) -> Unit)? = null
    ): FileCheckResult = withContext(Dispatchers.IO) {
        val path = version.filePath
        if (path.isNullOrBlank()) {
            return@withContext FileCheckResult(
                false,
                listOf(IntegrityIssue("EMPTY_PATH", "ملف المرشح غير مسجل", true)),
                null,
                null
            )
        }
        val result = verifyFile(path, version.sha256, version.sizeBytes.takeIf { it > 0 }, onProgress)
        if (version.id > 0) {
            val updated = version.copy(
                sizeBytes = result.fileSize ?: version.sizeBytes,
                lastVerifiedAt = System.currentTimeMillis()
            )
            if (updated != version) runCatching { app.database.versionDao().update(updated) }
        }
        result
    }

    suspend fun verifyFile(
        path: String,
        expectedSha256: String?,
        expectedSizeBytes: Long? = null,
        onProgress: ((Float) -> Unit)? = null
    ): FileCheckResult = withContext(Dispatchers.IO) {
        val file = File(path)
        if (!file.exists() || !file.isFile) {
            return@withContext FileCheckResult(
                false,
                listOf(IntegrityIssue("FILE_MISSING", "الملف مفقود: $path", true)),
                null,
                null
            )
        }
        val sha = try {
            ModelIntegrity.sha256Hex(file) { onProgress?.invoke(it) }
        } catch (e: Exception) {
            return@withContext FileCheckResult(
                false,
                listOf(IntegrityIssue("HASH_ERROR", "تعذّر حساب البصمة: ${e.message ?: e.javaClass.simpleName}", true)),
                null,
                null
            )
        }
        val gguf = GgufInspector.inspect(file)
        ModelIntegrity.checkFile(expectedSha256, expectedSizeBytes, FileProbe(true, file.length(), sha, gguf))
    }

    /** يُبطل ذاكرة ملف (مثلاً بعد استبدال/حذف النموذج). */
    fun invalidate(path: String) {
        factsCache.remove(File(path).absolutePath)
    }

    fun invalidateAll() {
        factsCache.clear()
    }

    private fun evaluate(
        model: ModelEntity,
        useCache: Boolean,
        onProgress: ((Float) -> Unit)?
    ): ModelHealthReport {
        val now = System.currentTimeMillis()
        if (model.status != "verified" && model.status != "corrupted" && model.status != "missing") {
            return ModelIntegrity.check(model, FileProbe(false), now)
        }
        if (model.filePath.isBlank()) return ModelIntegrity.check(model, FileProbe(false), now)
        val file = File(model.filePath)
        if (!file.exists() || !file.isFile) return ModelIntegrity.check(model, FileProbe(false), now)

        val abs = file.absolutePath
        val size = file.length()
        val mtime = file.lastModified()
        val cached = factsCache[abs]?.takeIf { it.size == size && it.lastModified == mtime }
        val facts = if (useCache && cached != null) {
            onProgress?.invoke(1f)
            cached
        } else {
            computeFacts(file, abs, size, mtime, onProgress)
        }
        return ModelIntegrity.check(
            model,
            FileProbe(exists = true, size = facts.size, sha256 = facts.sha256, gguf = facts.gguf),
            now
        )
    }

    private fun computeFacts(
        file: File,
        abs: String,
        size: Long,
        mtime: Long,
        onProgress: ((Float) -> Unit)?
    ): CachedFacts {
        val sha = ModelIntegrity.sha256Hex(file) { frac -> onProgress?.invoke(frac * 0.95f) }
        val gguf = GgufInspector.inspect(file)
        onProgress?.invoke(1f)
        val facts = CachedFacts(size = size, lastModified = mtime, sha256 = sha, gguf = gguf)
        factsCache[abs] = facts
        return facts
    }

    private suspend fun persistReport(model: ModelEntity, report: ModelHealthReport, logAlways: Boolean) {
        val dao = app.database.modelDao()
        val current = dao.getById(model.id) ?: return
        val newStatus = when (report.status) {
            HealthStatus.CORRUPTED -> "corrupted"
            HealthStatus.MISSING -> "missing"
            HealthStatus.HEALTHY, HealthStatus.WARNING -> when (current.status) {
                "verified", "corrupted", "missing" -> "verified"
                else -> current.status
            }
            HealthStatus.UNVERIFIED -> current.status
        }
        val newSha = report.sha256Actual?.takeIf { it.isNotBlank() } ?: current.sha256Actual
        val newErr = if (report.status == HealthStatus.CORRUPTED || report.status == HealthStatus.MISSING) {
            report.issues.filter { it.critical }.joinToString("؛ ") { it.messageAr }.takeIf { it.isNotBlank() }
        } else null
        val newVerifiedAt = if (report.status == HealthStatus.UNVERIFIED) current.lastVerifiedAt else report.checkedAt
        val changed = newStatus != current.status || newSha != current.sha256Actual ||
            newErr != current.errorMessage || newVerifiedAt != current.lastVerifiedAt
        if (changed) {
            dao.update(
                current.copy(
                    status = newStatus,
                    sha256Actual = newSha,
                    errorMessage = newErr,
                    lastVerifiedAt = newVerifiedAt,
                    updatedAt = report.checkedAt
                )
            )
        }
        if (changed || logAlways) {
            try {
                val severity = when (report.status) {
                    HealthStatus.HEALTHY -> "success"
                    HealthStatus.WARNING -> "warning"
                    HealthStatus.CORRUPTED, HealthStatus.MISSING -> "error"
                    HealthStatus.UNVERIFIED -> "info"
                }
                val title = when (report.status) {
                    HealthStatus.HEALTHY -> "فحص سلامة ${current.name} — سليم"
                    HealthStatus.WARNING -> "فحص سلامة ${current.name} — تحذير"
                    HealthStatus.CORRUPTED -> "فحص سلامة ${current.name} — تالف"
                    HealthStatus.MISSING -> "فحص سلامة ${current.name} — مفقود"
                    HealthStatus.UNVERIFIED -> "فحص سلامة ${current.name} — غير متحقق"
                }
                val desc = buildString {
                    append(report.summaryAr())
                    report.sha256Actual?.let { append(" — SHA-256: ${it.take(16)}…") }
                }
                app.database.evolutionDao().insert(
                    EvolutionLogEntity(
                        modelId = model.id,
                        eventType = "model_integrity_check",
                        title = title,
                        description = desc.take(900),
                        severity = severity
                    )
                )
            } catch (_: Exception) {
                // سجل التطور ليس حرجاً لنجاح الفحص
            }
        }
    }
}
