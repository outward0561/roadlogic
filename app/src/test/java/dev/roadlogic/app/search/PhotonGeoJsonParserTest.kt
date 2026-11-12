package dev.roadlogic.app.search

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PhotonGeoJsonParserTest {
    @Test
    fun parsesPhotonGeoJsonAndConvertsLongitudeLatitudeOrder() {
        val results = PhotonGeoJsonParser.parse(
            """{"type":"FeatureCollection","features":[{"type":"Feature","geometry":{"type":"Point","coordinates":[-1.8986,52.4895]},"properties":{"name":"Birmingham","postcode":"B1 1BB","city":"Birmingham","country":"United Kingdom"}}]}""",
        )

        assertEquals(1, results.size)
        assertEquals("Birmingham", results.single().title)
        assertEquals("B1 1BB, United Kingdom", results.single().subtitle)
        assertEquals(52.4895, results.single().coordinates.latitude, 0.00001)
        assertEquals(-1.8986, results.single().coordinates.longitude, 0.00001)
    }

    @Test
    fun usesAddressTextWhenFeatureHasNoName() {
        val results = PhotonGeoJsonParser.parse(
            """{"features":[{"geometry":{"coordinates":[-1.5,52.5]},"properties":{"housenumber":"10","street":"High Street","postcode":"CV1 1AA","city":"Coventry"}}]}""",
        )

        assertEquals("10 High Street", results.single().title)
        assertEquals("CV1 1AA, Coventry", results.single().subtitle)
    }

    @Test
    fun skipsMalformedFeaturesAndInvalidCoordinates() {
        val results = PhotonGeoJsonParser.parse(
            """{"features":[{"geometry":{"coordinates":[-1.5,52.5]},"properties":{"name":"Valid"}},{"geometry":{"coordinates":[181,52.5]},"properties":{"name":"Bad longitude"}},{"geometry":{"coordinates":[-1.5]},"properties":{"name":"Missing latitude"}},{"properties":{"name":"No geometry"}}]}""",
        )

        assertEquals(listOf("Valid"), results.map { it.title })
        assertTrue(PhotonGeoJsonParser.parse("not json").isEmpty())
        assertTrue(PhotonGeoJsonParser.parse("{} ").isEmpty())
    }

    @Test
    fun missingSubtitleStaysNull() {
        val result = PhotonGeoJsonParser.parse(
            """{"features":[{"geometry":{"coordinates":[-1.5,52.5]},"properties":{"name":"Coventry"}}]}""",
        ).single()

        assertNull(result.subtitle)
    }
}
