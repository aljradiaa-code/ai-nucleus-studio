#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""Validates exported training scripts and runs a synthetic dataset check (no torch needed)."""
import json
import py_compile
import subprocess
import sys
import tempfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(Path(__file__).resolve().parent))
from render_assets import render, leftover_placeholders  # noqa: E402

ASSETS = ROOT / "app/src/main/assets/training"


def write_jsonl(path: Path, rows: list[dict]) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    with path.open("w", encoding="utf-8") as fh:
        for row in rows:
            fh.write(json.dumps(row, ensure_ascii=False) + "\n")


def synthetic_dataset(dst: Path) -> None:
    system = "أنت مساعد تعليمي في تحليل الأسواق المالية."
    train = [
        {"messages": [
            {"role": "system", "content": system},
            {"role": "user", "content": f"ما هو المفهوم رقم {i} في التحليل الفني؟"},
            {"role": "assistant", "content": f"المفهوم رقم {i} يصف سلوك السعر في إطار زمني محدد ويُستخدم لفهم الاتجاه."},
        ]}
        for i in range(1, 7)
    ]
    val = [
        {"messages": [
            {"role": "system", "content": system},
            {"role": "user", "content": f"اشرح الفكرة التحقق رقم {i}؟"},
            {"role": "assistant", "content": f"الفكرة رقم {i} توضح قاعدة إدارة المخاطر قبل دخول الصفقة."},
        ]}
        for i in range(1, 3)
    ]
    write_jsonl(dst / "train.jsonl", train)
    write_jsonl(dst / "val.jsonl", val)


def main() -> int:
    with tempfile.TemporaryDirectory(prefix="nucleus-train-check-") as tmp:
        tmp_path = Path(tmp)
        out = tmp_path / "training"
        written = render(ASSETS, out)
        for path in written:
            left = leftover_placeholders(path.read_text(encoding="utf-8"))
            if left:
                raise SystemExit(f"leftover placeholders in {path.name}: {left}")

        py_compile.compile(str(out / "train_lora.py"), doraise=True)
        subprocess.run(["bash", "-n", str(out / "merge_to_gguf.sh")], check=True)
        subprocess.run(["bash", "-n", str(ROOT / "scripts/training/smoke_pipeline.sh")], check=True)

        dataset = tmp_path / "dataset"
        synthetic_dataset(dataset)
        subprocess.run(
            [sys.executable, str(out / "train_lora.py"),
             "--dataset-dir", str(dataset), "--validate-only"],
            check=True,
        )
        subprocess.run(
            [sys.executable, str(ROOT / "scripts/training/validate_dataset.py"),
             "--dataset-dir", str(dataset), "--min-train", "4", "--min-val", "1",
             "--out-card", str(tmp_path / "card.json")],
            check=True,
        )
        subprocess.run(
            [sys.executable, str(ROOT / "scripts/selftest_automation.py")],
            check=True,
        )
        print("OK: training assets, synthetic dataset validation, automation self-test")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
