package io.github.ccch1mneyyy.dsh_app.regioncapture

import android.content.Context
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.graphics.RectF
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Gravity
import android.view.Display
import android.view.WindowManager
import io.github.ccch1mneyyy.dsh_app.phone.a11y.PhoneA11yService
import java.io.ByteArrayOutputStream
import kotlin.math.ceil
import kotlin.math.floor

/**
 * Shows the frozen frame and drag selector on the accessibility overlay layer. Unlike an
 * Activity, this layer belongs to the display, so an OEM floating-window task cannot clip it.
 */
internal object RegionCaptureOverlay {
    private const val TAG = "DshRegionCapture"
    private val main = Handler(Looper.getMainLooper())
    private var activeToken = 0L
    private var selectionView: RegionSelectionView? = null
    private var windowManager: WindowManager? = null
    private var encoding = false

    fun showAccessibility(service: PhoneA11yService, token: Long, bitmap: Bitmap, hint: String): Boolean {
        val context = try {
            service.overlayWindowContext()
        } catch (error: Throwable) {
            Log.w(TAG, "accessibility overlay context failed: ${error.javaClass.simpleName}")
            return false
        }
        return showOn(context, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY, token, bitmap, hint)
    }

    fun showApplication(context: Context, token: Long, bitmap: Bitmap, hint: String): Boolean {
        val overlayContext = try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val display = context.getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)
                if (display != null) {
                    context.createDisplayContext(display).createWindowContext(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, null)
                } else context
            } else context
        } catch (error: Throwable) {
            Log.w(TAG, "application overlay context failed: ${error.javaClass.simpleName}")
            return false
        }
        return showOn(overlayContext, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, token, bitmap, hint)
    }

    private fun showOn(
        context: Context,
        windowType: Int,
        token: Long,
        bitmap: Bitmap,
        hint: String,
    ): Boolean {
        if (activeToken != 0L) dismiss()
        return try {
            val manager = context.getSystemService(WindowManager::class.java) ?: return false
            val params = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                windowType,
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                    WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON,
                PixelFormat.TRANSLUCENT,
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                title = "DSH Region Capture"
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    layoutInDisplayCutoutMode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                        WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                    } else {
                        WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                    }
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    fitInsetsTypes = 0
                }
            }
            val view = RegionSelectionView(
                context,
                bitmap,
                hint,
                onSelected = { selection, width, height -> encodeAndDeliver(token, bitmap, selection, width, height) },
                onCancel = { cancel(token) },
            )
            manager.addView(view, params)
            activeToken = token
            selectionView = view
            windowManager = manager
            encoding = false
            view.post { if (selectionView === view) view.requestFocus() }
            Log.i(TAG, "accessibility overlay shown ${view.width}x${view.height}")
            true
        } catch (error: Throwable) {
            Log.w(TAG, "accessibility overlay failed: ${error.javaClass.simpleName}")
            dismiss()
            false
        }
    }

    private fun encodeAndDeliver(
        token: Long,
        bitmap: Bitmap,
        selection: RectF,
        viewWidth: Int,
        viewHeight: Int,
    ) {
        if (token != activeToken || encoding || viewWidth <= 0 || viewHeight <= 0) return
        encoding = true
        val left = floor(selection.left * bitmap.width / viewWidth).toInt().coerceIn(0, bitmap.width - 1)
        val top = floor(selection.top * bitmap.height / viewHeight).toInt().coerceIn(0, bitmap.height - 1)
        val right = ceil(selection.right * bitmap.width / viewWidth).toInt().coerceIn(left + 1, bitmap.width)
        val bottom = ceil(selection.bottom * bitmap.height / viewHeight).toInt().coerceIn(top + 1, bitmap.height)
        Thread({
            var bytes: ByteArray? = null
            var failed = false
            try {
                val cropped = Bitmap.createBitmap(bitmap, left, top, right - left, bottom - top)
                try {
                    val stream = ByteArrayOutputStream()
                    if (cropped.compress(Bitmap.CompressFormat.PNG, 100, stream)) bytes = stream.toByteArray()
                    else failed = true
                } finally {
                    if (cropped !== bitmap) cropped.recycle()
                }
            } catch (_: Throwable) {
                failed = true
            }
            main.post {
                if (token != activeToken) return@post
                val png = bytes
                dismiss(token)
                if (failed || png == null) {
                    RegionCaptureSession.fail(token, "encoding_failed")
                } else {
                    RegionCaptureSession.deliverSelection(token, png)
                }
            }
        }, "dsh-region-encode").start()
    }

    private fun cancel(token: Long) {
        if (token != activeToken) return
        dismiss(token)
        RegionCaptureSession.cancel(token)
    }

    fun dismiss(token: Long? = null) {
        if (token != null && token != activeToken) return
        val view = selectionView
        val manager = windowManager
        selectionView = null
        windowManager = null
        activeToken = 0L
        encoding = false
        view?.release()
        if (view != null && manager != null) {
            runCatching { manager.removeViewImmediate(view) }
        }
    }

    /** Accessibility service is going away; fail open instead of leaving the selection orphaned. */
    fun onAccessibilityLost() {
        val token = activeToken
        if (token == 0L) return
        dismiss(token)
        RegionCaptureSession.cancel(token)
    }
}
