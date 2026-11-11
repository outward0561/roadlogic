# Roadmap

1. Complete and verify Phase 1 on Android: map, permission, location, destination, settings, tests, and APK.
2. Complete Phase 2 by validating the route UI and screen-off service on-device. Valhalla import/start, routing adapter, alternatives, route overlay, progress, ETA, off-route recalculation, developer replay, and a location foreground service are implemented.
3. Implemented and tested: generate candidates from independent Valhalla costing profiles, filter highly overlapping routes, persist route preferences, explain route scores, and test reroute saving policy. Traffic-triggered detour suggestions remain tied to Phase 6 data integration.
4. In progress: parse Valhalla lane arrays, confidence, destinations, and render lane diagrams. Verified UK coverage and multi-junction lane connectivity remain to be added.
5. In progress: speed smoothing, trend-aware decision-time estimates, complexity adjustments, stable preview/preparation/final states, settings, and deterministic tests are in place. Traffic forecasts, complete route-trace simulations, motorway split detection, and device testing remain.
6. Integrate licensed traffic and restrictions where access is available.
7. Add OSM camera and traffic-calming imports and alerts.
8. Add properly licensed offline packages, investigate on-device routing, and build local search and saved journeys.
9. Complete accessibility, performance, privacy, release, and installation work. Assess Android Auto separately.
