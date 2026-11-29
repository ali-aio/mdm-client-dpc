package aio.app.mdmclient.dpc.kiosk

import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

/**
 * The staff PIN as the device keeps it (0.18.0): a salted PBKDF2-HMAC-SHA256 hash,
 * "v1:<iterations>:<salt>:<hash>" (base64), never the digits. The PIN pad hashes what is typed
 * with the stored salt and compares.
 */
object PinHash {
    private const val ITERATIONS = 20_000
    private const val BITS = 256

    fun hash(pin: String, salt: ByteArray = newSalt(), iterations: Int = ITERATIONS): String {
        val b64 = Base64.getEncoder()
        return listOf("v1", iterations.toString(), b64.encodeToString(salt), b64.encodeToString(derive(pin, salt, iterations)))
            .joinToString(":")
    }

    /** Whether [pin] is the PIN [stored] was made from (false for a malformed value). */
    fun matches(pin: String, stored: String): Boolean {
        val parts = stored.split(':')
        if (parts.size != 4 || parts[0] != "v1") return false
        val iterations = parts[1].toIntOrNull()?.takeIf { it in 1..1_000_000 } ?: return false
        return runCatching {
            val dec = Base64.getDecoder()
            MessageDigest.isEqual(derive(pin, dec.decode(parts[2]), iterations), dec.decode(parts[3]))
        }.getOrDefault(false)
    }

    private fun derive(pin: String, salt: ByteArray, iterations: Int): ByteArray {
        val spec = PBEKeySpec(pin.toCharArray(), salt, iterations, BITS)
        try {
            return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
        }
    }

    private fun newSalt(): ByteArray = ByteArray(16).also { SecureRandom().nextBytes(it) }
}
