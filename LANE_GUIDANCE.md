# Lane guidance

Lane guidance is not implemented. Planned inputs are Valhalla manoeuvre lanes and legally mapped OSM turn and connectivity data. Missing or uncertain lane evidence must fall back to general directional guidance.

Adaptive guidance will estimate time to the lane **decision point** from smoothed measured speed, speed trend, traffic, and junction complexity. Initial preparation thresholds are 45, 60, and 90 seconds for simple, normal, and complex junctions. Once displayed, diagrams remain visible until the manoeuvre or route changes. These values require simulation and road testing before any safety claim.
