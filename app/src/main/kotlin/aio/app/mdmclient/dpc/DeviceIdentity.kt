package aio.app.mdmclient.dpc

import android.annotation.SuppressLint
import android.content.Context
import android.os.Build
import android.provider.Settings

/**
 * Resolves the stable identifiers the server keys devices on.
 *
 * The serial (0.19.12, 7 Dec 2026, re-enroll K1): a device keeps, forever, the serial it
 * enrolled with ([AgentConfig.enrolledSerial]). A new enrollment uses only the hardware serial
 * ([Build.getSerial], which a Device Owner may read): it no longer falls back to
 * android-<ANDROID_ID>, because a factory reset changes ANDROID_ID and the device came back
 * as a second one. With no hardware serial, enrollment waits and retries ([enrollSerial]).
 * Devices enrolled before 0.19.12 as android-… keep that serial: on the first start of this
 * version the serial the old rule gave is recorded as the enrolled one.
 */
object DeviceIdentity {

    /** The hardware serial, or null when Android won't give it (no permission yet, or a build that hides it). */
    @SuppressLint("HardwareIds")
    fun hardwareSerial(): String? {
        val hw = try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) Build.getSerial() else @Suppress("DEPRECATION") Build.SERIAL
        } catch (_: SecurityException) {
            null
        } catch (_: Exception) {
            null
        }
        return hw?.trim()?.takeIf { it.isNotEmpty() && it != Build.UNKNOWN }
    }

    /** The rule before 0.19.12: the hardware serial, else android-<ANDROID_ID>. */
    @SuppressLint("HardwareIds")
    private fun legacySerial(ctx: Context): String {
        hardwareSerial()?.let { return it }
        val androidId = Settings.Secure.getString(ctx.contentResolver, Settings.Secure.ANDROID_ID)
        return if (!androidId.isNullOrBlank()) "android-$androidId" else "unknown-${Build.MODEL}"
    }

    /**
     * The serial this device is known by: the one it enrolled with. A device with a key from
     * before 0.19.12 records the serial the old rule gives (what it enrolled with). Before
     * enrolling it is only shown (status screen, QR): the hardware serial when readable.
     */
    fun serial(ctx: Context): String {
        val config = AgentConfig.get(ctx)
        config.enrolledSerial.takeIf { it.isNotBlank() }?.let { return it }
        if (config.isConfigured) {
            val s = legacySerial(ctx)
            config.enrolledSerial = s
            return s
        }
        return legacySerial(ctx)
    }

    /** The serial to enroll with: the enrolled one, else the hardware serial; null = can't enroll yet. */
    fun enrollSerial(ctx: Context): String? {
        val config = AgentConfig.get(ctx)
        return config.enrolledSerial.takeIf { it.isNotBlank() } ?: hardwareSerial()
    }

    /** Server `build_id` field — the OS build fingerprint id. */
    fun buildId(): String = Build.DISPLAY.ifBlank { Build.ID }

    /**
     * Server `product` field (hardware category). For a generic DPC agent we report the device
     * model/product rather than the T7/kiosk categories the AOSP client used.
     */
    fun product(): String = Build.PRODUCT.ifBlank { Build.MODEL }
}
