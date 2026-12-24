# مجلد مجموعات البيانات

ضع هنا مجموعة بيانات جاهزة للتدريب في:

```
datasets/current/train.jsonl
datasets/current/val.jsonl
```

كل سطر كائن JSON بصيغة chat:

```json
{"messages":[{"role":"system","content":"..."},{"role":"user","content":"..."},{"role":"assistant","content":"..."}]}
```

قبل التدريب يُشغَّل:

```bash
python3 scripts/training/validate_dataset.py --dataset-dir datasets/current --out-card build/dataset-card.json
```

المعيار: أدوار صحيحة، نصوص غير فارغة، لا تكرار داخل المجموعة، لا تسرّب بين train/val، ونسبة تحقق معقولة.
