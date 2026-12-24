package com.julen.glaciar.core.system

import android.app.ActivityManager
import android.app.usage.StorageStatsManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.PowerManager
import android.os.SystemClock
import android.os.storage.StorageManager
import android.provider.Settings
import com.julen.glaciar.core.shizuku.Op
import com.julen.glaciar.core.shizuku.Privileged
import com.julen.glaciar.domain.ThermalParser
import com.julen.glaciar.domain.ThermalReading
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.withContext

/** Número de arranque del móvil: si cambia, se ha reiniciado. */
fun Context.bootCount(): Int = Settings.Global.getInt(contentResolver, Settings.Global.BOOT_COUNT, 0)

data class DeviceStats(
    val memoryTotal: Long,
    val memoryAvailable: Long,
    /** Null = no se ha podido leer, que no es un móvil lleno. */
    val storageTotal: Long?,
    val storageFree: Long?,
    val batteryTemperature: Float?,
    val batteryLevel: Int,
    val charging: Boolean,
    val powerSave: Boolean,
    val thermalStatus: Int,
)

class DeviceMonitor(private val context: Context, private val privileged: Privileged, private val io: CoroutineDispatcher, scope: CoroutineScope) {
    private val activityManager = context.getSystemService(ActivityManager::class.java)
    private val storage = context.getSystemService(StorageStatsManager::class.java)
    private val power = context.getSystemService(PowerManager::class.java)
    private val batteryFilter = IntentFilter(Intent.ACTION_BATTERY_CHANGED)

    /** Lectura cada 2 s solo mientras alguna pantalla la observa: vigilar el móvil no puede gastar batería. */
    val stats: StateFlow<DeviceStats?> = flow {
        while (true) {
            emit(readStats())
            delay(2_000)
        }
    }.flowOn(io).stateIn(scope, SharingStarted.WhileSubscribed(1_500), null)

    @Volatile private var space: Pair<Long, Pair<Long, Long>>? = null

    /** El espacio libre cambia despacio y preguntarlo despierta a otro proceso: basta con mirarlo cada medio minuto. */
    private fun readSpace(): Pair<Long, Long>? {
        val now = SystemClock.elapsedRealtime()
        space?.let { (at, value) -> if (now - at < SPACE_AGE_MS) return value }
        return runCatching { storage.getTotalBytes(StorageManager.UUID_DEFAULT) to storage.getFreeBytes(StorageManager.UUID_DEFAULT) }.getOrNull()?.also { space = now to it }
    }

    /** Tras borrar algo, lo siguiente que se enseñe tiene que contarlo ya. */
    fun spaceChanged() { space = null }

    suspend fun readStats(): DeviceStats = withContext(io) {
        val memory = ActivityManager.MemoryInfo().also(activityManager::getMemoryInfo)
        val battery = context.registerReceiver(null, batteryFilter)
        val space = readSpace()
        DeviceStats(
            memoryTotal = memory.totalMem,
            memoryAvailable = memory.availMem,
            storageTotal = space?.first,
            storageFree = space?.second,
            // Sin extra o con 0 exacto (emuladores y algunos fallos del controlador) no hay dato que enseñar.
            batteryTemperature = battery?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0)?.takeIf { it != 0 }?.let { it / 10f },
            batteryLevel = battery?.let { it.getIntExtra(BatteryManager.EXTRA_LEVEL, 0) * 100 / it.getIntExtra(BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1) } ?: 0,
            charging = (battery?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0) != 0,
            powerSave = power.isPowerSaveMode,
            thermalStatus = power.currentThermalStatus,
        )
    }

    /** Sensores completos (CPU, GPU, carcasa). Sin Shizuku solo se conoce la batería. */
    suspend fun readThermal(): ThermalReading {
        val stats = readStats()
        val full = privileged.takeIf { it.isReady }?.read(Op.READ_THERMAL)?.let(ThermalParser::parse)
        return full?.copy(battery = stats.batteryTemperature ?: full.battery)
            ?: ThermalReading(stats.batteryTemperature, null, null, null, null, stats.thermalStatus)
    }

    private companion object { const val SPACE_AGE_MS = 30_000L }
}
