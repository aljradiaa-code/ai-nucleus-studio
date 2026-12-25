package com.ainucleus.studio

import com.ainucleus.studio.data.db.entity.ModelEntity
import com.ainucleus.studio.data.diagnostics.CrashLogInfo
import com.ainucleus.studio.data.diagnostics.DbSnapshot
import com.ainucleus.studio.data.diagnostics.DeepProbeResult
import com.ainucleus.studio.data.diagnostics.DiagSeverity
import com.ainucleus.studio.data.diagnostics.DiagnosticsEvaluator
import com.ainucleus.studio.data.diagnostics.DiagnosticsFormatter
import com.ainucleus.studio.data.diagnostics.DiagnosticsSnapshot
import com.ainucleus.studio.data.diagnostics.InferenceStats
import com.ainucleus.studio.data.diagnostics.ModelHealthSummary
import com.ainucleus.studio.data.diagnostics.SettingsSnapshot
import com.ainucleus.studio.data.diagnostics.StorageSnapshot
import com.ainucleus.studio.data.diagnostics.formatBytesAr
import com.ainucleus.studio.data.integrity.FileProbe
import com.ainucleus.studio.data.integrity.GgufInspector
import com.ainucleus.studio.data.integrity.HealthStatus
import com.ainucleus.studio.data.integrity.ModelIntegrity
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File

class IntegrityDiagnosticsTest {

    // ==================== أدوات بناء ملفات GGUF اصطناعية ====================

    private data class TensorSpec(
        val name: String,
        val dims: IntArray,
        val type: Int,
        val offset: Long,
        val byteSize: Long
    )

    private fun u32(v: Int): ByteArray = byteArrayOf(
        (v and 0xff).toByte(), ((v ushr 8) and 0xff).toByte(),
        ((v ushr 16) and 0xff).toByte(), ((v ushr 24) and 0xff).toByte()
    )

    private fun u64(v: Long): ByteArray = ByteArray(8) { ((v ushr (8 * it)) and 0xff).toByte() }

    private fun ggufStr(s: String): ByteArray {
        val b = s.toByteArray(Charsets.UTF_8)
        return u64(b.size.toLong()) + b
    }

    private fun metaStr(key: String, value: String) = ggufStr(key) + u32(8) + ggufStr(value)
    private fun metaU32(key: String, value: Int) = ggufStr(key) + u32(4) + u32(value)

    private val defaultTensor = TensorSpec("token_embd.weight", intArrayOf(32, 2), 1, 0L, 128L)

    private fun buildGguf(
        version: Int = 3,
        alignment: Int? = null,
        tensors: List<TensorSpec> = listOf(defaultTensor),
        payload: ByteArray = ByteArray(128) { (it % 251).toByte() },
        extraHeaderMagicOverride: String? = null
    ): ByteArray {
        val align = (alignment ?: 32).toLong()
        val out = ByteArrayOutputStream()
        out.write((extraHeaderMagicOverride ?: "GGUF").toByteArray(Charsets.US_ASCII))
        out.write(u32(version))
        out.write(u64(tensors.size.toLong()))

        val metas = ByteArrayOutputStream()
        var metaCount = 0
        fun add(bytes: ByteArray) { metas.write(bytes); metaCount++ }
        add(metaStr("general.architecture", "llama"))
        add(metaStr("general.name", "Test-Model"))
        add(metaU32("llama.context_length", 2048))
        add(metaU32("llama.embedding_length", 64))
        add(metaU32("llama.block_count", 2))
        if (alignment != null) add(metaU32("general.alignment", alignment))
        out.write(u64(metaCount.toLong()))
        out.write(metas.toByteArray())

        for (t in tensors) {
            out.write(ggufStr(t.name))
            out.write(u32(t.dims.size))
            t.dims.forEach { d -> out.write(u64(d.toLong())) }
            out.write(u32(t.type))
            out.write(u64(t.offset))
        }
        val header = out.toByteArray()
        val padded = (((header.size + align - 1) / align) * align).toInt()
        val full = ByteArray(padded + payload.size)
        System.arraycopy(header, 0, full, 0, header.size)
        System.arraycopy(payload, 0, full, padded, payload.size)
        return full
    }

    // ==================== فاحص GGUF ====================

    @Test
    fun ggufValidFileParsesHeaderMetadataAndTensors() {
        val bytes = buildGguf()
        val res = GgufInspector.inspect(bytes)
        assertTrue(res.messageAr ?: "", res.ok)
        val info = res.info!!
        assertEquals(3, info.version)
        assertEquals(1L, info.tensorCount)
        assertEquals(5L, info.metadataCount)
        assertEquals("llama", info.architecture)
        assertEquals("Test-Model", info.modelName)
        assertEquals(2048, info.contextLength)
        assertEquals(64, info.embeddingLength)
        assertEquals(2, info.blockCount)
        assertEquals(32, info.alignment)
        assertEquals("F16", info.dominantTensorType)
        assertEquals("F16", info.quantizationLabel)
        assertEquals(128L, info.declaredTensorBytes)
        assertEquals(bytes.size.toLong(), info.fileSize)
        assertEquals(0L, info.dataOffset % 32L)
        assertTrue(info.dataOffset >= info.headerBytes)
        assertEquals(bytes.size.toLong(), info.dataOffset + info.declaredTensorBytes!!)
        assertTrue(info.summaryAr().contains("GGUF v3"))
    }

    @Test
    fun ggufRejectsWrongMagic() {
        val res = GgufInspector.inspect(buildGguf(extraHeaderMagicOverride = "GGML"))
        assertFalse(res.ok)
        assertEquals(GgufInspector.ErrorCode.BAD_MAGIC, res.errorCode)
        assertTrue(res.messageAr!!.contains("GGUF"))
    }

    @Test
    fun ggufRejectsUnsupportedVersion() {
        val res = GgufInspector.inspect(buildGguf(version = 99))
        assertFalse(res.ok)
        assertEquals(GgufInspector.ErrorCode.UNSUPPORTED_VERSION, res.errorCode)
    }

    @Test
    fun ggufAcceptsSupportedVersions() {
        for (v in listOf(1, 2, 3)) {
            val res = GgufInspector.inspect(buildGguf(version = v))
            assertTrue("v$v: ${res.messageAr}", res.ok)
            assertEquals(v, res.info!!.version)
        }
    }

    @Test
    fun ggufDetectsTooSmallInput() {
        val res = GgufInspector.inspect(ByteArray(10))
        assertFalse(res.ok)
        assertEquals(GgufInspector.ErrorCode.TOO_SMALL, res.errorCode)
    }

    @Test
    fun ggufDetectsTruncatedHeader() {
        val full = buildGguf()
        val cut = full.copyOfRange(0, 30)
        val res = GgufInspector.inspect(cut)
        assertFalse(res.ok)
        assertEquals(GgufInspector.ErrorCode.TRUNCATED_HEADER, res.errorCode)
    }

    @Test
    fun ggufDetectsTruncatedTensorData() {
        val full = buildGguf()
        val cut = full.copyOfRange(0, full.size - 40)
        val res = GgufInspector.inspect(cut)
        assertFalse(res.ok)
        assertEquals(GgufInspector.ErrorCode.TRUNCATED_DATA, res.errorCode)
        assertTrue(res.messageAr!!.contains("ينقصه"))
    }

    @Test
    fun ggufDetectsMissingPayloadEntirely() {
        val full = buildGguf()
        // نحتفظ بالترويسة والمحاذاة فقط دون بيانات الموتر
        val headerEnd = full.size - 128
        val res = GgufInspector.inspect(full.copyOfRange(0, headerEnd))
        assertFalse(res.ok)
        assertEquals(GgufInspector.ErrorCode.TRUNCATED_DATA, res.errorCode)
    }

    @Test
    fun ggufRespectsCustomAlignment() {
        val res = GgufInspector.inspect(buildGguf(alignment = 64))
        assertTrue(res.messageAr ?: "", res.ok)
        val info = res.info!!
        assertEquals(64, info.alignment)
        assertEquals(0L, info.dataOffset % 64L)
        assertTrue(info.dataOffset >= info.headerBytes)
    }

    @Test
    fun ggufDetectsCorruptMetadataType() {
        val bad = ByteArrayOutputStream().apply {
            write("GGUF".toByteArray(Charsets.US_ASCII))
            write(u32(3))
            write(u64(0))
            write(u64(1))
            write(ggufStr("general.name"))
            write(u32(999))
            write(ByteArray(64))
        }.toByteArray()
        val res = GgufInspector.inspect(bad)
        assertFalse(res.ok)
        assertEquals(GgufInspector.ErrorCode.CORRUPT_METADATA, res.errorCode)
    }

    @Test
    fun ggufFileInspectionReadsAndRejectsMissingFile() {
        val dir = File(System.getProperty("java.io.tmpdir"), "gguf-test-${System.nanoTime()}").apply { mkdirs() }
        try {
            val good = File(dir, "good.gguf").apply { writeBytes(buildGguf()) }
            val goodRes = GgufInspector.inspect(good)
            assertTrue(goodRes.messageAr ?: "", goodRes.ok)
            assertEquals(good.length(), goodRes.info!!.fileSize)

            val truncated = File(dir, "bad.gguf").apply { writeBytes(buildGguf().let { it.copyOfRange(0, it.size - 64) }) }
            assertFalse(GgufInspector.inspect(truncated).ok)

            val missing = GgufInspector.inspect(File(dir, "nope.gguf"))
            assertFalse(missing.ok)
            assertEquals(GgufInspector.ErrorCode.FILE_MISSING, missing.errorCode)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun ggufDetectsMixedTensorQuantization() {
        val t1 = TensorSpec("a", intArrayOf(32), 1, 0L, 64L)
        val t2 = TensorSpec("b", intArrayOf(32), 0, 64L, 128L)
        val t3 = TensorSpec("c", intArrayOf(32), 0, 192L, 128L)
        val res = GgufInspector.inspect(buildGguf(tensors = listOf(t1, t2, t3), payload = ByteArray(320)))
        assertTrue(res.messageAr ?: "", res.ok)
        val info = res.info!!
        assertEquals("F32", info.dominantTensorType)
        assertTrue(info.quantizationLabel!!.contains("مختلط"))
        assertEquals(320L, info.declaredTensorBytes)
    }

    // ==================== SHA-256 ====================

    @Test
    fun sha256MatchesKnownVectors() {
        assertEquals(
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
            ModelIntegrity.sha256Hex(ByteArray(0))
        )
        assertEquals(
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
            ModelIntegrity.sha256Hex("abc".toByteArray(Charsets.UTF_8))
        )
    }

    @Test
    fun sha256StreamReportsProgressAndMatchesFile() {
        val data = ByteArray(4 * 1024 * 1024 + 123) { (it * 31 % 251).toByte() }
        var lastProgress = -1f
        val streamed = ModelIntegrity.sha256Hex(data.inputStream(), data.size.toLong()) { lastProgress = it }
        assertEquals(ModelIntegrity.sha256Hex(data), streamed)
        assertEquals(1f, lastProgress)

        val f = File.createTempFile("sha256-", ".bin")
        try {
            f.writeBytes(data)
            assertEquals(streamed, ModelIntegrity.sha256Hex(f))
        } finally {
            f.delete()
        }
    }

    // ==================== فحوص سلامة النماذج ====================

    private fun model(
        status: String = "verified",
        filePath: String = "/models/test.gguf",
        expectedSize: Long = 2048L,
        shaExpected: String? = null,
        shaActual: String? = null
    ) = ModelEntity(
        id = 1L, name = "Test", version = "v1", filePath = filePath,
        downloadUrl = "https://example.invalid/m.gguf", expectedSizeBytes = expectedSize,
        sha256Expected = shaExpected, sha256Actual = shaActual, status = status, isActive = true
    )

    private fun goodProbe(sha: String = "aa".repeat(32), size: Long = 2048L, ggufOk: Boolean = true) = FileProbe(
        exists = true,
        size = size,
        sha256 = sha,
        gguf = if (ggufOk) GgufInspector.inspect(buildGguf(payload = ByteArray(128).let { it }))
        else GgufInspector.GgufInspection(false, GgufInspector.ErrorCode.BAD_MAGIC, "توقيع خاطئ")
    )

    @Test
    fun healthHealthyWhenEverythingMatches() {
        val sha = "ab".repeat(32)
        val report = ModelIntegrity.check(model(expectedSize = 2048L, shaActual = sha), goodProbe(sha = sha), now = 123L)
        assertEquals(HealthStatus.HEALTHY, report.status)
        assertTrue(report.loadable)
        assertTrue(report.hashChecked)
        assertTrue(report.issues.isEmpty())
        assertEquals(123L, report.checkedAt)
        assertEquals(sha, report.sha256Actual)
        assertTrue(report.summaryAr().contains("سليم"))
    }

    @Test
    fun healthUnverifiedWhenNotDownloaded() {
        val report = ModelIntegrity.check(model(status = "downloading"), FileProbe(false), now = 1L)
        assertEquals(HealthStatus.UNVERIFIED, report.status)
        assertFalse(report.loadable)
        assertTrue(report.issues.any { it.code == "NOT_VERIFIED" && it.critical })
    }

    @Test
    fun healthMissingWhenFileAbsentOrPathBlank() {
        val missingFile = ModelIntegrity.check(model(), FileProbe(false), now = 1L)
        assertEquals(HealthStatus.MISSING, missingFile.status)
        assertFalse(missingFile.loadable)
        assertTrue(missingFile.issues.any { it.code == "FILE_MISSING" })

        val blankPath = ModelIntegrity.check(model(filePath = ""), FileProbe(false), now = 1L)
        assertEquals(HealthStatus.MISSING, blankPath.status)
        assertTrue(blankPath.issues.any { it.code == "EMPTY_PATH" && it.critical })
    }

    @Test
    fun healthCorruptedOnSizeMismatch() {
        val report = ModelIntegrity.check(model(expectedSize = 4096L, shaActual = "aa".repeat(32)), goodProbe(size = 2048L), now = 1L)
        assertEquals(HealthStatus.CORRUPTED, report.status)
        assertFalse(report.loadable)
        assertTrue(report.issues.any { it.code == "SIZE_MISMATCH" && it.critical })
    }

    @Test
    fun healthCorruptedOnHashMismatch() {
        val report = ModelIntegrity.check(model(expectedSize = 2048L, shaActual = "aa".repeat(32)), goodProbe(sha = "bb".repeat(32)), now = 1L)
        assertEquals(HealthStatus.CORRUPTED, report.status)
        assertFalse(report.loadable)
        val issue = report.issues.first { it.code == "HASH_MISMATCH" }
        assertTrue(issue.critical)
        assertTrue(issue.messageAr.contains("غير مطابقة"))
    }

    @Test
    fun healthExpectedShaTakesPriorityOverActual() {
        val expected = "11".repeat(32)
        val reportOk = ModelIntegrity.check(
            model(shaExpected = expected, shaActual = "22".repeat(32)),
            goodProbe(sha = expected.uppercase()),
            now = 1L
        )
        assertEquals(HealthStatus.HEALTHY, reportOk.status)
        val reportBad = ModelIntegrity.check(
            model(shaExpected = expected, shaActual = "22".repeat(32)),
            goodProbe(sha = "22".repeat(32)),
            now = 1L
        )
        assertEquals(HealthStatus.CORRUPTED, reportBad.status)
        assertTrue(reportBad.issues.any { it.code == "HASH_MISMATCH" })
    }

    @Test
    fun healthCorruptedOnInvalidGgufOrNoTensors() {
        val sha = "aa".repeat(32)
        val bad = ModelIntegrity.check(model(shaActual = sha), goodProbe(sha = sha, ggufOk = false), now = 1L)
        assertEquals(HealthStatus.CORRUPTED, bad.status)
        assertTrue(bad.issues.any { it.code == "GGUF_INVALID" && it.critical })

        val noTensors = FileProbe(
            exists = true, size = 2048L, sha256 = sha,
            gguf = GgufInspector.GgufInspection(
                true, info = GgufInspector.GgufInfo(
                    version = 3, tensorCount = 0, metadataCount = 0, tensorTypes = emptyMap(),
                    architecture = null, modelName = null, contextLength = null, embeddingLength = null,
                    blockCount = null, alignment = 32, headerBytes = 24, dataOffset = 32,
                    declaredTensorBytes = 0, fileSize = 2048, metadata = emptyMap()
                )
            )
        )
        val res = ModelIntegrity.check(model(shaActual = sha), noTensors, now = 1L)
        assertEquals(HealthStatus.CORRUPTED, res.status)
        assertTrue(res.issues.any { it.code == "GGUF_NO_TENSORS" && it.critical })
    }

    @Test
    fun healthWarningWhenNoHashBaselineRecordsTofu() {
        val sha = "cc".repeat(32)
        val report = ModelIntegrity.check(model(shaExpected = null, shaActual = null), goodProbe(sha = sha), now = 1L)
        assertEquals(HealthStatus.WARNING, report.status)
        assertTrue(report.loadable)
        assertTrue(report.issues.any { it.code == "HASH_BASELINE_RECORDED" && !it.critical })
        assertEquals(sha, report.sha256Actual)
        assertTrue(report.summaryAr().startsWith("تحذير"))
    }

    @Test
    fun healthWarningWhenLightCheckSkipsHashAndGguf() {
        val sha = "dd".repeat(32)
        val probe = FileProbe(exists = true, size = 2048L, sha256 = null, gguf = null)
        val report = ModelIntegrity.check(model(shaActual = sha), probe, now = 1L)
        assertEquals(HealthStatus.WARNING, report.status)
        assertTrue(report.loadable)
        assertFalse(report.hashChecked)
        assertTrue(report.issues.any { it.code == "GGUF_NOT_CHECKED" && !it.critical })
        assertFalse(report.issues.any { it.code == "HASH_MISMATCH" })
    }

    @Test
    fun healthCorruptedOnTinyFile() {
        val sha = "aa".repeat(32)
        val report = ModelIntegrity.check(model(expectedSize = 10L, shaActual = sha), goodProbe(sha = sha, size = 10L), now = 1L)
        assertEquals(HealthStatus.CORRUPTED, report.status)
        assertTrue(report.issues.any { it.code == "FILE_TOO_SMALL" && it.critical })
    }

    @Test
    fun checkFileValidatesExpectedHashAndSize() {
        val sha = "ef".repeat(32)
        val okProbe = goodProbe(sha = sha)
        assertTrue(ModelIntegrity.checkFile(sha, 2048L, okProbe).ok)
        assertFalse(ModelIntegrity.checkFile("00".repeat(32), 2048L, okProbe).ok)
        assertFalse(ModelIntegrity.checkFile(sha, 9999L, okProbe).ok)
        assertTrue(ModelIntegrity.checkFile(null, null, okProbe).ok)

        val missing = ModelIntegrity.checkFile(sha, 2048L, FileProbe(false))
        assertFalse(missing.ok)
        assertTrue(missing.issues.any { it.code == "FILE_MISSING" })

        val computedWithoutExpected = ModelIntegrity.checkFile(
            null, null,
            FileProbe(exists = true, size = 2048L, sha256 = null, gguf = null)
        )
        assertTrue("بدون بصمة متوقعة وبدون GGUF لا توجد مشكلة", computedWithoutExpected.ok)
    }

    // ==================== التشخيص النقي ====================

    private fun healthyModelSummary() = ModelHealthSummary(
        id = 1L, name = "Test", version = "v1", dbStatus = "verified",
        healthStatus = HealthStatus.HEALTHY, issues = emptyList(), loadable = true,
        fileSizeBytes = 500L * 1024 * 1024, sha256Short = "aa".repeat(8), hashChecked = true,
        gguf = GgufInspector.inspect(buildGguf()).info
    )

    private fun goodSnapshot(active: ModelHealthSummary? = healthyModelSummary()) = DiagnosticsSnapshot(
        generatedAt = 1_700_000_000_000L,
        appVersion = "3.2.0", versionCode = 16,
        deviceManufacturer = "TestCorp", deviceModel = "Phone X", androidVersion = "14", abi = "arm64-v8a",
        cpuCores = 8,
        totalRamBytes = 8L * 1024 * 1024 * 1024,
        availRamBytes = 4L * 1024 * 1024 * 1024,
        nativeAvailable = true, nativeError = null,
        engineLoaded = true, engineBackend = "llama.cpp", enginePath = "/models/test.gguf", engineMemoryMB = 512,
        activeModel = active,
        models = listOfNotNull(active),
        settings = SettingsSnapshot(
            contextLength = 2048, threadCount = 4, temperature = 0.7f, ragTopK = 4, ragEnabled = true,
            minAccuracyGate = 0.5f, autoPromoteModel = false, verifyModelBeforeLoad = true,
            teacherKeyConfigured = false, twelveDataKeyConfigured = false
        ),
        inference = InferenceStats(
            totalRequests = 12, successRate = 1f, avgWaitMs = 120, maxWaitMs = 400,
            avgRunMsByOperation = mapOf("GENERATE" to 850), recentFailures = emptyList(), queued = 0
        ),
        storage = StorageSnapshot(
            freeBytes = 10L * 1024 * 1024 * 1024, totalBytes = 64L * 1024 * 1024 * 1024,
            modelsDirBytes = 500L * 1024 * 1024, fileCount = 1, partialFiles = emptyList(), orphanFiles = emptyList()
        ),
        db = DbSnapshot(
            models = 1, verifiedModels = 1, candidates = 0, datasets = 2, trainingExamples = 120,
            evaluations = 4, evolutionLogs = 9, openWeaknesses = 0
        ),
        activeJobs = emptyList(), recentFailedJobs = emptyList(), crashLogs = emptyList(),
        pipelineStage = null, pipelineMessage = null, pipelineWaiting = false, deepProbe = null
    )

    @Test
    fun diagnosticsCleanSnapshotHasNoWarningsOrErrors() {
        val checks = DiagnosticsEvaluator.evaluate(goodSnapshot())
        assertTrue(checks.none { it.severity == DiagSeverity.WARN || it.severity == DiagSeverity.ERROR })
        assertEquals(DiagSeverity.OK, DiagnosticsFormatter.overall(checks))
        assertTrue(checks.any { it.id == "native" && it.severity == DiagSeverity.OK })
        assertTrue(checks.any { it.id == "engine" && it.severity == DiagSeverity.OK })
        assertTrue(checks.any { it.id == "active_model" && it.severity == DiagSeverity.OK })
        assertTrue(checks.any { it.id == "engine_sync" && it.severity == DiagSeverity.OK })
        assertTrue(checks.any { it.id == "models_integrity" && it.severity == DiagSeverity.OK })
        assertTrue(checks.any { it.id == "memory" && it.severity == DiagSeverity.OK })
        assertTrue(checks.any { it.id == "storage" && it.severity == DiagSeverity.OK })
        assertTrue(checks.any { it.id == "db" && it.severity == DiagSeverity.OK })
        assertTrue(checks.any { it.id == "inference" && it.severity == DiagSeverity.OK })
    }

    @Test
    fun diagnosticsFlagsMissingNativeLibraryAndEngineDesync() {
        val noNative = DiagnosticsEvaluator.evaluate(goodSnapshot().copy(nativeAvailable = false, nativeError = "dlopen failed"))
        val nativeCheck = noNative.first { it.id == "native" }
        assertEquals(DiagSeverity.ERROR, nativeCheck.severity)
        assertTrue(nativeCheck.details.any { it.contains("dlopen failed") })
        assertNotNull(nativeCheck.suggestion)

        val corrupt = ModelHealthSummary(
            id = 1L, name = "Test", version = "v1", dbStatus = "corrupted",
            healthStatus = HealthStatus.CORRUPTED, issues = listOf("بصمة SHA-256 غير مطابقة"),
            loadable = false, fileSizeBytes = 500L * 1024 * 1024, sha256Short = "bb".repeat(8), hashChecked = true, gguf = null
        )
        val checks = DiagnosticsEvaluator.evaluate(goodSnapshot(active = corrupt).copy(models = listOf(corrupt)))
        assertEquals(DiagSeverity.ERROR, checks.first { it.id == "active_model" }.severity)
        assertEquals(DiagSeverity.ERROR, checks.first { it.id == "engine_sync" }.severity)
        assertEquals(DiagSeverity.WARN, checks.first { it.id == "models_integrity" }.severity)
        assertEquals(DiagSeverity.ERROR, DiagnosticsFormatter.overall(checks))
    }

    @Test
    fun diagnosticsWarnsOnLowMemoryLowStorageAndLeftovers() {
        val base = goodSnapshot()
        val lowMem = DiagnosticsEvaluator.evaluate(base.copy(availRamBytes = 300L * 1024 * 1024))
        assertEquals(DiagSeverity.WARN, lowMem.first { it.id == "memory" }.severity)

        val lowStorage = DiagnosticsEvaluator.evaluate(
            base.copy(storage = base.storage.copy(freeBytes = 50L * 1024 * 1024))
        )
        assertEquals(DiagSeverity.ERROR, lowStorage.first { it.id == "storage" }.severity)

        val partial = DiagnosticsEvaluator.evaluate(
            base.copy(
                storage = base.storage.copy(
                    partialFiles = listOf("1.gguf.part (10.0 MB)"),
                    orphanFiles = listOf("old.gguf (30.0 MB)")
                )
            )
        )
        assertEquals(DiagSeverity.WARN, partial.first { it.id == "partial_files" }.severity)
        assertEquals(DiagSeverity.WARN, partial.first { it.id == "orphan_files" }.severity)
    }

    @Test
    fun diagnosticsFlagsOutOfRangeSettingsAndDisabledVerification() {
        val base = goodSnapshot()
        val badSettings = base.settings.copy(contextLength = 99, threadCount = 0, temperature = 5f, ragTopK = 99, verifyModelBeforeLoad = false)
        val checks = DiagnosticsEvaluator.evaluate(base.copy(settings = badSettings))
        val settingsCheck = checks.first { it.id == "settings" }
        assertEquals(DiagSeverity.WARN, settingsCheck.severity)
        assertTrue(settingsCheck.details.size >= 4)
        assertEquals(DiagSeverity.WARN, checks.first { it.id == "integrity_setting" }.severity)
    }

    @Test
    fun diagnosticsInferenceJobsCrashesAndPipelineRules() {
        val base = goodSnapshot()
        val badInference = base.copy(
            inference = base.inference.copy(
                successRate = 0.4f, avgWaitMs = 5000, recentFailures = listOf("GENERATE: OOM")
            ),
            activeJobs = listOf("تقطير معرفة: جارٍ"),
            recentFailedJobs = listOf("تدريب: انتهت المهلة"),
            crashLogs = listOf(CrashLogInfo("crash_native.log", 2048, 2, 1L)),
            pipelineStage = "FAILED", pipelineMessage = "فشل التقييم"
        )
        val checks = DiagnosticsEvaluator.evaluate(badInference)
        assertEquals(DiagSeverity.WARN, checks.first { it.id == "inference" }.severity)
        assertEquals(DiagSeverity.WARN, checks.first { it.id == "jobs" }.severity)
        assertEquals(DiagSeverity.WARN, checks.first { it.id == "crashes" }.severity)
        assertEquals(DiagSeverity.WARN, checks.first { it.id == "pipeline" }.severity)

        val waiting = DiagnosticsEvaluator.evaluate(
            base.copy(pipelineStage = "WAITING_FOR_CANDIDATE", pipelineWaiting = true)
        )
        assertEquals(DiagSeverity.INFO, waiting.first { it.id == "pipeline" }.severity)
    }

    @Test
    fun diagnosticsDeepProbeHealthRules() {
        val base = goodSnapshot()
        val ok = DeepProbeResult(
            attempted = true, tokenizeOk = true, tokens = 7, embedOk = true, embedDim = 64,
            generateOk = true, generatedPreview = "تم", latencyMs = 300
        )
        val okChecks = DiagnosticsEvaluator.evaluate(base.copy(deepProbe = ok))
        assertEquals(DiagSeverity.OK, okChecks.first { it.id == "deep_probe" }.severity)

        val partial = ok.copy(embedOk = false, embedDim = null)
        assertEquals(DiagSeverity.WARN, DiagnosticsEvaluator.evaluate(base.copy(deepProbe = partial)).first { it.id == "deep_probe" }.severity)

        val failed = ok.copy(generateOk = false, error = "تعطل التوليد")
        assertEquals(DiagSeverity.ERROR, DiagnosticsEvaluator.evaluate(base.copy(deepProbe = failed)).first { it.id == "deep_probe" }.severity)

        val notLoaded = DeepProbeResult(
            attempted = true, tokenizeOk = false, tokens = null, embedOk = false, embedDim = null,
            generateOk = false, generatedPreview = null, latencyMs = 0, error = "المحرك غير محمّل"
        )
        assertEquals(DiagSeverity.INFO, DiagnosticsEvaluator.evaluate(base.copy(deepProbe = notLoaded)).first { it.id == "deep_probe" }.severity)
    }

    @Test
    fun formatterProducesArabicReportWithoutSecrets() {
        val snap = goodSnapshot(active = healthyModelSummary().copy(name = "Qwen-Test"))
        val checks = DiagnosticsEvaluator.evaluate(snap)
        val overall = DiagnosticsFormatter.overall(checks)
        val text = DiagnosticsFormatter.format(snap, checks, overall)

        assertTrue(text.contains("AI Nucleus Studio — تقرير التشخيص"))
        assertTrue(text.contains("الإصدار: 3.2.0 (16)"))
        assertTrue(text.contains("الحالة العامة: سليم"))
        assertTrue(text.contains("== سلامة النماذج =="))
        assertTrue(text.contains("Qwen-Test"))
        assertTrue(text.contains("== الجهاز والتطبيق =="))
        assertTrue(text.contains("TestCorp Phone X"))
        assertTrue(text.contains("== إحصائيات الاستدلال =="))
        assertTrue(text.contains("مفتاح المعلم: غير مضبوط"))
        assertFalse(text.contains("sk-"))
        assertFalse(text.lowercase().contains("api_key="))
        assertTrue(text.contains("[✓ سليم]"))
    }

    @Test
    fun formatterOverallSeverityAggregation() {
        val base = goodSnapshot()
        val checksOk = DiagnosticsEvaluator.evaluate(base)
        assertEquals(DiagSeverity.OK, DiagnosticsFormatter.overall(checksOk))
        val checksWarn = DiagnosticsEvaluator.evaluate(base.copy(recentFailedJobs = listOf("x: y")))
        assertEquals(DiagSeverity.WARN, DiagnosticsFormatter.overall(checksWarn))
        val checksErr = DiagnosticsEvaluator.evaluate(base.copy(nativeAvailable = false))
        assertEquals(DiagSeverity.ERROR, DiagnosticsFormatter.overall(checksErr))
    }

    @Test
    fun formatBytesProducesArabicUnits() {
        assertEquals("0 MB", formatBytesAr(0))
        assertEquals("1.0 MB", formatBytesAr(1024L * 1024))
        assertEquals("2.00 GB", formatBytesAr(2L * 1024 * 1024 * 1024))
    }
}
