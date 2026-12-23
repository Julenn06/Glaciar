package com.julen.glaciar.domain

/** Valor que tenía un ajuste antes de cambiarlo. [value] null = la clave no existía. */
data class OriginalSetting(val key: SettingKey, val value: String?)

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
    /** @return si ha quedado como se pedía. Con [Link.LOOSE], si se ha cambiado al menos una. */
    suspend fun apply(scope: String, values: List<Pair<SettingKey, String>>, current: Map<SettingKey, String?>, link: Link = Link.TOGETHER): Boolean {
        val pending = values.filterNot { (key, value) -> Tweaks.sameValue(current[key], value) }
        // Una cadena vacía equivale a no tener valor.
        fun original(key: SettingKey) = current[key]?.ifEmpty { null }
        val safe = pending.filter { (key, _) -> SettingsAllowList.canWrite(key, original(key)) }
        if (link != Link.LOOSE && safe.size < pending.size) return false
        var written = 0
        for ((index, entry) in safe.withIndex()) {
            val (key, value) = entry
            store.save(scope, index, OriginalSetting(key, original(key)))
            if (port.write(key, value)) written++
            else if (link != Link.LOOSE) {
                restore(scope, link)
                return false
            }
        }
        return link != Link.LOOSE || written > 0
    }

    /**
     * Devuelve los originales en orden inverso. Lo que ya está en su sitio no se escribe: una clave que el móvil nunca
     * deja escribir no puede impedir que vuelvan las demás.
     * @param ours valor que puso Glaciar. Si ahora hay otro, alguien lo ha cambiado después y se respeta.
     * @return true si no queda nada por devolver.
     */
    suspend fun restore(scope: String, link: Link = Link.TOGETHER, ours: String? = null): Boolean {
        val saved = store.saved(scope).asReversed()
        if (saved.isEmpty()) return true
        val now = port.read(saved.map { it.key }) ?: return false
        var complete = true
        for ((key, value) in saved) {
            val there = now[key]?.ifEmpty { null }
            val settled = Tweaks.sameValue(there, value) || (ours != null && !Tweaks.sameValue(there, ours))
            when {
                settled || port.write(key, value) -> if (link != Link.ORDERED) store.forget(scope, key)
                link == Link.ORDERED -> return false
                else -> complete = false
            }
        }
        if (complete) store.forget(scope)
        return complete
    }
}
