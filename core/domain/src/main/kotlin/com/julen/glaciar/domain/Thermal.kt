package com.julen.glaciar.domain

/** Lectura térmica real en °C. Null = el dispositivo no da ese dato, nunca un valor inventado. */
data class ThermalReading(
    val battery: Float?,
    val skin: Float?,
    val cpuMax: Float?,
    val gpuMax: Float?,
    /** Temperatura de la carcasa a la que el propio sistema empieza a frenar el rendimiento. */
    val skinThrottle: Float?,
    /** Estado térmico de Android: 0 = normal … 6 = apagado. */
    val status: Int,
)

/**
 * Lee `dumpsys thermalservice`. Solo usa "Current temperatures from HAL": la sección "Cached temperatures" guarda el
 * último evento y en HyperOS puede ir decenas de grados por detrás de la realidad (visto en un Xiaomi 17 Ultra).
 */
object ThermalParser {
    private const val CPU = 0
    private const val GPU = 1
    private const val BATTERY = 2
    private const val SKIN = 3
    private val SAMPLE = Regex("Temperature\\{mValue=(-?[0-9.]+), mType=(-?\\d+), mName=([^,]+), mStatus=(\\d+)\\}")
    private val THRESHOLD = Regex("TemperatureThreshold\\{mType=(\\d+), mName=[^,]+, mHotThrottlingThresholds=\\[([^\\]]*)\\]")
    private val STATUS = Regex("^Thermal Status: (\\d+)")

    fun parse(dump: String): ThermalReading {
        var inHal = false
        var status = 0
        var skinThrottle: Float? = null
        val byType = HashMap<Int, Float>()
        for (raw in dump.lineSequence()) {
            val line = raw.trim()
            when {
                line.startsWith("Current temperatures from HAL") -> inHal = true
                line.startsWith("Thermal Status:") -> status = STATUS.find(line)?.groupValues?.get(1)?.toIntOrNull() ?: 0
                line.startsWith("Temperature{") -> if (inHal) {
                    val m = SAMPLE.find(line) ?: continue
                    val type = m.groupValues[2].toInt()
                    val value = m.groupValues[1].toFloatOrNull()?.takeIf { it in PLAUSIBLE } ?: continue
                    byType[type] = maxOf(byType[type] ?: value, value)
                }
                line.startsWith("TemperatureThreshold{") -> {
                    val m = THRESHOLD.find(line) ?: continue
                    if (m.groupValues[1].toInt() == SKIN && skinThrottle == null) {
                        // Índices de severidad: 0 normal, 1 leve… El primero definido es donde empieza el recorte.
                        skinThrottle = m.groupValues[2].split(',').drop(1).firstNotNullOfOrNull { v ->
                            v.trim().toFloatOrNull()?.takeIf { it.isFinite() && it in PLAUSIBLE }
                        }
                    }
                }
                line.isNotEmpty() && line.endsWith(":") -> inHal = false
            }
        }
        return ThermalReading(byType[BATTERY], byType[SKIN], byType[CPU], byType[GPU], skinThrottle, status)
    }

    /** Sensores desconectados dan −273 °C o valores absurdos: se descartan. */
    private val PLAUSIBLE = -30f..150f
}

/** Franja que da color a la interfaz. Se decide con la batería, el único sensor disponible sin Shizuku. */
enum class HeatLevel { COLD, NORMAL, WARM, HOT;
    companion object {
        fun of(battery: Float?): HeatLevel = when {
            battery == null -> NORMAL
            battery < 30f -> COLD
            battery < 37f -> NORMAL
            battery < 42f -> WARM
            else -> HOT
        }
    }
}

/** Cuándo termina el modo frío: al bajar lo suficiente y mantenerse, o al agotar el tiempo máximo. */
object CoolingPolicy {
    const val MAX_MINUTES = 30
    const val STABLE_SAMPLES = 6
    /** Frecuencia de pantalla que pone el modo frío. */
    const val SLOW_RATE = "60"

    /** Con un mínimo fijado por encima, Android no bajaría a 60 aunque se le pida. Si no lo hay, no se toca: subirlo gastaría más. */
    fun holdsFast(minRate: String?): Boolean = (minRate?.toFloatOrNull() ?: 0f) > SLOW_RATE.toFloat() + 1

    /**
     * Objetivo realista: 4 °C menos, sin pedir por debajo de 32 °C (lo limita el ambiente). Null si ya está fresco: no
     * hay nada que alcanzar y el modo dura lo que se le pida.
     */
    fun target(startBattery: Float): Float? = maxOf(32f, startBattery - 4f).takeIf { it <= startBattery - 1f }

    fun isDone(samples: List<Float>, target: Float): Boolean =
        samples.size >= STABLE_SAMPLES && samples.takeLast(STABLE_SAMPLES).all { it <= target }
}
