package com.ainucleus.studio.data.training

/**
 * التقسيم العلمي train/val (منطق نقي قابل للاختبار):
 *  - تجميع الأمثلة حسب وحدة المصدر (مقطع/مستند) ثم توزيع المجموعات كاملة
 *    على train أو val حتى لا تتسرب نفس وحدة المصدر بين التقسيمين.
 *  - بذرة حتمية (FNV-1a) فلا يتغير التقسيم بإعادة التشغيل أو ترتيب البيانات.
 *  - ضمان حد أدنى لعدد أمثلة val وtrain عند الإمكان دون كسر التجميع.
 *  - تدقيق التسرّب: تداخل مصادر + تكرار أسئلة بين train وval.
 */
object ScientificSplit {
    const val MIN_EVAL_SAMPLES = 10
    const val MIN_TRAIN_SAMPLES = 10

    data class ExampleInfo(
        val prompt: String,
        val response: String,
        val split: String,
        val sourceChunkId: Long? = null,
        val sourceDocId: Long? = null,
        val isApproved: Boolean = true,
        val isDuplicate: Boolean = false
    )

    data class AuditResult(
        val trainCount: Int,
        val valCount: Int,
        val valSourceOverlap: Int,
        val crossSplitDuplicates: Int,
        val valEnough: Boolean,
        val trainEnough: Boolean,
        val ok: Boolean,
        val issues: List<String>
    )

    /**
     * الحد الأدنى العلمي لـ val وفق حجم المجموعة المعتمدة:
     *  - ≥ 20 مثالاً: val ≥ 10 (وtrain ≥ 10) — بوابة التقييم/التصدير.
     *  - < 20: val ≥ 1 إن أمكن (لا يمكن بلوغ 10 دون 20 مثالاً، وتبقى البوابة مغلقة حتى تكبر المجموعة).
     */
    fun minValFor(approvedCount: Int): Int = when {
        approvedCount <= 0 -> 0
        approvedCount >= MIN_EVAL_SAMPLES + MIN_TRAIN_SAMPLES -> MIN_EVAL_SAMPLES
        approvedCount >= 2 -> 1
        else -> 0
    }

    /** الحد الأدنى العلمي لـ train وفق حجم المجموعة المعتمدة (10 عند ≥ 20 مثالاً، وإلا 1 على الأقل). */
    fun minTrainFor(approvedCount: Int): Int = when {
        approvedCount <= 0 -> 0
        approvedCount >= MIN_EVAL_SAMPLES + MIN_TRAIN_SAMPLES -> MIN_TRAIN_SAMPLES
        approvedCount >= 2 -> 1
        else -> approvedCount
    }

    /** مفتاح التجميع: المصدر الحرفي إن وُجد، وإلا السؤال/التصنيف كمثال مستقل. */
    fun sourceGroupKey(
        sourceChunkId: Long?,
        sourceDocId: Long?,
        prompt: String,
        category: String = ""
    ): String = when {
        sourceChunkId != null -> "chunk:$sourceChunkId"
        sourceDocId != null -> "doc:$sourceDocId"
        else -> "text:${ArabicText.normalize(category)}|${ArabicText.normalize(prompt)}"
    }

    /**
     * توزيع حتمي على مستوى المجموعات.
     * @param keys مفتاح مجموعة كل مثال (نفس المفتاح = نفس التقسيم دائماً).
     */
    fun assign(
        keys: List<String>,
        valRatio: Float = 0.1f,
        minVal: Int = 1,
        minTrain: Int = 1
    ): List<String> {
        if (keys.isEmpty()) return emptyList()
        val groups = LinkedHashMap<String, MutableList<Int>>()
        keys.forEachIndexed { i, k -> groups.getOrPut(k) { mutableListOf() }.add(i) }
        val cut = (valRatio.coerceIn(0.02f, 0.5f) * 1000).toInt()
        val valKeys = mutableSetOf<String>()
        val trainKeys = mutableSetOf<String>()
        for (k in groups.keys) {
            if (QualityGate.stableHash(k) % 1000 < cut) valKeys.add(k) else trainKeys.add(k)
        }
        fun countOf(set: Set<String>): Int = set.sumOf { groups[it]?.size ?: 0 }
        val orderedByHash = groups.keys.sortedBy { QualityGate.stableHash(it) }

        // ضمان الحد الأدنى لـ val بنقل مجموعات train (بترتيب هاش تصاعدي) ما دام train لن ينزل تحت حده
        if (minVal > 0) {
            for (k in orderedByHash) {
                if (countOf(valKeys) >= minVal) break
                if (k !in trainKeys) continue
                val size = groups[k]?.size ?: 0
                if (countOf(trainKeys) - size < minTrain) continue
                trainKeys.remove(k); valKeys.add(k)
            }
        }
        // ضمان الحد الأدنى لـ train بالعكس
        if (minTrain > 0) {
            for (k in orderedByHash.reversed()) {
                if (countOf(trainKeys) >= minTrain) break
                if (k !in valKeys) continue
                val size = groups[k]?.size ?: 0
                if (countOf(valKeys) - size < minVal) continue
                valKeys.remove(k); trainKeys.add(k)
            }
        }
        return keys.map { if (it in valKeys) "val" else "train" }
    }

    /** تدقيق التقسيم: كفاية العينات + منع تسرّب المصدر/الأسئلة بين train وval. */
    fun audit(
        examples: List<ExampleInfo>,
        minVal: Int = MIN_EVAL_SAMPLES,
        minTrain: Int = MIN_TRAIN_SAMPLES
    ): AuditResult {
        val approved = examples.filter { it.isApproved && !it.isDuplicate }
        val train = approved.filter { it.split == "train" }
        val valSet = approved.filter { it.split == "val" }
        val valPromptNorms = valSet.map { ArabicText.normalize(it.prompt) }.toSet()
        val valChunkIds = valSet.mapNotNull { it.sourceChunkId }.toSet()
        val crossDuplicates = train.count { ex ->
            val norm = ArabicText.normalize(ex.prompt)
            norm.isNotBlank() && norm in valPromptNorms
        }
        val overlap = train.count { ex -> ex.sourceChunkId != null && ex.sourceChunkId in valChunkIds }
        val issues = mutableListOf<String>()
        val valOk = valSet.size >= minVal
        val trainOk = train.size >= minTrain
        if (!valOk) issues += "عينات val غير كافية (${valSet.size}/$minVal)"
        if (!trainOk) issues += "عينات train غير كافية (${train.size}/$minTrain)"
        if (overlap > 0) issues += "تسرّب مصدر بين train وval ($overlap مثال بمقطع مشترك)"
        if (crossDuplicates > 0) issues += "تكرار سؤال بين train وval ($crossDuplicates مثال)"
        return AuditResult(
            trainCount = train.size,
            valCount = valSet.size,
            valSourceOverlap = overlap,
            crossSplitDuplicates = crossDuplicates,
            valEnough = valOk,
            trainEnough = trainOk,
            ok = valOk && trainOk && overlap == 0 && crossDuplicates == 0,
            issues = issues
        )
    }

    /** يستبعد من train أي مثال يسرّب سؤالاً أو مقطع مصدر موجوداً في val (حماية إضافية عند التصدير). */
    fun filterTrainLeakage(
        train: List<ExampleInfo>,
        valSet: List<ExampleInfo>
    ): List<ExampleInfo> {
        val valPrompts = valSet.map { ArabicText.normalize(it.prompt) }.filter { it.isNotBlank() }.toSet()
        val valChunks = valSet.mapNotNull { it.sourceChunkId }.toSet()
        return train.filter { ex ->
            val norm = ArabicText.normalize(ex.prompt)
            norm !in valPrompts && (ex.sourceChunkId == null || ex.sourceChunkId !in valChunks)
        }
    }
}
