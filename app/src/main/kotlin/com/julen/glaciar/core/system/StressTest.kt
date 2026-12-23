package com.julen.glaciar.core.system

import android.os.Process
import com.julen.glaciar.core.data.GlaciarDao
import com.julen.glaciar.core.data.HistoryEntry
import com.julen.glaciar.core.data.HistoryKind
import com.julen.glaciar.domain.StressRules
import com.julen.glaciar.domain.StressSample
import com.julen.glaciar.domain.StressScore
import com.julen.glaciar.domain.ThermalReading
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLongArray
import kotlin.concurrent.thread
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch

/** @param start sensores antes de empezar. @param stop si no es null, la prueba acaba aquí por seguridad. */
data class StressTick(val sample: StressSample, val start: ThermalReading, val now: ThermalReading, val stop: StressRules.Stop?)

/** Pone todos los núcleos al máximo con un cálculo fijo y mide cuánto trabajo hacen cada segundo. */
class StressTest(private val monitor: DeviceMonitor, private val dao: GlaciarDao) {
    /** Motivo por el que ahora mismo no conviene empezar. */
    suspend fun blocker(): StressRules.Stop? {
        val stats = monitor.readStats()
        return StressRules.mustStop(stats.batteryTemperature ?: monitor.readThermal().battery, stats.thermalStatus, stats.batteryLevel, stats.charging, stats.powerSave)
    }

    /** Al dejar de escuchar, los hilos paran: salir de la pantalla no puede dejar el móvil calentándose. */
    fun run(): Flow<StressTick> = channelFlow {
        val cores = Runtime.getRuntime().availableProcessors()
        val done = AtomicLongArray(cores * SPACING)
        val running = AtomicBoolean(true)
        val before = monitor.readThermal()
        val thermal = MutableStateFlow(before)
        // Aparte: leer los sensores con el procesador a tope tarda, y retrasaría la cuenta de cada segundo.
        val sensors = launch { while (true) { delay(SENSORS_MS); thermal.value = monitor.readThermal() } }
        fun total() = (0 until cores).sumOf { done[it * SPACING] }
        try {
            repeat(cores) { core ->
                thread(name = "esfuerzo-$core", isDaemon = true) {
                    // Un punto por debajo de la interfaz: el botón de parar tiene que responder siempre.
                    Process.setThreadPriority(Process.THREAD_PRIORITY_LESS_FAVORABLE)
                    val kernel = Kernel()
                    while (running.get()) { kernel.step(); done.incrementAndGet(core * SPACING) }
                }
            }
            val began = System.nanoTime()
            delay(WARM_UP_MS) // ART compila el cálculo en estos segundos; contarlos daría un principio lento falso.
            var last = total(); var at = System.nanoTime()
            repeat(StressRules.DURATION_S) {
                delay(1_000)
                val now = System.nanoTime(); val count = total()
                val work = (count - last) / ((now - at) / 1e9)
                last = count; at = now
                val stats = monitor.readStats()
                val stop = StressRules.mustStop(stats.batteryTemperature ?: thermal.value.battery, stats.thermalStatus, stats.batteryLevel, stats.charging, stats.powerSave)
                // Primero se deja de calentar y después se lee: con Shizuku atascado, la lectura puede tardar.
                if (stop != null) running.set(false)
                send(StressTick(StressSample(((now - began) / 1_000_000_000).toInt(), work), before, if (stop == null) thermal.value else monitor.readThermal(), stop))
                if (stop != null) return@channelFlow
            }
        } finally {
            running.set(false)
            sensors.cancel()
        }
    }.flowOn(Dispatchers.Default)

    val previous: Flow<List<HistoryEntry>> = dao.stressTests()

    suspend fun record(score: StressScore) = dao.addHistory(HistoryEntry(at = System.currentTimeMillis(), kind = HistoryKind.STRESS.name, count = score.sustained))

    /** Producto de matrices pequeñas: cabe en la caché de cada núcleo, así que mide el procesador y no la memoria. */
    private class Kernel {
        private val a = FloatArray(N * N) { (it % 7) * 0.25f + 0.1f }
        private val b = FloatArray(N * N) { (it % 5) * 0.5f + 0.1f }
        private val c = FloatArray(N * N)

        fun step() {
            for (i in 0 until N) for (j in 0 until N) {
                var sum = 0f
                for (k in 0 until N) sum += a[i * N + k] * b[k * N + j]
                c[i * N + j] = sum
            }
            // El resultado vuelve a entrar: si no se usara, ART podría eliminar el cálculo entero.
            a[0] = c[N] % 1f + 0.1f
        }
    }

    private companion object {
        const val N = 48
        const val WARM_UP_MS = 2_000L
        const val SENSORS_MS = 2_000L
        /** Contadores en líneas de caché distintas: juntos se frenarían unos a otros. */
        const val SPACING = 16
    }
}
