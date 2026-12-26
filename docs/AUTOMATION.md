# الأتمتة على GitHub

## سير العمل
1. `ci.yml`: عند كل Push/PR إلى `main`:
   - فحص قوالب التدريب وتشغيل مجموعة بيانات اصطناعية واختبار الأتمتة (`validate_training_assets.py`).
   - اختبارات الوحدة `:app:testDebugUnitTest`.
   - بناء `:app:assembleDebug` مع JNI/CMake ورفع APK كـ Artifact.
2. `release.yml`: عند دفع وسم `v*` أو تشغيل يدوي:
   - بناء `assembleRelease` و`bundleRelease`.
   - نسخ APK/AAB + `SHA256SUMS.txt` ونشر GitHub Release.
3. `train-lora.yml` (تشغيل يدوي):
   - `smoke-cpu`: يتحقق من كامل خط التدريب بدون torch.
   - `self-hosted-gpu`: يستبدل القيم، يفحص البيانات، يدرّب QLoRA/LoRA، يدمج، يحوّل إلى GGUF، يكمّم Q4_K_M، ويسجل النموذج في manifest ويرفع حزمة `model-bundle`.
4. `publish-model.yml` (تشغيل يدوي بعد التدريب):
   - ينزّل `model-bundle` من run محدد، يتحقق من GGUF، يحدّث `models/manifest.json` ويدفعه إلى `main`، وينشر Release باسم `model-<version>` مع GGUF وبطاقة البيانات.
5. `dataset-build.yml`: عند تعديل `datasets/**` أو يدوياً — يفحص بوابة الجودة ويصدّر `dataset-card`.
6. `evaluate-model.yml` (تشغيل يدوي): يفحص مجموعة التحقق وmanifest، ويحسب exact-match وtoken-F1 عند تمرير ملف تنبؤات.
7. `export-gguf.yml` (تشغيل يدوي): ينزّل `merged-model` من run تدريب محدد، يحوّل إلى GGUF ويكمّم ثم يرفع `gguf-bundle` وmanifest مرشحاً.
8. `nightly.yml`: يومياً 02:30 UTC — فحوص الأتمتة والبيانات وتقييم البوابة + اختبارات الوحدة.

## مسار التعلّم المحلي (LearningPipeline)
- يديره `LearningPipelineService` داخل التطبيق (تبويب «مسار التعلّم» في مختبر التدريب) بالخطوات: فهرسة → تقطير → بوابة جودة → تقسيم حسب المصدر (`ScientificSplit`) → تقييم الأساس → حزمة LoRA/QLoRA → استيراد مرشح GGUF → تقييم مقارن (bootstrap) → ترقية بموافقة (أو تلقائية اختيارية) → تقطير علاجي عند الفشل.
- التقسيم في `dataset/{train,val}.jsonl` يتبع سياسة `source_grouped_deterministic`، ويُزال أي تسرّب أسئلة/مقاطع قبل التصدير، ويُسجَّل `crossSplitLeakageRemoved` في `card.json`.
- الترقية الافتراضية تتطلب موافقة المستخدم؛ `autoPromoteModel` في `SettingsRepository` خيار صريح (افتراضياً `false`). المرشح المرفوض يبقى في سجل الإصدارات بحالة `rejected` ولا يستبدل النموذج النشط.

## سلامة النماذج والتشخيص (المرحلة 5)
- **قبل التحميل**: `AppViewModel.loadModel` و`sendChat` (التحميل التلقائي) يمرّان عبر `ModelIntegrityService.verify` (SHA-256 + `GgufInspector` + الحجم المتوقع) عندما يكون `SettingsRepository.verifyModelBeforeLoad` مفعّلاً (افتراضياً `true`). النتيجة تُحدَّث في `ModelEntity` وتُسجَّل في `EvolutionLogEntity` بنوع `model_integrity_check`.
- **التنزيل والاستيراد**: `ResumableDownloader` يتحقق من ترويسة GGUF بعد اكتمال التنزيل ويحذف `.part` عند فشل البصمة/البنية ويضع الحالة `error` برسالة عربية. `importTrainedModel` يرفض GGUF غير الصالح ويسجّل ملخص GGUF وبصمته في بطاقة المرشح. `promoteVersion` يعيد فحص GGUF ويشترط بقاء SHA-256 مطابقاً لبصمة الاستيراد. `LearningPipelineService` يفحص ملف المرشح قبل تحميله ويرفضه تلقائياً عند التلف (استعادة الأساس + تقطير علاجي).
- **فحص جماعي**: شاشة «التشخيص» ومكتبة النماذج تتيحان «فحص الكل» ضمن مهمة `JobKind.MODEL_VERIFICATION` (تقدّم لكل نموذج وإجمالي)، و«تحقق» لنموذج واحد.
- **التقرير**: زر «تشخيص الآن» يشغّل مهمة `JobKind.DIAGNOSTICS` (مع خيار الفحص العميق للترميز/التمثيلات/التوليد)، ويكتب `files/diagnostics_report.txt` القابل للمشاركة/النسخ — دون أي مفاتيح API.
- **فحوص البناء الآلي**: يظل `ci.yml`/`nightly.yml` يشغّلان `:app:testDebugUnitTest` الذي يضم `IntegrityDiagnosticsTest` (فاحص GGUF، SHA-256، قواعد السلامة، تقييم التشخيص، المنسّق) و`DatabaseMigrationTest` (ترحيل 2→3 مع حفظ البيانات ومطابقة 3.json).
- **التحقق المنشور**: `models/manifest.json` و`publish-model.yml` يحملان SHA-256؛ التطبيق يعتمد `sha256Expected` إن وُجد، وإلا البصمة المرجعية المحفوظة عند أول تنزيل/استيراد (TOFU) مع تحذير.

## قاعدة البيانات والاختبار الحي (المرحلة 6)
- **الترحيلات**: `data/db/AppMigrations.kt` يعرّف `SQL_x_y` و`MIGRATION_x_y` وخريطة `sqlByEdge` و`ALL`. `AppDatabase` الإصدار 3 يربط `addMigrations(*AppMigrations.ALL)` بلا ترحيل مدمّر. المخططات المُصدَّرة في `app/schemas/.../{2,3}.json` ويجب إيداعها مع أي تغيير مخطط.
- **حارس CI (`scripts/ci/verify_room_schema.py`)**: يعمل في `ci.yml` و`nightly.yml` و`release.yml` قبل الاختبارات/البناء. يتحقق من إصدار `@Database` ومطابقته لأحدث مخطط، وغياب `fallbackToDestructiveMigration`، واتساق `SQL`/`Migration`/`sqlByEdge` وسلسلة الترحيلات بلا فجوات، ثم يحاكي كل ترحيل عبر sqlite3 ويقارن المخطط الناتج كاملاً مع المخطط الهدف.
- **Release**: `release.yml` يشغّل حارس المخطط و`:app:testDebugUnitTest` قبل `assembleRelease`/`bundleRelease`، ووسمه الافتراضي `v3.4.0`.
- **الاختبار الحي النهائي (`scripts/ci/live_test.sh [apk]`)**: يتطلب جهاز adb متصلًا (`adb get-state = device`) وAPK تصحيح قابل للتصحيح (`run-as`). الخطوات: تثبيت، تشغيل والتحقق من غياب `FATAL EXCEPTION`، سحب قاعدة v3 الجديدة والتحقق من المخطط كاملاً وبصمة `room_master_table`، ثم حقن قاعدة v2 مبنية من `2.json` مع بيانات (نموذج/تقييم/إصدار) وإعادة التشغيل للتحقق من ترحيل Room الحي 2→3 وحفظ البيانات وتحديث البصمة. عند عدم توفر جهاز يخرج السكربت برسالة عربية واضحة دون تعديل أي شيء.
- **التشغيل المحلي عند غياب NDK**: يُستخدم `app/build/manual-jniLibs/arm64-v8a/libainucleus_jni.so` مؤقتاً في `app/src/main/jniLibs/arm64-v8a/` مع تخطي مهمتي CMake (`-x configureCMakeDebug[arm64-v8a] -x buildCMakeDebug[arm64-v8a]`)، والبناء الرسمي الكامل عبر GitHub Actions.

## تحسينات v3.4.0 (RAG + البث + الباكتيست التقني + المعلم)
- **RAG والمعرفة**: تقطيع `SemanticChunker` 480/60/600 مع وحدات سؤال/جواب، سياق RAG 1400/3000، BM25 معجمي أولاً + وضع دلالي اختياري (`ragDenseEnabled` مع كاش LRU)، اقتباس حرفي ورفض ارتكاز < 0.20، وتنظيف `TextExtractor` (NFKC + إزالة محارف الاتجاه + `sortByPosition`) مع تحذيرات ورفض الاستيراد الفارغ.
- **البث والإلغاء**: `nativeGenerateStream` بتجميع UTF-8 + `g_stop_requested`/`nativeRequestStop`؛ `InferenceGateway.chat(onToken)` و`AppViewModel.chatPartial/stopChat`؛ واجهة المحادثة تعرض البث والمؤقّت وزر الإيقاف والمصادر/الدرجات/الارتكاز.
- **الباكتيست التقني**: `TechnicalSignalEngine` نقي حتمي (EMA 8/21 + RSI 14 + اختراق 10 + ATR 14) و`BacktestMode.TECHNICAL` افتراضي في الواجهة؛ وضع LLM بسقوف `maxSignalCalls`/`maxLessonCalls`/`eventCooldown` وتقدير مسبق للاستدعاءات.
- **المعلم والتقسيم**: بوابة `QualityGate` على أمثلة المعلم بدفعات ≤ 5 وإعادة محاولة أصغر عند المهلة و`maxAttempts=1`؛ `sourceRef`؛ `ScientificSplit.minValFor/minTrainFor` (10/10 عند ≥ 20 معتمداً، 1/1 للأصغر) وبوابات `audit.ok` قبل التصدير/الحزمة/التقييم؛ `TeacherUiState` وبطاقة حالة المعلم الثابتة.
- **CI/الاختبارات**: 18 فئة و164 اختبار وحدة (منها 6 لـ`TechnicalSignalEngine`)، حارس Room الإصدار 3 بلا تغيير مخطط، وبناء APK الرسمي يتضمن JNI/CMake الجديد. التفاصيل في `docs/FIXES_v3.4.0.md`.

## مجموعة العينة
`datasets/sample/` (13 تدريب / 3 تحقق) تُستخدم للتحقق السريع من المسارات وجدولة الفحوص. التدريب الحقيقي يستخدم `datasets/current/`.

## متطلبات التدريب الحقيقي
- Runner خاص بوسمين `self-hosted` و`gpu` (أو GPU cloud مربوط بالمستودع) لأن runners العامة على GitHub لا تملك GPU.
- مجموعة البيانات تُوضع في `datasets/current/{train,val}.jsonl` (أو مسار يحدده المشغّل).
- متطلبات Python في `app/src/main/assets/training/requirements.txt`.

## الأسرار
- لا تُخزن أي مفاتيح API أو keystore في المستودع.
- استخدم GitHub Secrets وبيئات محمية (Environments) لبوابة الموافقة البشرية.
- مخرجات النماذج الكبيرة تُنشر في Releases/Artifacts وليس في Git.
