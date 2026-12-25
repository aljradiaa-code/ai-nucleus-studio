package com.ainucleus.studio.data.diagnostics

import com.ainucleus.studio.data.integrity.GgufInspector
import com.ainucleus.studio.data.integrity.HealthStatus
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.max

enum class DiagSeverity(val labelAr: String, val glyph: String) {
    OK("سليم", "✓"),
    INFO("معلومة", "ℹ"),
    WARN("تحذير", "!"),
    ERROR("خطأ", "✗")
}

data class DiagCheck(
    val id: String,
    val titleAr: String,
    val severity: DiagSeverity,
    val summary: String,
    val details: List<String> = emptyList(),
    val suggestion: String? = null
)

data class SettingsSnapshot(
    val contextLength: Int,
    val threadCount: Int,
    val temperature: Float,
    val ragTopK: Int,
    val ragEnabled: Boolean,
    val minAccuracyGate: Float,
    val autoPromoteModel: Boolean,
    val verifyModelBeforeLoad: Boolean,
    val teacherKeyConfigured: Boolean,
    val twelveDataKeyConfigured: Boolean
)

data class InferenceStats(
    val totalRequests: Int,
    val successRate: Float,
    val avgWaitMs: Long,
    val maxWaitMs: Long,
    val avgRunMsByOperation: Map<String, Long>,
    val recentFailures: List<String>,
    val queued: Int
)

data class ModelHealthSummary(
    val id: Long,
    val name: String,
    val version: String,
    val dbStatus: String,
    val healthStatus: HealthStatus,
    val issues: List<String>,
    val loadable: Boolean,
    val fileSizeBytes: Long?,
    val sha256Short: String?,
    val hashChecked: Boolean,
    val gguf: GgufInspector.GgufInfo?,
    val lastVerifiedAt: Long = 0L
) {
    val labelAr: String get() = healthStatus.labelAr
    fun summaryAr(): String = buildString {
        append(name).append(' ').append(version).append(" — ").append(labelAr)
        if (healthStatus == HealthStatus.HEALTHY && !hashChecked) append(" (فحص سريع)")
        gguf?.let { append(" — ").append(it.summaryAr()) }
        if (lastVerifiedAt > 0) append(" — آخر فحص ").append(SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date(lastVerifiedAt)))
        if (issues.isNotEmpty()) append(" — ").append(issues.joinToString("؛ "))
    }
}

data class StorageSnapshot(
    val freeBytes: Long,
    val totalBytes: Long,
    val modelsDirBytes: Long,
    val fileCount: Int,
    val partialFiles: List<String>,
    val orphanFiles: List<String>
)

data class DbSnapshot(
    val models: Int,
    val verifiedModels: Int,
    val candidates: Int,
    val datasets: Int,
    val trainingExamples: Int,
    val evaluations: Int,
    val evolutionLogs: Int,
    val openWeaknesses: Int
)

data class CrashLogInfo(
    val name: String,
    val sizeBytes: Long,
    val entries: Int,
    val lastModified: Long
)

data class DeepProbeResult(
    val attempted: Boolean,
    val tokenizeOk: Boolean,
    val tokens: Int?,
    val embedOk: Boolean,
    val embedDim: Int?,
    val generateOk: Boolean,
    val generatedPreview: String?,
    val latencyMs: Long,
    val error: String? = null
)

data class DiagnosticsSnapshot(
    val generatedAt: Long,
    val appVersion: String,
    val versionCode: Int,
    val deviceManufacturer: String,
    val deviceModel: String,
    val androidVersion: String,
    val abi: String,
    val cpuCores: Int,
    val totalRamBytes: Long,
    val availRamBytes: Long,
    val nativeAvailable: Boolean,
    val nativeError: String?,
    val engineLoaded: Boolean,
    val engineBackend: String,
    val enginePath: String?,
    val engineMemoryMB: Long,
    val activeModel: ModelHealthSummary?,
    val models: List<ModelHealthSummary>,
    val settings: SettingsSnapshot,
    val inference: InferenceStats,
    val storage: StorageSnapshot,
    val db: DbSnapshot,
    val activeJobs: List<String>,
    val recentFailedJobs: List<String>,
    val crashLogs: List<CrashLogInfo>,
    val pipelineStage: String?,
    val pipelineMessage: String?,
    val pipelineWaiting: Boolean,
    val deepProbe: DeepProbeResult? = null
)

data class DiagnosticsReport(
    val generatedAt: Long,
    val snapshot: DiagnosticsSnapshot,
    val checks: List<DiagCheck>,
    val overall: DiagSeverity,
    val text: String
)

fun formatBytesAr(bytes: Long): String {
    if (bytes <= 0) return "0 MB"
    val mb = bytes / (1024.0 * 1024.0)
    return if (mb >= 1024.0) String.format(Locale.US, "%.2f GB", mb / 1024.0) else String.format(Locale.US, "%.1f MB", mb)
}

/** منطق التشخيص النقي: يحوّل لقطة حالة النظام إلى فحوصات مرتّبة حسب الخطورة. */
object DiagnosticsEvaluator {
    private const val MIN_FREE_STORAGE_BYTES = 200L * 1024 * 1024
    private const val EXTRA_LOAD_RAM_BYTES = 400L * 1024 * 1024

    fun evaluate(s: DiagnosticsSnapshot): List<DiagCheck> {
        val checks = mutableListOf<DiagCheck>()

        // 1) المكتبة الأصلية
        checks += if (s.nativeAvailable) {
            DiagCheck("native", "المكتبة الأصلية (llama.cpp)", DiagSeverity.OK, "محمّلة — ${s.engineBackend}")
        } else {
            DiagCheck(
                "native", "المكتبة الأصلية (llama.cpp)", DiagSeverity.ERROR,
                "غير متوفرة — التطبيق يعمل بنمط احتياطي لا يولّد ردوداً حقيقية",
                details = listOfNotNull(s.nativeError?.takeIf { it.isNotBlank() }),
                suggestion = "تحقق من توافق معمارية المعالج (${s.abi}) وأعد تثبيت النسخة الصحيحة من التطبيق."
            )
        }

        // 2) المحرك
        checks += if (s.engineLoaded) {
            DiagCheck(
                "engine", "المحرك المحلي", DiagSeverity.OK,
                "محمّل — ${s.engineBackend} — ذاكرة ${s.engineMemoryMB}MB",
                details = listOfNotNull(s.enginePath?.takeIf { it.isNotBlank() }?.let { "المسار: $it" })
            )
        } else {
            DiagCheck(
                "engine", "المحرك المحلي", DiagSeverity.INFO,
                "غير محمّل حالياً",
                suggestion = "حمّل النموذج من ساحة النموذج لإجراء المحادثة والتقييم والاختبار العميق."
            )
        }

        // 3) النموذج النشط
        val active = s.activeModel
        checks += if (active == null) {
            DiagCheck(
                "active_model", "النموذج النشط", DiagSeverity.INFO,
                if (s.models.isEmpty()) "لا توجد نماذج مثبتة بعد" else "لا يوجد نموذج نشط بينما توجد ${s.models.size} نماذج",
                suggestion = if (s.models.isEmpty()) "نزّل نموذجاً من مكتبة النماذج (مثل Qwen2.5-0.5B)." else "فعّل نموذجاً من مكتبة النماذج."
            )
        } else {
            val sev = when (active.healthStatus) {
                HealthStatus.HEALTHY -> DiagSeverity.OK
                HealthStatus.WARNING -> DiagSeverity.WARN
                HealthStatus.CORRUPTED, HealthStatus.MISSING, HealthStatus.UNVERIFIED -> DiagSeverity.ERROR
            }
            DiagCheck(
                "active_model", "النموذج النشط", sev,
                active.summaryAr(),
                details = buildList {
                    active.fileSizeBytes?.let { add("الحجم: ${formatBytesAr(it)}") }
                    active.sha256Short?.let { add("SHA-256: $it…") }
                    add("البصمة: ${if (active.hashChecked) "مؤكدة في الفحص الأخير" else "لم تُعد حسابها في الفحص السريع"}") 
                    active.issues.forEach { add(it) }
                },
                suggestion = if (!active.loadable) "أعد تنزيل النموذج أو استورد ملف GGUF سليماً، ثم شغّل «فحص سلامة الجميع»." else null
            )
        }

        // 4) تزامن المحرك مع النموذج النشط
        checks += when {
            s.engineLoaded && (active == null || !active.loadable) -> DiagCheck(
                "engine_sync", "تزامن المحرك والنموذج", DiagSeverity.ERROR,
                "المحرك محمّل لكن النموذج النشط ${if (active == null) "غير محدد" else "غير سليم (${active.labelAr})"}",
                suggestion = "ألغِ تحميل المحرك من ساحة النموذج، أصلح النموذج، ثم أعد التحميل."
            )
            s.engineLoaded && active != null -> DiagCheck(
                "engine_sync", "تزامن المحرك والنموذج", DiagSeverity.OK,
                "المحرك متزامن مع النموذج النشط ${active.name} ${active.version}"
            )
            else -> DiagCheck(
                "engine_sync", "تزامن المحرك والنموذج", DiagSeverity.INFO,
                "المحرك غير محمّل — لا تعارض مع النموذج النشط"
            )
        }

        // 5) سلامة كل النماذج
        checks += evaluateModels(s.models)

        // 6) الذاكرة
        checks += evaluateMemory(s, active)

        // 7) التخزين
        checks += evaluateStorage(s, active)

        // 8) ملفات التنزيل الجزئية
        checks += if (s.storage.partialFiles.isEmpty()) {
            DiagCheck("partial_files", "ملفات التنزيل الجزئية", DiagSeverity.OK, "لا توجد ملفات جزئية غير مكتملة")
        } else {
            DiagCheck(
                "partial_files", "ملفات التنزيل الجزئية", DiagSeverity.WARN,
                "توجد ${s.storage.partialFiles.size} ملفات تنزيل غير مكتملة",
                details = s.storage.partialFiles.take(10),
                suggestion = "أكمل التنزيل من مكتبة النماذج (استئناف) أو احذف الملفات الجزئية إن لم تعد تلزم."
            )
        }

        // 9) ملفات نموذج غير مرتبطة بقاعدة البيانات
        checks += if (s.storage.orphanFiles.isEmpty()) {
            DiagCheck("orphan_files", "ملفات النماذج غير المرتبطة", DiagSeverity.OK, "لا توجد ملفات GGUF يتيمة")
        } else {
            DiagCheck(
                "orphan_files", "ملفات النماذج غير المرتبطة", DiagSeverity.WARN,
                "توجد ${s.storage.orphanFiles.size} ملفات GGUF غير مرتبطة بأي نموذج أو إصدار",
                details = s.storage.orphanFiles.take(10),
                suggestion = "راجع ملفات مجلد models واحذف غير المستخدم منها لتوفير المساحة."
            )
        }

        // 10) قاعدة البيانات
        val dbInfo = "نماذج ${s.db.models} (متحقق ${s.db.verifiedModels}) • مجموعات ${s.db.datasets} • أمثلة ${s.db.trainingExamples} • تقييمات ${s.db.evaluations} • مرشحات ${s.db.candidates} • سجلات ${s.db.evolutionLogs} • نقاط ضعف مفتوحة ${s.db.openWeaknesses}"
        checks += DiagCheck(
            "db", "قاعدة البيانات المحلية",
            if (s.db.models == 0 && s.db.datasets == 0) DiagSeverity.INFO else DiagSeverity.OK,
            if (s.db.models == 0 && s.db.datasets == 0) "قاعدة البيانات فارغة (لا بيانات بعد)" else "مقروءة وسليمة",
            details = listOf(dbInfo)
        )
        if (s.db.candidates > 0) {
            checks += DiagCheck(
                "candidates", "مرشحات بانتظار قرار", DiagSeverity.INFO,
                "يوجد ${s.db.candidates} مرشح لم يُعتمد أو يُرفض بعد",
                suggestion = "قيّم المرشح واعتمده أو ارفضه من تبويب «التصدير والاستيراد» في مختبر التدريب."
            )
        }

        // 11) الإعدادات
        checks += evaluateSettings(s.settings)
        checks += if (s.settings.verifyModelBeforeLoad) {
            DiagCheck("integrity_setting", "التحقق قبل التحميل", DiagSeverity.OK, "مفعّل — يُفحص SHA-256 وGGUF قبل كل تحميل")
        } else {
            DiagCheck(
                "integrity_setting", "التحقق قبل التحميل", DiagSeverity.WARN,
                "معطّل — يمكن تحميل ملف تالف دون كشفه مسبقاً",
                suggestion = "فعّل «التحقق من سلامة النموذج قبل التحميل» من الإعدادات."
            )
        }

        // 12) إحصائيات الاستدلال
        checks += evaluateInference(s.inference)

        // 13) المهام
        checks += evaluateJobs(s.activeJobs, s.recentFailedJobs)

        // 14) سجل الأعطال
        checks += evaluateCrashes(s.crashLogs)

        // 15) مسار التعلّم
        checks += evaluatePipeline(s)

        // 16) الفحص العميق
        s.deepProbe?.let { checks += evaluateDeepProbe(it) }

        return checks
    }

    private fun evaluateModels(models: List<ModelHealthSummary>): DiagCheck {
        if (models.isEmpty()) {
            return DiagCheck("models_integrity", "سلامة النماذج", DiagSeverity.INFO, "لا توجد نماذج مثبتة لفحصها")
        }
        val corrupt = models.count { it.healthStatus == HealthStatus.CORRUPTED || it.healthStatus == HealthStatus.MISSING }
        val warn = models.count { it.healthStatus == HealthStatus.WARNING || it.healthStatus == HealthStatus.UNVERIFIED }
        val healthy = models.count { it.healthStatus == HealthStatus.HEALTHY }
        val sev = if (corrupt > 0 || warn > 0) DiagSeverity.WARN else DiagSeverity.OK
        val summary = when {
            corrupt > 0 -> "$corrupt تالف/مفقود • $warn تحذير • $healthy سليم من أصل ${models.size}"
            warn > 0 -> "$warn تحذير • $healthy سليم من أصل ${models.size}"
            else -> "كل النماذج (${models.size}) سليمة"
        }
        return DiagCheck(
            "models_integrity", "سلامة النماذج", sev, summary,
            details = models.map { it.summaryAr() },
            suggestion = if (corrupt > 0 || warn > 0) "استخدم «فحص سلامة الجميع» من شاشة التشخيص أو مكتبة النماذج." else null
        )
    }

    private fun evaluateMemory(s: DiagnosticsSnapshot, active: ModelHealthSummary?): DiagCheck {
        val total = formatBytesAr(s.totalRamBytes)
        val avail = formatBytesAr(s.availRamBytes)
        val size = active?.fileSizeBytes ?: 0L
        if (size <= 0L) {
            return DiagCheck(
                "memory", "ذاكرة RAM", DiagSeverity.INFO,
                "المتاح $avail من $total — لا نموذج نشط معروف الحجم",
                details = listOf("عدد الأنوية: ${s.cpuCores}")
            )
        }
        val required = size + EXTRA_LOAD_RAM_BYTES
        return if (s.availRamBytes < required) {
            DiagCheck(
                "memory", "ذاكرة RAM", DiagSeverity.WARN,
                "الذاكرة المتاحة ($avail) أقل من المطلوب لتحميل النموذج النشط (${formatBytesAr(required)})",
                details = listOf("حجم النموذج: ${formatBytesAr(size)} + مساحة سياق ${formatBytesAr(EXTRA_LOAD_RAM_BYTES)}", "الإجمالي: $total"),
                suggestion = "أغلق التطبيقات الأخرى، استخدم نموذجاً أصغر، أو أعد تشغيل الهاتف لتحرير الذاكرة."
            )
        } else {
            DiagCheck(
                "memory", "ذاكرة RAM", DiagSeverity.OK,
                "الذاكرة كافية — المتاح $avail من $total (المطلوب ${formatBytesAr(required)})",
                details = listOf("عدد الأنوية: ${s.cpuCores}")
            )
        }
    }

    private fun evaluateStorage(s: DiagnosticsSnapshot, active: ModelHealthSummary?): DiagCheck {
        val free = s.storage.freeBytes
        val activeSize = active?.fileSizeBytes ?: 0L
        val details = listOf(
            "مساحة النماذج: ${formatBytesAr(s.storage.modelsDirBytes)} (${s.storage.fileCount} ملفاً)",
            "المتاح من التخزين: ${formatBytesAr(free)} من ${formatBytesAr(s.storage.totalBytes)}"
        )
        return when {
            free < MIN_FREE_STORAGE_BYTES -> DiagCheck(
                "storage", "مساحة التخزين", DiagSeverity.ERROR,
                "المساحة الحرة منخفضة جداً (${formatBytesAr(free)})",
                details = details,
                suggestion = "احذف نماذج أو مستندات غير مستخدمة لتفادي فشل التنزيل/التحميل."
            )
            activeSize > 0 && free < activeSize -> DiagCheck(
                "storage", "مساحة التخزين", DiagSeverity.WARN,
                "المساحة الحرة (${formatBytesAr(free)}) أقل من حجم النموذج النشط (${formatBytesAr(activeSize)})",
                details = details,
                suggestion = "أفرغ مساحة كافية لإعادة تنزيل النموذج عند الحاجة."
            )
            else -> DiagCheck("storage", "مساحة التخزين", DiagSeverity.OK, "المساحة كافية (${formatBytesAr(free)} متاحة)", details = details)
        }
    }

    private fun evaluateSettings(st: SettingsSnapshot): DiagCheck {
        val issues = buildList {
            if (st.contextLength !in 256..8192) add("طول السياق (${st.contextLength}) خارج النطاق الآمن 256..8192")
            if (st.threadCount !in 1..16) add("عدد الخيوط (${st.threadCount}) خارج 1..16")
            if (st.temperature !in 0f..2f) add("درجة الحرارة (${st.temperature}) خارج 0..2")
            if (st.ragTopK !in 1..20) add("عدد مصادر RAG (${st.ragTopK}) خارج 1..20")
            if (st.minAccuracyGate !in 0f..1f) add("بوابة الدقة (${st.minAccuracyGate}) خارج 0..1")
        }
        return if (issues.isEmpty()) {
            DiagCheck(
                "settings", "اتساق الإعدادات", DiagSeverity.OK,
                "الإعدادات متسقة (سياق ${st.contextLength}، خيوط ${st.threadCount}، حرارة ${st.temperature}، RAG ${if (st.ragEnabled) "مفعّل" else "معطّل"} ×${st.ragTopK})"
            )
        } else {
            DiagCheck(
                "settings", "اتساق الإعدادات", DiagSeverity.WARN,
                "${issues.size} إعدادات خارج النطاق الآمن",
                details = issues,
                suggestion = "صحّح القيم من شاشة الإعدادات."
            )
        }
    }

    private fun evaluateInference(st: InferenceStats): DiagCheck {
        if (st.totalRequests == 0) {
            return DiagCheck("inference", "إحصائيات الاستدلال", DiagSeverity.INFO, "لم تُسجّل طلبات استدلال بعد")
        }
        val successPct = ((st.successRate * 1000).toInt() / 10.0)
        val warnings = buildList {
            if (st.successRate < 0.8f) add("نسبة نجاح منخفضة ($successPct%)")
            if (st.avgWaitMs > 3000L) add("متوسط انتظار في الطابور مرتفع (${st.avgWaitMs}ms)")
            if (st.recentFailures.isNotEmpty()) add("توجد ${st.recentFailures.size} طلبات فاشلة حديثاً")
        }
        val details = buildList {
            st.avgRunMsByOperation.forEach { (op, ms) -> add("متوسط تنفيذ $op: ${ms}ms") }
            st.recentFailures.take(5).forEach { add("فشل: $it") }
            if (st.queued > 0) add("طلبات منتظرة حالياً: ${st.queued}")
        }
        return DiagCheck(
            "inference", "إحصائيات الاستدلال",
            if (warnings.isNotEmpty()) DiagSeverity.WARN else DiagSeverity.OK,
            "طلبات: ${st.totalRequests} • نجاح $successPct% • متوسط انتظار ${st.avgWaitMs}ms • أقصى انتظار ${st.maxWaitMs}ms",
            details = details,
            suggestion = if (warnings.isNotEmpty()) "راجع سجل الأخطاء أعلاه وتأكد من تحميل النموذج وسلامة الملف." else null
        )
    }

    private fun evaluateJobs(active: List<String>, failed: List<String>): DiagCheck {
        return when {
            failed.isNotEmpty() -> DiagCheck(
                "jobs", "المهام الخلفية", DiagSeverity.WARN,
                "توجد ${failed.size} مهمة فاشلة حديثاً" + if (active.isNotEmpty()) " • ${active.size} مهمة نشطة" else "",
                details = failed.take(5) + active.take(5),
                suggestion = "أعد تشغيل المهمة الفاشلة بعد مراجعة سببها أعلاه."
            )
            active.isNotEmpty() -> DiagCheck(
                "jobs", "المهام الخلفية", DiagSeverity.INFO,
                "${active.size} مهمة نشطة حالياً",
                details = active.take(10)
            )
            else -> DiagCheck("jobs", "المهام الخلفية", DiagSeverity.OK, "لا مهام نشطة أو فاشلة حديثاً")
        }
    }

    private fun evaluateCrashes(logs: List<CrashLogInfo>): DiagCheck {
        val crashed = logs.filter { it.sizeBytes > 0 || it.entries > 0 }
        if (crashed.isEmpty()) return DiagCheck("crashes", "سجل الأعطال", DiagSeverity.OK, "لا أعطال مسجلة")
        val total = crashed.sumOf { max(it.entries, 1) }
        return DiagCheck(
            "crashes", "سجل الأعطال", DiagSeverity.WARN,
            "توجد أعطال مسجلة (${crashed.size} ملفاً، ~$total عطل)",
            details = crashed.map { "${it.name}: ${formatBytesAr(it.sizeBytes)} — ${it.entries} عطل" },
            suggestion = "شارك تقرير التشخيص وسجل الأعطال لتشخيص السبب الجذري."
        )
    }

    private fun evaluatePipeline(s: DiagnosticsSnapshot): DiagCheck {
        val stage = s.pipelineStage
        if (stage == null || stage == "IDLE") {
            return DiagCheck("pipeline", "مسار التعلّم", DiagSeverity.OK, "لا مسار تعلّم نشط")
        }
        val title = "مسار التعلّم"
        val msg = s.pipelineMessage?.takeIf { it.isNotBlank() }
        return when {
            stage == "FAILED" -> DiagCheck(
                "pipeline", title, DiagSeverity.WARN, "مسار التعلّم في حالة فشل",
                details = listOfNotNull(msg),
                suggestion = "راجع حالة مسار التعلّم في تبويب «مسار التعلّم» وابدأ مساراً جديداً أو أعد المحاولة."
            )
            stage == "WAITING_FOR_CANDIDATE" || s.pipelineWaiting -> DiagCheck(
                "pipeline", title, DiagSeverity.INFO, "بانتظار استيراد مرشح GGUF بعد تدريب الحزمة",
                details = listOfNotNull(msg), suggestion = "استورد ملف GGUF من تبويب «التصدير والاستيراد»."
            )
            stage == "READY_TO_PROMOTE" -> DiagCheck(
                "pipeline", title, DiagSeverity.INFO, "مرشح جاهز للترقية بانتظار موافقتك",
                details = listOfNotNull(msg), suggestion = "اعتمد أو ارفض الترقية من تبويب «مسار التعلّم»."
            )
            stage == "PROMOTED" || stage == "REJECTED" -> DiagCheck("pipeline", title, DiagSeverity.OK, "آخر مسار تعلّم انتهى (${stage})", details = listOfNotNull(msg))
            else -> DiagCheck("pipeline", title, DiagSeverity.INFO, "المسار قيد التنفيذ ($stage)", details = listOfNotNull(msg))
        }
    }

    private fun evaluateDeepProbe(p: DeepProbeResult): DiagCheck {
        if (!p.attempted) return DiagCheck("deep_probe", "الفحص العميق", DiagSeverity.INFO, "لم يُشغَّل")
        if (p.error != null && p.error.contains("غير محمّل")) {
            return DiagCheck("deep_probe", "الفحص العميق", DiagSeverity.INFO, "تعذّر — المحرك غير محمّل", details = listOf(p.error))
        }
        if (p.error != null || !p.generateOk) {
            return DiagCheck(
                "deep_probe", "الفحص العميق", DiagSeverity.ERROR,
                "فشل اختبار التوليد التشخيصي",
                details = listOfNotNull(p.error, p.generatedPreview?.let { "المخرجات: $it" }),
                suggestion = "تحقق من تحميل النموذج وسلامة الملف، وجرّب نموذجاً أصغر عند الحاجة."
            )
        }
        val partial = !p.tokenizeOk || !p.embedOk
        val summary = buildString {
            append("ناجح — ")
            append(if (p.tokenizeOk) "ترميز ${p.tokens ?: "?"} توكن" else "فشل الترميز")
            append(" • ")
            append(if (p.embedOk) "تمثيل ${p.embedDim ?: "?"} بعداً" else "التمثيلات غير متاحة")
            append(" • توليد ${p.latencyMs}ms")
        }
        return DiagCheck(
            "deep_probe", "الفحص العميق",
            if (partial) DiagSeverity.WARN else DiagSeverity.OK,
            summary,
            details = p.generatedPreview?.let { listOf("معاينة المخرجات: $it") } ?: emptyList(),
            suggestion = if (partial) "جزء من المحرك (الترميز/التمثيلات) لم يستجب؛ التوليد يعمل." else null
        )
    }
}

/** منسّق التقرير النصي العربي القابل للمشاركة — لا يتضمن أي مفاتيح API (فقط مضبوط/غير مضبوط). */
object DiagnosticsFormatter {
    private const val LINE = "──────────────────────────────"

    fun overall(checks: List<DiagCheck>): DiagSeverity = when {
        checks.any { it.severity == DiagSeverity.ERROR } -> DiagSeverity.ERROR
        checks.any { it.severity == DiagSeverity.WARN } -> DiagSeverity.WARN
        else -> DiagSeverity.OK
    }

    fun format(s: DiagnosticsSnapshot, checks: List<DiagCheck>, overall: DiagSeverity): String = buildString {
        val okCount = checks.count { it.severity == DiagSeverity.OK }
        val infoCount = checks.count { it.severity == DiagSeverity.INFO }
        val warnCount = checks.count { it.severity == DiagSeverity.WARN }
        val errCount = checks.count { it.severity == DiagSeverity.ERROR }
        val time = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date(s.generatedAt))

        appendLine("AI Nucleus Studio — تقرير التشخيص")
        appendLine("الإصدار: ${s.appVersion} (${s.versionCode}) • الوقت: $time")
        appendLine("الحالة العامة: ${overall.labelAr} — $okCount سليم • $infoCount معلومة • $warnCount تحذير • $errCount خطأ")
        appendLine(LINE)

        appendLine("== الفحوصات ==")
        for (c in checks) {
            appendLine("[${c.severity.glyph} ${c.severity.labelAr}] ${c.titleAr}: ${c.summary}")
            c.details.forEach { appendLine("   - $it") }
            c.suggestion?.let { appendLine("   → $it") }
        }
        appendLine()

        appendLine("== الجهاز والتطبيق ==")
        appendLine("الجهاز: ${s.deviceManufacturer} ${s.deviceModel}")
        appendLine("Android: ${s.androidVersion} • المعمارية: ${s.abi} • الأنوية: ${s.cpuCores}")
        appendLine("RAM: متاح ${formatBytesAr(s.availRamBytes)} من ${formatBytesAr(s.totalRamBytes)}")
        appendLine()

        appendLine("== المحرك الأصلي ==")
        appendLine("المكتبة الأصلية: ${if (s.nativeAvailable) "محمّلة" else "غير متوفرة — ${s.nativeError ?: "خطأ غير معروف"}"}")
        appendLine("المحرك: ${if (s.engineLoaded) "محمّل (${s.engineBackend}) — ذاكرة ${s.engineMemoryMB}MB" else "غير محمّل"}")
        s.enginePath?.takeIf { it.isNotBlank() }?.let { appendLine("مسار النموذج المحمّل: $it") }
        appendLine()

        appendLine("== النموذج النشط ==")
        appendLine(s.activeModel?.summaryAr() ?: "لا يوجد نموذج نشط")
        appendLine()

        appendLine("== سلامة النماذج ==")
        if (s.models.isEmpty()) appendLine("لا توجد نماذج مثبتة") else s.models.forEach { appendLine("• ${it.summaryAr()} — الحالة في القاعدة: ${it.dbStatus}${if (it.hashChecked) " • بصمة مؤكدة: ${it.sha256Short ?: "?"}…" else " • فحص سريع"}") }
        appendLine()

        appendLine("== التخزين ==")
        appendLine("مساحة النماذج: ${formatBytesAr(s.storage.modelsDirBytes)} (${s.storage.fileCount} ملفاً)")
        appendLine("التخزين الحر: ${formatBytesAr(s.storage.freeBytes)} من ${formatBytesAr(s.storage.totalBytes)}")
        if (s.storage.partialFiles.isNotEmpty()) appendLine("ملفات جزئية: ${s.storage.partialFiles.joinToString("، ")}")
        if (s.storage.orphanFiles.isNotEmpty()) appendLine("ملفات يتيمة: ${s.storage.orphanFiles.joinToString("، ")}")
        appendLine()

        appendLine("== قاعدة البيانات ==")
        appendLine("نماذج: ${s.db.models} (متحقق: ${s.db.verifiedModels}) • مرشحات: ${s.db.candidates} • مجموعات: ${s.db.datasets} • أمثلة: ${s.db.trainingExamples}")
        appendLine("تقييمات: ${s.db.evaluations} • سجلات تطور: ${s.db.evolutionLogs} • نقاط ضعف مفتوحة: ${s.db.openWeaknesses}")
        appendLine()

        appendLine("== إحصائيات الاستدلال ==")
        val pct = ((s.inference.successRate * 1000).toInt() / 10.0)
        appendLine("طلبات: ${s.inference.totalRequests} • نجاح: $pct% • انتظار: متوسط ${s.inference.avgWaitMs}ms / أقصى ${s.inference.maxWaitMs}ms • في الطابور: ${s.inference.queued}")
        s.inference.avgRunMsByOperation.forEach { (op, ms) -> appendLine("• $op: ${ms}ms") }
        s.inference.recentFailures.take(5).forEach { appendLine("• فشل حديث: $it") }
        appendLine()

        appendLine("== المهام ==")
        if (s.activeJobs.isEmpty()) appendLine("لا مهام نشطة") else s.activeJobs.forEach { appendLine("• نشطة: $it") }
        if (s.recentFailedJobs.isNotEmpty()) s.recentFailedJobs.take(5).forEach { appendLine("• فاشلة: $it") }
        appendLine()

        appendLine("== سجل الأعطال ==")
        if (s.crashLogs.isEmpty()) appendLine("لا أعطال مسجلة") else s.crashLogs.forEach { appendLine("• ${it.name}: ${formatBytesAr(it.sizeBytes)} — ${it.entries} عطل") }
        appendLine()

        appendLine("== مسار التعلّم ==")
        appendLine(if (s.pipelineStage == null) "لا مسار تعلّم" else "المرحلة: ${s.pipelineStage}${if (s.pipelineWaiting) " (بانتظار مرشح)" else ""}${s.pipelineMessage?.let { " — $it" } ?: ""}")
        appendLine()

        appendLine("== الإعدادات (بدون مفاتيح سرية) ==")
        appendLine("طول السياق: ${s.settings.contextLength} • الخيوط: ${s.settings.threadCount} • الحرارة: ${s.settings.temperature}")
        appendLine("RAG: ${if (s.settings.ragEnabled) "مفعّل" else "معطّل"} ×${s.settings.ragTopK} • بوابة الدقة: ${s.settings.minAccuracyGate}")
        appendLine("ترقية تلقائية: ${if (s.settings.autoPromoteModel) "مفعّلة" else "معطّلة"} • التحقق قبل التحميل: ${if (s.settings.verifyModelBeforeLoad) "مفعّل" else "معطّل"}")
        appendLine("مفتاح المعلم: ${if (s.settings.teacherKeyConfigured) "مضبوط" else "غير مضبوط"} • مفتاح Twelve Data: ${if (s.settings.twelveDataKeyConfigured) "مضبوط" else "غير مضبوط"}")
    }
}
