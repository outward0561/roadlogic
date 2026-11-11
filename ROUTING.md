# Routing

Routing is not yet implemented. Phase 2 will use a replaceable routing interface backed by locally hosted Valhalla. Phase 3 will generate distinct candidates with varied costing and route overlap limits, then score them with:

`RouteCost = PredictedTime + RoadPenalty + ManoeuvrePenalty + ComfortPenalty + ReliabilityPenalty`

Predicted journey time remains separate from preference cost. Balanced mode will initially allow the smaller of 10% or five minutes over the fastest credible route. The reroute saving threshold starts at four minutes. These are experimental defaults, not claims of real-world validation.
