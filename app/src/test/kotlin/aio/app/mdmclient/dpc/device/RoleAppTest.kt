package aio.app.mdmclient.dpc.device

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RoleAppTest {
    @Test
    fun patternMatchesBaseAndVariants() {
        val p = "aio.app.kiosk,aio.app.kiosk.*"
        assertTrue(RoleApp.matches(p, "aio.app.kiosk"))
        assertTrue(RoleApp.matches(p, "aio.app.kiosk.uatv2"))
        assertFalse(RoleApp.matches(p, "aio.app.kioskx"))
        assertFalse(RoleApp.matches(p, "aio.app.pos"))
        assertFalse(RoleApp.matches("", "aio.app.kiosk"))
    }
}
