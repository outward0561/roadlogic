#!/usr/bin/env python3
"""Build the offline junction pack from an OSM PBF and its Geofabrik coverage GeoJSON."""

import argparse
from collections import defaultdict
from contextlib import closing
from dataclasses import dataclass
import gzip
import hashlib
import json
from pathlib import Path
import shutil
import sqlite3
import tempfile

import osmium


TILE_E7 = 2_500_000
MAX_TILE_BYTES = 32 * 1024 * 1024
SCHEMA_VERSION = 1
MAJOR_ROADS = {"trunk", "primary", "secondary", "tertiary"}
VEHICLE_ROADS = MAJOR_ROADS | {
    "motorway", "unclassified", "residential", "motorway_link", "trunk_link", "primary_link",
    "secondary_link", "tertiary_link", "service", "living_street", "road", "track",
}
NON_VEHICLE_ROADS = {"footway", "pedestrian", "cycleway", "steps", "path", "bridleway"}
WAY_TAGS = {
    "highway", "junction", "oneway", "lanes", "lanes:both_ways", "motorcar", "motor_vehicle",
    "vehicle", "access", "central_reservation", "dual_carriageway", "ref",
}
NODE_TAGS = {
    "highway", "crossing", "traffic_signals", "traffic_signals:vehicle", "traffic_signals:direction",
    "vehicle:central_reservation", "central_reservation", "median", "traffic_calming", "motor_vehicle",
}
SPECIAL_NODES = (("highway", "traffic_signals"), ("crossing", "traffic_signals"), ("highway", "mini_roundabout"))


def json_text(value):
    return json.dumps(value, separators=(",", ":"), sort_keys=True, ensure_ascii=False)


def tags_json(tags, keys):
    return json_text({tag.k: tag.v for tag in tags if tag.k in keys})


def highway_filter(classes):
    return osmium.filter.TagFilter(*(("highway", name) for name in sorted(classes)))


@dataclass(slots=True)
class Road:
    id: int
    refs: tuple[int, ...]
    tags: str


class NodeCoordinates:
    def __init__(self):
        self.locations = osmium.index.create_map("sparse_mem_array")
        self.tags = {}
        self.last_id = 0

    def add(self, node):
        if node.id <= self.last_id:
            raise ValueError("Use an OSM snapshot with nodes in ascending ID order")
        self.last_id = node.id
        self.locations.set(node.id, node.location)
        tags = tags_json(node.tags, NODE_TAGS)
        if tags != "{}":
            self.tags[node.id] = tags

    def __getitem__(self, node_id):
        location = self.locations.get(node_id)
        return location.y, location.x, self.tags.get(node_id, "{}")

    def __contains__(self, node_id):
        try:
            return self.locations.get(node_id).valid()
        except KeyError:
            return False


def collect_topology(pbf):
    main_road_arms = {}

    class CountMainRoadArms(osmium.SimpleHandler):
        def way(self, way):
            last = len(way.nodes) - 1
            for index, node in enumerate(way.nodes):
                ref = node.ref
                main_road_arms[ref] = min(3, main_road_arms.get(ref, 0) + (index > 0) + (index < last))

    class CountSideRoadArms(osmium.SimpleHandler):
        def way(self, way):
            last = len(way.nodes) - 1
            for index, node in enumerate(way.nodes):
                ref = node.ref
                arms = main_road_arms.get(ref, 0)
                if 0 < arms < 3:
                    main_road_arms[ref] = min(3, arms + (index > 0) + (index < last))

    print("Finding main road junctions", flush=True)
    CountMainRoadArms().apply_file(str(pbf), filters=[highway_filter(MAJOR_ROADS)])
    CountSideRoadArms().apply_file(str(pbf), filters=[highway_filter(VEHICLE_ROADS - MAJOR_ROADS)])
    busy = {node for node, arms in main_road_arms.items() if arms >= 3}
    main_road_arms.clear()
    special = set()

    class CollectSpecialNodes(osmium.SimpleHandler):
        def node(self, node):
            special.add(node.id)

    print(f"Found {len(busy):,} main road junction nodes. Finding signals and mini roundabouts", flush=True)
    CollectSpecialNodes().apply_file(str(pbf), filters=[osmium.filter.TagFilter(*SPECIAL_NODES)])
    road_anchors = busy | special
    required = set(special)
    roads = []
    links = defaultdict(list)
    road_geometry = set()
    signal_anchors = set(special)

    class CollectRoads(osmium.SimpleHandler):
        def way(self, way):
            road_class = way.tags.get("highway")
            refs = tuple(node.ref for node in way.nodes)
            if len(refs) < 2:
                return
            if road_class in NON_VEHICLE_ROADS:
                anchors = special.intersection(refs)
            elif way.tags.get("junction") in ("roundabout", "circular"):
                anchors = set(refs)
                signal_anchors.update(anchors)
            else:
                anchors = road_anchors.intersection(refs)
            if not anchors:
                return
            ref_index = len(roads)
            roads.append(Road(way.id, refs, tags_json(way.tags, WAY_TAGS)))
            for anchor in anchors:
                links[anchor].append(ref_index)
            if road_class in VEHICLE_ROADS:
                required.update(refs)
                road_geometry.add(ref_index)

    print(f"Found {len(special):,} tagged nodes. Finding connected ways", flush=True)
    CollectRoads().apply_file(str(pbf), filters=[highway_filter(VEHICLE_ROADS | NON_VEHICLE_ROADS)])
    nodes = NodeCoordinates()

    class CollectCoordinates(osmium.SimpleHandler):
        def node(self, node):
            if node.location.valid():
                nodes.add(node)

    print(f"Retained {len(roads):,} ways. Reading {len(required):,} referenced coordinates", flush=True)
    CollectCoordinates().apply_file(str(pbf), filters=[osmium.filter.IdFilter(required)])
    # Non-vehicle ways classify signals by their node references alone.
    incomplete_roads = {index for index in road_geometry if any(ref not in nodes for ref in roads[index].refs)}
    missing_anchors = {node for node in (links.keys() | special) if node not in nodes}
    if missing_anchors:
        raise ValueError(f"The input is missing {len(missing_anchors)} selected junction nodes")
    return nodes, roads, links, signal_anchors, incomplete_roads


def write_tile(path, anchors, nodes, roads, links, signal_anchors, incomplete_roads):
    road_indices = sorted({index for anchor in anchors for index in links.get(anchor, ())})
    node_ids = set(anchors)
    for index in road_indices:
        node_ids.update(ref for ref in roads[index].refs if ref in nodes)
    with closing(sqlite3.connect(path)) as db, db:
        db.executescript(f"""
            PRAGMA journal_mode=OFF;
            PRAGMA user_version={SCHEMA_VERSION};
            CREATE TABLE anchor(id INTEGER PRIMARY KEY, lat INTEGER NOT NULL, lon INTEGER NOT NULL, signal INTEGER NOT NULL, complete INTEGER NOT NULL);
            CREATE INDEX anchor_area ON anchor(lat, lon);
            CREATE TABLE link(anchor_id INTEGER NOT NULL, way_id INTEGER NOT NULL, PRIMARY KEY(anchor_id, way_id)) WITHOUT ROWID;
            CREATE TABLE node(id INTEGER PRIMARY KEY, lat INTEGER NOT NULL, lon INTEGER NOT NULL, tags TEXT NOT NULL);
            CREATE TABLE way(id INTEGER PRIMARY KEY, refs TEXT NOT NULL, tags TEXT NOT NULL);
        """)
        db.executemany("INSERT INTO anchor VALUES (?,?,?,?,?)", (
            (node, *nodes[node][:2], int(node in signal_anchors),
             int(incomplete_roads.isdisjoint(links.get(node, ())))) for node in anchors
        ))
        db.executemany("INSERT INTO link VALUES (?,?)", (
            (node, roads[index].id) for node in anchors for index in links.get(node, ())
        ))
        db.executemany("INSERT INTO node VALUES (?,?,?,?)", ((node, *nodes[node]) for node in sorted(node_ids)))
        db.executemany("INSERT INTO way VALUES (?,?,?)", (
            (roads[index].id, ",".join(map(str, roads[index].refs)), roads[index].tags) for index in road_indices
        ))
    size = path.stat().st_size
    if size > MAX_TILE_BYTES:
        raise ValueError(f"Junction tile {path.stem} exceeded its {MAX_TILE_BYTES} byte limit")
    with path.open("rb") as stream:
        sha = hashlib.file_digest(stream, "sha256").hexdigest()
        stream.seek(0)
        # Android's asset packager expands files ending in .gz. Keep the gzip bytes intact.
        with path.with_suffix(".sqlite.gzip").open("wb") as output:
            with gzip.GzipFile(fileobj=output, filename="", mode="wb", mtime=0, compresslevel=6) as archive:
                shutil.copyfileobj(stream, archive)
    path.unlink()
    return {"bytes": size, "sha256": sha}


def build(pbf, coverage_path, source, output):
    coverage = json.loads(coverage_path.read_text(encoding="utf-8"))
    if coverage.get("type") not in ("Polygon", "MultiPolygon") or not coverage.get("coordinates"):
        raise ValueError("Coverage must be a GeoJSON polygon or multipolygon")
    reader = osmium.io.Reader(str(pbf))
    try:
        snapshot = reader.header().get("osmosis_replication_timestamp")
    finally:
        reader.close()
    if not snapshot:
        raise ValueError("OSM input has no replication timestamp")
    nodes, roads, links, signal_anchors, incomplete_roads = collect_topology(pbf)
    anchors_by_tile = defaultdict(list)
    for anchor in sorted(links.keys() | signal_anchors):
        lat, lon, _ = nodes[anchor]
        anchors_by_tile[(lat // TILE_E7, lon // TILE_E7)].append(anchor)
    if not anchors_by_tile:
        raise ValueError("No junction data was found")
    print(f"Writing {len(anchors_by_tile):,} tiles for {snapshot}", flush=True)
    with pbf.open("rb") as stream:
        source_hash = hashlib.file_digest(stream, "sha256").hexdigest()
    output.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(dir=output.parent, prefix="junction-import-") as staging:
        folder = Path(staging) / "assets"
        folder.mkdir()
        tiles = {}
        for (lat, lon), anchors in sorted(anchors_by_tile.items()):
            name = f"{lat}_{lon}"
            tiles[name] = write_tile(folder / f"{name}.sqlite", anchors, nodes, roads, links, signal_anchors, incomplete_roads)
        manifest = {
            "schemaVersion": SCHEMA_VERSION,
            "snapshot": snapshot,
            "source": source,
            "sourceSha256": source_hash,
            "licence": "ODbL-1.0",
            "coverage": coverage,
            "tiles": tiles,
            "junctionNodes": sum(map(len, anchors_by_tile.values())),
            "incompleteWays": len(incomplete_roads),
        }
        (folder / "manifest.json").write_text(json_text(manifest) + "\n", encoding="utf-8")
        (folder / "NOTICE.txt").write_text(
            f"© OpenStreetMap contributors\n"
            f"Open Database Licence 1.0: https://opendatacommons.org/licenses/odbl/1-0/\n"
            f"Attribution: https://www.openstreetmap.org/copyright\n"
            f"Source: {source}\nOSM snapshot: {snapshot}\n"
            f"The SQLite files in this directory contain the machine-readable junction dataset.\n",
            encoding="utf-8",
        )
        if output.exists():
            raise FileExistsError(f"Choose a new output directory to check the pack before replacing {output}")
        folder.rename(output)
    print(f"Packed {manifest['junctionNodes']:,} junction nodes. {len(incomplete_roads):,} ways have missing coordinates.",
          flush=True)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--pbf", type=Path, required=True)
    parser.add_argument("--coverage", type=Path, required=True)
    parser.add_argument("--source", required=True, help="Permanent URL for the dated Geofabrik PBF")
    parser.add_argument("--output", type=Path, required=True, help="New directory for the Android assets")
    args = parser.parse_args()
    build(args.pbf, args.coverage, args.source, args.output)
