# Changelog

## Unreleased — smoother driving view and multi-stop trips (4 December 2026)

- Smooth the GPS-matched vehicle marker between location fixes, follow the route bearing in a tilted driving camera, thicken the active route, and dim the travelled section.
- Increase lane-diagram readability and enrich route lanes from Valhalla trace matching when an exact geometry match is returned.
- Keep the driving summary high contrast and show the current stop's distance, remaining time and dynamically recalculated arrival alongside the final trip ETA.
- Add ordered multi-stop planning with per-leg Valhalla alternatives, distinct route colors and matching stop-list color keys. Passing a stop along the chosen route announces it and advances the next-stop ETA.
- Persist a paused trip locally. Resuming after app restart recalculates from the current GPS position to the remaining stops.
- Added parser, composer, route-progress and polyline tests. Local JVM suite and debug APK build passed; visual and physical-device validation remains outstanding.

## 1.0.2

- Show distance, estimated duration, and the recommendation on each route option. The signal breakdown uses the same base driving estimate as the displayed ETA.
- Rank routes with the same number of difficult crossings by total journey time. Unsignalised roundabouts can tip a close comparison by up to five seconds per route.

## 1.0.1

- Start route recovery after two fresh fixes confirm a missed turn. Use the vehicle’s course and check nearby mapped junctions before showing new directions.
- Search for routes around difficult junction approaches and prefer options within the detour limit that avoid an early return along the same road.
- Request native Valhalla lane markings and recommendations. Show the mapped lanes and speak verified lane advice while preparing for a manoeuvre.
- Centre exit numbers in the roundabout symbol. Follow the vehicle with a tilted, heading-up map, add a recentre control and keep the display awake during guidance.

## 1.0.0

- Map-first search, a collapsible route preview, a dedicated driving view, and grouped settings.
- Spoken GPS directions, installed offline voice selection, a voice sample, and a driving mute control.
- Signed private GitHub release packaging with install instructions and SHA-256 verification.

## 0.1.16 — Fix memory exhaustion on long routes

- Load road speeds and traffic calming near the candidate route. Keep the decoded road graph and its matching index within explicit memory budgets.
- Keep the routed candidates and Valhalla journey times if the speed data is unavailable or exceeds those budgets.
- Update the route line and zone overlays independently of GPS marker updates.
- Add a replay from Hadfield Way to London SE1 using the bundled road and junction data.
- [CI run 46331234464](https://github.com/outward0561/roadlogic/actions/runs/46331234464) passed 135 JVM and 37 Android 10 emulator tests with two optional skips. [Download the debug APK](https://github.com/outward0561/roadlogic/actions/runs/46331234464/artifacts/15338800325).

## 0.1.15 — Check both ways out and filter route choices

- Check the opposite departure from the mapped start when ordinary routes head the same way. Validate the returned start and heading before comparing it.
- Offer only routes with the fewest checked difficult crossings found within the configured detour limit. Keep a single fallback when the crossing comparison is unavailable.
- Show the first driving instruction in the route preview.
- Replay both exits from Hadfield Way with the bundled junction and speed data.
- [CI run 46327405473](https://github.com/outward0561/roadlogic/actions/runs/46327405473) passed 134 JVM and 35 Android 10 emulator tests with two optional skips. [Download the debug APK](https://github.com/outward0561/roadlogic/actions/runs/46327405473/artifacts/15335729839).

## 0.1.14 — Find detours around difficult right turns

- Recognise two-lane connecting roads such as Cooks Lane by their mapped approaches, road class and lanes. Quiet hours reduce the estimated wait.
- When ordinary routes share a difficult right turn, check a mapped left exit with Valhalla and compare the resulting route against the configured real journey time limit.
- Show the crossing check in the collapsed preview and wait for it to finish before starting guidance with avoidance enabled.
- Add a Fordbridge replay using recorded routes and the bundled OSM junctions, speed limits and traffic calming.
- [CI run 46324866334](https://github.com/outward0561/roadlogic/actions/runs/46324866334) passed 131 JVM and 35 Android 10 emulator tests with two optional skips. [Download the debug APK](https://github.com/outward0561/roadlogic/actions/runs/46324866334/artifacts/15336175480).

## 0.1.13 — Improve right-turn avoidance matching

- Detect legal opposing traffic directly on the route's target arm, including when the main road is split across OSM way IDs at the junction.
- Keep mapped secondary roads eligible for busy-road avoidance at late hours; time of day still changes estimated crossing wait rather than changing their road class.
- Treat turns from a lower road class onto a higher-class main road as minor-road exits, even when the side road itself carries notable traffic.
- Add regression coverage for a split OSM main road and a 23:00 route calculation.
- [CI run 46320291362](https://github.com/outward0561/roadlogic/actions/runs/46320291362) passed 129 JVM and 35 Android 10 emulator tests (one optional skip each), built the 543,912,864-byte APK and uploaded [artifact 15333783000](https://github.com/outward0561/roadlogic/actions/runs/46320291362/artifacts/15333783000).

## 0.1.12 — Cross-traffic route selection

- Fixed cross-traffic ranking so incomplete matching for one alternative no longer blocks comparisons between verified routes. The standard selected route is always analysed as the detour baseline; incomplete alternatives are never treated as clear and the route preview explains when matching is uncertain.
- Applied mapped unsignalised-roundabout preference during cross-traffic ranking with a conservative five-second score adjustment that does not change displayed ETA. The adjustment remains behind the configured hard detour limit.
- Added regression tests for an avoided busy-road right turn with a roundabout alternative, incomplete route data, baseline confidence, and roundabout preference toggling.
- Verified in [CI run 46298176707](https://github.com/outward0561/roadlogic/actions/runs/46298176707): 128 JVM and 35 Android 10 emulator tests passed with zero failures/errors (one optional skip in each suite). The build uploaded the [0.1.12 APK artifact](https://github.com/outward0561/roadlogic/actions/runs/46298176707/artifacts/15324269858).

## 0.1.11 — UK speed limits and traffic-calming ETA

- Add an ODbL-licensed UK OSM road-attribute bundle and reproducible Geofabrik importer for explicit and direction-specific speed limits and traffic-calming features.
- Match Valhalla route geometry to vehicle-road segments. Use mapped posted limits for cruising-time estimates, Valhalla maneuver timing where limits are missing, and brake/acceleration profiles around mapped bumps and related calming features.
- Use the modeled route duration in route ranking, preview ETA, arrival time and remaining-time guidance; display the mapped speed limit, road-data coverage and estimated calming delay.
- Add deterministic parsing, route-matching, ETA and importer tests.

## 0.1.10 — UK junction data in the APK

- Bundle route junction geometry from a national Geofabrik extract under ODbL. Traffic-light and busy-road crossing checks can run on covered routes when Overpass is unavailable.
- Show the route preview while junction checks run and hold manual choices when the results arrive.
- Use saved DfT traffic counts during scoring and refresh available counts separately from route calculation.
- Add deterministic Android tests for a Birmingham journey with an unavailable junction service, coverage in all four UK nations, a damaged data file, cached topology and provider rate limits.
- The included OSM snapshot is dated 27 November 2026. All 719 tiles passed checksum and SQLite integrity checks. The compressed junction files total 300,088,373 bytes.
- [CI run 46237958960](https://github.com/outward0561/roadlogic/actions/runs/46237958960) passed 118 JVM tests and 34 Android 10 emulator tests (zero failures/errors; one optional skip per suite), verified the packaged snapshot, and uploaded the [0.1.10 debug APK](https://github.com/outward0561/roadlogic/actions/runs/46237958960/artifacts/15301141002). CI now frees unused runner toolchains and checks available disk before launching the emulator.

## 0.1.9 — Reduce route junction query timeouts

- Merge adjacent route-corridor boxes when their combined area stays close to the original, and limit connected map features to vehicle roads.
- Keep full busy-road geometry needed for DfT matching while limiting side-road coordinates to the route corridor.
- Raise the Overpass query budget to 25 seconds and Android request deadline to 30 seconds.
- Apply the five-second request spacing from query start, so a slow failure does not block the lighter signal-only fallback.
- Add regression tests for corridor compaction, sharp-turn preservation, way filtering and timeout fallback spacing.
- A manual Overpass query for three Valhalla alternatives returned valid JSON (about 2.5 MB) in about 18 seconds.
- [CI run 46229844591](https://github.com/outward0561/roadlogic/actions/runs/46229844591) passed 114 JVM tests and 28 Android emulator tests (zero failures/errors; one optional skip per suite), built the debug APK, and uploaded it as artifact [15297840857](https://github.com/outward0561/roadlogic/actions/runs/46229844591/artifacts/15297840857).

## 0.1.8 — Fix route junction query cooldown

- Replaced the persisted one-minute app-wide route-query lockout with a five-second local spacing for ordinary requests.
- Honor a longer cooldown only after HTTP 429, using `Retry-After` when supplied and a one-minute fallback otherwise.
- Changed the preference key so existing installs do not carry forward a stale cooldown from earlier versions.
- Added deterministic tests for transient failures, actual rate limits, and remaining retry-time formatting.
- [CI run 46225197332](https://github.com/outward0561/roadlogic/actions/runs/46225197332) passed 112 JVM tests and 28 Android emulator tests (zero failures/errors; one optional skip per suite), built the debug APK, and uploaded it as artifact [15296715793](https://github.com/outward0561/roadlogic/actions/runs/46225197332/artifacts/15296715793).

## Unreleased — historic cross-traffic counts and offline zones

- Added the official keyless DfT count-point index and bounded Raw Counts API lookup, matched locally to OSM road reference, nearby geometry and direction. Historic hourly counts select the matching local hour and weekday where possible; old, incomplete or unmatched data falls back to the existing road-class/time model.
- Cached the DfT index and per-point raw observations in private app storage, with request bounds, refresh limits and offline fallback. No live traffic provider was added.
- Bundled simplified TfL/GLA, Bradford and Sheffield official zone boundaries and OSM-mapped CAZ/LEZ/ZEZ polygons. Added offline map outlines, a default-on local setting, and selected-route warnings without automatic avoidance or vehicle-specific charge claims.
- Added route matching and deterministic parser/matcher/estimator tests, the zone-boundary importer and source/licence documentation. Build and CI validation are pending.

## 0.1.5 — Left-hand-traffic cross-traffic avoidance

- Reverted the unmerged per-trip main-road/right-turn options and based this work on the last main-branch commit.
- Added topology-based detection for right turns out of minor roads onto busy two-way roads and straight crossings of busy roads with opposing traffic.
- Added exemptions for mapped vehicle signals, one-way roads, roundabouts, mini-roundabouts, and explicitly mapped central reservations; residential streets are not assumed busy by class alone.
- Added a local road-class/lane/time-of-week gap-wait model, optional directional live/historical volume interface, configurable detour cap, settings controls, and route comparison details.
- Added 15 deterministic cross-traffic tests plus route-selector regressions for routing, topology, exemptions, dynamic flow, detour limits, and remaining ETA. [CI run 45926494082](https://github.com/outward0561/roadlogic/actions/runs/45926494082) passed 93 JVM tests, 28 Android emulator tests, and the debug APK build.
- No live traffic-volume or congestion-charge boundary provider is configured; the existing TfL feed remains incidents/closures only.

## Unreleased — local Photon destination search

- Added a configurable Photon geocoder provider, debounced UK place/address/postcode suggestions, result selection, and retryable unavailable state.
- Persisted the Photon endpoint in DataStore; emulator default is `http://10.0.2.2:2322`.
- Added a local setup script for Photon 1.3.0 and the official British Isles dataset, without sending GPS location bias.
- Added parser and loopback HTTP tests for coordinate order, malformed features, endpoint parameters, minimum query length, request cancellation, and server failures.
- Added setup, privacy, source, and feature-status documentation.

## Unreleased — London disruption reports

- Added a replaceable `TrafficIncidentProvider` and an optional TfL Unified API implementation for TfL-listed London roads.
- Added source timestamps, freshness confidence, expiry, Open Government Licence metadata, short-lived caching, and GeoJSON route matching that requires both road IDs and geometry.
- Added an opt-in setting and privacy explanation; TfL receives route road IDs only. Route reports render in route details.
- Confirmed, sufficiently close closure reports exclude affected routes when a closure-free candidate is available. When all candidates have confirmed closures, the route remains flagged and receives a ranking penalty.
- Kept route durations as baseline Valhalla estimates because the TfL feed does not provide live speeds.
- Added parser, expiry, road-ID, geometry matching, and closure-scoring tests.

## Unreleased — Routing and lane guidance work

- Added parallel Valhalla candidate requests for Fastest, Balanced, Main Roads, Shortest, and Custom profiles.
- Added route-level highway/toll/ferry metadata, geometric duplicate filtering, routing-mode scoring, configurable local preferences, and route selection explanations.
- Added tests for time allowances, distance ranking, major-road preference, toll avoidance, geometry overlap, and reroute savings thresholds.
- Kept live-speed traffic and traffic-triggered rerouting pending; route predictions remain baseline Valhalla estimates.
- Added Valhalla lane metadata parsing, confidence classification, and a lane diagram in the navigation banner; real mapped-lane and device rendering checks remain pending.
- Added GPS speed smoothing, acceleration-aware decision timing, configurable lane preparation, stable preview/preparation/final states, and nine deterministic adaptive timing tests.

## Phase 1 and Phase 2 foundation

- Created Project Meridian Android project for RoadLogic.
- Added MapLibre map, foreground location permission flow, destination selection, and local display settings.
- Added coordinate tests, build workflow, and feature-status documentation.
- Built a debug APK and passed all three coordinate unit tests.
- Added the Valhalla 3.9.1 local Docker setup, route API adapter, alternatives, route overlay, GPS progress, visual manoeuvres, and developer replay.
- Added parser/progress fixtures and passed the live Valhalla routing integration test.
- Added a location foreground service and persistent navigation notification for screen-off guidance.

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

The public OSM map API still supplies one 0.005-degree tile around the map centre, not the full visible region or national coverage. Up to 12 downloaded tiles are retained in memory. Signals are OSM locations, not live phases. Zoom below 12 now explains why downloaded icons are hidden. Road labels no longer suppress signal icons. Public-service outages and incomplete OSM mapping remain possible.

Android instrumented regression tests exercise the actual Android parser, HTTP response handling, cache persistence, expiry, cancellation, throttling, timeouts, 429 responses and payload limits using deterministic fixtures. Existing CI now runs these on an Android 10 emulator before uploading the APK. Validation: GitHub Actions run [43279061794](https://github.com/outward0561/roadlogic/actions/runs/43279061794) passed the existing JVM unit suite, assembled the debug APK, and passed the 14-test signal regression suite on an Android 10 x86_64 emulator. The legacy SAX feature rejection was reproduced by a regression test; the replacement Android pull parser passed. The APK and test reports were uploaded. These tests use mocked HTTP responses and do not establish public-service uptime or physical-phone rendering. No physical-phone validation is claimed.

## 0.1.1 — Visible-area signal coverage

- Replaced centre-only map signal downloads with bounded visible-area, node-only queries and persistent caches.
- Added visible counts and partial-coverage messaging; zooming out now requests additional coverage.
- Retained the official small-tile fallback with a single official-hostname retry on DNS/connection failures.
- Added Android and JVM regression tests plus an opt-in live Android HTTPS check.
- Kept routing/junction scoring unchanged. No full offline navigation or live signal phase information is claimed.

## 0.1.2 — Restore signal markers on startup

- Persist the latest bounded map signal locations and coverage in private app storage.
- Restore saved markers asynchronously during startup, before a new viewport request; cached locations remain available offline for up to 30 days.
- Use an atomic, size-limited snapshot and ignore invalid or expired saved data safely.
- CI build and existing JVM/Android suites passed in run 43289259523; direct stop/restart validation on a phone remains unverified.

Validation for 0.1.1: [CI run 43283470067](https://github.com/outward0561/roadlogic/actions/runs/43283470067) passed 28 Android tests including the opt-in live HTTPS area download, and 56 JVM tests with one optional live-router skip. Debug APK uploaded; no physical-device test claimed.

## 0.1.3 — Apply traffic-light avoidance to route previews

- Recalculate the preview after junction preferences change and ask Valhalla for up to two alternatives.
- Compare mapped signal approaches with each candidate, using a bounded Overpass query and cached results.
- Consider uncertain signals conservatively when comparing alternatives. Show the outcome and estimated counts in the route details.

## 0.1.4 — Model traffic-light waits in route ETAs

- Show expected signal junctions and total signal wait for each candidate route.
- Compare adjusted ETAs within a five-minute limit on the original Valhalla times. Credit the signal time already estimated in stock Valhalla.
- Add configurable expected waits with a 15-second default, and optional local GPS learning by approach, time and weekday.

## 0.1.6 — Historic crossing flow and offline zone warnings

- Added a keyless DfT count-point index and bounded raw-count lookups, matched locally to nearby OSM roads by road number, geometry and direction.
- Cache DfT records locally and use recent matching weekday/hour surveys when available; otherwise retain the existing road-class/time estimate. This source is historical, not live.
- Bundled licensed official and OSM charging/clean-air polygons for offline map outlines and selected-route entry warnings. Zone warnings do not estimate vehicle-specific charges or change the route.
- Added source/licence documentation, a repeatable boundary-import tool, and parser, matching, freshness, and polygon tests.
- CI run 45936546988 passed 105 JVM tests and 28 Android emulator tests (zero failures/errors; one optional skip per suite), assembled the APK, and uploaded it as artifact 15170986741. Physical-device rendering and driving validation remain pending.

## 0.1.7 — Improve route junction data reliability

- Replaced route-wide bounding-box downloads with narrower route-following OSM corridors and limited crossing-road topology to those corridors.
- Send larger Overpass queries with POST to avoid URL-length failures; allow the route-specific response size separately from map signal tiles.
- Retry transient failures from the UK regional service against the public Overpass endpoint, while respecting HTTP 429 and Retry-After.
- Surface specific timeout, rate-limit, and service failure reasons in route details.
- [CI run 46223369456](https://github.com/outward0561/roadlogic/actions/runs/46223369456) passed 109 JVM tests and 28 Android emulator tests (zero failures/errors; one optional skip per suite), built the APK, and uploaded artifact 15294723449.
