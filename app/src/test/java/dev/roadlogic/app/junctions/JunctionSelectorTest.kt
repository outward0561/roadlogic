package dev.roadlogic.app.junctions
import dev.roadlogic.app.Coordinates
import dev.roadlogic.app.routing.RoutePlan
import org.junit.Assert.*
import org.junit.Test
class JunctionSelectorTest {
    private fun route(id: String, time: Double) = RoutePlan(id,listOf(Coordinates(52.0,0.0),Coordinates(52.01,0.0)),emptyList(),1000.0,time)
    @Test fun enforcesHardDetourAndKeepsRealEta() {
        val routes=listOf(route("base",1200.0),route("better",1260.0),route("tooSlow",1560.0))
        val counts=mapOf("base" to JunctionAnalysis(12,0),"better" to JunctionAnalysis(2,0),"tooSlow" to JunctionAnalysis(0,0))
        val ranked=JunctionSelector.rank(routes,counts,JunctionSettings())
        assertEquals("better",ranked.first().id)
        assertEquals(1260.0,ranked.first().durationSeconds,0.0)
        assertFalse(ranked.any { it.id=="tooSlow" })
    }
    @Test fun offAndMissingDataKeepOriginalRoutes() {
        val routes=listOf(route("base",1200.0),route("other",1300.0))
        assertEquals(routes,JunctionSelector.rank(routes,emptyMap(),JunctionSettings()))
        assertEquals(routes,JunctionSelector.rank(routes,emptyMap(),JunctionSettings(enabled=false)))
    }
    @Test fun fourMinuteDetourDoesNotBeat135SecondPenaltySaving() {
        val routes=listOf(route("base",1200.0),route("other",1440.0))
        assertEquals("base",JunctionSelector.rank(routes,mapOf("base" to JunctionAnalysis(12,0),"other" to JunctionAnalysis(3,0)),JunctionSettings()).first().id)
    }
}
