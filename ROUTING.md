# Routing

Phase 2 now uses a replaceable `RoutingEngine` interface backed by locally hosted Valhalla. It requests route alternatives, parses Valhalla polyline6 geometry and maneuvers, displays the route, and tracks progress. Traffic is not integrated, so returned times are Valhalla baseline estimates. Phase 3 will generate distinct candidates with varied costing and route overlap limits, then score them with:

`RouteCost = PredictedTime + RoadPenalty + ManoeuvrePenalty + ComfortPenalty + ReliabilityPenalty`

Predicted journey time remains separate from preference cost. Balanced mode will initially allow the smaller of 10% or five minutes over the fastest credible route. The reroute saving threshold starts at four minutes. These are experimental defaults, not claims of real-world validation.
