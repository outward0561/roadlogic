# Road speed limits and traffic calming

## Current implementation

RoadLogic bundles a compact, offline-derived extract from Geofabrik's Great Britain and Northern Ireland OpenStreetMap PBF. The pack contains vehicle-road segments with explicit `maxspeed` values, directional `maxspeed:forward` and `maxspeed:backward` values, and supported traffic-calming features attached to vehicle roads. It is tiled at 0.25 degrees, read only for route corridors, and stored under `app/src/main/assets/uk-road-data`. The pack manifest records the OSM replication time, source URL and checksum, coverage, and ODbL licence. OSM attribution and licence notices ship in the APK.

The route matcher compares the Valhalla shape with OSM segment geometry, direction and vehicle access tags. It does not treat a nearby value as authoritative when the geometry is not a sufficiently good match. Direction-specific limits apply only in the OSM way's matching direction. Conditional limits and restricted access tags are not applied as unconditional vehicle speed limits.

RoadLogic reads only rows near the candidate routes. It groups route geometry into roughly 300-metre stretches with at least 55 metres of padding, then loads matching road segments, their tags and nearby traffic calming from SQLite. Extracted tiles can be reused from disk. The app releases the decoded road data and its index after matching and keeps the route's speed estimate.

For a segment with a reliable mapped limit, the initial estimate uses the posted speed as its cruising speed. Segments without a usable limit retain their share of Valhalla's maneuver timing; the app does not invent a limit. The route estimate is used for route comparison, displayed duration, arrival time, and the remaining-time calculation during GPS navigation. The current/first mapped limit, route distance coverage and modelled traffic-calming delay are shown in the route panel.

Traffic-calming nodes are counted only when they are connected to a mapped vehicle road and matched to that same road in the selected route. Nearby features are deduplicated by OSM ID. Initial crossing speeds are modelling assumptions:

| OSM feature | Assumed crossing speed |
| --- | ---: |
| `bump`, `hump` | 10 mph |
| `cushion`, `table` | 15 mph |
| `rumble_strip` | 20 mph |

The initial model assumes 1.0 m/s² acceleration and 1.5 m/s² deceleration around each feature. Closely spaced features share one speed profile, so the estimate includes slowing and regaining speed rather than adding a fixed delay per bump. This is a vehicle-independent estimate, not measured performance or a promise of actual travel time.

## Limits and fallback

- OSM tags may be absent, outdated or mapped incorrectly. The coverage percentage is the share of route geometry matched to an explicit speed-limit tag, not a guarantee that every limit is current.
- The bundled values are static. Temporary, variable and time-dependent signs, weather, vehicle type, traffic, queues, and driver behaviour are not known from this pack.
- Where a segment is outside the UK pack or lacks a reliable match, its ETA contribution comes from Valhalla's route maneuver timing. When the data is unreadable or exceeds the matching budget, the app keeps the Valhalla route and shows that the mapped speed estimate is unavailable.
- Each comparison is limited to 48,000 nearby road segments, 12,000 traffic-calming features and 300,000 entries in the matching index. Loading and matching run one comparison at a time.
- Bump locations and assumed crossing speeds are incomplete and approximate. The reported cumulative slowdown is an estimate and may differ from actual driving.
- Bundled speed-limit time replaces the Valhalla segment time only on successfully matched, explicitly tagged segments; Valhalla remains the route engine and fallback.
- This pack does not make routing offline. Valhalla still calculates routes through the configured routing service.

The 28 November 2026 bundle contains 695 tiles, 9,915,560 road segments and 140,294 traffic-calming features. Checksums and SQLite integrity passed; the Android 10 emulator test loaded the Birmingham route tiles and calculated an estimate without a network data request. See [the CI run](https://github.com/outward0561/roadlogic/actions/runs/46246774884). No physical-phone or real-driving validation is claimed.

Version 0.1.16 passed the Hadfield Way to London SE1 replay and unreadable tile fallback in the Android 10 emulator. [CI run 46331234464](https://github.com/outward0561/roadlogic/actions/runs/46331234464).

## Rebuilding the pack

Use an ascending-node Geofabrik PBF and the corresponding country coverage GeoJSON. Install `osmium` from `tools/requirements-road-data.txt`, then run:

```sh
python3 -m venv /tmp/roadlogic-road-data-env
/tmp/roadlogic-road-data-env/bin/pip install -r tools/requirements-road-data.txt
/tmp/roadlogic-road-data-env/bin/python tools/import_uk_road_data.py \
  united-kingdom-latest.osm.pbf uk-coverage.geojson \
  app/src/main/assets/uk-road-data \
  --source https://download.geofabrik.de/europe/united-kingdom/
```

The importer writes an immutable output directory and refuses to overwrite an existing pack. Review and verify the new manifest and tiles before replacing the checked-in asset directory. Road data is derived from OpenStreetMap under ODbL 1.0; see the bundled `NOTICE.txt` and [OpenStreetMap copyright](https://www.openstreetmap.org/copyright).
