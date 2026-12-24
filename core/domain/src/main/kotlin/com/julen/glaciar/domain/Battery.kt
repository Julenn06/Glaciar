package com.julen.glaciar.domain

import kotlin.math.abs

/**
 * Consumo desde la última carga, según el propio Android. Las claves son uid: varias apps pueden compartirlo.
 * @param awake tiempo que cada uid ha impedido dormir al móvil, en ms.
 */
data class BatteryUsage(
    val elapsedMs: Long,
    val screenOffMs: Long,
    val screenOffAwakeMs: Long,
    val designMah: Int?,
    val totalMah: Double,
    val byUid: Map<Int, Double>,
    val awake: Map<Int, Long>,
) {
    /** Parte del tiempo con la pantalla apagada en que el móvil no ha dormido. Null si aún no hay una muestra útil. */
    val awakeShare: Float? get() = if (screenOffMs < MIN_SCREEN_OFF) null else (screenOffAwakeMs.toFloat() / screenOffMs).coerceIn(0f, 1f)

    private companion object { const val MIN_SCREEN_OFF = 10 * 60_000L }
}

/** Formato `dumpsys batterystats -c`: `versión,uid,l,tipo,campos…`. Pensado para máquinas y estable entre versiones. */
object BatteryStatsParser {
    private val TYPES = setOf("bt", "pwi", "pws", "awl")

    /** El volcado pasa del megabyte por el historial: solo hacen falta estas líneas. */
    fun isUseful(line: String): Boolean = line.split(',', limit = 5).let { it.size == 5 && it[2] == "l" && it[3] in TYPES }

    fun parse(text: String): BatteryUsage? {
        var times: List<String>? = null
        var computed = 0.0
        val power = HashMap<Int, Double>()
        val awake = HashMap<Int, Long>()
        text.lineSequence().filter(::isUseful).forEach { line ->
            val f = line.split(',')
            val uid = f[1].toIntOrNull() ?: return@forEach
            when (f[3]) {
                "bt" -> times = f.drop(4)
                "pws" -> computed = f.getOrNull(5)?.toDoubleOrNull() ?: 0.0
                "pwi" -> if (f[4] == "uid") f.getOrNull(5)?.toDoubleOrNull()?.takeIf { it > 0 }?.let { power[uid] = it }
                "awl" -> f[4].toLongOrNull()?.takeIf { it > 0 }?.let { awake[uid] = it }
            }
        }
        val bt = times?.takeIf { it.size >= 9 } ?: return null
        fun ms(index: Int) = bt[index].toLongOrNull()?.coerceAtLeast(0) ?: 0
        return BatteryUsage(ms(1), ms(6), ms(7), bt[8].toIntOrNull()?.takeIf { it > 500 }, maxOf(computed, power.values.sum()), power, awake)
    }
}

enum class CurrentUnit { MICROAMPS, MILLIAMPS }

object BatteryHealth {
    /** Por debajo de este nivel, el redondeo del porcentaje falsea demasiado el cálculo. */
    const val MIN_LEVEL = 25

    /** Carga que cabe hoy: la que hay ahora dividida entre el porcentaje. Es una estimación de ±2 %. */
    fun capacityMah(chargeCounterUah: Long, level: Int): Int? =
        if (level < MIN_LEVEL || chargeCounterUah <= 0) null else (chargeCounterUah / 10.0 / level).toInt().takeIf { it in 500..20_000 }

    /** Una lectura muy por encima de la capacidad de fábrica es un dato erróneo del móvil, no una batería mejor. */
    fun percent(capacityMah: Int, designMah: Int): Int? = (capacityMah * 100.0 / designMah).toInt().takeIf { it in 30..115 }?.coerceAtMost(100)

    /**
     * Unidad en la que este móvil da la corriente. Android pide microamperios, pero algunos dan miliamperios. Gastando
     * batería con la pantalla encendida nunca se baja de 20 mA, así que menos de 20 000 solo puede ser miliamperios.
     * Enchufado y lleno la corriente sí puede ser casi cero: ahí un valor pequeño no dice nada.
     * @param known lo averiguado en lecturas anteriores. @return null si todavía no se puede saber.
     */
    fun unit(current: Long, plugged: Boolean, known: CurrentUnit?): CurrentUnit? = when {
        abs(current) >= 20_000 -> CurrentUnit.MICROAMPS
        known != null -> known
        plugged -> null
        else -> CurrentUnit.MILLIAMPS
    }

    /** Vatios que entran o salen. */
    fun watts(current: Long, unit: CurrentUnit, voltageMv: Int): Float =
        (abs(current) * (if (unit == CurrentUnit.MILLIAMPS) 1000.0 else 1.0) / 1e6 * voltageMv / 1000.0).toFloat()
}

/** Apps que se saltan el ahorro de batería de Android porque alguien les dio permiso. Las del sistema no se listan. */
object DozeParser {
    fun userExempt(text: String): Set<String> =
        text.lineSequence().map { it.trim().split(',') }.filter { it.size >= 2 && it[0] == "user" }.map { it[1] }.filter(PackageNames::isValid).toSet()
}

/**
 * Autoarranque de una app: permiso propio de HyperOS, que Android puro no tiene. HyperOS lo apunta dos veces y su
 * interruptor cambia las dos; su pantalla solo mira la segunda. Comprobado en un Xiaomi 17 Ultra con HyperOS 4: cambiar
 * solo la primera no cambia nada en Ajustes.
 * @param second null = este móvil no tiene la segunda (MIUI antiguos).
 */
data class Autostart(val first: Boolean, val second: Boolean?) {
    val isOn: Boolean get() = first && second != false
    /** Con una de las dos puesta, el cambio se ha quedado a medias. */
    val isOff: Boolean get() = !first && second != true
}

object AutostartParser {
    val ops = listOf("10008", "10053")
    const val SEPARATOR = "--"
    private val mode = Regex("""(?:MIUIOP\(\d+\)|Default mode): (\w+)""")
    private val unknown = Regex("(?i)(unknown|bad) operation")

    /** Las que pueden arrancar solas, como las enseña el móvil. Null si no gestiona el autoarranque. */
    fun allowed(text: String): Set<String>? {
        val (first, second) = split(text) ?: return null
        return packages(first).ifEmpty { return null }.let { old -> packages(second).ifEmpty { old } }
    }

    /** `appops get` de una app, las dos seguidas. Null = no se sabe, y entonces no se da nada por hecho. */
    fun state(text: String): Autostart? {
        val (first, second) = split(text) ?: return null
        val old = isAllowed(first) ?: return null
        val new = isAllowed(second)
        return if (new == null && !unknown.containsMatchIn(second)) null else Autostart(old, new)
    }

    private fun isAllowed(text: String): Boolean? = mode.findAll(text).lastOrNull()?.let { it.groupValues[1] == "allow" }

    private fun split(text: String): Pair<String, String>? {
        val lines = text.lines()
        val cut = lines.indexOf(SEPARATOR).takeIf { it >= 0 } ?: return null
        return lines.take(cut).joinToString("\n") to lines.drop(cut + 1).joinToString("\n")
    }

    /**
     * `appops query-op`: un paquete por línea. Android puro responde «No operations», igual que si no hubiera ninguna
     * app; como en HyperOS siempre hay alguna permitida, una lista vacía significa que el móvil no lo admite.
     */
    private fun packages(text: String): Set<String> = text.lineSequence().map(String::trim).filter(PackageNames::isValid).toSet()
}
