# Data sources

| Source | Current use | Licence, cost and coverage |
| --- | --- | --- |
| OpenFreeMap public styles and tiles | Development map rendering | Free public instance; OSM-derived data. See [OpenFreeMap](https://openfreemap.org/) and [OSM attribution](https://www.openstreetmap.org/copyright). Online service availability is external. |
| Android device location | Current position | Local device API. No account or paid service. |
| Valhalla and OSM extract | Route calculation, route geometry, baseline time, maneuvers and available lane data | Valhalla is open source; chosen extract and OSM attribution must be documented when imported. The configured Valhalla server receives start and destination coordinates. |
| TfL Unified API | Optional route-planning disruption and closure reports | The app fetches the TfL road directory and active disruptions for route-derived road IDs that TfL lists. The endpoint responded without an API key in a manual check on 11 November 2026; production quotas and key requirements are subject to TfL policy. TfL data is published under the [Open Government Licence v3.0](https://www.nationalarchives.gov.uk/doc/open-government-licence/version/3/). Coverage is limited to listed London roads. This source does not provide live speeds. |
| OpenStreetMap | Underlying road and map data through the chosen services; Valhalla maneuvers may include lane metadata | OSM data is available under the [ODbL](https://www.openstreetmap.org/copyright); preserve attribution and verify extract and derived-data obligations for distribution. |

No live speed, historical traffic, geocoding, camera, or specialist lane provider is integrated. TfL incidents are refreshed during route planning, with a short local cache; there is no background polling. Incident records carry source, update time, confidence and expiry. Public geocoding servers must not be used for production autocomplete. Commercial traffic remains optional, pending licence and quota review. Public map tiles are not an offline map package.
