# تقرير إصلاحات v3.4.0 (versionCode 19)

**التاريخ:** 2026-12-26  
**المصدر:** أولويات `docs/TEST_REPORT_v3.3.1.md` (القسم 8) + نقاط تحسين تجربة الاستخدام والباكتيست التقني.  
**السياسة:** لم يتغيّر مخطط Room (يبقى الإصدار 3)؛ كل الحقول الجديدة Kotlin فقط. لا تدريب على val، لا lookahead، محاكاة ورقية فقط.

---

## 1) مطابقة أولويات تقرير v3.3.1 بالتنفيذ

| # | الأولوية في التقرير | ما نُفِّذ في v3.4.0 | الملفات الرئيسية |
|---|---|---|---|
| 1 | **إصلاح RAG**: تقطيع 300–600 حرف حسب وحدات السؤال/الجواب، إلغاء قصّ 600 حرف، تطبيع `وCHoCH` وإبقاء `BOS`/`CHoCH` رموزاً مستقلة، رفع الوزن المعجمي/العبارات وإضافة BM25 محلي | `SemanticChunker` هدف 480/تداخل 60/سقف 600 مع وحدات سؤال/جواب؛ `ArabicText.SCRIPT_BOUNDARY` يفصل العربية/اللاتينية (`وCHoCH` → `و choch`)؛ `RagService` BM25 مع مكافأة العنوان والعبارة الكاملة وMMR؛ سياق 1400 حرف/مصدر و3000 إجمالاً بدل 600/1800؛ `TextExtractor` NFKC + إزالة محارف الاتجاه + `sortByPosition` + تحذيرات؛ رفض الاستيراد إن لم تُنتج مقاطع | `RagService.kt`، `SemanticChunker.kt`، `TextExtractor.kt`، `KnowledgeRepository.kt`، `Distillation.kt` |
| 2 | **معالجة ضعف نموذج 0.5B**: اقتباس حرفي عند تطابق السؤال + رفض الإجابة غير المدعومة + إظهار درجة الارتكاز | `extractLiteralAnswer` يعيد جواب المصدر حرفياً مع `[S1]` عند تطابق قوي للسؤال/العنوان؛ `QualityGate.grounding` يحسب الارتكاز؛ رفض الرد إذا كان < 0.20 برسالة عربية واضحة؛ عرض درجة الارتكاز والمصادر والدرجات في فقاعة المحادثة | `RagService.kt`، `ChatScreen.kt`، `AppViewModel.kt` |
| 3 | **السرعة وتجربة الانتظار**: استرجاع معجمي أولاً، تخزين مؤقت، بث، زر إلغاء، مؤقّت/عدد رموز | BM25 بلا تضمين افتراضياً (الوضع الدلالي اختياري `ragDenseEnabled` مع كاش LRU)؛ بث رموز عبر `chatStream`/`onToken` و`generateStream` بتجميع UTF-8؛ إلغاء تعاوني ذرّي `g_stop_requested` + `stopChat()`؛ مؤقّت وعدّاد أحرف وزر إيقاف | `InferenceGateway.kt`، `LlmEngineImpl.kt`، `NativeLlama.kt`، `native_llama.cpp`، `ChatScreen.kt`، `AppViewModel.kt` |
| 4 | **المعلم والتقسيم**: بوابة جودة فعلية، مصدر، val ≥ 10 أو منع الاعتماد/التصدير، إعادة محاولة عند المهلة بطلب أصغر (≤5/دفعة) | `generateExamples` يطبّق `QualityGate.evaluate` بدفعات ≤ 5، يعيد المحاولة مرة واحدة بطلب أصغر عند المهلة مع رسالة عربية، ويستخدم `maxAttempts=1` للميزانية؛ `sourceRef` مسجّل؛ `minValFor/minTrainFor` يفرض 10/10 عند ≥ 20 معتمداً و1/1 للمجموعات الأصغر؛ احترام `isApproved`؛ بوابات `audit.ok` قبل التصدير/الحزمة/التقييم | `TeacherService.kt`، `ScientificSplit.kt`، `TrainingRepository.kt`، `EvaluationService.kt` |
| 5 | **شفافية الواجهة**: بطاقة حالة ثابتة/تقدم، تقدم الاسترجاع والتقييم، المصادر والدرجات داخل المحادثة | `TeacherUiState` موحّد في `AppViewModel` وبطاقة «حالة المعلم» ثابتة (رسالة + تقدّم + عدّاد طلبات + تخصص + تصفير)؛ مؤشر تقدم أثناء استرجاع المعرفة وعرض عدد المقاطع وزمن الاسترجاع؛ فقاعة المحادثة تعرض المصادر والدرجات والارتكاز وشارة الاقتباس | `AppViewModel.kt`، `TeacherScreen.kt`، `KnowledgeScreen.kt`، `ChatScreen.kt` |
| 6 | **التخصص**: ربط برومبتات المعلم والمعرفة المحلية بملف التخصص | `SpecializationProfile` يُمرَّر إلى `RagService.buildSystemPrompt/buildGroundedPrompt` وإلى `TeacherService.generateExamples/fetchKnowledge` و`DistillPrompts` (المجال/التخصصات الفرعية/اللغة)، وتظهر في شاشة المعلم | `RagService.kt`، `TeacherService.kt`، `Distillation.kt`، `TeacherScreen.kt` |

---

## 2) تحسينات إضافية (نقاط الصور + الباكتيست التقني)

- **باكتيست تقني حتمي بلا LLM (`TechnicalSignalEngine` + `BacktestMode.TECHNICAL`)**: EMA 8/21 + RSI 14 + اختراق 10 شموع + ATR 14 (وقف 1.5×ATR/هدف 2.5×ATR) + تأكيد فريم أعلى اختياري + دروس تقنية محلية. الواجهة تستخدمه افتراضياً (فوري/قابل للتكرار)، ووضع LLM له سقف استدعاءات (1–200) وحد للدروس وتهدئة أحداث مع تقدير مسبق للزمن/الاستدعاءات وإلغاء تعاوني. `BacktestConfig.mode` يبقى افتراضياً `LLM` للحفاظ على السلوك السابق والاختبارات.
- **تقوية استيراد المعرفة**: `ImportResult(documentId, chunks, pages, warning)`؛ رفض المستند إذا لم يُستخرج نص أو لم تُنتج مقاطع (`IllegalStateException` برسالة عربية)؛ عرض عدد الصفحات/المقاطع والتحذيرات في الواجهة.
- **تحسينات المعرفة**: زر حذف مع تأكيد (سابق v3.3.1) + عرض المقاطع المسترجعة وأزمنة الاسترجاع ومؤشر تقدم.
- **إعادة تشغيل البث الآمن**: `NativeLlama.generateStream` يجمع وحدات UTF-8 غير المكتملة قبل إرسالها إلى Kotlin، والجسر يستخدم `Function1<String, Any?>` صريحاً؛ سقف التوليد الأصلي 1024 بدل 512.

---

## 3) الاختبارات والتحقق

- **اختبارات الوحدة:** 18 فئة، **164 اختباراً، 0 فشل/خطأ** (`adev ./gradlew :app:testDebugUnitTest --console=plain`).
  - جديد/موسّع: `TechnicalSignalEngineTest` (6 اختبارات: EMA/RSI/ATR، إشارة طويلة/قصيرة، حدود البيانات، الثبات)، `RagLogicTest` (+2)، `ChunkerTest` (+2: تطبيع الأشكال العربية والفقرات)، `DistillationLogicTest` (+1: فصل `وCHoCH`)، `ScientificEvalTest` (+1: حدود `minValFor/minTrainFor`).
- **حارس Room:** `python3 scripts/ci/verify_room_schema.py` → ناجح (الإصدار 3، الترحيلات `[(2, 3)]`، 4 عبارات) — لم يتغير المخطط.
- **أصول التدريب:** `python3 scripts/training/validate_training_assets.py` → ناجح.
- **CI الرسمي:** Run `51890458382` **نجح** للالتزام `36b0522` (https://github.com/aljradiaa-code/ai-nucleus-studio/actions/runs/51890458382) — وظيفة التدريب/الأصول 10ث، وظيفة الأندرويد 6د14ث (اختبارات الوحدة 164/164 + حارس المخطط + بناء `app-debug.apk` مع NDK/CMake/JNI الجديد).
- **APK الرسمي v3.4.0 (19):** 110,335,210 بايت (105.2 MiB) · SHA-256 `1cb07bc14d45ac306e55c0e06bb60cc81f9bd51969811706ac3687ff043a32de` · `aapt2` يؤكد `versionCode='19' versionName='3.4.0'` · `lib/arm64-v8a/libainucleus_jni.so` (62,048 بايت) يتضمن `nativeGenerateStream` و`nativeRequestStop` · منزَّل في `/data/user/0/ai.antigem/files/home/projects/ai-nucleus-studio/ai-nucleus-studio-v3.4.0-debug.apk` و`/sdcard/Download/ai-nucleus-studio-v3.4.0-debug.apk`.
- **نواقص بيئة الاختبار:** الاختبار الحي على الجهاز (`scripts/ci/live_test.sh`) ما زال متوقفاً على ADB/Shizuku/root غير المتوفرة؛ لم يُختبر نموذج 0.5B ميدانياً بعد التعديلات، لذا يبقى اختبار جودة الإجابات والتقطيع على كتاب حقيقي مطلوباً عند توفر جهاز/بيانات.

---

## 4) الالتزامات المرتبطة

- `0fd2fa8` fix(rag): improve chunking, BM25 retrieval, literal answers and grounding
- `45a5570` fix(inference): add token streaming, cooperative stop and 1024-token budget
- `1817c55` feat(backtest): add deterministic technical mode and LLM call caps
- `24f7e29` fix(teacher): quality-gate teacher examples and enforce scientific split gates
- `b7355a8` feat(ui): stream chat with sources, teacher status card and profile-aware prompts
- `cb841bb` fix(rag): add dense retrieval toggle in settings and normalization boundary test
- `36b0522` fix(version): bump to 3.4.0 and document RAG, streaming, technical backtest and teacher fixes
- ثم إيداع توثيق CI/APK النهائي.
