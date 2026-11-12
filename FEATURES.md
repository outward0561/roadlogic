# Feature status

Status values: **Not started**, **In progress**, **Implemented, unverified**, **Tested**, **Blocked**. A feature is Tested only after its relevant checks pass.

| Feature | Status | Evidence or next step |
| --- | --- | --- |
| Android project and debug APK | Tested | 34 tests passed, including the local Valhalla test; `assembleDebug` produced the current debug APK |
| Online map rendering | Implemented, unverified | Device or emulator map-load check pending |
| Foreground GPS and permission flow | Implemented, unverified | Device location check pending |
| Destination map selection and coordinates | Implemented, unverified | Map UI check pending; three coordinate unit tests pass |
| Dark/light/system settings | Implemented, unverified | Persistence and UI check pending |
| Valhalla HTTP routing and alternatives | Tested | Live Valhalla 3.9.1 test passed with Fastest, Balanced, Main Roads, and `auto_shorter` profiles |
| Route display, GPS progress, and simulation UI | Implemented, unverified | APK builds; device UI check pending |
| Screen-off navigation service | Implemented, unverified | Foreground location service and notification are in place; device validation pending |
| Route profiles, explainable scoring, and route diversity | Tested | Eight scorer tests and live multi-profile Valhalla integration pass |
| Traffic-aware reroute suggestions | Not started | Four-minute threshold helper exists; no live-speed detour proposals or suggestion/rejection UI |
| Valhalla lane parsing and confidence handling | Tested | Parser unit test covers mapped lanes and confirms absent data remains absent |
| Lane diagram in navigation banner | Implemented, unverified | Compiles; device rendering and real mapped-lane validation pending |
| Adaptive speed-dependent lane timing | In progress | Nine unit scenarios pass; traffic prediction, full trace replay, and device validation remain |
| TfL incident parsing, freshness and route matching | Tested | Deterministic tests cover active/expired records, freshness, road IDs, GeoJSON proximity and closure matching; live API endpoint manually returned data |
| TfL disruption route UI and closure-aware ranking | Implemented, unverified | Optional by default, limited to TfL-listed London roads; on-device rendering and live closure route scenario need validation |
| Live traffic speeds and speed-based ETA | Not started | TfL disruptions contain no live speeds; another licensed source is required |
| Camera and road-feature alerts | Not started | Phase 7 |
| Offline maps and routing | Not started | Phase 8; neither is currently provided |
| Address search and saved places | Not started | Phase 8 |
