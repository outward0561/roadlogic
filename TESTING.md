# Testing

## RoadLogic 1.0.3 driving presentation and multi-stop routing update (4 December 2026)

The local offline build passed `testDebugUnitTest assembleDebug`: 157 JVM tests, zero failures, one optional live-router test skipped, and a non-empty 545,170,969-byte debug APK at `app/build/outputs/apk/debug/app-debug.apk`. New deterministic tests cover polyline encoding, multiple Valhalla trip legs and maneuver offsets, combining per-leg alternatives, trace-route lane parsing, and stop progression with per-leg ETA. SHA-256: `f721dc7929c96472d05b99ec4f13d3bc32a2c18d32cf9e2b1839b2c5248e4531`.

No emulator or physical-device check was run for marker interpolation, line styling, visual lane guidance, stop arrival UI, or pause persistence. Valhalla trace-route lane enrichment is requested after route selection and falls back to existing maneuver lane data if the service does not return a matching trace. Stop progress is route-distance based; it does not claim a location-radius arrival check.

## RoadLogic 1.0.2

The ranking regression compares a 27-minute route with 35 signals and a 32-minute route with 33 signals. Both have zero mapped difficult crossings. The 30-second difference in expected signal wait and the roundabout preference leave the 27-minute route ranked first. The route preview test checks that each option shows duration and mileage and that the recommendation stays labelled when the driver selects an alternative.

The final run built the debug APK and passed 150 JVM tests, 40 Android 10 tests and four Android 16 tests, with three skips and zero failures. [Regression run and debug APK](https://github.com/outward0561/roadlogic/actions/runs/47038646332)

The first Android 10 run displayed both options but timed out after an accessibility selection action. An oversized-response fixture also exhausted the emulator heap. The next run confirmed selection by touch and passed the smaller HTTP response-limit fixture. Its additional direct write to the settings store did not update the displayed unit in the test. The route preview regression uses a screen tap and the configured mileage throughout. [First run](https://github.com/outward0561/roadlogic/actions/runs/47036184676) · [Touch verification](https://github.com/outward0561/roadlogic/actions/runs/47037539370)

The signed 1.0.2 APK installed on Android 10 and planned a live Valhalla route between two UK postcodes. GitHub's published checksum matches the uploaded 535,843,520-byte APK, which uses the 1.0 signing certificate. [Signed install check](https://github.com/outward0561/roadlogic/actions/runs/47036198559) · [Private draft](https://github.com/outward0561/roadlogic/releases/tag/untagged-c48216a18a99da70bd85)

## RoadLogic 1.0.1

The debug APK built successfully. The regression run passed 149 JVM tests, 40 Android 10 tests and four Android 16 tests, with three skips and zero failures. Coverage includes missed-turn confirmation and recovery selection, the Fordbridge junction replay, native Valhalla lane masks, and a simulated drive that checks lane advice, roundabout exit information, the tilted follow camera, recentring and screen-awake behaviour. Physical driving remains unverified. [Regression results and debug APK](https://github.com/outward0561/roadlogic/actions/runs/47030831912)

The signed 1.0.1 APK installed and launched on Android 10, resolved two UK postcodes and displayed a live Valhalla route. The APK uses the same signing certificate as 1.0.0. The private draft contains the 535,843,520-byte APK and its SHA-256 checksum. [Install check](https://github.com/outward0561/roadlogic/actions/runs/47030864591) · [RoadLogic 1.0.1](https://github.com/outward0561/roadlogic/releases/tag/untagged-64929ed17aca1c5bf24e)

## RoadLogic 1.0.0

The RoadLogic 1.0 checks cover speed-dependent speech timing, duplicate prompts, inaccurate fixes, spoken Valhalla fields and offline voice selection. The Android suite exercises saved speech settings and planning from a selected starting place against a local Valhalla fixture. The playback test uses an installed offline English voice when the emulator provides one. The **Android release** workflow installs the signed APK on the minimum supported Android version and exercises online UK postcode search and route preview.

The signed 1.0.0 APK installed on Android 10. It resolved two public UK postcodes through the app and calculated a live Valhalla route. The verified 535,777,984-byte APK and its SHA-256 checksum are in the private release. [Release verification](https://github.com/outward0561/roadlogic/actions/runs/46771113387) · [RoadLogic 1.0.0](https://github.com/outward0561/roadlogic/releases/tag/v1.0.0)

The regression run passed 141 JVM tests, 39 Android 10 tests and three Android 16 tests. The Android 16 tests included speech through an installed offline voice with the screen off. Three optional tests were skipped across the JVM and Android 10 suites. Early route-sheet tests failed because the accessibility tree retained the previous button label. The current test checks that the details appear and collapse on a downward swipe. The release install check moved to Android 10 after the Android 16 runner ran out of disk space while creating the emulator. [Regression results](https://github.com/outward0561/roadlogic/actions/runs/46771077413)

## UK route junction snapshot (0.1.10)

The national Geofabrik input matched the publisher's checksum. The 27 November 2026 output contains 1,757,415 indexed nodes across 719 tiles. All tile hashes, schema versions and SQLite integrity checks passed. The output had no incomplete anchors. The compressed SQLite assets occupy 300,088,373 bytes. The importer produced identical output on repeated runs of a small PBF fixture and preserved direction tags and connected way IDs.

Desktop replays of recorded Valhalla geometries used the snapshot graph for Birmingham, Cardiff, Belfast and Glasgow to Edinburgh. The Birmingham replay changed the recommendation after examining three candidates. Android tests exercise the actual SQLite reader with a fresh cache and an Overpass client configured to return HTTP 502, plus the four-nation coverage checks, missing and corrupt files, rate limits and reuse of saved junction data.

GitHub Actions [run 46237958960](https://github.com/outward0561/roadlogic/actions/runs/46237958960) passed 118 JVM tests (zero failures/errors, one optional skip) and 34 Android 10 emulator tests (zero failures/errors, one optional skip). It verified the 719-tile snapshot and built a 384,128,674-byte debug APK. The [APK artifact](https://github.com/outward0561/roadlogic/actions/runs/46237958960/artifacts/15301141002) is a 330,354,515-byte ZIP. The emulator initially could not start because the hosted runner lacked 534 MB of the required temporary disk space; CI now frees unused preinstalled toolchains and checks for at least 9 GiB before emulator startup. No physical-phone or driving validation is claimed.

Run unit tests and build the debug APK with:

```sh
./gradlew testDebugUnitTest assembleDebug
```

The test suite covers coordinate validation, Valhalla polyline/JSON parsing, route progress, route scoring and diversity, reroute saving thresholds, adaptive lane timing, Photon GeoJSON parsing and HTTP request behavior, TfL record expiry and confidence, road-ID extraction, GeoJSON matching, closure-aware route selection, DfT CSV/JSON parsing, count-point road/distance/direction matching, historical hour/weekday estimation and cache-age rules, and route checks against zone polygons including holes and boundary-only contact. DfT and zone tests use deterministic fixtures and do not require live services. `app/src/test/resources/valhalla-andorra-route.json` is a real Valhalla 3.9.1 response based on OSM data. Photon HTTP tests use a local loopback fixture.

To include the live router integration test, start the service documented in [backend/valhalla/README.md](backend/valhalla/README.md), then set its URL:

```sh
ROADLOGIC_TEST_VALHALLA_URL=http://127.0.0.1:8002 ./gradlew testDebugUnitTest assembleDebug
```

On 11 November 2026, 34 tests passed with the live Valhalla 3.9.1 service configured; it returned candidates for Fastest, Balanced, Main Roads, and `auto_shorter`. The latest run on 12 November 2026 passed 42 tests with zero failures and one optional Valhalla live test skipped because no router URL was configured. `assembleDebug` succeeded and produced `app/build/outputs/apk/debug/app-debug.apk`. A manual TfL API request returned active disruption data; it was not run as part of CI.

For a live Photon search check, start the local service using [backend/photon/README.md](backend/photon/README.md), then verify the health endpoint and search in the app. The current automated tests do not download the Photon database or claim that its result coverage has been validated.

Map rendering, permission behaviour, GPS accuracy, lane diagram rendering, zone overlay appearance, screen-off service behaviour, and the opt-in TfL route report UI still require a device or emulator check. No physical Android device is attached to this environment. TfL feed coverage is limited to its listed London roads and is not a speed feed. The adaptive and DfT tests use deterministic samples and are not real-world routing, live traffic or safety validation.

Public search update: Photon defaults to https://photon.komoot.io for light personal/development use; no geocoding server is required. Complete UK postcodes use Postcodes.io without a key. An optional Geoapify key can be saved in Settings. Public services have no guaranteed availability. Recent selected destinations are stored locally and shown on reopening the app. Local Photon setup is optional. Valhalla routing configuration remains unchanged. Nearby ranking, partial postcode suggestions, configurable result limits, and expanded failure/selection integration tests remain outstanding.

Routing correction: GPS is the default starting point; a late GPS fix triggers route calculation after destination selection. Alternative starting places use the existing place search. The default routing endpoint is now https://valhalla1.openstreetmap.de; saved emulator-local defaults are migrated. This public FOSSGIS demo receives route coordinates, has no availability guarantee, and is restricted to one costing request per calculation in RoadLogic. Custom endpoints retain multi-profile routing. The reported Coventry journey returned HTTP 200 and its OSM-derived response is covered by a parser regression fixture. Phone UI validation remains pending.

Route preview panels: swipe down on either panel handle to collapse search and route details into compact headers; swipe up or tap Show panels to restore. State survives activity recreation. Navigation instructions remain visible. Debug build and unit tests pass; touch/scroll interaction needs device validation.

Navigation reliability update: inaccurate or invalid GPS fixes do not advance progress, trigger arrival, or accumulate off-route evidence. Arrival additionally requires proximity to the destination. Off-route recovery does not cancel an in-flight recalculation, uses a monotonic cooldown, and ignores errors from superseded requests. Existing routes remain available on network failure with an explicit retry button. Regression tests cover poor GPS, signal recovery, and leaving the destination; real-device validation remains pending.

Junction preferences: initial conservative implementation with bounded cached Overpass acquisition, topology-gated estimates, 15-second signal scoring, capped roundabout reward and absolute detour filtering. See JUNCTION_PREFERENCES.md for supported cases and outstanding matching/testing work. Build and deterministic selector tests pass; full feature remains in progress.

Mapped traffic-signal overlay: downloaded/cached highway=traffic_signals nodes render as traffic-light icons at zoom 12 and above. Icons show OSM locations, not live signal phases or verified route applicability. Data currently loads through route junction analysis and remains subject to its area/availability limits. Build and unit tests pass; physical-device visual validation pending.

Map signal visibility correction: viewport changes now trigger debounced, bounded Overpass acquisition before any route exists. Markers update from cached or newly downloaded OSM signal nodes, and map-pan acquisition remains limited to one Overpass request per minute. Cached data remains visible offline. Device visual validation is still pending.

Signal display follow-up: avoid the premature default-camera query, use a smaller signal-node-only Overpass request with an identifying User-Agent, and surface loading or service errors on the map. Public Overpass live check returned capacity timeout/502 in this environment, so data download is not verified here.

Signal timeout fix: map markers now use the OpenStreetMap API map endpoint for a cached 0.005° tile centered on the viewport. A live request for the Coventry tile from the supplied screenshot returned HTTP 200 and contained a traffic-signal node. This path does not depend on Overpass; route preference topology analysis still does.

## Android signal-loading correction

The map overlay now uses Android's pull parser instead of unsupported Apache SAX feature flags. Its cache and rate-limit budget are separate from Overpass route analysis. A blocked request waits asynchronously and then downloads automatically; moving to another tile cancels the obsolete HTTP call. Fresh and valid empty tiles are reused, corrupted caches are replaced, and stale data is retained for up to 30 days after download errors. HTTP Retry-After is respected and streamed downloads are capped at 8 MB.

Route junction cooldown correction (0.1.8): ordinary failures now receive only five seconds of local request spacing, while HTTP 429 uses `Retry-After` (or a conservative one-minute delay if absent). A versioned preference key prevents existing installs from inheriting the previous blanket minute-long cooldown. Deterministic tests cover timeout/5xx spacing, 429 backoff and countdown formatting. [CI run 46225197332](https://github.com/outward0561/roadlogic/actions/runs/46225197332) passed 112 JVM tests and 28 Android 10 emulator tests, with zero failures/errors and one optional skip per suite, and built/uploaded the debug APK. No physical phone test is claimed.

Route junction timeout correction (0.1.9): compacted neighboring route boxes, filtered connected ways to motor-vehicle roads, kept complete busy-road geometry for DfT matching, and bounded side-road node coordinates to the route corridor. The request budget is 25 seconds server-side and 30 seconds in Android. Request spacing now starts at request initiation, so a long failed query does not suppress the subsequent signal-only fallback. Deterministic tests cover narrow-box merging, sharp-turn preservation, vehicle-way filtering and expired spacing. A live bounded diagnostic for three Valhalla route alternatives returned valid OSM JSON (about 2.5 MB) in 18 seconds. [CI run 46229844591](https://github.com/outward0561/roadlogic/actions/runs/46229844591) passed 114 JVM tests and 28 Android 10 emulator tests, with zero failures/errors and one optional skip per suite, and built/uploaded the 0.1.9 debug APK. The phone report's precise route was not reproduced on-device.

The public OSM map API still supplies one 0.005-degree tile around the map centre, not the full visible region or national coverage. Up to 12 downloaded tiles are retained in memory. Signals are OSM locations, not live phases. Zoom below 12 now explains why downloaded icons are hidden. Road labels no longer suppress signal icons. Public-service outages and incomplete OSM mapping remain possible.

Android instrumented regression tests exercise the actual Android parser, HTTP response handling, cache persistence, expiry, cancellation, throttling, timeouts, 429 responses and payload limits using deterministic fixtures. Existing CI now runs these on an Android 10 emulator before uploading the APK. Validation: GitHub Actions run [43279061794](https://github.com/outward0561/roadlogic/actions/runs/43279061794) passed the existing JVM unit suite, assembled the debug APK, and passed the 14-test signal regression suite on an Android 10 x86_64 emulator. The legacy SAX feature rejection was reproduced by a regression test; the replacement Android pull parser passed. The APK and test reports were uploaded. These tests use mocked HTTP responses and do not establish public-service uptime or physical-phone rendering. No physical-phone validation is claimed.

## Visible-area signal regression (0.1.1)

New JVM tests cover enclosing the viewport, zoom changes, regional coverage and geographic query limits. Android tests cover multi-location area results, overlapping areas, offline and empty caches, incomplete Overpass responses, cancellation, limited fallback, DNS alias recovery, custom-source isolation and HTTP rate limiting.

`liveAreaDownloadOnAndroid` is skipped by default. Manual CI dispatch with `live_osm=true` enables one real bounded UK-area HTTPS query on the emulator, and requires more than one returned signal plus full requested-area coverage. This is a connectivity/data parsing test, not physical driving or phone-rendering validation. Run with `gh workflow run android-debug.yml --ref <branch> -f live_osm=true`. Ordinary tests use deterministic responses only.

Signal marker startup persistence (version 0.1.2) stores the most recent eight loaded areas in private internal app storage and restores them before a new map request. [CI run 43289259523](https://github.com/outward0561/roadlogic/actions/runs/43289259523) passed the debug build, 56 JVM tests (one optional live-router skip), and 28 Android emulator tests (one opt-in live test skip), and uploaded the APK. The snapshot restore itself has not yet been exercised through an Android app stop/restart. No continuous user location or route history is persisted.

A workspace HTTPS check on 12 November 2026 returned 81 signal nodes in 13,044 bytes from the regional provider in approximately 1.6 seconds. The official OSM alias also returned valid XML with HTTP 200. Android CI validation passed in [run 43283470067](https://github.com/outward0561/roadlogic/actions/runs/43283470067): 56 JVM tests, zero failures/errors, one optional live Valhalla test skipped; 28 Android 10 emulator tests, zero failures/errors/skips. The opt-in live HTTPS area query passed, requiring multiple signal locations and complete requested-area coverage. The debug APK was checked non-empty and uploaded as artifact 13974097783. No physical-phone or driving validation was performed. An initial local instrumentation compilation hit the portable JDK proxy trust-store error; rerunning with the system Java CA store succeeded.

## Route preference validation in 0.1.3

The JVM tests cover matching a signal on a single mapped approach, direction, vehicle applicability, uncertain signals, exact route duplicates, detour limits and exclusions for closures and avoided tolls. Replaying a public Valhalla response with two alternatives and a live OSM junction response through the app scorer changed the recommendation from 13 estimated signal junctions to 7, with a 16-second increase in Valhalla ETA. This comparison uses a fixed sample journey.

CI built and uploaded the debug APK. It passed 61 JVM tests and 27 Android emulator tests, with one opt-in live check skipped in each suite. [Build and test run](https://github.com/outward0561/roadlogic/actions/runs/45913284733)

## Signal delay validation in 0.1.4

The verification covers vehicle approach matching, grouped heads, pedestrian signals, estimated versus added waits, the five-minute original ETA limit, Valhalla speed-source requests, remaining ETA, and GPS learning with deterministic fixes.

The public router accepted the base-speed request and returned two alternatives. Replaying it with OSM junction geometry reduced the adjusted estimate from 21 min 22 sec to 20 min 14 sec by selecting a route with 7 estimated signal junctions instead of 13. The recommended route had 105 seconds of modelled waiting, of which 99 seconds were added after crediting overlap. The replay measures model output. GPS learning accuracy on real drives remains unverified.

The debug APK built successfully. CI passed 75 JVM and 27 Android emulator tests. One opt-in live test was skipped in each suite. [Build and test run](https://github.com/outward0561/roadlogic/actions/runs/45915936384)

## Route junction query reliability (0.1.7)

CI [run 46223369456](https://github.com/outward0561/roadlogic/actions/runs/46223369456) passed 109 JVM tests (zero failures/errors, one optional skip) and 28 Android 10 emulator tests (zero failures/errors, one opt-in skip), and verified/uploaded the debug APK as artifact 15294723449. New tests cover narrow route corridor construction, candidate-route union, POST transport, regional fallback selection, and respecting rate limits. A manual bounded Overpass POST for a representative 19.6 km corridor returned HTTP 200 with a complete 679 KB response in about five seconds. This network check is not a physical-phone route calculation; endpoint availability and complex long-route performance can still vary.

## DfT historic crossing counts and offline zone boundaries (0.1.6)

GitHub Actions [run 45936546988](https://github.com/outward0561/roadlogic/actions/runs/45936546988) passed `testDebugUnitTest`, `assembleDebug`, and Android 10 emulator regression tests. The JVM suite reported 105 tests, zero failures/errors, and one optional skip; the Android suite reported 28 tests, zero failures/errors, and one opt-in skip. CI verified that the debug APK exists and uploaded artifact `roadlogic-debug-apk` (artifact ID `15170986741`).

New deterministic tests cover DfT archive/JSON parsing, direction and road geometry matching, historical date/hour/weekday selection, incomplete survey fallback, and offline route intersection with zone polygons, holes, and boundary-only contact. A workspace HTTPS check confirmed the keyless DfT endpoints return the count-point archive and filtered direction-bearing raw-count responses. The cross-traffic volume model remains historical and approximate, not live traffic. Zone tests validate geometry logic and bundled source/licence metadata; they do not verify current scheme boundaries or vehicle eligibility. No physical-phone rendering or real-world driving test was performed. The local Gradle build could not run because this environment could not connect to `services.gradle.org`; CI performed the build.
## Road-speed and traffic-calming ETA checks

The pure JVM suite covers UK mph/km/h values, GB legal-default tags, conditional and restricted-road fallback, direction-specific limits, mapped-versus-Valhalla segment timing, braking/acceleration slowdown, spacing of multiple features, and route geometry matching. `tools/test_import_uk_road_data.py` builds a tiny deterministic OSM fixture and checks the compressed SQLite output. The Android emulator suite also loads the bundled Birmingham road tiles and estimates an actual Valhalla route without making a junction-data or speed-data network request.

The 28 November 2026 bundle was independently checked: 695 tiles contain 9,915,560 road segments and 140,294 traffic-calming features; checksums, schema versions and SQLite integrity checks passed. [CI run 46246774884](https://github.com/outward0561/roadlogic/actions/runs/46246774884) reported 124 JVM tests (zero failures/errors, one optional skip) and 35 Android 10 emulator tests (zero failures/errors, one optional skip). The emulator loaded the Birmingham route tiles through Android SQLite and produced a route estimate offline. CI built the 543,896,484-byte debug APK and uploaded [artifact 15304422818](https://github.com/outward0561/roadlogic/actions/runs/46246774884/artifacts/15304422818), a 490,060,138-byte ZIP. No physical-phone or real-world ETA validation is claimed.

Cross-traffic selection regression tests cover a mapped busy-road right turn against a legal roundabout alternative, incomplete route matching, baseline confidence, roundabout preference on/off, and the hard six-minute detour limit. New matching tests reproduce a main road split across OSM way IDs and a secondary-road right turn at 23:00. The planner always includes the normal selected route as the baseline, compares verified alternatives, and surfaces a notice when matching is incomplete. [CI run 46320291362](https://github.com/outward0561/roadlogic/actions/runs/46320291362) passed 129 JVM tests and 35 Android 10 emulator tests with zero failures/errors (one optional skip in each suite). It verified the 543,912,864-byte debug APK and uploaded [artifact 15333783000](https://github.com/outward0561/roadlogic/actions/runs/46320291362/artifacts/15333783000). No physical-phone or real-world driving test was performed.

The bundle build is verified independently from the APK build: its manifest reports ODbL, a source hash and snapshot, and each compressed tile has a valid gzip header. These checks do not validate physical road signage or real-world ETA accuracy.

## Fordbridge crossing avoidance replay

The recorded Valhalla routes start at the public junction of Hadfield Way and Anstey Croft and finish at Warwick Castle. All three ordinary candidates made the right turns onto Cooks Lane and Chester Road. The Android regression checks that the app requests a directed left exit, reads the junction and road-speed data from its bundled tiles during an Overpass outage, and selects the recorded detour with both crossings removed. It also checks that the resulting estimate meets the six-minute cap. The JVM tests cover a two-lane connector in quiet hours, two visits to the same junction, and ranking routes that differ in crossing count.

[CI run 46324866334](https://github.com/outward0561/roadlogic/actions/runs/46324866334) reported 132 JVM tests and 36 Android 10 emulator tests, with zero failures and one optional skip in each suite. The Fordbridge emulator replay passed in 5.3 seconds. The run built a 543,962,016-byte debug APK and uploaded [the version 0.1.14 APK artifact](https://github.com/outward0561/roadlogic/actions/runs/46324866334/artifacts/15336175480). The replay used public test endpoints and recorded routing responses. Physical phone driving validation remains outstanding.

Version 0.1.15 replays the same start in both directions. The Android test verifies a southbound request from the original snapped point and a separate route via the left exit onto Cooks Lane. Both offered choices have zero mapped difficult crossings and meet the six-minute limit. The JVM tests also cover a parallel-road snap, the wrong departure direction and routes filtered out of the preview. [CI run 46327405473](https://github.com/outward0561/roadlogic/actions/runs/46327405473) reported 135 JVM and 36 Android 10 emulator tests with zero failures and one optional skip in each suite. The Fordbridge replay passed in 8.6 seconds. GitHub uploaded the [0.1.15 debug APK](https://github.com/outward0561/roadlogic/actions/runs/46327405473/artifacts/15335729839).

## SE1 long route memory regression

Valhalla returned a 178 km route and a 197 km alternative between public locations on Hadfield Way and at Waterloo Station. Loading the entire set of touched road tiles would read 1,103,913 segment rows. A desktop replay of the original loading strategy exhausted a 256 MB Java heap. With the corridor filter, the replay retained 23,561 segments and matched over 99% of both routes to posted speed limits under the same heap limit.

The Android emulator test uses recorded Valhalla responses and the app's bundled SQLite data. It checks the road data size, speed estimates for both candidates and junction ranking. A separate test simulates an unreadable tile and checks that Valhalla's original candidates and timing are retained. [CI run 46331234464](https://github.com/outward0561/roadlogic/actions/runs/46331234464) passed both with 136 JVM tests and 38 Android 10 emulator tests overall, zero failures and one optional skip per suite. It built a 543,994,784-byte APK and uploaded [RoadLogic 0.1.16](https://github.com/outward0561/roadlogic/actions/runs/46331234464/artifacts/15338800325).
