# Junction analysis replays

These fixed Valhalla geometries and baseline times were captured on 29 November 2026 using public locations. The Birmingham fixture starts near Marston Green railway station and ends at postcode B31 2ED. Cardiff and Belfast use urban routes. Glasgow to Edinburgh is an 83 km intercity route. The responses retain only fields used in the replays. The tests run against local OSM geometry with mocked junction service responses.

Route geometry derived from © OpenStreetMap contributors. See [OpenStreetMap's data licence](https://www.openstreetmap.org/copyright).

The Fordbridge responses were recorded on 29 November 2026 between the public junction of Hadfield Way and Anstey Croft and Warwick Castle. All three ordinary candidates turn right from Hadfield Way onto Cooks Lane and from Forth Drive onto Chester Road. The additional request has a directed Valhalla `through` location about 32 metres west of the Cooks Lane junction. It turns left onto Cooks Lane and continues via roundabouts toward Chester Road. The emulator test replays both responses and checks the decision against bundled OSM junctions, speed limits and traffic calming.
