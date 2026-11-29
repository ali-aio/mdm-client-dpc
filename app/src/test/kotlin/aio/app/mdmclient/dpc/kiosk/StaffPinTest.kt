package aio.app.mdmclient.dpc.kiosk

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** 0.18.1: no built-in staff PIN. */
class StaffPinTest {
    // The PIN every client had built in until 0.18.0.
    private val oldBuiltIn = "147147"

    @Test fun noPinAcceptsNothing() {
        val none = StaffPin.NONE
        assertFalse(none.isSet)
        for (code in listOf("", oldBuiltIn, "0000", "2580")) assertFalse(code, none.accepts(code))
        // A stored "" (0.18.0's way of saying "the built-in PIN") is no PIN now.
        assertFalse(StaffPin("", 6).accepts(oldBuiltIn))
    }

    @Test fun realPinAcceptsOnlyItself() {
        val pin = StaffPin(PinHash.hash("482913"), 6)
        assertTrue(pin.accepts("482913"))
        assertFalse(pin.accepts(oldBuiltIn))
        assertFalse(pin.accepts(""))
    }

    @Test fun upgradeDropsOnlyTheOldBuiltInPin() {
        val old = StaffPin(PinHash.hash(oldBuiltIn), 6)
        assertEquals(StaffPin.NONE, StaffPin.upgrade(old, serverSentPin = false))
        // The server sent it in this process: it is the device's PIN now, kept.
        assertSame(old, StaffPin.upgrade(old, serverSentPin = true))
        val real = StaffPin(PinHash.hash("482913"), 6)
        assertSame(real, StaffPin.upgrade(real, serverSentPin = false))
        assertSame(StaffPin.NONE, StaffPin.upgrade(StaffPin.NONE, serverSentPin = false))
    }

    @Test fun serverPinReplacesOrKeeps() {
        val real = StaffPin(PinHash.hash("482913"), 6)
        // Same PIN: kept as is (not hashed again).
        assertSame(real, StaffPin.fromServer(real, "482913", noPin = false) { error("hashed again") })
        val next = StaffPin.fromServer(real, "13579", noPin = false)
        assertTrue(next.accepts("13579") && !next.accepts("482913") && next.length == 5)
        val first = StaffPin.fromServer(StaffPin.NONE, "2580", noPin = false)
        assertTrue(first.accepts("2580"))
    }

    @Test fun emptyServerPinKeepsOnlyARealPin() {
        val real = StaffPin(PinHash.hash("482913"), 6)
        // No PIN without no_pin (a server that can't read its PIN, or an older one): keep it.
        assertSame(real, StaffPin.fromServer(real, "", noPin = false))
        assertSame(real, StaffPin.fromServer(real, null, noPin = false))
        // Nothing stored: still nothing, never a built-in PIN.
        assertFalse(StaffPin.fromServer(StaffPin.NONE, "", noPin = false).isSet)
        // no_pin: no PIN applies any more, the stored one goes.
        assertEquals(StaffPin.NONE, StaffPin.fromServer(real, "", noPin = true))
        assertEquals(StaffPin.NONE, StaffPin.fromServer(real, null, noPin = true))
    }
}
