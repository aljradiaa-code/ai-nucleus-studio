# AI Nucleus Studio

مختبر تعلّم وتقطير ونماذج لغوية صغيرة على الجهاز، مع محاكاة تداول ورقي وتحليل فني وتصدير بيانات تدريب QLoRA/LoRA جاهزة لـ Colab. الإصدار الحالي **3.0.0** (`versionCode 14`).

> سياسة المشروع: بحث/تعليم ومحاكاة ورقية فقط — **لا تنفيذ صفقات حقيقية**، ولا نظرة مستقبلية في الباكتست، ولا تدريب على مجموعة التحقق، مع بوابة مراجعة بشرية قبل ترقية أي نموذج.

## البناء السحابي (بدون NDK على الهاتف)
كل عمليات البناء والاختبار والتدريب الثقيل تتم عبر GitHub Actions:

- **CI** (`.github/workflows/ci.yml`): فحص سكربتات التدريب + اختبارات الوحدة + بناء `app-debug.apk` مع JNI/CMake ورفعه كـ Artifact.
- **Release APK** (`.github/workflows/release.yml`): عند دفع وسم `v*` يبني APK/AAB وينشر Release مع `SHA256SUMS.txt`.
- **Train LoRA/QLoRA** (`.github/workflows/train-lora.yml`): يدعم وضع Smoke على CPU، أو تدريباً حقيقياً على Runner خاص بوسم `self-hosted-gpu`.
- **Publish Model** (`.github/workflows/publish-model.yml`): يسجل GGUF في `models/manifest.json` مع SHA-256 وينشره كـ Release.

## سكربتات الأتمتة
- `scripts/training/validate_training_assets.py`: استبدال المتغيرات، `py_compile`، `bash -n`، ومجموعة بيانات اصطناعية للفحص.
- `scripts/training/validate_dataset.py`: بوابة جودة لـ `train.jsonl`/`val.jsonl` (أدوار، فراغ، تكرار، تسرّب train/val، نسبة التحقق).
- `scripts/models/update_manifest.py`: التحقق من ترويسة `GGUF` وحساب SHA-256 والتسجيل في الـ manifest.
- `scripts/training/smoke_pipeline.sh`: اختبار سريع كامل لخط التدريب بدون مكتبات ثقيلة.

## الاختبارات
- `./gradlew :app:testDebugUnitTest` (شامل اختبارات منطق التقطير والتقسيم والتداول والأدوات).
- `python3 scripts/training/validate_training_assets.py`.

## التوثيق
- `TRAINING_LAB.md` — دليل مختبر التدريب.
- `docs/ARCHITECTURE.md` — المعمارية.
- `docs/TRADING_RULES.md` — قواعد التحليل والمحاكاة الورقية.
- `docs/AUTOMATION.md` — خط الأتمتة على GitHub.
- `docs/DESIGN_SYSTEM.md` — نظام التصميم والواجهة.
- `RELEASE_NOTES.md` — سجل الإصدارات.
