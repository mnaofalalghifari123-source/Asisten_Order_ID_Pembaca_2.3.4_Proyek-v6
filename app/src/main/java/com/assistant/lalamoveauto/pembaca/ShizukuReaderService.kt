package com.assistant.lalamoveauto.pembaca

import android.graphics.BitmapFactory
import android.graphics.Color
import android.os.Parcel
import android.os.Process
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.system.exitProcess

/**
 * Berjalan di proses shell terpisah yang dijalankan Shizuku (uid 2000 / root).
 * Tidak boleh memakai Context aplikasi; hanya API framework & perintah shell.
 */
class ShizukuReaderService : IShizukuReaderService.Stub() {

    companion object {
        // Kode transaksi destroy yang dikirim server Shizuku (FIRST_CALL_TRANSACTION + 16777114).
        private const val SHIZUKU_DESTROY_TRANSACTION = 16777115
        // Cadangan untuk server/varian lama.
        private const val SHIZUKU_DESTROY_TRANSACTION_LEGACY = 16777114

        private const val DUMP_PATH = "/data/local/tmp/asisten_lalamove_ui.xml"
        private const val CAPTURE_PATH = "/data/local/tmp/asisten_lalamove_cap.png"
    }

    override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
        if (code == SHIZUKU_DESTROY_TRANSACTION || code == SHIZUKU_DESTROY_TRANSACTION_LEGACY) {
            destroy()
            return true
        }
        return super.onTransact(code, data, reply, flags)
    }

    override fun destroy() {
        exitProcess(0)
    }

    override fun ping(): Boolean = true

    override fun serviceUid(): Int = Process.myUid()

    override fun dumpWindowXml(): String {
        return try {
            val dumpFile = File(DUMP_PATH)
            if (dumpFile.exists()) dumpFile.delete()
            // Exit code uiautomator berbeda-beda antar ROM, jadi cukup pastikan perintah selesai & file ada.
            runShell("uiautomator dump $DUMP_PATH >/dev/null 2>&1", 8L) ?: return ""
            if (!dumpFile.exists()) return ""
            dumpFile.readText()
        } catch (_: Throwable) {
            ""
        }
    }

    override fun performTap(x: Int, y: Int): Boolean {
        return try {
            runShell("input tap $x $y", 5L) == 0
        } catch (_: Throwable) {
            false
        }
    }

    override fun performSwipe(
        startX: Int,
        startY: Int,
        endX: Int,
        endY: Int,
        durationMs: Int
    ): Boolean {
        return try {
            val safeDuration = durationMs.coerceIn(120, 1200)
            runShell("input swipe $startX $startY $endX $endY $safeDuration", 6L) == 0
        } catch (_: Throwable) {
            false
        }
    }

    override fun detectPaymentColorHint(left: Int, top: Int, right: Int, bottom: Int): Int {
        return try {
            if (runShell("screencap -p $CAPTURE_PATH", 6L) != 0) return 0

            val file = File(CAPTURE_PATH)
            if (!file.exists()) return 0

            val bitmap = BitmapFactory.decodeFile(CAPTURE_PATH) ?: return 0
            val safeLeft = left.coerceIn(0, bitmap.width - 1)
            val safeTop = top.coerceIn(0, bitmap.height - 1)
            val safeRight = right.coerceIn(safeLeft + 1, bitmap.width)
            val safeBottom = bottom.coerceIn(safeTop + 1, bitmap.height)

            var greenScore = 0
            var nonCashScore = 0
            val stepX = ((safeRight - safeLeft) / 16).coerceAtLeast(1)
            val stepY = ((safeBottom - safeTop) / 16).coerceAtLeast(1)

            var x = safeLeft
            while (x < safeRight) {
                var y = safeTop
                while (y < safeBottom) {
                    val pixel = bitmap.getPixel(x, y)
                    val r = Color.red(pixel)
                    val g = Color.green(pixel)
                    val b = Color.blue(pixel)

                    if (g > r + 35 && g > b + 25) {
                        greenScore++
                    } else if ((r > 200 && g in 90..185 && b < 90) || (b > r + 35 && b > g + 15)) {
                        nonCashScore++
                    }
                    y += stepY
                }
                x += stepX
            }
            bitmap.recycle()

            when {
                greenScore > nonCashScore && greenScore >= 4 -> 1
                nonCashScore > greenScore && nonCashScore >= 4 -> 2
                else -> 0
            }
        } catch (_: Throwable) {
            0
        }
    }

    /**
     * Menjalankan perintah shell dengan batas waktu agar binder thread tidak pernah macet.
     * Mengembalikan exit code, atau null bila melewati batas waktu (proses dihentikan paksa).
     */
    private fun runShell(command: String, timeoutSeconds: Long): Int? {
        val process = Runtime.getRuntime().exec(arrayOf("sh", "-c", command))
        return try {
            val finished = process.waitFor(timeoutSeconds, TimeUnit.SECONDS)
            if (!finished) {
                process.destroyForcibly()
                null
            } else {
                process.exitValue()
            }
        } finally {
            try {
                process.inputStream.close()
                process.errorStream.close()
                process.outputStream.close()
            } catch (_: Throwable) {
            }
        }
    }
}
