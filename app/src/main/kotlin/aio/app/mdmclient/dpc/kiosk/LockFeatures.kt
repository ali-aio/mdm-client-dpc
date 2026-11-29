package aio.app.mdmclient.dpc.kiosk

import android.app.admin.DevicePolicyManager.LOCK_TASK_FEATURE_GLOBAL_ACTIONS
import android.app.admin.DevicePolicyManager.LOCK_TASK_FEATURE_HOME
import android.app.admin.DevicePolicyManager.LOCK_TASK_FEATURE_KEYGUARD
import android.app.admin.DevicePolicyManager.LOCK_TASK_FEATURE_NONE
import android.app.admin.DevicePolicyManager.LOCK_TASK_FEATURE_NOTIFICATIONS
import android.app.admin.DevicePolicyManager.LOCK_TASK_FEATURE_OVERVIEW
import android.app.admin.DevicePolicyManager.LOCK_TASK_FEATURE_SYSTEM_INFO
import org.json.JSONObject

/**
 * What a locked device still lets people use (0.18.0): the server's `kiosk_features` object
 * {"system_info","notifications","home","overview","global_actions","keyguard": bool}, set per
 * lock profile, as lock task feature flags. No object (an older server, or the firmware
 * client's bitmask) is the lock as it always was: everything hidden.
 */
object LockFeatures {
    private val KEYS = listOf(
        "system_info" to LOCK_TASK_FEATURE_SYSTEM_INFO,
        "notifications" to LOCK_TASK_FEATURE_NOTIFICATIONS,
        "home" to LOCK_TASK_FEATURE_HOME,
        "overview" to LOCK_TASK_FEATURE_OVERVIEW,
        "global_actions" to LOCK_TASK_FEATURE_GLOBAL_ACTIONS,
        "keyguard" to LOCK_TASK_FEATURE_KEYGUARD,
    )

    /** The flags for setLockTaskFeatures, with Android's rule: notifications and Recent apps need Home. */
    fun flags(features: JSONObject?): Int {
        if (features == null) return LOCK_TASK_FEATURE_NONE
        var f = LOCK_TASK_FEATURE_NONE
        for ((k, flag) in KEYS) if (features.optBoolean(k, false)) f = f or flag
        if (f and LOCK_TASK_FEATURE_HOME == 0) {
            f = f and (LOCK_TASK_FEATURE_NOTIFICATIONS or LOCK_TASK_FEATURE_OVERVIEW).inv()
        }
        return f
    }

    /** [flags] of the stored object ("" = none). */
    fun flags(json: String): Int =
        if (json.isBlank()) LOCK_TASK_FEATURE_NONE else flags(runCatching { JSONObject(json) }.getOrNull())

    /** The status bar stays disabled unless its info or the notification shade is allowed. */
    fun statusBarDisabled(flags: Int): Boolean =
        flags and (LOCK_TASK_FEATURE_SYSTEM_INFO or LOCK_TASK_FEATURE_NOTIFICATIONS) == 0

    /** [flags] in the server's keys, for telemetry's kiosk_features_applied. */
    fun report(flags: Int): JSONObject = JSONObject().apply {
        for ((k, flag) in KEYS) put(k, flags and flag != 0)
    }
}
