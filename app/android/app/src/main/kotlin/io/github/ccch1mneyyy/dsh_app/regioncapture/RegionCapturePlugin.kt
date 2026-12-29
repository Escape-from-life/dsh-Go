package io.github.ccch1mneyyy.dsh_app.regioncapture

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import io.flutter.embedding.engine.plugins.FlutterPlugin
import io.flutter.embedding.engine.plugins.activity.ActivityAware
import io.flutter.embedding.engine.plugins.activity.ActivityPluginBinding
import io.flutter.plugin.common.MethodCall
import io.flutter.plugin.common.MethodChannel
import io.flutter.plugin.common.PluginRegistry
import io.github.ccch1mneyyy.dsh_app.MainActivity
import io.github.ccch1mneyyy.dsh_app.phone.a11y.PhoneA11yService
import java.util.concurrent.Executors
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * `dsh/region-capture`: captures one frame through root when available, then shows the
 * frozen-frame selector. MediaProjection remains the fallback for unrooted/denied devices.
 */
class RegionCapturePlugin : FlutterPlugin, ActivityAware, MethodChannel.MethodCallHandler,
    PluginRegistry.ActivityResultListener, RegionCaptureSession.Presenter {
    private lateinit var channel: MethodChannel
    private lateinit var appContext: Context
    private var binding: ActivityPluginBinding? = null
    private var consentToken = 0L
    private val main = Handler(Looper.getMainLooper())
    private var io = Executors.newSingleThreadExecutor { task ->
        Thread(task, "dsh-region-capture-root").apply { isDaemon = true }
    }

    override fun onAttachedToEngine(binding: FlutterPlugin.FlutterPluginBinding) {
        appContext = binding.applicationContext
        if (io.isShutdown) {
            io = Executors.newSingleThreadExecutor { task ->
                Thread(task, "dsh-region-capture-root").apply { isDaemon = true }
            }
        }
        channel = MethodChannel(binding.binaryMessenger, CHANNEL).also { it.setMethodCallHandler(this) }
    }

    override fun onDetachedFromEngine(binding: FlutterPlugin.FlutterPluginBinding) {
        RegionCaptureSession.detach(this)
        channel.setMethodCallHandler(null)
        io.shutdownNow()
    }

    override fun onAttachedToActivity(binding: ActivityPluginBinding) {
        this.binding = binding
        binding.addActivityResultListener(this)
    }

    override fun onDetachedFromActivityForConfigChanges() {
        binding?.removeActivityResultListener(this)
        binding = null
        consentToken = 0L
        RegionCaptureSession.detach(this)
    }

    override fun onReattachedToActivityForConfigChanges(binding: ActivityPluginBinding) = onAttachedToActivity(binding)

    override fun onDetachedFromActivity() {
        onDetachedFromActivityForConfigChanges()
    }

    override fun onMethodCall(call: MethodCall, result: MethodChannel.Result) {
        when (call.method) {
            "captureRegion" -> capture(call, result)
            "cancel" -> {
                RegionCaptureSession.cancel()
                result.success(null)
            }
            else -> result.notImplemented()
        }
    }

    private fun capture(call: MethodCall, result: MethodChannel.Result) {
        val activity = binding?.activity
        if (activity == null || !MainActivity.inForeground) {
            result.error("unavailable", "no foreground activity", null)
            return
        }
        if (RegionCaptureSession.isActive) {
            result.error("busy", "region capture is already active", null)
            return
        }
        val token = RegionCaptureSession.begin(result, this, call.argument<String>("hint") ?: "")
        val selfFullscreen = OplusTaskCapture.isActivityFullscreen(activity)
        val taskId = activity.taskId
        val displayBounds = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            activity.windowManager.maximumWindowMetrics.bounds
        } else {
            @Suppress("DEPRECATION")
            val size = android.graphics.Point().also { activity.windowManager.defaultDisplay.getRealSize(it) }
            android.graphics.Rect(0, 0, size.x, size.y)
        }
        val displayWidth = displayBounds.width().coerceAtLeast(1)
        val displayHeight = displayBounds.height().coerceAtLeast(1)
        @Suppress("DEPRECATION")
        val displayId = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            activity.display?.displayId ?: 0
        } else {
            activity.windowManager.defaultDisplay.displayId
        }
        io.execute {
            // The composer sheet is still animating closed when Dart invokes us.
            try {
                Thread.sleep(ROOT_SETTLE_MS)
            } catch (_: InterruptedException) {
                return@execute
            }
            // Prefer the fullscreen task layer itself. This keeps a fullscreen
            // DSH Go visible and, in a floating window, skips every ColorOS
            // magic-window layer (including its system caption).
            var frame = OplusTaskCapture.capture(
                appContext,
                taskId,
                displayId,
                displayWidth,
                displayHeight,
                selfFullscreen,
            )
            if (frame == null) {
                if (!selfFullscreen) hideOwnWindow(activity)
                frame = RootScreenCapture.capture()
            }
            if (frame != null && PhoneA11yService.instance == null && !RootOverlayAccess.isAllowed(appContext)) {
                RootOverlayAccess.ensure(appContext)
            }
            main.post {
                if (!RegionCaptureSession.matches(token)) {
                    frame?.recycle()
                    RegionCaptureSelfHide.restore()
                    return@post
                }
                if (frame != null) {
                    Log.i(TAG, "root frame ready")
                    if (RegionCaptureSession.storeBitmap(token, frame)) {
                        RegionCaptureSession.frameReady(token)
                    } else {
                        frame.recycle()
                    }
                    return@post
                }
                RegionCaptureSelfHide.restore()
                val current = binding?.activity
                if (current == null || !MainActivity.inForeground) {
                    RegionCaptureSession.fail(token, "unavailable")
                } else {
                    Log.i(TAG, "root capture unavailable; falling back to MediaProjection")
                    startConsent(current, token)
                }
            }
        }
    }

    private fun startConsent(activity: Activity, token: Long) {
        consentToken = token
        try {
            val manager = activity.getSystemService(MediaProjectionManager::class.java)
            val consent = if (Build.VERSION.SDK_INT >= 34) {
                manager.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay())
            } else {
                manager.createScreenCaptureIntent()
            }
            @Suppress("DEPRECATION")
            activity.startActivityForResult(consent, REQUEST_CONSENT)
        } catch (_: Exception) {
            consentToken = 0L
            RegionCaptureSession.fail(token, "unavailable")
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?): Boolean {
        if (requestCode != REQUEST_CONSENT) return false
        val token = consentToken
        consentToken = 0L
        if (!RegionCaptureSession.matches(token)) return true
        if (resultCode != Activity.RESULT_OK || data == null) {
            RegionCaptureSession.cancel(token)
            return true
        }
        val activity = binding?.activity ?: run {
            RegionCaptureSession.fail(token, "unavailable")
            return true
        }
        if (!OplusTaskCapture.isActivityFullscreen(activity)) RegionCaptureSelfHide.hide(activity)
        val serviceIntent = Intent(activity, RegionCaptureService::class.java)
            .putExtra(EXTRA_TOKEN, token)
            .putExtra(EXTRA_RESULT_CODE, resultCode)
            .putExtra(EXTRA_RESULT_DATA, data)
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) activity.startForegroundService(serviceIntent)
            else activity.startService(serviceIntent)
        } catch (_: Exception) {
            RegionCaptureSession.fail(token, "capture_failed")
        }
        return true
    }

    override fun presentSelection(token: Long): Boolean {
        val frame = RegionCaptureSession.takeBitmap(token) ?: run {
            RegionCaptureSelfHide.restore()
            return false
        }
        val accessibility = PhoneA11yService.instance
        val hint = RegionCaptureSession.hint
        if (accessibility != null) {
            if (RegionCaptureOverlay.showAccessibility(accessibility, token, frame, hint)) {
                RegionCaptureSession.setCleanup(token) { RegionCaptureOverlay.dismiss(token) }
                RegionCaptureSelfHide.restore()
                Log.i(TAG, "selection presented as accessibility overlay")
                return true
            }
        }
        if (RootOverlayAccess.isAllowed(appContext) &&
            RegionCaptureOverlay.showApplication(appContext, token, frame, hint)
        ) {
            RegionCaptureSession.setCleanup(token) { RegionCaptureOverlay.dismiss(token) }
            RegionCaptureSelfHide.restore()
            Log.i(TAG, "selection presented as application overlay")
            return true
        }
        RegionCaptureSelfHide.restore()
        RegionCaptureSession.storeBitmap(token, frame)
        return startSelectorActivity(token)
    }

    private fun startSelectorActivity(token: Long): Boolean {
        val activity = binding?.activity ?: return false
        return try {
            // A small/freeform DSH Go window clips Activities started in its own task; give the
            // selector its own single-instance task so it covers the whole display at native scale.
            val intent = Intent(activity, RegionCaptureActivity::class.java)
                .addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_MULTIPLE_TASK or
                        Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS,
                )
                .putExtra(EXTRA_TOKEN, token)
            activity.startActivity(intent)
            true
        } catch (_: Exception) {
            false
        }
    }

    private fun hideOwnWindow(activity: Activity) {
        val latch = CountDownLatch(1)
        main.post {
            RegionCaptureSelfHide.hide(activity)
            latch.countDown()
        }
        try {
            latch.await(1, TimeUnit.SECONDS)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }
    }

    companion object {
        const val CHANNEL = "dsh/region-capture"
        const val EXTRA_TOKEN = "token"
        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_RESULT_DATA = "result_data"
        private const val REQUEST_CONSENT = 21063
        private const val ROOT_SETTLE_MS = 350L
        private const val TAG = "DshRegionCapture"
    }
}
