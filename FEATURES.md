# Feature status

Status values: **Not started**, **In progress**, **Implemented, unverified**, **Tested**, **Blocked**. A feature is Tested only after its relevant checks pass.

| Feature | Status | Evidence or next step |
| --- | --- | --- |
| Android project and debug APK | Tested | The 1.0.0 build passed JVM and Android 10 and 16 emulator checks. [CI run and debug artifact](https://github.com/outward0561/roadlogic/actions/runs/46771077413) |
| Online map rendering | Implemented, unverified | Device or emulator map-load check pending |
| Foreground GPS and permission flow | Implemented, unverified | Device location check pending |
| Destination map selection and coordinates | Implemented, unverified | Map UI check pending; three coordinate unit tests pass |
| UK place, address, and postcode search through public Photon and Postcodes.io | Implemented, unverified | Provider and HTTP tests pass; on-device selection still needs validation; no local server is required |
| Dark/light/system settings | Implemented, unverified | Persistence and UI check pending |
| Map-first UI and collapsible route preview | Tested | Android 10 instrumentation verified route planning from a selected start and that the details collapse after a downward swipe. |
| Spoken GPS directions and voice selection | Tested | Unit tests cover timing, duplicate suppression and voice fallback. Android 16 verified voice settings and offline playback with the screen off and the GPS foreground service running. [Emulator results](https://github.com/outward0561/roadlogic/actions/runs/46771077413) |
| Signed private APK release | Tested | The signed 1.0.0 APK installed on Android 10 and planned a live Valhalla route between two UK postcodes. [Private release](https://github.com/outward0561/roadlogic/releases/tag/v1.0.0) |
| Valhalla HTTP routing and alternatives | Tested | Live Valhalla 3.9.1 test passed with Fastest, Balanced, Main Roads, and `auto_shorter` profiles |
| Route display, GPS progress, and simulation UI | Implemented, unverified | APK builds; device UI check pending |
| Screen-off navigation service | Implemented, unverified | Foreground location service and notification are in place; device validation pending |
| Route profiles, explainable scoring, and route diversity | Tested | Eight scorer tests and live multi-profile Valhalla integration pass |
| Traffic-aware reroute suggestions | Not started | Four-minute threshold helper exists; no live-speed detour proposals or suggestion/rejection UI |
| Valhalla lane parsing and confidence handling | Tested | Parser unit test covers mapped lanes and confirms absent data remains absent |
| Lane diagram in navigation banner | Implemented, unverified | Compiles; device rendering and real mapped-lane validation pending |
| Adaptive speed-dependent lane timing | In progress | Nine unit scenarios pass; traffic prediction, full trace replay, and device validation remain |
| TfL incident parsing, freshness and route matching | Tested | Deterministic tests cover active/expired records, freshness, road IDs, GeoJSON proximity and closure matching; live API endpoint manually returned data |
| TfL disruption route UI and closure-aware ranking | Implemented, unverified | Optional by default, limited to TfL-listed London roads; on-device rendering and live closure route scenario need validation |
| Bundled UK road-speed limits, speed-limit display and speed-bump-aware ETA | Tested | [CI run 46331234464](https://github.com/outward0561/roadlogic/actions/runs/46331234464) passed the 178 km and 197 km SE1 route replay, the missing tile fallback and the Birmingham replay on Android 10. Speed data is loaded near the route within a memory budget. Physical phone driving validation remains outstanding. |
| Live traffic speeds and traffic-aware ETA | Not started | TfL disruptions contain no live speeds; another licensed source is required |
| Visible-area signal coverage | Tested | [CI 43283470067](https://github.com/outward0561/roadlogic/actions/runs/43283470067): 28 Android tests including a real bounded area download passed; 56 JVM tests with one optional live-router skip. Coverage/caching/DNS fallback verified; physical-phone rendering remains unverified. |
| Signal delay estimates and ETA adjustment | Tested | Configurable waits, Valhalla overlap credit, candidate ranking and remaining ETA covered by tests. Replayed real Valhalla and OSM responses. [Build and test run](https://github.com/outward0561/roadlogic/actions/runs/45915936384) |
| GPS learning for signal waits | Implemented, unverified | The observation and estimation logic passed fixture tests. Validation with real driving observations is pending. |
| Avoid traffic lights in route previews | Tested | Junction matching and ranking regressions passed. A replay of live Valhalla and OSM responses selected a route with 7 estimated signal junctions instead of 13. [Android build and test run](https://github.com/outward0561/roadlogic/actions/runs/45913284733) |
| Left-hand-traffic cross-traffic avoidance and mapped roundabout preference | Tested | The Fordbridge replay offered two departure directions with zero matched difficult crossings and removes the original crossing routes from the choices. [CI run 46327405473](https://github.com/outward0561/roadlogic/actions/runs/46327405473) passed 134 JVM and 35 Android 10 emulator tests with two optional skips. Physical phone driving validation remains outstanding. |
| Bundled UK route junction data | Tested | All 719 snapshot tiles passed checksum and SQLite integrity checks. Desktop replays compared Birmingham alternatives and routes in Wales, Scotland and Northern Ireland. [CI run 46237958960](https://github.com/outward0561/roadlogic/actions/runs/46237958960) passed Android emulator coverage, corruption, outage fallback and persistence regressions; physical-phone route behaviour remains unverified. |
| Offline charging and clean-air zone outlines and route warnings | Tested | [CI run 45936546988](https://github.com/outward0561/roadlogic/actions/runs/45936546988): bundled polygons, holes, boundary matching and route-warning tests pass. No automatic avoidance or vehicle eligibility claim; Edinburgh and Portsmouth are not included. |
| Restore saved signal markers after restart | Implemented, unverified | Latest eight loaded map areas are saved to a private atomic snapshot and restored at app start. Version 0.1.2 builds in [CI run 43289259523](https://github.com/outward0561/roadlogic/actions/runs/43289259523); an on-device relaunch check remains. |
| Map signal download/cache on Android | Tested | 14 deterministic Android 10 emulator tests and debug build passed in [CI run 43279061794](https://github.com/outward0561/roadlogic/actions/runs/43279061794). Includes reproduction of the old parser failure. One bounded tile per request; public-service availability and phone rendering remain unverified. |
| Camera and road-feature alerts | Not started | Phase 7 |
| Offline maps and routing | Not started | Phase 8; neither is currently provided |
| Saved places, full search history, and offline geocoding | Not started | Recent selected destinations are available locally; full offline address search is not provided |

Public search update: Photon defaults to https://photon.komoot.io for light personal/development use; no geocoding server is required. Complete UK postcodes use Postcodes.io without a key. An optional Geoapify key can be saved in Settings. Public services have no guaranteed availability. Recent selected destinations are stored locally and shown on reopening the app. Local Photon setup is optional. Valhalla routing configuration remains unchanged. Nearby ranking, partial postcode suggestions, configurable result limits, and expanded failure/selection integration tests remain outstanding.

Routing correction: GPS is the default starting point; a late GPS fix triggers route calculation after destination selection. Alternative starting places use the existing place search. The default routing endpoint is now https://valhalla1.openstreetmap.de; saved emulator-local defaults are migrated. The public FOSSGIS demo receives route coordinates and has no availability guarantee. RoadLogic makes one ordinary costing request and can ask for up to two additional routes to check the opposite departure or a mapped left exit when crossing avoidance is enabled. Public requests are spaced by at least one second. Custom endpoints retain multi-profile routing. The reported Coventry journey returned HTTP 200 and its OSM-derived response is covered by a parser regression fixture. Phone UI validation remains pending.

Route preview panels: swipe down on either panel handle to collapse search and route details into compact headers; swipe up or tap Show panels to restore. State survives activity recreation. Navigation instructions remain visible. Debug build and unit tests pass; touch/scroll interaction needs device validation.

Navigation reliability update: inaccurate or invalid GPS fixes do not advance progress, trigger arrival, or accumulate off-route evidence. Arrival additionally requires proximity to the destination. Off-route recovery does not cancel an in-flight recalculation, uses a monotonic cooldown, and ignores errors from superseded requests. Existing routes remain available on network failure with an explicit retry button. Regression tests cover poor GPS, signal recovery, and leaving the destination; real-device validation remains pending.

Junction preferences: initial conservative implementation with bounded cached Overpass acquisition, topology-gated estimates, 15-second signal scoring, capped roundabout reward and absolute detour filtering. See JUNCTION_PREFERENCES.md for supported cases and outstanding matching/testing work. Build and deterministic selector tests pass; full feature remains in progress.

Mapped traffic-signal overlay: downloaded/cached highway=traffic_signals nodes render as traffic-light icons at zoom 12 and above. Icons show OSM locations, not live signal phases or verified route applicability. Data currently loads through route junction analysis and remains subject to its area/availability limits. Build and unit tests pass; physical-device visual validation pending.

Map signal visibility correction: viewport changes now trigger debounced, bounded Overpass acquisition before any route exists. Markers update from cached or newly downloaded OSM signal nodes, and map-pan acquisition remains limited to one Overpass request per minute. Cached data remains visible offline. Device visual validation is still pending.

Signal display follow-up: avoid the premature default-camera query, use a smaller signal-node-only Overpass request with an identifying User-Agent, and surface loading or service errors on the map. Public Overpass live check returned capacity timeout/502 in this environment, so data download is not verified here.

Signal timeout fix: map markers now use the OpenStreetMap API map endpoint for a cached 0.005° tile centered on the viewport. A live request for the Coventry tile from the supplied screenshot returned HTTP 200 and contained a traffic-signal node. This path does not depend on Overpass; route preference topology analysis still does.
