#!/usr/bin/env python3
"""Validate the original local Photobooth assets; never download frames."""
import hashlib
import json
import pathlib
import re
import sys

root = pathlib.Path(__file__).resolve().parents[1]
assets = root / "app/src/main/assets/photobooth"
frames = assets / "frames"
rows = json.loads((assets / "catalog.json").read_text(encoding="utf-8"))
assert len(rows) == 15 and len({r["id"] for r in rows}) == 15
errors = []
total = 0
for row in rows:
    assert re.fullmatch(r"f_[a-f0-9]{24}", row["id"])
    dest = frames / (row["id"] + ".webp")
    if not dest.is_file():
        errors.append(f"Missing: {dest.relative_to(root)}")
        continue
    data = dest.read_bytes()
    if (len(data) != row["bytes"] or hashlib.sha256(data).hexdigest() != row["sha256"]
        or data[:4] != b"RIFF" or data[8:12] != b"WEBP"):
        errors.append(f"Invalid asset: {dest.relative_to(root)}")
        continue
    total += len(data)
if errors:
    print("\n".join(errors), file=sys.stderr)
    sys.exit("Extract photobooth-15-original-assets.zip at the repository root and commit the WebP files before building.")
print(f"Verified {len(rows)} original frames ({total:,} bytes), entirely offline.")
