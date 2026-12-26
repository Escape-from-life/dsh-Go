package io.github.ccch1mneyyy.dsh_app.regioncapture

import android.graphics.Bitmap
import io.flutter.plugin.common.MethodChannel

/**
 * One in-process region capture at a time. All methods run on the main thread;
 * only the bitmap crosses from the projection service to the selection Activity.
 */
object RegionCaptureSession {
    interface Presenter {
        fun presentSelection(token: Long): Boolean
    }

    private var nextToken = 1L
    private var pending: MethodChannel.Result? = null
    private var pendingBitmap: Bitmap? = null
    private var presenter: Presenter? = null
    private var cleanup: (() -> Unit)? = null

    var activeToken: Long = 0L
        private set
    var hint: String = ""
        private set

    val isActive: Boolean get() = activeToken != 0L

    fun begin(result: MethodChannel.Result, presenter: Presenter, hint: String): Long {
        check(activeToken == 0L) { "region capture is already active" }
        val token = nextToken++
        activeToken = token
        pending = result
        this.presenter = presenter
        this.hint = hint
        return token
    }

    fun matches(token: Long): Boolean = token != 0L && token == activeToken

    fun storeBitmap(token: Long, frame: Bitmap): Boolean {
        if (!matches(token)) return false
        pendingBitmap?.recycle()
        pendingBitmap = frame
        return true
    }

    fun takeBitmap(token: Long): Bitmap? {
        if (!matches(token)) return null
        val frame = pendingBitmap
        pendingBitmap = null
        return frame
    }

    fun setCleanup(token: Long, action: (() -> Unit)?) {
        if (matches(token)) cleanup = action
    }

    fun frameReady(token: Long) {
        if (!matches(token)) return
        val current = presenter
        if (current == null || !current.presentSelection(token)) {
            fail(token, "capture_failed")
        }
    }

    fun deliverSelection(token: Long, pngBytes: ByteArray?) {
        if (!matches(token)) return
        val result = pending
        reset()
        result?.success(pngBytes)
    }

    fun cancel(token: Long = activeToken) {
        if (!matches(token)) return
        val result = pending
        reset()
        result?.success(null)
    }

    fun fail(token: Long, code: String) {
        if (!matches(token)) return
        val result = pending
        reset()
        result?.error(code, code, null)
    }

    fun detach(presenter: Presenter) {
        if (this.presenter !== presenter) return
        cancel()
        this.presenter = null
    }

    private fun reset() {
        activeToken = 0L
        pending = null
        presenter = null
        hint = ""
        pendingBitmap?.recycle()
        pendingBitmap = null
        val release = cleanup
        cleanup = null
        release?.invoke()
        RegionCaptureSelfHide.restore()
    }
}
