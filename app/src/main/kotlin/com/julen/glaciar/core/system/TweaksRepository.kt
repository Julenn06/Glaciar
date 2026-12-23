package com.julen.glaciar.core.system

import com.julen.glaciar.core.data.GlaciarDao
import com.julen.glaciar.core.data.HistoryEntry
import com.julen.glaciar.core.data.HistoryKind
import com.julen.glaciar.core.data.SavedSetting
import com.julen.glaciar.core.shizuku.Privileged
import com.julen.glaciar.domain.DnsMemory
import com.julen.glaciar.domain.DnsOutcome
import com.julen.glaciar.domain.DnsSwitch
import com.julen.glaciar.domain.Link
import com.julen.glaciar.domain.OriginalSetting
import com.julen.glaciar.domain.OriginalStore
import com.julen.glaciar.domain.ReversibleSettings
import com.julen.glaciar.domain.SettingKey
import com.julen.glaciar.domain.SettingsPort
import com.julen.glaciar.domain.SettingsTable
import com.julen.glaciar.domain.Tweak
import com.julen.glaciar.domain.TweakId
import com.julen.glaciar.domain.TweakState
import com.julen.glaciar.domain.Tweaks
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Conecta [ReversibleSettings] con Shizuku y Room. No cancelable: un cambio a medias tiene que poder terminar o volver. */
class SettingsWriter(privileged: Privileged, private val dao: GlaciarDao) {
    val store = object : OriginalStore {
        override suspend fun save(scope: String, position: Int, original: OriginalSetting) =
            dao.saveOriginal(SavedSetting(scope, original.key.table.id, original.key.name, original.value, position))
        override suspend fun saved(scope: String) = dao.saved(scope).map { s ->
            OriginalSetting(SettingKey(SettingsTable.entries.first { it.id == s.keyTable }, s.name), s.value)
        }
        override suspend fun forget(scope: String) = dao.forget(scope)
        override suspend fun forget(scope: String, key: SettingKey) = dao.forget(scope, key.table.id, key.name)
    }
    private val port = object : SettingsPort {
        override suspend fun write(key: SettingKey, value: String?) = privileged.writeSetting(key, value).ok
        override suspend fun read(keys: List<SettingKey>) = privileged.readSettings(keys)
    }
    val settings = ReversibleSettings(port, store)

    suspend fun apply(scope: String, values: List<Pair<SettingKey, String>>, current: Map<SettingKey, String?>, link: Link = Link.TOGETHER): Boolean =
        withContext(NonCancellable) { settings.apply(scope, values, current, link) }

    suspend fun restore(scope: String, link: Link = Link.TOGETHER, ours: String? = null): Boolean = withContext(NonCancellable) { settings.restore(scope, link, ours) }
}

/** @param count los que han quedado activos de los que no lo estaban. @param dns cómo acabó el del DNS, si iba incluido. */
data class TweaksApplied(val count: Int, val dns: DnsOutcome? = null)

/** @param dnsWorks si la red resuelve nombres de verdad con ese servidor, segundos después de ponerlo. */
class TweaksRepository(
    private val privileged: Privileged, private val writer: SettingsWriter, private val dao: GlaciarDao, private val memory: DnsMemory, dnsWorks: suspend (String) -> Boolean,
) {
    private val dns = DnsSwitch(writer.settings, writer.store, memory, { privileged.readSettings(DnsSwitch.keys) }, dnsWorks)
    private val mutex = Mutex()

    /** De uno en uno y hasta el final: dos cambios a la vez, o uno cortado, podrían perder un valor original. */
    private suspend fun <T> exclusive(block: suspend () -> T): T = withContext(NonCancellable) { mutex.withLock { block() } }

    /** Ajustes cambiados por Glaciar, que por tanto se pueden deshacer. */
    val changedByUs: Flow<Set<TweakId>> = dao.savedScopes().map { scopes -> TweakId.entries.filter { it.scope in scopes }.toSet() }

    private suspend fun readAll(): Map<SettingKey, String?>? = privileged.readSettings(Tweaks.all.flatMap { it.targets }.map { it.key }.distinct())

    suspend fun states(): Map<TweakId, TweakState>? = readAll()?.let { current -> Tweaks.all.associate { it.id to Tweaks.state(it, current) } }

    /** Aplica y confirma releyendo. */
    suspend fun apply(tweaks: List<Tweak>, automatic: Boolean = false): TweaksApplied = exclusive {
        val current = readAll() ?: return@exclusive TweaksApplied(0)
        val pending = tweaks.filter { Tweaks.state(it, current) == TweakState.NOT_APPLIED }
        pending.filter { it.id != TweakId.AD_BLOCK_DNS }.forEach { t -> writer.apply(t.id.scope, Tweaks.pendingTargets(t, current).map { it.key to it.value }, current) }
        val outcome = if (pending.any { it.id == TweakId.AD_BLOCK_DNS }) dns.use(DnsSwitch.AD_BLOCK_HOST) else null
        val after = readAll() ?: return@exclusive TweaksApplied(0, outcome)
        val done = pending.count { Tweaks.state(it, after) == TweakState.APPLIED && (it.id != TweakId.AD_BLOCK_DNS || outcome == DnsOutcome.CHANGED) }
        if (done > 0) dao.addHistory(HistoryEntry(at = System.currentTimeMillis(), kind = HistoryKind.TWEAKS.name, count = done, automatic = automatic))
        TweaksApplied(done, outcome)
    }

    /** Comparte guardado con el ajuste de AdGuard: son las mismas claves y un solo original. */
    suspend fun setDns(host: String): DnsOutcome = exclusive { dns.use(host) }

    suspend fun undo(id: TweakId): Boolean = exclusive { if (id == TweakId.AD_BLOCK_DNS) dns.undo() else writer.restore(id.scope) }

    /** Termina un cambio de DNS que quedó a medias porque murió la app o se paró Shizuku. False = hay que reintentarlo. */
    suspend fun recover(): Boolean = exclusive { dns.recover() }

    /** Hay un cambio de DNS sin terminar y nadie está con él ahora mismo. */
    suspend fun isDnsStuck(): Boolean = !mutex.isLocked && memory.get().unchecked

    private val TweakId.scope get() = "tweak:$name"
}
