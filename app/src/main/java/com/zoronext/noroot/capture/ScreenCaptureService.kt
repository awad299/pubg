package com.zoronext.noroot.capture

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import com.zoronext.noroot.App
import com.zoronext.noroot.R
import com.zoronext.noroot.Shared
import com.zoronext.noroot.esp.EspEngine

/**
 * سنابات من الشاشة عبر MediaProjection (بدون روت!)
 * ثم تُغذّى إلى EspEngine -> يبث النتائج للرسم والـ Aim.
 */
class ScreenCaptureService : Service() {

    private var projection: MediaProjection? = null
    private var display: VirtualDisplay? = null
    private var reader: ImageReader? = null
    private var thread: HandlerThread? = null
    private var handler: Handler? = null
    private var lastAnalyzeMs = 0L

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent == null || !intent.hasExtra(EXTRA_RESULT)) { stopSelf(); return START_NOT_STICKY }
        val resCode = intent.getIntExtra(EXTRA_RESULT, -1)
        val data = intent.getParcelableExtra<Intent>(EXTRA_DATA)
        if (resCode != RESULT_OK_SAFE || data == null) { stopSelf(); return START_NOT_STICKY }

        startForegroundInternal()

        thread = HandlerThread("cap").also { it.start() }
        handler = Handler(thread!!.looper)

        val pmgr = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        projection = pmgr.getMediaProjection(resCode, data)
        val metrics = resources.displayMetrics
        val vw = metrics.widthPixels
        val vh = metrics.heightPixels

        reader = ImageReader.newInstance(vw, vh, PixelFormat.RGBA_8888, 3)
        reader!!.setOnImageAvailableListener({ r ->
            val img = r.acquireLatestImage() ?: return@setOnImageAvailableListener
            try {
                val now = System.currentTimeMillis()
                val interval = 1000L / Shared.detectorFps.coerceIn(5, 30)
                if (now - lastAnalyzeMs >= interval) {
                    lastAnalyzeMs = now
                    val bmp = toBitmap(img)
                    if (bmp != null) {
                        val targets = EspEngine.analyze(bmp)
                        Shared.publish(targets)
                        Shared.markFrame()
                        bmp.recycle()
                    }
                }
            } catch (_: Exception) {
            } finally { img.close() }
        }, handler!!)

        display = projection!!.createVirtualDisplay(
            "zoronoroot-cap", vw, vh, metrics.densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            reader!!.surface, null, handler!!
        )
        projection!!.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() { shutdown() }
        }, handler!!)
        return START_STICKY
    }

    private fun toBitmap(img: android.media.Image): Bitmap? = try {
        val plane = img.planes[0]
        val buf = plane.buffer
        val w = img.width; val h = img.height
        val rowStride = plane.rowStride
        if (rowStride == w * 4) {
            val arr = IntArray(w * h)
            for (y in 0 until h) {
                val base = y * w * 4
                for (x in 0 until w) {
                    val o = base + x * 4
                    arr[y * w + x] = 0xFF shl 24 or
                            ((buf.get(o + 2).toInt() and 0xFF) shl 16) or
                            ((buf.get(o + 1).toInt() and 0xFF) shl 8) or
                            (buf.get(o).toInt() and 0xFF)
                }
            }
            Bitmap.createBitmap(arr, w, h, Bitmap.Config.ARGB_8888)
        } else {
            val padded = Bitmap.createBitmap(rowStride / 4, h, Bitmap.Config.ARGB_8888)
            buf.rewind()
            padded.copyPixelsFromBuffer(buf)
            Bitmap.createBitmap(padded, 0, 0, w, h).also { if (it !== padded) padded.recycle() }
        }
    } catch (_: Throwable) { null }

    private fun startForegroundInternal() {
        val chId = "cap"
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(chId, "سنابات الشاشة", NotificationManager.IMPORTANCE_LOW)
        )
        val n: Notification =
            androidx.core.app.NotificationCompat.Builder(this, chId)
                .setContentTitle(getString(R.string.app_name))
                .setContentText("محرك ESP يعمل")
                .setSmallIcon(android.R.drawable.ic_menu_view)
                .setOngoing(true)
                .build()
        if (android.os.Build.VERSION.SDK_INT >= 29) {
            startForeground(11, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        } else startForeground(11, n)
    }

    private fun shutdown() {
        try { reader?.close() } catch (_: Throwable) {}
        try { display?.release() } catch (_: Throwable) {}
        try { projection?.stop() } catch (_: Throwable) {}
        reader = null; display = null; projection = null
        Shared.publish(emptyList())
        stopSelf()
    }

    override fun onDestroy() {
        shutdown(); thread?.quitSafely(); thread = null
        super.onDestroy()
    }

    companion object {
        const val EXTRA_RESULT = "code"
        const val EXTRA_DATA = "data"
        private const val RESULT_OK_SAFE = -1 // resultCode الحقيقي

        /** يشغّل الخدمة بعد موافقة المستخدم على نافذة التسجيل */
        fun start(ctx: Context, resultCode: Int, data: Intent) {
            ctx.startForegroundService(
                Intent(ctx, ScreenCaptureService::class.java)
                    .putExtra(EXTRA_RESULT, resultCode)
                    .putExtra(EXTRA_DATA, data)
            )
        }
        fun stop(ctx: Context) = ctx.stopService(Intent(ctx, ScreenCaptureService::class.java))
    }
}
