package com.julen.glaciar.domain

import kotlin.math.roundToInt

object NoticeRules {
    const val DAYS = 7

    /** Días que cubre el recuento. Android guarda unos cuantos, y un móvil recién estrenado tiene menos. */
    fun days(firstEvent: Long, now: Long): Int =
        ((now - firstEvent + UnusedApps.DAY - 1) / UnusedApps.DAY).coerceIn(1, DAYS.toLong()).toInt()

    /** Null cuando no llega a uno al día: «0 al día» parecería que no avisa. */
    fun perDay(count: Int, days: Int): Int? = (count.toDouble() / days).roundToInt().takeIf { it >= 1 }
}
