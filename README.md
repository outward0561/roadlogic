# RoadLogic — Project Meridian

RoadLogic is a privacy-focused Android navigation app under development. **Project Meridian** is its internal code name. The current foundation displays an online MapLibre map, obtains foreground location with permission, lets users select a destination by long-press or coordinates, and saves basic settings. It also requests routes from a configurable Valhalla endpoint and tracks navigation progress; device navigation remains unverified.

## Build

Install JDK 17 or newer and the Android SDK platform 36 and Build Tools 36.0.0. Set `ANDROID_HOME` to the SDK directory, then run:

```sh
./gradlew testDebugUnitTest assembleDebug
```

The debug APK is at `app/build/outputs/apk/debug/app-debug.apk` after a successful build. Install with `adb install -r app/build/outputs/apk/debug/app-debug.apk`. An internet connection is needed to render the current map. The GitHub Actions workflow runs the same build and uploads the APK as an artifact.

## Local routing development

Start Valhalla using the instructions in [backend/valhalla/README.md](backend/valhalla/README.md). In the Android emulator, the default endpoint `http://10.0.2.2:8002` reaches the host router. On a physical device, set a reachable development endpoint in Settings. Route requests send origin and destination coordinates to that endpoint. GPS navigation uses a location foreground service for screen-off operation; this still needs device validation.

## Data and privacy

Map tiles come from OpenFreeMap, using OpenStreetMap data. Map requests reveal the viewed area and network address to that provider. Location is requested only while the app is in use; saved settings stay on-device. There is no account, advertising SDK, or analytics. See [DATA_SOURCES.md](DATA_SOURCES.md) and [FEATURES.md](FEATURES.md) for current limits.
