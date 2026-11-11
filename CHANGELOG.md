# Changelog

## Unreleased — Routing and lane guidance work

- Added parallel Valhalla candidate requests for Fastest, Balanced, Main Roads, Shortest, and Custom profiles.
- Added route-level highway/toll/ferry metadata, geometric duplicate filtering, routing-mode scoring, configurable local preferences, and route selection explanations.
- Added tests for time allowances, distance ranking, major-road preference, toll avoidance, geometry overlap, and reroute savings thresholds.
- Kept live traffic and traffic-triggered rerouting explicitly pending; route predictions remain baseline Valhalla estimates.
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
