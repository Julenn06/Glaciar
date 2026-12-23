package com.julen.glaciar.domain

/** Valor central: un dato suelto muy alto o muy bajo no lo mueve. */
fun median(values: List<Double>): Double? = values.sorted().let { s ->
    if (s.isEmpty()) null else if (s.size % 2 == 1) s[s.size / 2] else (s[s.size / 2 - 1] + s[s.size / 2]) / 2
}
