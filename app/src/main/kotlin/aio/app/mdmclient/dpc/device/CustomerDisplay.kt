package aio.app.mdmclient.dpc.device

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.hardware.display.DisplayManager
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Parcel
import android.os.SystemClock
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The customer-facing display a Sunmi POS (D3 Pro) drives over USB, for inventory: which
 * display (its own serial) sits on which POS, and whether it is connected.
 *
 * Sunmi's "Customer Display and NFC Settings" app (`com.sunmi.usbscreen`) owns the link and
 * keeps a DeviceInfo per connected display (sn, model, screen size, firmware…). Its bound
 * service is exported without a permission; transaction 1 of `IUsbScreenInterface` is
 * `getDisplayInfo()`, which answers that list as a JSON string. Undocumented, so every step
 * is best-effort: no Sunmi app, a refused bind or a changed interface just means no answer.
 *
 * Binding is asynchronous and telemetry is built synchronously, so [attach] reports the last
 * answer and starts a refresh at most every [REFRESH_MS]; the next check-in carries it.
 */
object CustomerDisplay {

    private const val TAG = "CustomerDisplay"
    private const val PKG = "com.sunmi.usbscreen"
    private const val ACTION = "com.sunmi.usbscreen.IUsbScreenInterface"
    private const val DESCRIPTOR = "com.sunmi.usbscreen.IUsbScreenInterface"
    private const val TX_GET_DISPLAY_INFO = IBinder.FIRST_CALL_TRANSACTION // 1
    private const val REFRESH_MS = 5 * 60_000L
    private const val MAX_RAW = 4000
    private const val ANDROID_PREFIX = "Sunmi-USBDisplay-"
    private const val PREFS = "customer_display"

    @Volatile private var lastRaw: String? = null
    @Volatile private var lastError: String? = null
    @Volatile private var lastAt = 0L
    private val busy = AtomicBoolean(false)

    /** Adds `customer_display` to the check-in when this device has Sunmi's display app. */
    fun attach(ctx: Context, extra: JSONObject) {
        val app = runCatching { ctx.packageManager.getPackageInfo(PKG, 0) }.getOrNull() ?: return
        val now = SystemClock.elapsedRealtime()
        // A bind that never connected must not block every later refresh.
        if (busy.get() && now - lastAt > 60_000L) busy.set(false)
        if (lastAt == 0L || now - lastAt > REFRESH_MS) refresh(ctx.applicationContext)
        val out = JSONObject()
        out.put("source", "sunmi_usbscreen")
        out.put("app_version", app.versionName ?: JSONObject.NULL)
        val android = runCatching { androidDisplays(ctx) }.getOrNull() ?: JSONArray()
        out.put("android_displays", android)
        val raw = lastRaw
        // Sunmi's answer: a JSON list, or "" when nothing is plugged in.
        var displays: JSONArray? = null
        if (raw != null) {
            displays = if (raw.isBlank()) JSONArray() else runCatching { slim(JSONArray(raw)) }.getOrNull()
            if (displays == null) out.put("raw", if (raw.length > MAX_RAW) raw.substring(0, MAX_RAW) else raw)
            out.put("read_ago_s", (now - lastAt) / 1000)
        }
        // Backup: Android names the presentation display after the screen's serial.
        if (displays == null || displays.length() == 0) {
            val fromAndroid = JSONArray()
            for (i in 0 until android.length()) {
                val n = android.optJSONObject(i)?.optString("name").orEmpty()
                if (n.startsWith(ANDROID_PREFIX)) {
                    val a = android.getJSONObject(i)
                    fromAndroid.put(JSONObject().put("sn", n.removePrefix(ANDROID_PREFIX))
                        .put("width", a.optInt("w")).put("height", a.optInt("h")).put("from", "android"))
                }
            }
            // Use it when it names a screen, or when Sunmi's app could not be asked at all.
            if (fromAndroid.length() > 0 || (displays == null && lastError != null)) displays = fromAndroid
        }
        if (displays != null) {
            out.put("displays", displays)
            out.put("connected", displays.length() > 0)
            if (displays.length() > 0) remember(ctx, displays.getJSONObject(0))
        }
        recall(ctx)?.let { out.put("last", it) }
        lastError?.let { out.put("error", it) }
        extra.put("customer_display", out)
    }

    @Volatile private var watching: DisplayManager.DisplayListener? = null

    /**
     * Report a plug-in or unplug at once instead of at the next 5-minute read: Android says
     * the moment a display comes or goes, so ask Sunmi's app again (a beat later, it needs
     * a moment to notice too) and hand the answer to [push], which sends a telemetry frame.
     * A second read 10 s on catches Sunmi's app being slower than Android.
     */
    fun watch(ctx: Context, push: () -> Unit) {
        val app = ctx.applicationContext
        if (watching != null) return
        if (runCatching { app.packageManager.getPackageInfo(PKG, 0) }.getOrNull() == null) return
        val main = Handler(Looper.getMainLooper())
        val again = Runnable { busy.set(false); refresh(app, push) }
        val l = object : DisplayManager.DisplayListener {
            override fun onDisplayAdded(displayId: Int) = changed()
            override fun onDisplayRemoved(displayId: Int) = changed()
            override fun onDisplayChanged(displayId: Int) {}
            private fun changed() {
                main.removeCallbacks(again)
                main.postDelayed({ busy.set(false); refresh(app, push) }, 1_500L)
                main.postDelayed(again, 10_000L)
            }
        }
        runCatching {
            (app.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager).registerDisplayListener(l, main)
            watching = l
        }
    }

    fun unwatch(ctx: Context) {
        val l = watching ?: return
        runCatching { (ctx.applicationContext.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager).unregisterDisplayListener(l) }
        watching = null
    }

    /** The last display seen connected, kept so "not connected" can name what was there. */
    private fun remember(ctx: Context, d: JSONObject) {
        runCatching {
            val prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val prev = prefs.getString("last", null)?.let { JSONObject(it) }
            val sn = d.optString("sn")
            if (sn.isEmpty()) return
            val keep = if (prev != null && prev.optString("sn") == sn && d.optString("model").isEmpty()) prev else JSONObject(d.toString())
            val since = if (prev?.optString("sn") == sn) prev.optLong("since", System.currentTimeMillis()) else System.currentTimeMillis()
            keep.put("since", since).put("seen_at", System.currentTimeMillis())
            prefs.edit().putString("last", keep.toString()).apply()
        }
    }

    private fun recall(ctx: Context): JSONObject? = runCatching {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("last", null)?.let { JSONObject(it) }
    }.getOrNull()

    /** The fields inventory needs, from each DeviceInfo the Sunmi app knows. */
    private fun slim(list: JSONArray): JSONArray {
        val out = JSONArray()
        for (i in 0 until list.length()) {
            val d = list.optJSONObject(i) ?: continue
            val o = JSONObject()
            for (k in listOf("sn", "model", "screen_size", "width", "height", "ver_fw", "ver_hw", "ver_app", "nfc_type")) {
                if (d.has(k)) o.put(k, d.get(k))
            }
            out.put(o)
        }
        return out
    }

    /** Every display Android shows besides the built-in one (a presentation screen). */
    private fun androidDisplays(ctx: Context): JSONArray {
        val dm = ctx.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
        val out = JSONArray()
        for (d in dm.displays) {
            if (d.displayId == android.view.Display.DEFAULT_DISPLAY) continue
            val m = d.mode
            out.put(JSONObject().put("id", d.displayId).put("name", d.name)
                .put("w", m.physicalWidth).put("h", m.physicalHeight).put("flags", d.flags))
        }
        return out
    }

    private fun refresh(ctx: Context, done: (() -> Unit)? = null) {
        if (!busy.compareAndSet(false, true)) return
        lastAt = SystemClock.elapsedRealtime()
        val conn = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
                Thread {
                    try {
                        lastRaw = call(service ?: error("null binder"))
                        lastError = null
                    } catch (t: Throwable) {
                        lastError = t.javaClass.simpleName + ": " + (t.message ?: "")
                        Log.w(TAG, "getDisplayInfo failed", t)
                    } finally {
                        runCatching { ctx.unbindService(this) }
                        busy.set(false)
                        done?.let { runCatching(it) }
                    }
                }.start()
            }
            override fun onServiceDisconnected(name: ComponentName?) {}
        }
        val ok = runCatching {
            ctx.bindService(Intent(ACTION).setPackage(PKG), conn, Context.BIND_AUTO_CREATE)
        }.getOrElse { lastError = "bind: " + it.message; false }
        if (!ok) {
            if (lastError == null) lastError = "bind refused"
            runCatching { ctx.unbindService(conn) }
            busy.set(false)
        }
    }

    private fun call(b: IBinder): String? {
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        try {
            data.writeInterfaceToken(DESCRIPTOR)
            b.transact(TX_GET_DISPLAY_INFO, data, reply, 0)
            reply.readException()
            return reply.readString()
        } finally {
            data.recycle(); reply.recycle()
        }
    }
}
