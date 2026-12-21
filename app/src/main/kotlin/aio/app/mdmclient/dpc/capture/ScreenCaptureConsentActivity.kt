package aio.app.mdmclient.dpc.capture

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import aio.app.mdmclient.dpc.AgentBus
import android.util.Log

/**
 * Transparent trampoline that obtains one-time MediaProjection consent, then hands the token to
 * [ScreenCaptureService]. This on-device tap is the DPC-agent's unavoidable degradation vs. the
 * system app's silent capture.
 */
class ScreenCaptureConsentActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        @Suppress("DEPRECATION")
        startActivityForResult(mpm.createScreenCaptureIntent(), REQ)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ && resultCode == RESULT_OK && data != null) {
            val svc = Intent(this, ScreenCaptureService::class.java).apply {
                action = ScreenCaptureService.ACTION_START
                putExtra(ScreenCaptureService.EXTRA_RESULT_CODE, resultCode)
                putExtra(ScreenCaptureService.EXTRA_DATA, data)
                putExtra(ScreenCaptureService.EXTRA_CODEC, intent.getStringExtra(ScreenCaptureService.EXTRA_CODEC))
                putExtra(ScreenCaptureService.EXTRA_QUALITY, intent.getIntExtra(ScreenCaptureService.EXTRA_QUALITY, 70))
                putExtra(ScreenCaptureService.EXTRA_SCALE, intent.getFloatExtra(ScreenCaptureService.EXTRA_SCALE, 0.75f))
                putExtra(ScreenCaptureService.EXTRA_FPS, intent.getIntExtra(ScreenCaptureService.EXTRA_FPS, 15))
                putExtra(ScreenCaptureService.EXTRA_BITRATE, intent.getIntExtra(ScreenCaptureService.EXTRA_BITRATE, 4_000_000))
                putExtra(ScreenCaptureService.EXTRA_STILL_CMD, intent.getStringExtra(ScreenCaptureService.EXTRA_STILL_CMD))
                putExtra(ScreenCaptureService.EXTRA_START_BITRATE, intent.getIntExtra(ScreenCaptureService.EXTRA_START_BITRATE, 0))
                putExtra(ScreenCaptureService.EXTRA_KEY_INTERVAL, intent.getIntExtra(ScreenCaptureService.EXTRA_KEY_INTERVAL, 1))
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(svc) else startService(svc)
        } else {
            Log.w(TAG, "screen capture consent denied")
            // A still is a command someone is waiting on: say why instead of nothing.
            intent.getStringExtra(ScreenCaptureService.EXTRA_STILL_CMD)?.takeIf { it.isNotBlank() }?.let {
                AgentBus.acker?.ackCommand(it, "failed", output = "screen capture consent denied on the device")
            }
        }
        finish()
    }

    companion object {
        private const val TAG = "CaptureConsent"
        private const val REQ = 7001

        /** Params forwarded from the server's start_capture frame. */
        /** [startBitrate] (0 = [bitrate]) and [keyInterval] come from servers since 2 Dec 2026. */
        fun launch(ctx: Context, codec: String, quality: Int, scale: Float, fps: Int, bitrate: Int, startBitrate: Int = 0, keyInterval: Int = 1) {
            ctx.startActivity(
                baseIntent(codec, quality, scale, fps, bitrate, ctx)
                    .putExtra(ScreenCaptureService.EXTRA_START_BITRATE, startBitrate)
                    .putExtra(ScreenCaptureService.EXTRA_KEY_INTERVAL, keyInterval),
            )
        }

        /** One frame for a "screenshot" command, acked as a base64 PNG under [cmdId]. */
        fun launchStill(ctx: Context, cmdId: String, scale: Float = 1.0f) {
            ctx.startActivity(
                baseIntent("jpeg", 90, scale, 1, 1_000_000, ctx)
                    .putExtra(ScreenCaptureService.EXTRA_STILL_CMD, cmdId),
            )
        }

        private fun baseIntent(codec: String, quality: Int, scale: Float, fps: Int, bitrate: Int, ctx: Context) =
            Intent(ctx, ScreenCaptureConsentActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                putExtra(ScreenCaptureService.EXTRA_CODEC, codec)
                putExtra(ScreenCaptureService.EXTRA_QUALITY, quality)
                putExtra(ScreenCaptureService.EXTRA_SCALE, scale)
                putExtra(ScreenCaptureService.EXTRA_FPS, fps)
                putExtra(ScreenCaptureService.EXTRA_BITRATE, bitrate)
            }
    }
}
