package com.julen.glaciar.feature

import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.julen.glaciar.AppContainer
import com.julen.glaciar.R
import com.julen.glaciar.core.shizuku.OpResult
import com.julen.glaciar.domain.ActiveRoles
import com.julen.glaciar.domain.AppInfo
import com.julen.glaciar.domain.ExtraKind
import com.julen.glaciar.domain.FactoryExtras
import com.julen.glaciar.domain.ProtectedPackages
import com.julen.glaciar.domain.UnusedApps
import com.julen.glaciar.ui.component.AppIcon
import com.julen.glaciar.ui.component.Confirm
import com.julen.glaciar.ui.component.GlassButton
import com.julen.glaciar.ui.component.Hint
import com.julen.glaciar.ui.component.ListRow
import com.julen.glaciar.ui.component.LocalScreenPadding
import com.julen.glaciar.ui.component.ResultLine
import com.julen.glaciar.ui.component.RollingBytes
import com.julen.glaciar.ui.component.ScreenTitle
import com.julen.glaciar.ui.component.Segments
import com.julen.glaciar.ui.component.SoftButton
import com.julen.glaciar.ui.component.ago
import com.julen.glaciar.ui.component.bytes
import com.julen.glaciar.ui.glass.Panel
import com.kyant.shapes.RoundedRectangle
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

enum class AppAction { UNINSTALL, DISABLE, ENABLE, RESTRICT, ALLOW }

data class AppsState(
    val loading: Boolean = true,
    val unused: List<AppInfo> = emptyList(),
    val heavy: List<AppInfo> = emptyList(),
    val factory: List<AppInfo> = emptyList(),
    val roles: ActiveRoles = ActiveRoles(emptySet()),
    val days: Int = 30,
    val selected: Set<String> = emptySet(),
    val busy: Boolean = false,
    /** Resultado de la última acción: etiqueta y si el sistema confirmó el cambio. */
    val last: Triple<String, AppAction, OpResult>? = null,
    val batch: Pair<Int, Int>? = null,
)

class AppsViewModel(private val container: AppContainer) : ViewModel() {
    val state = MutableStateFlow(AppsState())

    fun refresh() = viewModelScope.launch(container.onError) { reload() }

    private suspend fun reload() {
        val apps = container.apps.load()
        val roles = container.apps.activeRoles()
        val days = container.preferences.flow.first().unusedDays
        state.update { s ->
            s.copy(
                loading = false, roles = roles, days = days,
                unused = UnusedApps.find(apps, System.currentTimeMillis(), days, roles),
                heavy = apps.filter { !it.isSystem }.sortedByDescending { it.totalBytes ?: 0 },
                factory = apps.filter { it.disabledByUser || (it.isSystem && it.isEnabled && it.packageName in FactoryExtras.catalog && !ProtectedPackages.isProtected(it.packageName)) }.sortedBy { it.label.lowercase() },
            )
        }
    }

    fun setDays(days: Int) = viewModelScope.launch { container.preferences.setUnusedDays(days); reload() }
    fun toggle(pkg: String) = state.update { it.copy(selected = if (pkg in it.selected) it.selected - pkg else it.selected + pkg) }

    fun act(app: AppInfo, action: AppAction) {
        if (state.value.busy) return
        state.update { it.copy(busy = true, last = null, batch = null) }
        container.scope.launch {
            try {
                val result = perform(app, action)
                state.update { it.copy(last = Triple(app.label, action, result)) }
            } finally {
                state.update { it.copy(busy = false) }
            }
            reload()
        }
    }

    /** Evalúa cada app por separado: un fallo no detiene el resto y se informa de cuántas se fueron de verdad. */
    fun uninstallSelected() {
        val targets = state.value.run { unused.filter { it.packageName in selected } }
        if (state.value.busy || targets.isEmpty()) return
        state.update { it.copy(busy = true, last = null, batch = null) }
        container.scope.launch {
            try {
                val done = targets.count { perform(it, AppAction.UNINSTALL).ok }
                state.update { it.copy(selected = emptySet(), batch = done to targets.size) }
            } finally {
                state.update { it.copy(busy = false) }
            }
            reload()
        }
    }

    private suspend fun perform(app: AppInfo, action: AppAction): OpResult = when (action) {
        AppAction.UNINSTALL -> container.apps.uninstall(app)
        AppAction.DISABLE -> container.apps.disable(app)
        AppAction.ENABLE -> container.apps.enable(app)
        AppAction.RESTRICT -> container.apps.restrict(app)
        AppAction.ALLOW -> container.apps.allowBackground(app)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppsScreen(container: AppContainer) {
    val vm = viewModel { AppsViewModel(container) }
    val state by vm.state.collectAsStateWithLifecycle()
    val access = rememberAccess(container)
    var section by rememberSaveable { mutableIntStateOf(0) }
    var open by remember { mutableStateOf<AppInfo?>(null) }
    var confirm by remember { mutableStateOf<Pair<AppInfo?, AppAction>?>(null) }
    WhenVisible(access) { vm.refresh() }

    LazyColumn(contentPadding = LocalScreenPadding.current, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item("title") { ScreenTitle(stringResource(R.string.tab_apps)) }
        if (access != Access.READY) { item("access") { AccessCard(container, access) }; return@LazyColumn }
        item("segments") { Segments(listOf(stringResource(R.string.apps_unused), stringResource(R.string.apps_heavy), stringResource(R.string.apps_factory)), section, { section = it }) }
        val list = when (section) { 0 -> state.unused; 1 -> state.heavy; else -> state.factory }
        item("hero-$section") {
            Panel {
                when (section) {
                    0 -> {
                        val chosen = state.unused.filter { it.packageName in state.selected }
                        if (state.unused.isEmpty()) Hint(stringResource(if (state.loading) R.string.apps_loading else R.string.apps_unused_empty))
                        else {
                            RollingBytes((chosen.ifEmpty { state.unused }).sumOf { it.totalBytes ?: 0 }, MaterialTheme.typography.displaySmall)
                            Hint(pluralStringResource(R.plurals.apps_unused_summary, state.unused.size, state.unused.size, state.days))
                        }
                        Spacer(Modifier.height(12.dp))
                        Segments(listOf("30", "60", "90", "180").map { stringResource(R.string.days_short, it) }, listOf(30, 60, 90, 180).indexOf(state.days).coerceAtLeast(0), { vm.setDays(listOf(30, 60, 90, 180)[it]) })
                        if (chosen.isNotEmpty() || state.busy) {
                            Spacer(Modifier.height(14.dp))
                            GlassButton(pluralStringResource(R.plurals.apps_uninstall_n, chosen.size, chosen.size), { confirm = null to AppAction.UNINSTALL }, busy = state.busy)
                        }
                    }
                    1 -> { RollingBytes(state.heavy.sumOf { it.totalBytes ?: 0 }, MaterialTheme.typography.displaySmall); Hint(stringResource(R.string.apps_heavy_text)) }
                    else -> Hint(stringResource(R.string.apps_factory_text))
                }
                ResultLine(resultText(state))
            }
        }
        if (section == 2 && list.isEmpty() && !state.loading) item("empty") { Hint(stringResource(R.string.apps_factory_empty), Modifier.padding(8.dp)) }
        items(list, key = { it.packageName }, contentType = { "app" }) { app ->
            val used = app.lastUsed?.takeIf { it > 0 }?.let { stringResource(R.string.used_ago, ago(it)) } ?: stringResource(R.string.never_opened)
            when (section) {
                0 -> ListRow(app.label, used, leading = { AppIcon(app.packageName, container.apps) }, value = bytes(app.totalBytes ?: 0), checked = app.packageName in state.selected, onClick = { vm.toggle(app.packageName) })
                1 -> ListRow(app.label, used, leading = { AppIcon(app.packageName, container.apps) }, value = bytes(app.totalBytes ?: 0), onClick = { open = app })
                else -> ListRow(app.label, FactoryExtras.catalog[app.packageName]?.let { stringResource(it.text) }, leading = { AppIcon(app.packageName, container.apps) }, value = if (app.isEnabled) null else stringResource(R.string.disabled), onClick = { open = app })
            }
        }
    }

    open?.let { app ->
        ModalBottomSheet({ open = null }, shape = RoundedRectangle(36.dp), containerColor = MaterialTheme.colorScheme.surfaceContainerHigh) {
            AppSheet(app, container, state.roles) { action -> open = null; if (action == AppAction.UNINSTALL || action == AppAction.DISABLE) confirm = app to action else vm.act(app, action) }
        }
    }
    confirm?.let { (app, action) ->
        val batch = state.unused.count { it.packageName in state.selected }
        val title = app?.label ?: pluralStringResource(R.plurals.apps_uninstall_n, batch, batch)
        Confirm(
            title, stringResource(if (action == AppAction.DISABLE) R.string.confirm_disable else R.string.confirm_uninstall),
            stringResource(if (action == AppAction.DISABLE) R.string.action_disable else R.string.action_uninstall),
            onConfirm = { if (app != null) vm.act(app, action) else vm.uninstallSelected() }, onDismiss = { confirm = null }, danger = action == AppAction.UNINSTALL,
        )
    }
}

@Composable
private fun resultText(state: AppsState): String? {
    state.batch?.let { (done, all) -> return stringResource(R.string.batch_result, done, all) }
    val (label, action, result) = state.last ?: return null
    if (!result.ok) return if (result.detail == "protected") stringResource(R.string.app_protected, label) else stringResource(R.string.app_failed, label)
    return stringResource(
        when (action) {
            AppAction.UNINSTALL -> R.string.app_uninstalled
            AppAction.DISABLE -> R.string.app_disabled
            AppAction.ENABLE -> R.string.app_enabled
            AppAction.RESTRICT -> R.string.app_restricted
            AppAction.ALLOW -> R.string.app_allowed
        }, label,
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AppSheet(app: AppInfo, container: AppContainer, roles: ActiveRoles, onAction: (AppAction) -> Unit) {
    val context = LocalContext.current
    Column(Modifier.padding(start = 24.dp, end = 24.dp, bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            AppIcon(app.packageName, container.apps, 56.dp)
            Column {
                Text(app.label, style = MaterialTheme.typography.titleLarge)
                Hint(app.packageName)
            }
        }
        val app1 = app.appBytes; val data = app.dataBytes; val cache = app.cacheBytes
        if (app1 != null && data != null && cache != null) Hint(stringResource(R.string.app_sizes, bytes(app1), bytes((data - cache).coerceAtLeast(0)), bytes(cache)))
        app.lastUsed?.let { Hint(if (it > 0) stringResource(R.string.used_ago, ago(it)) else stringResource(R.string.never_opened)) }
        if (app.packageName in roles.packages) { Hint(stringResource(R.string.app_role)) }
        val free = app.packageName !in roles.packages && !ProtectedPackages.isProtected(app.packageName)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (free && !app.isSystem) SoftButton(stringResource(R.string.action_uninstall), { onAction(AppAction.UNINSTALL) }, danger = true)
            if (!app.isEnabled) SoftButton(stringResource(R.string.action_enable), { onAction(AppAction.ENABLE) })
            else if (free) SoftButton(stringResource(R.string.action_disable), { onAction(AppAction.DISABLE) })
            if (app.backgroundRestricted) SoftButton(stringResource(R.string.action_allow), { onAction(AppAction.ALLOW) })
            else if (free) SoftButton(stringResource(R.string.action_restrict), { onAction(AppAction.RESTRICT) })
            context.packageManager.getLaunchIntentForPackage(app.packageName)?.let { launch: Intent -> SoftButton(stringResource(R.string.action_open), { context.open(launch) }) }
            SoftButton(stringResource(R.string.action_info), { context.openAppInfo(app.packageName) })
        }
        Hint(stringResource(R.string.restrict_note))
    }
}

private val ExtraKind.text get() = when (this) {
    ExtraKind.ADS -> R.string.extra_ads
    ExtraKind.TELEMETRY -> R.string.extra_telemetry
    ExtraKind.STORE -> R.string.extra_store
    ExtraKind.CONTENT -> R.string.extra_content
    ExtraKind.PARTNER -> R.string.extra_partner
    ExtraKind.TOOL -> R.string.extra_tool
}
