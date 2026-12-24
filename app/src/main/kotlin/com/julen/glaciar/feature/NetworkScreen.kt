package com.julen.glaciar.feature

import android.app.usage.NetworkStats
import android.os.Process
import android.util.Log
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.julen.glaciar.AppContainer
import com.julen.glaciar.R
import com.julen.glaciar.core.system.DataUse
import com.julen.glaciar.core.system.DnsNow
import com.julen.glaciar.core.system.DnsServer
import com.julen.glaciar.domain.AppInfo
import com.julen.glaciar.domain.DnsOutcome
import com.julen.glaciar.domain.TweakId
import com.julen.glaciar.domain.UnusedApps
import com.julen.glaciar.ui.component.AppIcon
import com.julen.glaciar.ui.component.Confirm
import com.julen.glaciar.ui.component.Failed
import com.julen.glaciar.ui.component.GlassButton
import com.julen.glaciar.ui.component.GlassList
import com.julen.glaciar.ui.component.Hint
import com.julen.glaciar.ui.component.ListRow
import com.julen.glaciar.ui.component.Loading
import com.julen.glaciar.ui.component.ResultLine
import com.julen.glaciar.ui.component.RollingBytes
import com.julen.glaciar.ui.component.Segments
import com.julen.glaciar.ui.component.SoftButton
import com.julen.glaciar.ui.component.bytes
import com.julen.glaciar.ui.glass.Panel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** [app] null = no es una app abierta por el usuario: [label] dice qué es. */
data class DataRow(val key: String, val app: AppInfo?, val label: Int, val use: DataUse, val sharedWith: List<String> = emptyList())

data class NetworkState(
    val period: Int = 1,
    val rows: List<DataRow>? = null,
    /** Android no ha dado el recuento: no es lo mismo que cero. */
    val unreadable: Boolean = false,
    val restricted: Set<Int> = emptySet(),
    val last: AppOutcome? = null,
    val testing: Boolean = false,
    val current: Double? = null,
    val tested: Map<DnsServer, Double?> = emptyMap(),
    /** Null = todavía sin leer. */
    val dns: DnsNow? = null,
    val applying: DnsServer? = null,
    val outcome: DnsOutcome? = null,
    val undoing: Boolean = false,
    val undoFailed: Boolean = false,
)

class NetworkViewModel(private val container: AppContainer) : ViewModel() {
    val state = MutableStateFlow(NetworkState())
    val canUndo = container.tweaks.changedByUs.map { TweakId.AD_BLOCK_DNS in it }

    fun retry() { state.update { it.copy(unreadable = false) }; refresh() }
    fun setPeriod(period: Int) { state.update { it.copy(period = period, rows = null, unreadable = false) }; refresh() }

    fun refresh() = read({ state.update { it.copy(unreadable = it.rows == null) } }) {
        val period = state.value.period
        state.update { it.copy(dns = it.dns ?: container.network.dnsNow()) }
        val rows = try { load(period) } catch (e: CancellationException) { throw e } catch (e: Exception) { Log.w("Glaciar", "Sin recuento de datos", e); null }
        val restricted = container.network.restricted().orEmpty()
        // Si entretanto se ha elegido otro periodo, esta respuesta ya no vale.
        state.update { if (it.period != period) it else it.copy(rows = rows, unreadable = rows == null, restricted = restricted) }
        if (state.value.applying == null && !state.value.undoing) {
            val stuck = container.tweaks.isDnsStuck()
            state.update { it.copy(dns = container.network.dnsNow(), outcome = if (stuck) DnsOutcome.STUCK else it.outcome.takeIf { o -> o != DnsOutcome.STUCK }) }
        }
    }

    private suspend fun load(period: Int): List<DataRow>? {
        val usage = container.network.usage(System.currentTimeMillis() - DAYS[period] * UnusedApps.DAY) ?: return null
        val byUid = container.apps.load().groupBy { it.uid }.mapValues { (_, apps) -> apps.maxBy { it.totalBytes ?: 0 } }
        val rows = ArrayList<DataRow>()
        val groups = HashMap<Int, DataUse>()
        for ((uid, use) in usage) {
            val app = byUid[uid]?.takeIf { uid >= FIRST_APP_UID }
            if (app != null) { rows += DataRow("$uid", app, 0, use, container.apps.sharing(app).values.toList()); continue }
            val label = when {
                uid == Process.myUid() -> R.string.app_name
                uid == NetworkStats.Bucket.UID_REMOVED -> R.string.data_removed
                uid == NetworkStats.Bucket.UID_TETHERING -> R.string.data_tethering
                // Otro perfil, una app duplicada o una que ya no se puede nombrar.
                uid >= FIRST_APP_UID -> R.string.data_others
                else -> R.string.android_system
            }
            val before = groups[label] ?: DataUse()
            groups[label] = DataUse(before.mobile + use.mobile, before.wifi + use.wifi)
        }
        groups.mapTo(rows) { (label, use) -> DataRow("g$label", null, label, use) }
        return rows.filter { it.use.total > 0 }.sortedByDescending { it.use.total }
    }

    fun onDone(outcome: AppOutcome) { state.update { it.copy(last = outcome) }; refresh() }

    /** De uno en uno: medirlos a la vez haría que se estorbaran. */
    fun test() {
        if (state.value.testing) return
        state.update { it.copy(testing = true, current = null, tested = emptyMap(), outcome = null, undoFailed = false) }
        viewModelScope.launch(container.onError) {
            try {
                val current = container.network.measureCurrent()
                state.update { it.copy(current = current) }
                DnsServer.entries.forEach { server -> val ms = container.network.measure(server); state.update { it.copy(tested = it.tested + (server to ms)) } }
            } finally {
                state.update { it.copy(testing = false) }
            }
        }
    }

    /** Un DNS que no responde deja sin internet: si en unos segundos no funciona, se vuelve al de antes. */
    fun use(server: DnsServer) {
        if (state.value.applying != null) return
        state.update { it.copy(applying = server, outcome = null, undoFailed = false) }
        container.scope.launch {
            try {
                val outcome = container.tweaks.setDns(server.host)
                if (outcome != DnsOutcome.CHANGED) delay(SETTLE_MS)
                state.update { it.copy(outcome = outcome, dns = container.network.dnsNow()) }
            } finally {
                state.update { it.copy(applying = null) }
            }
        }
    }

    fun undo() {
        if (state.value.undoing) return
        state.update { it.copy(undoing = true, outcome = null, undoFailed = false) }
        container.scope.launch {
            try {
                val ok = container.tweaks.undo(TweakId.AD_BLOCK_DNS)
                delay(SETTLE_MS)
                state.update { it.copy(undoFailed = !ok, dns = container.network.dnsNow()) }
            } finally {
                state.update { it.copy(undoing = false) }
            }
        }
    }

    private companion object {
        val DAYS = listOf(1L, 7L, 30L)
        const val FIRST_APP_UID = 10_000
        /** Lo que tarda Android en pasar el ajuste a la red. */
        const val SETTLE_MS = 1_500L
    }
}

@Composable
fun NetworkScreen(container: AppContainer, onBack: () -> Unit) {
    val vm = viewModel { NetworkViewModel(container) }
    val state by vm.state.collectAsStateWithLifecycle()
    val canUndo by vm.canUndo.collectAsStateWithLifecycle(false)
    val access = rememberAccess(container)
    var section by rememberSaveable { mutableIntStateOf(0) }
    var open by remember { mutableStateOf<AppInfo?>(null) }
    var confirm by remember { mutableStateOf<DnsServer?>(null) }
    WhenVisible(access) { vm.refresh() }

    GlassList(result = if (section == 0) outcomeText(state.last) else null) {
        item("title") { BackTitle(stringResource(R.string.tool_network), onBack) }
        if (access != Access.READY) { item("access") { AccessCard(container, access) }; return@GlassList }
        item("segments") { Segments(listOf(stringResource(R.string.data_title), stringResource(R.string.dns_title)), section, { section = it }) }
        if (section == 0) usage(state, vm, container) { open = it } else dns(state, vm, canUndo) { confirm = it }
    }
    AppSheetHost(container, open, { open = null }, vm::onDone)
    confirm?.let { server ->
        Confirm(stringResource(R.string.dns_confirm_title, stringResource(server.title)), stringResource(R.string.dns_confirm), stringResource(R.string.dns_use), { vm.use(server) }, { confirm = null })
    }
}

private fun LazyListScope.usage(state: NetworkState, vm: NetworkViewModel, container: AppContainer, onOpen: (AppInfo) -> Unit) {
    item("period") { Segments(listOf(stringResource(R.string.data_day), stringResource(R.string.data_week), stringResource(R.string.data_month)), state.period, vm::setPeriod) }
    if (state.unreadable) { item("failed") { Failed(stringResource(R.string.data_unreadable), vm::retry) }; return }
    val rows = state.rows ?: run { item("loading") { Loading(stringResource(R.string.data_loading)) }; return }
    item("hero") {
        Panel {
            Hint(stringResource(R.string.data_used))
            RollingBytes(rows.sumOf { it.use.total }, MaterialTheme.typography.displaySmall)
            Hint(stringResource(R.string.data_split, bytes(rows.sumOf { it.use.mobile }), bytes(rows.sumOf { it.use.wifi })))
            ResultLine(outcomeText(state.last))
        }
    }
    item("hint") { Hint(stringResource(R.string.data_text), Modifier.padding(horizontal = 4.dp)) }
    items(rows, key = { it.key }, contentType = { "data" }) { row ->
        val split = stringResource(R.string.data_split, bytes(row.use.mobile), bytes(row.use.wifi))
        val limited = row.app != null && row.app.uid in state.restricted
        ListRow(
            row.app?.label ?: stringResource(row.label), listOfNotNull(
                split, stringResource(R.string.data_limited).takeIf { limited }, row.sharedWith.takeIf { it.isNotEmpty() }?.let { stringResource(R.string.data_shared, it.joinToString(", ")) },
            ).joinToString("\n"),
            leading = { AppIcon(row.app?.packageName ?: "android", container.apps) }, value = bytes(row.use.total), onClick = row.app?.let { app -> { onOpen(app) } },
        )
    }
}

private fun LazyListScope.dns(state: NetworkState, vm: NetworkViewModel, canUndo: Boolean, onUse: (DnsServer) -> Unit) {
    item("dnsHero") {
        Panel {
            Text(dnsLabel(state.dns), style = MaterialTheme.typography.titleMedium)
            Hint(stringResource(R.string.dns_text))
            ResultLine(if (state.undoFailed) stringResource(R.string.undo_failed) else state.outcome?.let { stringResource(it.message) })
            Spacer(Modifier.height(14.dp))
            GlassButton(stringResource(R.string.dns_measure), vm::test, Modifier.fillMaxWidth(), busy = state.testing || state.applying != null || state.undoing)
            // Si ya lo ha quitado alguien a mano no queda nada que devolver.
            if (canUndo && state.dns?.strict != false) { Spacer(Modifier.height(10.dp)); SoftButton(stringResource(R.string.dns_undo), vm::undo, enabled = state.applying == null && !state.undoing) }
        }
    }
    if (state.current == null && state.tested.isEmpty()) return
    item("now") { ListRow(stringResource(R.string.dns_now), state.dns?.host ?: stringResource(R.string.dns_network), leading = { Icon(Icons.Rounded.Wifi, null, tint = MaterialTheme.colorScheme.primary) }, value = state.current?.let { stringResource(R.string.milliseconds, it) } ?: "—") }
    // Si no responde ninguno y lo demás funciona, el problema es la red y no los servidores.
    if (state.current != null && state.tested.size == DnsServer.entries.size && state.tested.values.all { it == null }) item("blocked") { Hint(stringResource(R.string.dns_blocked), Modifier.padding(horizontal = 4.dp)) }
    items(state.tested.entries.sortedBy { it.value ?: Double.MAX_VALUE }, key = { it.key.name }, contentType = { "server" }) { (server, ms) ->
        val inUse = state.dns?.host == server.host
        ListRow(
            stringResource(server.title), stringResource(if (ms == null) R.string.dns_unreachable else if (inUse) R.string.dns_in_use else server.text),
            leading = { Icon(Icons.Rounded.Dns, null, tint = MaterialTheme.colorScheme.primary) }, value = ms?.let { stringResource(R.string.milliseconds, it) } ?: "—",
            // Uno que no responde desde esta red no se puede elegir: dejaría el móvil sin internet.
            onClick = if (ms == null || inUse || state.applying != null || state.undoing || state.testing) null else { { onUse(server) } },
        )
    }
}

@Composable
private fun dnsLabel(dns: DnsNow?): String = when {
    dns == null -> stringResource(R.string.measuring)
    !dns.online -> stringResource(R.string.dns_offline)
    dns.host == null -> stringResource(R.string.dns_current_network)
    else -> stringResource(R.string.dns_current, dns.host)
}

val DnsOutcome.message get() = when (this) {
    DnsOutcome.CHANGED -> R.string.dns_applied
    DnsOutcome.REVERTED -> R.string.dns_failed
    DnsOutcome.STUCK -> R.string.dns_stuck
    DnsOutcome.NOT_APPLIED -> R.string.tweaks_failed
}

private val DnsServer.title get() = when (this) {
    DnsServer.CLOUDFLARE -> R.string.dns_cloudflare
    DnsServer.GOOGLE -> R.string.dns_google
    DnsServer.QUAD9 -> R.string.dns_quad9
    DnsServer.ADGUARD -> R.string.dns_adguard
}

private val DnsServer.text get() = when (this) {
    DnsServer.CLOUDFLARE -> R.string.dns_cloudflare_text
    DnsServer.GOOGLE -> R.string.dns_google_text
    DnsServer.QUAD9 -> R.string.dns_quad9_text
    DnsServer.ADGUARD -> R.string.dns_adguard_text
}
