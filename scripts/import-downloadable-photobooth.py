#!/usr/bin/env python3
"""Import a validated exact-frame pack without bundling full frames in the APK."""
import argparse
import hashlib
import json
import pathlib
import re
import zipfile

parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument("pack", type=pathlib.Path)
args = parser.parse_args()
root = pathlib.Path(__file__).resolve().parents[1]
remote = root / "assets" / "photobooth"
catalog = remote / "catalog.json"

def check_webp(data):
    if len(data) < 12 or data[:4] != b"RIFF" or data[8:12] != b"WEBP":
        raise ValueError("Invalid WebP")

with zipfile.ZipFile(args.pack) as pack:
    names = [n for n in pack.namelist() if n == "catalog.json" or n.endswith("/catalog.json")]
    if len(names) != 1:
        raise ValueError("Expected exactly one catalog.json")
    prefix = names[0][:-len("catalog.json")]
    rows = json.loads(pack.read(names[0]))
    if not isinstance(rows, list) or not rows:
        raise ValueError("Empty catalog")
    prepared = []
    ids = set()
    for row in rows:
        id = row["id"]
        if not re.fullmatch(r"f_[a-f0-9]{24}", id) or id in ids:
            raise ValueError(f"Invalid or duplicate id: {id}")
        ids.add(id)
        cells = row["cells"]
        if not 2 <= len(cells) <= 4:
            raise ValueError(f"Unsupported layout: {id}")
        for c in cells:
            x, y, w, h = (float(c[k]) for k in ("x", "y", "w", "h"))
            if not (x >= 0 and y >= 0 and w > 0 and h > 0 and x+w <= 1.001 and y+h <= 1.001):
                raise ValueError(f"Invalid cell: {id}")
        frame = pack.read(prefix + "frames/" + id + ".webp")
        preview = pack.read(prefix + "previews/" + id + ".webp")
        check_webp(frame)
        check_webp(preview)
        if not (0 < len(frame) <= 5_000_000 and len(frame) == row["bytes"]
                and hashlib.sha256(frame).hexdigest() == row["sha256"]):
            raise ValueError(f"Invalid frame: {id}")
        if len(preview) > 100_000:
            raise ValueError(f"Preview exceeds 100 KB: {id}")
        prepared.append((dict(row, remote=True), frame, preview))

existing = json.loads(catalog.read_text(encoding="utf-8")) if catalog.exists() else []
# Published IDs and files are immutable. Validate the whole pack before writing.
by_id = {r["id"]: r for r in existing}
for row, frame, preview in prepared:
    id = row["id"]
    if id in by_id:
        raise ValueError(f"Published id already exists: {id}; generate a new id")
    if (remote / "frames" / (id + ".webp")).exists() or (remote / "previews" / (id + ".webp")).exists():
        raise ValueError(f"Frame or preview already exists: {id}")
(remote / "frames").mkdir(parents=True, exist_ok=True)
(remote / "previews").mkdir(parents=True, exist_ok=True)
for row, frame, preview in prepared:
    id = row["id"]
    (remote / "frames" / (id + ".webp")).write_bytes(frame)
    (remote / "previews" / (id + ".webp")).write_bytes(preview)
    by_id[id] = row
catalog.write_text(json.dumps(list(by_id.values()), ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
print(f"Imported {len(prepared)} frames and previews outside APK.")
print("Review git diff and commit assets/photobooth/; no APK rebuild needed.")
