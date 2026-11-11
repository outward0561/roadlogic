# Local Valhalla router

The development router uses Valhalla's official scripted image at release `3.9.1`. Download a suitably licensed OSM extract, for example the [Geofabrik West Midlands extract](https://download.geofabrik.de/europe/great-britain/england/west-midlands.html), and run:

```sh
./backend/valhalla/import.sh /path/to/west-midlands-latest.osm.pbf
docker compose -f backend/valhalla/compose.yaml logs -f
curl http://127.0.0.1:8002/status
```

The import script stores the input and its SHA-256 checksum in ignored `backend/valhalla/data/`. Valhalla creates tiles there on first start. Subsequent starts reuse them. To change region, stop the container and move the whole data directory aside before importing another extract. The router binds only to local loopback; an Android emulator will access it as `10.0.2.2:8002` once the app's debug network configuration is implemented. Physical devices will need a deliberately configured LAN or HTTPS endpoint.

No traffic feed is configured. Default OSM speed assumptions are used. Import time and disk use depend on region size. The source extract remains subject to OSM attribution and the extract distributor's terms.
