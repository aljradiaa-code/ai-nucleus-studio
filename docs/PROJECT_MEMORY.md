# ذاكرة مشروع AI Nucleus Studio — تقرير الحالة والبناء (آخر تحديث: 2026-12-26)

> هذا الملف هو المرجع الكامل لأي محادثة جديدة. الملخص السريع والقواعد الإلزامية في `AGENTS.md` بالجذر.
> التوثيق المرتبط: `RELEASE_NOTES.md` (سجل الإصدارات) · `docs/FIXES_v3.4.0.md` (تقرير إصلاحات v3.4.0 ومطابقة أولويات تقرير v3.3.1 — الأحدث) · `docs/TEST_REPORT_v3.3.1.md` (تقرير الاختبار العملي v3.3.1 من البداية مع RAG) · `docs/TEST_REPORT_v3.3.0.md` (نقاط الاختبار العملي v3.3.0 وإصلاحاتها والمتبقي) · `docs/ARCHITECTURE.md` · `docs/AUTOMATION.md` · `README.md` · `TRAINING_LAB.md`.

---

## 1) نظرة عامة وسياسة المشروع
**AI Nucleus Studio** تطبيق أندرويد (Kotlin/Compose + JNI/llama.cpp) لمختبر تعلّم وتقطير نماذج لغوية صغيرة على الجهاز، مع RAG ومعرفة، مختبر تدريب LoRA/QLoRA (تصدير حزمة Colab + استيراد GGUF)، تقييم علمي، ومسار تعلّم مغلق بضغطة واحدة، ومحاكاة تداول ورقية وتحليل فني.

**السياسة الثابتة (غير قابلة للتفاوض):**
1. بحث/تعليم ومحاكاة **ورقية فقط** — لا تنفيذ صفقات حقيقية ولا مفاتيح منصات تداول حقيقية.
2. **لا نظرة مستقبلية** في الباكتست: التنفيذ عند إغلاق الشمعة، SL/TP من الإشارة (افتراضي 2%/4%)، أولوية الوقف عند تلامس الشمعة نفسها، معالجة الفجوات، حجم المركز من مسافة الوقف.
3. **لا تدريب على val**؛ تقسيم علمي حسب وحدة المصدر (مقطع/مستند) مع تدقيق تسرّب (تداخل مصادر = 0، تكرار أسئلة = 0، val ≥ 10، train ≥ 10). يُطبَّق في التقطير وإعادة التقسيم والتصدير.
4. **تقييم بلا حكم LLM**: exact-match مطبَّع + token-F1 + تغطية + keyword-recall + تشابه التمثيلات كطبقة ثانية فقط؛ عينات val ببذرة ثابتة (`EVAL_SEED`)؛ bootstrap مقترن (400 عينة) لحساب فترة ثقة فرق الدقة؛ بوابة دقة + تسامح تراجع (5% دقة، 4% F1) + حد ثقة أدنى؛ حكم «بيانات غير كافية» عند val < 10.
5. **بوابة موافقة بشرية** قبل ترقية النموذج افتراضياً؛ الترقية التلقائية خيار صريح في الإعدادات. عند فشل المرشح: رفض تلقائي + استعادة الأساس + تقطير علاجي لنقاط الضعف.
6. **سلامة النماذج**: لا يُحمَّل نموذج غير متحقق/تالف/مفقود/مبتور/غير مطابق للبصمة؛ SHA-256 + فاحص GGUF + الحجم المتوقع + وجود موترات؛ أول فحص بلا بصمة مرجعية يحفظ الخط الأساس (TOFU) مع تحذير معلوماتي؛ البصمة المتوقعة تُقارن بغض النظر عن حالة الأحرف.
7. **التشخيص** قراءة فقط، تقريره عربي قابل للمشاركة **بلا أي مفاتيح API** (فقط «مضبوط/غير مضبوط»)، يُحفظ في `files/diagnostics_report.txt`.
8. **قاعدة البيانات**: ترحيلات صريحة غير مدمّرة (`ALTER TABLE ... ADD COLUMN` فقط)؛ يُمنع `fallbackToDestructiveMigration`؛ المخططات المُصدَّرة مُودَعة في `app/schemas/.../{2,3}.json`.
9. **الخصوصية**: لا أسرار/مفاتيح في المستودع؛ `.gitignore` يستثني build/.gradle/keystore إلخ (تحقق منه عند الحاجة).

---

## 2) الحالة الحالية (لحظة حفظ الذاكرة)

| العنصر | القيمة |
|---|---|
| الإصدار | **3.4.0** — `versionCode 19` (`app/build.gradle.kts`) |
| الفرع | `main` متزامن مع `origin/main` (0 ahead / 0 behind) |
| آخر إيداع كود | إيداعات v3.4.0: `0fd2fa8` (RAG) → `45a5570` (inference/stream) → `1817c55` (backtest) → `24f7e29` (teacher/split) → `b7355a8` (UI) → `cb841bb` (dense toggle + test) → `36b0522 fix(version): bump to 3.4.0 and document RAG, streaming, technical backtest and teacher fixes` → إيداع توثيق CI/APK النهائي |
| المستودع | `https://github.com/aljradiaa-code/ai-nucleus-studio.git` · `gh` مسجّل باسم `aljradiaa-code` (scopes: gist, read:org, repo, workflow) |
| حالة المراحل | **0–6 منجزة** وفق الجدول الزمني المحدّث + إصلاحات v3.3.1 + إصلاحات v3.4.0 (أولويات تقرير v3.3.1 + الباكتيست التقني) |
| الاختبارات | **164/164 ناجحة، 0 فشل، 0 أخطاء** (18 فئة) |
| CI الرسمي | Run `51890458382` **نجح** للالتزام `36b0522` (وظيفة التدريب 10ث، وظيفة الأندرويد 6د14ث: 164 اختباراً + حارس Room + بناء APK بـ NDK/CMake/JNI الجديد) — https://github.com/aljradiaa-code/ai-nucleus-studio/actions/runs/51890458382 |
| APK الرسمي | **v3.4.0 (19) جاهز** — 110,335,210 بايت (105.2 MiB) · SHA-256 `1cb07bc14d45ac306e55c0e06bb60cc81f9bd51969811706ac3687ff043a32de` · `libainucleus_jni.so` 62,048 بايت يتضمن `nativeGenerateStream` و`nativeRequestStop` · في مجلد العمل و`/sdcard/Download/ai-nucleus-studio-v3.4.0-debug.apk` (APK v3.3.1 القديم ما زال متاحاً) |
| الاختبار الحي | **لم يُنفَّذ على الجهاز** — يتوقف على اتصال ADB (غير متصل) |
| التثبيت على الجهاز | **مثبّت فعلياً v3.3.1 (18)** — لم يُثبَّت 3.4.0 بعد (يحتاج تثبيتاً يدوياً من `/sdcard/Download/`) |
| الاختبار العملي v3.3.1 | **مُنفَّذ من البداية مع تفعيل RAG (2026-12-26)** — التقرير الكامل: `docs/TEST_REPORT_v3.3.1.md`؛ أولوياته عُولجت في v3.4.0 (`docs/FIXES_v3.4.0.md`) |

**ملاحظة عن الدفع:** دُفعت إيداعات v3.4.0 الستة واحداً تلو الآخر (دفعات صغيرة) إلى `origin/main`، ثم إيداع رفع الإصدار والتوثيق `36b0522`؛ نجح CI للالتزام `36b0522` (run `51890458382`) ونُزِّل APK الرسمي v3.4.0 (19) وتحقّق منه ووُضع في المسارين.

---

## 3) الجدول الزمني للمراحل (من صورة الجدول المحدّث)

| المرحلة | المحتوى | الالتزام |
|---|---|---|
| 0 | تثبيت الأساس + إصلاح مرجع المحرك | ضمن الأساس قبل `2db90f2` / داخل `2db90f2` |
| 1 | `JobManager` + `InferenceGateway` | `2db90f2 refactor(core): add AppContainer, JobManager and InferenceGateway` |
| 2 | إصلاح الباكتيست والتقييم وثبات الحالة | `b429bf4 refactor(trading): isolate backtest simulator and harden evaluation state` |
| 3 | توحيد الصفحات + الشارت الحي للباكتست | `b5a32b6 refactor(ui): unify screens, shared live chart and backtest replay (phase 3)` |
| 4 | التقييم العلمي + حلقة الأتمتة الكاملة | `ba37146 refactor(learning): add scientific evaluation and one-click learning pipeline (phase 4)` |
| 5 | سلامة النماذج + التشخيص | `06f558b refactor(integrity): add model integrity verification and diagnostics (phase 5)` |
| 6 | ترحيل قاعدة البيانات + CI + الاختبار الحي النهائي | `17343ca refactor(database): add Room migration 2->3, CI schema guard and live test (phase 6)` |

قبل هذه الالتزامات: `93c1bd9 ci: add dataset gate, model evaluation, GGUF export and nightly workflows` (وهو آخر ما كان على origin قبل الدفع).

---

## 4) النسخة الأخيرة v3.4.0 (إصلاح RAG + البث/الإلغاء + الباكتيست التقني + المعلم/التقسيم) — فوق v3.3.1

**الهدف:** تنفيذ أولويات تقرير الاختبار العملي v3.3.1 (القسم 8) + نقاط تحسين تجربة الاستخدام + باكتيست تقني بلا LLM. **لم يتغيّر مخطط Room (الإصدار 3).** التفاصيل الكاملة والمطابقة في `docs/FIXES_v3.4.0.md`، والملخص:

- **RAG (`0fd2fa8` + `cb841bb`):**
  - `SemanticChunker`: الهدف 480 حرفاً، التداخل 60، السقف الصارم 600 (بدل ~4000)، إبقاء وحدات السؤال/الجواب معاً، إزالة الجمل المتكررة.
  - `RagService`: استرجاع BM25 معجمي أولاً (df/idf، k1=1.2، b=0.75، مكافأة عنوان 0.15/تطابق عبارة 0.25، MMR 0.8/0.2)؛ التضمين اختياري `ragDenseEnabled` (افتراضياً `false`) مع كاش LRU 32 ووزن 0.65 معجمي + 0.35 دلالي عند تفعيله؛ `PER_SOURCE_CHARS=1400`، `MAX_CONTEXT_CHARS=3000`، `ANSWER_MAX_TOKENS=384`، `LOW_GROUNDING_THRESHOLD=0.20f`.
  - وضع «اقتباس حرفي» (`extractLiteralAnswer`) يعيد جواب المصدر مع `[S1]` عند تطابق قوي للسؤال/العنوان؛ رفض الإجابة إذا كانت درجة `QualityGate.grounding` < 0.20 (إلا إذا بدت رفضاً واضحاً)؛ التخصص `SpecializationProfile` يُمرَّر إلى `buildSystemPrompt`/`buildGroundedPrompt`.
  - `Distillation.kt` (`ArabicText`): `SCRIPT_BOUNDARY` يفصل العربية/اللاتينية (`وCHoCH` → `و choch`)؛ `DistillPrompts.topicExamples` يقبل `subTopics` و`QualityGate` يستخدم التطبيع الجديد.
  - `TextExtractor`: `sanitizeExtractedText` (NFKC + إزالة محارف الاتجاه + تطبيع المسافات/الفقرات)، `sortByPosition` لـ PDF، تحذيرات عربية للـ PDF الصوري/منخفض النص/الفشل، `ExtractionResult.warning`؛ `KnowledgeRepository.importDocument` يعيد `ImportResult(documentId, chunks, pages, warning)` ويرفض إذا لم يُستخرج نص/مقاطع؛ `SettingsRepository.ragDenseEnabled`.
- **البث والإلغاء (`45a5570`):** `LlmEngine.chatStream`/`requestStop`، `InferenceGateway.chat(onToken)`/`requestStop()`، `NativeLlama.generateStream` (كائن `Function1<String, Any?>` صريح) + `requestStop`، `native_llama.cpp`: `std::atomic<bool> g_stop_requested`، `nativeRequestStop`، سقف 1024، تجميع وحدات UTF-8 غير المكتملة قبل إرسالها إلى Java؛ `LlmEngineImpl` سقف 1024. `AppViewModel`: `chatPartial`، `ChatMessage` (مصادر/درجات/ارتكاز/زمن/اقتباس/إلغاء)، `sendChat` يستخدم `onToken`، `stopChat()` يطلب الإيقاف الأصلي ويلغي `CHAT_GENERATION`؛ `ChatScreen`: فقاعة بث بمؤقّت/أحرف + زر إيقاف + شارات المصادر/الدرجة/الارتكاز/الاقتباس.
- **الباكتيست التقني (`1817c55`):** `TechnicalSignalEngine` نقي حتمي: EMA 8/21، RSI 14، اختراق 10 شموع، ATR 14 (وقف 1.5×/هدف 2.5×)، تأكيد فريم أعلى اختياري (`higherTf`)، دروس تقنية محلية؛ `BacktestMode { TECHNICAL, LLM }`، `BacktestConfig.mode` افتراضي LLM، `maxSignalCalls`/`maxLessonCalls`/`eventCooldown` (0 = بلا قيد)، `Trade.signalCalls/lessonCalls/mode`؛ `Engines.kt` يمرّر `TechnicalSignalEngine` والإحصاءات؛ `BacktestSimulator` يطبّق السقوف والتهدئة؛ `AppViewModel`: `backtestConfig`/`estimateBacktest`/`runBacktestJob`؛ `BacktestScreen`: الوضع التقني افتراضي، إدخال سقف LLM (1–200)، تقدير الشموع/الاستدعاءات/الزمن، المؤشر والتقدم والإلغاء، وعرض الوضع/الاستدعاءات في النتائج. اختبار `TechnicalSignalEngineTest` (6).
- **المعلم/التقسيم (`24f7e29`):** `ScientificSplit.minValFor/minTrainFor` (≥20 معتمداً → 10/10، 2..19 → 1/1، 0/1 → 0/0/1)؛ `TeacherService.generateExamples` ببوابة `QualityGate.evaluate` فعلية (درجة/لغة/تكرار/جودة، `QUALITY_THRESHOLD=0.6`، `BATCH_SIZE=5`)، `sourceRef` مسجّل، إعادة محاولة واحدة بطلب أصغر عند المهلة مع رسالة عربية، `chat(maxAttempts=1)`؛ `fetchKnowledge` يستخدم البروفايل ويقطّع بـ 480؛ `saveDataset` يحترم `isApproved` ويقسّم بـ min thresholds ويسجّل تدقيقاً؛ `TrainingRepository` يمنع التصدير/الحزمة قبل `audit.ok`؛ `EvaluationService.splitAuditBlockNote`. اختبار `ScientificEvalTest` (+1: `minValAndTrainThresholdsFollowScientificGate`).
- **الواجهة والتخصص (`b7355a8` + `cb841bb`):** `TeacherUiState(busy, progress, message, ok)` في `AppViewModel` مع `testTeacherConnection`/`generateTeacherDataset`/`fetchTeacherKnowledge`/`resetTeacherRequests`؛ `TeacherScreen` أُعيدت كتابتها ببطاقة «حالة المعلم» ثابتة (تخصص + تقدّم + رسالة + عدّاد طلبات/تصفير) والعداد يُعاد بناؤه عبر `key(ui, requestTick)`؛ `KnowledgeScreen` يعرض عدد المقاطع وزمن الاسترجاع ومؤشر تقدم `LinearProgressIndicator`؛ `SettingsScreen` مفتاح «الاسترجاع الدلالي»؛ `Distillation/DistillPrompts` تستخدم `SpecializationProfile`.
- **الاختبارات (`0fd2fa8`..`cb841bb`):** 18 فئة / **164 اختباراً** ناجحة محلياً وعلى CI؛ حارس Room ناجح (3، `[(2, 3)]`)؛ أصول التدريب ناجحة. `ChunkerTest` صُحّح: أشكال «مرحبا» الصحيحة `\uFEE3\uFEAE\uFEA2\uFE92\uFE8D`، والفقرات `\n\n` مقابل سطر واحد `\n`.
- **CI:** run `51888802835` نجح للالتزام `cb841bb` (وظيفة التدريب ~9ث، وظيفة الأندرويد 3د42ث: اختبارات + بناء debug APK بـ NDK/CMake/JNI الجديد مع `nativeRequestStop`/UTF-8) — https://github.com/aljradiaa-code/ai-nucleus-studio/actions/runs/51888802835
- **التوثيق والإصدار:** `app/build.gradle.kts` → 3.4.0/19؛ `release.yml` الوسم الافتراضي v3.4.0؛ `RELEASE_NOTES.md` قسم v3.4.0؛ `docs/FIXES_v3.4.0.md` جديد؛ تحديث `ARCHITECTURE`/`AUTOMATION`/`README`/`PROJECT_MEMORY`/`AGENTS`/`TEST_REPORT_v3.3.1`.
- **ملاحظة بيئة:** البناء المحلي (بدون NDK) يستخدم JNI القديم؛ لا بد من APK الرسمي من CI لتضمين تعديلات `native_llama.cpp`. الاختبار الحي ما زال متوقفاً على ADB غير المتصل.

---

## 4-سابق) النسخة v3.3.1 (إصلاحات تجربة الاستخدام والأداء) — فوق المرحلة 6

**الهدف:** إصلاح نقاط الضعف المرصودة عملياً في v3.3.0: تمرير القائمة الجانبية، إخفاء مفاتيح API، تغذية راجعة أوضح، اختبار اتصال المعلم بمحاولة واحدة ورسائل عربية، حذف مستندات المعرفة ذرّياً، وتقليص سياق RAG وبرومبت ReAct لتسريع الباكتيست.

> **سجل النقاط الكامل:** `docs/TEST_REPORT_v3.3.0.md` — جدول النقاط الاثنتي عشرة المرصودة في الاختبار العملي على v3.3.0 ↔ الإصلاحات المنفذة في v3.3.1 (مع الالتزامات والملفات والاختبارات) ↔ المتبقي (التثبيت والاختبار الميداني وإعادة الاختبار اليدوي، الفجوات الاختبارية، والتحسينات الاختيارية).

### 4.0 الاختبار العملي v3.3.1 من البداية مع RAG (2026-12-26) — `docs/TEST_REPORT_v3.3.1.md`

أُجري اختبار عملي شامل على النسخة المثبّتة فعلياً `3.3.1 (18)` مع تفعيل RAG (النموذج `qwen2.5-0.5b-instruct-q4_k_m`، سياق 2048، خيوط 4، K=4، بوابة جودة 0.75). أهم النتائج:

- **سليم:** التشخيص 16 فحصاً (15 سليم + 1 معلومة، 0 خطأ)، المكتبة 12 مقطعاً مفهرسة 100%، جلب 100 شمعة XAU/USD في 1.9 ثانية، المحفظة الورقية، المعلم الخارجي متوافق مع OpenAI (اختبار الاتصال 8.0 ثانية؛ 10 أمثلة في ~178 ثانية؛ تقطير مثالين في 208.5 ثانية بجودة 1.00؛ الرصيد 192/200).
- **RAG غير موثوق:** استرجاع BOS/CHoCH استغرق 33.7 ثانية وأعطى المقطع الصحيح ثانياً (0.64) لكن التقطيع 800 كلمة/4000 حرف + قصّ `PER_SOURCE_CHARS=600` + وزن دلالي 0.65 لنموذج 0.5B + تطبيع `وCHoCH` يمنع وصول التعريف كاملاً. المحادثة مع RAG: 56.4 ثانية (إجابة معكوسة M5/M15)، ~173 ثانية (مطابقة ممتازة لكتاب كنس السيولة)، ~209 ثوانٍ (هلوسة في BOS/CHoCH).
- **نموذج 0.5B ضعيف:** يقلب المعنى ويهلوس، وبدون RAG يعطي نصاً مهلوَساً («ما هو الذهب؟»).
- **المعلم والتقسيم:** أمثلة المعلم المولّدة بجودة ثابتة 0.50 بلا مصادر و10/10 معتمدة تلقائياً؛ train/val = 8/2؛ val < 10 في المجموعات الصغيرة ولا يمكن رفعها للحد الأدنى إلا عبر ≥20 مثالاً + «إعادة تقسيم» أو مسار التعلّم المغلق (target 40، minVal 10)؛ إعادة محاولة المهلة تستهلك الميزانية (طلبان لتقطير مثالين).
- **التقييم:** اختبار الاستيعاب 1/3 = 33% (فشل بوابة 75%، exact 0%، token-F1 0.0، keyword-recall 16.6%، 15,072 ms/سؤال)؛ تقييم val واسترجاع RAG غير متاحين لعدم وجود أمثلة val.
- **لم تُختبر:** الباكتيست (CSV)، التصدير/المشاركة، المسار المغلق كاملاً، الترقية/التدريب.
- **أولويات التطوير (القسم 8 من التقرير):** إصلاح RAG أولاً (تقطيع حسب وحدة السؤال/الجواب 300–600 حرف، إلغاء قصّ 600 حرف، تطبيع `و`/اللواحق وإبقاء `BOS`/`CHoCH`، FTS/BM25 ورفع الوزن المعجمي)؛ معالجة ضعف 0.5B (نموذج أكبر أو وضع اقتباس حرفي مع رفض غير المدعوم)؛ السرعة والبث والإلغاء؛ بوابة جودة ومصدر لأمثلة المعلم ورفع val تلقائياً؛ ربط التخصص بالبرومبت.

- **الواجهة (4efa957):** `AppNavigation.kt` (قائمة جانبية قابلة للتمرير)؛ `CommonComponents.kt` (`SecretTextField`)؛ `SettingsScreen.kt` (إخفاء مفتاح Twelve Data + زر «فتح شاشة التشخيص»)؛ `TeacherScreen.kt` (إخفاء مفتاح المعلم + تعطيل زر الاختبار أثناء التنفيذ).
- **المعلم (79b4c58):** `TeacherService.kt` (`TeacherApiException`, `TeacherErrorMessages` برسائل عربية، `testConnection` بمحاولة واحدة، محاسبة كل محاولة شبكة على الميزانية) + `TeacherErrorTest.kt` (6 اختبارات).
- **التغذية الراجعة (88f1f5c):** `ModelStoreScreen.kt` (نتيجة آخر مهمة `MODEL_VERIFICATION`)؛ `SpecializationScreen.kt` (رسالة حفظ)؛ `TrainingScreen.kt` (بطاقة نتيجة التقطير فوق شريط التقدم)؛ `BacktestScreen.kt` (رسالة جاهزية عند اكتمال الفريمات الأربعة).
- **المعرفة (4084e69):** `KnowledgeRepository.deleteDocument` يحذف المقاطع ثم المستند في `withTransaction` ويعيد عدد المقاطع؛ `AppViewModel.deleteKnowledgeDocument`؛ `KnowledgeScreen.kt` (زر حذف + تأكيد + حالة مكتبة).
- **الأداء (a5b7632):** `RagService.kt` (`PER_SOURCE_CHARS=600`, `MAX_CONTEXT_CHARS=1800`, `ANSWER_MAX_TOKENS=256`, `buildGroundedContext`); `ReActEngine.kt` (`MAX_OUTPUT_TOKENS=110`، سياق سطر لكل فريم، برومبت مختصر) + اختبارات `RagLogicTest` (+4) و`TradingTest` (+2).
- **الإصدار (fc0fa29):** `app/build.gradle.kts` 3.3.1/18، `RELEASE_NOTES.md`، `README.md`، `docs/AUTOMATION.md`، `.github/workflows/release.yml` (الوسم الافتراضي v3.3.1).
- **الاختبارات:** 152/152 (17 فئة) محلياً وعلى CI؛ حارس Room ناجح.

---

## 4-سابق) النسخة v3.3.0 (المرحلة 6) — التغييرات والهدف

**الهدف:** إغلاق الدين التقني لقاعدة البيانات (مخطط منظّم + ترحيل آمن يحفظ بيانات المستخدم)، وتقوية CI بحارس آلي لمخطط Room وترحيلاته، وإضافة اختبار حي نهائي قابل للتكرار على الجهاز، ثم رفع/إصدار الإصدار 3.3.0.

### 4.1 ترحيل قاعدة البيانات 2 → 3 (غير مدمّر)
- `app/src/main/java/com/ainucleus/studio/data/db/AppMigrations.kt` (جديد):
  - `SQL_2_3` = 4 عبارات `ALTER TABLE ... ADD COLUMN ... NOT NULL DEFAULT 0`:
    - `models.lastVerifiedAt` (INTEGER) — آخر فحص سلامة عميق.
    - `model_versions.sizeBytes` (INTEGER) — حجم ملف الإصدار.
    - `model_versions.lastVerifiedAt` (INTEGER) — آخر فحص لملف الإصدار.
    - `evaluations.f1Score` (REAL) — متوسط token-F1 محسوب حسابياً (بدل الاعتماد على نص `notes`).
  - `MIGRATION_2_3: Migration(2, 3)` ينفّذ نفس العبارات حرفياً؛ `ALL: Array<Migration>`؛ `sqlByEdge: Map<Pair<Int,Int>, List<String>>` مصدر وحيد يستخدمه Room والاختبارات وحارس CI.
- `AppDatabase.kt`: `version = 3`، `SCHEMA_VERSION = 3`، `DATABASE_NAME = "ainucleus.db"`، `.addMigrations(*AppMigrations.ALL)`، لا `fallbackToDestructiveMigration`، `exportSchema = true`.
- المخططات المُصدَّرة: `app/schemas/com.ainucleus.studio.data.db.AppDatabase/2.json` (قديم) و`3.json` (جديد؛ `identityHash = 8af0464adf739905ef10ca95d451b3fd`، مقابل `5732f4cff1a43c679fb6928a2349c141` لـ 2.json). الفارق بينهما = الأعمدة الأربعة فقط.
- **ربط الأعمدة الجديدة فعلياً:**
  - `data/integrity/ModelIntegrityService.kt`: `persistReport` يحدّث `models.lastVerifiedAt` (يبقى كما هو عند `UNVERIFIED`)؛ `verifyVersionFile` يحدّث `model_versions.sizeBytes`/`lastVerifiedAt` ويقارن `version.sha256` مع `version.sizeBytes` إن وُجد؛ `verifyFile` يعيد `FileCheckResult.fileSize`.
  - `data/training/TrainingRepository.kt`: `ensureBaselineVersion` و`finalizeImport` يسجّلان `sizeBytes`؛ `promoteVersion` يحدّث `ModelVersionEntity(sizeBytes, lastVerifiedAt)` ويضبط `models.lastVerifiedAt = now`.
  - `data/eval/EvaluationService.kt`: `saveResult` يحفظ `f1Score = if (hasMetrics) result.avgTokenF1 else 0f` (لأنواع: comprehension, dataset_val, baseline_val, candidate_val).
  - `data/diagnostics/DiagnosticsModels.kt` + `DiagnosticsService.kt`: `ModelHealthSummary.lastVerifiedAt` ويُعرض «آخر فحص yyyy-MM-dd HH:mm» في `summaryAr()`.
  - `data/integrity/ModelIntegrity.kt`: `FileCheckResult.fileSize` يُعاد من `checkFile` (وقيمة null عند `FILE_MISSING`).

### 4.2 حارس مخطط Room في CI
- `scripts/ci/verify_room_schema.py` (جديد، stdlib فقط: `json`, `re`, `sqlite3`, `pathlib`):
  1. يتحقق أن `AppDatabase.kt`: `exportSchema = true`، `.addMigrations(*AppMigrations.ALL)`، لا `fallbackToDestructiveMigration`، ورقم `@Database(version = N)` يطابق أحدث ملف مخطط مُصدَّر.
  2. يتحقق من اتساق `SQL_x_y` ↔ `MIGRATION_x_y` ↔ `sqlByEdge`، والسلسلة بلا فجوات بين كل ملفات المخططات المتتالية.
  3. يمنع أي عبارة غير `ALTER TABLE ... ADD COLUMN` أو أي `DROP/DELETE/TRUNCATE`.
  4. **يحاكي كل ترحيل فعلياً عبر sqlite3**: يبني قاعدة من `from.json` (createSql + indices + setupQueries)، ينفّذ عبارات SQL، ويقارن المخطط الناتج كاملاً (جداول/views/أعمدة/أنواع/notNull/قيم افتراضية/مفاتيح/فهارس/مفاتيح أجنبية) مع `to.json`، ويتحقق أن SQL يطابق الفارق بين المخططين بالضبط.
  - التشغيل: `python3 scripts/ci/verify_room_schema.py` → حالياً يطبع: `✓ حارس مخطط Room نجح: الإصدار 3، الترحيلات [(2, 3)]، العبارات 4`.
- تحديثات سير العمل:
  - `.github/workflows/ci.yml`: خطوة «Verify Room database schema & migrations» في وظيفة `training-assets`، ورفع `app/build/test-results/testDebugUnitTest/` مع التقارير في وظيفة `android`.
  - `.github/workflows/nightly.yml`: نفس خطوة الحارس في وظيفة `automation`، ورفع نتائج الاختبارات.
  - `.github/workflows/release.yml`: خطوة «Verify Room schema & run unit tests» (حارس + `:app:testDebugUnitTest`) قبل `assembleRelease`/`bundleRelease`، والوسم الافتراضي `v3.3.0`. (release.yml لم يُشغَّل بعد.)

### 4.3 اختبارات الترحيل
- `app/src/test/java/com/ainucleus/studio/DatabaseMigrationTest.kt` (جديد، 4 اختبارات JVM عبر `org.xerial:sqlite-jdbc:3.45.1.0` — الاعتماد كان موجوداً):
  1. `schema_2_to_3_migration_preserves_data_and_matches_exported_schema`: يبني v2 من `2.json`، يُدخل نماذج/تقييمات/إصدارات بقيم NULL وحالات حدود، يطبّق `AppMigrations.sqlByEdge[2 to 3]`، يقارن المخطط كاملاً مع `3.json` (أعمدة/فهارس/مفاتيح أجنبية/جداول/views)، يتحقق من حفظ البيانات والقيم الافتراضية = 0، قابلية الكتابة في الأعمدة الجديدة، وعمل CASCADE بعد الترحيل.
  2. `migrationSqlMatchesExportedSchemaDiffExactly`: الفارق بين 2.json و3.json = 4 أعمدة إضافية فقط (لا حذف/تعديل/جداول جديدة) وعبارات SQL تطابقه.
  3. `migrationRegistryIsNonDestructiveAndConsistentWithSchemas`: أحدث مخطط = 3، الترحيلات تساوي أزواج المخططات المتتالية، السلسلة متصلة، كل العبارات إضافية آمنة، و`AppDatabase.kt` يربط `addMigrations(*AppMigrations.ALL)` بلا تدمير.
  4. `migrationHandlesEmptyV2DatabaseAndNulls`: الترحيل على قاعدة فارغة.

### 4.4 الاختبار الحي النهائي
- `scripts/ci/live_test.sh` (جديد، قابل للتنفيذ): يتطلب `adb get-state = device` وAPK تصحيح (debuggable ليعمل `run-as`). الخطوات:
  1. تثبيت APK (`adb install -r`) وطباعة `versionName`.
  2. تشغيل أول: `am start -W -n com.ainucleus.studio/.MainActivity`، التحقق من pid وخلو `logcat --pid` من `FATAL EXCEPTION`، انتظار إنشاء `databases/ainucleus.db`، ثم `force-stop` وسحب `ainucleus.db` مع `-wal`/`-shm`.
  3. تدقيق v3 الجديدة مقابل `3.json` (كل الجداول/الأعمدة مع النوع/notNull/الافتراضي/PK + بصمة `room_master_table` = `8af0464adf739905ef10ca95d451b3fd`).
  4. تجهيز قاعدة v2 من `2.json` مع بيانات (نموذج `LiveV2Model`، تقييم، إصدار) و`PRAGMA user_version = 2`، حقنها مكان قاعدة التطبيق عبر `run-as ... cat > databases/ainucleus.db` بعد حذف `-wal/-shm/-journal`، إعادة التشغيل، ثم سحب القاعدة والتحقق من: المخطط v3 كاملاً وبصمة Room الجديدة وحفظ البيانات (`lastVerifiedAt=0`, `f1Score=0`, `sizeBytes=0`) — أي اختبار حي حقيقي لـ `MIGRATION_2_3` + تحقق Room.
  5. تشغيل أخير وفحص السجل من `FATAL EXCEPTION|SQLiteException|Room.*Migration`.
- **حالة التشغيل:** لم يُشغَّل بعد على جهاز فعلي (لا adb متصل). `bash -n` نجح، والأجزاء المكتوبة بـ Python (تدقيق المخطط + تجهيز قاعدة v2) اختُبرت محلياً على قواعد محاكاة ونجحت. عند عدم وجود جهاز يخرج السكربت برسالة عربية واضحة دون أي تعديل.

### 4.5 الإصدار والتوثيق
- `app/build.gradle.kts`: `versionCode = 17`, `versionName = "3.3.0"`.
- `RELEASE_NOTES.md`: قسم `v3.3.0 (versionCode 17) — المرحلة 6: ترحيل قاعدة البيانات + CI + الاختبار الحي النهائي`، مع تصحيح ملاحظة v3.2.0 عن بقاء الإصدار 2 حينها.
- `docs/ARCHITECTURE.md`: تحديث «البيانات» إلى الإصدار 3 + فقرة ترحيل قاعدة البيانات + تحديث فقرة سلامة النماذج + مبدأ الترقية الآمنة.
- `docs/AUTOMATION.md`: قسم «قاعدة البيانات والاختبار الحي (المرحلة 6)».
- `README.md`: الإصدار الحالي 3.3.0 (`versionCode 17`)، تحديث وصف CI/Release، إضافة السكربتين الجديدين وعدد الاختبارات 140.
- `TRAINING_LAB.md`: تحديث ملاحظة رفع قاعدة البيانات إلى 3.
- `AGENTS.md` (جذر المستودع) و`docs/PROJECT_MEMORY.md` (هذا الملف): ذاكرة المشروع للمحادثات القادمة.

---

## 5) النسخة v3.2.0 (المرحلة 5) — سلامة النماذج + التشخيص (ملخص مرجعي)

ملفات جديدة: `data/integrity/GgufInspector.kt`، `data/integrity/ModelIntegrity.kt`، `data/integrity/ModelIntegrityService.kt`، `data/diagnostics/DiagnosticsModels.kt`، `data/diagnostics/DiagnosticsService.kt`، `ui/screens/diagnostics/DiagnosticsScreen.kt`، `IntegrityDiagnosticsTest.kt` (34 اختباراً).

- **`GgufInspector`** (نقي): يقرأ magic/version (1..3)/tensor_count/metadata_count/القيم الوصفية/أوصاف الموترات مع حدود أمان (ترويسة ≤ 256MB، نصوص ≤ 64MB، أبعاد ≤ 8، تداخل ≤ 4)، يحسب `dataOffset` بمحاذاة `general.alignment` (افتراضي 32، قوة 2)، يتحقق أن كل الموترات داخل حدود الملف (`declaredTensorBytes` عبر جدول أنواع ggml)، ويستخرج architecture/name/context_length/embedding_length/block_count ونوع الكمّية السائد.
- **`ModelIntegrity`** (نقي): حالات `HEALTHY / WARNING / CORRUPTED / MISSING / UNVERIFIED` وحساب SHA-256 تدفقي مع تقدّم. القواعد: `NOT_VERIFIED` لحالة القاعدة غير verified/corrupted/missing (غير قابل للتحميل)؛ `EMPTY_PATH`/`FILE_MISSING` → MISSING؛ `FILE_TOO_SMALL`/`SIZE_MISMATCH`/`HASH_MISMATCH`/`GGUF_INVALID`/`GGUF_NO_TENSORS` → CORRUPTED؛ `HASH_BASELINE_RECORDED` (TOFU) و`GGUF_NOT_CHECKED` → WARNING (قابل للتحميل)؛ المقارنة بـ `sha256Expected ?: sha256Actual` دون حساسية لحالة الأحرف.
- **`ModelIntegrityService`**: `verify` (SHA-256 + GGUF، خيار `useCache`، `persist` يحدّث `ModelEntity.status/sha256Actual/errorMessage/lastVerifiedAt`، `logEvent` يسجّل `model_integrity_check` في `EvolutionLogEntity`)، `lightCheck` (GGUF + حجم دون SHA)، `verifyVersionFile`/`verifyFile` للمرشحين، وذاكرة حقائق مرتبطة بالحجم ووقت التعديل (أي تغيير يُبطلها).
- **بوابة التحميل**: `AppViewModel.loadModel` و`sendChat` (التحميل التلقائي) عبر `integrityGuardForLoad`، وخيار `SettingsRepository.verifyModelBeforeLoad` (افتراضي `true`).
- **تقوية المسارات**: `ResumableDownloader` يفحص GGUF بعد التنزيل ويحذف `.part` عند الفشل ويحدّث الحالة `error` برسالة عربية؛ `TrainingRepository.importTrainedModel`/`finalizeImport` يرفض GGUF غير الصالح ويسجّل البصمة والملخص؛ `promoteVersion` يعيد فحص GGUF ويشترط بقاء SHA-256؛ `LearningPipelineService` يفحص `verifyVersionFile` قبل التحميل ويرفض المرشح التالف تلقائياً (استعادة الأساس + تقطير علاجي).
- **`DiagnosticsService` + `DiagnosticsEvaluator` + `DiagnosticsFormatter`**: 16 فحصاً (المكتبة الأصلية `NativeLlama.isAvailable/nativeError`، المحرك وتزامنه، النموذج النشط، سلامة النماذج، RAM، التخزين، ملفات `.part`، الملفات اليتيمة، قاعدة البيانات، المرشحات، الإعدادات، التحقق قبل التحميل، إحصائيات `InferenceGateway`، المهام `JobManager.jobs`، الأعطال، مسار التعلّم `LearningPipelineService.state`، فحص عميق اختياري: ترميز + تمثيلات + توليد تجريبي). التقرير العربي يُحفظ في `files/diagnostics_report.txt` ولا يحتوي مفاتيح API.
- **الواجهة**: `Screen.Diagnostics` ضمن `mainScreens`/القائمة الجانبية؛ `DiagnosticsScreen` (تشخيص الآن/عميق، فحص سلامة الجميع، بطاقة حالة، فحوص قابلة للتوسيع، مشاركة/نسخ التقرير، ملخص النظام)؛ `ModelStoreScreen` (شارة سلامة، ملخص GGUF، تحقق، فحص الكل، إيقاف/استئناف/حذف مع تأكيد)؛ `SettingsScreen` (الإصدار من `BuildConfig` + مفتاح التحقق قبل التحميل)؛ `AIApplication` يسجّل إصدار البناء الحقيقي في سجل الأعطال.
- **أنواع مهام**: `MODEL_VERIFICATION` و`DIAGNOSTICS` في `JobKind`.
- **قراءات DAO إحصائية** (بلا تغيير مخطط): `ModelDao.getAll/countAll/countVerified`، `TrainingDao` (`countAllDatasets`, `countAllExamples`)، `EvalDao.countAll`، `EvolutionDao.countAll/countOpenWeaknesses`، `VersionDao.getAll/countCandidates`، `ModelRepository.getAll`.

---

## 6) النسخة v3.1.0 (المرحلة 4) — التقييم العلمي + مسار التعلّم المغلق (ملخص مرجعي)

ملفات مفتاحية: `data/training/ScientificSplit.kt`، `data/eval/EvalLogic.kt`، `data/pipeline/LearningPipelineService.kt`، `ScientificEvalTest.kt` (13 اختباراً).

- **`ScientificSplit`**: تجميع الأمثلة حسب وحدة المصدر (مقطع/مستند) وتوزيع المجموعات كاملة على train أو val ببذرة حتمية (FNV-1a) — لا تسرّب للمصدر/السؤال بين التقسيمين؛ `auditDataset` (val ≥ 10، train ≥ 10، تداخل مصادر = 0، تكرار أسئلة = 0)؛ يُطبَّق في التقطير وإعادة التقسيم والتصدير.
- **`EvalLogic`**: exact-match مطبَّع، token-F1، تغطية، keyword-recall، تشابه التمثيلات كطبقة ثانية؛ عينات val ببذرة ثابتة (`EVAL_SEED`) — نفس الأسئلة للأساس والمرشح؛ تسجيل المقاييس في `EvaluationEntity.notes` (وصار `f1Score` منظّماً في v3.3.0) وبوابة عينة كافية (≥ 10).
- **مقارنة مرشح ضد أساس**: فترة ثقة bootstrap مقترنة (400 عينة) لفرق الدقة + بوابة دقة + تسامح تراجع (5% دقة، 4% F1) + حد ثقة أدنى؛ القرارات: ترقية / إبقاء الأساس / بيانات غير كافية.
- **`LearningPipelineService` + تبويب «مسار التعلّم»**: فهرسة RAG ← تقطير ← بوابة جودة ← تقسيم علمي ← تقييم أساس ← حزمة LoRA/QLoRA ← انتظار مرشح GGUF ← استيراد وتقييم تلقائي ← مقارنة ← طلب موافقة المستخدم (أو ترقية تلقائية اختيارية) ← عند الفشل: رفض المرشح + استعادة الأساس + تقطير علاجي. حالة `PipelineState` تُحفظ في `pipeline_state.json` وتنجو من إغلاق التطبيق أثناء التدريب في Colab.
- **`EvalLogic`/`EvaluationService`**: كل استدعاءات النموذج عبر `InferenceGateway` بأولوية EVALUATION وإلغاء تعاوني بين الأسئلة؛ كل فشل يُسجَّل في `weaknesses` (`WeaknessEntity`) لتغذية التقطير العلاجي.

---

## 7) ملخص المراحل 0–3 والأساس

- **v3.0.0 (versionCode 14)** — مختبر التدريب الجديد: تقطير معرفة (`DistillationService`: RAG/علاج ضعف/موضوع)، بوابة جودة (`QualityGate`: طول/صياغة/ارتكاز/لغة/تكرار Jaccard ≥ 0.85/درجة جودة)، تصدير ZIP جاهز لـ Colab (`dataset/{train,val}.jsonl` + `card.json` + `train_lora.py` + `merge_to_gguf.sh` + `requirements.txt` + `README_AR.md`)، استيراد GGUF مدرّب كمرشح (`ModelVersionEntity`)، ترقية RAG (تمثيلات 0.65 + معجمي 0.35 + MMR + برومبت مصادر `[S1]` + Recall@K/MRR)، تقييم على val وتسجيل نقاط الضعف، قاعدة بيانات إصدار 2 (كانت تستخدم ترحيلاً مدمّراً آنذاك). التدريب الفعلي (LoRA/QLoRA) في Colab/PC لأن الهاتف بلا GPU/PyTorch.
- **v2.9.x**: إصلاح المحرك الأصلي JNI، تغذية RAG، سجل أعطال داخلي.
- **المرحلة 1 (`2db90f2`)**: `AppContainer` يملك نسخة `LlmEngine` واحدة و`InferenceGateway`، `JobManager` مركزي (dedupe، مجموعات، إلغاء، تاريخ)، تحويل الخدمات/`AppViewModel`/الشاشات عبر البوابة/مدير المهام، إعادة كتابة شاشتي الباكتست والتقييم لتعتمد حالة المهام، تصدير مخطط Room وإزالة الترحيل المدمّر، اختبارات `JobManagerTest` و`InferenceGatewayTest`.
- **المرحلة 2 (`b429bf4`)**: `BacktestSimulator` نقي بلا نظرة مستقبلية ولا كتابة Room (تنفيذ عند الإغلاق، SL/TP من الإشارة افتراضي 2%/4%، أولوية الوقف، فجوات، حجم من مسافة الوقف، PF/Sharpe/DD)؛ فصل حالة الباكتيست عن المحفظة الورقية مع upsert للأحداث الحية؛ `CsvReader` (فواصل/اقتباس/أعمدة Date/Time/MT5/ISO/Unix/رفض الصفوف التالفة برسائل عربية)؛ `EvalLogic` نقي (رفض الإجابات الفارغة/الفاشلة، مطابقة كلمات مفتاحية بعد التطبيع، عينات val حتمية)؛ تحصين `JobManager` (سباق الإلغاء/التحديث المتأخر)، إصلاح `AutoTrader` و`BinanceWebSocket` متعدد الفريمات.
- **المرحلة 3 (`b5a32b6`)**: توحيد الشاشات ونظام التصميم، مكوّن شارت حي مشترك، `BacktestReplayController` لإعادة تشغيل الباكتست، اختبارات `BacktestReplayControllerTest`/`ChartSyncTest`/`BacktestSimulatorTest`.

---

## 8) المعمارية وخريطة الملفات

```
ai-nucleus-studio/  (جذر المستودع)
├─ AGENTS.md                          # ذاكرة وقواعد سريعة (تُقرأ تلقائياً)
├─ README.md / RELEASE_NOTES.md / TRAINING_LAB.md
├─ docs/{ARCHITECTURE,AUTOMATION,DESIGN_SYSTEM,TRADING_RULES,PROJECT_MEMORY}.md
├─ app/
│  ├─ build.gradle.kts                # versionCode 19 / versionName 3.4.0
│  ├─ schemas/com.ainucleus.studio.data.db.AppDatabase/{2,3}.json
│  └─ src/
│     ├─ main/cpp/native_llama.cpp    # جسر JNI صغير يُبنى بـ CMake/NDK ويرتبط بـ libllama/libggml
│     ├─ main/jniLibs/{arm64-v8a,armeabi-v7a,x86_64}/  # libllama/libggml/libomp/libc++_shared
│     ├─ main/java/com/ainucleus/studio/
│     │  ├─ AIApplication.kt          # Database/Container + تسجيل إصدار البناء في سجل الأعطال
│     │  ├─ core/{di/AppContainer.kt, jobs/JobManager.kt+JobModels.kt, inference/InferenceGateway.kt}
│     │  ├─ data/
│     │  │  ├─ db/{AppDatabase.kt, AppMigrations.kt, dao/*, entity/*}
│     │  │  ├─ integrity/{GgufInspector.kt, ModelIntegrity.kt, ModelIntegrityService.kt}
│     │  │  ├─ diagnostics/{DiagnosticsModels.kt, DiagnosticsService.kt}
│     │  │  ├─ eval/{EvalLogic.kt, EvaluationService.kt}
│     │  │  ├─ training/{ScientificSplit.kt, Distillation.kt, TrainingRepository.kt, ...}
│     │  │  ├─ pipeline/{LearningPipelineService.kt, ...}
│     │  │  ├─ rag/*, memory/*, teacher/*, tools/*, trading/*, download/ResumableDownloader.kt,
│     │  │  ├─ model/ModelRepository.kt, settings/SettingsRepository.kt, knowledge/*, evolution/*
│     │  ├─ engine/ (LlmEngine/NativeLlama)
│     │  └─ ui/{AppViewModel.kt, nav/{Screen.kt, AppNavigation.kt}, screens/*, components/*, theme/*}
│     ├─ test/java/com/ainucleus/studio/   # 18 فئة اختبار — 164 اختباراً
│     └─ androidTest/... (غير مستخدم في CI الحالي)
├─ .github/workflows/{ci,nightly,release,train-lora,export-gguf,dataset-build,evaluate-model,publish-model}.yml
├─ scripts/
│  ├─ ci/{verify_room_schema.py, live_test.sh}
│  ├─ models/{update_manifest.py, evaluate_model.py}
│  ├─ training/{render_assets.py, smoke_pipeline.sh, validate_dataset.py, validate_training_assets.py}
│  └─ selftest_automation.py
├─ datasets/sample/{train,val}.jsonl (13 تدريب + 3 تحقق تعليمية عربية)
└─ models/manifest.json (schemaVersion 1، latest=null، models={})
```

**ملاحظات بنيوية:**
- `Screen.mainScreens = entries.toList()`؛ `Screen.Diagnostics` آخر العناصر فتظهر في القائمة الجانبية تلقائياً.
- `AppViewModel` حالة مركزية: `modelHealth`, `diagnosticsReport`, `diagnosticsRunning`, `refreshModelHealth`, `verifyModel`, `verifyAllModels`, `runDiagnostics`, وحارس `integrityGuardForLoad` داخل `loadModel` و`sendChat`.
- `NativeLlama.isAvailable()` / `nativeError()` / `inference.isLoaded` / `backendName` / `memoryMB` / `queuedCount` / `metrics`؛ `jobManager.jobs`؛ `pipelineService.state`.
- ملفات APK/بناء غير متتبعة (build/, .gradle/)؛ ملف `debug.keystore` موجود في المستودع لتوقيع debug (كما هو في المشروع الأصلي).

---

## 9) قاعدة البيانات — الحالة والاتساق

- **الإصدار الحالي: 3** (`@Database(... version = 3, exportSchema = true)`).
- الجداول (11): `models`, `documents`, `chunks`, `datasets`, `training_examples`, `evaluations`, `model_versions`, `evolution_log`, `weaknesses`, `trades`, `trade_memory`.
- أعمدة v3 المضافة: `models.lastVerifiedAt`, `model_versions.sizeBytes`, `model_versions.lastVerifiedAt`, `evaluations.f1Score` (مع `@ColumnInfo(defaultValue = "0")`).
- `AppMigrations.kt` هو مصدر الحقيقة لعبارات الترحيل؛ أي مخطط جديد مستقبلاً (v4) يتطلب:
  1. تعديل الكيانات + رفع `version` في `AppDatabase` و`SCHEMA_VERSION`.
  2. إضافة `SQL_3_4` + `MIGRATION_3_4` + تحديث `ALL` و`sqlByEdge`.
  3. تصريف kapt لتوليد `4.json` في `app/schemas/.../`.
  4. تحديث `DatabaseMigrationTest` (التوقعات الحالية مكتوبة لـ 2→3 وبعضها يفترض أحدث إصدار 3 — يجب تعميمها/تحديثها) و`verify_room_schema.py` (يقرأ المخططات والـ registry تلقائياً، لكن سلسلة الاختبارات في `DatabaseMigrationTest` تحتاج تحديثاً).
  5. تحديث `docs/ARCHITECTURE.md` و`RELEASE_NOTES.md`.
- ملاحظة Room: `identityHash` يتغير تلقائياً مع كل تغيير مخطط؛ `room_master_table` يُحدّثه Room بعد الترحيل؛ `user_version` هو ما يدفع SQLiteOpenHelper لاستدعاء `onUpgrade` (المهم في محاكاة الترحيل الحي).

---

## 10) الاختبارات (164 اختباراً — 18 فئة)

| الفئة | العدد | المجال |
|---|---|---|
| IntegrityDiagnosticsTest | 34 | GGUF، SHA-256، قواعد السلامة، التشخيص، المنسّق |
| ScientificEvalTest | 14 | التقييم العلمي، bootstrap، التقسيم العلمي + حدود minVal/minTrain |
| BacktestSimulatorTest | 13 | الباكتيست النقي |
| ChartSyncTest | 12 | تزامن الشارت |
| JobManagerTest | 10 | مدير المهام |
| DistillationLogicTest | 9 | التقطير وبوابة الجودة + فصل العربية/اللاتينية (`وCHoCH`) |
| RagLogicTest | 9 | منطق RAG وتقليم السياق وحدود الرموز والاقتباس الحرفي |
| CsvReaderTest | 8 | قراءة CSV |
| TradingTest | 8 | المؤشرات والتداول + ضغط السياق وحد إخراج ReAct |
| BacktestReplayControllerTest | 7 | إعادة تشغيل الباكتست |
| ModelEntityTest | 6 | كيانات النماذج |
| TeacherErrorTest | 6 | رسائل أخطاء المعلم العربية والميزانية وعدم تسريب JSON |
| TechnicalSignalEngineTest | 6 | المحرك الفني الحتمي (EMA/RSI/ATR/إشارات/حدود) |
| ChunkerTest | 5 | تقسيم المستندات + تطبيع النصوص العربية والفقرات |
| InferenceGatewayTest | 5 | بوابة الاستدلال |
| DatabaseMigrationTest | 4 | ترحيل 2→3 عبر sqlite-jdbc ومطابقة المخططات |
| EvalLogicTest | 4 | منطق التقييم |
| ToolsTest | 4 | الأدوات |
| **الإجمالي** | **164** | 0 فشل / 0 أخطاء |

- نتائج آخر تشغيل محلي: `BUILD SUCCESSFUL` — 164/164 (18 فئة).
- أوامر: `adev ./gradlew :app:testDebugUnitTest --console=plain` من `ai-nucleus-studio/`؛ ملاحظة: `adev` هو الغلاف المتاح على الجهاز (لا تستخدم `./gradlew` مباشرة/`--offline`).
- اختبارات Python/السكربتات: `python3 scripts/ci/verify_room_schema.py`، `python3 scripts/training/validate_training_assets.py` (يشمل `selftest_automation.py`).

---

## 11) تقرير البناء الرسمي على GitHub والدفع

### 11.1 الدفع
- دُفعت الالتزامات 2db90f2 → b429bf4 → b5a32b6 → ba37146 → 06f558b → 17343ca واحداً تلو الآخر عبر `git push origin <sha>:main` (دفعات صغيرة؛ fast-forward فقط).
- نتيجة كل الدفعات: `origin/main = 17343ca…`؛ الالتزامات الستة كلها على GitHub.
- أي push جديد إلى `main` يُشغّل `CI` (`.github/workflows/ci.yml`).

### 11.2 عملية CI النهائية
- **v3.4.0 (كود قبل رفع الإصدار):** Run ID **51888802835** · الالتزام `cb841bb` · النتيجة **success** (وظيفة الأندرويد 3د42ث) — https://github.com/aljradiaa-code/ai-nucleus-studio/actions/runs/51888802835 (يحوي JNI/CMake الجديد مع البث والإلغاء).
- **v3.4.0 (رفع الإصدار + التوثيق + APK الرسمي):** Run ID **51890458382** · الالتزام `36b0522` · النتيجة **success** — وظيفة التدريب 10ث (03:28:25→03:28:35)، وظيفة الأندرويد 6د14ث (03:28:25→03:34:39) — https://github.com/aljradiaa-code/ai-nucleus-studio/actions/runs/51890458382 — الـ artifact `ai-nucleus-studio-debug-apk` (40,788,957 بايت مضغوطاً) نُزِّل وتحقّق: `versionCode 19` / `versionName 3.4.0`، `libainucleus_jni.so` 62,048 بايت يتضمن `nativeRequestStop`/`nativeGenerateStream`.
- **v3.3.1 (مرجعي):** Run ID **51865816574** · الالتزام `fc0fa29` · النتيجة **success** (5د 53ث) — https://github.com/aljradiaa-code/ai-nucleus-studio/actions/runs/51865816574
- **v3.3.0 (مرجعي):** Run ID: **51715061816** · Workflow: **CI** · الحدث: `push` إلى `main` · الالتزام: `17343caa9bda2f8667002061e5f11fbca3b5ea01` · النتيجة: **success**.
- الوظائف:
  1. `Training assets & automation checks` ✓ — `validate_training_assets.py` + `py_compile` + **`verify_room_schema.py`**.
  2. `Android unit tests & debug APK` ✓ (6م 14ث في v3.4.0) — JDK 17 + SDK 34 + NDK 26.3.11579264 + CMake 3.22.1 → `:app:testDebugUnitTest` (164 اختباراً في 18 فئة) → `:app:assembleDebug` (Kotlin + JNI/CMake) → رفع `unit-test-reports` و`ai-nucleus-studio-debug-apk`.
- العمليات الوسيطة للالتزامات الخمسة الأولى أُلغيت (`cancelled`) تلقائياً بواسطة `concurrency: ci-${{ github.ref }}` (cancel-in-progress)؛ هذا سلوك متوقع.
- تنبيهات غير حاجزة في CI: Node.js 20 deprecation للأكشنات (`actions/checkout@v4`, `setup-java@v4`, `setup-python@v5`, `upload-artifact@v4`) و`setup-java v4` deprecation — يمكن ترقيتها لاحقاً (تتطلب إذن المستخدم قبل تغيير أدوات/إصدارات؟ تغيير رقم إصدار الأكشن ليس تثبيت أداة محلية لكن يُفضل ذكره).

### 11.3 تنزيل APK النهائي
- `gh run download 51715061816 -n ai-nucleus-studio-debug-apk -D <dir>` → `app-debug.apk` (106 MB).
- نُقل إلى:
  - `/data/user/0/ai.antigem/files/home/projects/ai-nucleus-studio/ai-nucleus-studio-v3.3.0-debug.apk`
  - `/sdcard/Download/ai-nucleus-studio-v3.3.0-debug.apk` (نسخة للتثبيت اليدوي)
- التحقق من الـ APK المنزّل:
  - `package: name='com.ainucleus.studio' versionCode='17' versionName='3.3.0' compileSdkVersion='34' minSdkVersion='29'`
  - `lib/arm64-v8a/libainucleus_jni.so` = **61,112 بايت** (مبنية بـ CMake على الـ runner؛ تختلف عن النسخة المحلية المبنية مسبقاً 58,696 بايت) مع `libllama.so` (1,354,760) و`libggml.so` (727,128).
  - SHA-256: `c0a44a5be62099970968b169ebc5cd30a66c07280bd9e25af10660124c3a21d0`.

### 11.4 سير عمل GitHub الآخر (موجود وجاهز)
- `nightly.yml`: فحوص الأتمتة اليومية (تتضمن الآن حارس المخطط) + اختبارات الوحدة.
- `release.yml`: بناء Release APK/AAB ونشره مع `SHA256SUMS.txt` عند وسم `v*` أو تشغيل يدوي (الافتراضي الآن `v3.3.0`، ويشغّل حارس المخطط + الاختبارات قبل البناء). **لم يُشغَّل بعد** — تشغيله ينشئ GitHub Release فعلياً؛ اطلب تأكيد المستخدم إذا كان مطلوباً.
- `train-lora.yml`, `export-gguf.yml`, `dataset-build.yml`, `evaluate-model.yml`, `publish-model.yml`: كما هي (تعمل على `models/manifest.json` والحزم/التقييم).

---

## 12) البناء المحلي (بيئة الهاتف/الحاوية)

- لا NDK/CMake مثبتين فعلياً محلياً (`ndk=no`)؛ لذلك:
  1. تُنسخ مكتبة JNI المبنية مسبقاً مؤقتاً: `app/build/manual-jniLibs/arm64-v8a/libainucleus_jni.so` (58,696 بايت) إلى `app/src/main/jniLibs/arm64-v8a/libainucleus_jni.so`.
  2. `adev ./gradlew :app:assembleDebug --console=plain -x ":app:configureCMakeDebug[arm64-v8a]" -x ":app:buildCMakeDebug[arm64-v8a]"`.
  3. حذف النسخة المؤقتة فوراً (لا تُترك في `src/main/jniLibs/arm64-v8a/`؛ المجلد يحتوي فقط `libc++_shared.so`, `libggml.so`, `libllama.so`, `libomp.so`).
- **مهم في v3.4.0:** مكتبة JNI المحلية القديمة (58,696 بايت) **لا تتضمن** `nativeRequestStop` ولا تجميع UTF-8 الجديد؛ لذلك APK المحلي لا يصلح لاختبار البث/الإلغاء الأصلي — استخدم APK الرسمي من CI (الذي بُني مع NDK/CMake ونجح في run `51888802835`).
- النتيجة المحلية: ~102–106MB `app/build/outputs/apk/debug/app-debug.apk`؛ أما البناء الرسمي (NDK/CMake) فيجري على GitHub Actions.
- توليد مخطط Room: `adev ./gradlew :app:kaptDebugKotlin --console=plain` (يكتب `app/schemas/.../N.json`؛ تحذير kapt غير ضار: `room.schemaLocation, kapt.kotlin.generated` options not recognized من معالج آخر).
- `aapt2` موجود في PATH (`aapt2 dump badging <apk>` للتحقق من الإصدار).
- `adev` يستغرق ~2–6 دقائق للاختبارات؛ استخدم timeout ≥ 600000.

---

## 13) الاختبار الحي والتثبيت على الجهاز — الحالة والتفاصيل

- **الجهاز:** Samsung SM-N960U — Android 10 (API 29) — شاشة 1080×2220 — بيئة AntiGem (uid التطبيق `u0_a900`).
- **حالة الاتصال:** `adb devices` فارغ؛ `android_adb_shell` يعيد «ADB is not connected»؛ Shizuku غير مثبّت/غير فعّال (`rish: No Shizuku service found`)؛ `su` غير متوفر. `adb connect` يحتاج عنوان/بورت من إعدادات AntiGem → ADB Connect.
- **التطبيق القديم:** `com.ainucleus.studio` مثبت مسبقاً (إصدار أقدم)؛ `pm path` = `/data/app/com.ainucleus.studio-E4YNqxdxZpSxC4pZwU3Cgw==/base.apk`.
- **محاولات التثبيت:**
  - `pm install -r <path>` فشل: `System server has no access to read file context … app_data_file` (المسار داخل بيانات AntiGem غير مقروء لـ system_server).
  - نسخ APK إلى `/sdcard/Download/…` نجح (106MB، نفس SHA-256).
  - `pm install -r` من uid التطبيق يفشل بصلاحيات: `SecurityException: Permission Denial: runInstallCreate from pm command asks to run as user -1 … requires android.permission.INTERACT_ACROSS_USERS_FULL`؛ `pm install -S` (stdin) يفشل بنفس السبب.
  - `am start -a android.intent.action.VIEW -d file:///sdcard/Download/... -t application/vnd.android.package-archive` فتح نافذة «Open with» (AntiGem/Termux/MiniMax Code/MetaTrader 5) وليس مثبّت الحزم؛ ثم `input keyevent 4` لإغلاقها.
  - `am start -n com.google.android.packageinstaller/com.android.packageinstaller.InstallStart -a android.intent.action.INSTALL_PACKAGE -d file:///sdcard/Download/... -t application/vnd.android.package-archive` أعطى «Starting: Intent …» (لم يُتحقق من نتيجته بعد).
  - `cmd package ...` من uid التطبيق يفشل بـ `INTERACT_ACROSS_USERS_FULL` (يحتاج `--user 0` أو صلاحيات shell).
- **الخلاصة:** التثبيت الصامت يحتاج ADB/Shizuku/root. الحل الأسهل حالياً: المستخدم يفتح `/sdcard/Download/ai-nucleus-studio-v3.3.0-debug.apk` من مدير الملفات/التنزيلات ويضغط «تثبيت» (تحديث فوق القديم). أو توصيل ADB عبر AntiGem → الإعدادات → ADB Connect ثم تشغيل `bash scripts/ci/live_test.sh` (سيقوم بالتثبيت + اختبار قاعدة v3 + ترحيل حي 2→3 + فحص الأعطال).
- **عند توفر ADB:** نفّذ `scripts/ci/live_test.sh` من `ai-nucleus-studio/`؛ في النجاح يطبع `✓ الاختبار الحي النهائي نجح` ويُحدَّث سجل الإصدارات/الذاكرة بنتيجة الاختبار الحي.

---

## 14) اتفاقيات المحادثات القادمة (تذكير سريع)

- الردود بالعربية؛ أوامر shell تبدأ بتعليق عربي `# ...`.
- **قبل تثبيت/تنزيل أي أداة** على الجهاز: أخبر المستخدم بما هي/وظيفتها/حجمها وانتظر الإذن. (حزم Gradle/الاعتماديات الموجودة في المشروع تُدار عبر Gradle؛ أي اعتمادية جديدة كلياً أو أداة نظام تتطلب إخباراً وإذناً.)
- قبل الإيداع: اختبارات + حارس المخطط؛ مراجعة `git status`/`git diff --stat`.
- رسائل الإيداع: `refactor(scope): ... (phase N)` أو `fix(...)`/`docs(...)`.
- الدفع: دفعات صغيرة (التزام لكل دفعة) إلى `origin main` دون قوة قسرية؛ تحقق من CI عبر `gh run list --workflow=ci.yml --branch=main` و`gh run watch <id> --exit-status`.
- تحديث الإصدار (versionName/versionCode) + `RELEASE_NOTES.md` + `docs/ARCHITECTURE.md` + `docs/AUTOMATION.md` + `README.md` + `docs/PROJECT_MEMORY.md`/`AGENTS.md` مع كل تغيير كبير.
- أي تغيير مخطط Room: أضف ترحيلاً صريحاً جديداً + صدّر المخطط + حدّث الاختبارات والحارس (لا تعدّل الترحيلات القديمة المنشورة؛ أضف ترحيلاً جديداً فقط).
- حافظ على السياسة العلمية (القسم 1) في أي ميزة جديدة.
- متغيرات البيئة: `OPENCODE_SESSION_ID` متاح؛ مساحة العمل أعلاه؛ `gh` مسجّل الدخول.

---

## 15) الخطوات المقترحة القادمة (بعد هذه الذاكرة)

1. **تثبيت APK الرسمي v3.4.0 (19)** من `/sdcard/Download/ai-nucleus-studio-v3.4.0-debug.apk` يدوياً (يتطلب المستخدم) ثم إعادة الاختبار العملي على كتاب حقيقي:
   - التحقق من RAG في BOS/CHoCH (تقطيع 480/600، BM25، الاقتباس الحرفي، رفض الارتكاز < 0.20)، وزمن الاسترجاع/الرد.
   - التحقق من بث المحادثة وزر الإيقاف (يتطلب JNI الجديد من CI).
   - اختبار الباكتيست التقني السريع (CSV) ومقارنته بوضع LLM المسقوف.
   - اختبار المعلم: بوابة الجودة، المصدر، الدفعات ≤5، وإعادة المحاولة عند المهلة، والتقسيم 10/10 عند ≥20 مثالاً.
2. **الاختبار الحي النهائي** عند توصيل ADB: `bash scripts/ci/live_test.sh` ثم توثيق النتيجة (يتحقق من الترحيل 2→3 وعدم الأعطال).
3. **مراقبة جودة نموذج 0.5B:** إن بقيت الإجابات ضعيفة حتى مع الاقتباس الحرفي/رفض الارتكاز، جرّب نموذجاً أكبر (1.5B/3B) أو اضبط `ragTopK`/حد السياق حسب الجهاز.
4. **اختياري:** تشغيل `Release APK` workflow يدوياً للوسم `v3.4.0` لبناء APK/AAB رسمي ونشره GitHub Release (يتطلب تأكيد المستخدم لأنه ينشئ Release عاماً).
5. **تحسينات مستقبلية محتملة:**
   - استخراج PDF العربي المعكوس (يحتاج مكتبة/منهج RTL-OCR) — `sortByPosition` يحسّن بعض الحالات فقط.
   - مزيد من تحسينات سرعة التوليد (إيقاف مبكر، حد رموز ديناميكي) وربط الوضع الدلالي بكاش تمثيلات دائم لمقاطع المعرفة.
   - ترقية إصدارات الأكشنات في سير العمل (Node 24)، وتعميم `DatabaseMigrationTest` لسلسلة مخططات ديناميكية، واختبار حي لواجهة التشخيص عبر uiautomator.

---

## 16) سجل الأدلة السريع

- إيداعات v3.4.0 (الكود): `0fd2fa8` (RAG) → `45a5570` (inference/stream) → `1817c55` (backtest) → `24f7e29` (teacher/split) → `b7355a8` (UI) → `cb841bb` (dense toggle + test) → `36b0522 fix(version): bump to 3.4.0 and document RAG, streaming, technical backtest and teacher fixes` → إيداع توثيق CI/APK النهائي.
- الاختبار العملي v3.3.1 (2026-12-26): `docs/TEST_REPORT_v3.3.1.md` — نسخة مثبّتة 3.3.1 (18)، RAG مفعّل، 12 مقطعاً مفهرساً، معلم متوافق مع OpenAI (192/200 متبقٍ)، اختبار الاستيعاب 33%، أهم المشكلات: RAG (قصّ 600 حرف/تقطيع 4000 حرف/استرجاع دلالي 0.65/تطبيع `وCHoCH`)، ضعف نموذج 0.5B، بطء 56–209 ثانية للرد، جودة أمثلة المعلم 0.50 ثابتة وval < 10.
- إصلاحات v3.4.0: `docs/FIXES_v3.4.0.md` — تعالج الأولويات الست + الباكتيست التقني؛ RAG 480/60/600 و1400/3000 وBM25/اقتباس حرفي/ارتكاز 0.20؛ بث وإلغاء أصلي؛ معلم ببوابة جودة وتقسيم 10/10 عند ≥20؛ حالة معلم موحّدة وتخصص في البرومبتات.
- إيداعات v3.3.1 (مرجعي): `4efa957`, `79b4c58`, `88f1f5c`, `4084e69`, `a5b7632`, `fc0fa29`.
- CI: run `51890458382` success للالتزام `36b0522` (التدريب 10ث، الأندرويد 6د14ث، JNI/CMake الجديد) — https://github.com/aljradiaa-code/ai-nucleus-studio/actions/runs/51890458382؛ run `51888802835` success للالتزام `cb841bb` (3د42ث) — https://github.com/aljradiaa-code/ai-nucleus-studio/actions/runs/51888802835؛ run `51865816574` success للالتزام `fc0fa29` (5د 53ث).
- APK v3.4.0: `/data/user/0/ai.antigem/files/home/projects/ai-nucleus-studio/ai-nucleus-studio-v3.4.0-debug.apk` و`/sdcard/Download/ai-nucleus-studio-v3.4.0-debug.apk` — 110,335,210 بايت (105.2 MiB) — `versionName 3.4.0`, `versionCode 19` — SHA-256 `1cb07bc14d45ac306e55c0e06bb60cc81f9bd51969811706ac3687ff043a32de` — `lib/arm64-v8a/libainucleus_jni.so` 62,048 بايت يتضمن `nativeGenerateStream` و`nativeRequestStop` (`libllama.so`/`libggml.so`/`libomp.so`/`libc++_shared.so` موجودة).
- APK v3.3.1 (مرجعي): `/sdcard/Download/ai-nucleus-studio-v3.3.1-debug.apk` — 106 MB — `versionName 3.3.1`, `versionCode 18` — SHA-256 `a9e88a588a3afb09521bed4e5e17c58cca9d89546e1b567554db53af0736c569`.
- اختبارات محلية: **164/164** في 18 فئة (آخر تشغيل ناجح 2026-12-26).
- حراس: `✓ حارس مخطط Room نجح: الإصدار 3، الترحيلات [(2, 3)]، العبارات 4`؛ `OK: training assets, synthetic dataset validation, automation self-test`.
- مخطط Room: `2.json` hash `5732f4cff1a43c679fb6928a2349c141` → `3.json` hash `8af0464adf739905ef10ca95d451b3fd` (بلا تغيير في v3.3.1 وv3.4.0).
