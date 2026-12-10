package com.assistant.lalamoveauto.pembaca

import android.app.Application
import android.os.Process
import android.util.Log
import androidx.appcompat.app.AppCompatDelegate
import kotlin.system.exitProcess

class AsistenApp : Application() {

    override fun onCreate() {
        super.onCreate()
        // Paksa mode gelap konsisten, apa pun pengaturan tema sistem.
        AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_YES)
        installCrashLoopGuard()
        ShizukuBridge.init(this)
    }

    /**
     * Jaring pengaman terakhir: bila proses mati saat (atau karena) floating widget menyala,
     * saklar overlay langsung dimatikan secara sinkron agar onResume() berikutnya tidak
     * menyalakannya lagi (mencegah crash loop seperti di v5).
     */
    private fun installCrashLoopGuard() {
        val previousHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            try {
                val overlayRelated = FloatingWidgetService.isOverlayStarting ||
                    FloatingWidgetService.isOverlayRunning ||
                    mentionsClass(throwable, "FloatingWidgetService")
                if (overlayRelated) {
                    OrderRulesStorage.setOverlayEnabledNow(this, false)
                    OrderRulesStorage.saveCrashNote(
                        this,
                        "Aplikasi sempat berhenti saat Floating Widget aktif " +
                            "(${throwable.javaClass.simpleName}: ${throwable.message ?: "-"}). " +
                            "Widget dimatikan otomatis agar aplikasi tidak crash berulang. " +
                            "Silakan aktifkan lagi saklar widget."
                    )
                }
            } catch (t: Throwable) {
                Log.e("AsistenApp", "Crash guard gagal", t)
            }

            if (previousHandler != null) {
                previousHandler.uncaughtException(thread, throwable)
            } else {
                Process.killProcess(Process.myPid())
                exitProcess(10)
            }
        }
    }

    private fun mentionsClass(throwable: Throwable, simpleName: String): Boolean {
        var current: Throwable? = throwable
        var depth = 0
        while (current != null && depth < 8) {
            if (current.stackTrace.any { it.className.contains(simpleName) }) return true
            current = current.cause
            depth++
        }
        return false
    }
}
