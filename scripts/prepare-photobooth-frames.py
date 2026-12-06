#!/usr/bin/env python3
"""Prepare the 15 original transparent frames, pinned to the supplied archive.
No account, credentials, guessing media URLs, or locked frames. No runtime network.
Extract the supplied asset ZIP at the repo root for offline builds.
"""
import concurrent.futures
import hashlib
import json
import pathlib
import re
import urllib.request

root = pathlib.Path(__file__).resolve().parents[1]
assets = root / "app/src/main/assets/photobooth"
frames = assets / "frames"
rows = json.loads((assets / "catalog.json").read_text(encoding="utf-8"))
assert len(rows) == 15 and len({r["id"] for r in rows}) == 15
frames.mkdir(parents=True, exist_ok=True)

def install(row):
    assert re.fullmatch(r"f_[a-f0-9]{23}", row["id"])
    assert re.fullmatch(r"https://locket\.elingo\.app/locket/frame-media/[a-f0-9]{32}\.webp", row["url"])
    dest = frames / (row["id"] + ".webp")
    def verify(data):
        return len(data) == row["bytes"] and hashlib.sha256(data).hexdigest() == row["sha256"] and data[:4] == b"RIFF" and data[8:12] == b"WEBP"
    if dest.is_file() and verify(dest.read_bytes()):
        return row["bytes"]
    with urllib.request.urlopen(row["url"], timeout=30) as response:
        data = response.read(row["bytes"] + 1)
    if not verify(data):
        raise RuntimeError("Original asset unavailable or changed: " + row["id"])
    tmp = dest.with_suffix(".tmp")
    tmp.write_bytes(data)
    tmp.replace(dest)
    return len(data)

with concurrent.futures.ThreadPoolExecutor(max_workers=4) as pool:
    total = sum(pool.map(install, rows))
print(f"Verified {len(rows)} original frames ({total:,} bytes).")
