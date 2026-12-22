package aio.app.mdmclient.dpc.device

import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import aio.app.mdmclient.dpc.input.MdmAccessibilityService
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
        Thread.sleep(800) // the screensaver closing
        val since = System.currentTimeMillis() - 1_000
        try {
            ctx.startActivity(launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED))
        } catch (e: Exception) {
            Log.w(TAG, "start $pkg refused: ${e.message}")
            return false to "start refused: ${e.message}"
        }
        RoleApp.invalidate()
        if (!RoleApp.hasUsageAccess(ctx) && MdmAccessibilityService.current == null) return false to "can't confirm: started $pkg, but this agent has no usage access"
        val until = SystemClock.elapsedRealtime() + WAIT_MS
        while (SystemClock.elapsedRealtime() < until) {
            Thread.sleep(EVERY_MS)
            if (MdmAccessibilityService.front() == pkg || inFront(ctx, pkg, since)) {
                RoleApp.invalidate()
                Log.i(TAG, "started $pkg")
                return true to "running $pkg"
            }
        }
        // Already in front before the start: no new event comes. RoleApp keeps the folded state
        // across its whole history (0.19.27, 21 Dec 2026: a menu board on screen read as failed).
        if (roleAppRunning(ctx, pkg)) return true to "running $pkg"
        return false to "not running after start: $pkg (${diagnose(ctx, pkg, since)})"
    }

    /** RoleApp's word on pkg: the variant in use or any variant reported running. */
    private fun roleAppRunning(ctx: Context, pkg: String): Boolean = runCatching {
        RoleApp.invalidate()
        val r = RoleApp.report(ctx) ?: return false
        if (r.optString("package") == pkg && r.optBoolean("running", false)) return true
        val vs = r.optJSONArray("variants") ?: return false
        (0 until vs.length()).any { i -> vs.optJSONObject(i)?.let { it.optString("package") == pkg && it.optBoolean("running", false) } == true }
    }.getOrDefault(false)

    /**
     * What the device looked like when a start didn't take (0.19.26): screen, lock screen, the
     * app's own events since the start, and which app was last in front. The command's answer
     * carries it, since this agent can't read the system log on most devices.
     */
    private fun diagnose(ctx: Context, pkg: String, since: Long): String = runCatching {
        val pmgr = ctx.getSystemService(Context.POWER_SERVICE) as PowerManager
        val kg = ctx.getSystemService(Context.KEYGUARD_SERVICE) as android.app.KeyguardManager
        val usm = ctx.getSystemService(UsageStatsManager::class.java)
        val events = usm?.queryEvents(since - 60_000, System.currentTimeMillis() + QUERY_AHEAD_MS)
        val e = UsageEvents.Event()
        val mine = ArrayList<String>()
        var front = ""
        while (events != null && events.hasNextEvent()) {
            events.getNextEvent(e)
            if (e.eventType == ACTIVITY_RESUMED) front = e.packageName
            if (e.packageName == pkg && e.timeStamp >= since) mine.add("${e.eventType}@${(e.timeStamp - since) / 100 / 10.0}s")
        }
        "screen ${if (pmgr.isInteractive) "on" else "off"}, ${if (kg.isKeyguardLocked) "locked" else "unlocked"}, " +
            "its events ${if (mine.isEmpty()) "none" else mine.takeLast(8).joinToString(" ")}, in front: ${front.ifEmpty { "?" }}, accessibility sees: ${MdmAccessibilityService.front() ?: if (MdmAccessibilityService.current == null) "off" else "?"}" +
            history(ctx)
    }.getOrElse { "no detail: ${it.message}" }

    /**
     * What Android's usage log says was in front over its whole window (0.19.29, 22 Dec 2026):
     * the last apps resumed and still not paused, the last few front changes, and the per-app
     * "last visible" totals. On D3 PRO terminals the POS app is on screen but never in the log;
     * this shows what the log does hold there.
     */
    private fun history(ctx: Context): String = runCatching {
        val usm = ctx.getSystemService(UsageStatsManager::class.java) ?: return ""
        val now = System.currentTimeMillis()
        val ev = usm.queryEvents(now - 10L * 24 * 3600_000, now + QUERY_AHEAD_MS) ?: return ""
        val e = UsageEvents.Event()
        val open = LinkedHashMap<String, Long>() // pkg/cls resumed and not paused since
        val last = ArrayList<String>()
        var n = 0
        while (ev.hasNextEvent()) {
            ev.getNextEvent(e)
            if (e.timeStamp > now + 60_000) continue
            n++
            val k = e.packageName + "/" + (e.className ?: "").substringAfterLast('.')
            when (e.eventType) {
                ACTIVITY_RESUMED -> { open.remove(k); open[k] = e.timeStamp; last.add("R ${e.packageName} ${ago(now, e.timeStamp)}") }
                ACTIVITY_PAUSED, ACTIVITY_STOPPED -> open.remove(k)
                15 -> last.add("screen on ${ago(now, e.timeStamp)}")
                16 -> last.add("screen off ${ago(now, e.timeStamp)}")
                26, 27 -> last.add((if (e.eventType == 27) "boot " else "shutdown ") + ago(now, e.timeStamp))
            }
        }
        val agg = usm.queryAndAggregateUsageStats(now - 10L * 24 * 3600_000, now + QUERY_AHEAD_MS)
        val vis = agg.values.map { u ->
            var t = u.lastTimeUsed
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) t = maxOf(t, u.lastTimeVisible)
            u.packageName to t
        }.filter { it.second in 1..(now + 60_000) }.sortedByDescending { it.second }.take(5)
        "; log: $n events, open now: " + open.entries.toList().takeLast(3).joinToString(", ") { "${it.key} ${ago(now, it.value)}" }.ifEmpty { "none" } +
            "; last: " + last.takeLast(6).joinToString(", ") +
            "; last visible: " + vis.joinToString(", ") { "${it.first} ${ago(now, it.second)}" }
    }.getOrElse { "; history: ${it.message}" }

    private fun ago(now: Long, t: Long): String {
        val s = (now - t) / 1000
        return when {
            s < 120 -> "${s}s"
            s < 7200 -> "${s / 60}m"
            s < 172800 -> "${s / 3600}h"
            else -> "${s / 86400}d"
        }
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

    /**
     * Wakes the device for the start, every time: a screensaver (Google TV's ambient photos on
     * a menu board) counts as "interactive", and the app then opens behind it and never comes
     * to the front (0.19.28, 22 Dec 2026, ADRB0AAMY00069). A wake-up ends the screensaver.
     */
    @Suppress("DEPRECATION")
    private fun wake(ctx: Context) {
        runCatching {
            val pmgr = ctx.getSystemService(Context.POWER_SERVICE) as PowerManager
            pmgr.newWakeLock(
                PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP or PowerManager.ON_AFTER_RELEASE,
                "aio-mdm:app-start",
            ).acquire(3_000)
        }
    }
}
