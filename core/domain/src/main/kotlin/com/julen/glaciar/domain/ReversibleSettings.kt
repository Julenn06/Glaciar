package com.julen.glaciar.domain

/** Valor que tenía un ajuste antes de cambiarlo. [value] null = la clave no existía. */
data class OriginalSetting(val key: SettingKey, val value: String?)

/** Escribe un ajuste del sistema. Devuelve false si no se pudo. */
fun interface SettingsPort { suspend fun write(key: SettingKey, value: String?): Boolean }

/** Memoria persistente de los valores originales, en el orden en que se cambiaron. */
interface OriginalStore {
    suspend fun save(scope: String, position: Int, original: OriginalSetting)
    suspend fun saved(scope: String): List<OriginalSetting>
    suspend fun forget(scope: String)
}

/**
 * Cambios de ajustes que siempre se pueden deshacer. Guarda el original antes de escribir y no toca nada que luego no
 * pudiera devolver. Si algo falla a medias, vuelve atrás: un DNS privado con modo pero sin servidor deja sin internet.
 */
class ReversibleSettings(private val port: SettingsPort, private val store: OriginalStore) {
    suspend fun apply(scope: String, values: List<Pair<SettingKey, String>>, current: Map<SettingKey, String?>): Boolean {
        val pending = values.filterNot { (key, value) -> Tweaks.sameValue(current[key], value) }
        // Una cadena vacía equivale a no tener valor.
        fun original(key: SettingKey) = current[key]?.ifEmpty { null }
        if (pending.any { (key, _) -> !SettingsAllowList.canWrite(key, original(key)) }) return false
        for ((index, entry) in pending.withIndex()) {
            val (key, value) = entry
            store.save(scope, index, OriginalSetting(key, original(key)))
            if (!port.write(key, value)) {
                restore(scope)
                return false
            }
        }
        return true
    }

    /** En orden inverso y parando en el primer fallo. Lo guardado solo se olvida cuando todo ha vuelto a su sitio. */
    suspend fun restore(scope: String): Boolean {
        for (original in store.saved(scope).asReversed()) if (!port.write(original.key, original.value)) return false
        store.forget(scope)
        return true
    }
}
