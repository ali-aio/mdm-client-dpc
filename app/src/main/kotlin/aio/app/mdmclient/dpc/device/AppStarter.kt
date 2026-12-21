package aio.app.mdmclient.dpc.device

import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log

/**
 * Start an app and say whether it came up (the server's app_start, 0.19.25: Fix on the
 * dashboard's Problems page starts a role app that isn't running).
 *
 * The firmware client does this with a system shell (monkey, then pidof). This agent's shell is
 * an ordinary app's, so it can't; but a Device Owner may start activities from the background
 * (Android exempts it from the background-launch limits), so it opens the app's launcher entry
 * itself. Whether the app is in front is read the way RoleApp reads "running": the usage event
 * stream (the GET_USAGE_STATS appop from tools/enroll-adb.sh). Without that appop the start is
 * sent but can't be confirmed, and the answer says so.
 *
 * The answer's last word is what the server reads: "running <pkg>" when it is in front.
 */
object AppStarter {
    private const val TAG = "AppStarter"
    private const val WAIT_MS = 10_000L
    private const val EVERY_MS = 700L
    // Queries end far ahead, as RoleApp's do: a box on a stale clock that jumped forward keeps
    // its current usage bucket "in the future".
    private const val QUERY_AHEAD_MS = 5L * 365 * 24 * 60 * 60 * 1000
    private const val ACTIVITY_RESUMED = 1
    private const val ACTIVITY_PAUSED = 2
    private const val ACTIVITY_STOPPED = 23

    /** Starts pkg and waits for it to be in front: (true, "running pkg") or (false, why). */
    fun start(ctx: Context, pkg: String): Pair<Boolean, String> {
        val pm = ctx.packageManager
        val installed = runCatching { pm.getPackageInfo(pkg, 0); true }.getOrDefault(false)
        if (!installed) return false to "not installed: $pkg"
        val launch = pm.getLaunchIntentForPackage(pkg) ?: pm.getLeanbackLaunchIntentForPackage(pkg)
            ?: return false to "no launcher entry: $pkg"
        wake(ctx)
        val since = System.currentTimeMillis() - 1_000
        try {
            ctx.startActivity(launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED))
        } catch (e: Exception) {
            Log.w(TAG, "start $pkg refused: ${e.message}")
            return false to "start refused: ${e.message}"
        }
        RoleApp.invalidate()
        if (!RoleApp.hasUsageAccess(ctx)) return false to "can't confirm: started $pkg, but this agent has no usage access"
        val until = SystemClock.elapsedRealtime() + WAIT_MS
        while (SystemClock.elapsedRealtime() < until) {
            Thread.sleep(EVERY_MS)
            if (inFront(ctx, pkg, since)) {
                RoleApp.invalidate()
                Log.i(TAG, "started $pkg")
                return true to "running $pkg"
            }
        }
        return false to "not running after start: $pkg"
    }

    /** pkg has an activity resumed since `since` and not paused or stopped after it. */
    private fun inFront(ctx: Context, pkg: String, since: Long): Boolean = runCatching {
        val usm = ctx.getSystemService(UsageStatsManager::class.java) ?: return false
        val events = usm.queryEvents(since, System.currentTimeMillis() + QUERY_AHEAD_MS) ?: return false
        val e = UsageEvents.Event()
        val resumed = HashSet<String>()
        while (events.hasNextEvent()) {
            events.getNextEvent(e)
            if (e.packageName != pkg) continue
            when (e.eventType) {
                ACTIVITY_RESUMED -> resumed.add(e.className ?: "")
                ACTIVITY_PAUSED, ACTIVITY_STOPPED -> resumed.remove(e.className ?: "")
            }
        }
        resumed.isNotEmpty()
    }.getOrDefault(false)

    /** Turns the screen on for the start (a board whose screen went off still shows the app after). */
    @Suppress("DEPRECATION")
    private fun wake(ctx: Context) {
        runCatching {
            val pmgr = ctx.getSystemService(Context.POWER_SERVICE) as PowerManager
            if (pmgr.isInteractive) return
            pmgr.newWakeLock(
                PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP or PowerManager.ON_AFTER_RELEASE,
                "aio-mdm:app-start",
            ).acquire(3_000)
        }
    }
}
