# Charging and clean-air zone boundaries

RoadLogic bundles simplified polygons so the map and route-entry warnings work offline. The app does not contact a zone server at runtime, change the route to avoid a zone, or decide whether a vehicle must pay.

## Current bundled coverage

| Scheme | Boundary source | Licence |
| --- | --- | --- |
| London Congestion Charge Zone | Transport for London | Open Government Licence v3.0 |
| London ULEZ and LEZ | Greater London Authority | Open Government Licence v2.0 |
| Bradford and Sheffield CAZ | Respective city councils | Open Government Licence v3.0 |
| Bath, Birmingham, Bristol and Newcastle/Gateshead CAZ | OpenStreetMap boundary features | ODbL 1.0 |
| Glasgow, Dundee and Aberdeen LEZ | OpenStreetMap boundary features | ODbL 1.0 |
| Oxford ZEZ | OpenStreetMap boundary feature | ODbL 1.0 |

Edinburgh LEZ and Portsmouth CAZ are not in this release: a verified, redistribution-ready polygon was not found for the bundled dataset. More boundaries can be added when a suitable official or OSM source is confirmed. OSM-sourced feature names, identifiers and attribution are retained in `app/src/main/assets/road_zones.geojson` and `app/src/main/assets/road_zones_manifest.json`.

## Behaviour

The map draws zone fills and borders below the route line. Route preview checks the selected Valhalla route geometry against the polygon interiors and names any intersected zones. A border touch alone does not trigger a warning. The warning says that entry may be restricted or chargeable and that eligibility depends on vehicle details, exemptions and current scheme rules. RoadLogic does not make a vehicle-specific charge claim, show operating hours, or automatically avoid these areas.

Boundary coverage and correctness depend on the dated source data. These overlays are informational, may lag boundary changes and do not replace current council or TfL rules. The visible-zone toggle is enabled by default and is stored locally.

## Refreshing the asset

The map data is regenerated manually; app installs are fully offline after installation. With Python 3.10+ and `pyproj` installed, run:

```sh
python -m pip install -r tools/requirements-zones.txt
python tools/import_road_zones.py
```

The importer fetches small, city-bounded OSM queries and the listed official boundary endpoints, converts the Greater London Authority's EPSG:27700 geometry to WGS84, simplifies shapes, and writes the bundled GeoJSON and manifest. Review the source status, licence, and generated boundaries before committing an update. The importer skips OSM regions without a matching mapped polygon and reports that omission.

Map and route-zone matching tests use deterministic polygons; they do not claim full UK coverage or live boundary validation.
