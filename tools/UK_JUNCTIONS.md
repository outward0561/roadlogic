# Bundled UK junction data

The app reads OSM junction geometry for each candidate route from the files under `app/src/main/assets/uk-junctions`. The APK contains a compact subset for England, Scotland, Wales and Northern Ireland. Valhalla supplies the underlying routes over HTTPS. The snapshot supports junction preferences and counts during a junction service outage. The separate map marker layer still uses its usual provider and saved marker cache.

Geofabrik supplies the OpenStreetMap extract and its coverage polygon. The manifest records the source URL, input SHA-256, replication timestamp, schema version and the checksum and size of each compressed SQLite tile after decompression. The importer keeps ordered way references, coordinates and tags used by the current matching rules. The output carries the licence and contributor attribution. To access the machine-readable data from the build, extract `assets/uk-junctions/*` from `app-debug.apk` with a ZIP tool. The directory contains the SQLite files compressed with gzip and their licence notice. [Open Database Licence 1.0](https://opendatacommons.org/licenses/odbl/1-0/) · [OpenStreetMap contributor attribution](https://www.openstreetmap.org/copyright)

## Build a new snapshot

Download a dated PBF and coverage GeoJSON from the [Geofabrik UK extract page](https://download.geofabrik.de/europe/united-kingdom/). The full input is around 2.3 GB. Save it outside the Git checkout. Verify the published checksum and then run the importer.

```sh
python3 -m venv /tmp/roadlogic-junction-venv
/tmp/roadlogic-junction-venv/bin/pip install -r tools/requirements-junctions.txt
/tmp/roadlogic-junction-venv/bin/python tools/import_uk_junctions.py \
  --pbf /path/to/united-kingdom.osm.pbf \
  --coverage /path/to/united-kingdom.geojson \
  --source https://download.geofabrik.de/europe/united-kingdom/united-kingdom-261127.osm.pbf \
  --output /tmp/roadlogic-new-junction-pack
```

Set `--source` to the dated URL of the input you are importing. Review the resulting manifest before replacing the current pack. The importer writes a new directory and rejects an existing output path. Run the Android regression suite after replacing the assets and include the generated pack with the next APK.

Each tile covers 0.25° and has an index on junction coordinates. The app opens only tiles near the candidates and reads the connected ways for the selected junctions. It bounds the copied SQLite cache to 128 MiB. A tile with no mapped junctions has no database file. A listed file that is missing, fails verification or has incomplete applicable road geometry cannot be treated as empty. The release refreshes the bundle by including a newer generated snapshot.
