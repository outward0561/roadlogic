#!/usr/bin/env python3
"""Create a compact offline UK road-speed and traffic-calming pack from Geofabrik OSM PBF."""

import argparse
from collections import OrderedDict, defaultdict
from contextlib import closing
import gzip
import hashlib
import json
import math
from pathlib import Path
import shutil
import sqlite3
import tempfile

import osmium


SCALE = 10_000_000
TILE = 2_500_000  # 0.25 degrees, shared with the Android junction pack.
SCHEMA_VERSION = 1
MAX_TILE_BYTES = 32 * 1024 * 1024
VEHICLE_HIGHWAYS = {
    "motorway", "motorway_link", "trunk", "trunk_link", "primary", "primary_link",
    "secondary", "secondary_link", "tertiary", "tertiary_link", "unclassified",
    "residential", "living_street", "service", "road", "track",
}
CALMING = {"bump", "hump", "cushion", "table", "rumble_strip"}
SPEED_KEYS = {
    "maxspeed", "maxspeed:forward", "maxspeed:backward",
    "maxspeed:conditional", "maxspeed:forward:conditional", "maxspeed:backward:conditional",
}
ROAD_TAGS = {
    "highway", "maxspeed", "maxspeed:forward", "maxspeed:backward",
    "maxspeed:conditional", "maxspeed:forward:conditional", "maxspeed:backward:conditional",
    "access", "vehicle", "motor_vehicle", "motorcar", "oneway", "name", "ref",
}


def json_text(value):
    return json.dumps(value, separators=(",", ":"), sort_keys=True, ensure_ascii=False)


def tile(value_e7):
    return math.floor(value_e7 / TILE)


def tile_range(a, b):
    lo, hi = sorted((a, b))
    return range(tile(lo), tile(hi) + 1)


class LocationIndex(osmium.SimpleHandler):
    def __init__(self):
        super().__init__()
        self.locations = osmium.index.create_map("sparse_mem_array")
        self.calming = {}

    def node(self, node):
        if not node.location.valid():
            return
        self.locations.set(node.id, node.location)
        value = node.tags.get("traffic_calming")
        if value in CALMING:
            self.calming[node.id] = (node.location.y, node.location.x, value)


class TileWriter:
    """A small LRU of tile databases keeps the number of open file descriptors bounded."""
    def __init__(self, folder):
        self.folder = folder
        self.connections = OrderedDict()
        self.names = set()

    def get(self, name):
        db = self.connections.pop(name, None)
        if db is None:
            path = self.folder / f"{name}.sqlite"
            db = sqlite3.connect(path)
            db.execute("PRAGMA journal_mode=OFF")
            db.execute("PRAGMA synchronous=OFF")
            db.execute("PRAGMA temp_store=MEMORY")
            db.execute(f"PRAGMA user_version={SCHEMA_VERSION}")
            db.executescript("""
                CREATE TABLE IF NOT EXISTS way(id INTEGER PRIMARY KEY, tags TEXT NOT NULL);
                CREATE TABLE IF NOT EXISTS segment(way_id INTEGER NOT NULL, seq INTEGER NOT NULL,
                    a_lat INTEGER NOT NULL, a_lon INTEGER NOT NULL, b_lat INTEGER NOT NULL, b_lon INTEGER NOT NULL,
                    PRIMARY KEY(way_id, seq)) WITHOUT ROWID;
                CREATE TABLE IF NOT EXISTS feature(id INTEGER PRIMARY KEY, lat INTEGER NOT NULL,
                    lon INTEGER NOT NULL, kind TEXT NOT NULL);
                CREATE TABLE IF NOT EXISTS feature_way(osm_id INTEGER NOT NULL, way_id INTEGER NOT NULL,
                    PRIMARY KEY(osm_id, way_id)) WITHOUT ROWID;
            """)
            self.names.add(name)
        self.connections[name] = db
        if len(self.connections) > 48:
            _, old = self.connections.popitem(last=False)
            old.commit()
            old.close()
        return db

    def put_road(self, way_id, tags, points):
        encoded = json_text(tags)
        for index, (first, second) in enumerate(zip(points, points[1:])):
            a_lat, a_lon = first
            b_lat, b_lon = second
            for lat_tile in tile_range(a_lat, b_lat):
                for lon_tile in tile_range(a_lon, b_lon):
                    name = f"{lat_tile}_{lon_tile}"
                    db = self.get(name)
                    db.execute("INSERT OR IGNORE INTO way VALUES (?,?)", (way_id, encoded))
                    db.execute("INSERT OR IGNORE INTO segment VALUES (?,?,?,?,?,?)",
                               (way_id, index, a_lat, a_lon, b_lat, b_lon))

    def put_feature(self, osm_id, lat, lon, kind, way_id):
        name = f"{tile(lat)}_{tile(lon)}"
        db = self.get(name)
        db.execute("INSERT OR IGNORE INTO feature VALUES (?,?,?,?)", (osm_id, lat, lon, kind))
        db.execute("INSERT OR IGNORE INTO feature_way VALUES (?,?)", (osm_id, way_id))

    def finish(self):
        for db in self.connections.values():
            db.commit()
            db.close()
        self.connections.clear()


def build(pbf, coverage_path, source, output, snapshot_override=None):
    coverage = json.loads(coverage_path.read_text(encoding="utf-8"))
    if coverage.get("type") not in ("Polygon", "MultiPolygon"):
        raise ValueError("Coverage must be a GeoJSON polygon or multipolygon")
    reader = osmium.io.Reader(str(pbf))
    try:
        snapshot = reader.header().get("osmosis_replication_timestamp")
    finally:
        reader.close()
    snapshot = snapshot or snapshot_override
    if not snapshot:
        raise ValueError("OSM input has no replication timestamp")

    locations = LocationIndex()
    print("Indexing OSM coordinates and traffic-calming nodes", flush=True)
    locations.apply_file(str(pbf))
    print(f"Indexed coordinates; found {len(locations.calming):,} tagged calming nodes", flush=True)

    output.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(dir=output.parent, prefix="road-import-") as staging:
        folder = Path(staging) / "assets"
        folder.mkdir()
        writer = TileWriter(folder)
        class CollectVehicleRoads(osmium.SimpleHandler):
            def way(self, way):
                highway = way.tags.get("highway")
                if highway not in VEHICLE_HIGHWAYS or len(way.nodes) < 2:
                    return
                refs = [node.ref for node in way.nodes]
                linked_calming = [ref for ref in refs if ref in locations.calming]
                raw_tags = {tag.k: tag.v for tag in way.tags if tag.k in ROAD_TAGS or tag.k == "traffic_calming"}
                has_speed = any(key in raw_tags for key in SPEED_KEYS)
                way_calming = raw_tags.get("traffic_calming") in CALMING
                if not has_speed and not linked_calming and not way_calming:
                    return

                points = []
                for ref in refs:
                    try:
                        location = locations.locations.get(ref)
                        if not location.valid():
                            return
                        points.append((location.y, location.x))
                    except KeyError:
                        return
                if has_speed or linked_calming or way_calming:
                    writer.put_road(way.id, raw_tags, points)
                for ref in linked_calming:
                    lat, lon, kind = locations.calming[ref]
                    writer.put_feature(ref, lat, lon, kind, way.id)
                if way_calming:
                    # Negative IDs distinguish OSM way features from positive OSM node IDs.
                    lat = round(sum(point[0] for point in points) / len(points))
                    lon = round(sum(point[1] for point in points) / len(points))
                    writer.put_feature(-way.id, lat, lon, raw_tags["traffic_calming"], way.id)

        print("Extracting speed-tagged vehicle road segments", flush=True)
        CollectVehicleRoads().apply_file(str(pbf))
        writer.finish()
        tile_files = sorted(folder.glob("*.sqlite"))
        if not tile_files:
            raise ValueError("No vehicle speed or traffic-calming data was found")
        print(f"Compressing {len(tile_files):,} geographic tiles", flush=True)
        tiles = {}
        for path in tile_files:
            size = path.stat().st_size
            if size > MAX_TILE_BYTES:
                raise ValueError(f"Tile {path.stem} exceeded {MAX_TILE_BYTES} bytes uncompressed")
            with path.open("rb") as stream:
                digest = hashlib.file_digest(stream, "sha256").hexdigest()
                stream.seek(0)
                with path.with_suffix(".sqlite.gzip").open("wb") as output_stream:
                    with gzip.GzipFile(fileobj=output_stream, filename="", mode="wb", mtime=0, compresslevel=6) as archive:
                        shutil.copyfileobj(stream, archive)
            tiles[path.stem] = {"bytes": size, "sha256": digest}
            path.unlink()

        with pbf.open("rb") as stream:
            source_sha = hashlib.file_digest(stream, "sha256").hexdigest()
        manifest = {
            "schemaVersion": SCHEMA_VERSION,
            "snapshot": snapshot,
            "source": source,
            "sourceSha256": source_sha,
            "licence": "ODbL-1.0",
            "coverage": coverage,
            "tiles": tiles,
            "tileCount": len(tiles),
        }
        (folder / "manifest.json").write_text(json_text(manifest) + "\n", encoding="utf-8")
        (folder / "NOTICE.txt").write_text(
            "© OpenStreetMap contributors\n"
            "Open Database Licence 1.0: https://opendatacommons.org/licenses/odbl/1-0/\n"
            "Attribution: https://www.openstreetmap.org/copyright\n"
            f"Source: {source}\nOSM snapshot: {snapshot}\n"
            "This directory contains a derived, machine-readable road-speed and traffic-calming dataset.\n",
            encoding="utf-8",
        )
        if output.exists():
            raise FileExistsError(f"Choose a new output directory to verify before replacing {output}")
        folder.rename(output)
    print(f"Packed {len(tiles):,} tiles from OSM snapshot {snapshot}", flush=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("pbf", type=Path)
    parser.add_argument("coverage", type=Path, help="Geofabrik UK coverage GeoJSON")
    parser.add_argument("output", type=Path)
    parser.add_argument("--source", required=True, help="Source URL recorded in the manifest")
    parser.add_argument("--snapshot", help="Override snapshot for deterministic importer fixtures")
    args = parser.parse_args()
    build(args.pbf, args.coverage, args.source, args.output, args.snapshot)


if __name__ == "__main__":
    main()
