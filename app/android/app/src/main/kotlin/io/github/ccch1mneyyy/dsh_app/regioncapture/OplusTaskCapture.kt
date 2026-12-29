package io.github.ccch1mneyyy.dsh_app.regioncapture

import android.app.Activity
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ColorSpace
import android.graphics.Rect
import android.hardware.HardwareBuffer
import android.os.Build
import android.util.Log
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * Captures the fullscreen task layer directly on ColorOS.
 *
 * ColorOS draws small windows as task layers paired with FlexibleTask* caption
 * layers. Display capture (screencap/MediaProjection) composites those layers,
 * even when the app itself is transparent. OplusWindowManager#getScreenshot
 * accepts task ids and captures only that Task's SurfaceControl, so:
 * - fullscreen DSH Go captures itself;
 * - a floating DSH Go captures the visible fullscreen task underneath, with no
 *   floating window or system caption in the bitmap.
 */
internal object OplusTaskCapture {
    private const val TAG = "DshRegionCapture"
    private const val SPLIT = "__DSH_REGION_SPLIT__"
    private val suCandidates = listOf(
        "su",
        "/system/bin/su",
        "/system/xbin/su",
        "/sbin/su",
        "/debug_ramdisk/su",
        "/data/adb/ksu/bin/su",
        "/data/adb/ap/bin/su",
        "/data/adb/magisk/su",
        "/vendor/bin/su",
        "/product/bin/su",
    )
    private val taskLine = Regex("""^\s*\* Task\{[^}]*#(\d+)\b([^}]*)\}""", RegexOption.MULTILINE)
    private val flexBlock = Regex("""mFlexibleTasks:([\s\S]*?)(?:\n\s*DisplayType:|\n\s*mLayoutInfoMap:|$)""")
    private val taskIdInFlex = Regex("""Task\{[^}]*#(\d+)\b""")
    private val visibleAttr = Regex("""\bvisible=(\w+)""")
    private val modeAttr = Regex("""\bmode=([\w-]+)""")
    private val rootTaskAttr = Regex("""\brootTaskId=(\d+)""")

    fun isActivityFullscreen(activity: Activity): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return !activity.isInMultiWindowMode
        return try {
            val wm = activity.windowManager
            val current = wm.currentWindowMetrics.bounds
            val maximum = wm.maximumWindowMetrics.bounds
            if (maximum.width() <= 0 || maximum.height() <= 0) return true
            // A freeform/magic window can still report a fullscreen windowing mode
            // on ColorOS; its actual window bounds are the reliable signal.
            val area = current.width().toLong() * current.height()
            val maxArea = maximum.width().toLong() * maximum.height()
            area * 10 >= maxArea * 9
        } catch (_: Throwable) {
            !activity.isInMultiWindowMode
        }
    }

    /**
     * [selfFullscreen] is read on the main thread before the IO capture starts.
     * A floating task needs `dumpsys` through root to identify the visible
     * fullscreen task below it; all floating task ids are read from ColorOS's
     * FlexibleTaskController list.
     */
    fun capture(
        context: Context,
        taskId: Int,
        displayId: Int,
        displayWidth: Int,
        displayHeight: Int,
        selfFullscreen: Boolean,
    ): Bitmap? {
        var target = if (selfFullscreen) taskId else -1
        if (target <= 0) target = underlyingFullscreenTask(taskId) ?: return null
        if (target <= 0) return null
        val shot = captureTaskDirect(target, displayId, displayWidth, displayHeight) ?: captureTaskAsRoot(
            context,
            target,
            displayId,
            displayWidth,
            displayHeight,
        )
        if (shot == null) {
            Log.w(TAG, "oplus task capture unavailable for task=$target")
            return null
        }
        Log.i(TAG, "oplus task capture ok task=$target size=${shot.width}x${shot.height} fullscreen=$selfFullscreen")
        return shot
    }

    private fun underlyingFullscreenTask(ownTaskId: Int): Int? {
        val dump = rootDump() ?: run {
            Log.w(TAG, "oplus task discovery unavailable: no root dumpsys")
            return null
        }
        val split = dump.indexOf(SPLIT)
        if (split < 0) return null
        val activityDump = dump.substring(0, split)
        val windowDump = dump.substring(split + SPLIT.length)
        val flexibleIds = flexBlock.find(windowDump)?.groupValues?.get(1)
            ?.let { block -> taskIdInFlex.findAll(block).mapNotNull { it.groupValues[1].toIntOrNull() }.toSet() }
            .orEmpty()
        val match = taskLine.findAll(activityDump).firstOrNull { m ->
            val id = m.groupValues[1].toIntOrNull() ?: return@firstOrNull false
            val attrs = m.groupValues[2]
            val visible = visibleAttr.find(attrs)?.groupValues?.get(1)?.toBooleanStrictOrNull() == true
            val mode = modeAttr.find(attrs)?.groupValues?.get(1) == "fullscreen"
            val rootTask = rootTaskAttr.containsMatchIn(attrs)
            visible && mode && id != ownTaskId && id !in flexibleIds && !rootTask
        }
        val target = match?.groupValues?.get(1)?.toIntOrNull()
        if (target == null) Log.w(TAG, "oplus task discovery found no underlying fullscreen task (flex=$flexibleIds)")
        return target
    }

    private fun rootDump(): String? {
        val command = "dumpsys activity activities; echo $SPLIT; dumpsys window"
        for (su in suCandidates) {
            var process: Process? = null
            try {
                val active = ProcessBuilder(su, "-c", command).redirectErrorStream(true).start()
                process = active
                val out = ByteArrayOutputStream()
                val reader = thread(isDaemon = true, name = "dsh-region-dump") {
                    runCatching { active.inputStream.use { it.copyTo(out, 64 * 1024) } }
                }
                if (!active.waitFor(6, TimeUnit.SECONDS)) {
                    active.destroyForcibly()
                    Log.w(TAG, "root dumpsys timed out via $su")
                    continue
                }
                reader.join(1_500)
                val text = out.toString(Charsets.UTF_8.name())
                if (text.contains(SPLIT)) return text
            } catch (_: Throwable) {
                // Try the next root manager location.
            } finally {
                runCatching { process?.destroyForcibly() }
            }
        }
        return null
    }

    private fun captureTaskAsRoot(
        context: Context,
        taskId: Int,
        displayId: Int,
        displayWidth: Int,
        displayHeight: Int,
    ): Bitmap? {
        val info = context.applicationInfo
        val classpath = (listOf(info.sourceDir) + info.splitSourceDirs.orEmpty()).joinToString(":")
        val output = File(context.cacheDir, "region_task_${System.nanoTime()}.png")
        val command = "CLASSPATH=${quote(classpath)} exec /system/bin/app_process /system/bin " +
            "${RegionCaptureRootHelper::class.java.name} $taskId $displayId $displayWidth $displayHeight ${quote(output.absolutePath)}"
        for (su in suCandidates) {
            var process: Process? = null
            try {
                val active = ProcessBuilder(su, "-c", command).redirectErrorStream(true).start()
                process = active
                val out = ByteArrayOutputStream()
                val reader = thread(isDaemon = true, name = "dsh-region-root-shot") {
                    runCatching { active.inputStream.use { it.copyTo(out, 64 * 1024) } }
                }
                if (!active.waitFor(10, TimeUnit.SECONDS)) {
                    active.destroyForcibly()
                    Log.w(TAG, "root app_process capture timed out via $su")
                    continue
                }
                reader.join(1_500)
                val text = out.toString(Charsets.UTF_8.name()).trim()
                if (active.exitValue() == 0 && text.contains("OK ")) {
                    val bitmap = BitmapFactory.decodeFile(output.absolutePath)
                    if (bitmap != null) {
                        output.delete()
                        Log.i(TAG, "root app_process capture exit=0 output=${text.lineSequence().last()}")
                        return bitmap
                    }
                }
                if (text.isNotEmpty()) Log.w(TAG, "root app_process capture failed via $su: ${text.takeLast(500)}")
            } catch (error: Throwable) {
                Log.w(TAG, "root app_process capture exception via $su: ${error.javaClass.simpleName}")
            } finally {
                runCatching { process?.destroyForcibly() }
                output.delete()
            }
        }
        return null
    }

    private fun quote(value: String): String = "'" + value.replace("'", "'\\''") + "'"

    private fun captureTaskDirect(taskId: Int, displayId: Int, displayWidth: Int, displayHeight: Int): Bitmap? {
        return try {
            val wmClass = Class.forName("android.view.OplusWindowManager")
            val manager = wmClass.getDeclaredMethod("getInstance").apply { isAccessible = true }.invoke(null)
                ?: return null.also { Log.w(TAG, "oplus capture: no window manager") }
            val optionsClass = Class.forName("com.oplus.app.OplusScreenShotOptions")
            val options = optionsClass.getDeclaredConstructor().apply { isAccessible = true }.newInstance()
            optionsClass.getField("mDisplayId").setInt(options, displayId)
            optionsClass.getField("mFullDisplay").setBoolean(options, false)
            optionsClass.getField("mTasks").set(options, intArrayOf(taskId))
            optionsClass.getField("mSourceCrop").set(options, Rect(0, 0, displayWidth, displayHeight))
            val getScreenshot = wmClass.getDeclaredMethod("getScreenshot", optionsClass).apply { isAccessible = true }
            val result = getScreenshot.invoke(manager, options) ?: return null.also { Log.w(TAG, "oplus capture: null result") }
            val hardware = result.javaClass.getField("mHardwareBuffer").get(result) as? HardwareBuffer
                ?: return null.also { Log.w(TAG, "oplus capture: no hardware buffer") }
            val named = result.javaClass.getField("mColorSpaceNamed").getInt(result)
            try {
                val wrapped = Bitmap.wrapHardwareBuffer(hardware, colorSpace(named)) ?: return null
                try {
                    if (wrapped.config == Bitmap.Config.HARDWARE) {
                        wrapped.copy(Bitmap.Config.ARGB_8888, false)
                    } else {
                        wrapped
                    }
                } finally {
                    if (wrapped.config == Bitmap.Config.HARDWARE) wrapped.recycle()
                }
            } finally {
                hardware.close()
            }
        } catch (error: Throwable) {
            Log.w(TAG, "oplus task capture failed: ${error.javaClass.simpleName}: ${error.message}")
            null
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
