# Testing

Run unit tests and build the debug APK with:

```sh
./gradlew testDebugUnitTest assembleDebug
```

The test suite covers coordinate validation, Valhalla polyline/JSON parsing, route progress, route scoring and diversity, reroute saving thresholds, adaptive lane timing, TfL record expiry and confidence, road-ID extraction, GeoJSON matching, and closure-aware route selection. `app/src/test/resources/valhalla-andorra-route.json` is a real Valhalla 3.9.1 response based on OSM data. TfL tests use deterministic fixtures and do not require network access.

To include the live router integration test, start the service documented in [backend/valhalla/README.md](backend/valhalla/README.md), then set its URL:

```sh
ROADLOGIC_TEST_VALHALLA_URL=http://127.0.0.1:8002 ./gradlew testDebugUnitTest assembleDebug
```

On 11 November 2026, the full test suite passed: 34 tests, zero failures, zero skips. The live test confirmed the local Valhalla 3.9.1 service returned candidates for the Fastest, Balanced, Main Roads, and `auto_shorter` profiles. `assembleDebug` succeeded and produced `app/build/outputs/apk/debug/app-debug.apk` (86,462,989 bytes). A manual TfL API request returned active disruption data; it was not run as part of CI.

Map rendering, permission behaviour, GPS accuracy, lane diagram rendering, screen-off service behaviour, and the opt-in TfL route report UI still require a device or emulator check. No Android device is attached to this environment. TfL feed coverage is limited to its listed London roads and is not a speed feed. The adaptive tests use deterministic simulated speeds and are not real-world routing, traffic, or safety validation.
