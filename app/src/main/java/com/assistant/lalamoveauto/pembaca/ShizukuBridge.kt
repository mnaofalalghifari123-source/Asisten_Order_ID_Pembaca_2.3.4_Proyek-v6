package com.assistant.lalamoveauto.pembaca

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import rikka.shizuku.Shizuku
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Jembatan ke proses shell Shizuku ([ShizukuReaderService]).
 *
 * - Status koneksi dikirim ke semua [ConnectionListener] begitu onServiceConnected /
 *   onServiceDisconnected / binder mati / timeout terjadi.
 * - Koneksi diverifikasi dengan [IShizukuReaderService.ping] sebelum dianggap TERHUBUNG.
 * - Setiap kegagalan menghasilkan pesan error spesifik di [statusMessage].
 */
object ShizukuBridge {

    enum class State {
        /** Server Shizuku tidak berjalan / binder belum diterima. */
        UNAVAILABLE,

        /** Shizuku berjalan tetapi aplikasi ini belum diberi izin. */
        NO_PERMISSION,

        /** Diizinkan, belum ada proses shell yang terhubung. */
        IDLE,

        /** bindUserService sudah dipanggil, menunggu onServiceConnected. */
        BINDING,

        /** Proses shell hidup dan ping() berhasil. */
        CONNECTED,

        /** Binding gagal / terputus / timeout. Lihat [statusMessage]. */
        FAILED
    }

    fun interface ConnectionListener {
        /** Bisa dipanggil dari thread mana pun. Pemanggil wajib pindah ke UI thread sendiri. */
        fun onShizukuStateChanged(state: State, message: String)
    }

    private const val TAG = "ShizukuBridge"
    private const val BIND_TIMEOUT_MS = 15_000L
    private const val AUTO_RETRY_BACKOFF_MS = 30_000L
    private const val MIN_USER_SERVICE_SERVER_VERSION = 10

    private val mainHandler = Handler(Looper.getMainLooper())
    private val listeners = CopyOnWriteArraySet<ConnectionListener>()
    private val initialized = AtomicBoolean(false)
    private val lock = Any()

    @Volatile
    var readerService: IShizukuReaderService? = null
        private set

    @Volatile
    var state: State = State.IDLE
        private set

    @Volatile
    var statusMessage: String = "Belum dihubungkan"
        private set

    @Volatile
    var shellUid: Int = -1
        private set

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var bindingInProgress = false

    @Volatile
    private var intentionalUnbind = false

    @Volatile
    private var lastBindAttemptAt = 0L

    @Volatile
    private var lastFailureAt = 0L

    private var userServiceArgs: Shizuku.UserServiceArgs? = null
    private var linkedBinder: IBinder? = null

    private val deathRecipient = IBinder.DeathRecipient {
        synchronized(lock) {
            readerService = null
            linkedBinder = null
            bindingInProgress = false
        }
        markFailed("Proses shell Shizuku berhenti (binder mati). Ketuk \"Izin & Hubungkan Shizuku Shell\" untuk menyambung ulang.")
    }

    private val bindTimeoutRunnable = Runnable {
        val timedOut = synchronized(lock) {
            val stuck = bindingInProgress && readerService == null
            if (stuck) bindingInProgress = false
            stuck
        }
        if (timedOut) {
            unbindQuietly()
            markFailed(
                "Timeout ${BIND_TIMEOUT_MS / 1000} detik: proses shell Shizuku tidak merespons. " +
                    "Buka aplikasi Shizuku, pastikan statusnya \"berjalan\", lalu ketuk tombol hubungkan lagi. " +
                    "Jika tetap gagal, hentikan lalu jalankan ulang Shizuku."
            )
        }
    }

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            mainHandler.removeCallbacks(bindTimeoutRunnable)
            handleConnected(service)
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            if (bindingInProgress) {
                // Sisa event dari koneksi lama, sementara binding baru sedang berjalan: abaikan.
                return
            }
            mainHandler.removeCallbacks(bindTimeoutRunnable)
            clearConnection()
            if (intentionalUnbind) {
                intentionalUnbind = false
                updateState(State.IDLE, "Koneksi shell ditutup.")
            } else {
                markFailed("Layanan shell Shizuku terputus (onServiceDisconnected). Akan disambung ulang otomatis.")
            }
        }

        override fun onBindingDied(name: ComponentName?) {
            if (bindingInProgress) return
            mainHandler.removeCallbacks(bindTimeoutRunnable)
            clearConnection()
            markFailed("Binding layanan shell mati (onBindingDied). Ketuk tombol hubungkan untuk mencoba lagi.")
        }
    }

    private val binderReceivedListener = Shizuku.OnBinderReceivedListener {
        val context = appContext
        if (context != null && hasPermission()) {
            bindService(context)
        } else {
            publishDerivedState()
        }
    }

    private val binderDeadListener = Shizuku.OnBinderDeadListener {
        mainHandler.removeCallbacks(bindTimeoutRunnable)
        clearConnection()
        updateState(State.UNAVAILABLE, "Server Shizuku berhenti. Jalankan ulang Shizuku lalu hubungkan kembali.")
    }

    /**
     * Wajib dipanggil sekali (idempoten) dari Application / Activity / Service sebelum memakai bridge.
     */
    fun init(context: Context) {
        appContext = context.applicationContext
        if (!initialized.compareAndSet(false, true)) return
        try {
            Shizuku.addBinderReceivedListenerSticky(binderReceivedListener)
            Shizuku.addBinderDeadListener(binderDeadListener)
        } catch (t: Throwable) {
            Log.w(TAG, "Gagal mendaftarkan listener Shizuku", t)
        }
    }

    fun addConnectionListener(listener: ConnectionListener) {
        listeners.add(listener)
    }

    fun removeConnectionListener(listener: ConnectionListener) {
        listeners.remove(listener)
    }

    fun isShizukuAvailable(): Boolean {
        return try {
            Shizuku.pingBinder()
        } catch (_: Throwable) {
            false
        }
    }

    fun hasPermission(): Boolean {
        return try {
            isShizukuAvailable() &&
                Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
        } catch (_: Throwable) {
            false
        }
    }

    /** True bila pengguna menolak izin secara permanen ("jangan tanya lagi") di dialog Shizuku. */
    fun isPermissionPermanentlyDenied(): Boolean {
        return try {
            isShizukuAvailable() && Shizuku.shouldShowRequestPermissionRationale()
        } catch (_: Throwable) {
            false
        }
    }

    fun requestPermission(requestCode: Int) {
        try {
            if (isShizukuAvailable() && !hasPermission()) {
                Shizuku.requestPermission(requestCode)
            }
        } catch (t: Throwable) {
            markFailed("Gagal meminta izin Shizuku: ${describe(t)}")
        }
    }

    /** Cek ringan tanpa IPC: ada proxy & binder-nya masih hidup. */
    fun isConnected(): Boolean {
        val service = readerService ?: return false
        return try {
            service.asBinder().isBinderAlive
        } catch (_: Throwable) {
            false
        }
    }

    /**
     * Ping nyata ke proses shell (IPC). Bila gagal, status otomatis berubah menjadi FAILED.
     */
    fun pingNow(): Boolean {
        val service = readerService ?: return false
        val alive = try {
            service.asBinder().isBinderAlive && service.ping()
        } catch (t: Throwable) {
            clearConnection()
            markFailed("ping() ke proses shell gagal: ${describe(t)}")
            return false
        }
        if (!alive) {
            clearConnection()
            markFailed("Proses shell tidak merespons ping().")
        }
        return alive
    }

    /** Status terkini yang sudah direkonsiliasi dengan kondisi server Shizuku saat ini. */
    fun currentState(): State {
        if (!isShizukuAvailable()) return State.UNAVAILABLE
        if (!hasPermission()) return State.NO_PERMISSION
        return when (val current = state) {
            State.CONNECTED -> if (isConnected()) State.CONNECTED else State.FAILED
            State.UNAVAILABLE, State.NO_PERMISSION -> if (isConnected()) State.CONNECTED else State.IDLE
            else -> current
        }
    }

    fun describeShellUid(): String = when (shellUid) {
        0 -> "uid 0 • root"
        2000 -> "uid 2000 • shell"
        -1 -> "uid tidak diketahui"
        else -> "uid $shellUid"
    }

    fun serverInfo(): String {
        return try {
            val version = Shizuku.getVersion()
            val mode = when (Shizuku.getUid()) {
                0 -> "root"
                2000 -> "ADB/Wireless debugging"
                else -> "uid ${Shizuku.getUid()}"
            }
            "Shizuku v$version • mode $mode"
        } catch (_: Throwable) {
            "Server Shizuku tidak terbaca"
        }
    }

    /** Hubungkan bila belum (dengan jeda coba-ulang otomatis setelah gagal). */
    fun bindService(context: Context): Boolean = bindInternal(context, force = false)

    /** Paksa sambung ulang sekarang (dipakai tombol di MainActivity). */
    fun reconnect(context: Context): Boolean = bindInternal(context, force = true)

    /** Dipanggil berkala oleh layanan aksesibilitas. */
    fun ensureBound(context: Context) {
        if (readerService == null && hasPermission()) {
            bindInternal(context, force = false)
        }
    }

    private fun bindInternal(context: Context, force: Boolean): Boolean {
        appContext = context.applicationContext
        if (!isShizukuAvailable()) {
            updateState(State.UNAVAILABLE, "Shizuku belum berjalan. Buka aplikasi Shizuku lalu tekan Start.")
            return false
        }
        if (!hasPermission()) {
            updateState(State.NO_PERMISSION, "Aplikasi ini belum diberi izin oleh Shizuku.")
            return false
        }

        synchronized(lock) {
            if (isConnected()) {
                if (state != State.CONNECTED) {
                    updateState(State.CONNECTED, connectedMessage())
                }
                return true
            }

            val now = SystemClock.elapsedRealtime()
            if (!force && bindingInProgress && now - lastBindAttemptAt < BIND_TIMEOUT_MS) {
                return true
            }
            if (!force && state == State.FAILED && now - lastFailureAt < AUTO_RETRY_BACKOFF_MS) {
                return false
            }

            val serverVersion = try {
                Shizuku.getVersion()
            } catch (_: Throwable) {
                -1
            }
            if (serverVersion in 0 until MIN_USER_SERVICE_SERVER_VERSION) {
                markFailed("Versi server Shizuku ($serverVersion) terlalu lama untuk UserService. Perbarui aplikasi Shizuku ke versi 13+.")
                return false
            }

            if (force) {
                unbindQuietly()
            }

            return try {
                val args = userServiceArgs ?: buildArgs(context).also { userServiceArgs = it }
                intentionalUnbind = false
                bindingInProgress = true
                lastBindAttemptAt = now
                updateState(State.BINDING, "Menghubungkan ke proses shell Shizuku…")
                mainHandler.removeCallbacks(bindTimeoutRunnable)
                mainHandler.postDelayed(bindTimeoutRunnable, BIND_TIMEOUT_MS)
                Shizuku.bindUserService(args, connection)
                true
            } catch (t: Throwable) {
                bindingInProgress = false
                mainHandler.removeCallbacks(bindTimeoutRunnable)
                markFailed("bindUserService gagal: ${describe(t)}")
                false
            }
        }
    }

    fun unbindService() {
        mainHandler.removeCallbacks(bindTimeoutRunnable)
        val args = userServiceArgs
        if (args != null) {
            intentionalUnbind = true
            try {
                Shizuku.unbindUserService(args, connection, true)
            } catch (_: Throwable) {
            }
        }
        clearConnection()
        updateState(State.IDLE, "Koneksi shell ditutup.")
    }

    private fun buildArgs(context: Context): Shizuku.UserServiceArgs {
        return Shizuku.UserServiceArgs(
            ComponentName(context.packageName, ShizukuReaderService::class.java.name)
        )
            .daemon(false)
            .processNameSuffix("reader_shell")
            .debuggable(BuildConfig.DEBUG)
            .version(BuildConfig.VERSION_CODE)
    }

    private fun handleConnected(binder: IBinder?) {
        if (binder == null || !binder.pingBinder()) {
            clearConnection()
            markFailed("Shizuku mengembalikan binder kosong/mati. Pastikan aplikasi Shizuku versi terbaru sedang berjalan.")
            return
        }

        val reader = IShizukuReaderService.Stub.asInterface(binder)
        val pingOk = try {
            reader.ping()
        } catch (t: Throwable) {
            clearConnection()
            markFailed("Proses shell tersambung tetapi ping() gagal: ${describe(t)}")
            return
        }
        if (!pingOk) {
            clearConnection()
            markFailed("Proses shell tersambung tetapi ping() mengembalikan false.")
            return
        }

        val uid = try {
            reader.serviceUid()
        } catch (_: Throwable) {
            -1
        }

        try {
            binder.linkToDeath(deathRecipient, 0)
        } catch (_: Throwable) {
        }

        synchronized(lock) {
            readerService = reader
            linkedBinder = binder
            shellUid = uid
            bindingInProgress = false
        }
        updateState(State.CONNECTED, connectedMessage())
    }

    private fun connectedMessage(): String =
        "Proses shell aktif • ping OK • ${describeShellUid()}"

    private fun clearConnection() {
        synchronized(lock) {
            try {
                linkedBinder?.unlinkToDeath(deathRecipient, 0)
            } catch (_: Throwable) {
            }
            linkedBinder = null
            readerService = null
            bindingInProgress = false
        }
    }

    private fun unbindQuietly() {
        val args = userServiceArgs ?: return
        try {
            intentionalUnbind = true
            Shizuku.unbindUserService(args, connection, false)
        } catch (_: Throwable) {
        }
        clearConnection()
    }

    private fun publishDerivedState() {
        when (val derived = currentState()) {
            State.UNAVAILABLE -> updateState(derived, "Shizuku belum berjalan.")
            State.NO_PERMISSION -> updateState(derived, "Aplikasi ini belum diberi izin oleh Shizuku.")
            else -> updateState(derived, statusMessage)
        }
    }

    private fun markFailed(message: String) {
        lastFailureAt = SystemClock.elapsedRealtime()
        updateState(State.FAILED, message)
    }

    private fun updateState(newState: State, message: String) {
        state = newState
        statusMessage = message
        if (newState == State.FAILED) {
            Log.w(TAG, message)
        } else {
            Log.i(TAG, "$newState: $message")
        }
        for (listener in listeners) {
            try {
                listener.onShizukuStateChanged(newState, message)
            } catch (t: Throwable) {
                Log.w(TAG, "Listener Shizuku melempar error", t)
            }
        }
    }

    private fun describe(t: Throwable): String {
        val detail = t.message?.take(160)
        return if (detail.isNullOrBlank()) t.javaClass.simpleName else "${t.javaClass.simpleName}: $detail"
    }
}
