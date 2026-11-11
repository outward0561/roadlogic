# Architecture

The single `app` module currently contains the Compose UI, `AppViewModel`, `LocationRepository`, `SettingsRepository`, and MapLibre adapter. State flows from repositories through the view model to Compose. The map view is hosted in Compose through `AndroidView`, with its lifecycle forwarded from the activity.

Phase 2 will introduce a `RoutingEngine` interface and a Valhalla HTTP adapter, plus separate route progress and navigation state classes. Later provider interfaces will keep traffic, incidents, restrictions, cameras, speed limits, road features, search, and lanes independent of their data sources. External records will carry source, age, confidence, and expiry metadata. Routing preference cost will be stored separately from predicted travel time.

Initial settings use DataStore. Room will be introduced when saved places or imported geospatial records require structured storage. Location uses Android `LocationManager`, without Play Services.
