package io.github.ccch1mneyyy.dsh_app.regioncapture

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.RectF
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import java.io.ByteArrayOutputStream
import kotlin.math.ceil
import kotlin.math.floor

/** Full-screen frozen-frame selection UI; returns PNG bytes through [RegionCaptureSession]. */
class RegionCaptureActivity : Activity() {
    private val main = Handler(Looper.getMainLooper())
    private var token = 0L
    private var source: Bitmap? = null
    private var selectionView: RegionSelectionView? = null
    private var completed = false
    private var encoding = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        token = intent.getLongExtra(RegionCapturePlugin.EXTRA_TOKEN, 0L)
        val frame = RegionCaptureSession.takeBitmap(token)
        if (frame == null) {
            if (RegionCaptureSession.matches(token)) RegionCaptureSession.fail(token, "capture_failed")
            finish()
            return
        }
        source = frame
        try {
            configureWindow()
            val view = RegionSelectionView(this, frame, RegionCaptureSession.hint, ::onRegionSelected, ::cancelSelection)
            selectionView = view
            setContentView(view)
            view.requestFocus()
            hideSystemBars()
        } catch (error: Throwable) {
            Log.w(TAG, "selection window failed: ${error.javaClass.simpleName}")
            if (RegionCaptureSession.matches(token)) RegionCaptureSession.fail(token, "capture_failed")
            finish()
        }
    }

    private fun configureWindow() {
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON or WindowManager.LayoutParams.FLAG_FULLSCREEN)
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            window.isStatusBarContrastEnforced = false
            window.isNavigationBarContrastEnforced = false
        }
    }

    private fun hideSystemBars() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.setDecorFitsSystemWindows(false)
            window.decorView.windowInsetsController?.run {
                hide(WindowInsets.Type.statusBars() or WindowInsets.Type.navigationBars())
                systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            }
        } else {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility =
                View.SYSTEM_UI_FLAG_FULLSCREEN or
                    View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                    View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                    View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or
                    View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
                    View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideSystemBars()
    }

    override fun onBackPressed() {
        if (!completed) {
            cancelSelection()
            return
        }
        @Suppress("DEPRECATION")
        super.onBackPressed()
    }

    private fun cancelSelection() {
        if (completed) return
        completed = true
        selectionView?.release()
        RegionCaptureSession.deliverSelection(token, null)
        finish()
    }

    private fun onRegionSelected(selection: RectF, viewWidth: Int, viewHeight: Int) {
        if (completed || encoding) return
        val frame = source ?: return
        if (viewWidth <= 0 || viewHeight <= 0) return
        encoding = true
        val left = floor(selection.left * frame.width / viewWidth).toInt().coerceIn(0, frame.width - 1)
        val top = floor(selection.top * frame.height / viewHeight).toInt().coerceIn(0, frame.height - 1)
        val right = ceil(selection.right * frame.width / viewWidth).toInt().coerceIn(left + 1, frame.width)
        val bottom = ceil(selection.bottom * frame.height / viewHeight).toInt().coerceIn(top + 1, frame.height)
        Thread({
            var bytes: ByteArray? = null
            var failed = false
            try {
                val cropped = Bitmap.createBitmap(frame, left, top, right - left, bottom - top)
                try {
                    val stream = ByteArrayOutputStream()
                    if (cropped.compress(Bitmap.CompressFormat.PNG, 100, stream)) bytes = stream.toByteArray()
                    else failed = true
                } finally {
                    if (cropped !== frame) cropped.recycle()
                }
            } catch (_: Throwable) {
                failed = true
            }
            main.post {
                if (completed || isFinishing || isDestroyed) return@post
                val png = bytes
                if (failed || png == null) {
                    completed = true
                    RegionCaptureSession.fail(token, "encoding_failed")
                    finish()
                } else {
                    completed = true
                    RegionCaptureSession.deliverSelection(token, png)
                    finish()
                }
            }
        }, "dsh-region-encode").start()
    }

    override fun onDestroy() {
        selectionView?.release()
        selectionView = null
        if (!completed && !isChangingConfigurations) {
            completed = true
            RegionCaptureSession.cancel(token)
        }
        super.onDestroy()
    }

    companion object {
        private const val TAG = "DshRegionCapture"
    }
}
