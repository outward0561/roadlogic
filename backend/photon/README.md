# Local Photon place search

RoadLogic can search addresses, place names, and postcodes through a self-hosted [Photon](https://github.com/komoot/photon) geocoder. It uses Photon 1.3.0 and the matching official British Isles database dump. The compressed dump is about 1 GB; imported data needs additional disk space. No Photon database or binary is bundled in the app or repository.

## Start the development service

Install JDK 21 or later, `curl`, and `zstd`, then run from the repository root:

```sh
./backend/photon/start.sh
```

The first run downloads the Photon release and British Isles dump, imports the data, and starts the API on port 2322. The import is reused on later starts. Check that it is ready with:

```sh
curl 'http://127.0.0.1:2322/status'
curl 'http://127.0.0.1:2322/api?q=Coventry&countrycode=gb&lang=en&limit=5'
```

Photon stores its database and downloaded files under the ignored `backend/photon/data/` directory. The serving address defaults to `0.0.0.0` so a physical phone on the same private Wi-Fi can reach the development host. Keep the service on a trusted network and allow inbound port 2322 only as needed. Override the bind address with `PHOTON_LISTEN_IP`; set `PHOTON_JAVA_OPTS` to tune Java memory, for example `PHOTON_JAVA_OPTS='-Xms1g -Xmx6g'`.

## Configure RoadLogic

- Android emulator: the default app URL `http://10.0.2.2:2322` reaches the host machine.
- Physical phone: in RoadLogic Settings, set the Photon URL to the development computer's reachable LAN address, such as `http://192.168.1.20:2322`.
- Release builds require HTTPS. The debug build permits local cleartext HTTP for development.

Search requests contain the typed query and request English results in Great Britain. They do not include GPS coordinates or location-bias parameters. No search history is saved. The app displays a retryable unavailable state if this service cannot be reached; map selection and coordinate entry remain usable.

The Photon software is distributed under Apache-2.0. The Photon database dump is derived from OpenStreetMap; retain the [ODbL attribution](https://www.openstreetmap.org/copyright) and review data-source terms before redistribution. Data and Photon versions are published on the [official Photon download index](https://download1.graphhopper.com/public/europe/british-islands/index.html).
