package io.github.ccch1mneyyy.dsh_app.regioncapture

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.graphics.Point
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log
import android.view.Display
import android.view.WindowManager
import io.github.ccch1mneyyy.dsh_app.R

/** Captures exactly one frame for [RegionCaptureActivity], then stops itself. */
class RegionCaptureService : Service() {
    private val main = Handler(Looper.getMainLooper())
    private var token = 0L
    private var projection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var reader: ImageReader? = null
    private var finished = false

    private val projectionCallback = object : MediaProjection.Callback() {
        override fun onStop() = fail("capture_failed")
    }

    private val timeout = Runnable { fail("capture_failed") }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        token = intent?.getLongExtra(RegionCapturePlugin.EXTRA_TOKEN, 0L) ?: 0L
        if (!RegionCaptureSession.matches(token) || finished) {
            stopSelf(startId)
            return START_NOT_STICKY
        }
        try {
            enterForeground()
        } catch (_: Exception) {
            Log.w(TAG, "MediaProjection foreground service could not start")
            RegionCaptureSession.fail(token, "capture_failed")
            stopSelf(startId)
            return START_NOT_STICKY
        }
        val resultCode = intent?.getIntExtra(RegionCapturePlugin.EXTRA_RESULT_CODE, 0) ?: 0
        @Suppress("DEPRECATION")
        val resultData: Intent? = if (Build.VERSION.SDK_INT >= 33) {
            intent?.getParcelableExtra(RegionCapturePlugin.EXTRA_RESULT_DATA, Intent::class.java)
        } else {
            intent?.getParcelableExtra(RegionCapturePlugin.EXTRA_RESULT_DATA)
        }
        if (resultData == null) {
            fail("capture_failed")
            return START_NOT_STICKY
        }
        // Let the system consent sheet finish its exit animation before the first frame.
        main.postDelayed({
            if (!finished && RegionCaptureSession.matches(token)) beginProjection(resultCode, resultData)
        }, CONTENT_SETTLE_MS)
        return START_NOT_STICKY
    }

    private fun beginProjection(resultCode: Int, resultData: Intent) {
        try {
            val manager = getSystemService(MediaProjectionManager::class.java)
            val activeProjection = manager.getMediaProjection(resultCode, resultData) ?: run {
                fail("capture_failed")
                return
            }
            projection = activeProjection
            activeProjection.registerCallback(projectionCallback, main)
            val size = displaySize()
            val dpi = resources.configuration.densityDpi
            val source = ImageReader.newInstance(size.x, size.y, PixelFormat.RGBA_8888, 2)
            reader = source
            source.setOnImageAvailableListener({ available -> onImageAvailable(available) }, main)
            virtualDisplay = activeProjection.createVirtualDisplay(
                "dsh-region-capture",
                size.x,
                size.y,
                dpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                source.surface,
                null,
                main,
            )
            main.postDelayed(timeout, CAPTURE_TIMEOUT_MS)
        } catch (error: Exception) {
            Log.w(TAG, "MediaProjection setup failed: ${error.javaClass.simpleName}")
            fail("capture_failed")
        }
    }

    private fun enterForeground() {
        val manager = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && manager.getNotificationChannel(CHANNEL_ID) == null) {
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "区域截图", NotificationManager.IMPORTANCE_LOW).apply {
                    description = "截取指定屏幕区域时短暂显示"
                    setShowBadge(false)
                },
            )
        }
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }
        val notification = builder
            .setSmallIcon(R.drawable.ic_stat_dsh)
            .setContentTitle("正在截取屏幕区域")
            .setContentText("拖拽选择区域，松开即可加入待发送图片")
            .setOngoing(true)
            .setCategory(Notification.CATEGORY_SERVICE)
            .build()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(FOREGROUND_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        } else {
            startForeground(FOREGROUND_ID, notification)
        }
    }

    @Suppress("DEPRECATION")
    private fun displaySize(): Point {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = getSystemService(WindowManager::class.java).maximumWindowMetrics.bounds
            return Point(bounds.width(), bounds.height())
        }
        return Point().also {
            getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)?.getRealSize(it)
        }
    }

    private fun onImageAvailable(source: ImageReader) {
        if (finished) return
        val image = try {
            source.acquireLatestImage()
        } catch (_: Exception) {
            null
        }
        if (image == null) {
            fail("capture_failed")
            return
        }
        val frame = try {
            imageToBitmap(image)
        } catch (_: Exception) {
            null
        } finally {
            image.close()
        }
        if (frame == null) {
            fail("capture_failed")
            return
        }
        if (finished) {
            frame.recycle()
            return
        }
        finished = true
        main.removeCallbacks(timeout)
        releaseProjection()
        if (RegionCaptureSession.storeBitmap(token, frame)) {
            RegionCaptureSession.frameReady(token)
        } else {
            frame.recycle()
        }
        stopCapture()
    }

    private fun imageToBitmap(image: Image): Bitmap? {
        val plane = image.planes.firstOrNull() ?: return null
        val width = image.width
        val height = image.height
        if (width <= 0 || height <= 0 || plane.pixelStride != 4) return null
        val paddedWidth = width + (plane.rowStride - plane.pixelStride * width) / plane.pixelStride
        val padded = Bitmap.createBitmap(paddedWidth, height, Bitmap.Config.ARGB_8888)
        plane.buffer.rewind()
        padded.copyPixelsFromBuffer(plane.buffer)
        if (paddedWidth == width) return padded
        val cropped = Bitmap.createBitmap(padded, 0, 0, width, height)
        padded.recycle()
        return cropped
    }

    private fun fail(code: String) {
        if (finished) return
        finished = true
        Log.w(TAG, "MediaProjection frame failed: $code")
        main.removeCallbacks(timeout)
        releaseProjection()
        RegionCaptureSession.fail(token, code)
        stopCapture()
    }

    private fun releaseProjection() {
        virtualDisplay?.release()
        virtualDisplay = null
        reader?.setOnImageAvailableListener(null, null)
        reader?.close()
        reader = null
        projection?.unregisterCallback(projectionCallback)
        projection?.stop()
        projection = null
    }

    private fun stopCapture() {
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        main.removeCallbacks(timeout)
        if (!finished) {
            finished = true
            releaseProjection()
            RegionCaptureSession.fail(token, "capture_failed")
        }
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL_ID = "dsh_region_capture"
        private const val FOREGROUND_ID = 21064
        private const val CAPTURE_TIMEOUT_MS = 12_000L
        private const val CONTENT_SETTLE_MS = 500L
        private const val TAG = "DshRegionCapture"
    }
}
