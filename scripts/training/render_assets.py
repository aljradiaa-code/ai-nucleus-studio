#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""Renders the training asset templates into a ready-to-run folder."""
import argparse
import re
import shutil
from pathlib import Path

DEFAULTS = {
    "BASE_MODEL": "Qwen/Qwen2.5-0.5B-Instruct",
    "METHOD": "qlora",
    "SPECIALIZATION": "التداول",
    "TRAIN_COUNT": "0",
    "VAL_COUNT": "0",
    "ZIP_NAME": "nucleus_train_dataset.zip",
    "EPOCHS": "3",
}

FILES = ["train_lora.py", "merge_to_gguf.sh", "requirements.txt", "README_AR.md"]


def render(src_dir: Path, out_dir: Path, overrides: dict | None = None) -> list[Path]:
    values = dict(DEFAULTS)
    if overrides:
        values.update({k: str(v) for k, v in overrides.items() if v is not None})
    out_dir.mkdir(parents=True, exist_ok=True)
    written: list[Path] = []
    for name in FILES:
        src = src_dir / name
        if not src.is_file():
            raise FileNotFoundError(f"missing training asset: {src}")
        text = src.read_text(encoding="utf-8")
        for key, value in values.items():
            text = text.replace("{{" + key + "}}", value)
        dst = out_dir / name
        dst.write_text(text, encoding="utf-8")
        if name.endswith(".sh"):
            dst.chmod(0o755)
        written.append(dst)
    return written


def leftover_placeholders(text: str) -> list[str]:
    return sorted(set(re.findall(r"\{\{[A-Z0-9_]+\}\}", text)))


def main() -> int:
    parser = argparse.ArgumentParser(description="Render training assets with substituted placeholders")
    parser.add_argument("--src", default="app/src/main/assets/training")
    parser.add_argument("--out", default="build/training")
    parser.add_argument("--base-model", default=DEFAULTS["BASE_MODEL"])
    parser.add_argument("--method", default=DEFAULTS["METHOD"])
    parser.add_argument("--epochs", default=DEFAULTS["EPOCHS"])
    parser.add_argument("--specialization", default=DEFAULTS["SPECIALIZATION"])
    parser.add_argument("--train-count", default=DEFAULTS["TRAIN_COUNT"])
    parser.add_argument("--val-count", default=DEFAULTS["VAL_COUNT"])
    parser.add_argument("--zip-name", default=DEFAULTS["ZIP_NAME"])
    args = parser.parse_args()
    overrides = {k.upper(): v for k, v in vars(args).items() if k not in ("src", "out")}
    written = render(Path(args.src), Path(args.out), overrides)
    for path in written:
        left = leftover_placeholders(path.read_text(encoding="utf-8"))
        if left:
            raise SystemExit(f"unreplaced placeholders in {path.name}: {left}")
    print(f"rendered {len(written)} files -> {args.out}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
