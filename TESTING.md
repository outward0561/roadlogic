# Testing

Run unit tests and build the debug APK with:

```sh
./gradlew testDebugUnitTest assembleDebug
```

The test suite covers coordinate validation, Valhalla polyline/JSON parsing, route progress, route scoring and diversity, reroute saving thresholds, and adaptive lane timing. `app/src/test/resources/valhalla-andorra-route.json` is a real Valhalla 3.9.1 response based on OSM data.

To include the live router integration test, start the service documented in [backend/valhalla/README.md](backend/valhalla/README.md), then set its URL:

```sh
ROADLOGIC_TEST_VALHALLA_URL=http://127.0.0.1:8002 ./gradlew testDebugUnitTest assembleDebug
```

On 11 November 2026, the full test suite passed: 26 tests, zero failures, zero skips. The live test confirmed the local Valhalla 3.9.1 service returned candidates for the Fastest, Balanced, Main Roads, and `auto_shorter` profiles. `assembleDebug` succeeded and produced `app/build/outputs/apk/debug/app-debug.apk` (about 83 MB).

Map rendering, permission behaviour, GPS accuracy, lane diagram rendering, and screen-off service behaviour still require a device or emulator check. No Android device is attached to this environment. The adaptive tests use deterministic simulated speeds and are not real-world routing, traffic, or safety validation.
