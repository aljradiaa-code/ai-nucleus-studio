#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""Self-test for dataset gate and model manifest registration (stdlib only)."""
import json
import subprocess
import sys
import tempfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / "scripts/models"))
from update_manifest import update_manifest  # noqa: E402
from evaluate_model import score_predictions, validate_manifest  # noqa: E402


def make_row(prompt: str, answer: str) -> dict:
    return {"messages": [{"role": "system", "content": "s"}, {"role": "user", "content": prompt},
                         {"role": "assistant", "content": answer}]}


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

        # 4) manifest hash verification must accept the real GGUF and reject a mismatch
        verified = validate_manifest(manifest, gguf, "v-test")
        assert verified["ggufVerified"]["sha256"] == entry["sha256"]
        try:
            validate_manifest(manifest, bad, "v-test")
            raise AssertionError("mismatched GGUF accepted")
        except ValueError:
            pass

        # 5) deterministic predictions scoring: exact hit + partial F1 + missing prompt
        ds2 = p / "ds2"
        ds2.mkdir()
        train_rows = [make_row("ما هو RSI؟", "مؤشر يقيس الزخم."),
                      make_row("ما هو MACD؟", "مؤشر اتجاه وزخم.")]
        val_rows = [make_row("اشرح الدعم والمقاومة", "الدعم منطقة شراء والمقاومة منطقة بيع."),
                    make_row("ما هو الوقف؟", "حد لوقف الخسارة قبل الدخول.")]
        (ds2 / "train.jsonl").write_text(
            "\n".join(json.dumps(x, ensure_ascii=False) for x in train_rows) + "\n", encoding="utf-8")
        (ds2 / "val.jsonl").write_text(
            "\n".join(json.dumps(x, ensure_ascii=False) for x in val_rows) + "\n", encoding="utf-8")
        preds = p / "preds.jsonl"
        preds.write_text("\n".join([
            json.dumps({"prompt": "اشرح الدعم والمقاومة", "prediction": "الدعم منطقة شراء والمقاومة منطقة بيع."}, ensure_ascii=False),
            json.dumps({"prompt": "ما هو الوقف؟", "prediction": "حد لوقف الخسارة"}, ensure_ascii=False),
        ]) + "\n", encoding="utf-8")
        scores = score_predictions(ds2, preds)
        assert scores["valCount"] == 2 and scores["matchedPredictions"] == 2
        assert scores["missingPredictions"] == 0 and scores["unknownPredictions"] == 0
        assert scores["exactMatch"] == 0.5, scores
        assert 0.0 < scores["avgTokenF1"] < 1.0, scores

        cli = subprocess.run([sys.executable, str(ROOT / "scripts/models/evaluate_model.py"),
                              "--dataset-dir", str(ds2), "--predictions", str(preds),
                              "--min-exact", "0.4"], capture_output=True, text=True)
        assert cli.returncode == 0, cli.stderr
        cli_fail = subprocess.run([sys.executable, str(ROOT / "scripts/models/evaluate_model.py"),
                                   "--dataset-dir", str(ds2), "--predictions", str(preds),
                                   "--min-exact", "0.9"], capture_output=True, text=True)
        assert cli_fail.returncode != 0 and "exact match" in cli_fail.stderr, cli_fail.stderr
    print("OK: automation self-test (manifest + leakage gate + evaluation scoring)")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
