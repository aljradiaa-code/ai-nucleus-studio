# AI Nucleus Studio

مختبر تعلّم وتقطير ونماذج لغوية صغيرة على الجهاز، مع محاكاة تداول ورقي وتحليل فني وتصدير بيانات تدريب QLoRA/LoRA جاهزة لـ Colab. الإصدار الحالي **3.3.1** (`versionCode 18`).

> سياسة المشروع: بحث/تعليم ومحاكاة ورقية فقط — **لا تنفيذ صفقات حقيقية**، ولا نظرة مستقبلية في الباكتست، ولا تدريب على مجموعة التحقق، مع بوابة مراجعة بشرية قبل ترقية أي نموذج.

## البناء السحابي (بدون NDK على الهاتف)
كل عمليات البناء والاختبار والتدريب الثقيل تتم عبر GitHub Actions:

- **CI** (`.github/workflows/ci.yml`): فحص سكربتات التدريب + حارس مخطط Room وترحيلاته (`scripts/ci/verify_room_schema.py`) + اختبارات الوحدة (منها `DatabaseMigrationTest` و`IntegrityDiagnosticsTest`) + بناء `app-debug.apk` مع JNI/CMake ورفعه كـ Artifact.
- **Release APK** (`.github/workflows/release.yml`): عند دفع وسم `v*` يشغّل حارس المخطط والاختبارات ثم يبني APK/AAB وينشر Release مع `SHA256SUMS.txt`.
- **Train LoRA/QLoRA** (`.github/workflows/train-lora.yml`): يدعم وضع Smoke على CPU، أو تدريباً حقيقياً على Runner خاص بوسم `self-hosted-gpu`، ويرفع `merged-model` و`model-bundle`.
- **Export GGUF** (`.github/workflows/export-gguf.yml`): يحوّل `merged-model` من run تدريب محدد إلى GGUF Q4_K_M ويسجّل مرشحاً في manifest.
- **Dataset Build & Gate** (`.github/workflows/dataset-build.yml`): يتحقق من بوابة جودة البيانات ويصدّر `dataset-card`.
- **Evaluate Model** (`.github/workflows/evaluate-model.yml`): تقييم حتمي (exact-match / token-F1 اختيارياً) + التحقق من manifest/GGUF.
- **Publish Model** (`.github/workflows/publish-model.yml`): يسجل GGUF في `models/manifest.json` مع SHA-256 وينشره كـ Release.
- **Nightly Checks** (`.github/workflows/nightly.yml`): فحوص الأتمتة اليومية + اختبارات الوحدة.

## مجموعة بيانات تجريبية
`datasets/sample/{train,val}.jsonl` — 13 سؤال تدريب و3 أسئلة تحقق تعليمية عربية (بدون تسرّب)، للاختبار السريع للمسارات. للتدريب الحقيقي ضع بياناتك في `datasets/current/`.

## سكربتات الأتمتة
- `scripts/training/validate_training_assets.py`: استبدال المتغيرات، `py_compile`، `bash -n`، ومجموعة بيانات اصطناعية للفحص.
- `scripts/training/validate_dataset.py`: بوابة جودة لـ `train.jsonl`/`val.jsonl` (أدوار، فراغ، تكرار، تسرّب train/val، نسبة التحقق).
- `scripts/models/update_manifest.py`: التحقق من ترويسة `GGUF` وحساب SHA-256 والتسجيل في الـ manifest.
- `scripts/training/smoke_pipeline.sh`: اختبار سريع كامل لخط التدريب بدون مكتبات ثقيلة.
- `scripts/ci/verify_room_schema.py`: حارس مخطط Room والترحيلات (محاكاة sqlite3 كاملة لكل ترحيل).
- `scripts/ci/live_test.sh`: الاختبار الحي النهائي على جهاز adb (تثبيت + تشغيل + فحص أعطال + قاعدة v3 + ترحيل حي 2→3 بحفظ البيانات).

## الاختبارات
- `./gradlew :app:testDebugUnitTest` (152 اختبار وحدة: منطق التقطير والتقسيم والتداول والأدوات، فاحص GGUF وسلامة النماذج والتشخيص، رسائل أخطاء المعلم، تقليم سياق RAG، وترحيل قاعدة البيانات 2→3 عبر sqlite-jdbc).
- `python3 scripts/training/validate_training_assets.py`.
- `python3 scripts/ci/verify_room_schema.py`.
- `scripts/ci/live_test.sh` (يتطلب جهاز adb متصلًا وAPK تصحيح).

## التوثيق
- `TRAINING_LAB.md` — دليل مختبر التدريب.
- `docs/ARCHITECTURE.md` — المعمارية.
- `docs/TRADING_RULES.md` — قواعد التحليل والمحاكاة الورقية.
- `docs/AUTOMATION.md` — خط الأتمتة على GitHub.
- `docs/DESIGN_SYSTEM.md` — نظام التصميم والواجهة.
- `docs/PROJECT_MEMORY.md` — ذاكرة المشروع وتقرير الحالة والبناء (للمحادثات الجديدة).
- `AGENTS.md` — ملخص الحالة وقواعد العمل للمساعدين.
- `RELEASE_NOTES.md` — سجل الإصدارات.
