package com.julen.glaciar.core.system

import android.content.Context
import com.julen.glaciar.core.data.GlaciarDao
import com.julen.glaciar.core.data.HistoryEntry
import com.julen.glaciar.core.data.HistoryKind
import com.julen.glaciar.core.data.SavedSetting
import com.julen.glaciar.core.shizuku.Op
import com.julen.glaciar.core.shizuku.Privileged
import com.julen.glaciar.domain.CoolingPolicy
import com.julen.glaciar.domain.SettingsAllowList
import com.julen.glaciar.domain.SettingsTable
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

enum class CoolingAction { STOPPED_APPS, REFRESH_60, POWER_SAVE }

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
)

/**
 * Modo frío. Ningún programa enfría un móvil: se enfría solo si genera menos calor. Esto quita de en medio lo que lo
 * genera (apps que gastan CPU, 120 Hz, rendimiento máximo), lo mide y devuelve todo a su sitio al terminar.
 */
class CoolingController(
    private val context: Context,
    private val privileged: Privileged,
    private val writer: SettingsWriter,
    private val cleaner: Cleaner,
    private val monitor: DeviceMonitor,
    private val dao: GlaciarDao,
) {
    private val _session = MutableStateFlow<CoolingSession?>(null)
    val session: StateFlow<CoolingSession?> = _session.asStateFlow()
    private val lock = Mutex()

    private val _failed = MutableStateFlow(false)
    /** El último intento no pudo aplicar ninguna medida. Sin medidas no hay sesión: no se finge que está enfriando. */
    val failed: StateFlow<Boolean> = _failed.asStateFlow()

    /** Arranca el servicio en primer plano, que es quien ejecuta [run]. */
    fun start(stopPackages: List<String> = emptyList()) = CoolingService.start(context, stopPackages)
    fun stop() = CoolingService.stop(context)

    /** Aplica las medidas y vigila hasta alcanzar el objetivo o agotar el tiempo. Cancelarla también restaura. */
    suspend fun run(stopPackages: List<String>): Unit = lock.withLock {
        _failed.value = false
        if (!privileged.awaitReady(READY_MS)) { _failed.value = true; return }
        val startStats = monitor.readStats()
        val now = System.currentTimeMillis()
        val target = startStats.batteryTemperature?.let(CoolingPolicy::target)
        _session.value = CoolingSession(now, now + CoolingPolicy.MAX_MINUTES * 60_000L, startStats.batteryTemperature, target, emptyList(), emptySet(), startStats.powerSave)
        // Red de seguridad anterior al primer cambio: si el proceso muere, la tarea restaura igualmente.
        CoolingRestoreWorker.schedule(context)
        try {
            // Por si una sesión anterior murió sin poder deshacer sus cambios.
            restoreSettings()
            applyMeasures(stopPackages, startStats.powerSave)
            if (_session.value?.actions.isNullOrEmpty()) { _failed.value = true; return }
            while (System.currentTimeMillis() < (_session.value?.endsAt ?: 0)) {
                monitor.readStats().batteryTemperature?.let { t -> _session.update { it?.copy(samples = (it.samples + t).takeLast(MAX_SAMPLES)) } }
                val current = _session.value ?: break
                if (current.target != null && CoolingPolicy.isDone(current.samples, current.target)) break
                delay(SAMPLE_MS)
            }
        } finally {
            withContext(NonCancellable) {
                if (restoreSettings()) CoolingRestoreWorker.cancel(context)
                val end = monitor.readStats().batteryTemperature
                val start = startStats.batteryTemperature
                if (!_failed.value && start != null && end != null) {
                    // Décimas de grado: bytes = inicio, count = final.
                    dao.addHistory(HistoryEntry(at = System.currentTimeMillis(), kind = HistoryKind.COOLING.name, bytes = (start * 10).toLong(), count = (end * 10).toInt()))
                }
                _session.value = null
            }
        }
    }

    private suspend fun applyMeasures(stopPackages: List<String>, wasPowerSave: Boolean) {
        val stopped = stopPackages.count { cleaner.forceStop(it) }
        if (stopped > 0) mark(CoolingAction.STOPPED_APPS)

        val refresh = SettingsAllowList.refreshKeys
        privileged.readSettings(refresh)?.let { current ->
            // Las claves de HyperOS solo se tocan si este móvil las usa.
            val usable = refresh.filter { it.table == SettingsTable.SYSTEM || current[it] != null }
            writer.apply(SCOPE, usable.map { it to "60" }, current)
            if (privileged.readSettings(usable)?.values?.all { it?.toFloatOrNull() == 60f } == true) mark(CoolingAction.REFRESH_60)
        }

        if (!wasPowerSave) {
            dao.saveOriginal(SavedSetting(SCOPE_POWER, "power", "save", "0", 0))
            privileged.onSystem(Op.POWER_SAVE_ON)
            delay(500)
            // Android rechaza el ahorro mientras el móvil está cargando: solo se anuncia si se ha activado de verdad.
            if (monitor.readStats().powerSave) mark(CoolingAction.POWER_SAVE) else dao.forget(SCOPE_POWER)
        }
    }

    private fun mark(action: CoolingAction) = _session.update { it?.copy(actions = it.actions + action) }

    /** @return true si no queda nada por devolver. */
    private suspend fun restoreSettings(): Boolean {
        val settings = dao.saved(SCOPE).isEmpty() || writer.restore(SCOPE)
        val power = dao.saved(SCOPE_POWER).isEmpty() || privileged.onSystem(Op.POWER_SAVE_OFF).ok.also { if (it) dao.forget(SCOPE_POWER) }
        return settings && power
    }

    /** Si Android mató el servicio a medias, devuelve los ajustes que quedaron cambiados. Con una sesión en marcha no hace nada. */
    suspend fun recover(): Boolean {
        if (!lock.tryLock()) return true
        return try {
            withContext(NonCancellable) { restoreSettings() }.also { if (it) CoolingRestoreWorker.cancel(context) }
        } finally {
            lock.unlock()
        }
    }

    private companion object {
        const val SCOPE = "cooling"
        const val SCOPE_POWER = "cooling_power"
        const val SAMPLE_MS = 5_000L
        const val READY_MS = 4_000L
        const val MAX_SAMPLES = 400
    }
}
