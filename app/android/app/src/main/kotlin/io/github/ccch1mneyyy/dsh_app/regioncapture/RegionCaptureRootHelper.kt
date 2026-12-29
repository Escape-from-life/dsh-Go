package io.github.ccch1mneyyy.dsh_app.regioncapture

import android.graphics.Bitmap
import android.graphics.ColorSpace
import android.graphics.Rect
import android.hardware.HardwareBuffer
import java.io.File
import java.io.FileOutputStream

/**
 * One-shot UID 0 app_process entrypoint. ColorOS guards
 * OplusWindowManager#getScreenshot with the signature permission
 * com.oplus.permission.safe.WINDOW; a root app_process passes that check while
 * the normal app process does not. The helper writes one PNG and exits.
 */
internal object RegionCaptureRootHelper {
    @JvmStatic
    fun main(args: Array<String>) {
        try {
            require(args.size == 5) { "usage: TASK DISPLAY WIDTH HEIGHT OUTPUT" }
            val taskId = args[0].toInt()
            val displayId = args[1].toInt()
            val width = args[2].toInt()
            val height = args[3].toInt()
            val output = File(args[4])
            val wmClass = Class.forName("android.view.OplusWindowManager")
            val manager = wmClass.getDeclaredMethod("getInstance").apply { isAccessible = true }.invoke(null)
                ?: error("no OplusWindowManager")
            val optionsClass = Class.forName("com.oplus.app.OplusScreenShotOptions")
            val options = optionsClass.getDeclaredConstructor().apply { isAccessible = true }.newInstance()
            optionsClass.getField("mDisplayId").setInt(options, displayId)
            optionsClass.getField("mFullDisplay").setBoolean(options, false)
            optionsClass.getField("mTasks").set(options, intArrayOf(taskId))
            optionsClass.getField("mSourceCrop").set(options, Rect(0, 0, width, height))
            val method = wmClass.getDeclaredMethod("getScreenshot", optionsClass).apply { isAccessible = true }
            val result = method.invoke(manager, options) ?: error("null screenshot result")
            val hardware = result.javaClass.getField("mHardwareBuffer").get(result) as? HardwareBuffer
                ?: error("no screenshot hardware buffer")
            val colorId = result.javaClass.getField("mColorSpaceNamed").getInt(result)
            try {
                val wrapped = Bitmap.wrapHardwareBuffer(hardware, colorSpace(colorId)) ?: error("wrapHardwareBuffer failed")
                val software = if (wrapped.config == Bitmap.Config.HARDWARE) {
                    wrapped.copy(Bitmap.Config.ARGB_8888, false) ?: error("copy hardware bitmap failed")
                } else {
                    wrapped
                }
                if (software !== wrapped) wrapped.recycle()
                try {
                    FileOutputStream(output).use { stream ->
                        check(software.compress(Bitmap.CompressFormat.PNG, 100, stream)) { "PNG compression failed" }
                    }
                    output.setReadable(true, false)
                    println("OK ${software.width} ${software.height}")
                } finally {
                    software.recycle()
                }
            } finally {
                hardware.close()
            }
            System.exit(0)
        } catch (error: Throwable) {
            error.printStackTrace()
            System.exit(1)
        }
    }

    private fun colorSpace(id: Int): ColorSpace {
        for (named in ColorSpace.Named.values()) {
            val candidate = runCatching { ColorSpace.get(named) }.getOrNull() ?: continue
            if (candidate.id == id) return candidate
        }
        return ColorSpace.get(ColorSpace.Named.SRGB)
    }
}
