package aio.app.mdmclient.dpc.kiosk

import android.app.admin.DevicePolicyManager.LOCK_TASK_FEATURE_GLOBAL_ACTIONS
import android.app.admin.DevicePolicyManager.LOCK_TASK_FEATURE_HOME
import android.app.admin.DevicePolicyManager.LOCK_TASK_FEATURE_KEYGUARD
import android.app.admin.DevicePolicyManager.LOCK_TASK_FEATURE_NONE
import android.app.admin.DevicePolicyManager.LOCK_TASK_FEATURE_NOTIFICATIONS
import android.app.admin.DevicePolicyManager.LOCK_TASK_FEATURE_OVERVIEW
import android.app.admin.DevicePolicyManager.LOCK_TASK_FEATURE_SYSTEM_INFO
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LockFeaturesTest {
    @Test fun absentIsEverythingHidden() {
        assertEquals(LOCK_TASK_FEATURE_NONE, LockFeatures.flags(""))
        assertEquals(LOCK_TASK_FEATURE_NONE, LockFeatures.flags(null as JSONObject?))
        assertEquals(LOCK_TASK_FEATURE_NONE, LockFeatures.flags("not json"))
        assertTrue(LockFeatures.statusBarDisabled(LOCK_TASK_FEATURE_NONE))
    }

    @Test fun notificationsAndOverviewNeedHome() {
        val f = LockFeatures.flags("""{"notifications":true,"overview":true,"system_info":true,"keyguard":true}""")
        assertEquals(LOCK_TASK_FEATURE_SYSTEM_INFO or LOCK_TASK_FEATURE_KEYGUARD, f)
        val all = LockFeatures.flags("""{"system_info":true,"notifications":true,"home":true,"overview":true,"global_actions":true,"keyguard":true}""")
        assertEquals(
            LOCK_TASK_FEATURE_SYSTEM_INFO or LOCK_TASK_FEATURE_NOTIFICATIONS or LOCK_TASK_FEATURE_HOME or
                LOCK_TASK_FEATURE_OVERVIEW or LOCK_TASK_FEATURE_GLOBAL_ACTIONS or LOCK_TASK_FEATURE_KEYGUARD,
            all,
        )
    }

    @Test fun statusBarOnlyForInfoOrNotifications() {
        assertTrue(LockFeatures.statusBarDisabled(LOCK_TASK_FEATURE_HOME or LOCK_TASK_FEATURE_GLOBAL_ACTIONS))
        assertFalse(LockFeatures.statusBarDisabled(LOCK_TASK_FEATURE_SYSTEM_INFO))
        assertFalse(LockFeatures.statusBarDisabled(LOCK_TASK_FEATURE_HOME or LOCK_TASK_FEATURE_NOTIFICATIONS))
    }

    @Test fun reportUsesTheServersKeys() {
        val r = LockFeatures.report(LOCK_TASK_FEATURE_HOME or LOCK_TASK_FEATURE_OVERVIEW)
        assertTrue(r.getBoolean("home"))
        assertTrue(r.getBoolean("overview"))
        for (k in listOf("system_info", "notifications", "global_actions", "keyguard")) assertFalse(k, r.getBoolean(k))
    }
}
