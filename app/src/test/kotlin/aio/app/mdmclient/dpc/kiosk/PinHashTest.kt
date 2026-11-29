package aio.app.mdmclient.dpc.kiosk

import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PinHashTest {
    @Test fun matchesOnlyItsPin() {
        val h = PinHash.hash("2580")
        assertFalse(h.contains("2580"))
        assertTrue(PinHash.matches("2580", h))
        assertFalse(PinHash.matches("2581", h))
        assertFalse(PinHash.matches("", h))
    }

    @Test fun saltedPerHash() {
        assertNotEquals(PinHash.hash("482913"), PinHash.hash("482913"))
    }

    @Test fun malformedNeverMatches() {
        for (bad in listOf("", "2580", "v1:x:y:z", "v2:1000:AAAA:AAAA", "v1:1000:!!:??")) {
            assertFalse(bad, PinHash.matches("2580", bad))
        }
    }
}
