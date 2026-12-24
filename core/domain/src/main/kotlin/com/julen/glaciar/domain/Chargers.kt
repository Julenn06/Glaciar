package com.julen.glaciar.domain

/** Cuánto entra de verdad en la batería con un cargador. */
object ChargeRules {
    const val DURATION_S = 60

    /** Al conectarlo, móvil y cargador negocian y la potencia sube poco a poco: esos segundos no cuentan. */
    const val RAMP_S = 20

    /** Más llena que esto, la batería admite menos con cualquier cargador y la comparación deja de valer. */
    const val SLOW_LEVEL = 70

    /**
     * Si la carga ha subido mientras se medía. Hace falta porque el signo de la corriente depende del fabricante: con un
     * cargador flojo, el móvil dice «cargando» y lo medido puede ser lo que sale. Null = el contador no se ha movido.
     */
    fun rose(startUah: Long?, endUah: Long?): Boolean? =
        if (startUah == null || endUah == null || startUah == endUah) null else endUah > startUah

    /** Media de lo que ha entrado tras la subida. Null si no hay lecturas suficientes. */
    fun average(watts: List<Float>): Float? =
        if (watts.size < DURATION_S * 9 / 10) null else watts.drop(RAMP_S).average().toFloat().takeIf { it > 0 }
}
