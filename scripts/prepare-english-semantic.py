"""Build the optional English search pack: pinned model, vocabulary and a King James index in one file.

The pack is published as a release asset, not bundled in the apps. Its size and SHA-256 are written to
app/src/main/assets/semantic/english-pack.json, and both apps refuse a download that does not match.

    python scripts/prepare-english-semantic.py --cache .tools/english

--cache must hold model_quantized.onnx, tokenizer.json and vocab.txt from the pinned revision below.
"""
from pathlib import Path
import argparse
import hashlib
import json
import re
import struct
import numpy as np
import onnxruntime as ort
from tokenizers import Tokenizer

ROOT = Path(__file__).resolve().parent.parent
REPOSITORY = "Xenova/bge-small-en-v1.5"
REVISION = "ea104dacec62c0de699686887e3f920caeb4f3e3"
MODEL_SHA256 = "6c9c6101a956d62dfb5e7190c538226c0c5bb9cb27b651234b6df063ee7dbfe4"
PREFIX = "Represent this sentence for searching relevant passages: "
DIMENSION, MAX_LENGTH, PACK_VERSION = 384, 256, 1
NAME = f"yanjing-english-semantic-{PACK_VERSION}.bin"


def sha(data):
    return hashlib.sha256(data).hexdigest()


def passages(row):
    """The whole verse, plus its longer clauses: King James verses often join several thoughts."""
    text = row[3].strip()
    parts = [p.strip() for p in re.split(r"[;:.?!]", text) if len(p.strip()) >= 40]
    return [text] if len(parts) < 2 or len(text) < 160 else [text, *parts]


class Encoder:
    def __init__(self, cache):
        assert ort.__version__ == "1.25.1", "Match the Android runtime"
        self.model = (cache / "model_quantized.onnx").read_bytes()
        assert sha(self.model) == MODEL_SHA256
        self.tokenizer = Tokenizer.from_file(str(cache / "tokenizer.json"))
        self.tokenizer.enable_truncation(max_length=MAX_LENGTH)
        self.tokenizer.no_padding()
        options = ort.SessionOptions()
        options.intra_op_num_threads = 2
        options.inter_op_num_threads = 1
        self.session = ort.InferenceSession(self.model, sess_options=options, providers=["CPUExecutionProvider"])

    def encode(self, text):
        # One sequence per call, as in the apps: dynamic quantization depends on the batch.
        ids = np.array([self.tokenizer.encode(text).ids], dtype=np.int64)
        output = self.session.run(None, {"input_ids": ids, "attention_mask": np.ones_like(ids), "token_type_ids": np.zeros_like(ids)})[0][0, 0]
        return output / np.linalg.norm(output)


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--cache", type=Path, default=ROOT / ".tools/english")
    parser.add_argument("--output", type=Path, default=ROOT / "dist")
    args = parser.parse_args()
    encoder = Encoder(args.cache)
    rows = [line.split("\t") for line in (ROOT / "app/src/main/assets/bibles/kjv.tsv").read_text(encoding="utf-8").splitlines() if line and not line.startswith("#")]
    blocks = [(row, text) for row in rows for text in passages(row)]
    assert len(blocks) <= 60_000, len(blocks)
    store = args.cache / f"vectors-{sha(json.dumps([t for _, t in blocks]).encode())[:16]}.npy"
    if store.exists():
        vectors = np.load(store)
    else:
        vectors = np.empty((len(blocks), DIMENSION), dtype=np.float32)
        for i, (_, text) in enumerate(blocks):
            vectors[i] = encoder.encode(text)
            if i % 4000 == 0:
                print(f"{i}/{len(blocks)}", flush=True)
        np.save(store, vectors)
    index = bytearray(b"YJSEM001" + struct.pack("<III", len(blocks), DIMENSION, MAX_LENGTH))
    for (row, _), vector in zip(blocks, vectors):
        quantized = np.rint(vector / np.abs(vector).max() * 127).clip(-127, 127).astype(np.int8)
        key = int(row[0]) * 1_000_000 + int(row[1]) * 1000 + int(row[2])
        index += struct.pack("<If", key, 1.0 / float(np.linalg.norm(quantized.astype(np.float32)))) + quantized.tobytes()
    files = [("model.onnx", encoder.model), ("vocab.txt", (args.cache / "vocab.txt").read_bytes().replace(b"\r\n", b"\n")), ("kjv.i8", bytes(index))]
    pack, entries = bytearray(), []
    for name, data in files:
        entries.append({"name": name, "offset": len(pack), "bytes": len(data), "sha256": sha(data)})
        pack += data
    args.output.mkdir(parents=True, exist_ok=True)
    (args.output / NAME).write_bytes(pack)
    manifest = {
        "schema": 1, "version": PACK_VERSION, "bytes": len(pack), "sha256": sha(pack),
        "url": f"https://github.com/KiRenk0/yanjing-bible/releases/download/english-semantic-{PACK_VERSION}/{NAME}",
        "model": "BAAI/bge-small-en-v1.5", "onnxRepository": REPOSITORY, "revision": REVISION, "license": "MIT",
        "dimensions": DIMENSION, "maxTokens": MAX_LENGTH, "queryPrefix": PREFIX, "corpus": "kjv",
        "corpusSha256": sha((ROOT / "app/src/main/assets/bibles/kjv.tsv").read_bytes()), "passages": len(blocks), "files": entries,
    }
    (ROOT / "app/src/main/assets/semantic/english-pack.json").write_text(json.dumps(manifest, indent=2) + "\n", encoding="utf-8")
    samples = [PREFIX + "Don't worry about tomorrow", "Café naïve RÉSUMÉ — it's 3:16!", "[CLS] shepherd [SEP]", "unbelievableness\tof\nthings", "中文 mixed text"]
    fixtures = [{"text": t, "ids": encoder.tokenizer.encode(t).ids} for t in samples]
    (ROOT / "app/src/test/resources/english-tokenizer-fixtures.json").write_text(json.dumps(fixtures, ensure_ascii=False) + "\n", encoding="utf-8")
    print(f"{NAME}: {len(blocks)} passages, {len(pack)} bytes, sha256 {manifest['sha256']}")


if __name__ == "__main__":
    main()
