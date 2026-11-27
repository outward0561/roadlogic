#!/usr/bin/env python3
"""Build the offline RoadLogic zone-boundary asset from listed official and OSM sources.

Requires Python 3.10+ and pyproj (see requirements-zones.txt). The generated data keeps
per-feature provenance and licence labels in the bundled GeoJSON.
"""

from __future__ import annotations

import argparse
import json
import math
import sys
import time
import urllib.parse
import urllib.request
from datetime import date
from pathlib import Path

try:
    from pyproj import Transformer
except ImportError as error:
    raise SystemExit("Install the one-time import dependency: python -m pip install -r tools/requirements-zones.txt") from error


USER_AGENT = "RoadLogic zone-boundary importer/1.0 (https://github.com/outward0561/roadlogic)"
OSM_ENDPOINT = "https://ovp.dresel.systems/api/interpreter"
ASSET_DIR = Path("app/src/main/assets")
RETRIEVED = date.today().isoformat()
OSGB_TO_WGS84 = Transformer.from_crs("EPSG:27700", "EPSG:4326", always_xy=True)

OFFICIAL_SOURCES = [
    {
        "id": "london-congestion-charge",
        "name": "London Congestion Charge Zone",
        "kind": "CONGESTION_CHARGE",
        "url": "https://services1.arcgis.com/YswvgzOodUvqkoCN/arcgis/rest/services/Congestion_Charge_Zone/FeatureServer/8/query?where=1%3D1&outFields=*&outSR=4326&f=geojson",
        "source": "Transport for London Congestion Charge Zone boundary",
        "licence": "Open Government Licence v3.0",
    },
    {
        "id": "london-ulez",
        "name": "London Ultra Low Emission Zone",
        "kind": "ULEZ",
        "url": "https://data.london.gov.uk/download/vd455/0cab9a8b-ca8a-47b0-aaf8-0e77a9041a19/LondonWideUltraLowEmissionZone.geojson",
        "source": "Greater London Authority London-wide ULEZ 2023 boundary",
        "licence": "Open Government Licence v2.0",
    },
    {
        "id": "london-lez",
        "name": "London Low Emission Zone",
        "kind": "LEZ",
        "url": "https://gis.london.gov.uk/arcgis/rest/services/apps/Air_Quality_map_service_01/MapServer/6/query?where=1%3D1&outFields=*&outSR=4326&f=geojson",
        "source": "Greater London Authority Low Emission Zone boundary",
        "licence": "Open Government Licence v2.0",
    },
    {
        "id": "bradford-caz",
        "name": "Bradford Clean Air Zone",
        "kind": "CLEAN_AIR",
        "url": "https://spatialdata-cbmdc.hub.arcgis.com/api/download/v1/items/9955cfe9c4104194bbb227821751aabf/geojson?layers=0",
        "source": "City of Bradford Metropolitan District Council Clean Air Zone Boundary",
        "licence": "Open Government Licence v3.0",
    },
    {
        "id": "sheffield-caz",
        "name": "Sheffield Clean Air Zone",
        "kind": "CLEAN_AIR",
        "url": "https://sheffieldcitycouncil.cloud.esriuk.com/server/rest/services/AGOL/OpenData/MapServer/28/query?outFields=*&where=1%3D1&f=geojson",
        "source": "Sheffield City Council Clean Air Zone boundary",
        "licence": "Open Government Licence v3.0",
    },
]

# OSM relations/ways are used where a redistributable council polygon was not located.
# Each Overpass request is limited to one city-sized box and the required boundary tags.
OSM_AREAS = [
    ("bath-caz", "Bath Clean Air Zone", "CLEAN_AIR", (51.32, -2.47, 51.43, -2.27), ("bath",)),
    ("birmingham-caz", "Birmingham Clean Air Zone", "CLEAN_AIR", (52.40, -2.02, 52.54, -1.78), ("birmingham",)),
    ("bristol-caz", "Bristol Clean Air Zone", "CLEAN_AIR", (51.34, -2.78, 51.56, -2.47), ("bristol",)),
    ("tyneside-caz", "Newcastle and Gateshead Clean Air Zone", "CLEAN_AIR", (54.89, -1.80, 55.08, -1.48), ("newcastle", "gateshead", "tyneside")),
    ("glasgow-lez", "Glasgow Low Emission Zone", "LEZ", (55.79, -4.39, 55.91, -4.15), ("glasgow",)),
    ("edinburgh-lez", "Edinburgh Low Emission Zone", "LEZ", (55.85, -3.34, 56.02, -3.08), ("edinburgh",)),
    ("dundee-lez", "Dundee Low Emission Zone", "LEZ", (56.42, -3.08, 56.55, -2.86), ("dundee",)),
    ("aberdeen-lez", "Aberdeen Low Emission Zone", "LEZ", (57.07, -2.23, 57.23, -2.02), ("aberdeen",)),
    ("oxford-zez", "Oxford Zero Emission Zone", "ZEZ", (51.71, -1.31, 51.79, -1.22), ("oxford",)),
]


def fetch(url: str, maximum: int = 16_000_000) -> bytes:
    request = urllib.request.Request(url, headers={"User-Agent": USER_AGENT})
    with urllib.request.urlopen(request, timeout=35) as response:
        payload = response.read(maximum + 1)
    if len(payload) > maximum:
        raise ValueError(f"Source exceeded its {maximum}-byte bound: {url}")
    return payload


def fetch_json(url: str) -> dict:
    return json.loads(fetch(url).decode("utf-8"))


def parse_geojson_source(source: dict) -> list[list[list[list[float]]]]:
    payload = fetch_json(source["url"])
    features = payload.get("features") or []
    crs = payload.get("crs", {}).get("properties", {}).get("name", "")
    projected = "27700" in crs or any(
        abs(coordinate[0]) > 180 or abs(coordinate[1]) > 90
        for feature in features[:1]
        for coordinate in _first_coordinates(feature.get("geometry"))
    )
    polygons: list[list[list[list[float]]]] = []
    for feature in features:
        geometry = feature.get("geometry") or {}
        if geometry.get("type") == "Polygon":
            parts = [geometry.get("coordinates", [])]
        elif geometry.get("type") == "MultiPolygon":
            parts = geometry.get("coordinates", [])
        else:
            continue
        for polygon in parts:
            converted = []
            for ring in polygon:
                points = [convert_point(pair, projected) for pair in ring]
                simplified = simplify_ring(points, 4.0)
                if len(simplified) >= 4:
                    converted.append(simplified)
            if converted:
                polygons.append(converted)
    if not polygons:
        raise ValueError(f"No polygon geometry in {source['name']} source")
    return polygons


def _first_coordinates(geometry: dict | None) -> list[list[float]]:
    if not geometry:
        return []
    coordinates = geometry.get("coordinates", [])
    while coordinates and isinstance(coordinates[0], list) and coordinates and isinstance(coordinates[0][0], list):
        coordinates = coordinates[0]
    if coordinates and isinstance(coordinates[0], (int, float)):
        return [coordinates]
    return [item for item in coordinates if item and isinstance(item[0], (int, float))]


def convert_point(pair: list[float], projected: bool) -> list[float]:
    x, y = float(pair[0]), float(pair[1])
    if projected:
        x, y = OSGB_TO_WGS84.transform(x, y)
    if not (-180 <= x <= 180 and -90 <= y <= 90):
        raise ValueError(f"Coordinate conversion out of WGS84 bounds: {x}, {y}")
    return [x, y]


def simplify_ring(points: list[list[float]], tolerance_metres: float) -> list[list[float]]:
    if len(points) < 5:
        return points
    latitude = sum(point[1] for point in points) / len(points)
    longitude_scale = 111_195.0 * math.cos(math.radians(latitude))
    projected = [(point[0] * longitude_scale, point[1] * 111_195.0) for point in points[:-1]]
    simplified = _douglas_peucker(projected, tolerance_metres)
    result = [[x / longitude_scale, y / 111_195.0] for x, y in simplified]
    if result[0] != result[-1]:
        result.append(result[0])
    return result if len(result) >= 4 else points


def _douglas_peucker(points: list[tuple[float, float]], tolerance: float) -> list[tuple[float, float]]:
    if len(points) < 4:
        return points
    stack = [(0, len(points) - 1)]
    keep = {0, len(points) - 1}
    while stack:
        start, end = stack.pop()
        distance, index = max((_segment_distance(points[i], points[start], points[end]), i) for i in range(start + 1, end)) if end - start > 1 else (0.0, start)
        if distance > tolerance:
            keep.add(index)
            stack.extend(((start, index), (index, end)))
    return [points[index] for index in sorted(keep)]


def _segment_distance(point: tuple[float, float], start: tuple[float, float], end: tuple[float, float]) -> float:
    dx, dy = end[0] - start[0], end[1] - start[1]
    denominator = dx * dx + dy * dy
    fraction = 0 if denominator == 0 else max(0, min(1, ((point[0] - start[0]) * dx + (point[1] - start[1]) * dy) / denominator))
    return math.hypot(point[0] - (start[0] + fraction * dx), point[1] - (start[1] + fraction * dy))


def osm_zones() -> list[dict]:
    result = []
    seen: set[tuple[str, int]] = set()
    for identifier, label, kind, box, aliases in OSM_AREAS:
        south, west, north, east = box
        query = (
            f'[out:json][timeout:25];('
            f'relation["boundary"="low_emission_zone"]({south},{west},{north},{east});'
            f'way["boundary"="low_emission_zone"]({south},{west},{north},{east});'
            f'relation["boundary"="charging_zone"]({south},{west},{north},{east});'
            f'way["boundary"="charging_zone"]({south},{west},{north},{east});'
            f');out body geom;'
        )
        url = OSM_ENDPOINT + "?" + urllib.parse.urlencode({"data": query})
        response = fetch_json(url)
        matched = []
        for element in response.get("elements", []):
            key = (element.get("type", ""), element.get("id", -1))
            if key in seen:
                continue
            tags = element.get("tags") or {}
            name = (tags.get("name") or "").strip()
            lowered = name.lower()
            if not name or not any(alias in lowered for alias in aliases):
                continue
            polygons = osm_element_polygons(element)
            if not polygons:
                continue
            seen.add(key)
            matched.append((key, name, polygons))
        if matched:
            # If several named fragments are mapped for a scheme, retain each as a polygon under one zone.
            result.append({
                "id": identifier,
                "name": label,
                "kind": kind,
                "source": f"OpenStreetMap features: {', '.join(name for _, name, _ in matched)}",
                "licence": "Open Database License (ODbL) 1.0; © OpenStreetMap contributors",
                "polygons": [polygon for _, _, polygons in matched for polygon in polygons],
            })
        else:
            print(f"No matching OSM boundary returned for {label}; omitted from the offline set", file=sys.stderr)
        time.sleep(1.0)
    return result


def osm_element_polygons(element: dict) -> list[list[list[list[float]]]]:
    if element.get("type") == "way":
        geometry = element.get("geometry") or []
        ring = [[point["lon"], point["lat"]] for point in geometry]
        if len(ring) >= 4 and ring[0] == ring[-1]:
            simplified = simplify_ring(ring, 4.0)
            return [[simplified]]
        return []
    members = element.get("members") or []
    outer = []
    inner = []
    for member in members:
        if member.get("type") != "way":
            continue
        role = member.get("role") or "outer"
        geometry = member.get("geometry") or []
        coordinates = [[point["lon"], point["lat"]] for point in geometry]
        if len(coordinates) >= 2:
            (inner if role == "inner" else outer).append(coordinates)
    outer_rings = [ring for ring in stitch_rings(outer) if len(ring) >= 4]
    inner_rings = [ring for ring in stitch_rings(inner) if len(ring) >= 4]
    polygons = [[simplify_ring(ring, 4.0)] for ring in outer_rings]
    for hole in inner_rings:
        owner = next((polygon for polygon in polygons if point_in_ring(hole[0], polygon[0])), None)
        if owner is not None:
            owner.append(simplify_ring(hole, 4.0))
    return [polygon for polygon in polygons if len(polygon[0]) >= 4]


def stitch_rings(lines: list[list[list[float]]]) -> list[list[list[float]]]:
    pending = [line[:] for line in lines]
    rings = []
    while pending:
        ring = pending.pop()
        changed = True
        while changed and ring[0] != ring[-1]:
            changed = False
            for index, candidate in enumerate(pending):
                if ring[-1] == candidate[0]:
                    ring.extend(candidate[1:])
                elif ring[-1] == candidate[-1]:
                    ring.extend(reversed(candidate[:-1]))
                elif ring[0] == candidate[-1]:
                    ring = candidate[:-1] + ring
                elif ring[0] == candidate[0]:
                    ring = list(reversed(candidate[1:])) + ring
                else:
                    continue
                pending.pop(index)
                changed = True
                break
        if ring[0] == ring[-1] and len(ring) >= 4:
            rings.append(ring)
    return rings


def point_in_ring(point: list[float], ring: list[list[float]]) -> bool:
    x, y = point
    inside = False
    previous = ring[-1]
    for current in ring:
        if (current[1] > y) != (previous[1] > y) and x < (previous[0] - current[0]) * (y - current[1]) / (previous[1] - current[1]) + current[0]:
            inside = not inside
        previous = current
    return inside


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--output", type=Path, default=ASSET_DIR / "road_zones.geojson")
    arguments = parser.parse_args()
    zones = []
    for source in OFFICIAL_SOURCES:
        print(f"Fetching {source['name']}")
        zones.append({**source, "polygons": parse_geojson_source(source)})
    zones.extend(osm_zones())
    features = []
    for zone in zones:
        polygons = zone["polygons"]
        geometry = {"type": "Polygon", "coordinates": polygons[0]} if len(polygons) == 1 else {"type": "MultiPolygon", "coordinates": polygons}
        features.append({
            "type": "Feature",
            "id": zone["id"],
            "properties": {
                "id": zone["id"],
                "name": zone["name"],
                "kind": zone["kind"],
                "source": zone["source"],
                "licence": zone["licence"],
                "updated_at": RETRIEVED,
            },
            "geometry": geometry,
        })
    collection = {"type": "FeatureCollection", "features": features}
    arguments.output.parent.mkdir(parents=True, exist_ok=True)
    arguments.output.write_text(json.dumps(collection, separators=(",", ":")), encoding="utf-8")
    manifest = {
        "generated_at": RETRIEVED,
        "feature_count": len(features),
        "sources": [{"id": zone["id"], "name": zone["name"], "source": zone["source"], "licence": zone["licence"]} for zone in zones],
    }
    arguments.output.with_name("road_zones_manifest.json").write_text(json.dumps(manifest, indent=2), encoding="utf-8")
    print(f"Wrote {len(features)} zones to {arguments.output}")


if __name__ == "__main__":
    main()
