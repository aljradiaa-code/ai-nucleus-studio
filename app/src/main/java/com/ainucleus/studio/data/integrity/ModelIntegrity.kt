package com.ainucleus.studio.data.integrity

import com.ainucleus.studio.data.db.entity.ModelEntity
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.security.MessageDigest

enum class HealthStatus(val labelAr: String) {
    HEALTHY("سليم"),
    WARNING("تحذير"),
    CORRUPTED("تالف"),
    MISSING("مفقود"),
    UNVERIFIED("غير متحقق")
}

data class IntegrityIssue(val code: String, val messageAr: String, val critical: Boolean)

/** نتيجة فحص ملف نموذج واحد بمعزل عن قاعدة البيانات (تُستخدم للنماذج والمرشحين معاً). */
data class ModelHealthReport(
    val modelId: Long,
    val status: HealthStatus,
    val issues: List<IntegrityIssue>,
    val fileSize: Long?,
    val expectedSizeBytes: Long,
    val sha256Expected: String?,
    val sha256Actual: String?,
    val hashChecked: Boolean,
    val ggufOk: Boolean?,
    val ggufInfo: GgufInspector.GgufInfo?,
    val checkedAt: Long
) {
    val loadable: Boolean get() = status == HealthStatus.HEALTHY || status == HealthStatus.WARNING
    val criticalIssues: List<IntegrityIssue> get() = issues.filter { it.critical }

    fun summaryAr(): String = when (status) {
        HealthStatus.HEALTHY -> buildString {
            append("سليم")
            if (!hashChecked) append(" (فحص سريع)")
            ggufInfo?.let { append(" — ").append(it.summaryAr()) }
        }
        HealthStatus.WARNING -> "تحذير: " + issues.joinToString("؛ ") { it.messageAr }
        HealthStatus.CORRUPTED -> "تالف: " + issues.joinToString("؛ ") { it.messageAr }
        HealthStatus.MISSING -> "مفقود: " + issues.joinToString("؛ ") { it.messageAr }
        HealthStatus.UNVERIFIED -> "غير متحقق: " + issues.joinToString("؛ ") { it.messageAr }.trimEnd(':', ' ')
    }
}

data class FileProbe(
    val exists: Boolean,
    val size: Long = 0L,
    val sha256: String? = null,
    val gguf: GgufInspector.GgufInspection? = null
)

data class FileCheckResult(
    val ok: Boolean,
    val issues: List<IntegrityIssue>,
    val sha256: String?,
    val ggufInfo: GgufInspector.GgufInfo?,
    val fileSize: Long? = null
) {
    val messageAr: String get() = issues.filter { it.critical }.joinToString("؛ ") { it.messageAr }.ifBlank { "سليم" }
}

/**
 * منطق سلامة النماذج النقي:
 *  - حالة النموذج في قاعدة البيانات (verified/corrupted/...) + وجود الملف وحجمه.
 *  - بصمة SHA-256: المتوقعة من المصدر إن وُجدت، وإلا البصمة المرجعية المحفوظة وقت التنزيل/الاستيراد.
 *    (إن لم توجد أي بصمة مرجعية تُحفظ البصمة الحالية كخط أساس أول TOFU مع إشعار معلوماتي.)
 *  - بنية GGUF (توقيع/إصدار/عدم بتر) عبر [GgufInspector].
 * أي مشكلة حرجة (تالف/مفقود/بصمة غير مطابقة/GGUF غير صالح) تمنع التحميل.
 */
object ModelIntegrity {
    const val MIN_MODEL_BYTES = 1024L

    fun check(model: ModelEntity, probe: FileProbe, now: Long = System.currentTimeMillis()): ModelHealthReport {
        val issues = mutableListOf<IntegrityIssue>()
        val dbStatus = model.status

        fun report(status: HealthStatus) = ModelHealthReport(
            modelId = model.id,
            status = status,
            issues = issues.toList(),
            fileSize = if (probe.exists) probe.size else null,
            expectedSizeBytes = model.expectedSizeBytes,
            sha256Expected = (model.sha256Expected ?: model.sha256Actual)?.takeIf { it.isNotBlank() },
            sha256Actual = probe.sha256 ?: model.sha256Actual,
            hashChecked = probe.sha256 != null,
            ggufOk = probe.gguf?.ok,
            ggufInfo = probe.gguf?.info,
            checkedAt = now
        )

        // نموذج لم يُتحقق منه بعد (قيد التنزيل/متوقف/خطأ تنزيل) — لا يُحمَّل ولا يُصنَّف تالفاً.
        if (dbStatus != "verified" && dbStatus != "corrupted" && dbStatus != "missing") {
            issues += IntegrityIssue("NOT_VERIFIED", "النموذج لم يكتمل تنزيله/التحقق منه (الحالة: $dbStatus)", true)
            return report(HealthStatus.UNVERIFIED)
        }

        if (model.filePath.isBlank()) {
            issues += IntegrityIssue("EMPTY_PATH", "مسار الملف فارغ — لم يُثبَّت النموذج بعد", true)
            return report(HealthStatus.MISSING)
        }
        if (!probe.exists) {
            issues += IntegrityIssue("FILE_MISSING", "ملف النموذج مفقود من التخزين (${model.filePath})", true)
            return report(HealthStatus.MISSING)
        }
        if (probe.size < MIN_MODEL_BYTES) {
            issues += IntegrityIssue("FILE_TOO_SMALL", "حجم الملف ${probe.size} بايت أصغر من الحد الأدنى — الملف تالف/فارغ", true)
        }
        if (model.expectedSizeBytes > 0 && probe.size != model.expectedSizeBytes) {
            issues += IntegrityIssue(
                "SIZE_MISMATCH",
                "حجم الملف (${probe.size} بايت) لا يطابق الحجم المتوقع (${model.expectedSizeBytes} بايت)",
                true
            )
        }

        val baseline = (model.sha256Expected ?: model.sha256Actual)?.takeIf { it.isNotBlank() }
        if (probe.sha256 != null) {
            if (baseline != null) {
                if (!probe.sha256.equals(baseline, ignoreCase = true)) {
                    issues += IntegrityIssue(
                        "HASH_MISMATCH",
                        "بصمة SHA-256 غير مطابقة — الملف تغيّر أو تلف (المتوقع ${baseline.take(12)}…، الفعلي ${probe.sha256.take(12)}…)",
                        true
                    )
                }
            } else {
                issues += IntegrityIssue(
                    "HASH_BASELINE_RECORDED",
                    "لا توجد بصمة مرجعية سابقة — حُفظت البصمة الحالية كخط أساس أول",
                    false
                )
            }
        } else if (baseline == null) {
            issues += IntegrityIssue(
                "NO_HASH_BASELINE",
                "لا توجد بصمة SHA-256 مرجعية — شغّل «تحقق» لحفظ خط أساس",
                false
            )
        }

        if (probe.gguf != null) {
            if (!probe.gguf.ok) {
                issues += IntegrityIssue("GGUF_INVALID", "ملف GGUF غير صالح — ${probe.gguf.messageAr ?: probe.gguf.errorCode?.labelAr}", true)
            } else {
                val info = probe.gguf.info
                if (info != null && info.tensorCount <= 0) {
                    issues += IntegrityIssue("GGUF_NO_TENSORS", "ترويسة GGUF سليمة لكن الملف لا يحتوي أي موترات", true)
                }
            }
        } else {
            issues += IntegrityIssue(
                "GGUF_NOT_CHECKED",
                "لم تُفحص ترويسة GGUF بعد — شغّل «تحقق» للتحقق من البنية",
                false
            )
        }

        val status = when {
            issues.any { it.critical } && issues.any { it.code == "FILE_MISSING" || it.code == "EMPTY_PATH" } -> HealthStatus.MISSING
            issues.any { it.critical } -> HealthStatus.CORRUPTED
            issues.isNotEmpty() -> HealthStatus.WARNING
            else -> HealthStatus.HEALTHY
        }
        return report(status)
    }

    /** فحص ملف مستقل (مرشح/إصدار) مقابل بصمة متوقعة وحجم اختياري. */
    fun checkFile(
        expectedSha256: String?,
        expectedSizeBytes: Long?,
        probe: FileProbe
    ): FileCheckResult {
        val issues = mutableListOf<IntegrityIssue>()
        if (!probe.exists) {
            issues += IntegrityIssue("FILE_MISSING", "الملف مفقود", true)
            return FileCheckResult(false, issues, probe.sha256, probe.gguf?.info, null)
        }
        if (probe.size < MIN_MODEL_BYTES) {
            issues += IntegrityIssue("FILE_TOO_SMALL", "حجم الملف ${probe.size} بايت أصغر من الحد الأدنى", true)
        }
        if (expectedSizeBytes != null && expectedSizeBytes > 0 && probe.size != expectedSizeBytes) {
            issues += IntegrityIssue("SIZE_MISMATCH", "حجم الملف (${probe.size}) لا يطابق المتوقع ($expectedSizeBytes)", true)
        }
        val expected = expectedSha256?.takeIf { it.isNotBlank() }
        if (expected != null) {
            if (probe.sha256 == null) {
                issues += IntegrityIssue("HASH_NOT_COMPUTED", "لم تُحسب بصمة SHA-256 للملف", true)
            } else if (!probe.sha256.equals(expected, ignoreCase = true)) {
                issues += IntegrityIssue("HASH_MISMATCH", "بصمة SHA-256 غير مطابقة للملف المتوقع", true)
            }
        }
        if (probe.gguf != null) {
            if (!probe.gguf.ok) {
                issues += IntegrityIssue("GGUF_INVALID", "ملف GGUF غير صالح — ${probe.gguf.messageAr ?: probe.gguf.errorCode?.labelAr}", true)
            } else if ((probe.gguf.info?.tensorCount ?: 0) <= 0) {
                issues += IntegrityIssue("GGUF_NO_TENSORS", "ملف GGUF بلا موترات", true)
            }
        }
        return FileCheckResult(issues.none { it.critical }, issues, probe.sha256, probe.gguf?.info, probe.size)
    }

    fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    fun sha256Hex(input: InputStream, totalBytes: Long = -1L, onProgress: ((Float) -> Unit)? = null): String {
        val md = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(64 * 1024)
        var readTotal = 0L
        var lastReported = 0L
        while (true) {
            val n = input.read(buf)
            if (n <= 0) break
            md.update(buf, 0, n)
            readTotal += n
            if (onProgress != null && totalBytes > 0 && readTotal - lastReported >= 4L * 1024 * 1024) {
                lastReported = readTotal
                onProgress((readTotal.toFloat() / totalBytes).coerceIn(0f, 1f))
            }
        }
        onProgress?.invoke(1f)
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    fun sha256Hex(file: File, onProgress: ((Float) -> Unit)? = null): String {
        val total = file.length()
        return FileInputStream(file).use { fis -> sha256Hex(fis, total, onProgress) }
    }
}
