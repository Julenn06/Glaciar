package com.julen.glaciar.core.shizuku

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.RemoteException
import android.os.SystemClock
import com.julen.glaciar.BuildConfig
import kotlin.concurrent.thread
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import rikka.shizuku.Shizuku

sealed interface ShizukuState {
    data object Checking : ShizukuState
    /** Neither the Shizuku app nor a Shizuku-compatible service (such as Sui) is present. */
    data object NotInstalled : ShizukuState
    /** Shizuku is installed but its service is not running (it must be started after each reboot). */
    data object NotRunning : ShizukuState
    /** The running server predates API v11, which this app does not support. */
    data object Unsupported : ShizukuState
    /** @param permanentlyDenied the user chose "deny" permanently; it can only be granted in Shizuku. */
    data class PermissionRequired(val permanentlyDenied: Boolean) : ShizukuState
    data class Ready(val uid: Int, val apiVersion: Int) : ShizukuState {
        val isRoot: Boolean get() = uid == 0
    }
}

enum class PrivilegedFailure { NOT_READY, TIMEOUT, SERVICE_DIED, PERMISSION_REVOKED, REMOTE_ERROR }

sealed interface PrivilegedResult<out T> {
    data class Success<T>(val value: T) : PrivilegedResult<T>
    data class Failure(val reason: PrivilegedFailure, val detail: String?) : PrivilegedResult<Nothing>
}

/**
 * Single owner of the Shizuku connection: binder lifecycle, authorization, and the privileged user
 * service. ViewModels never talk to Shizuku directly; they call use cases that go through here.
 */
class ShizukuManager(
    private val context: Context,
    private val io: CoroutineDispatcher,
) {
    private val _state = MutableStateFlow<ShizukuState>(ShizukuState.Checking)
    val state: StateFlow<ShizukuState> = _state.asStateFlow()

    private val serviceMutex = Mutex()
    @Volatile private var service: IPrivilegedService? = null
    /** El último que se conectó, aunque [service] ya se haya soltado: si Shizuku muere, es quien tiene que recoger. */
    @Volatile private var latest: IPrivilegedService? = null
    @Volatile private var pending: CompletableDeferred<IPrivilegedService>? = null

    private val userServiceArgs = Shizuku.UserServiceArgs(
        ComponentName(context.packageName, PrivilegedService::class.java.name),
    )
        .tag(SERVICE_TAG) // Stable across R8 renaming.
        .processNameSuffix("privileged")
        .daemon(false) // Dies with the app: no privileged process lingers in the background.
        .debuggable(BuildConfig.DEBUG)
        .version(BuildConfig.VERSION_CODE)

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            val bound = binder?.takeIf { it.pingBinder() }?.let(IPrivilegedService.Stub::asInterface)
            service = bound
            if (bound != null) latest = bound
            val waiter = pending ?: return
            if (bound != null) waiter.complete(bound)
            else waiter.completeExceptionally(RemoteException("user service returned no binder"))
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            service = null
        }
    }

    private val binderReceived = Shizuku.OnBinderReceivedListener { refresh() }
    /** Se llama si Shizuku ha muerto pero el proceso privilegiado ha podido devolver lo que vigilaba. */
    var onGivenBack: () -> Unit = {}

    private val binderDead = Shizuku.OnBinderDeadListener {
        val orphan = latest
        latest = null
        service = null
        refresh()
        // Sin Shizuku nadie cerraría ya el proceso privilegiado: aún responde, así que se le pide que recoja y termine.
        if (orphan != null) thread(name = "orphan") {
            if (runCatching { orphan.giveBack() }.getOrDefault(false)) onGivenBack()
            runCatching { orphan.destroy() }
        }
    }
    private val permissionResult = Shizuku.OnRequestPermissionResultListener { requestCode, _ ->
        if (requestCode == PERMISSION_REQUEST_CODE) refresh()
    }

    /** Registers listeners once for the process lifetime. */
    fun start() {
        Shizuku.addBinderReceivedListenerSticky(binderReceived)
        Shizuku.addBinderDeadListener(binderDead)
        Shizuku.addRequestPermissionResultListener(permissionResult)
        startedAt = SystemClock.elapsedRealtime()
        refresh()
        Handler(Looper.getMainLooper()).postDelayed(::refresh, GRACE_MS)
    }

    @Volatile private var startedAt = 0L

    /** Re-evaluates the state. Called on binder events and whenever the app returns to the foreground,
     *  because revoking the permission inside Shizuku produces no callback. */
    fun refresh() {
        val next = computeState().let { state ->
            // En un proceso recién creado el binder llega un instante después: hasta entonces no se sabe, no es que esté parado.
            if (state is ShizukuState.NotRunning && _state.value is ShizukuState.Checking && SystemClock.elapsedRealtime() - startedAt < GRACE_MS) ShizukuState.Checking else state
        }
        if (next !is ShizukuState.Ready) service = null
        _state.value = next
    }

    fun requestPermission() {
        val current = computeState()
        if (current is ShizukuState.PermissionRequired && !current.permanentlyDenied) {
            runCatching { Shizuku.requestPermission(PERMISSION_REQUEST_CODE) }
        }
        _state.value = current
    }

    fun isManagerInstalled(): Boolean = try {
        context.packageManager.getPackageInfo(SHIZUKU_PACKAGE, 0)
        true
    } catch (_: PackageManager.NameNotFoundException) {
        false
    }

    private fun computeState(): ShizukuState {
        val alive = runCatching { Shizuku.pingBinder() }.getOrDefault(false)
        if (!alive) return if (isManagerInstalled()) ShizukuState.NotRunning else ShizukuState.NotInstalled
        return try {
            when {
                Shizuku.isPreV11() -> ShizukuState.Unsupported
                Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED -> ShizukuState.Ready(
                    uid = Shizuku.getUid(),
                    apiVersion = Shizuku.getVersion(),
                )
                else -> ShizukuState.PermissionRequired(permanentlyDenied = Shizuku.shouldShowRequestPermissionRationale())
            }
        } catch (_: RuntimeException) {
            // The binder died between ping and the next call.
            ShizukuState.NotRunning
        }
    }

    /** Runs [block] against the privileged user service, binding it on first use. */
    suspend fun <T> withService(block: (IPrivilegedService) -> T): PrivilegedResult<T> {
        refresh()
        if (_state.value !is ShizukuState.Ready) return PrivilegedResult.Failure(PrivilegedFailure.NOT_READY, null)
        return try {
            val bound = obtainService()
            PrivilegedResult.Success(withContext(io) { block(bound) })
        } catch (e: TimeoutCancellationException) {
            PrivilegedResult.Failure(PrivilegedFailure.TIMEOUT, e.message)
        } catch (e: kotlinx.coroutines.CancellationException) {
            // The caller was cancelled (e.g. left the screen): not a dead service. Dropping the healthy binder
            // here would force a fresh bind for the next operation; let cancellation propagate as it should.
            throw e
        } catch (e: SecurityException) {
            refresh()
            PrivilegedResult.Failure(PrivilegedFailure.PERMISSION_REVOKED, e.message)
        } catch (e: android.os.DeadObjectException) {
            service = null
            PrivilegedResult.Failure(PrivilegedFailure.SERVICE_DIED, e.message)
        } catch (e: RemoteException) {
            service = null
            PrivilegedResult.Failure(PrivilegedFailure.REMOTE_ERROR, e.message)
        } catch (e: RuntimeException) {
            // Shizuku throws IllegalStateException when the binder is gone and wraps RemoteException
            // from bindUserService in a RuntimeException. Never let either crash the caller.
            service = null
            refresh()
            PrivilegedResult.Failure(PrivilegedFailure.SERVICE_DIED, e.message)
        }
    }

    private suspend fun obtainService(): IPrivilegedService = serviceMutex.withLock {
        service?.takeIf { it.asBinder().isBinderAlive }?.let { return@withLock it }
        val waiter = CompletableDeferred<IPrivilegedService>()
        pending = waiter
        try {
            withContext(Dispatchers.Main) { Shizuku.bindUserService(userServiceArgs, connection) }
            withTimeout(BIND_TIMEOUT_MS) { waiter.await() }
        } finally {
            pending = null
        }
    }

    companion object {
        const val SHIZUKU_PACKAGE = "moe.shizuku.privileged.api"
        const val SHIZUKU_WEBSITE = "https://shizuku.rikka.app/"
        private const val SERVICE_TAG = "glaciar-privileged"
        private const val PERMISSION_REQUEST_CODE = 0x474C
        private const val BIND_TIMEOUT_MS = 15_000L
        private const val GRACE_MS = 1_500L
    }
}
