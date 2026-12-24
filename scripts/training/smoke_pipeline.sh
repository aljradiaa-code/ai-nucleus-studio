#!/usr/bin/env bash
# CPU smoke test for the GPU training pipeline:
# validates rendered scripts, dataset gate, and manifest publishing without installing torch.
set -euo pipefail

WORK="$(mktemp -d)"
trap 'rm -rf "$WORK"' EXIT

ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
cd "$ROOT"

python3 scripts/training/render_assets.py --out "$WORK/training" \
  --base-model "Qwen/Qwen2.5-0.5B-Instruct" --method qlora --epochs 3

python3 -m py_compile "$WORK/training/train_lora.py"
bash -n "$WORK/training/merge_to_gguf.sh"

python3 - "$WORK/dataset" <<'PY'
import json, sys
from pathlib import Path
dst = Path(sys.argv[1]); dst.mkdir(parents=True)
for name, n in (("train.jsonl", 6), ("val.jsonl", 2)):
    with (dst / name).open("w", encoding="utf-8") as f:
        for i in range(1, n + 1):
            f.write(json.dumps({"messages": [
                {"role": "system", "content": "أنت مساعد تعليمي."},
                {"role": "user", "content": f"سؤال {name} رقم {i}؟"},
                {"role": "assistant", "content": f"جواب تعليمي مختصر رقم {i} حول إدارة المخاطر."},
            ]}, ensure_ascii=False) + "\n")
PY

python3 "$WORK/training/train_lora.py" --dataset-dir "$WORK/dataset" --validate-only
python3 scripts/training/validate_dataset.py --dataset-dir "$WORK/dataset" \
  --min-train 4 --min-val 1 --out-card "$WORK/card.json"

printf 'GGUF' > "$WORK/smoke.gguf"
head -c 4096 /dev/zero >> "$WORK/smoke.gguf"
python3 scripts/models/update_manifest.py --manifest "$WORK/manifest.json" \
  --gguf "$WORK/smoke.gguf" --version "smoke-v0" --base-model "Qwen/Qwen2.5-0.5B-Instruct" --method qlora
grep -q '"sha256"' "$WORK/manifest.json"
echo "OK: smoke pipeline completed"
