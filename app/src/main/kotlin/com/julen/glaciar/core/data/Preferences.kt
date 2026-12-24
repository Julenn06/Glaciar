package com.julen.glaciar.core.data

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.julen.glaciar.domain.DnsMark
import com.julen.glaciar.domain.CopyRecord
import com.julen.glaciar.domain.CutRecord
import com.julen.glaciar.domain.Seen
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private val Context.store by preferencesDataStore("glaciar")

enum class ThemeMode { SYSTEM, LIGHT, DARK }

data class Prefs(
    val theme: ThemeMode = ThemeMode.SYSTEM,
    val livingBackground: Boolean = true,
    val autoMaintenance: Boolean = false,
    val unusedDays: Int = 30,
    val lastUpdateCheck: Long = 0,
    /** Versión nueva ya detectada: su aviso tiene que seguir ahí al reabrir la app. */
    val availableVersion: String? = null,
)

class Preferences(private val context: Context) {
    private object K {
        val theme = stringPreferencesKey("theme")
        val living = booleanPreferencesKey("living_background")
        val auto = booleanPreferencesKey("auto_maintenance")
        val unusedDays = intPreferencesKey("unused_days")
        val lastCheck = longPreferencesKey("last_update_check")
        val available = stringPreferencesKey("available_version")
        val dnsHost = stringPreferencesKey("dns_host")
        val dnsUnchecked = booleanPreferencesKey("dns_unchecked")
        val microamps = booleanPreferencesKey("current_in_microamps")
        val reviewed = stringSetPreferencesKey("reviewed_photos")
        val copies = stringSetPreferencesKey("light_videos")
        val cuts = stringSetPreferencesKey("cut_apps")
        val muted = stringSetPreferencesKey("muted_apps")
        val firewallOurs = booleanPreferencesKey("firewall_ours")
    }

    val flow: Flow<Prefs> = context.store.data.map { p ->
        Prefs(
            theme = ThemeMode.entries.firstOrNull { it.name == p[K.theme] } ?: ThemeMode.SYSTEM,
            livingBackground = p[K.living] ?: true,
            autoMaintenance = p[K.auto] ?: false,
            unusedDays = p[K.unusedDays] ?: 30,
            lastUpdateCheck = p[K.lastCheck] ?: 0,
            availableVersion = p[K.available],
        )
    }.distinctUntilChanged()

    suspend fun dnsMark(): DnsMark = context.store.data.first().let { DnsMark(it[K.dnsHost], it[K.dnsUnchecked] ?: false) }
    suspend fun setDnsMark(mark: DnsMark) = context.store.edit {
        if (mark.host == null) it.remove(K.dnsHost) else it[K.dnsHost] = mark.host!!
        it[K.dnsUnchecked] = mark.unchecked
    }.let { }

    suspend fun currentInMicroamps(): Boolean = context.store.data.first()[K.microamps] ?: false
    suspend fun setCurrentInMicroamps() = context.store.edit { it[K.microamps] = true }.let { }

    /** Hasta dónde se ha repasado cada mes: «2026-12=fecha:número». */
    suspend fun reviewed(): Map<String, Seen> = context.store.data.first()[K.reviewed].orEmpty().mapNotNull { entry ->
        val (until, id) = entry.substringAfter('=', "").split(':').map { it.toLongOrNull() }.takeIf { it.size == 2 } ?: return@mapNotNull null
        if (until == null || id == null) null else entry.substringBefore('=') to Seen(until, id)
    }.toMap()

    suspend fun setReviewed(month: String, seen: Seen) = context.store.edit { p ->
        val others = p[K.reviewed].orEmpty().filterTo(HashSet()) { !it.startsWith("$month=") }
        p[K.reviewed] = others + "$month=${seen.until}:${seen.lastId}"
    }.let { }

    suspend fun lightVideos(): List<CopyRecord> = context.store.data.first()[K.copies].orEmpty().mapNotNull(CopyRecord::parse)
    suspend fun addLightVideo(record: CopyRecord) = context.store.edit { it[K.copies] = it[K.copies].orEmpty() + record.toString() }.let { }
    suspend fun forgetLightVideos(gone: Collection<CopyRecord>) = context.store.edit { p -> p[K.copies] = p[K.copies].orEmpty() - gone.map { it.toString() }.toSet() }.let { }

    suspend fun cuts(): List<CutRecord> = context.store.data.first()[K.cuts].orEmpty().mapNotNull(CutRecord::parse)
    suspend fun addCut(record: CutRecord) = context.store.edit { it[K.cuts] = it[K.cuts].orEmpty() + record.toString() }.let { }
    suspend fun forgetCuts(gone: Collection<CutRecord>) = context.store.edit { p -> p[K.cuts] = p[K.cuts].orEmpty() - gone.map { it.toString() }.toSet() }.let { }

    /** Apps que ha silenciado Glaciar: tienen que seguir a la vista para poder deshacerlo, aunque no tengan icono. */
    suspend fun muted(): Set<String> = context.store.data.first()[K.muted].orEmpty()
    suspend fun setMuted(packageName: String, on: Boolean) = context.store.edit { p -> p[K.muted] = p[K.muted].orEmpty().let { if (on) it + packageName else it - packageName } }.let { }

    /** El cortafuegos lo encendió Glaciar: solo entonces le toca apagarlo. */
    suspend fun isFirewallOurs(): Boolean = context.store.data.first()[K.firewallOurs] ?: false
    suspend fun setFirewallOurs(value: Boolean) = context.store.edit { it[K.firewallOurs] = value }.let { }

    suspend fun setTheme(value: ThemeMode) = context.store.edit { it[K.theme] = value.name }.let { }
    suspend fun setLivingBackground(value: Boolean) = context.store.edit { it[K.living] = value }.let { }
    suspend fun setAutoMaintenance(value: Boolean) = context.store.edit { it[K.auto] = value }.let { }
    suspend fun setUnusedDays(value: Int) = context.store.edit { it[K.unusedDays] = value }.let { }
    suspend fun setUpdateCheck(at: Long, available: String?) = context.store.edit {
        it[K.lastCheck] = at
        if (available == null) it.remove(K.available) else it[K.available] = available
    }.let { }
}
