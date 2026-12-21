package aio.app.mdmclient.dpc.net

/** Why an enrollment attempt failed, in the terms the screen needs (0.19.13). */
sealed class EnrollFailure {
    object Dns : EnrollFailure()
    object Timeout : EnrollFailure()
    object Connect : EnrollFailure()
    data class Http(val code: Int) : EnrollFailure()
    data class Other(val message: String) : EnrollFailure()

    companion object {
        fun of(e: Throwable): EnrollFailure = when (e) {
            is java.net.UnknownHostException -> Dns
            is java.net.SocketTimeoutException, is java.io.InterruptedIOException -> Timeout
            is java.net.ConnectException, is java.net.NoRouteToHostException, is java.net.SocketException -> Connect
            else -> Other(e.message ?: e.javaClass.simpleName)
        }
    }
}

/**
 * The enrollment screen's words (0.19.13). Before, the raw exception showed ("Enrollment
 * failed: Unable to resolve host …: No address associated with hostname"), and it stayed up
 * through the whole back-off: a box that tried before its Wi-Fi was up read as a DNS fault for
 * minutes after the network was fine (9 Dec 2026, ADRB0AASI00006).
 */
object EnrollText {
    /** The network as the device saw it when the attempt failed. */
    data class Net(val connected: Boolean, val validated: Boolean, val name: String?)

    fun failure(f: EnrollFailure, host: String, net: Net): String {
        val networkKind = f is EnrollFailure.Dns || f is EnrollFailure.Timeout || f is EnrollFailure.Connect
        return when {
            f is EnrollFailure.Http && f.code == 401 -> "Enrollment token rejected"
            f is EnrollFailure.Http -> "Server answered ${f.code}"
            networkKind && (!net.connected || !net.validated) ->
                "Waiting for the network…" + (net.name?.let { " ($it)" } ?: "")
            f is EnrollFailure.Dns ->
                "Can't reach $host" + (net.name?.let { " on $it" } ?: "") + ". Check the Wi-Fi or try another network."
            networkKind -> "Can't reach $host right now"
            f is EnrollFailure.Other -> "Enrollment failed: ${f.message}"
            else -> "Enrollment failed"
        }
    }

    /** "Trying again in 20 s" / "… in 3 min" / "Trying again now". */
    fun retryIn(nextAtMs: Long, nowMs: Long): String {
        val s = ((nextAtMs - nowMs + 999) / 1000).coerceAtLeast(0)
        return when {
            s <= 0 -> "Trying again now"
            s < 120 -> "Trying again in $s s"
            else -> "Trying again in ${(s + 59) / 60} min"
        }
    }
}
