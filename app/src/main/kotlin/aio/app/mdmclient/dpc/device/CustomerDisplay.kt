package aio.app.mdmclient.dpc.device

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.hardware.display.DisplayManager
import android.os.IBinder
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
        val raw = lastRaw
        if (raw != null) {
            val list = runCatching { JSONArray(raw) }.getOrNull()
            if (list != null) {
                out.put("displays", slim(list))
                out.put("connected", list.length() > 0)
            }
            out.put("raw", if (raw.length > MAX_RAW) raw.substring(0, MAX_RAW) else raw)
            out.put("read_ago_s", (now - lastAt) / 1000)
        }
        lastError?.let { out.put("error", it) }
        runCatching { out.put("android_displays", androidDisplays(ctx)) }
        extra.put("customer_display", out)
    }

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

    private fun refresh(ctx: Context) {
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
