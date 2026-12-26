# AGENTS.md — ذاكرة مشروع AI Nucleus Studio

هذا الملف يُقرأ تلقائياً في أي محادثة جديدة. **اقرأ التفاصيل الكاملة أولاً في [`docs/PROJECT_MEMORY.md`](docs/PROJECT_MEMORY.md)**، ثم `RELEASE_NOTES.md` و`docs/ARCHITECTURE.md`.

## الحالة الحالية (آخر تحديث: 2026-12-26)
- **الإصدار:** `3.3.1` (`versionCode 18`) — فوق المراحل 0–6 المكتملة، بإصلاحات تجربة استخدام وأداء RAG/الباكتيست.
- **آخر إيداع كود:** `fc0fa29 fix(version): bump to 3.3.1 and document usability and performance fixes` على `main` (فوق 5 إيداعات إصلاح: `4efa957`, `79b4c58`, `88f1f5c`, `4084e69`, `a5b7632`)، ثم إيداع توثيقي لذاكرة المشروع فوقه؛ المستودع متزامن مع `origin/main`:
  `https://github.com/aljradiaa-code/ai-nucleus-studio.git`
- **CI الرسمي على GitHub:** run `51865816574` **نجح** (`success`) للالتزام `fc0fa29` — 152 اختبار وحدة (17 فئة) + حارس مخطط Room + بناء `app-debug.apk` بـ NDK/CMake وJNI.
  https://github.com/aljradiaa-code/ai-nucleus-studio/actions/runs/51865816574
- **APK النهائي للإصدار 3.3.1:**
  - `/data/user/0/ai.antigem/files/home/projects/ai-nucleus-studio/ai-nucleus-studio-v3.3.1-debug.apk`
  - `/sdcard/Download/ai-nucleus-studio-v3.3.1-debug.apk` (للتثبيت اليدوي فوق 3.3.0)
  - SHA-256: `a9e88a588a3afb09521bed4e5e17c58cca9d89546e1b567554db53af0736c569` (106 MB، `versionCode 18`)
- **الاختبار العملي v3.3.1 (2026-12-26):** `docs/TEST_REPORT_v3.3.1.md` — نسخة 3.3.1 (18) مثبّتة فعلياً واختُبرت من البداية مع RAG. التشخيص سليم (16 فحصاً، 0 خطأ) والسوق والمحفظة والمعلم المتوافق مع OpenAI تعمل، لكن RAG غير موثوق (قصّ 600 حرف + تقطيع 4000 حرف + استرجاع دلالي مهيمن)، نموذج 0.5B يقلب M5/M15 ويهلوس، الردود تستغرق 56–209 ثانية، جودة أمثلة المعلم ثابتة 0.50 بلا مصادر، val < 10 في المجموعات الصغيرة، اختبار الاستيعاب 33% (فشل بوابة 75%). التوصيات مرتبة في القسم 8 من التقرير.
- **المتبقي:** معالجة أولويات تقرير v3.3.1 (أعلاها إصلاح RAG: تقطيع أدق، إلغاء/رفع حد القص، تطبيع `وCHoCH`، وزن معجمي/FTS؛ ثم السرعة والبث والإلغاء؛ وجودة أمثلة المعلم والتقسيم العلمي)؛ الاختبار الحي النهائي (`scripts/ci/live_test.sh`) — يتوقف على ADB/Shizuku/root (غير متوفرة)؛ تحسينات لاحقة اختيارية (PDF عربي معكوس، باكتيست تقني بلا LLM).

## موقع المشروع
- مجلد العمل (workspace): `/data/user/0/ai.antigem/files/home/projects/ai-nucleus-studio`
- مستودع git الفعلي: `ai-nucleus-studio/` داخل مجلد العمل أعلاه (نفّذ أوامر Gradle/git من داخله).
- الجهاز: Samsung SM-N960U — Android 10 (API 29) — داخل بيئة AntiGem. `adb` غير متصل، Shizuku/root غير متوفرين.

## قواعد العمل الإلزامية
1. **اللغة:** الرد دائماً بالعربية، وشرح كل شيء بوضوح.
2. **أوامر shell:** كل أمر يبدأ بتعليق عربي `# ...`.
3. **قبل تثبيت/تنزيل أي أداة جديدة:** أخبر المستخدم بالعربية بما هي ووظيفتها وحجمها وانتظر الإذن.
4. **الفحوص قبل أي إيداع/دفع:**
   - `cd ai-nucleus-studio && adev ./gradlew :app:testDebugUnitTest --console=plain` (المتوقع 152/152، المدة ~2.5–6 دقائق، استخدم timeout ≥ 600000).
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

# بناء APK محلياً دون NDK (نسخ JNI المبنية مسبقاً مؤقتاً وتخطي CMake)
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
- `RELEASE_NOTES.md` — سجل الإصدارات (v3.3.0 / v3.2.0 / v3.1.0 / v3.0.0 ...).
- `data/db/AppMigrations.kt` + `app/schemas/.../{2,3}.json` — الترحيلات والمخططات.
- `scripts/ci/verify_room_schema.py` + `scripts/ci/live_test.sh` — حارس CI والاختبار الحي.
- `data/integrity/*` + `data/diagnostics/*` — سلامة النماذج والتشخيص.
- `data/eval/EvalLogic.kt` + `data/training/ScientificSplit.kt` + `data/pipeline/LearningPipelineService.kt` — التقييم العلمي والمسار المغلق.
- `app/src/test/java/com/ainucleus/studio/` — 17 فئة اختبار (152 اختباراً).
