# Feature status

Status values: **Not started**, **In progress**, **Implemented, unverified**, **Tested**, **Blocked**. A feature is Tested only after its relevant checks pass.

| Feature | Status | Evidence or next step |
| --- | --- | --- |
| Android project and debug APK | Tested | `testDebugUnitTest` and `assembleDebug` passed; APK exists |
| Online map rendering | Implemented, unverified | Device or emulator map-load check pending |
| Foreground GPS and permission flow | Implemented, unverified | Device location check pending |
| Destination map selection and coordinates | Implemented, unverified | Map UI check pending; three coordinate unit tests pass |
| Dark/light/system settings | Implemented, unverified | Persistence and UI check pending |
| Valhalla HTTP routing and alternatives | Tested | Passed live request against Valhalla 3.9.1 and a real OSM extract |
| Route display, GPS progress, and simulation UI | Implemented, unverified | APK builds; device UI check pending |
| Screen-off navigation service | Implemented, unverified | Foreground location service and notification are in place; device validation pending |
| Intelligent routing and rerouting | Not started | Phase 3 |
| Lane and adaptive guidance | Not started | Phases 4–5 |
| Live traffic | Not started | Phase 6; provider access and licence review required |
| Camera and road-feature alerts | Not started | Phase 7 |
| Offline maps and routing | Not started | Phase 8; neither is currently provided |
| Address search and saved places | Not started | Phase 8 |
