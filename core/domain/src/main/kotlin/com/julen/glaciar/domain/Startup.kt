package com.julen.glaciar.domain

import kotlin.math.abs

/** @param ms valor central de varias aperturas. @param spread lo que ha variado entre la más rápida y la más lenta. */
data class Opening(val ms: Int, val spread: Int)

/** Cuánto tarda en abrirse una app desde cero, según el propio Android (`am start -W`). */
object StartupRules {
    /** Aperturas válidas que hacen falta. La primera se descarta: deja en memoria archivos que las demás aprovechan. */
    const val RUNS = 3
    const val MAX_TRIES = 6

    private val COMPONENT = Regex("""[A-Za-z0-9_.]+/[A-Za-z0-9_.$]+""")

    /** Pantalla de inicio en la respuesta de `resolve-activity --brief`. Null si no es de [packageName]. */
    fun component(text: String, packageName: String): String? =
        text.lines().map(String::trim).lastOrNull(String::isNotEmpty)?.takeIf { COMPONENT.matches(it) && it.substringBefore('/') == packageName }

    /** Milisegundos, solo si de verdad arrancó desde cero: si la app seguía viva, mediría otra cosa. */
    fun coldMs(text: String): Int? {
        val fields = text.lines().mapNotNull { line -> line.split(": ", limit = 2).takeIf { it.size == 2 }?.let { it[0].trim() to it[1].trim() } }.toMap()
        return fields["TotalTime"]?.toIntOrNull()?.takeIf { it > 0 && fields["Status"] == "ok" && fields["LaunchState"] == "COLD" }
    }

    fun typical(times: List<Int>): Opening? =
        if (times.size < RUNS) null else median(times.map(Int::toDouble))?.let { Opening(it.toInt(), times.max() - times.min()) }

    /**
     * Porcentaje que ha cambiado, negativo si ahora tarda menos. Null si la diferencia cabe en lo que ha
     * variado de una apertura a otra: anunciarla como mejora sería mentira.
     */
    fun change(before: Opening, after: Opening): Int? =
        (after.ms - before.ms).takeIf { abs(it) >= maxOf(30, before.ms / 20, (before.spread + after.spread) / 2) }?.let { it * 100 / before.ms }
}
