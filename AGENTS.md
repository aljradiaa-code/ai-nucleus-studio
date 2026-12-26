# AGENTS.md — ذاكرة مشروع AI Nucleus Studio

هذا الملف يُقرأ تلقائياً في أي محادثة جديدة. **اقرأ التفاصيل الكاملة أولاً في [`docs/PROJECT_MEMORY.md`](docs/PROJECT_MEMORY.md)**، ثم `RELEASE_NOTES.md` و`docs/ARCHITECTURE.md`.

## الحالة الحالية (آخر تحديث: 2026-12-26)
- **الإصدار:** `3.4.0` (`versionCode 19`) — فوق المراحل 0–6 وإصلاحات v3.3.1، مع إصلاح RAG والبث/الإلغاء والباكتيست التقني وبوابة المعلم والتقسيم والتخصص.
- **آخر إيداع كود:** إيداعات v3.4.0: `0fd2fa8` (RAG) → `45a5570` (inference/stream) → `1817c55` (backtest) → `24f7e29` (teacher/split) → `b7355a8` (UI) → `cb841bb` (dense toggle + test) → `36b0522 fix(version): bump to 3.4.0 and document RAG, streaming, technical backtest and teacher fixes` → إيداع توثيق CI/APK النهائي. المستودع:
  `https://github.com/aljradiaa-code/ai-nucleus-studio.git`
- **CI الرسمي على GitHub:** run `51890458382` **نجح** (`success`) للالتزام `36b0522` — 164 اختبار وحدة (18 فئة) + حارس مخطط Room + بناء `app-debug.apk` بـ NDK/CMake/JNI الجديد (التدريب 10ث، الأندرويد 6د14ث).
  https://github.com/aljradiaa-code/ai-nucleus-studio/actions/runs/51890458382
- **APK النهائي للإصدار 3.4.0 (19):**
  - `/data/user/0/ai.antigem/files/home/projects/ai-nucleus-studio/ai-nucleus-studio-v3.4.0-debug.apk`
  - `/sdcard/Download/ai-nucleus-studio-v3.4.0-debug.apk` (للتثبيت اليدوي فوق 3.3.1)
  - 110,335,210 بايت (105.2 MiB) · SHA-256: `1cb07bc14d45ac306e55c0e06bb60cc81f9bd51969811706ac3687ff043a32de` · `libainucleus_jni.so` 62,048 بايت يتضمن `nativeGenerateStream` و`nativeRequestStop` (APK v3.3.1 القديم ما زال متاحاً).
- **تقرير الإصلاحات v3.4.0:** `docs/FIXES_v3.4.0.md` — مطابقة أولويات تقرير v3.3.1: RAG 480/60/600 وسياق 1400/3000 وBM25 معجمي أولاً (دلالي اختياري) واقتباس حرفي ورفض ارتكاز <0.20؛ بث رموز وإلغاء ذرّي أصلي؛ باكتيست تقني حتمي بلا LLM مع سقف استدعاءات لوضع LLM؛ بوابة جودة للمعلم ودفعات ≤5 وإعادة محاولة مهلة وتقسيم 10/10 عند ≥20 معتمداً؛ حالة معلم موحّدة وتخصص في البرومبتات.
- **الاختبارات المحلية:** 18 فئة، **164 اختباراً، 0 فشل/خطأ**؛ حارس Room ناجح (الإصدار 3، بلا تغيير مخطط)؛ أصول التدريب ناجحة.
- **المتبقي:** تثبيت APK v3.4.0 يدوياً وإعادة الاختبار العملي على كتاب حقيقي (RAG/البث/الباكتيست التقني/المعلم)؛ الاختبار الحي النهائي (`scripts/ci/live_test.sh`) — يتوقف على ADB/Shizuku/root (غير متوفرة)؛ تحسينات اختيارية (PDF عربي معكوس، نموذج أكبر من 0.5B عند الحاجة، كاش تمثيلات دائم).

## موقع المشروع
- مجلد العمل (workspace): `/data/user/0/ai.antigem/files/home/projects/ai-nucleus-studio`
- مستودع git الفعلي: `ai-nucleus-studio/` داخل مجلد العمل أعلاه (نفّذ أوامر Gradle/git من داخله).
- الجهاز: Samsung SM-N960U — Android 10 (API 29) — داخل بيئة AntiGem. `adb` غير متصل، Shizuku/root غير متوفرين.

## قواعد العمل الإلزامية
1. **اللغة:** الرد دائماً بالعربية، وشرح كل شيء بوضوح.
2. **أوامر shell:** كل أمر يبدأ بتعليق عربي `# ...`.
3. **قبل تثبيت/تنزيل أي أداة جديدة:** أخبر المستخدم بالعربية بما هي ووظيفتها وحجمها وانتظر الإذن.
4. **الفحوص قبل أي إيداع/دفع:**
   - `cd ai-nucleus-studio && adev ./gradlew :app:testDebugUnitTest --console=plain` (المتوقع 164/164، المدة ~2.5–6 دقائق، استخدم timeout ≥ 600000).
   - `python3 scripts/ci/verify_room_schema.py` (حارس مخطط Room والترحيلات).
   - `python3 scripts/training/validate_training_assets.py` عند لمس سكربتات/بيانات التدريب.
   - بعد أي تعديل على الكيانات/المخطط: أعد تصدير `3.json` عبر التصريف ثم حدّث `AppMigrations` و`DatabaseMigrationTest` و`verify_room_schema.py` مربوطان تلقائياً بالملفات.
5. **أسلوب الإيداع:** `refactor(scope): ... (phase N)` أو `fix(...)`/`docs(...)` بأسلوب الرسائل السابقة، والتزام واحد لكل وحدة منطقية.
6. **الدفع:** `git push origin main` على دفعات صغيرة (التزام لكل دفعة) دون `--force`، وتأكد من نجاح CI عبر `gh run list`/`gh run watch`. (سياسة «لا push» القديمة أُلغيت بطلب المستخدم.)
7. **الإصدار:** عند إضافة مرحلة/ميزة: ارفع `versionName/versionCode` في `app/build.gradle.kts`، وأضف قسماً في `RELEASE_NOTES.md`، وحدّث `docs/ARCHITECTURE.md` و`docs/AUTOMATION.md` و`README.md` و`docs/PROJECT_MEMORY.md`.

## السياسة العلمية والأخلاقية الثابتة للمشروع
- بحث/تعليم ومحاكاة **ورقية** فقط — **لا تنفيذ صفقات حقيقية**.
- **لا نظرة مستقبلية** في الباكتست؛ تنفيذ عند إغلاق الشمعة، SL/TP من الإشارة، أولوية الوقف عند التلامس، معالجة الفجوات.
- **لا تدريب على val مطلقاً**؛ التقسيم العلمي حسب وحدة المصدر (لا تسرّب مصادر/أسئلة بين train/val)، وval ≥ 10 وtrain ≥ 10 مع تدقيق تلقائي.
- التقييم بلا حكم LLM: exact-match مطبَّع، token-F1، تغطية، keyword-recall، تشابه تمثيلات كطبقة ثانية، عينات val ببذرة ثابتة، bootstrap مقترن (400 عينة)، وحكم «عينات غير كافية» عند val < 10.
- **بوابة موافقة بشرية** قبل ترقية النموذج افتراضياً؛ الترقية التلقائية خيار صريح في الإعدادات فقط. عند الفشل: رفض المرشح + استعادة الأساس + تقطير علاجي.
- **سلامة النماذج:** لا يُحمَّل نموذج تالف/مفقود/غير مطابق البصمة؛ فحص SHA-256 + ترويسة GGUF + الحجم + الموترات؛ أول فحص بلا بصمة مرجعية يحفظ خط أساس TOFU مع تحذير. `verifyModelBeforeLoad` مفعّل افتراضياً.
- **التشخيص:** قراءة فقط، تقرير عربي قابل للمشاركة **بدون أي مفاتيح API**، يُحفظ في `files/diagnostics_report.txt`.
- **قاعدة البيانات:** ترحيلات صريحة **غير مدمّرة** (`ALTER TABLE ... ADD COLUMN` فقط)، لا `fallbackToDestructiveMigration`، والمخططات المُصدَّرة `app/schemas/.../{2,3}.json` مُودَعة.
- **الخصوصية:** لا تُودَع أسرار/مفاتيح API في المستودع.

## أوامر سريعة
```bash
# تشغيل اختبارات الوحدة محلياً (من جذر المستودع ai-nucleus-studio/)
adev ./gradlew :app:testDebugUnitTest --console=plain

# حارس مخطط Room + سكربتات التدريب
python3 scripts/ci/verify_room_schema.py
python3 scripts/training/validate_training_assets.py

# بناء APK محلياً دون NDK (نسخ JNI المبنية مسبقاً مؤقتاً وتخطي CMake) — ملاحظة: JNI المحلي القديم لا يتضمن
# nativeRequestStop/تجميع UTF-8 الجديد في v3.4.0؛ استخدم APK الرسمي من CI لاختبار البث/الإلغاء
SRC="app/build/manual-jniLibs/arm64-v8a/libainucleus_jni.so"
DST="app/src/main/jniLibs/arm64-v8a"; cp "$SRC" "$DST/libainucleus_jni.so"
adev ./gradlew :app:assembleDebug --console=plain \
  -x ":app:configureCMakeDebug[arm64-v8a]" -x ":app:buildCMakeDebug[arm64-v8a]"
rm -f "$DST/libainucleus_jni.so"

# البناء الرسمي: يكفي push إلى main (ci.yml) ثم:
gh run list --workflow=ci.yml --branch=main --limit 3
gh run watch <RUN_ID> --exit-status --interval 15
gh run download <RUN_ID> -n ai-nucleus-studio-debug-apk -D /path/out

# الاختبار الحي النهائي (يتطلب جهاز adb متصل + APK تصحيح قابل للتصحيح)
bash scripts/ci/live_test.sh
```

## ملفات مفصلية سريعة
- `docs/PROJECT_MEMORY.md` — التقرير الكامل لذاكرة المشروع (الحالة، المراحل، الترحيل، البناء، الاختبار الحي، الخطوات القادمة).
- `docs/TEST_REPORT_v3.3.0.md` — تقرير الاختبار العملي v3.3.0: النقاط (12) ↔ إصلاحات v3.3.1 ↔ المتبقي.
- `docs/TEST_REPORT_v3.3.1.md` — تقرير الاختبار العملي v3.3.1 (2026-12-26) من البداية مع RAG: النتائج والأرقام وأسباب الخلل وأولويات التطوير.
- `docs/FIXES_v3.4.0.md` — تقرير إصلاحات v3.4.0 ومطابقة أولويات v3.3.1 (RAG/البث/الباكتيست التقني/المعلم/التقسيم/التخصص).
- `RELEASE_NOTES.md` — سجل الإصدارات (v3.4.0 / v3.3.1 / v3.3.0 / v3.2.0 ...).
- `data/db/AppMigrations.kt` + `app/schemas/.../{2,3}.json` — الترحيلات والمخططات.
- `scripts/ci/verify_room_schema.py` + `scripts/ci/live_test.sh` — حارس CI والاختبار الحي.
- `data/integrity/*` + `data/diagnostics/*` — سلامة النماذج والتشخيص.
- `data/eval/EvalLogic.kt` + `data/training/ScientificSplit.kt` + `data/pipeline/LearningPipelineService.kt` — التقييم العلمي والمسار المغلق.
- `app/src/test/java/com/ainucleus/studio/` — 18 فئة اختبار (164 اختباراً).
