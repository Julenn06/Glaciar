package com.julen.glaciar.domain

/**
 * Valor que tenía un ajuste antes de cambiarlo. [value] null = la clave no existía. [written] son los que ha puesto
 * Glaciar encima: si el de ahora es uno de ellos, el original sigue siendo [value]. Vacío en los apuntes de la 0.8.0.
 */
data class OriginalSetting(val key: SettingKey, val value: String?, val written: Set<String> = emptySet()) {
    /** ¿Lo de ahora lo puso Glaciar? @param legacy lo que ponía en esa clave cuando aún no se apuntaba. */
    fun isOurs(now: String?, legacy: String? = null): Boolean =
        written.ifEmpty { setOfNotNull(legacy) }.any { if (it == ERASED) now.isNullOrEmpty() else Tweaks.sameValue(now, it) }

    companion object {
        /** En [written]: Glaciar borró la clave. Android no acepta este texto en ningún ajuste de la lista. */
        const val ERASED = "(borrada)"
    }
}

/** Ajustes del sistema. [read] da null si no se han podido leer, que no es lo mismo que "la clave no existe". */
interface SettingsPort {
    suspend fun write(key: SettingKey, value: String?): Boolean
    suspend fun read(keys: List<SettingKey>): Map<SettingKey, String?>?
}

/** Memoria persistente de los valores originales, en el orden en que se cambiaron. */
interface OriginalStore {
    suspend fun save(scope: String, position: Int, original: OriginalSetting)
    suspend fun saved(scope: String): List<OriginalSetting>
    suspend fun forget(scope: String)
    suspend fun forget(scope: String, key: SettingKey)
}

/** Qué relación tienen entre sí las claves de un mismo cambio. */
enum class Link {
    /** Cada una necesita la anterior: el modo de DNS privado sin su servidor deja el móvil sin internet. */
    ORDERED,
    /** Solo tiene sentido completo, pero al volver atrás cada una va por su cuenta. */
    TOGETHER,
    /** Independientes: si una no se deja cambiar, las demás siguen sirviendo. */
    LOOSE,
}

/**
 * Cambios de ajustes que siempre se pueden deshacer. Guarda el original antes de escribir y no toca nada que luego no
 * pudiera devolver.
 */
class ReversibleSettings(private val port: SettingsPort, private val store: OriginalStore) {
    /**
     * @param legacy lo que ponía Glaciar en esas claves cuando aún no se apuntaba.
     * @param again se vuelve a poner lo que otro ha cambiado: el valor de ahora no es de nadie y el original sigue siendo el que había.
     * @param verify se relee al terminar: el sistema puede dar la orden por buena y no obedecerla.
     * @return si ha quedado como se pedía; si no, vuelve a lo que había. Con [Link.LOOSE], si se ha cambiado al menos una.
     */
    suspend fun apply(
        scope: String, values: List<Pair<SettingKey, String?>>, current: Map<SettingKey, String?>, link: Link = Link.TOGETHER, legacy: Map<SettingKey, String> = emptyMap(), again: Boolean = false, verify: Boolean = false,
    ): Boolean {
        val pending = values.filterNot { (key, value) -> Tweaks.sameValue(current[key], value) }
        // Una cadena vacía equivale a no tener valor.
        fun original(key: SettingKey) = current[key]?.ifEmpty { null }
        val safe = pending.filter { (key, value) -> SettingsAllowList.canWrite(key, original(key)) && SettingsAllowList.canWrite(key, value) }
        if (link != Link.LOOSE && safe.size < pending.size) return false
        // Al pasar de una opción a otra, deshacer tiene que volver al valor del usuario y no a la opción anterior.
        val kept = store.saved(scope).filter { again || it.isOurs(original(it.key), legacy[it.key]) }.associateBy { it.key }
        var written = 0
        for ((index, entry) in safe.withIndex()) {
            val (key, value) = entry
            val old = kept[key]
            // Se apunta antes de escribirlo: si la app muere justo después, al volver se sabrá que ese valor es nuestro.
            store.save(scope, index, if (old == null) OriginalSetting(key, original(key), setOf(value ?: OriginalSetting.ERASED)) else old.copy(written = old.written.ifEmpty { setOfNotNull(legacy[key]) } + (value ?: OriginalSetting.ERASED)))
            if (port.write(key, value)) written++
            else if (link != Link.LOOSE) {
                if (link == Link.ORDERED) restore(scope, link) else goBack(scope, safe.take(index + 1).map { it.first }, current, kept.keys)
                return false
            }
        }
        if (verify) {
            val after = port.read(values.map { it.first }) ?: return false
            if (values.any { (key, value) -> !Tweaks.sameValue(after[key]?.ifEmpty { null }, value) }) {
                goBack(scope, safe.map { it.first }, current, kept.keys)
                return false
            }
        }
        // Quien vuelve a elegir a mano el valor que tenía ya no tiene nada que deshacer.
        for ((key, value) in safe) if (key in kept && Tweaks.sameValue(kept[key]?.value, value)) store.forget(scope, key)
        return link != Link.LOOSE || written > 0
    }

    /**
     * El interruptor de una mejora. Si lo que hay lo puso Glaciar y el original ya era lo que se pide, se vuelve a él:
     * puede no ser el valor que pondría Glaciar. Si no, se escribe, y lo de ahora queda guardado igual al encender que al
     * apagar.
     * @return si ha quedado como se pedía, comprobado releyendo todas sus claves.
     */
    suspend fun flip(tweak: Tweak, on: Boolean, current: Map<SettingKey, String?>, again: Boolean = false): Boolean {
        val scope = tweak.id.scope
        val saved = store.saved(scope)
        // Hasta la 0.8.0 no se apuntaba lo que ponía cada una junto al original.
        val legacy = tweak.targets.associate { it.key to it.value }
        val untouched = saved.isNotEmpty() && saved.all { it.isOurs(current[it.key]?.ifEmpty { null }, legacy[it.key]) }
        if (untouched && Tweaks.original(tweak, current, saved) == (if (on) TweakState.APPLIED else TweakState.NOT_APPLIED)) return restore(scope)
        val values = if (on) Tweaks.pendingTargets(tweak, current).map { it.key to it.value } else Tweaks.offTargets(tweak, current)
        return apply(scope, values, current, legacy = legacy, again = again, verify = true)
    }

    /** Vuelve a lo que había justo antes, que puede no ser el original. Lo que no se deje se queda apuntado y se podrá deshacer. */
    private suspend fun goBack(scope: String, keys: List<SettingKey>, current: Map<SettingKey, String?>, kept: Set<SettingKey>) {
        val now = port.read(keys)
        fun isBack(key: SettingKey, there: Map<SettingKey, String?>?) = there != null && Tweaks.sameValue(there[key]?.ifEmpty { null }, current[key]?.ifEmpty { null })
        for (key in keys.asReversed()) if (!isBack(key, now)) port.write(key, current[key]?.ifEmpty { null })
        val after = port.read(keys)
        for (key in keys) if (key !in kept && isBack(key, after)) store.forget(scope, key)
    }

    /**
     * Devuelve los originales en orden inverso. Lo que ya está en su sitio no se escribe: una clave que el móvil nunca
     * deja escribir no puede impedir que vuelvan las demás.
     * @param ours valor que puso Glaciar. Si ahora hay otro, alguien lo ha cambiado después y se respeta.
     * @return true si no queda nada por devolver, comprobado releyendo.
     */
    suspend fun restore(scope: String, link: Link = Link.TOGETHER, ours: String? = null): Boolean {
        val saved = store.saved(scope).asReversed()
        if (saved.isEmpty()) return true
        val keys = saved.map { it.key }
        fun isSettled(original: OriginalSetting, now: Map<SettingKey, String?>): Boolean {
            val there = now[original.key]?.ifEmpty { null }
            return Tweaks.sameValue(there, original.value) || (ours != null && !Tweaks.sameValue(there, ours))
        }
        // Una clave que no existía y que el sistema recrea con su valor de fábrica también ha vuelto: ya no es la nuestra.
        fun isBack(original: OriginalSetting, now: Map<SettingKey, String?>) = isSettled(original, now) ||
            (original.value == null && original.written.isNotEmpty() && !original.isOurs(now[original.key]))
        val before = port.read(keys) ?: return false
        for (original in saved) {
            if (isSettled(original, before)) continue
            val written = port.write(original.key, original.value)
            // Con orden, cada paso se confirma antes del siguiente: quitar el servidor con el modo aún puesto deja sin internet.
            if (link == Link.ORDERED && !(written && port.read(listOf(original.key))?.let { isBack(original, it) } == true)) return false
        }
        // Que la orden salga bien no basta: el sistema puede aceptarla y dejar otro valor. Olvidar el original sería perderlo.
        val after = port.read(keys) ?: return false
        val (back, left) = saved.partition { isBack(it, after) }
        if (left.isEmpty()) store.forget(scope) else if (link != Link.ORDERED) back.forEach { store.forget(scope, it.key) }
        return left.isEmpty()
    }
}
