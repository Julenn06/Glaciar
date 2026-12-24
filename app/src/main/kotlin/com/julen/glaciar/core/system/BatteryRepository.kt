package com.julen.glaciar.core.system

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import com.julen.glaciar.core.data.Preferences
import com.julen.glaciar.core.shizuku.Op
import com.julen.glaciar.core.shizuku.Privileged
import com.julen.glaciar.domain.BatteryHealth
import com.julen.glaciar.domain.BatteryStatsParser
import com.julen.glaciar.domain.BatteryUsage
import com.julen.glaciar.domain.CurrentUnit
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext

/** Lectura instantánea. Null = el móvil no da ese dato. */
data class BatteryLive(
    val level: Int,
    val charging: Boolean,
    val wireless: Boolean,
    val watts: Float?,
    val voltage: Float?,
    val temperature: Float?,
    val capacityMah: Int?,
    val cycles: Int?,
    /** Carga que hay ahora, en µAh, según el contador del móvil. */
    val counterUah: Long?,
    /** Lo que falta para llenarse o agotarse, según Android. */
    val remainingMs: Long?,
)

class BatteryRepository(
    private val context: Context, private val privileged: Privileged, private val preferences: Preferences, private val io: CoroutineDispatcher,
) {
    @Volatile private var unit: CurrentUnit? = null

    private val battery = context.getSystemService(BatteryManager::class.java)
    private val power = context.getSystemService(PowerManager::class.java)
    private val filter = IntentFilter(Intent.ACTION_BATTERY_CHANGED)

    suspend fun live(): BatteryLive = withContext(io) {
        val sticky = context.registerReceiver(null, filter)
        fun extra(name: String) = sticky?.getIntExtra(name, 0)?.takeIf { it != 0 }
        val level = sticky?.let { it.getIntExtra(BatteryManager.EXTRA_LEVEL, 0) * 100 / it.getIntExtra(BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1) } ?: 0
        val charging = extra(BatteryManager.EXTRA_STATUS) == BatteryManager.BATTERY_STATUS_CHARGING
        val millivolts = extra(BatteryManager.EXTRA_VOLTAGE)
        val current = battery.getLongProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW).takeIf { it != Long.MIN_VALUE && it != 0L }
        // La unidad es del móvil, no del momento: en cuanto una lectura la deja clara, se guarda para siempre.
        if (unit == null && preferences.currentInMicroamps()) unit = CurrentUnit.MICROAMPS
        if (current != null && unit != CurrentUnit.MICROAMPS) {
            unit = BatteryHealth.unit(current, plugged = extra(BatteryManager.EXTRA_PLUGGED) != null, known = unit)
            if (unit == CurrentUnit.MICROAMPS) preferences.setCurrentInMicroamps()
        }
        val counter = battery.getLongProperty(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER).takeIf { it > 0 }
        BatteryLive(
            level = level,
            charging = charging,
            wireless = extra(BatteryManager.EXTRA_PLUGGED) == BatteryManager.BATTERY_PLUGGED_WIRELESS,
            watts = unit?.let { if (current != null && millivolts != null) BatteryHealth.watts(current, it, millivolts) else null },
            voltage = millivolts?.let { it / 1000f },
            temperature = extra(BatteryManager.EXTRA_TEMPERATURE)?.let { it / 10f },
            capacityMah = counter?.let { BatteryHealth.capacityMah(it, level) },
            cycles = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) extra(BatteryManager.EXTRA_CYCLE_COUNT)?.takeIf { it > 0 } else null,
            counterUah = counter,
            remainingMs = runCatching { if (charging) battery.computeChargeTimeRemaining() else power.batteryDischargePrediction?.toMillis() }.getOrNull()?.takeIf { it > 0 },
        )
    }

    suspend fun usage(): BatteryUsage? = privileged.read(Op.READ_BATTERY)?.let(BatteryStatsParser::parse)
}
