package com.julen.glaciar.domain

/** Cómo ha acabado un cambio de DNS. [STUCK] es el único grave: no funciona y tampoco se ha podido devolver el anterior. */
enum class DnsOutcome { CHANGED, REVERTED, STUCK, NOT_APPLIED }

/** Último servidor puesto por Glaciar. [unchecked] = hay un cambio a medias: hasta resolverlo no se da nada por bueno. */
data class DnsMark(val host: String? = null, val unchecked: Boolean = false)

/** Tiene que sobrevivir a la muerte del proceso. */
interface DnsMemory {
    suspend fun get(): DnsMark
    suspend fun set(mark: DnsMark)
}

/**
 * Cambia el DNS privado sin dejar nunca el móvil sin internet: muchas redes bloquean el DNS cifrado, y puesto ahí no
 * resuelve nada. Anota el cambio antes de escribir, lo prueba con la red real y, si no funciona o la app muere a mitad,
 * vuelve al valor original. No es seguro entre hilos: quien lo usa tiene que hacerlo de uno en uno.
 */
class DnsSwitch(
    private val settings: ReversibleSettings,
    private val store: OriginalStore,
    private val memory: DnsMemory,
    private val read: suspend () -> Map<SettingKey, String?>?,
    private val works: suspend (String) -> Boolean,
) {
    /** Si no funciona, se queda el que hubiera justo antes: el original o el último elegido en Glaciar. */
    suspend fun use(host: String): DnsOutcome {
        val before = memory.get().takeIf { !it.unchecked }?.host?.takeIf { it != host && store.saved(SCOPE).isNotEmpty() && read()?.let { now -> isSet(it, now) } == true }
        if (!undo()) return if (memory.get().unchecked) DnsOutcome.STUCK else DnsOutcome.NOT_APPLIED
        val outcome = put(host)
        if (outcome != DnsOutcome.REVERTED || before == null) return outcome
        return if (put(before) == DnsOutcome.STUCK) DnsOutcome.STUCK else outcome
    }

    private suspend fun put(host: String): DnsOutcome {
        val current = read() ?: return DnsOutcome.NOT_APPLIED
        memory.set(DnsMark(host, unchecked = true))
        if (!settings.apply(SCOPE, targets(host), current, Link.ORDERED)) {
            if (store.saved(SCOPE).isNotEmpty()) return DnsOutcome.STUCK
            memory.set(DnsMark())
            return DnsOutcome.NOT_APPLIED
        }
        if (works(host)) {
            memory.set(DnsMark(host))
            return DnsOutcome.CHANGED
        }
        return if (restore()) DnsOutcome.REVERTED else DnsOutcome.STUCK
    }

    /** Vuelve al original. Si entretanto alguien ha puesto otro a mano, ese es el que vale: se olvida lo guardado y no se toca. */
    suspend fun undo(): Boolean {
        if (store.saved(SCOPE).isEmpty()) return true
        val current = read() ?: return false
        val mark = memory.get()
        val host = mark.host ?: AD_BLOCK_HOST
        if (if (mark.unchecked) isForeign(host, current) else !isSet(host, current)) return forget()
        // Devolverlo son dos escrituras: si se corta entre ellas, así se sabe que hay que terminarlo.
        memory.set(mark.copy(unchecked = true))
        return restore()
    }

    /**
     * Lo quita. Si el original también era el de AdGuard (lo puso una instalación anterior), pasa al modo automático de
     * Android. Eso no se apunta: no hay otro valor al que volver.
     */
    suspend fun off(): Boolean {
        if (!undo()) return false
        val current = read() ?: return false
        if (!isSet(AD_BLOCK_HOST, current)) return true
        return settings.apply(SCOPE, listOf(MODE to "opportunistic"), current, Link.ORDERED).also { if (it) store.forget(SCOPE) }
    }

    /** Resuelve un cambio que quedó a medias. False = todavía no se puede (sin Shizuku) y hay que reintentarlo. */
    suspend fun recover(): Boolean {
        val mark = memory.get()
        if (!mark.unchecked) return true
        val current = read() ?: return false
        val host = mark.host ?: AD_BLOCK_HOST
        // Con el móvil sin internet lo normal es arreglarlo a mano: devolver el original encima podría volver a cortarlo.
        if (isForeign(host, current)) return forget()
        if (isSet(host, current) && works(host)) {
            memory.set(DnsMark(host))
            return true
        }
        return restore()
    }

    private suspend fun forget(): Boolean {
        store.forget(SCOPE)
        memory.set(DnsMark())
        return true
    }

    /** ¿Hay algún valor que no es ni el que pone Glaciar ni el original? Entonces lo ha puesto alguien después. */
    private suspend fun isForeign(host: String, current: Map<SettingKey, String?>): Boolean {
        val targets = targets(host).toMap()
        // Solo lo que llegó a anotarse: si la app murió antes de tocar el modo, que siga como estaba no es cosa de nadie.
        return store.saved(SCOPE).any { original -> current[original.key]?.ifEmpty { null }.let { it != targets[original.key] && it != original.value } }
    }

    private suspend fun restore(): Boolean = settings.restore(SCOPE, Link.ORDERED).also { if (it) memory.set(DnsMark()) }

    private fun isSet(host: String, current: Map<SettingKey, String?>) = targets(host).all { (key, value) -> current[key] == value }

    companion object {
        /** El mismo que usaba el ajuste de AdGuard hasta la 0.3.0, para poder deshacerlo tras actualizar. */
        const val SCOPE = "tweak:AD_BLOCK_DNS"
        const val AD_BLOCK_HOST = "dns.adguard-dns.com"
        private val HOST = SettingKey(SettingsTable.GLOBAL, "private_dns_specifier")
        private val MODE = SettingKey(SettingsTable.GLOBAL, "private_dns_mode")
        val keys = listOf(HOST, MODE)

        /** El servidor va antes que el modo: activar el modo sin servidor deja el móvil sin DNS. */
        fun targets(host: String): List<Pair<SettingKey, String>> = listOf(HOST to host, MODE to "hostname")
    }
}
