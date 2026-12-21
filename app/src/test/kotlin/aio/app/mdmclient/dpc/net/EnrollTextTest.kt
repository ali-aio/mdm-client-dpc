package aio.app.mdmclient.dpc.net

import org.junit.Assert.assertEquals
import org.junit.Test

class EnrollTextTest {
    private val host = "mdm.aioapp.com"

    @Test fun noNetworkYetIsWaiting() {
        val t = EnrollText.failure(EnrollFailure.Dns, host, EnrollText.Net(connected = false, validated = false, name = null))
        assertEquals("Waiting for the network…", t)
    }

    @Test fun notValidatedIsWaitingWithTheName() {
        val t = EnrollText.failure(EnrollFailure.Dns, host, EnrollText.Net(connected = true, validated = false, name = "AIO - Guest"))
        assertEquals("Waiting for the network… (AIO - Guest)", t)
    }

    @Test fun dnsOnAWorkingNetworkNamesIt() {
        val t = EnrollText.failure(EnrollFailure.Dns, host, EnrollText.Net(connected = true, validated = true, name = "AIO - Guest"))
        assertEquals("Can't reach mdm.aioapp.com on AIO - Guest. Check the Wi-Fi or try another network.", t)
    }

    @Test fun timeoutAndHttp() {
        val up = EnrollText.Net(connected = true, validated = true, name = null)
        assertEquals("Can't reach mdm.aioapp.com right now", EnrollText.failure(EnrollFailure.Timeout, host, up))
        assertEquals("Enrollment token rejected", EnrollText.failure(EnrollFailure.Http(401), host, up))
        assertEquals("Server answered 502", EnrollText.failure(EnrollFailure.Http(502), host, up))
    }

    @Test fun classifiesExceptions() {
        assertEquals(EnrollFailure.Dns, EnrollFailure.of(java.net.UnknownHostException("x")))
        assertEquals(EnrollFailure.Timeout, EnrollFailure.of(java.net.SocketTimeoutException("x")))
        assertEquals(EnrollFailure.Connect, EnrollFailure.of(java.net.ConnectException("x")))
    }

    @Test fun retryCountdown() {
        assertEquals("Trying again in 20 s", EnrollText.retryIn(20_000, 0))
        assertEquals("Trying again in 3 min", EnrollText.retryIn(150_000, 0))
        assertEquals("Trying again now", EnrollText.retryIn(0, 5))
    }
}
