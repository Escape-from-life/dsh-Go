package io.github.ccch1mneyyy.dsh_app.regioncapture

import android.app.Activity
import android.util.Log

/**
 * Makes the app's own window transparent while a frame is taken. This matters in a
 * freeform/small window on OEM desktops: the window is part of the display capture,
 * so without hiding it the frozen frame contains a picture of DSH Go itself.
 *
 * Only the window alpha is changed. Task lifecycle, bounds and windowing mode stay
 * untouched, and the original alpha is restored before the selector (or the system
 * consent sheet) becomes visible.
 */
internal object RegionCaptureSelfHide {
    private const val TAG = "DshRegionCapture"
    private var hidden: Activity? = null
    private var originalAlpha = 1f

    fun hide(activity: Activity) {
        if (hidden === activity) return
        restore()
        try {
            val window = activity.window
            val attributes = window.attributes
            originalAlpha = attributes.alpha
            attributes.alpha = 0f
            window.setAttributes(attributes)
            hidden = activity
            Log.i(TAG, "app window hidden for capture (original alpha=$originalAlpha)")
        } catch (error: Throwable) {
            Log.w(TAG, "could not hide app window: ${error.javaClass.simpleName}")
        }
    }

    fun restore() {
        val activity = hidden ?: return
        hidden = null
        try {
            val window = activity.window
            val attributes = window.attributes
            attributes.alpha = originalAlpha
            window.setAttributes(attributes)
            Log.i(TAG, "app window restored after capture")
        } catch (error: Throwable) {
            Log.w(TAG, "could not restore app window: ${error.javaClass.simpleName}")
        }
    }
}
