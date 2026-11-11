package dev.roadlogic.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CoordinatesTest {
    @Test fun acceptsValidSignedCoordinates() {
        assertEquals(Coordinates(52.4862, -1.8904), Coordinates.parse(" 52.4862 ", " -1.8904 "))
    }

    @Test fun rejectsInvalidAndNonFiniteCoordinates() {
        assertNull(Coordinates.parse("91", "0"))
        assertNull(Coordinates.parse("0", "-181"))
        assertNull(Coordinates.parse("NaN", "0"))
        assertNull(Coordinates.parse("", "0"))
    }

    @Test fun formatsUsingStableDecimalSeparator() {
        assertEquals("52.48620, -1.89040", Coordinates(52.4862, -1.8904).display())
    }
}
