# Roadmap

1. Implemented: map, permission, location, destination, settings, tests, and a debug APK. Device validation remains.
2. Implemented: Valhalla routing, alternatives, route overlay, progress, ETA, off-route recalculation, developer replay, and a location foreground service. Route UI and screen-off behaviour still need device validation.
3. Implemented and tested: generate candidates from independent Valhalla costing profiles, filter highly overlapping routes, persist route preferences, explain route scores, and test reroute saving policy. Live-speed detour suggestions still need a suitable feed and the proposal/rejection flow.
4. In progress: parse Valhalla lane arrays, confidence, destinations, and render lane diagrams. Verified UK coverage and multi-junction lane connectivity remain to be added.
5. In progress: speed smoothing, trend-aware decision-time estimates, complexity adjustments, stable preview/preparation/final states, settings, and deterministic tests are in place. Traffic forecasts, complete route-trace simulations, motorway split detection, and device testing remain.
6. In progress: provider interface and opt-in TfL London disruption/closure feed, freshness and geometric matching, closure-aware route scoring, and UI are implemented. Parser/matcher/scorer tests pass. TfL has no live speed feed; other licensed speed sources, traffic-based ETA and detour proposals remain.
7. Add OSM camera and traffic-calming imports and alerts.
8. Public Photon and Postcodes.io place search are implemented; no local geocoding server is required. Validate selection on-device. Add properly licensed offline packages, investigate on-device routing, saved places, and optional search history.
9. Complete accessibility, performance, privacy, release, and installation work. Assess Android Auto separately.

Junction preferences: initial conservative implementation with bounded cached Overpass acquisition, topology-gated estimates, 15-second signal scoring, capped roundabout reward and absolute detour filtering. See JUNCTION_PREFERENCES.md for supported cases and outstanding matching/testing work. Build and deterministic selector tests pass; full feature remains in progress.

Cross-traffic avoidance: OSM topology matching, configurable detour cap, DfT historical raw-count matching, and the version 0.1.8 route-query retry/cooldown changes are tested in [CI run 46225197332](https://github.com/outward0561/roadlogic/actions/runs/46225197332). Version 0.1.9 compacts route query corridors, filters irrelevant topology, and extends bounded request timeouts; CI validation is pending. Offline charging/clean-air zone outlines and route warnings are bundled and tested. Live traffic speeds, automatic zone avoidance, vehicle charge eligibility, Edinburgh/Portsmouth zone coverage, driving-side detection and on-device overlay validation remain outstanding.
