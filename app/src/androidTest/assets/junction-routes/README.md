# Junction analysis replays

These fixed Valhalla geometries and baseline times were captured on 29 November 2026 using public locations. The Birmingham fixture starts near Marston Green railway station and ends at postcode B31 2ED. Cardiff and Belfast use urban routes. Glasgow to Edinburgh is an 83 km intercity route. The responses retain only fields used in the replays. The tests run against local OSM geometry with mocked junction service responses.

Route geometry derived from © OpenStreetMap contributors. See [OpenStreetMap's data licence](https://www.openstreetmap.org/copyright).

The Fordbridge responses were recorded on 29 November 2026 between the public junction of Hadfield Way and Anstey Croft and Warwick Castle. All three ordinary candidates turn right from Hadfield Way onto Cooks Lane and from Forth Drive onto Chester Road. The additional request has a directed Valhalla `through` location about 32 metres west of the Cooks Lane junction. It turns left onto Cooks Lane and continues via roundabouts toward Chester Road. The emulator test replays both responses and checks the decision against bundled OSM junctions, speed limits and traffic calming.

The opposite-direction response was recorded on 30 November 2026 with a departure heading of 203° at the same snapped point. Valhalla leaves south along Hadfield Way. The Android test checks that both this route and the route using the left exit onto Cooks Lane stay selectable within the detour limit and that the original routes with both crossings disappear from the choices.

`hadfield-london-se1.json` records two routes from the public junction of Hadfield Way and Anstey Croft to Waterloo Station in London SE1. The routes are 178 km and 197 km. The Android test uses them to check that reading the bundled road data retains only nearby segments and that speed estimates and junction ranking finish with locally available data.
