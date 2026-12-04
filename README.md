# RoadLogic — Project Meridian

RoadLogic is a privacy-focused Android navigation app. **Project Meridian** is its internal code name. Search by place, address, postcode, or map pin, then preview a Valhalla route from your current location or a different starting place. Swipe down on the route details to make more room for the map. During GPS guidance, RoadLogic displays the next manoeuvre, mapped lanes and speed limits where available, and the remaining journey. It uses bundled UK road data for speed limits, traffic calming, signal and crossing estimates, and charging zone outlines. Map tiles and route calculation need an internet connection.

## Install

Sign in to GitHub on your Android phone and download the APK from the [private RoadLogic releases page](https://github.com/outward0561/roadlogic/releases). Open the downloaded APK and follow Android’s install prompts. RoadLogic supports Android 10 and later.

Android can install later releases over an existing installation signed with the same key. If an older debug build has a different signature, replacing it requires uninstalling that build first. Uninstalling clears the app’s local settings, recents, and caches.

## Spoken directions

Open **Settings → Voice guidance** to switch directions on or off, choose an installed English voice, or play a sample. New installs speak by default. Choose **Mute voice** during a drive to go silent. Speech uses Android’s offline voices and can continue while the screen is locked. If none are installed, add an offline English voice in Android’s text-to-speech settings. Visual directions remain available.

## Build

Install JDK 17 or newer and the Android SDK platform 36 and Build Tools 36.0.0. Set `ANDROID_HOME` to the SDK directory, then run:

```sh
./gradlew testDebugUnitTest assembleDebug
```

The debug APK is at `app/build/outputs/apk/debug/app-debug.apk` after a successful build. Install with `adb install -r app/build/outputs/apk/debug/app-debug.apk`.

In GitHub, choose **Actions → Android debug → Run workflow** to build the debug APK and run the Android 10 and 16 emulator checks. For a standard signed release, run **Android debug** on the same `main` commit and wait for it to pass before starting **Android release**. Both workflows reuse Gradle dependencies and cacheable task outputs through the basic cache provider.

For signed releases, use the same password-protected PKCS12 key for each update. Keep a secure backup under the repository owner’s control. The manual **Android release** workflow uses `ROADLOGIC_RELEASE_KEYSTORE_B64` and `ROADLOGIC_RELEASE_PASSWORD` and signs with the `roadlogic-release` alias. To sign locally after the tests pass, run `./gradlew assembleRelease`, set `ROADLOGIC_RELEASE_KEYSTORE` and `ROADLOGIC_RELEASE_PASSWORD_FILE` to the private files, and run `bash tools/sign-release-apk.sh app/build/outputs/apk/release/app-release-unsigned.apk release`. The script checks alignment and the APK signature and produces a SHA-256 checksum for the release.

For the first release only, the **Android release** workflow can create the signing key on its runner using an RSA public key supplied by the repository owner. It stores the encrypted PKCS12 keystore and wrapped passphrase as a temporary private artifact. Keep the release in draft until the owner has recovered the backup and confirmed it matches the APK signer.

## Local routing development

Start Valhalla using the instructions in [backend/valhalla/README.md](backend/valhalla/README.md). In the Android emulator, the default endpoint `http://10.0.2.2:8002` reaches the host router. On a physical device, set a reachable development endpoint in Settings. Route requests send origin and destination coordinates to that endpoint. The app queries several Valhalla costing profiles and ranks geometrically distinct results by the selected routing mode. GPS navigation uses a location foreground service for screen-off operation; this still needs device validation.

## Place search

Address and place search uses the public Photon API at `https://photon.komoot.io`; complete UK postcodes can use Postcodes.io. No geocoding server or API key is required. Public services have no availability guarantee and should be used within their fair-use limits. Map selection and saved recent destinations remain available when search services are unavailable. An optional local Photon development setup is documented in [backend/photon/README.md](backend/photon/README.md).

## Data and privacy

Map tiles come from OpenFreeMap, using OpenStreetMap data. Map requests reveal the viewed area and network address to that provider. Location is requested while the app is in use and during an explicitly started GPS navigation foreground service; saved settings stay on-device. Route coordinates are sent to the configured Valhalla server. There is no account, advertising SDK, or analytics. See [DATA_SOURCES.md](DATA_SOURCES.md) and [FEATURES.md](FEATURES.md) for current limits.

TfL disruption reports are off by default. When enabled, RoadLogic sends road identifiers parsed from the route to the TfL Unified API; it does not send the route coordinates or precise position to TfL. Coverage is limited to the roads listed by TfL, currently major London roads. Closures can influence route choice only when road IDs and geometry match with sufficient confidence. This feed does not supply live speeds, and no live speed ETA adjustment is made.

Cross-traffic avoidance can use historical, direction-specific DfT raw counts for OSM roads that match a nearby count point by road number and geometry. The count-point index and limited per-point observations are cached locally; the model falls back to road class and local-time estimates when the survey is too old or incomplete. This is not live traffic. Bundled charging and clean-air zone boundaries work offline and warn when a selected route enters a mapped zone; they do not automatically avoid the zone or determine whether a particular vehicle must pay. See [JUNCTION_PREFERENCES.md](JUNCTION_PREFERENCES.md), [ROAD_ZONES.md](ROAD_ZONES.md), [ROAD_SPEED_DATA.md](ROAD_SPEED_DATA.md), and [DATA_SOURCES.md](DATA_SOURCES.md).

Public search update: Photon defaults to https://photon.komoot.io for light personal/development use; no geocoding server is required. Complete UK postcodes use Postcodes.io without a key. An optional Geoapify key can be saved in Settings. Public services have no guaranteed availability. Recent selected destinations are stored locally and shown on reopening the app. Local Photon setup is optional. Valhalla routing configuration remains unchanged. Nearby ranking, partial postcode suggestions, configurable result limits, and expanded failure/selection integration tests remain outstanding.

Routing correction: GPS is the default starting point; a late GPS fix triggers route calculation after destination selection. Alternative starting places use the existing place search. The default routing endpoint is now https://valhalla1.openstreetmap.de; saved emulator-local defaults are migrated. The public FOSSGIS demo receives route coordinates and has no availability guarantee. RoadLogic makes one ordinary costing request and can ask for up to two additional routes to check the opposite departure or an upstream bypass of a mapped junction approach when crossing avoidance is enabled. Public requests are spaced by at least one second. Custom endpoints retain multi-profile routing. The reported Coventry journey returned HTTP 200 and its OSM-derived response is covered by a parser regression fixture. Phone UI validation remains pending.

## Map signal coverage

Version 0.1.1 loads mapped traffic-signal locations across a bounded visible area before routing. Pan or zoom to load more; very wide views and service fallbacks are labelled partial. UK coverage uses a free regional OSM service, with no API key or user-hosted server. Queries reveal the viewed map area to the provider; see DATA_SOURCES.md. Markers show mapped locations, not live red/amber/green states.

Recently loaded signal locations are saved in private app storage and restored after a restart, then refreshed from OSM when needed. Saved signal locations expire after 30 days.

Startup restoration of saved signal markers is included in app version 0.1.2.

## UK route junction data

Version 0.1.10 includes UK junction geometry for traffic-light and busy-road crossing estimates. The app can compare covered routes during an Overpass outage on the first install. Valhalla supplies the route candidates online. See [the junction data pack and refresh instructions](tools/UK_JUNCTIONS.md).

## UK road-speed data

Version 0.1.11 bundles UK road segments with mapped speed limits and traffic-calming features. Posted limits inform journey-time estimates, bump slowdowns include braking and acceleration, and unmatched segments retain Valhalla timing. The pack is offline and ODbL-licensed; it does not provide temporary speed signs or live traffic. See [ROAD_SPEED_DATA.md](ROAD_SPEED_DATA.md).
