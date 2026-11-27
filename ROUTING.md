# Routing

The `RoutingEngine` interface isolates the Valhalla HTTP backend. A route request asks Valhalla for candidates from independent costing profiles: ordinary `auto`, a Balanced profile that discourages living streets and tracks, a Main Roads profile that favors highways, and `auto_shorter`. Custom mode adds a profile tuned from the user's minor-road setting. Requests run concurrently; a failed profile is skipped if another profile returns a valid route.

Valhalla summaries provide the route geometry, predicted time, distance, router cost, and route-level toll, ferry, and highway flags. Router cost is retained as metadata and is not treated as travel time. The app removes routes whose sampled geometries overlap by at least 88% within 40 metres, then sorts the remaining candidates by the selected mode. Alternatives are produced by different costing profiles and Valhalla's alternate search, not by changing labels on one route.

## Selection policy

- **Fastest:** lowest predicted travel time, with requested toll/ferry avoidance.
- **Balanced:** considers only candidates within the smaller of the configured additional minutes and percentage. Defaults are five minutes and 10%. It then adds junction-complexity and profile preference costs.
- **Main Roads Preferred:** uses the same configurable time allowance and favors the Main Roads costing profile and Valhalla's route-level `has_highway` flag.
- **Shortest:** ranks by route distance, not estimated time.
- **Custom:** applies configurable manoeuvre and minor-road penalties.

The result retains the original predicted duration. Preference penalties affect candidate ranking only; they are not added to the ETA. Each selected route carries a short reason for the ranking. Toll and ferry avoidance is sent to Valhalla as a costing preference and is also applied during candidate filtering when a clean alternative exists. It does not override legal access restrictions or make an otherwise inaccessible destination reachable.

When cross-traffic avoidance is enabled, RoadLogic separately analyses OSM road topology at each candidate route's mapped junctions. It detects right turns from minor roads onto busy two-way roads and straight crossings of busy roads with opposing legal traffic flows. It exempts movements controlled by mapped vehicle signals, one-way roads, roundabouts, mini-roundabouts, and mapped two-stage refuge points. Busy-road estimates use DfT raw survey counts when a recent count point matches the OSM road number, location, direction, route hour and weekday; otherwise they use the road-class, lane-count and local-time model. Residential streets still require a high externally measured flow before they qualify. The configured extra-time cap is absolute and uses modeled crossing waits as part of its realistic-time comparison. RoadLogic re-ranks only Valhalla's returned candidates and cannot guarantee a globally optimal route.

The default public Valhalla request uses base road speeds when signal or cross-traffic modelling is enabled. It subtracts the known generic turn allowance from a right-turn wait before adding the cross-traffic estimate. A custom endpoint may include unknown junction or traffic costs; its displayed ETA is left as supplied by that router, with crossing wait shown separately. Existing Valhalla access and turn restrictions remain authoritative. Known toll routes are not introduced over a toll-free standard route. DfT historic counts are integrated as optional scoring inputs, not live traffic speeds or ETA forecasts. Bundled zone polygons provide offline display and route warnings; they do not cause automatic avoidance. See [ROAD_ZONES.md](ROAD_ZONES.md) for coverage and limits.

When the optional TfL report setting is enabled, route planning fetches active disruptions for road IDs found in route maneuver names. A report is associated only when its TfL corridor/road ID intersects the route's road names and its GeoJSON geometry lies close to the route. Fresh, close closure reports remove affected candidates when a closure-free candidate is available. If every returned candidate intersects a confirmed closure, the app keeps the best returned option flagged and adds a ranking penalty; it does not claim that the path is safe or passable. These are planning-time reports, not continuous closure monitoring.

## Limits

The current Valhalla response does not expose complete per-segment road classes to the app. Main Roads Preferred therefore uses a profile and a route-level highway flag, which cannot distinguish every motorway, A-road, B-road, or residential segment. Living-street preference is applied to candidate generation; the app does not yet independently inspect every route edge. TfL disruption reports can flag matched incidents and closures on listed London roads, but do not provide live speeds. Traffic-based travel-time prediction, journey-time confidence, and observed junction delay are not integrated, so reliability penalty is zero and current ETAs remain Valhalla baseline estimates. No real-world ETA accuracy claim is made.

The four-minute default reroute-saving threshold is stored and a pure policy helper is tested. It is not yet used for live traffic detour suggestions. Off-route recovery recalculates after the driver leaves the current route and may fetch TfL disruptions again; a short provider cache limits repeated calls.

The local Valhalla setup is documented in [backend/valhalla/README.md](backend/valhalla/README.md). The app sends origin and destination coordinates to the configured routing server; the development default is an emulator address and debug builds allow local HTTP. Release builds require HTTPS.
