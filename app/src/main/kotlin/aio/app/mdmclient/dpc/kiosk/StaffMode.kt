package aio.app.mdmclient.dpc.kiosk

import android.content.Context
import android.content.SharedPreferences
import aio.app.mdmclient.dpc.AgentConfig

/**
 * Staff mode (0.10.0), the Standard client's version of the tablets' staff exit: on a locked
 * device, holding the top-left corner for 5 seconds (or, on a TV box, the D-pad code) opens the
 * staff PIN pad; the venue's staff PIN takes the device out of the lock and opens the locked
 * app normally, with a "Back to guest mode" pill that locks it again.
 *
 * It speaks the tablets' protocol, so the server needs nothing new for it:
 *  - offline_exit.pin    the profile's exit PIN or the venue's staff PIN; kept on the device
 *                        only as a salted hash (0.18.0, [PinHash]). There is no built-in
 *                        PIN (0.18.1, [StaffPin]): with none, staff mode is disabled
 *  - offline_exit.no_pin true: no PIN applies to this device any more (drop the stored one)
 *  - offline_exit_at     reported once staff mode starts; the server answers with the lock
 *                        off and offline_exit_ack, and raises the "taken out on site" alert
 *  - kiosk_staff_mode    true while staff mode is on (the dashboard's Staff mode chip)
 *  - kiosk_relocked_at   reported after Back to guest mode until the config has the lock on
 *
 *  - kiosk_relock_minutes staff mode ends by itself after this long (0.18.0, [StaffRelock])
 *
 * Until each answer arrives a stale config could undo what staff just did, so the lock the
 * device should be in is decided here ([lockedTo]) rather than straight from the config.
 */
object StaffMode {
    private const val PREFS = "mdm_staff"
    private const val K_PIN = "pin"                // before 0.18.0: the PIN as typed (migrated, then removed)
    private const val K_PIN_HASH = "pin_hash"      // PinHash of the PIN, "" = none (until 0.18.1: the built-in PIN)
    private const val K_PIN_LEN = "pin_len"        // its length, for the pad's dots
    private const val K_PIN_V = "pin_v"            // 2: 0.18.1's upgrade (no built-in PIN) done
    private const val K_RELOCK_DEADLINE = "relock_deadline_ms" // staff mode ends then, 0 = never
    private const val K_VENUE = "venue"
    private const val K_PKG = "staff_pkg"          // host app staff mode left, "" = not in staff mode
    private const val K_EXIT_AT = "exit_at"        // epoch secs, 0 = none waiting for the server
    private const val K_RELOCK_AT = "relock_at"    // epoch secs, 0 = none waiting
    private const val K_RELOCK_PKG = "relock_pkg"
    private const val K_FAILS = "fails"
    private const val K_LOCKOUT = "lockout_until"
    private const val K_LOCK_OFF = "lock_off"      // the server says locking is switched off (0.17.3)

    /** The pad's dots when the device has no PIN (nothing to type anyway). */
    private const val NO_PIN_DOTS = 6
    private const val MAX_FAILS = 5
    private const val LOCKOUT_MS = 60_000L

    /** Called when staff mode starts or ends, so the accessibility service redraws its pill. */
    @Volatile var onChange: (() -> Unit)? = null

    private fun prefs(ctx: Context): SharedPreferences =
        ctx.createDeviceProtectedStorageContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** The PIN the server sent last in this process, so a config frame doesn't hash it again. */
    @Volatile private var lastPinSeen: String? = null

    /**
     * Before 0.18.0 the PIN was stored as typed: hash it and drop the digits. Runs on the
     * service's start and before any PIN is read; a no-op once done.
     */
    fun migratePin(ctx: Context) {
        val p = prefs(ctx)
        val plain = p.getString(K_PIN, null)
        if (plain != null) {
            val e = p.edit().remove(K_PIN)
            if (plain.isNotEmpty() && p.getString(K_PIN_HASH, "").isNullOrEmpty()) {
                e.putString(K_PIN_HASH, PinHash.hash(plain)).putInt(K_PIN_LEN, plain.length)
            }
            e.commit()
        }
        // 0.18.1: no built-in PIN. A stored "" used to mean it and now means none; a stored
        // hash of it (hashed from an older client's plain value) is dropped too, unless the
        // server has sent that PIN since this process started.
        if (p.getInt(K_PIN_V, 0) < 2) {
            val before = stored(p)
            val after = StaffPin.upgrade(before, serverSentPin = lastPinSeen != null)
            val e = p.edit().putInt(K_PIN_V, 2)
            if (after != before) e.putString(K_PIN_HASH, after.hash).putInt(K_PIN_LEN, after.length)
            e.commit()
        }
    }

    private fun stored(p: SharedPreferences) = StaffPin(p.getString(K_PIN_HASH, "")!!, p.getInt(K_PIN_LEN, 0))

    private fun pin(ctx: Context): StaffPin {
        migratePin(ctx)
        return stored(prefs(ctx))
    }

    /** Whether the device has a staff PIN at all. Without one staff mode is disabled. */
    fun hasPin(ctx: Context): Boolean = pin(ctx).isSet

    /** How many digits the staff PIN has (the pad fills that many dots, then submits). */
    fun pinLength(ctx: Context): Int = pin(ctx).length.takeIf { it > 0 } ?: NO_PIN_DOTS

    private fun pinMatches(ctx: Context, code: String): Boolean = pin(ctx).accepts(code)

    /** When staff mode ends by itself (epoch ms), 0 = never or not in staff mode. */
    fun relockDeadline(ctx: Context): Long = prefs(ctx).getLong(K_RELOCK_DEADLINE, 0)
    /** The venue whose PIN the pad wants ("" when the device has none or the server is older). */
    fun venue(ctx: Context): String = prefs(ctx).getString(K_VENUE, "")!!
    fun staffPackage(ctx: Context): String = prefs(ctx).getString(K_PKG, "")!!
    fun isOn(ctx: Context): Boolean = staffPackage(ctx).isNotEmpty()
    fun pendingExitAt(ctx: Context): Long = prefs(ctx).getLong(K_EXIT_AT, 0)
    fun pendingRelockAt(ctx: Context): Long = prefs(ctx).getLong(K_RELOCK_AT, 0)

    /**
     * The server has locking switched off (config lock_allowed false, 26 Nov 2026): the
     * device is never locked, staff mode and a re-lock it set itself are dropped, and the
     * pill, the corner and the D-pad code stay away. Before this, "Back to guest mode" kept a
     * device locked until the server said kiosk_enabled true, which a server with locking off
     * never says. Kept on the device so it holds offline and across reboots.
     */
    fun lockOff(ctx: Context): Boolean = prefs(ctx).getBoolean(K_LOCK_OFF, false)

    /** The server's lock_allowed (null when an older server doesn't send it). */
    fun applyLockAllowed(ctx: Context, allowed: Boolean?) {
        if (allowed == null) return
        val p = prefs(ctx)
        if (allowed) {
            if (p.getBoolean(K_LOCK_OFF, false)) p.edit().putBoolean(K_LOCK_OFF, false).apply()
            return
        }
        val had = isOn(ctx) || pendingRelockAt(ctx) > 0
        p.edit().putBoolean(K_LOCK_OFF, true)
            .putString(K_PKG, "").putLong(K_RELOCK_AT, 0).putString(K_RELOCK_PKG, "").putLong(K_EXIT_AT, 0)
            .putLong(K_RELOCK_DEADLINE, 0)
            .commit()
        StaffRelock.cancel(ctx)
        if (had) onChange?.invoke()
    }

    /**
     * The server's offline_exit block (the PIN, no_pin) and offline_exit_ack. A blank PIN
     * without no_pin (a server that can't open the one it has) keeps the PIN the device has;
     * with no_pin the device has none now and staff mode is disabled.
     */
    fun applyServer(ctx: Context, offlineExitPin: String?, ack: Long, kioskEnabled: Boolean?, venue: String? = null, noPin: Boolean = false) {
        val p = prefs(ctx)
        val sent = !offlineExitPin.isNullOrBlank()
        if ((sent && offlineExitPin != lastPinSeen) || (!sent && noPin)) {
            val before = pin(ctx)
            val after = StaffPin.fromServer(before, offlineExitPin, noPin)
            if (after != before) p.edit().putString(K_PIN_HASH, after.hash).putInt(K_PIN_LEN, after.length).commit()
            lastPinSeen = if (sent) offlineExitPin else null
        }
        val e = p.edit()
        if (venue != null) e.putString(K_VENUE, venue)
        if (ack > 0 && ack == p.getLong(K_EXIT_AT, 0)) e.putLong(K_EXIT_AT, 0)
        // The lock is back on at the server: the re-lock is answered.
        if (kioskEnabled == true && p.getLong(K_RELOCK_AT, 0) > 0) e.putLong(K_RELOCK_AT, 0).putString(K_RELOCK_PKG, "")
        e.apply()
        // Someone locked it again from the dashboard after the exit was answered: staff mode ends.
        if (kioskEnabled == true && isOn(ctx) && pendingExitAt(ctx) == 0L) {
            p.edit().putString(K_PKG, "").putLong(K_RELOCK_DEADLINE, 0).apply()
            StaffRelock.cancel(ctx)
            onChange?.invoke()
        }
    }

    /**
     * The app(s) the device should be locked to right now, or null for unlocked: the config's
     * lock, except while staff mode or a re-lock is still waiting for the server's answer.
     */
    fun lockedTo(ctx: Context, cfg: AgentConfig): List<String>? {
        if (lockOff(ctx)) return null
        val relock = prefs(ctx).getString(K_RELOCK_PKG, "")!!
        // Our own package stands for the browser lock (it has no app of its own to name).
        if (pendingRelockAt(ctx) > 0 && relock.isNotEmpty()) return if (relock == ctx.packageName) emptyList() else listOf(relock)
        if (isOn(ctx)) return null
        if (!cfg.kioskEnabled) return null
        val browser = cfg.kioskMode == "browser"
        if (browser) return if (cfg.kioskUrl.isNotBlank()) emptyList() else null
        val apps = (listOf(cfg.kioskPackage) + cfg.kioskExtraPackages()).filter { it.isNotBlank() }.distinct()
        return apps.ifEmpty { null }
    }

    fun isLockedOut(ctx: Context): Boolean = System.currentTimeMillis() < prefs(ctx).getLong(K_LOCKOUT, 0)
    fun lockoutRemainingMs(ctx: Context): Long = (prefs(ctx).getLong(K_LOCKOUT, 0) - System.currentTimeMillis()).coerceAtLeast(0)

    /** Checks a PIN; five wrong ones in a row wait a minute. Never true without a PIN. */
    fun verify(ctx: Context, code: String): Boolean {
        if (!hasPin(ctx)) return false // no PIN: exit is disabled, nothing to count
        if (isLockedOut(ctx)) return false
        val p = prefs(ctx)
        if (pinMatches(ctx, code)) {
            p.edit().putInt(K_FAILS, 0).apply()
            return true
        }
        val fails = p.getInt(K_FAILS, 0) + 1
        if (fails >= MAX_FAILS) {
            p.edit().putInt(K_FAILS, 0).putLong(K_LOCKOUT, System.currentTimeMillis() + LOCKOUT_MS).apply()
        } else {
            p.edit().putInt(K_FAILS, fails).apply()
        }
        return false
    }

    /**
     * The right PIN: staff mode on, remembering the app it was locked to. With a relock timer
     * (the profile's kiosk_relock_minutes) it ends by itself that many minutes from now.
     */
    fun enter(ctx: Context, hostPackage: String) {
        val minutes = AgentConfig.get(ctx).kioskRelockMinutes
        val deadline = if (minutes > 0) System.currentTimeMillis() + minutes * 60_000L else 0L
        prefs(ctx).edit()
            .putString(K_PKG, hostPackage.ifEmpty { ctx.packageName })
            .putLong(K_EXIT_AT, System.currentTimeMillis() / 1000)
            .putLong(K_RELOCK_AT, 0).putString(K_RELOCK_PKG, "")
            .putLong(K_RELOCK_DEADLINE, deadline)
            .commit()
        if (deadline > 0) StaffRelock.schedule(ctx, deadline) else StaffRelock.cancel(ctx)
        onChange?.invoke()
    }

    /** Back to guest mode: lock the app staff mode left, and say so until the server agrees. */
    fun backToGuest(ctx: Context): String {
        val pkg = staffPackage(ctx)
        StaffRelock.cancel(ctx)
        if (lockOff(ctx)) {
            // Nothing to go back to: just leave staff mode.
            prefs(ctx).edit().putString(K_PKG, "").putLong(K_EXIT_AT, 0).putLong(K_RELOCK_DEADLINE, 0).commit()
            onChange?.invoke()
            return ""
        }
        prefs(ctx).edit()
            .putString(K_PKG, "")
            .putLong(K_RELOCK_DEADLINE, 0)
            .putLong(K_RELOCK_AT, System.currentTimeMillis() / 1000)
            .putString(K_RELOCK_PKG, pkg)
            .commit()
        onChange?.invoke()
        return pkg
    }
}
