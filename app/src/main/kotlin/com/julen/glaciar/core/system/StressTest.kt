package com.julen.glaciar.core.system

import android.os.Process
import android.util.Log
import com.julen.glaciar.core.data.GlaciarDao
import com.julen.glaciar.core.data.HistoryEntry
import com.julen.glaciar.core.data.HistoryKind
import com.julen.glaciar.core.data.Preferences
import com.julen.glaciar.domain.StressRules
import com.julen.glaciar.domain.StressSample
import com.julen.glaciar.domain.StressScore
import com.julen.glaciar.domain.ThermalReading
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLongArray
import kotlin.concurrent.thread
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** @param start sensores antes de empezar. @param stop si no es null, la prueba acaba aquí por seguridad. */
data class StressTick(val sample: StressSample, val start: ThermalReading, val now: ThermalReading, val stop: StressRules.Stop?)

/** Pone todos los núcleos al máximo con un cálculo fijo y mide cuánto trabajo hacen cada segundo. */
class StressTest(private val monitor: DeviceMonitor, private val dao: GlaciarDao, private val preferences: Preferences, private val boot: () -> Int) {
    /** La última prueba se cortó y el móvil se ha reiniciado desde entonces. No prueba que fuera por ella, pero hay que decirlo. */
    suspend fun wasCutByRestart(): Boolean {
        val marked = preferences.stressBoot() ?: return false
        if (marked != boot()) return true
        // Mismo arranque: solo murió la app.
        if (active.get() == 0) preferences.setStressBoot(null)
        return false
    }

    suspend fun forgetRestart() = preferences.setStressBoot(null)

    /** Sin Shizuku no se lee la carcasa: la prueba solo vigila la batería y los avisos de Android. */
    suspend fun canReadSkin(): Boolean = monitor.readThermal().skin != null

    private val runs = AtomicInteger()
    /** Número de la prueba en marcha. 0 = ninguna. */
    private val active = AtomicInteger()

    /** Motivo por el que ahora mismo no conviene empezar. */
    suspend fun blocker(): StressRules.Stop? {
        val stats = monitor.readStats()
        val thermal = monitor.readThermal()
        return StressRules.mustStop(stats.batteryTemperature ?: thermal.battery, stats.thermalStatus, stats.batteryLevel, stats.charging, stats.powerSave, thermal.skin)
    }

    /** Al dejar de escuchar, los hilos paran: salir de la pantalla no puede dejar el móvil calentándose. */
    fun run(): Flow<StressTick> = channelFlow {
        val cores = Runtime.getRuntime().availableProcessors()
        val done = AtomicLongArray(cores * SPACING)
        val running = AtomicBoolean(true)
        val before = monitor.readThermal()
        val thermal = MutableStateFlow(before to System.nanoTime())
        val id = runs.incrementAndGet()
        // Aparte: leer los sensores con el procesador a tope tarda, y retrasaría la cuenta de cada segundo.
        val sensors = launch { while (true) { delay(SENSORS_MS); thermal.value = monitor.readThermal() to System.nanoTime() } }
        fun total() = (0 until cores).sumOf { done[it * SPACING] }
        try {
            active.set(id)
            // Escrito en disco antes de calentar: si el móvil se reinicia a mitad, es lo único que queda para saberlo.
            preferences.setStressBoot(boot())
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
                val (reading, readAt) = thermal.value
                // Si se podía leer la carcasa y ya no, seguir sería calentar a ciegas.
                val blind = before.skin != null && (reading.skin == null || (now - readAt) / 1_000_000_000 >= StressRules.SENSOR_AGE_S)
                val stop = if (blind) StressRules.Stop.SENSOR_LOST
                else StressRules.mustStop(stats.batteryTemperature ?: reading.battery, stats.thermalStatus, stats.batteryLevel, stats.charging, stats.powerSave, reading.skin)
                // Primero se deja de calentar y después se lee: con Shizuku atascado, la lectura puede tardar.
                if (stop != null) running.set(false)
                send(StressTick(StressSample(((now - began) / 1_000_000_000).toInt(), work), before, if (stop == null || blind) reading else monitor.readThermal(), stop))
                if (stop != null) return@channelFlow
            }
        } finally {
            running.set(false)
            sensors.cancel()
            withContext(NonCancellable) {
                // Otra prueba puede haber empezado ya: su marca no es de esta.
                try { if (active.get() == id) preferences.setStressBoot(null) } catch (e: IOException) { Log.w("Glaciar", "No se pudo quitar la marca de la prueba", e) } finally { active.compareAndSet(id, 0) }
            }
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
