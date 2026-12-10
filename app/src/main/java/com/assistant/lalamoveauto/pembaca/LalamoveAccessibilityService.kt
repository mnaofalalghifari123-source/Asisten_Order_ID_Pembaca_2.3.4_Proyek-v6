package com.assistant.lalamoveauto.pembaca

import android.accessibilityservice.AccessibilityService
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Toast
import java.util.concurrent.atomic.AtomicBoolean

class LalamoveAccessibilityService : AccessibilityService() {

    companion object {
        const val TARGET_PACKAGE = LalamoveLauncher.PACKAGE

        private const val TAG = "LalamoveA11y"
        private const val WATCHER_INTERVAL_MS = 850L
        private const val SHELL_DUMP_MIN_INTERVAL_MS = 2500L
        private const val RECENT_TARGET_EVENT_MS = 8000L
        private const val MIN_READABLE_TEXTS = 3
        private const val SKIP_SUMMARY_MIN_INTERVAL_MS = 1500L

        @Volatile
        var isServiceRunning: Boolean = false
            private set
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private var workerThread: HandlerThread? = null

    // Semua pembacaan layar, panggilan shell Shizuku, dan gestur berjalan di satu thread latar
    // (bukan main thread) agar aplikasi tidak pernah ANR / "tidak merespons".
    @Volatile
    private var worker: Handler? = null
    private val evaluationQueued = AtomicBoolean(false)

    @Volatile
    private var lastTriggerTimestamp = 0L

    @Volatile
    private var lastTargetEventAt = 0L

    @Volatile
    private var lastShellDumpAt = 0L

    @Volatile
    private var lastSkipSavedAt = 0L

    @Volatile
    private var lastSkipSummary = ""

    private val watcherRunnable = object : Runnable {
        override fun run() {
            val rules = OrderRulesStorage.load(applicationContext)
            if (rules.enabled) {
                ShizukuBridge.ensureBound(applicationContext)
                safeEvaluate(rules)
            }
            worker?.postDelayed(this, WATCHER_INTERVAL_MS)
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        isServiceRunning = true
        ShizukuBridge.init(applicationContext)

        val thread = HandlerThread("asisten-order-evaluator").also { it.start() }
        workerThread = thread
        val handler = Handler(thread.looper)
        worker = handler
        handler.postDelayed(watcherRunnable, WATCHER_INTERVAL_MS)

        if (ShizukuBridge.hasPermission()) {
            ShizukuBridge.bindService(applicationContext)
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val pkg = event?.packageName?.toString() ?: return
        if (pkg != TARGET_PACKAGE) return
        lastTargetEventAt = SystemClock.elapsedRealtime()

        val handler = worker ?: return
        // Gabungkan event yang beruntun menjadi satu evaluasi di thread latar.
        if (evaluationQueued.compareAndSet(false, true)) {
            handler.post {
                evaluationQueued.set(false)
                val rules = OrderRulesStorage.load(applicationContext)
                if (rules.enabled) {
                    safeEvaluate(rules)
                }
            }
        }
    }

    override fun onInterrupt() {
    }

    override fun onDestroy() {
        isServiceRunning = false
        worker?.removeCallbacksAndMessages(null)
        worker = null
        workerThread?.quitSafely()
        workerThread = null
        ShizukuBridge.unbindService()
        super.onDestroy()
    }

    private fun safeEvaluate(rules: OrderRules) {
        try {
            evaluateAndTrigger(rules)
        } catch (t: Throwable) {
            Log.w(TAG, "Evaluasi order gagal", t)
        }
    }

    private fun evaluateAndTrigger(rules: OrderRules) {
        val now = System.currentTimeMillis()
        if (now - lastTriggerTimestamp < rules.cooldownMs) return

        val shizuku = ShizukuBridge.readerService
        val root = findLalamoveRoot()

        // 1. Pembacaan standar melalui AccessibilityNodeInfo
        var result: OrderEvaluation = if (root != null) {
            ScreenOrderCheck.analyzeAccessibility(root, rules, shizuku)
        } else {
            OrderEvaluation.NoOrderVisible(0)
        }

        // 2. Jalur cadangan Shizuku Shell: HANYA bila aksesibilitas tidak bisa membaca isi layar
        //    (bukan setiap kali order tidak cocok), dibatasi frekuensinya, dan hanya saat Lalamove di layar.
        if (result is OrderEvaluation.NoOrderVisible && result.readableTexts < MIN_READABLE_TEXTS && shizuku != null) {
            val elapsed = SystemClock.elapsedRealtime()
            val lalamoveOnScreen = root != null || elapsed - lastTargetEventAt < RECENT_TARGET_EVENT_MS
            if (lalamoveOnScreen && elapsed - lastShellDumpAt >= SHELL_DUMP_MIN_INTERVAL_MS) {
                lastShellDumpAt = elapsed
                val xml = try {
                    shizuku.dumpWindowXml()
                } catch (_: Throwable) {
                    ""
                }
                if (xml.contains(TARGET_PACKAGE)) {
                    result = ScreenOrderCheck.analyzeXml(xml, rules, shizuku)
                }
            }
        }

        when (result) {
            is OrderEvaluation.Matched -> trigger(result.order, rules)
            is OrderEvaluation.Rejected -> rememberSkip(result)
            is OrderEvaluation.NoOrderVisible -> Unit
        }
    }

    private fun trigger(order: ParsedOrder, rules: OrderRules) {
        val rect = order.actionRect ?: return
        lastTriggerTimestamp = System.currentTimeMillis()
        GestureExecutor.performAcceptAction(this, rect, rules.useSwipeGesture)
        OrderRulesStorage.saveLastMatchedSummary(applicationContext, order.summary)

        mainHandler.post {
            Toast.makeText(
                applicationContext,
                "Order cocok diambil: ${order.summary}",
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    private fun rememberSkip(result: OrderEvaluation.Rejected) {
        val summary = "${result.reason} • ${result.order.summary}"
        val elapsed = SystemClock.elapsedRealtime()
        if (summary == lastSkipSummary || elapsed - lastSkipSavedAt < SKIP_SUMMARY_MIN_INTERVAL_MS) return
        lastSkipSummary = summary
        lastSkipSavedAt = elapsed
        OrderRulesStorage.saveLastSkippedSummary(applicationContext, summary)
    }

    /**
     * Root jendela Lalamove Driver. Bila jendela aktif adalah overlay/aplikasi lain,
     * cari jendela milik Lalamove dari daftar jendela interaktif.
     */
    private fun findLalamoveRoot(): AccessibilityNodeInfo? {
        val active = try {
            rootInActiveWindow
        } catch (_: Throwable) {
            null
        }
        if (active?.packageName?.toString() == TARGET_PACKAGE) return active

        val windowList = try {
            windows
        } catch (_: Throwable) {
            null
        } ?: return null

        for (window in windowList) {
            val windowRoot = try {
                window.root
            } catch (_: Throwable) {
                null
            } ?: continue
            if (windowRoot.packageName?.toString() == TARGET_PACKAGE) return windowRoot
        }
        return null
    }
}
