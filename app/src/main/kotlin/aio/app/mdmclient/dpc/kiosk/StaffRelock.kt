package aio.app.mdmclient.dpc.kiosk

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import aio.app.mdmclient.dpc.AgentConfig
import aio.app.mdmclient.dpc.DeviceOwner
import aio.app.mdmclient.dpc.device.KioskManager

/**
 * Staff mode that ends by itself (0.18.0): the lock profile's kiosk_relock_minutes, counted
 * from the moment staff mode starts. The deadline is kept with staff mode ([StaffMode]) so it
 * survives the process and a reboot; an alarm fires at it, and the service's lock guard
 * checks it on every tick too (an alarm can come late, and a reboot clears it).
 */
object StaffRelock {
    private const val TAG = "StaffRelock"

    private fun pending(ctx: Context): PendingIntent = PendingIntent.getBroadcast(
        ctx, 0, Intent(ctx, StaffRelockReceiver::class.java),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    fun schedule(ctx: Context, atMs: Long) {
        val am = ctx.getSystemService(AlarmManager::class.java) ?: return
        runCatching {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || am.canScheduleExactAlarms()) {
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, atMs, pending(ctx))
            } else {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, atMs, pending(ctx))
            }
        }.onFailure { Log.w(TAG, "alarm: ${it.message}") }
    }

    fun cancel(ctx: Context) {
        runCatching { ctx.getSystemService(AlarmManager::class.java)?.cancel(pending(ctx)) }
    }

    /** After a restart: the alarm again for a deadline still ahead (a reboot drops alarms). */
    fun restore(ctx: Context) {
        val at = StaffMode.relockDeadline(ctx)
        if (at > 0 && StaffMode.isOn(ctx) && at > System.currentTimeMillis()) schedule(ctx, at)
    }

    /** Staff mode past its deadline goes back to guest mode. Reports whether it did. */
    fun checkDue(ctx: Context): Boolean {
        val at = StaffMode.relockDeadline(ctx)
        if (at <= 0 || !StaffMode.isOn(ctx) || System.currentTimeMillis() < at) return false
        Log.i(TAG, "staff mode time is up: back to guest mode")
        StaffMode.backToGuest(ctx)
        KioskManager(ctx, DeviceOwner(ctx)).apply(AgentConfig.get(ctx))
        return true
    }
}

/** The relock alarm (see [StaffRelock]). */
class StaffRelockReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        StaffRelock.checkDue(context)
    }
}
