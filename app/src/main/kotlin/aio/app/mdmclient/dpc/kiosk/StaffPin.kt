package aio.app.mdmclient.dpc.kiosk

/**
 * The staff PIN rules, apart from storage so they can be tested (0.18.1). There is no
 * built-in PIN any more: a device has the PIN the server sent ([PinHash] of it), or none, and
 * with none the PIN pad says exit is disabled and accepts nothing (only the dashboard unlocks).
 *
 * [hash] "" = no PIN; [length] the PIN's digits, for the pad's dots (0 = none).
 */
data class StaffPin(val hash: String, val length: Int) {
    val isSet: Boolean get() = hash.isNotEmpty()

    /** Whether [code] is the PIN. Never true without one. */
    fun accepts(code: String): Boolean = isSet && code.isNotEmpty() && PinHash.matches(code, hash)

    companion object {
        val NONE = StaffPin("", 0)

        /**
         * Until 0.18.0 a device with no PIN from the server used a PIN built into the client,
         * the same on every device (and 0.18.0 kept it as a hash when an older client had it
         * stored as typed). That PIN is never a device's own: dropped on upgrade, unless the
         * server has sent it in this process. History only; nothing else uses it.
         */
        private const val LEGACY_BUILT_IN_PIN = "147147"

        /** The PIN after the upgrade to 0.18.1 (runs once). */
        fun upgrade(stored: StaffPin, serverSentPin: Boolean): StaffPin =
            if (stored.isSet && !serverSentPin && PinHash.matches(LEGACY_BUILT_IN_PIN, stored.hash)) NONE else stored

        /**
         * The PIN after the server's offline_exit: a PIN replaces the stored one (kept as is
         * when it is the same, so it isn't hashed again); no PIN with no_pin true means the
         * device has none now; no PIN without it (a server that can't read the PIN it has, or
         * an older one) keeps the stored PIN.
         */
        fun fromServer(stored: StaffPin, pin: String?, noPin: Boolean, hasher: (String) -> String = { PinHash.hash(it) }): StaffPin = when {
            !pin.isNullOrBlank() -> if (stored.accepts(pin)) stored else StaffPin(hasher(pin), pin.length)
            noPin -> NONE
            else -> stored
        }
    }
}
