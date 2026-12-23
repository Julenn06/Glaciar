package com.julen.glaciar.domain

/** Una foto del repaso. [takenAt] en milisegundos. */
data class ReviewItem(val id: Long, val takenAt: Long, val bytes: Long)

/** Las fotos de un mes, de la más antigua a la más nueva. [left] son las que aún no se han repasado. */
data class ReviewMonth(val key: String, val items: List<ReviewItem>, val left: List<ReviewItem>)

/**
 * Repaso foto a foto. Cada decisión se puede deshacer, y nada sale del móvil ni va a la papelera hasta que se confirma
 * al final.
 * @param decisions una por foto ya vista, en orden: true = se queda.
 */
data class ReviewDeck(val items: List<ReviewItem>, val decisions: List<Boolean> = emptyList()) {
    val current: ReviewItem? get() = items.getOrNull(decisions.size)
    val dropped: List<ReviewItem> get() = items.take(decisions.size).filterIndexed { i, _ -> !decisions[i] }

    fun decide(keep: Boolean): ReviewDeck = if (current == null) this else copy(decisions = decisions + keep)
    fun undo(): ReviewDeck = copy(decisions = decisions.dropLast(1))

    /**
     * Hasta qué momento se puede dar el mes por visto. Si lo descartado no se ha enviado a la papelera, solo hasta antes
     * de la primera descartada: si no, esas fotos no volverían a salir nunca. Null = no hay nada que apuntar.
     */
    fun seenUntil(sent: Boolean): Long? {
        val seen = if (sent) decisions.size else decisions.indexOf(false).let { if (it < 0) decisions.size else it }
        // Las de una ráfaga comparten fecha: si la siguiente tiene la misma, apuntarla se saltaría esa también.
        val next = items.getOrNull(seen)?.takenAt ?: Long.MAX_VALUE
        return items.take(seen).lastOrNull { it.takenAt < next }?.takenAt
    }
}

/**
 * Hasta dónde se ha repasado un mes. [lastId] es el número más alto que había entonces en la galería: una foto antigua que
 * llega después (por WhatsApp, por ejemplo) trae una fecha ya vista, pero un número mayor.
 */
data class Seen(val until: Long, val lastId: Long) {
    fun covers(item: ReviewItem): Boolean = item.takenAt <= until && item.id <= lastId
}

object ReviewRules {
    /** Meses del más reciente al más antiguo. [monthOf] da «2026-12» para una fecha; [seen], hasta dónde se vio cada uno. */
    fun months(items: List<ReviewItem>, seen: Map<String, Seen>, monthOf: (Long) -> String): List<ReviewMonth> =
        items.groupBy { monthOf(it.takenAt) }.map { (key, all) ->
            val sorted = all.sortedWith(compareBy({ it.takenAt }, { it.id }))
            ReviewMonth(key, sorted, sorted.filter { seen[key]?.covers(it) != true })
        }.sortedByDescending { it.key }
}
