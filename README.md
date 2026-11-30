# RoadLogic — Project Meridian

RoadLogic is a privacy-focused Android navigation app under development. **Project Meridian** is its internal code name. The current app displays an online MapLibre map, obtains location with permission, accepts map, coordinate, and online place-search destinations, calculates Valhalla routes, shows route alternatives, and tracks GPS or simulated progress with visual turn instructions. Lane diagrams appear when reliable lane data is present; speed-adaptive timing is implemented and under test. An optional TfL integration can show London disruption reports and closures while planning a route. DfT historic counts can inform cross-traffic estimates where mapped road and survey data match. Offline charging and clean-air zone outlines are also available. UK routes use a bundled OpenStreetMap speed-limit dataset on matched road segments and model mapped traffic-calming slowdowns; unmatched segments fall back to Valhalla maneuver timing. The app has no live traffic speeds or offline route calculation.

## Build

Install JDK 17 or newer and the Android SDK platform 36 and Build Tools 36.0.0. Set `ANDROID_HOME` to the SDK directory, then run:

```sh
./gradlew testDebugUnitTest assembleDebug
```

The debug APK is at `app/build/outputs/apk/debug/app-debug.apk` after a successful build. Install with `adb install -r app/build/outputs/apk/debug/app-debug.apk`. An internet connection is needed for map tiles and the current Valhalla router. The GitHub Actions workflow runs the same build and uploads the APK as an artifact.

## Local routing development

Start Valhalla using the instructions in [backend/valhalla/README.md](backend/valhalla/README.md). In the Android emulator, the default endpoint `http://10.0.2.2:8002` reaches the host router. On a physical device, set a reachable development endpoint in Settings. Route requests send origin and destination coordinates to that endpoint. The app queries several Valhalla costing profiles and ranks geometrically distinct results by the selected routing mode. GPS navigation uses a location foreground service for screen-off operation; this still needs device validation.

## Place search

Address and place search uses the public Photon API at `https://photon.komoot.io`; complete UK postcodes can use Postcodes.io. No geocoding server or API key is required. Public services have no availability guarantee and should be used within their fair-use limits. Map selection and saved recent destinations remain available when search services are unavailable. An optional local Photon development setup is documented in [backend/photon/README.md](backend/photon/README.md).

## Data and privacy

Map tiles come from OpenFreeMap, using OpenStreetMap data. Map requests reveal the viewed area and network address to that provider. Location is requested while the app is in use and during an explicitly started GPS navigation foreground service; saved settings stay on-device. Route coordinates are sent to the configured Valhalla server. There is no account, advertising SDK, or analytics. See [DATA_SOURCES.md](DATA_SOURCES.md) and [FEATURES.md](FEATURES.md) for current limits.

TfL disruption reports are off by default. When enabled, RoadLogic sends road identifiers parsed from the route to the TfL Unified API; it does not send the route coordinates or precise position to TfL. Coverage is limited to the roads listed by TfL, currently major London roads. Closures can influence route choice only when road IDs and geometry match with sufficient confidence. This feed does not supply live speeds, and no live speed ETA adjustment is made.

Cross-traffic avoidance can use historical, direction-specific DfT raw counts for OSM roads that match a nearby count point by road number and geometry. The count-point index and limited per-point observations are cached locally; the model falls back to road class and local-time estimates when the survey is too old or incomplete. This is not live traffic. Bundled charging and clean-air zone boundaries work offline and warn when a selected route enters a mapped zone; they do not automatically avoid the zone or determine whether a particular vehicle must pay. See [JUNCTION_PREFERENCES.md](JUNCTION_PREFERENCES.md), [ROAD_ZONES.md](ROAD_ZONES.md), [ROAD_SPEED_DATA.md](ROAD_SPEED_DATA.md), and [DATA_SOURCES.md](DATA_SOURCES.md).

Public search update: Photon defaults to https://photon.komoot.io for light personal/development use; no geocoding server is required. Complete UK postcodes use Postcodes.io without a key. An optional Geoapify key can be saved in Settings. Public services have no guaranteed availability. Recent selected destinations are stored locally and shown on reopening the app. Local Photon setup is optional. Valhalla routing configuration remains unchanged. Nearby ranking, partial postcode suggestions, configurable result limits, and expanded failure/selection integration tests remain outstanding.

Routing correction: GPS is the default starting point; a late GPS fix triggers route calculation after destination selection. Alternative starting places use the existing place search. The default routing endpoint is now https://valhalla1.openstreetmap.de; saved emulator-local defaults are migrated. The public FOSSGIS demo receives route coordinates and has no availability guarantee. RoadLogic makes one ordinary costing request and can ask for up to two additional routes to check the opposite departure or a mapped left exit when crossing avoidance is enabled. Public requests are spaced by at least one second. Custom endpoints retain multi-profile routing. The reported Coventry journey returned HTTP 200 and its OSM-derived response is covered by a parser regression fixture. Phone UI validation remains pending.

## Map signal coverage

Version 0.1.1 loads mapped traffic-signal locations across a bounded visible area before routing. Pan or zoom to load more; very wide views and service fallbacks are labelled partial. UK coverage uses a free regional OSM service, with no API key or user-hosted server. Queries reveal the viewed map area to the provider; see DATA_SOURCES.md. Markers show mapped locations, not live red/amber/green states.

Recently loaded signal locations are saved in private app storage and restored after a restart, then refreshed from OSM when needed. Saved signal locations expire after 30 days.

Startup restoration of saved signal markers is included in app version 0.1.2.

## UK route junction data

Version 0.1.10 includes UK junction geometry for traffic-light and busy-road crossing estimates. The app can compare covered routes during an Overpass outage on the first install. Valhalla supplies the route candidates online. See [the junction data pack and refresh instructions](tools/UK_JUNCTIONS.md).

## UK road-speed data

Version 0.1.11 bundles UK road segments with mapped speed limits and traffic-calming features. Posted limits inform journey-time estimates, bump slowdowns include braking and acceleration, and unmatched segments retain Valhalla timing. The pack is offline and ODbL-licensed; it does not provide temporary speed signs or live traffic. See [ROAD_SPEED_DATA.md](ROAD_SPEED_DATA.md).
