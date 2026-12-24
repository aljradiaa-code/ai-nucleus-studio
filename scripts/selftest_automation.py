#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""Self-test for dataset gate and model manifest registration (stdlib only)."""
import json
import sys
import tempfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / "scripts/models"))
from update_manifest import update_manifest  # noqa: E402


def main() -> int:
    with tempfile.TemporaryDirectory(prefix="nucleus-selftest-") as tmp:
        p = Path(tmp)
        # 1) valid GGUF-like artifact registers correctly
        gguf = p / "model.gguf"
        gguf.write_bytes(b"GGUF" + b"\x00" * 4096)
        manifest = p / "manifest.json"
        entry = update_manifest(manifest, gguf, "v-test", "Qwen/Qwen2.5-0.5B-Instruct", "qlora", "abc", "selftest")
        assert entry["sizeBytes"] == 4100 and len(entry["sha256"]) == 64
        loaded = json.loads(manifest.read_text(encoding="utf-8"))
        assert loaded["latest"] == "v-test" and loaded["models"]["v-test"]["file"] == "model.gguf"

        # 2) invalid GGUF must be rejected
        bad = p / "bad.gguf"
        bad.write_bytes(b"NOPE" + b"\x00" * 4096)
        try:
            update_manifest(manifest, bad, "v-bad", "x", "lora")
            raise AssertionError("bad GGUF accepted")
        except ValueError:
            pass

        # 3) leakage between train and val must be rejected by validate_dataset CLI
        ds = p / "ds"
        ds.mkdir()
        row = {"messages": [{"role": "system", "content": "s"}, {"role": "user", "content": "ما هو RSI؟"},
                            {"role": "assistant", "content": "مؤشر يقيس الزخم."}]}
        (ds / "train.jsonl").write_text(json.dumps(row, ensure_ascii=False) + "\n", encoding="utf-8")
        (ds / "val.jsonl").write_text(json.dumps(row, ensure_ascii=False) + "\n", encoding="utf-8")
        import subprocess
        r = subprocess.run([sys.executable, str(ROOT / "scripts/training/validate_dataset.py"),
                            "--dataset-dir", str(ds), "--min-train", "1", "--min-val", "1"],
                           capture_output=True, text=True)
        assert r.returncode != 0 and "leakage" in r.stderr, r.stderr
    print("OK: automation self-test (manifest + leakage gate)")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
