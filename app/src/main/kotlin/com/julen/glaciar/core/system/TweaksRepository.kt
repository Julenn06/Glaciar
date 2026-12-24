package com.julen.glaciar.core.system

import com.julen.glaciar.core.data.GlaciarDao
import com.julen.glaciar.core.data.HistoryEntry
import com.julen.glaciar.core.data.HistoryKind
import com.julen.glaciar.core.data.Preferences
import com.julen.glaciar.core.data.SavedSetting
import com.julen.glaciar.core.shizuku.Op
import com.julen.glaciar.core.shizuku.Privileged
import com.julen.glaciar.domain.DnsMemory
import com.julen.glaciar.domain.DnsOutcome
import com.julen.glaciar.domain.DnsSwitch
import com.julen.glaciar.domain.DebugMarks
import com.julen.glaciar.domain.Drift
import com.julen.glaciar.domain.Knob
import com.julen.glaciar.domain.KnobId
import com.julen.glaciar.domain.KnobReading
import com.julen.glaciar.domain.Knobs
import com.julen.glaciar.domain.Link
import com.julen.glaciar.domain.OriginalSetting
import com.julen.glaciar.domain.OriginalStore
import com.julen.glaciar.domain.ProfileChanges
import com.julen.glaciar.domain.ReversibleSettings
import com.julen.glaciar.domain.SettingKey
import com.julen.glaciar.domain.SettingsAllowList
import com.julen.glaciar.domain.SettingsPort
import com.julen.glaciar.domain.SettingsTable
import com.julen.glaciar.domain.Tweak
import com.julen.glaciar.domain.TweakId
import com.julen.glaciar.domain.TweakState
import com.julen.glaciar.domain.Tweaks
import com.julen.glaciar.domain.scope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Conecta [ReversibleSettings] con Shizuku y Room. No cancelable: un cambio a medias tiene que poder terminar o volver. */
class SettingsWriter(privileged: Privileged, private val dao: GlaciarDao) {
    val store = object : OriginalStore {
        override suspend fun save(scope: String, position: Int, original: OriginalSetting) =
            dao.saveOriginal(SavedSetting(scope, original.key.table.id, original.key.name, original.value, position, original.written.joinToString("\n")))
        override suspend fun saved(scope: String) = dao.saved(scope).map { s ->
            OriginalSetting(SettingKey(SettingsTable.entries.first { it.id == s.keyTable }, s.name), s.value, s.written.lines().filterTo(LinkedHashSet()) { it.isNotEmpty() })
        }
        override suspend fun forget(scope: String) = dao.forget(scope)
        override suspend fun forget(scope: String, key: SettingKey) = dao.forget(scope, key.table.id, key.name)
    }
    private val port = object : SettingsPort {
        override suspend fun write(key: SettingKey, value: String?) = privileged.writeSetting(key, value).ok
        override suspend fun read(keys: List<SettingKey>) = privileged.readSettings(keys)
    }
    val settings = ReversibleSettings(port, store)

    suspend fun apply(scope: String, values: List<Pair<SettingKey, String>>, current: Map<SettingKey, String?>, link: Link = Link.TOGETHER, legacy: Map<SettingKey, String> = emptyMap(), again: Boolean = false): Boolean =
        withContext(NonCancellable) { settings.apply(scope, values, current, link, legacy, again) }

    suspend fun restore(scope: String, link: Link = Link.TOGETHER, ours: String? = null): Boolean = withContext(NonCancellable) { settings.restore(scope, link, ours) }
}

/** @param count los que han quedado activos de los que no lo estaban. @param dns cómo acabó el del DNS, si iba incluido. */
data class TweaksApplied(val count: Int, val dns: DnsOutcome? = null)

/** Todos los ajustes leídos a la vez. @param cooling el mínimo de pantalla es ahora del modo frío: no se enseña ni se toca. @param vendorRefresh los hercios los lleva el fabricante. @param chosen valor elegido en Glaciar. @param ours los que ha cambiado Glaciar. */
data class SettingsSnapshot(val tweaks: Map<TweakId, TweakState>, val knobs: Map<KnobId, KnobReading>, val chosen: Map<KnobId, String>, val ours: Set<TweakId>, val cooling: Boolean = false, val vendorRefresh: Boolean = false) {
    val pending: List<Tweak> = Tweaks.pending(tweaks, chosen)
    val lostTweaks: List<TweakId> = Drift.tweaks(tweaks, ours, chosen)
    val lostKnobs: List<KnobId> = Drift.knobs(knobs, chosen)
}

/** @param dnsWorks si la red resuelve nombres de verdad con ese servidor, segundos después de ponerlo. @param maxHz tope de esta pantalla. */
class TweaksRepository(
    private val privileged: Privileged, private val writer: SettingsWriter, private val dao: GlaciarDao, private val preferences: Preferences,
    private val memory: DnsMemory, maxHz: Int, private val isCooling: suspend () -> Boolean, dnsWorks: suspend (String) -> Boolean,
) {
    val knobs: List<Knob> = Knobs.all(maxHz)
    private val dns = DnsSwitch(writer.settings, writer.store, memory, { privileged.readSettings(DnsSwitch.keys) }, dnsWorks)
    private val mutex = Mutex()

    /** De uno en uno y hasta el final: dos cambios a la vez, o uno cortado, podrían perder un valor original. */
    private suspend fun <T> exclusive(block: suspend () -> T): T = withContext(NonCancellable) { mutex.withLock { block() } }

    /** Ajustes cambiados por Glaciar, que por tanto se pueden deshacer. */
    val changedByUs: Flow<Set<TweakId>> = dao.savedScopes().map { scopes -> TweakId.entries.filter { it.scope in scopes }.toSet() }
    val knobsChangedByUs: Flow<Set<KnobId>> = dao.savedScopes().map { scopes -> knobs.filter { it.scope in scopes }.map { it.id }.toSet() }

    private suspend fun readAll(): Map<SettingKey, String?>? =
        privileged.readSettings((Tweaks.all.flatMap { it.targets }.map { it.key } + knobs.flatMap { it.keys } + SettingsAllowList.vendorRefreshKeys).distinct())

    /** Null = no se han podido leer. */
    suspend fun snapshot(): SettingsSnapshot? {
        val current = readAll() ?: return null
        val cooling = isCooling()
        return SettingsSnapshot(
            Tweaks.all.associate { it.id to Tweaks.state(it, current) },
            knobs.filterNot { cooling && it.id == KnobId.STEADY_REFRESH }.mapNotNull { knob -> Knobs.read(knob, current)?.let { knob.id to it } }.toMap(),
            preferences.chosenKnobs.first(), changedByUs.first(), cooling, Knobs.vendorRunsRefresh(current),
        )
    }

    /** Aplica y confirma releyendo. @param again se repone algo que otro ha cambiado. */
    suspend fun apply(tweaks: List<Tweak>, automatic: Boolean = false, again: Boolean = false): TweaksApplied = exclusive {
        val current = readAll() ?: return@exclusive TweaksApplied(0)
        val pending = tweaks.filter { Tweaks.state(it, current) == TweakState.NOT_APPLIED }
        pending.filter { it.id != TweakId.AD_BLOCK_DNS }.forEach { t ->
            val ok = writer.apply(t.id.scope, Tweaks.pendingTargets(t, current).map { it.key to it.value }, current, legacy = legacy(t.id), again = again)
            if (ok && t.id == TweakId.FAST_ANIMATIONS) preferences.setChosenKnob(KnobId.ANIMATION_SPEED, null)
        }
        val outcome = if (pending.any { it.id == TweakId.AD_BLOCK_DNS }) dns.use(DnsSwitch.AD_BLOCK_HOST) else null
        val after = readAll() ?: return@exclusive TweaksApplied(0, outcome)
        val done = pending.count { Tweaks.state(it, after) == TweakState.APPLIED && (it.id != TweakId.AD_BLOCK_DNS || outcome == DnsOutcome.CHANGED) }
        if (done > 0) remember(done, automatic)
        TweaksApplied(done, outcome)
    }

    private fun knob(id: KnobId) = knobs.first { it.id == id }

    /** Lo que ponía cada mejora de un toque: hasta la 0.8.0 no se apuntaba junto al original. */
    private fun legacy(id: TweakId): Map<SettingKey, String> = Tweaks.all.first { it.id == id }.targets.associate { it.key to it.value }

    suspend fun set(id: KnobId, option: String): Boolean = exclusive { setNow(id, option).also { if (it) remember(1) } }

    private suspend fun setNow(id: KnobId, option: String, again: Boolean = false): Boolean {
        if (id == KnobId.STEADY_REFRESH && isCooling()) return false
        val knob = knob(id)
        val current = readAll() ?: return false
        val legacy = if (id == KnobId.ANIMATION_SPEED) legacy(TweakId.FAST_ANIMATIONS) else emptyMap()
        // Si no lo acepta, vuelve a lo que había: la opción apuntada sigue siendo la buena.
        if (!writer.apply(knob.scope, knob.values(option), current, legacy = legacy, again = again)) return false
        val after = readAll()
        val done = after != null && Knobs.read(knob, after)?.option == option
        when {
            done -> preferences.setChosenKnob(id, option.takeIf { writer.store.saved(knob.scope).isNotEmpty() })
            // Aceptado, pero sin poder mirarlo: se recuerda para avisar si luego no está.
            after == null -> preferences.setChosenKnob(id, option)
            // El sistema lo ha aceptado y ha puesto otra cosa: se devuelve el original en vez de dejar algo que nadie pidió.
            writer.restore(knob.scope) -> preferences.setChosenKnob(id, null)
        }
        return done
    }

    /** @return cuántos de los cambios han quedado como se pedía. */
    suspend fun apply(changes: ProfileChanges): Int {
        val values = exclusive { changes.knobs.count { (id, option) -> setNow(id, option) }.also { if (it > 0) remember(it) } }
        val on = if (changes.on.isEmpty()) 0 else apply(changes.on).count
        return values + on + changes.release.count { undo(it) }
    }

    /** Comparte guardado con el ajuste de AdGuard: son las mismas claves y un solo original. */
    suspend fun setDns(host: String): DnsOutcome = exclusive { dns.use(host) }

    suspend fun undo(id: TweakId): Boolean = exclusive {
        when (id) {
            TweakId.AD_BLOCK_DNS -> dns.undo()
            TweakId.FAST_ANIMATIONS -> undoNow(KnobId.ANIMATION_SPEED)
            else -> writer.restore(id.scope)
        }
    }

    suspend fun undo(id: KnobId): Boolean = exclusive { undoNow(id) }

    private suspend fun undoNow(id: KnobId): Boolean = writer.restore(knob(id).scope).also { if (it) preferences.setChosenKnob(id, null) }

    /** Vuelve a poner lo que otro ha cambiado. @return cuántos han quedado. */
    suspend fun reapply(settings: SettingsSnapshot): Int =
        apply(Tweaks.all.filter { it.id in settings.lostTweaks }, again = true).count +
            exclusive { settings.lostKnobs.count { id -> settings.chosen[id]?.let { setNow(id, it, again = true) } == true }.also { if (it > 0) remember(it) } }

    /** Ayudas de desarrollador encendidas. Null = no se han podido leer. */
    suspend fun debugMarks(): List<String>? = privileged.read(Op.READ_DEBUG)?.let(DebugMarks::active)

    suspend fun clearDebugMarks(): Boolean = withContext(NonCancellable) { privileged.onSystem(Op.CLEAR_DEBUG); debugMarks()?.isEmpty() == true }

    /** @return true si no ha quedado nada de Glaciar puesto. */
    suspend fun undoAll(): Boolean {
        val left = knobsChangedByUs.first().filterNot { undo(it) }.size + changedByUs.first().filterNot { undo(it) }.size
        return left == 0
    }

    /** Da por bueno lo que hay ahora: Glaciar deja de seguirlo y ya no ofrece deshacerlo. */
    suspend fun accept(seen: SettingsSnapshot): Boolean = exclusive {
        // Se vuelve a mirar: lo que se vio puede haber cambiado, y olvidar un original no tiene vuelta atrás.
        val now = snapshot() ?: return@exclusive false
        now.lostTweaks.filter { it in seen.lostTweaks }.forEach { dao.forget(it.scope) }
        now.lostKnobs.filter { it in seen.lostKnobs }.forEach { dao.forget(knob(it).scope); preferences.setChosenKnob(it, null) }
        true
    }

    private suspend fun remember(count: Int, automatic: Boolean = false) =
        dao.addHistory(HistoryEntry(at = System.currentTimeMillis(), kind = HistoryKind.TWEAKS.name, count = count, automatic = automatic))

    /** Termina un cambio de DNS que quedó a medias porque murió la app o se paró Shizuku. False = hay que reintentarlo. */
    suspend fun recover(): Boolean = exclusive { dns.recover() }

    /** La 0.9.0 ofrecía en HyperOS un mínimo de pantalla que allí no hace nada. Si quedó puesto, vuelve a como estaba. */
    suspend fun dropIgnored(): Unit = exclusive {
        val knob = knobs.firstOrNull { it.id == KnobId.STEADY_REFRESH } ?: return@exclusive
        if (writer.store.saved(knob.scope).isEmpty() || isCooling()) return@exclusive
        if (readAll()?.let(Knobs::vendorRunsRefresh) == true) undoNow(knob.id)
    }

    /** Hay un cambio de DNS sin terminar y nadie está con él ahora mismo. */
    suspend fun isDnsStuck(): Boolean = !mutex.isLocked && memory.get().unchecked
}
