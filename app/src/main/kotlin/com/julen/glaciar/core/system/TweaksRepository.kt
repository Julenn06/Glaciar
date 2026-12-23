package com.julen.glaciar.core.system

import com.julen.glaciar.core.data.GlaciarDao
import com.julen.glaciar.core.data.HistoryEntry
import com.julen.glaciar.core.data.HistoryKind
import com.julen.glaciar.core.data.SavedSetting
import com.julen.glaciar.core.shizuku.Privileged
import com.julen.glaciar.domain.OriginalSetting
import com.julen.glaciar.domain.OriginalStore
import com.julen.glaciar.domain.ReversibleSettings
import com.julen.glaciar.domain.SettingKey
import com.julen.glaciar.domain.SettingsTable
import com.julen.glaciar.domain.Tweak
import com.julen.glaciar.domain.TweakId
import com.julen.glaciar.domain.TweakState
import com.julen.glaciar.domain.Tweaks
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

/** Conecta [ReversibleSettings] con Shizuku y Room. No cancelable: un cambio a medias tiene que poder terminar o volver. */
class SettingsWriter(privileged: Privileged, private val dao: GlaciarDao) {
    private val settings = ReversibleSettings(
        port = { key, value -> privileged.writeSetting(key, value).ok },
        store = object : OriginalStore {
            override suspend fun save(scope: String, position: Int, original: OriginalSetting) =
                dao.saveOriginal(SavedSetting(scope, original.key.table.id, original.key.name, original.value, position))
            override suspend fun saved(scope: String) = dao.saved(scope).map { s ->
                OriginalSetting(SettingKey(SettingsTable.entries.first { it.id == s.keyTable }, s.name), s.value)
            }
            override suspend fun forget(scope: String) = dao.forget(scope)
        },
    )

    suspend fun apply(scope: String, values: List<Pair<SettingKey, String>>, current: Map<SettingKey, String?>): Boolean =
        withContext(NonCancellable) { settings.apply(scope, values, current) }

    suspend fun restore(scope: String): Boolean = withContext(NonCancellable) { settings.restore(scope) }
}

class TweaksRepository(private val privileged: Privileged, private val writer: SettingsWriter, private val dao: GlaciarDao) {
    /** Ajustes cambiados por Glaciar, que por tanto se pueden deshacer. */
    val changedByUs: Flow<Set<TweakId>> = dao.savedScopes().map { scopes -> TweakId.entries.filter { it.scope in scopes }.toSet() }

    private suspend fun readAll(): Map<SettingKey, String?>? = privileged.readSettings(Tweaks.all.flatMap { it.targets }.map { it.key }.distinct())

    suspend fun states(): Map<TweakId, TweakState>? = readAll()?.let { current -> Tweaks.all.associate { it.id to Tweaks.state(it, current) } }

    /** Aplica y confirma releyendo. Devuelve cuántos han quedado activos de los que no lo estaban. */
    suspend fun apply(tweaks: List<Tweak>, automatic: Boolean = false): Int {
        val current = readAll() ?: return 0
        val pending = tweaks.filter { Tweaks.state(it, current) == TweakState.NOT_APPLIED }
        pending.forEach { t -> writer.apply(t.id.scope, Tweaks.pendingTargets(t, current).map { it.key to it.value }, current) }
        val after = readAll() ?: return 0
        val done = pending.count { Tweaks.state(it, after) == TweakState.APPLIED }
        if (done > 0) dao.addHistory(HistoryEntry(at = System.currentTimeMillis(), kind = HistoryKind.TWEAKS.name, count = done, automatic = automatic))
        return done
    }

    suspend fun undo(id: TweakId): Boolean = writer.restore(id.scope)

    private val TweakId.scope get() = "tweak:$name"
}
