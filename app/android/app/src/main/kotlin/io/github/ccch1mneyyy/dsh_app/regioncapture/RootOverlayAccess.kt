package io.github.ccch1mneyyy.dsh_app.regioncapture

import android.app.AppOpsManager
import android.content.Context
import android.os.Build
import android.os.Process as AndroidProcess
import android.provider.Settings
import android.util.Log
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * When the accessibility service is off, a rooted device can let this app draw its own
 * TYPE_APPLICATION_OVERLAY selector instead of showing the clipped Activity fallback.
 */
internal object RootOverlayAccess {
    private const val TAG = "DshRegionCapture"

    fun isAllowed(context: Context): Boolean {
        if (Settings.canDrawOverlays(context)) return true
        val appOps = context.getSystemService(AppOpsManager::class.java) ?: return false
        val uid = AndroidProcess.myUid()
        val packageName = context.applicationInfo.packageName
        val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            appOps.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_SYSTEM_ALERT_WINDOW, uid, packageName)
        } else {
            @Suppress("DEPRECATION")
            appOps.checkOpNoThrow(AppOpsManager.OPSTR_SYSTEM_ALERT_WINDOW, uid, packageName)
        }
        return mode == AppOpsManager.MODE_ALLOWED
    }

    fun ensure(context: Context): Boolean {
        if (isAllowed(context)) return true
        val packageName = context.applicationInfo.packageName
        val command = "/system/bin/cmd appops set $packageName SYSTEM_ALERT_WINDOW allow"
        var process: java.lang.Process? = null
        try {
            val active = ProcessBuilder("su", "-c", command).redirectErrorStream(true).start()
            process = active
            thread(isDaemon = true, name = "dsh-region-overlay-grant") {
                runCatching { active.inputStream.use { input -> val buffer = ByteArray(1024); while (input.read(buffer) >= 0) { } } }
            }
            if (!active.waitFor(8, TimeUnit.SECONDS)) {
                active.destroyForcibly()
                Log.w(TAG, "root overlay grant timed out")
                return false
            }
            Log.i(TAG, "root overlay grant exit=${active.exitValue()} allowed=${isAllowed(context)}")
            return isAllowed(context)
        } catch (error: Throwable) {
            Log.w(TAG, "root overlay grant failed: ${error.javaClass.simpleName}")
            return false
        } finally {
            runCatching { process?.destroyForcibly() }
        }
    }
}
