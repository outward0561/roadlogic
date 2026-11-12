package dev.roadlogic.app.junctions

import org.junit.Assert.*
import org.junit.Test

class SignalAreaTest {
    @Test fun viewportRatherThanCentreDeterminesCoverage() {
        val visible = OsmMapBounds(51.491, -0.145, 51.529, -0.101)
        val area = SignalArea.forBounds(visible)
        assertTrue(area.bounds.contains(visible))
        assertEquals(5149, area.south)
        assertEquals(-15, area.west)
        assertTrue(area.query.contains("node[highway=traffic_signals]"))
        assertFalse(area.query.contains("way["))
    }
    @Test fun zoomChangeAtSameCentreChangesRequest() {
        assertNotEquals(
            SignalArea.forBounds(OsmMapBounds(51.501, -0.124, 51.504, -0.121)),
            SignalArea.forBounds(OsmMapBounds(51.491, -0.134, 51.514, -0.111)),
        )
    }
    @Test fun wideViewsAreBoundedAndNotClaimedComplete() {
        val visible = OsmMapBounds(49.0, -10.0, 60.0, 2.0)
        val area = SignalArea.forBounds(visible)
        assertTrue(area.north - area.south <= 8)
        assertTrue(area.east - area.west <= 8)
        assertFalse(area.bounds.contains(visible))
    }
    @Test fun regionalProviderIsNotUsedOutsideItsCoverage() {
        assertTrue(SignalArea.forBounds(OsmMapBounds(51.5, -0.15, 51.52, -0.1)).defaultEndpoint.contains("dresel"))
        assertTrue(SignalArea.forBounds(OsmMapBounds(40.7, -74.1, 40.8, -74.0)).defaultEndpoint.contains("overpass-api.de"))
    }
}
