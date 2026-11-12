# Junction preferences — initial implementation

Valhalla remains the router. The local deployment pins 3.9.1; the public FOSSGIS deployment's version is externally managed. Existing requests ask for alternatives (currently capped at one per request). No new Valhalla costing parameter is sent. Routes unavailable from Valhalla cannot be discovered by re-ranking.

Settings default to Mild, 15 preference seconds per relevant signal node, roundabout preference enabled, and an absolute five-minute allowance (0–15 whole minutes configurable). ETA is never changed. Ranking uses ETA + 15*signals - 5*qualifying roundabouts, with the reward capped at six roundabouts and a five-second improvement threshold. The hard time filter runs before ranking against the fastest finite positive-duration closure-free returned candidate. Off preserves the original RouteScorer. Cached data is reused on rerouting.

OSM acquisition uses https://overpass-api.de/api/interpreter, configurable through the junctions repository endpoint preference. It requests highway way topology and constituent nodes within a rounded bounding box limited to 0.03 square degrees, at most once per minute, refreshes after seven days and permits cached data up to 30 days. Larger areas fall back to standard routing. Data remains in application-private files; it is OSM-derived data under ODbL, © OpenStreetMap contributors. These downloads do not enable offline Valhalla routing.

Matching requires way-node membership and proximity to actual route geometry. Signal nodes must occur on at least three matched way memberships; repeated node identities are counted once. Direction-tagged signals, pedestrian signals and insufficient approach topology are uncertain and suppress preference ranking. Roundabout rewards currently require a closed mapped way. Signals with uncertain vehicle applicability are not rewarded as signal-free junctions because uncertain routes fall back. Counts remain estimates.

## Outstanding work

This is a conservative first implementation, not the complete requested topology system. Direction-specific matching, mini-roundabouts, junction=circular classification, merging split roundabout ways, multi-head physical junction clustering, geographic indexing, regional extract import, cache eviction/atomic refresh, endpoint controls in the UI, and comprehensive acquisition/matching tests remain outstanding. Multiple stops are not supported by the existing single-leg parser. A five-second score margin is not full cross-recalculation route-identity hysteresis.

Custom pathfinding remains deferred. No verified support for a per-junction linear_cost_factors API is assumed. A later implementation must inspect the actual deployed Valhalla source and tile attributes, and may need a custom dynamic-costing build. Such changes must retain legal access, restrictions and baseline travel times. Public demo availability and alternative counts are not guaranteed. No physical-device or live Overpass validation was performed.

Map signal visibility correction: viewport changes now trigger debounced, bounded Overpass acquisition before any route exists. Markers update from cached or newly downloaded OSM signal nodes, and map-pan acquisition remains limited to one Overpass request per minute. Cached data remains visible offline. Device visual validation is still pending.

Map markers are fetched independently of route analysis from the OpenStreetMap API `/api/0.6/map` endpoint. The visible map center selects a 0.005° tile (roughly 500 m), kept below the API per-response element cap. The XML response is cached locally, requests include an identifying User-Agent and are rate-limited. Signal markers do not need Overpass. The route scorer continues to fetch road topology separately through Overpass.

## Android signal-loading correction

The map overlay now uses Android's pull parser instead of unsupported Apache SAX feature flags. Its cache and rate-limit budget are separate from Overpass route analysis. A blocked request waits asynchronously and then downloads automatically; moving to another tile cancels the obsolete HTTP call. Fresh and valid empty tiles are reused, corrupted caches are replaced, and stale data is retained for up to 30 days after download errors. HTTP Retry-After is respected and streamed downloads are capped at 8 MB.

The public OSM map API still supplies one 0.005-degree tile around the map centre, not the full visible region or national coverage. Up to 12 downloaded tiles are retained in memory. Signals are OSM locations, not live phases. Zoom below 12 now explains why downloaded icons are hidden. Road labels no longer suppress signal icons. Public-service outages and incomplete OSM mapping remain possible.

Android instrumented regression tests exercise the actual Android parser, HTTP response handling, cache persistence, expiry, cancellation, throttling, timeouts, 429 responses and payload limits using deterministic fixtures. Existing CI now runs these on an Android 10 emulator before uploading the APK. Validation: GitHub Actions run [43279061794](https://github.com/outward0561/roadlogic/actions/runs/43279061794) passed the existing JVM unit suite, assembled the debug APK, and passed the 14-test signal regression suite on an Android 10 x86_64 emulator. The legacy SAX feature rejection was reproduced by a regression test; the replacement Android pull parser passed. The APK and test reports were uploaded. These tests use mocked HTTP responses and do not establish public-service uptime or physical-phone rendering. No physical-phone validation is claimed.

## Visible map coverage in 0.1.1

Map markers now come from bounded, signal-only Overpass queries covering the visible region, rather than one centre tile. Queries round outward to 0.01° cells and cap each axis at 0.08°. The UI counts visible signal locations and explains partial coverage at wide zooms. Zoom changes at the same centre trigger a new area request. Overlapping cached responses are deduplicated by coordinates for display; these counts are not used as junction-scoring counts.

The latest eight loaded areas and their validated coordinates and coverage are saved in a size-limited atomic file inside private app storage. They restore as the app starts, before its next network request, and expire after 30 days. This preserves visible signal markers on relaunch and during temporary network outages; clearing app data removes the saved snapshot.

The prior official OSM tile loader is retained as a labelled limited fallback. Provider details and privacy are in DATA_SOURCES.md. Overpass error remarks, even in HTTP 200 responses, are rejected rather than cached as empty successful areas. Cancellation, Retry-After, expiry and bounded memory/download sizes apply to both paths. The Valhalla route selection algorithm is unchanged.
