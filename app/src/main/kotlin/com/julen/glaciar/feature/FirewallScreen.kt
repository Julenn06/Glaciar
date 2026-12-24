package com.julen.glaciar.feature

import android.Manifest
import android.content.Intent
import android.provider.Settings
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.julen.glaciar.AppContainer
import com.julen.glaciar.BuildConfig
import com.julen.glaciar.R
import com.julen.glaciar.domain.AppInfo
import com.julen.glaciar.domain.ProtectedPackages
import com.julen.glaciar.domain.UnusedApps
import com.julen.glaciar.domain.searchKey
import com.julen.glaciar.ui.component.AppRow
import com.julen.glaciar.ui.component.Failed
import com.julen.glaciar.ui.component.GlassList
import com.julen.glaciar.ui.component.Hint
import com.julen.glaciar.ui.component.Loading
import com.julen.glaciar.ui.component.ResultLine
import com.julen.glaciar.ui.component.SearchField
import com.julen.glaciar.ui.component.Segments
import com.julen.glaciar.ui.component.Selection
import com.julen.glaciar.ui.component.SoftButton
import com.julen.glaciar.ui.component.bytes
import com.julen.glaciar.ui.component.flip
import com.julen.glaciar.ui.glass.Panel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** @param used bytes en 7 días; null si Android no da el recuento. @param sharedWith apps a las que también alcanza el corte. @param byOther no lo cortó Glaciar. */
data class NetApp(val app: AppInfo, val used: Long?, val sharedWith: List<String>, val byOther: Boolean = false)

internal const val SEARCH_FROM = 12

/** Cambio a varias apps, con lo que el núcleo ha confirmado. */
data class CutBatch(val cut: Boolean, val done: Int, val total: Int)

data class FirewallState(
    val open: List<NetApp>? = null,
    val cut: List<NetApp> = emptyList(),
    val failed: Boolean = false,
    /** Cortes elegidos que no se han podido reponer: esas apps tienen internet. */
    val lost: Int = 0,
    /** Sin saber qué apps cumplen una función no se ofrece cortar ninguna, pero sí devolver lo cortado. */
    val rolesUnknown: Boolean = false,
    /** Tras reiniciar, Glaciar no podría reponer los cortes ni avisar de que se han perdido. */
    val needsNotice: Boolean = false,
    val needsAutostart: Boolean = false,
    val selected: Set<String> = emptySet(),
    val busy: Boolean = false,
    val batch: CutBatch? = null,
)

class FirewallViewModel(private val container: AppContainer) : ViewModel() {
    val state = MutableStateFlow(FirewallState())

    fun refresh() { read({ state.update { it.copy(failed = it.open == null) } }) { reload() } }

    private suspend fun reload() {
        val lost = container.firewall.restore()
        val now = container.firewall.now()
        if (now == null) { state.update { it.copy(failed = true) }; return }
        val roles = container.apps.activeRoles()
        val online = container.firewall.online()
        val usage = container.network.usage(System.currentTimeMillis() - 7 * UnusedApps.DAY)
        val apps = container.apps.load().map { it to container.apps.sharing(it) }
        val ours = container.firewall.ours()
        fun row(app: AppInfo, shared: Map<String, String>) = NetApp(app, usage?.let { it[app.uid]?.total ?: 0 }, shared.values.toList(), now.blocks(app.uid) && app.uid !in ours)
        // Lo cortado se enseña siempre, cumpla lo que cumpla ahora: si no, no habría forma de devolvérselo.
        val (cut, rest) = apps.partition { (app, _) -> now.blocks(app.uid) }
        val open = rest.filter { (app, shared) ->
            app.isEnabled && app.packageName in online && roles.complete && (!app.isSystem || app.launchable) && (shared.keys + app.packageName).none { it in roles.packages || ProtectedPackages.isProtected(it) }
        }
        val order = compareByDescending<NetApp> { it.used ?: 0 }.thenBy { it.app.label.lowercase() }
        state.update { s ->
            s.copy(
                open = open.map { row(it.first, it.second) }.sortedWith(order), cut = cut.map { row(it.first, it.second) }.sortedWith(order), failed = false, lost = lost,
                rolesUnknown = !roles.complete, needsNotice = !container.apps.canNotify(), needsAutostart = container.background.canAutostart(BuildConfig.APPLICATION_ID) == false,
                selected = s.selected intersect apps.mapTo(HashSet()) { it.first.packageName },
            )
        }
    }

    fun toggle(pkg: String) = state.update { it.copy(selected = it.selected.flip(pkg), batch = null) }
    fun select(packages: Set<String>) = state.update { it.copy(selected = packages, batch = null) }

    fun allowAutostart() { container.scope.launch { container.background.setAutostart(BuildConfig.APPLICATION_ID, "Glaciar", true); reload() } }

    /** Una a una: si una falla, el resto sigue. */
    fun change(cut: Boolean) {
        val s = state.value
        val targets = (if (cut) s.open.orEmpty() else s.cut).map { it.app }.filter { it.packageName in s.selected }
        if (s.busy || targets.isEmpty()) return
        state.update { it.copy(busy = true, batch = null) }
        container.scope.launch {
            try {
                val done = targets.count { container.firewall.setCut(it, cut).ok }
                reload()
                state.update { it.copy(batch = CutBatch(cut, done, targets.size), selected = emptySet()) }
            } finally {
                state.update { it.copy(busy = false) }
            }
        }
    }
}

@Composable
fun FirewallScreen(container: AppContainer, onBack: () -> Unit) {
    val vm = viewModel { FirewallViewModel(container) }
    val state by vm.state.collectAsStateWithLifecycle()
    val access = rememberAccess(container)
    var section by rememberSaveable { mutableIntStateOf(0) }
    var query by rememberSaveable { mutableStateOf("") }
    val key = query.trim().searchKey()
    val context = LocalContext.current
    val activity = LocalActivity.current
    val pending by produceState(0, access) { value = container.firewall.pending() }
    val askNotifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        // Rechazado del todo, Android ya no pregunta: solo queda su pantalla de ajustes.
        if (!granted && activity?.shouldShowRequestPermissionRationale(Manifest.permission.POST_NOTIFICATIONS) == false) context.open(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName))
        vm.refresh()
    }
    WhenVisible(access) { vm.refresh() }

    val cutting = section == 0
    val list = if (cutting) state.open.orEmpty() else state.cut
    // Con pocas apps el buscador solo estorba.
    val shown = if (list.size > SEARCH_FROM) list.filter { key in it.app.label.searchKey() || key in it.app.packageName } else list
    val chosen = list.count { it.app.packageName in state.selected }
    val result = state.batch?.let { stringResource(if (it.cut) R.string.net_cut_result else R.string.net_open_result, it.done, it.total) }
    val selection = if (access != Access.READY || state.failed || chosen == 0) null else Selection(
        summary = pluralStringResource(R.plurals.apps_selected, chosen, chosen), action = stringResource(if (cutting) R.string.net_cut_action else R.string.net_open_action),
        onAction = { vm.change(cutting) }, onClear = { vm.select(emptySet()) },
        // Marcar todas solo tiene sentido para devolver: cortar internet a todo a la vez casi siempre sería un error.
        all = { vm.select(state.selected + shown.map { it.app.packageName }) }.takeIf { !cutting && shown.any { it.app.packageName !in state.selected } }, busy = state.busy,
    )

    GlassList(selection = selection, result = result) {
        item("title") { BackTitle(stringResource(R.string.tool_firewall), onBack) }
        when {
            access != Access.READY -> {
                item("access") { AccessCard(container, access) }
                if (pending > 0) item("pending") { Panel { Hint(pluralStringResource(R.plurals.net_pending, pending, pending)) } }
                return@GlassList
            }
            state.failed -> { item("failed") { Failed(stringResource(R.string.net_unreadable), vm::refresh) }; return@GlassList }
            state.open == null -> { item("loading") { Loading(stringResource(R.string.apps_loading)) }; return@GlassList }
        }
        item("segments") { Segments(listOf(stringResource(R.string.net_open), stringResource(R.string.net_cut)), section, { section = it; vm.select(emptySet()) }) }
        item("hero") {
            Panel {
                Text(pluralStringResource(R.plurals.apps_count, list.size, list.size), style = MaterialTheme.typography.titleLarge)
                Spacer(Modifier.height(6.dp))
                Hint(stringResource(if (cutting) R.string.net_open_text else if (list.isEmpty()) R.string.net_cut_empty else R.string.net_cut_text))
                if (state.lost > 0) { Spacer(Modifier.height(6.dp)); Text(pluralStringResource(R.plurals.net_lost, state.lost, state.lost), color = MaterialTheme.colorScheme.tertiary, style = MaterialTheme.typography.bodyMedium) }
                ResultLine(result)
            }
        }
        if (state.cut.any { !it.byOther } && (state.needsNotice || state.needsAutostart)) item("reboot") {
            Panel {
                Text(stringResource(R.string.net_unwarned), style = MaterialTheme.typography.titleSmall)
                Spacer(Modifier.height(4.dp))
                Hint(stringResource(if (state.needsAutostart) R.string.net_unwarned_autostart else R.string.net_unwarned_notice))
                Spacer(Modifier.height(12.dp))
                SoftButton(stringResource(R.string.net_unwarned_action), { if (state.needsAutostart) vm.allowAutostart(); if (state.needsNotice) askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS) })
            }
        }
        if (cutting && state.rolesUnknown) { item("roles") { Failed(stringResource(R.string.roles_unreadable), vm::refresh) }; return@GlassList }
        if (list.size > SEARCH_FROM) item("search") { SearchField(query, { query = it }, stringResource(R.string.apps_search)) }
        if (shown.isEmpty() && list.isNotEmpty()) item("nothing") { Hint(stringResource(R.string.search_nothing), Modifier.padding(8.dp)) }
        items(shown, key = { "$cutting:${it.app.packageName}" }, contentType = { "app" }) { row ->
            val used = row.used?.let { if (it > 0) stringResource(R.string.net_used, bytes(it)) else stringResource(R.string.net_unused) }
            AppRow(
                row.app, container.apps, text = listOfNotNull(used, stringResource(R.string.net_by_other).takeIf { row.byOther }, row.sharedWith.takeIf { it.isNotEmpty() }?.let { stringResource(R.string.shared_uid, it.joinToString(", ")) }).joinToString("\n").ifEmpty { null },
                checked = row.app.packageName in state.selected, onClick = { vm.toggle(row.app.packageName) },
            )
        }
    }
}
