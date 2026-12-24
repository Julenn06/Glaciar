package com.julen.glaciar.feature

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.julen.glaciar.AppContainer
import com.julen.glaciar.R
import com.julen.glaciar.domain.AppInfo
import com.julen.glaciar.domain.Opening
import com.julen.glaciar.domain.ProtectedPackages
import com.julen.glaciar.domain.StartupRules
import com.julen.glaciar.domain.searchKey
import com.julen.glaciar.ui.component.AppIcon
import com.julen.glaciar.ui.component.AppRow
import com.julen.glaciar.ui.component.Confirm
import com.julen.glaciar.ui.component.Fact
import com.julen.glaciar.ui.component.Failed
import com.julen.glaciar.ui.component.GlassButton
import com.julen.glaciar.ui.component.GlassList
import com.julen.glaciar.ui.component.Hint
import com.julen.glaciar.ui.component.LevelTube
import com.julen.glaciar.ui.component.Loading
import com.julen.glaciar.ui.component.SearchField
import com.julen.glaciar.ui.component.SectionTitle
import com.julen.glaciar.ui.component.SoftButton
import com.julen.glaciar.ui.glass.Panel
import com.julen.glaciar.ui.theme.tabular
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** [problem] explica por qué falta el dato. */
data class StartupState(
    val apps: List<AppInfo>? = null,
    val failed: Boolean = false,
    /** Sin saber qué apps cumplen una función no se puede ofrecer ninguna: habría que cerrarla. */
    val rolesUnknown: Boolean = false,
    val target: AppInfo? = null,
    /** Aperturas medidas; null = no se está midiendo. */
    val runs: Int? = null,
    val compiling: Boolean = false,
    val before: Opening? = null,
    val after: Opening? = null,
    @StringRes val problem: Int? = null,
) {
    val busy: Boolean get() = runs != null || compiling
}

class StartupViewModel(private val container: AppContainer) : ViewModel() {
    val state = MutableStateFlow(StartupState())
    private var job: Job? = null

    fun refresh() = read({ state.update { it.copy(failed = it.apps == null) } }) {
        val roles = container.apps.activeRoles()
        // Medir obliga a cerrarla: ninguna que esté cumpliendo una función.
        val apps = container.apps.load().filter { it.isEnabled && it.launchable && it.packageName !in roles.packages && !ProtectedPackages.isProtected(it.packageName) }
        state.update { it.copy(apps = apps.sortedByDescending { app -> app.lastUsed ?: 0 }, failed = false, rolesUnknown = !roles.complete) }
    }

    fun stop() { job?.cancel() }

    fun measure(app: AppInfo) = run(app) { state.update { it.copy(before = time(app)) } }

    fun optimize() {
        val app = state.value.target ?: return
        val before = state.value.before ?: return
        run(app) {
            state.update { it.copy(before = before, compiling = true) }
            val result = try { container.cleaner.compile(app) } finally { state.update { it.copy(compiling = false) } }
            if (!result.ok) {
                state.update { it.copy(problem = when (result.detail) { "compiled" -> R.string.startup_optimized; "no_profile" -> R.string.startup_no_profile; else -> R.string.startup_no_optimize }) }
                return@run
            }
            state.update { it.copy(after = time(app)) }
        }
    }

    private suspend fun time(app: AppInfo): Opening? {
        // La lista puede llevar un rato en pantalla: entretanto puede haberse convertido en el teclado.
        if (container.apps.blocker(app.packageName) != null) { state.update { it.copy(problem = R.string.startup_blocked) }; return null }
        state.update { it.copy(runs = 0) }
        val opening = container.cleaner.startup(app) { done -> state.update { it.copy(runs = done) } }
        state.update { it.copy(runs = null, problem = R.string.startup_failed.takeIf { opening == null }) }
        return opening
    }

    /** Al salir de la pantalla se cancela: si no, la app elegida seguiría abriéndose sola. */
    private fun run(app: AppInfo, block: suspend () -> Unit) {
        if (state.value.busy) return
        state.update { it.copy(target = app, before = null, after = null, problem = null, runs = 0) }
        job = viewModelScope.launch(container.onError) { try { state.update { it.copy(runs = null) }; block() } finally { state.update { it.copy(runs = null, compiling = false) } } }
    }
}

@Composable
fun StartupScreen(container: AppContainer, onBack: () -> Unit) {
    val vm = viewModel { StartupViewModel(container) }
    val state by vm.state.collectAsStateWithLifecycle()
    val access = rememberAccess(container)
    val list = rememberLazyListState()
    var query by rememberSaveable { mutableStateOf("") }
    var confirm by remember { mutableStateOf<AppInfo?>(null) }
    val key = query.trim().searchKey()
    WhenVisible(access) { if (!state.busy) vm.refresh() }
    // El resultado sale arriba: al elegir una app del final de la lista no se vería.
    LaunchedEffect(state.target, state.busy) { if (state.target != null) list.animateScrollToItem(0) }

    GlassList(state = list) {
        item("title") { BackTitle(stringResource(R.string.tool_startup), onBack) }
        if (access != Access.READY) { item("access") { AccessCard(container, access) }; return@GlassList }
        item("hero") { Meter(state, container, vm) }
        if (state.rolesUnknown) { item("roles") { Failed(stringResource(R.string.roles_unreadable), vm::refresh) }; return@GlassList }
        if (state.failed) { item("failed") { Failed(stringResource(R.string.apps_unreadable), vm::refresh) }; return@GlassList }
        val apps = state.apps ?: run { item("loading") { Loading(stringResource(R.string.apps_loading)) }; return@GlassList }
        if (state.busy) return@GlassList
        item("pick") { SectionTitle(stringResource(if (apps.isEmpty()) R.string.startup_empty else R.string.startup_pick)) }
        if (apps.size > SEARCH_FROM) item("search") { SearchField(query, { query = it }, stringResource(R.string.apps_search)) }
        val shown = if (apps.size > SEARCH_FROM) apps.filter { key in it.label.searchKey() || key in it.packageName } else apps
        if (shown.isEmpty() && apps.isNotEmpty()) item("nothing") { Hint(stringResource(R.string.search_nothing), Modifier.padding(8.dp)) }
        items(shown, key = { it.packageName }, contentType = { "app" }) { app -> AppRow(app, container.apps, onClick = { confirm = app }) }
    }
    confirm?.let { app -> Confirm(app.label, stringResource(R.string.startup_confirm), stringResource(R.string.startup_measure), { vm.measure(app) }, { confirm = null }) }
}

@Composable
private fun Meter(state: StartupState, container: AppContainer, vm: StartupViewModel) = Panel {
    val app = state.target
    if (app == null) {
        Text(stringResource(R.string.startup_title), style = MaterialTheme.typography.titleLarge)
        Spacer(Modifier.height(6.dp))
        Hint(stringResource(R.string.startup_text))
        return@Panel
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        AppIcon(app.packageName, container.apps)
        Text(app.label, style = MaterialTheme.typography.titleLarge)
    }
    val before = state.before
    val after = state.after
    if (before != null) {
        Spacer(Modifier.height(14.dp))
        if (after == null) {
            Hint(stringResource(R.string.startup_time))
            Text(seconds(before), style = MaterialTheme.typography.displaySmall.tabular)
        } else {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Fact(stringResource(R.string.startup_before), seconds(before), Modifier.weight(1f))
                Fact(stringResource(R.string.startup_after), seconds(after), Modifier.weight(1f))
            }
            Spacer(Modifier.height(10.dp))
            val change = StartupRules.change(before, after)
            Text(
                when { change == null -> stringResource(R.string.startup_same); change < 0 -> stringResource(R.string.startup_faster, -change); else -> stringResource(R.string.startup_slower, change) },
                style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary,
            )
        }
    }
    state.problem?.let { Spacer(Modifier.height(10.dp)); Text(stringResource(it), color = MaterialTheme.colorScheme.tertiary, style = MaterialTheme.typography.bodyMedium) }
    val runs = state.runs
    if (state.busy) {
        Spacer(Modifier.height(14.dp))
        Hint(if (runs != null) stringResource(R.string.startup_running, runs, StartupRules.RUNS) else stringResource(R.string.startup_compiling))
        if (runs != null) { Spacer(Modifier.height(10.dp)); LevelTube(runs / StartupRules.RUNS.toFloat()); Spacer(Modifier.height(14.dp)); SoftButton(stringResource(R.string.stress_stop), vm::stop, Modifier.fillMaxWidth()) }
    } else if (before != null && after == null && state.problem == null) {
        Spacer(Modifier.height(16.dp))
        GlassButton(stringResource(R.string.startup_optimize), vm::optimize, Modifier.fillMaxWidth())
    }
}

@Composable
private fun seconds(opening: Opening) = stringResource(R.string.startup_seconds, opening.ms / 1000f)
