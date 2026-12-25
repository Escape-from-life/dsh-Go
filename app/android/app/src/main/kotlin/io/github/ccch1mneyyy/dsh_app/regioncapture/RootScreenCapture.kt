package io.github.ccch1mneyyy.dsh_app.regioncapture

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Log
import java.io.ByteArrayOutputStream
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/**
 * Captures one frame through the device's root manager (`su` → `/system/bin/screencap -p`).
 * Returns null when root is unavailable/denied, the command fails, or the PNG cannot be decoded,
 * so the caller can fall back to MediaProjection.
 */
internal object RootScreenCapture {
    private val pngSignature = byteArrayOf(
        0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A,
    )
    private const val TIMEOUT_SECONDS = 30L
    private const val MAX_PNG_BYTES = 64 * 1024 * 1024
    private const val COMMAND = "/system/bin/screencap -p"
    private const val TAG = "DshRegionCapture"

    // Magisk, KernelSU, APatch and custom ROMs expose su in different locations.
    private val candidates = listOf(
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

    private class Attempt(val started: Boolean, val frame: Bitmap?)

    fun capture(): Bitmap? {
        for (su in candidates) {
            val attempt = captureWith(su)
            if (attempt.started) {
                if (attempt.frame != null) Log.i(TAG, "root capture succeeded via $su")
                return attempt.frame
            }
        }
        return null
    }

    private fun captureWith(su: String): Attempt {
        var process: Process? = null
        try {
            val active = try {
                ProcessBuilder(su, "-c", COMMAND).start()
            } catch (_: Exception) {
                return Attempt(false, null)
            }
            process = active
            val output = ByteArrayOutputStream()
            val overflow = AtomicBoolean(false)
            val stdout = thread(isDaemon = true, name = "dsh-root-capture-out") {
                runCatching {
                    active.inputStream.use { input ->
                        val buffer = ByteArray(64 * 1024)
                        while (true) {
                            val count = input.read(buffer)
                            if (count < 0) break
                            if (output.size() + count > MAX_PNG_BYTES) {
                                overflow.set(true)
                                active.destroyForcibly()
                                break
                            }
                            output.write(buffer, 0, count)
                        }
                    }
                }
            }
            // Drain manager/command diagnostics so neither pipe can block.
            thread(isDaemon = true, name = "dsh-root-capture-err") {
                runCatching {
                    active.errorStream.use { input ->
                        val buffer = ByteArray(4096)
                        while (input.read(buffer) >= 0) { /* discard */ }
                    }
                }
            }
            if (!active.waitFor(TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                active.destroyForcibly()
                Log.w(TAG, "root capture timed out via $su")
                return Attempt(true, null)
            }
            stdout.join(2_000)
            if (overflow.get() || active.exitValue() != 0) {
                Log.w(TAG, "root capture failed via $su (exit=${active.exitValue()}, overflow=${overflow.get()})")
                return Attempt(true, null)
            }
            val bytes = output.toByteArray()
            val start = indexOfPng(bytes)
            if (start < 0) {
                Log.w(TAG, "root capture produced no PNG via $su (${bytes.size} bytes)")
                return Attempt(true, null)
            }
            val options = BitmapFactory.Options().apply {
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            val decoded = BitmapFactory.decodeByteArray(bytes, start, bytes.size - start, options)
            if (decoded == null) {
                Log.w(TAG, "root PNG could not be decoded via $su")
            } else {
                Log.i(TAG, "root frame ${decoded.width}x${decoded.height}")
                return Attempt(true, decoded)
            }
            return Attempt(true, null)
        } catch (error: Throwable) {
            Log.w(TAG, "root capture exception via $su: ${error.javaClass.simpleName}")
            return Attempt(process != null, null)
        } finally {
            runCatching { process?.destroyForcibly() }
        }
    }

    private fun indexOfPng(bytes: ByteArray): Int {
        if (bytes.size < pngSignature.size) return -1
        for (index in 0..bytes.size - pngSignature.size) {
            var match = true
            for (offset in pngSignature.indices) {
                if (bytes[index + offset] != pngSignature[offset]) {
                    match = false
                    break
                }
            }
            if (match) return index
        }
        return -1
    }
}
