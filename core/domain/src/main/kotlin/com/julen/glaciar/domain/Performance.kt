package com.julen.glaciar.domain

/** Trabajo hecho en un segundo. @param second tiempo real a tope, contando el calentamiento. */
data class StressSample(val second: Int, val work: Double)

/** Resultado de una prueba completa. [sustained] es el rendimiento final en % del que dio al empezar. */
data class StressScore(val sustained: Int, val slowedAfterS: Int?)

object StressRules {
    const val DURATION_S = 180
    const val MIN_BATTERY = 20
    /** Por encima de esto el calor empieza a desgastar la batería. */
    const val MAX_BATTERY_C = 45f
    /** Lo que se toca: con más ya molesta en la mano. */
    const val MAX_SKIN_C = 45f
    /** PowerManager.THERMAL_STATUS_SEVERE: Android ya está recortando mucho. */
    const val MAX_STATUS = 3
    /** Con los sensores de Shizuku sin contestar este tiempo, ya no se sabe a cuánto está la carcasa. */
    const val SENSOR_AGE_S = 10
    private const val EDGE = 15
    private const val SLOW = 0.90
    private const val UNEVEN = 1.10

    enum class Stop { BATTERY_HOT, SKIN_HOT, THERMAL, BATTERY_LOW, NO_SENSOR, SENSOR_LOST, SAVING, CHARGING }

    /** Motivo para parar ya, o para no empezar. Sin saber la temperatura de la batería no se calienta el móvil a propósito. */
    fun mustStop(batteryC: Float?, thermalStatus: Int, level: Int?, charging: Boolean, saving: Boolean = false, skinC: Float? = null): Stop? = when {
        // El modo frío y el ahorro de batería frenan el procesador a propósito: se mediría el freno, no el móvil.
        saving -> Stop.SAVING
        // Cargar calienta por su cuenta: se sumarían los dos calores y el resultado no diría nada del móvil.
        charging -> Stop.CHARGING
        batteryC == null -> Stop.NO_SENSOR
        batteryC >= MAX_BATTERY_C -> Stop.BATTERY_HOT
        skinC != null && skinC >= MAX_SKIN_C -> Stop.SKIN_HOT
        thermalStatus >= MAX_STATUS -> Stop.THERMAL
        level != null && level < MIN_BATTERY -> Stop.BATTERY_LOW
        else -> null
    }

    private fun start(samples: List<StressSample>): Double? = median(samples.take(EDGE).map { it.work })?.takeIf { it > 0 }

    /** Cada segundo en % del principio, para dibujarlo. */
    fun relative(samples: List<StressSample>): List<Float> {
        val start = start(samples) ?: return emptyList()
        return samples.map { (it.work * 100 / start).toFloat() }
    }

    /** Un cuarto de minuto claramente mejor que el principio: algo ocupaba el móvil al empezar y no hay con qué comparar. */
    fun isUneven(samples: List<StressSample>): Boolean {
        val start = start(samples) ?: return false
        return samples.windowed(EDGE).any { w -> median(w.map { it.work })!! > start * UNEVEN }
    }

    /**
     * Compara medianas de los primeros y los últimos 15 s: un segundo suelto no cambia el resultado. Solo con la prueba
     * completa: el calor tarda en notarse, y una cortada a mitad parecería mejor de lo que es.
     */
    fun score(samples: List<StressSample>): StressScore? {
        if (samples.size < DURATION_S || isUneven(samples)) return null
        val start = start(samples) ?: return null
        val end = median(samples.takeLast(EDGE).map { it.work }) ?: return null
        // Primer segundo por debajo del 90 % dentro de un cuarto de minuto que, en su mediana, también lo está. Con menos,
        // cualquier tirón de otra app pasaría por calor.
        val slowed = samples.windowed(EDGE).firstOrNull { w -> median(w.map { it.work })!! < start * SLOW }?.first { it.work < start * SLOW }?.second
        return StressScore((end * 100 / start).toInt().coerceIn(1, 100), slowed)
    }
}

/** Ajustes por juego del propio Android. Lista cerrada: el orden es el código que cruza al proceso privilegiado. */
enum class GameProfile(val scale: String, val fps: Int) {
    SHARP("disable", 60), COOL("0.75", 60), SAVER("0.6", 30),
}

/** @param profile el de Glaciar que está activo. Con [custom] y sin perfil, lo ha puesto otra app. Sin [custom], está de fábrica. */
data class GameReading(val custom: Boolean, val profile: GameProfile?)

object GameParser {
    private val CUSTOM = Regex("""4=\[Game Mode:4,Scaling:([\d.-]+),.*?Fps:(-?\d+)""")
    private val MODE = Regex("""current mode: (\w+)""")

    /**
     * Lee juntos `cmd game list-modes` y `list-configs`: un perfil guardado solo cuenta si su modo es el activo. Null = la
     * respuesta no es la esperada y no se puede afirmar nada, tampoco que esté de fábrica.
     */
    fun read(text: String): GameReading? {
        val mode = MODE.find(text)?.groupValues?.get(1) ?: return null
        if ("interventions" !in text) return null
        val config = CUSTOM.find(text)
        if (config == null) return if ("4=[" in text) null else GameReading(custom = mode != "standard", profile = null)
        val ratio = config.groupValues[1].toFloatOrNull() ?: return null
        val fps = config.groupValues[2].toIntOrNull()
        val full = ratio < 0f || ratio == 1f
        val profile = GameProfile.entries.firstOrNull { p -> p.fps == fps && (p.scale.toFloatOrNull()?.let { it == ratio } ?: full) }
        return GameReading(true, profile.takeIf { mode == "custom" })
    }

    /** El móvil tiene gestor de juegos aunque esta app no sea uno. */
    fun isSupported(text: String): Boolean = "is not of game type" in text || read(text) != null
}
