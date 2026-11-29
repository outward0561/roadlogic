#!/usr/bin/env python3
"""Verify every compressed SQLite tile in the bundled UK road attributes pack."""

import argparse
import gzip
import hashlib
import json
from pathlib import Path
import re
import sqlite3
import tempfile


SCHEMA_VERSION = 1
TILE_NAME = re.compile(r"-?\d{1,3}_-?\d{1,3}")
SHA256 = re.compile(r"[0-9a-f]{64}")
MAX_TILE_BYTES = 32 * 1024 * 1024


def verify(pack: Path):
    manifest = json.loads((pack / "manifest.json").read_text(encoding="utf-8"))
    if manifest.get("schemaVersion") != SCHEMA_VERSION or manifest.get("licence") != "ODbL-1.0":
        raise ValueError("Unsupported road pack schema or missing ODbL licence metadata")
    if not SHA256.fullmatch(manifest.get("sourceSha256", "")):
        raise ValueError("Missing source PBF SHA-256")
    tiles = manifest.get("tiles")
    if not tiles:
        raise ValueError("Road pack has no tiles")
    expected = {"manifest.json", "NOTICE.txt"}
    segments_total = features_total = 0
    with tempfile.TemporaryDirectory(prefix="road-pack-verify-") as temporary:
        staging = Path(temporary)
        for name, info in sorted(tiles.items()):
            if not TILE_NAME.fullmatch(name):
                raise ValueError(f"Invalid tile name: {name}")
            if info.get("bytes", 0) not in range(1, MAX_TILE_BYTES + 1) or not SHA256.fullmatch(info.get("sha256", "")):
                raise ValueError(f"Invalid tile metadata: {name}")
            packed = pack / f"{name}.sqlite.gzip"
            expected.add(packed.name)
            digest = hashlib.sha256()
            unpacked = staging / f"{name}.sqlite"
            size = 0
            with gzip.open(packed, "rb") as source, unpacked.open("wb") as target:
                while block := source.read(1024 * 1024):
                    target.write(block)
                    digest.update(block)
                    size += len(block)
            if size != info["bytes"] or digest.hexdigest() != info["sha256"]:
                raise ValueError(f"Size or SHA-256 mismatch: {name}")
            with sqlite3.connect(f"file:{unpacked}?mode=ro", uri=True) as db:
                if db.execute("PRAGMA user_version").fetchone()[0] != SCHEMA_VERSION:
                    raise ValueError(f"Schema version mismatch: {name}")
                if db.execute("PRAGMA integrity_check").fetchone()[0] != "ok":
                    raise ValueError(f"SQLite integrity check failed: {name}")
                segments_total += db.execute("SELECT COUNT(*) FROM segment").fetchone()[0]
                features_total += db.execute("SELECT COUNT(*) FROM feature").fetchone()[0]
            unpacked.unlink()
    actual = {path.name for path in pack.iterdir() if path.is_file()}
    if actual != expected:
        raise ValueError(f"Tile files do not match the manifest: {sorted(actual ^ expected)[:5]}")
    if segments_total <= 0:
        raise ValueError("Road pack contains no routable road segments")
    print(
        f"Verified OSM {manifest['snapshot']}: {len(tiles)} tiles, "
        f"{segments_total:,} road segments, {features_total:,} calming features"
    )


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("pack", type=Path)
    verify(parser.parse_args().pack)


if __name__ == "__main__":
    main()
