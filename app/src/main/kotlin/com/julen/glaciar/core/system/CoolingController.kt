package com.julen.glaciar.core.system

import android.content.Context
import android.hardware.display.DisplayManager
import android.view.Display
import com.julen.glaciar.core.data.GlaciarDao
import com.julen.glaciar.core.data.HistoryEntry
import com.julen.glaciar.core.data.HistoryKind
import com.julen.glaciar.core.data.SavedSetting
import com.julen.glaciar.core.shizuku.Op
import com.julen.glaciar.core.shizuku.Privileged
import com.julen.glaciar.domain.CoolingPolicy
import com.julen.glaciar.domain.Link
import com.julen.glaciar.domain.SettingKey
import com.julen.glaciar.domain.SettingsAllowList
import com.julen.glaciar.domain.SettingsTable
import com.julen.glaciar.domain.Tweaks
import kotlin.math.roundToInt
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

enum class CoolingAction { STOPPED_APPS, REFRESH_60, POWER_SAVE }

/** Por qué no ha arrancado. Sin medidas no hay sesión: no se finge que está enfriando. */
enum class CoolingProblem { NOT_READY, NOT_RESTORED, NOTHING_APPLIED, NOTHING_LEFT, LOST }

data class CoolingSession(
    val startedAt: Long,
    val endsAt: Long,
    val startTemperature: Float?,
    val target: Float?,
    val samples: List<Float>,
    /** Solo las medidas cuyo efecto se ha comprobado. */
    val actions: Set<CoolingAction>,
    /** El ahorro de batería ya estaba puesto: ni se activa ni se quita al terminar. */
    val alreadySaving: Boolean = false,
    /** Frecuencia real de la pantalla ahora, leída del propio panel y no del ajuste. */
    val displayHz: Int = 0,
)

/**
 * Modo frío. Ningún programa enfría un móvil: se enfría solo si genera menos calor. Esto quita de en medio lo que lo
 * genera (apps que gastan CPU, 120 Hz, rendimiento máximo), lo mide y devuelve todo a su sitio al terminar.
 *
 * Tres redes para no dejar nunca la pantalla a 60 Hz: el proceso privilegiado lo devuelve en cuanto muere la app; si
 * también muere él, lo hace la app al volver a abrirse; y si nadie la abre, una tarea programada.
 */
class CoolingController(
    private val context: Context,
    private val privileged: Privileged,
    private val writer: SettingsWriter,
    private val apps: AppsRepository,
    private val monitor: DeviceMonitor,
    private val dao: GlaciarDao,
) {
    private val _session = MutableStateFlow<CoolingSession?>(null)
    val session: StateFlow<CoolingSession?> = _session.asStateFlow()
    private val lock = Mutex()
    private val lost = MutableStateFlow(false)
    /** Frecuencias que hay que devolver al terminar la sesión en marcha. */
    private var watched: Map<SettingKey, String?> = emptyMap()

    private val _problem = MutableStateFlow<CoolingProblem?>(null)
    val problem: StateFlow<CoolingProblem?> = _problem.asStateFlow()

    /** Ha terminado, pero queda algún ajuste sin devolver. */
    val pendingRestore: Flow<Boolean> = combine(dao.savedScopes(), _session) { scopes, now -> now == null && (SCOPE in scopes || SCOPE_POWER in scopes) }.distinctUntilChanged()

    /** Arranca el servicio en primer plano, que es quien ejecuta [run]. */
    fun start(stopPackages: List<String> = emptyList()) = CoolingService.start(context, stopPackages)
    fun stop() = CoolingService.stop(context)

    /** Aplica las medidas y vigila hasta alcanzar el objetivo o agotar el tiempo. Cancelarla también restaura. */
    suspend fun run(stopPackages: List<String>): Unit = lock.withLock {
        _problem.value = null
        lost.value = false
        if (!privileged.awaitReady(READY_MS)) { _problem.value = CoolingProblem.NOT_READY; return }
        // Si una sesión anterior murió a medias, sus 60 Hz no pueden pasar por el valor original de esta.
        if (!withContext(NonCancellable) { alreadyGivenBack() || restoreSettings() }) { _problem.value = CoolingProblem.NOT_RESTORED; return }
        val before = monitor.readStats()
        val now = System.currentTimeMillis()
        val target = before.batteryTemperature?.let(CoolingPolicy::target)
        _session.value = CoolingSession(now, now + CoolingPolicy.MAX_MINUTES * 60_000L, before.batteryTemperature, target, emptyList(), emptySet(), before.powerSave, displayHz())
        // Anterior al primer cambio: si algo muere entre medias, la tarea ya está puesta.
        CoolingRestoreWorker.scheduleSafetyNet(context)
        try {
            val nothingLeft = applyMeasures(stopPackages, before.powerSave, now)
            if (_session.value?.actions.isNullOrEmpty()) { _problem.value = if (nothingLeft) CoolingProblem.NOTHING_LEFT else CoolingProblem.NOTHING_APPLIED; return }
            while (System.currentTimeMillis() < (_session.value?.endsAt ?: 0)) {
                val temperature = monitor.readStats().batteryTemperature
                _session.update { it?.copy(samples = (it.samples + listOfNotNull(temperature)).takeLast(MAX_SAMPLES), displayHz = displayHz()) }
                val current = _session.value ?: break
                if (lost.value || !privileged.isReady) { _problem.value = CoolingProblem.LOST; break }
                if (current.target != null && CoolingPolicy.isDone(current.samples, current.target)) break
                // Si el proceso privilegiado se ha caído, el que lo sustituye no sabe qué tiene que devolver.
                privileged.guard(watched, saver = CoolingAction.POWER_SAVE in current.actions, now)
                withTimeoutOrNull(SAMPLE_MS) { lost.first { it } }
            }
        } finally {
            withContext(NonCancellable) {
                if (restoreSettings()) CoolingRestoreWorker.cancel(context) else CoolingRestoreWorker.retryNow(context)
                val end = monitor.readStats().batteryTemperature
                val start = before.batteryTemperature
                if (_problem.value == null && start != null && end != null) {
                    // Décimas de grado: bytes = inicio, count = final.
                    dao.addHistory(HistoryEntry(at = System.currentTimeMillis(), kind = HistoryKind.COOLING.name, bytes = (start * 10).toLong(), count = (end * 10).toInt()))
                }
                _session.value = null
            }
        }
    }

    /** @return true si no había nada que bajar: ni la frecuencia ni el ahorro. */
    private suspend fun applyMeasures(stopPackages: List<String>, wasSaving: Boolean, id: Long): Boolean {
        val min = SettingsAllowList.minRefreshKey
        val keys = SettingsAllowList.refreshKeys + min
        // Las claves de HyperOS solo se tocan si este móvil las usa.
        val current = privileged.readSettings(keys)?.filter { (key, value) ->
            if (key == min) CoolingPolicy.holdsFast(value) else key.table == SettingsTable.SYSTEM || value != null
        }
        val faster = current?.filterValues { !Tweaks.sameValue(it, SLOW) }.orEmpty()
        watched = faster
        dao.saveOriginal(SavedSetting(SCOPE_ID, "cooling", "session", "$id", 0))
        // Sin nadie que lo devuelva si la app muere, no se cambia nada.
        if (!privileged.guard(faster, saver = !wasSaving, id)) return false
        if (stopPackages.count { apps.forceStop(it) } > 0) mark(CoolingAction.STOPPED_APPS)
        if (faster.isNotEmpty() && writer.apply(SCOPE, faster.keys.map { it to SLOW }, faster, Link.LOOSE)) {
            val after = privileged.readSettings(faster.keys)
            if (after != null && after.values.any { Tweaks.sameValue(it, SLOW) }) mark(CoolingAction.REFRESH_60)
        }

        if (!wasSaving) {
            dao.saveOriginal(SavedSetting(SCOPE_POWER, "power", "save", "0", 0))
            privileged.onSystem(Op.POWER_SAVE_ON)
            // Android rechaza el ahorro mientras el móvil está cargando: solo se anuncia si se ha activado de verdad.
            if (awaitSaver(true)) mark(CoolingAction.POWER_SAVE)
            // Lo que no se ha llegado a poner no hay que quitarlo: podría ponerlo después el propio usuario.
            else if (turnSaverOff()) privileged.guard(faster, saver = false, id)
        }
        return current != null && faster.isEmpty() && wasSaving
    }

    private fun mark(action: CoolingAction) = _session.update { it?.copy(actions = it.actions + action) }

    /** Los hercios a los que se dibuja, no los del modo: HyperOS baja a 60 sin salir del modo de 120. */
    private fun displayHz(): Int = context.getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)?.refreshRate?.roundToInt() ?: 0

    private suspend fun awaitSaver(on: Boolean): Boolean = withTimeoutOrNull(SAVER_MS) { while (monitor.readStats().powerSave != on) delay(200); true } ?: false

    private suspend fun turnSaverOff(): Boolean {
        // Aunque parezca apagado se ordena igual: la orden de encenderlo puede llegar tarde.
        val sent = privileged.onSystem(Op.POWER_SAVE_OFF).ok
        val off = awaitSaver(false)
        if (sent && off) dao.forget(SCOPE_POWER)
        return sent && off
    }

    /** @return true si no queda nada por devolver. */
    private suspend fun restoreSettings(): Boolean {
        // El ahorro va primero: HyperOS puede anotar la frecuencia al activarlo y reponerla al quitarlo, y repondría 60.
        val hadSaver = dao.saved(SCOPE_POWER).isNotEmpty()
        val saver = !hadSaver || turnSaverOff()
        val originals = writer.store.saved(SCOPE)
        if (originals.isNotEmpty()) {
            if (hadSaver) delay(SETTLE_MS)
            if (!writer.restore(SCOPE, Link.LOOSE, ours = SLOW)) return false
            if (hadSaver) {
                delay(SETTLE_MS)
                val now = privileged.readSettings(originals.map { it.key }) ?: return false
                val undone = originals.filter { Tweaks.sameValue(now[it.key], SLOW) && !Tweaks.sameValue(it.value, SLOW) }
                undone.forEachIndexed { i, original -> writer.store.save(SCOPE, i, original) }
                if (undone.isNotEmpty() && !writer.restore(SCOPE, Link.LOOSE, ours = SLOW)) return false
            }
        }
        if (saver) { privileged.guard(null, saver = false); dao.forget(SCOPE_ID) }
        return saver
    }

    /**
     * Al morir la app, el proceso privilegiado lo devuelve todo pero no puede borrar los apuntes. Sin mirar su nota,
     * al volver se desharía el ahorro o los 60 Hz que el usuario haya puesto después por su cuenta.
     */
    private suspend fun alreadyGivenBack(): Boolean {
        val id = dao.saved(SCOPE_ID).firstOrNull()?.value?.toLongOrNull() ?: return false
        if (privileged.givenBack() != id) return false
        forgetAll()
        return true
    }

    private suspend fun forgetAll() = listOf(SCOPE, SCOPE_POWER, SCOPE_ID).forEach { dao.forget(it) }

    /** El proceso privilegiado ya lo ha devuelto todo y lo ha comprobado: no queda nada apuntado. */
    suspend fun onGivenBack() {
        lost.value = true
        // Espera a que termine la sesión que hubiera: así no borra lo que anote la siguiente.
        lock.withLock { forgetAll(); CoolingRestoreWorker.cancel(context) }
    }

    /** Hay una frecuencia bajada por el modo frío, aunque la sesión muriera sin poder devolverla. */
    suspend fun isHoldingScreen(): Boolean = _session.value != null || dao.saved(SCOPE).isNotEmpty()

    /** Devuelve lo que quedó cambiado si Android mató la app a medias. Con una sesión en marcha no hace nada. */
    suspend fun recover(): Boolean {
        if (!lock.tryLock()) return true
        return try {
            withContext(NonCancellable) {
                if (dao.saved(SCOPE).isEmpty() && dao.saved(SCOPE_POWER).isEmpty()) true
                else privileged.isReady && (alreadyGivenBack() || restoreSettings())
            }.also { if (it) CoolingRestoreWorker.cancel(context) }
        } finally {
            lock.unlock()
        }
    }

    private companion object {
        const val SCOPE = "cooling"
        const val SCOPE_POWER = "cooling_power"
        const val SCOPE_ID = "cooling_session"
        const val SLOW = CoolingPolicy.SLOW_RATE
        const val SAMPLE_MS = 5_000L
        const val READY_MS = 4_000L
        const val SAVER_MS = 3_000L
        const val SETTLE_MS = 700L
        const val MAX_SAMPLES = 400
    }
}
