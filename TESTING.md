# Testing

Run `./gradlew testDebugUnitTest assembleDebug`. Unit tests cover coordinate validation, Valhalla polyline/JSON parsing, and route progress calculations. `app/src/test/resources/valhalla-andorra-route.json` is a real Valhalla 3.9.1 response derived from OSM data and retained as a parser fixture.

On 11 November 2026, the final Phase 2 source passed `testDebugUnitTest assembleDebug`: 11 tests passed with zero failures, including a live integration test against the local Valhalla 3.9.1 container. The debug APK exists at `app/build/outputs/apk/debug/app-debug.apk` (83 MB). Device map interaction, GPS behaviour, and screen-off service behaviour remain unverified because this environment has no emulator.

To run the live routing integration test, start the local Valhalla service as documented in `backend/valhalla/README.md`, then run `ROADLOGIC_TEST_VALHALLA_URL=http://127.0.0.1:8002 ./gradlew testDebugUnitTest --tests dev.roadlogic.app.routing.ValhallaLiveTest`.

Map rendering, permission behaviour, and location accuracy require a device or emulator check; compilation alone does not establish them. Later milestones will add deterministic route traces and UK road fixtures. Simulated results will not be described as road validation.
