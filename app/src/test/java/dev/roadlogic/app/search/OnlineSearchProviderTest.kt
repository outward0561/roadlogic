package dev.roadlogic.app.search

import org.junit.Assert.*
import org.junit.Test

class OnlineSearchProviderTest {
    @Test fun recognisesCompletePostcodes() {
        assertTrue(OnlineSearchProvider.isPostcode("B1 1BB"))
        assertTrue(OnlineSearchProvider.isPostcode("sw1a1aa"))
        assertFalse(OnlineSearchProvider.isPostcode("Birmingham"))
        assertFalse(OnlineSearchProvider.isPostcode("SW1"))
    }
    @Test fun parsesPostcodeCoordinates() {
        val result = PostcodeParser.parse("""{"status":200,"result":{"postcode":"B1 1BB","latitude":52.48,"longitude":-1.9}}""").single()
        assertEquals(52.48, result.coordinates.latitude, 0.001)
        assertEquals("B1 1BB", result.title)
        assertTrue(PostcodeParser.parse("""{"status":404,"result":null}""").isEmpty())
    }
    @Test fun parsesGeoapifyAndDeduplicates() {
        val feature = """{"properties":{"formatted":"10 High Street","lat":52.5,"lon":-1.5}}"""
        val results = GeoapifyParser.parse("{\"features\":[$feature,$feature]}")
        assertEquals(1, results.size)
        assertEquals("10 High Street", results.single().title)
        assertTrue(GeoapifyParser.parse("{}").isEmpty())
    }
}
