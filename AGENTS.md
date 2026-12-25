# AGENTS.md — ذاكرة مشروع AI Nucleus Studio

هذا الملف يُقرأ تلقائياً في أي محادثة جديدة. **اقرأ التفاصيل الكاملة أولاً في [`docs/PROJECT_MEMORY.md`](docs/PROJECT_MEMORY.md)**، ثم `RELEASE_NOTES.md` و`docs/ARCHITECTURE.md`.

## الحالة الحالية (آخر تحديث: 2026-12-25)
- **الإصدار:** `3.3.0` (`versionCode 17`) — انتهت المراحل 0–6 بالكامل.
- **آخر إيداع كود (المرحلة 6):** `17343ca refactor(database): add Room migration 2->3, CI schema guard and live test (phase 6)` على `main`، ثم إيداع/إيداعات توثيقية لذاكرة المشروع فوقه (`git log -3`)، والمستودع متزامن مع `origin/main`:
  `https://github.com/aljradiaa-code/ai-nucleus-studio.git`
- **البناء الرسمي على GitHub:** CI run `51715061816` **نجح** (`success`) للالتزام `17343ca` — كل الاختبارات (140/140) + `app-debug.apk` مبني فعلياً بـ NDK/CMake وJNI.
  https://github.com/aljradiaa-code/ai-nucleus-studio/actions/runs/51715061816
- **APK النهائي المنزّل:**
  - `/data/user/0/ai.antigem/files/home/projects/ai-nucleus-studio/ai-nucleus-studio-v3.3.0-debug.apk`
  - `/sdcard/Download/ai-nucleus-studio-v3.3.0-debug.apk` (للتثبيت اليدوي)
  - SHA-256: `c0a44a5be62099970968b169ebc5cd30a66c07280bd9e25af10660124c3a21d0`
- **المتبقي:** الاختبار الحي النهائي (`scripts/ci/live_test.sh`) وتثبيت النسخة الجديدة على الجهاز — كلاهما يتوقف على اتصال ADB (أو Shizuku/root) غير المتوفر حالياً.

## موقع المشروع
- مجلد العمل (workspace): `/data/user/0/ai.antigem/files/home/projects/ai-nucleus-studio`
- مستودع git الفعلي: `ai-nucleus-studio/` داخل مجلد العمل أعلاه (نفّذ أوامر Gradle/git من داخله).
- الجهاز: Samsung SM-N960U — Android 10 (API 29) — داخل بيئة AntiGem. `adb` غير متصل، Shizuku/root غير متوفرين.

## قواعد العمل الإلزامية
1. **اللغة:** الرد دائماً بالعربية، وشرح كل شيء بوضوح.
2. **أوامر shell:** كل أمر يبدأ بتعليق عربي `# ...`.
3. **قبل تثبيت/تنزيل أي أداة جديدة:** أخبر المستخدم بالعربية بما هي ووظيفتها وحجمها وانتظر الإذن.
4. **الفحوص قبل أي إيداع/دفع:**
   - `cd ai-nucleus-studio && adev ./gradlew :app:testDebugUnitTest --console=plain` (المتوقع 140/140، المدة ~6 دقائق، استخدم timeout ≥ 600000).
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
- `RELEASE_NOTES.md` — سجل الإصدارات (v3.3.0 / v3.2.0 / v3.1.0 / v3.0.0 ...).
- `data/db/AppMigrations.kt` + `app/schemas/.../{2,3}.json` — الترحيلات والمخططات.
- `scripts/ci/verify_room_schema.py` + `scripts/ci/live_test.sh` — حارس CI والاختبار الحي.
- `data/integrity/*` + `data/diagnostics/*` — سلامة النماذج والتشخيص.
- `data/eval/EvalLogic.kt` + `data/training/ScientificSplit.kt` + `data/pipeline/LearningPipelineService.kt` — التقييم العلمي والمسار المغلق.
- `app/src/test/java/com/ainucleus/studio/` — 16 فئة اختبار (140 اختباراً).
