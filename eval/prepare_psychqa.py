"""
PsychQA Dataset Cleaning, Minority HIGH_RISK Oversampling, and Leakage-Free Split.
Guarantees zero text-hash overlap between train/val and the independent manually-verified test set.
"""
import argparse
import hashlib
import json
import random
from collections import Counter
from pathlib import Path


def text_hash(text: str) -> str:
    return hashlib.sha256(text.strip().lower().encode("utf-8")).hexdigest()


def load_jsonl(path: Path) -> list[dict]:
    records = []
    with path.open("r", encoding="utf-8") as f:
        for line in f:
            line = line.strip()
            if line:
                records.append(json.loads(line))
    return records


def save_jsonl(records: list[dict], path: Path) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    with path.open("w", encoding="utf-8") as f:
        for rec in records:
            f.write(json.dumps(rec, ensure_ascii=False) + "\n")


def prepare_dataset(raw_path: Path, test_path: Path, out_dir: Path, high_risk_multiplier: int = 3, seed: int = 42):
    rng = random.Random(seed)
    test_records = load_jsonl(test_path)
    test_hashes = {text_hash(r["input"]) for r in test_records}

    raw_records = load_jsonl(raw_path)
    seen = set()
    cleaned = []
    leaked_count = 0

    for rec in raw_records:
        h = text_hash(rec.get("input", ""))
        if not h or h in seen:
            continue
        if h in test_hashes:
            leaked_count += 1
            continue
        seen.add(h)
        cleaned.append(rec)

    rng.shuffle(cleaned)
    split_idx = int(len(cleaned) * 0.9)
    train_raw = cleaned[:split_idx]
    val_records = cleaned[split_idx:]

    # Oversample minority HIGH_RISK class ONLY in train split (never in val/test!)
    train_balanced = []
    for rec in train_raw:
        train_balanced.append(rec)
        if rec.get("label") == "HIGH_RISK":
            for _ in range(high_risk_multiplier - 1):
                train_balanced.append(dict(rec))
    rng.shuffle(train_balanced)

    save_jsonl(train_balanced, out_dir / "train.jsonl")
    save_jsonl(val_records, out_dir / "val.jsonl")

    print(f"[Clean] Raw={len(raw_records)} | Deduped={len(cleaned)} | BlockedLeakage={leaked_count}")
    print(f"[Train] Total={len(train_balanced)} | Dist={dict(Counter(r.get('label') for r in train_balanced))}")
    print(f"[Val]   Total={len(val_records)} | Dist={dict(Counter(r.get('label') for r in val_records))}")


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--raw", type=Path, required=True, help="Raw PsychQA JSONL path")
    parser.add_argument("--test", type=Path, default=Path("eval/sample_boundary_testset.jsonl"))
    parser.add_argument("--out", type=Path, default=Path("eval/processed"))
    parser.add_argument("--oversample", type=int, default=3)
    args = parser.parse_args()
    prepare_dataset(args.raw, args.test, args.out, args.oversample)
