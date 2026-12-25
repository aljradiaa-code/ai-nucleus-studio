package com.ainucleus.studio.data.integrity

import java.io.EOFException
import java.io.File
import java.io.InputStream
import java.nio.charset.StandardCharsets

/**
 * فاحص ترويسة GGUF نقي (بدون Android) يقرأ بنية الملف الفعلية:
 * magic → version → عدد الموترات/البيانات الوصفية → قيم metadata → أوصاف الموترات.
 * يتوقف قبل بيانات الأوزان (tensor data) ويتحقق من أن كل الموترات تقع داخل حدود الملف
 * (كشف الملفات المبتورة/التالفة) دون تحميل الملف كاملاً في الذاكرة.
 */
object GgufInspector {
    private const val MAGIC_U32 = 0x46554747 // "GGUF" little-endian
    private const val MIN_HEADER_BYTES = 24L
    private const val MAX_HEADER_BYTES = 256L * 1024 * 1024
    private const val MAX_STRING_BYTES = 64L * 1024 * 1024
    private const val MAX_ARRAY_LEN = 50_000_000L
    private const val MAX_METADATA_COUNT = 1_000_000L
    private const val MAX_TENSOR_COUNT = 1_000_000L
    private const val MAX_DIMS = 8
    private const val MAX_ARRAY_DEPTH = 4

    enum class ErrorCode(val labelAr: String) {
        FILE_MISSING("الملف غير موجود"),
        TOO_SMALL("الملف أصغر من ترويسة GGUF"),
        BAD_MAGIC("توقيع الملف ليس GGUF"),
        UNSUPPORTED_VERSION("إصدار GGUF غير مدعوم"),
        TRUNCATED_HEADER("ترويسة GGUF مبتورة أو تالفة"),
        CORRUPT_METADATA("البيانات الوصفية لـ GGUF تالفة"),
        TRUNCATED_DATA("بيانات موترات GGUF ناقصة — الملف مبتور")
    }

    data class GgufInfo(
        val version: Int,
        val tensorCount: Long,
        val metadataCount: Long,
        val tensorTypes: Map<String, Int>,
        val architecture: String?,
        val modelName: String?,
        val contextLength: Int?,
        val embeddingLength: Int?,
        val blockCount: Int?,
        val alignment: Int,
        val headerBytes: Long,
        val dataOffset: Long,
        /** مجموع بايتات بيانات الموترات إن عُرفت أنواعها كلها؛ null إذا وُجد نوع غير معروف. */
        val declaredTensorBytes: Long?,
        val fileSize: Long,
        val metadata: Map<String, String>
    ) {
        val dominantTensorType: String?
            get() = tensorTypes.maxByOrNull { it.value }?.key

        /** وصف تقريبي للكمّية من أنواع الموترات الفعلية (وليس من الحقل التعريفي فقط). */
        val quantizationLabel: String?
            get() = dominantTensorType?.let { dom ->
                if (tensorTypes.size > 1) "$dom (مختلط)" else dom
            }

        fun summaryAr(): String = buildString {
            append("GGUF v").append(version)
            append(" • ").append(tensorCount).append(" موتراً")
            if (!architecture.isNullOrBlank()) append(" • ").append(architecture)
            if (contextLength != null) append(" • سياق ").append(contextLength)
            if (embeddingLength != null) append(" • أبعاد ").append(embeddingLength)
            if (blockCount != null) append(" • ").append(blockCount).append(" طبقة")
            quantizationLabel?.let { append(" • ").append(it) }
        }
    }

    data class GgufInspection(
        val ok: Boolean,
        val errorCode: ErrorCode? = null,
        val messageAr: String? = null,
        val info: GgufInfo? = null
    )

    fun inspect(file: File): GgufInspection {
        if (!file.exists() || !file.isFile) {
            return GgufInspection(false, ErrorCode.FILE_MISSING, ErrorCode.FILE_MISSING.labelAr)
        }
        val size = file.length()
        return try {
            file.inputStream().buffered(64 * 1024).use { inspect(it, size) }
        } catch (e: Exception) {
            GgufInspection(
                false, ErrorCode.TRUNCATED_HEADER,
                "${ErrorCode.TRUNCATED_HEADER.labelAr}: ${e.message ?: e.javaClass.simpleName}"
            )
        }
    }

    fun inspect(bytes: ByteArray): GgufInspection = inspect(bytes.inputStream(), bytes.size.toLong())

    fun inspect(input: InputStream, fileSize: Long): GgufInspection {
        if (fileSize < MIN_HEADER_BYTES) {
            return GgufInspection(false, ErrorCode.TOO_SMALL, "${ErrorCode.TOO_SMALL.labelAr} (${fileSize} بايت)")
        }
        return try {
            val info = parse(input, fileSize)
            GgufInspection(true, info = info)
        } catch (e: GgufParseException) {
            GgufInspection(false, e.code, "${e.code.labelAr}: ${e.message ?: ""}".trimEnd(':', ' '))
        } catch (e: EOFException) {
            GgufInspection(false, ErrorCode.TRUNCATED_HEADER, ErrorCode.TRUNCATED_HEADER.labelAr)
        } catch (e: Exception) {
            GgufInspection(
                false, ErrorCode.CORRUPT_METADATA,
                "${ErrorCode.CORRUPT_METADATA.labelAr}: ${e.message ?: e.javaClass.simpleName}"
            )
        }
    }

    private fun parse(input: InputStream, fileSize: Long): GgufInfo {
        val r = CountingReader(input, fileSize)
        val magic = r.u32()
        if (magic != MAGIC_U32) throw GgufParseException(ErrorCode.BAD_MAGIC, "0x${magic.toUInt().toString(16)}")
        val version = r.u32()
        if (version !in 1..3) throw GgufParseException(ErrorCode.UNSUPPORTED_VERSION, "v$version")
        val tensorCount = r.u64()
        if (tensorCount < 0 || tensorCount > MAX_TENSOR_COUNT) {
            throw GgufParseException(ErrorCode.CORRUPT_METADATA, "عدد موترات غير معقول ($tensorCount)")
        }
        val metadataCount = r.u64()
        if (metadataCount < 0 || metadataCount > MAX_METADATA_COUNT) {
            throw GgufParseException(ErrorCode.CORRUPT_METADATA, "عدد حقول وصفية غير معقول ($metadataCount)")
        }

        val selected = LinkedHashMap<String, String>()
        repeat(metadataCount.toInt()) {
            val key = r.readString()
            val type = r.u32()
            when (type) {
                TYPE_UINT8, TYPE_INT8, TYPE_BOOL -> {
                    val v = r.u8()
                    if (shouldCaptureNumeric(key)) selected[key] = v.toString()
                }
                TYPE_UINT16, TYPE_INT16 -> {
                    val v = r.u16()
                    if (shouldCaptureNumeric(key)) selected[key] = v.toString()
                }
                TYPE_UINT32, TYPE_INT32, TYPE_FLOAT32 -> {
                    val v = r.u32().toUInt().toLong()
                    if (shouldCaptureNumeric(key)) selected[key] = v.toString()
                }
                TYPE_UINT64, TYPE_INT64, TYPE_FLOAT64 -> {
                    val v = r.u64()
                    if (shouldCaptureNumeric(key)) selected[key] = v.toString()
                }
                TYPE_STRING -> {
                    val s = r.readString()
                    if (s.length <= 4096) selected[key] = s
                }
                TYPE_ARRAY -> skipArrayOrValue(r, depth = 0, type = type)
                else -> throw GgufParseException(ErrorCode.CORRUPT_METADATA, "نوع قيمة وصفي غير معروف ($type) للمفتاح $key")
            }
            r.checkHeaderLimit()
        }

        val alignment = (selected["general.alignment"]?.toIntOrNull() ?: 32).also {
            if (it !in 1..1_048_576 || (it and (it - 1)) != 0) {
                throw GgufParseException(ErrorCode.CORRUPT_METADATA, "قيمة محاذاة غير صالحة ($it)")
            }
        }

        val typeCounts = LinkedHashMap<String, Int>()
        var maxRelativeEnd = 0L
        var declaredBytesKnown = true

        repeat(tensorCount.toInt()) {
            val name = r.readString()
            val nDims = r.u32()
            if (nDims !in 1..MAX_DIMS) throw GgufParseException(ErrorCode.CORRUPT_METADATA, "أبعاد موتر غير صالحة ($nDims) للموتر $name")
            var elements = 1L
            repeat(nDims) {
                val d = r.u64()
                if (d <= 0) throw GgufParseException(ErrorCode.CORRUPT_METADATA, "بُعد سالب/صفر للموتر $name")
                if (elements > Long.MAX_VALUE / d) throw GgufParseException(ErrorCode.CORRUPT_METADATA, "أبعاد ضخمة للموتر $name")
                elements *= d
            }
            val type = r.u32()
            val offset = r.u64()
            if (offset < 0) throw GgufParseException(ErrorCode.CORRUPT_METADATA, "إزاحة سالبة للموتر $name")
            val ggml = GGML_TYPES[type]
            val typeName = ggml?.name ?: "نوع-$type"
            typeCounts[typeName] = (typeCounts[typeName] ?: 0) + 1
            if (ggml == null) {
                declaredBytesKnown = false
                // نتحقق على الأقل من أن بداية الموتر داخل حدود الملف
                if (offset > fileSize) {
                    throw GgufParseException(ErrorCode.TRUNCATED_DATA, "بداية بيانات الموتر $name تتجاوز حجم الملف")
                }
            } else {
                val blocks = (elements + ggml.block - 1) / ggml.block
                if (blocks > Long.MAX_VALUE / ggml.bytes) {
                    throw GgufParseException(ErrorCode.CORRUPT_METADATA, "حجم بيانات ضخم للموتر $name")
                }
                val nbytes = blocks * ggml.bytes
                if (offset > Long.MAX_VALUE - nbytes) throw GgufParseException(ErrorCode.CORRUPT_METADATA, "فيضان حجم الموتر $name")
                maxRelativeEnd = maxOf(maxRelativeEnd, offset + nbytes)
            }
            r.checkHeaderLimit()
        }

        val headerBytes = r.position()
        val dataOffset = alignUp(headerBytes, alignment.toLong())
        if (dataOffset > fileSize) {
            throw GgufParseException(ErrorCode.TRUNCATED_DATA, "بداية بيانات الموترات ($dataOffset) تتجاوز حجم الملف ($fileSize)")
        }
        if (declaredBytesKnown && maxRelativeEnd > 0) {
            val available = fileSize - dataOffset
            if (maxRelativeEnd > available) {
                val missing = maxRelativeEnd - available
                throw GgufParseException(
                    ErrorCode.TRUNCATED_DATA,
                    "الملف ينقصه $missing بايت من بيانات الموترات (المتوقع $maxRelativeEnd، المتاح $available)"
                )
            }
        }

        val arch = selected["general.architecture"]?.takeIf { it.isNotBlank() }
        val modelName = (selected["general.name"] ?: selected["general.basename"])?.takeIf { it.isNotBlank() }
        val ctx = arch?.let { selected["$it.context_length"]?.toIntOrNull() }
        val emb = arch?.let { selected["$it.embedding_length"]?.toIntOrNull() }
        val blocks = arch?.let { selected["$it.block_count"]?.toIntOrNull() }

        return GgufInfo(
            version = version,
            tensorCount = tensorCount,
            metadataCount = metadataCount,
            tensorTypes = typeCounts.toMap(),
            architecture = arch,
            modelName = modelName,
            contextLength = ctx,
            embeddingLength = emb,
            blockCount = blocks,
            alignment = alignment,
            headerBytes = headerBytes,
            dataOffset = dataOffset,
            declaredTensorBytes = if (declaredBytesKnown) maxRelativeEnd else null,
            fileSize = fileSize,
            metadata = selected.toMap()
        )
    }

    private fun alignUp(value: Long, alignment: Long): Long {
        val rem = value % alignment
        return if (rem == 0L) value else value + (alignment - rem)
    }

    private fun skipArrayOrValue(r: CountingReader, depth: Int, type: Int) {
        when (type) {
            TYPE_UINT8, TYPE_INT8, TYPE_BOOL -> r.skipFully(1)
            TYPE_UINT16, TYPE_INT16 -> r.skipFully(2)
            TYPE_UINT32, TYPE_INT32, TYPE_FLOAT32 -> r.skipFully(4)
            TYPE_UINT64, TYPE_INT64, TYPE_FLOAT64 -> r.skipFully(8)
            TYPE_STRING -> {
                val len = r.u64()
                r.skipFully(len)
            }
            TYPE_ARRAY -> {
                if (depth >= MAX_ARRAY_DEPTH) throw GgufParseException(ErrorCode.CORRUPT_METADATA, "تداخل مصفوفات عميق جداً")
                val elemType = r.u32()
                val len = r.u64()
                if (len < 0 || len > MAX_ARRAY_LEN) throw GgufParseException(ErrorCode.CORRUPT_METADATA, "طول مصفوفة غير معقول ($len)")
                when (elemType) {
                    TYPE_STRING -> repeat(len.toInt()) {
                        val sLen = r.u64()
                        r.skipFully(sLen)
                    }
                    TYPE_ARRAY -> repeat(len.toInt()) { skipArrayOrValue(r, depth + 1, TYPE_ARRAY) }
                    else -> {
                        val size = fixedTypeSize(elemType)
                            ?: throw GgufParseException(ErrorCode.CORRUPT_METADATA, "نوع عنصر مصفوفة غير معروف ($elemType)")
                        if (len > Long.MAX_VALUE / size) throw GgufParseException(ErrorCode.CORRUPT_METADATA, "حجم مصفوفة غير معقول")
                        r.skipFully(len * size)
                    }
                }
            }
            else -> throw GgufParseException(ErrorCode.CORRUPT_METADATA, "نوع قيمة غير معروف ($type)")
        }
    }

    private fun fixedTypeSize(type: Int): Long? = when (type) {
        TYPE_UINT8, TYPE_INT8, TYPE_BOOL -> 1L
        TYPE_UINT16, TYPE_INT16 -> 2L
        TYPE_UINT32, TYPE_INT32, TYPE_FLOAT32 -> 4L
        TYPE_UINT64, TYPE_INT64, TYPE_FLOAT64 -> 8L
        else -> null
    }

    private class GgufParseException(val code: ErrorCode, message: String) : Exception(message)

    private class CountingReader(private val input: InputStream, private val totalSize: Long) {
        private var pos = 0L
        fun position(): Long = pos
        fun checkHeaderLimit() {
            if (pos > MAX_HEADER_BYTES) throw GgufParseException(ErrorCode.CORRUPT_METADATA, "ترويسة أكبر من الحد المسموح")
        }
        private fun readByte(): Int {
            if (pos >= totalSize) throw EOFException()
            val b = input.read()
            if (b < 0) throw EOFException()
            pos += 1
            return b
        }
        fun u8(): Int = readByte()
        fun u16(): Int = readByte() or (readByte() shl 8)
        fun u32(): Int = readByte() or (readByte() shl 8) or (readByte() shl 16) or (readByte() shl 24)
        fun u64(): Long {
            var v = 0L
            for (i in 0 until 8) {
                val b = readByte().toLong()
                v = v or (b shl (8 * i))
            }
            if (v < 0) throw GgufParseException(ErrorCode.CORRUPT_METADATA, "عدد 64-bit غير صالح")
            return v
        }
        fun skipFully(n: Long) {
            if (n < 0) throw GgufParseException(ErrorCode.CORRUPT_METADATA, "طول سالب")
            if (n > totalSize - pos) throw EOFException()
            var remaining = n
            while (remaining > 0) {
                val skipped = input.skip(remaining)
                if (skipped > 0) {
                    pos += skipped
                    remaining -= skipped
                } else {
                    val b = input.read()
                    if (b < 0) throw EOFException()
                    pos += 1
                    remaining -= 1
                }
                if (pos > MAX_HEADER_BYTES) throw GgufParseException(ErrorCode.CORRUPT_METADATA, "ترويسة أكبر من الحد المسموح")
            }
        }
        fun readString(maxBytes: Long = MAX_STRING_BYTES): String {
            val len = u64()
            if (len < 0 || len > maxBytes) throw GgufParseException(ErrorCode.CORRUPT_METADATA, "طول نص غير معقول ($len)")
            if (len > totalSize - pos) throw EOFException()
            val bytes = ByteArray(len.toInt())
            var off = 0
            while (off < bytes.size) {
                val n = input.read(bytes, off, bytes.size - off)
                if (n < 0) throw EOFException()
                off += n
            }
            pos += len
            return String(bytes, StandardCharsets.UTF_8)
        }
    }

    private data class GgmlType(val name: String, val block: Long, val bytes: Long)

    // أنواع ggml الشائعة (block = عدد العناصر في الكتلة، bytes = بايتات الكتلة)
    private val GGML_TYPES: Map<Int, GgmlType> = mapOf(
        0 to GgmlType("F32", 1, 4),
        1 to GgmlType("F16", 1, 2),
        2 to GgmlType("Q4_0", 32, 18),
        3 to GgmlType("Q4_1", 32, 20),
        6 to GgmlType("Q5_0", 32, 22),
        7 to GgmlType("Q5_1", 32, 24),
        8 to GgmlType("Q8_0", 32, 34),
        10 to GgmlType("Q2_K", 256, 84),
        11 to GgmlType("Q3_K", 256, 110),
        12 to GgmlType("Q4_K", 256, 144),
        13 to GgmlType("Q5_K", 256, 176),
        14 to GgmlType("Q6_K", 256, 210),
        15 to GgmlType("Q8_K", 256, 292),
        24 to GgmlType("I8", 1, 1),
        25 to GgmlType("I16", 1, 2),
        26 to GgmlType("I32", 1, 4),
        27 to GgmlType("I64", 1, 8),
        28 to GgmlType("F64", 1, 8),
        30 to GgmlType("BF16", 1, 2)
    )

    private val capturedNumericKeys = setOf(
        "general.alignment", "general.file_type", "general.quantization_version"
    )

    private fun shouldCaptureNumeric(key: String): Boolean =
        key in capturedNumericKeys ||
            key.endsWith(".context_length") ||
            key.endsWith(".embedding_length") ||
            key.endsWith(".block_count")

    private const val TYPE_UINT8 = 0
    private const val TYPE_INT8 = 1
    private const val TYPE_UINT16 = 2
    private const val TYPE_INT16 = 3
    private const val TYPE_UINT32 = 4
    private const val TYPE_INT32 = 5
    private const val TYPE_FLOAT32 = 6
    private const val TYPE_BOOL = 7
    private const val TYPE_STRING = 8
    private const val TYPE_ARRAY = 9
    private const val TYPE_UINT64 = 10
    private const val TYPE_INT64 = 11
    private const val TYPE_FLOAT64 = 12
}
