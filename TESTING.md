# Testing

Run `./gradlew testDebugUnitTest assembleDebug`. `CoordinatesTest` covers valid, invalid, non-finite, and formatted coordinate input.

On 11 November 2026, the final Phase 1 source passed `testDebugUnitTest assembleDebug` with three unit tests and zero failures. The APK exists at `app/build/outputs/apk/debug/app-debug.apk` (81 MB). `git diff --check` also passed.

Map rendering, permission behaviour, and location accuracy require a device or emulator check; compilation alone does not establish them. Later milestones will add deterministic route traces and UK road fixtures. Simulated results will not be described as road validation.
