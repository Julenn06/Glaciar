package com.julen.glaciar.feature

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.julen.glaciar.AppContainer
import com.julen.glaciar.R
import com.julen.glaciar.core.system.GoneApp
import com.julen.glaciar.core.system.GoneKind
import com.julen.glaciar.domain.AppInfo
import com.julen.glaciar.domain.ExtraKind
import com.julen.glaciar.domain.FactoryExtras
import com.julen.glaciar.domain.UnusedApps
import com.julen.glaciar.domain.searchKey
import com.julen.glaciar.ui.component.AppIcon
import com.julen.glaciar.ui.component.AppRow
import com.julen.glaciar.ui.component.Confirm
import com.julen.glaciar.ui.component.Failed
import com.julen.glaciar.ui.component.GlassList
import com.julen.glaciar.ui.component.Hint
import com.julen.glaciar.ui.component.ListRow
import com.julen.glaciar.ui.component.Loading
import com.julen.glaciar.ui.component.ResultLine
import com.julen.glaciar.ui.component.RollingBytes
import com.julen.glaciar.ui.component.ScreenTitle
import com.julen.glaciar.ui.component.SearchField
import com.julen.glaciar.ui.component.Segments
import com.julen.glaciar.ui.component.Selection
import com.julen.glaciar.ui.component.SortMenu
import com.julen.glaciar.ui.component.bytes
import com.julen.glaciar.ui.component.flip
import com.julen.glaciar.ui.component.lastUse
import com.julen.glaciar.ui.glass.Panel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

enum class AppsSection(@StringRes val title: Int) { ALL(R.string.apps_all), UNUSED(R.string.apps_unused), FACTORY(R.string.apps_factory), GONE(R.string.apps_gone) }

enum class AppSort(@StringRes val title: Int, val order: Comparator<AppInfo>) {
    SIZE(R.string.sort_size, compareByDescending { it.totalBytes ?: 0 }),
    OLDEST(R.string.sort_unused, compareBy { it.lastUsed ?: Long.MAX_VALUE }),
    RECENT(R.string.sort_new, compareByDescending { it.installedAt }),
    CACHE(R.string.sort_cache, compareByDescending { it.cacheBytes ?: 0 }),
    NAME(R.string.sort_name, compareBy { it.label.searchKey() }),
}

/** Recuperar una app archivada depende de la tienda: pedirlo no es haberlo conseguido. */
enum class BackStage(@StringRes val text: Int) { ASKED(R.string.back_asked), DONE(R.string.back_done), FAILED(R.string.back_failed) }

/** Qué se ha hecho con varias apps a la vez y con cuántas ha salido bien. */
data class AppBatch(val action: AppAction, val done: Int, val asked: Int)

data class AppsState(
    val loading: Boolean = true,
    val failed: Boolean = false,
    val all: List<AppInfo> = emptyList(),
    val unused: List<AppInfo> = emptyList(),
    val factory: List<AppInfo> = emptyList(),
    val gone: List<GoneApp> = emptyList(),
    /** De las que no se usan, las que la tienda sabe volver a bajar. */
    val archivable: Set<String> = emptySet(),
    val days: Int = DAYS.first(),
    /** Plazo con el que se calculó [unused]: al cambiarlo, la lista tarda un momento en ponerse al día. */
    val listedDays: Int = days,
    /** Android todavía no guarda tanto historial como el plazo elegido. */
    val shortHistory: Boolean = false,
    val query: String = "",
    val sort: AppSort = AppSort.SIZE,
    val selected: Set<String> = emptySet(),
    val busy: Boolean = false,
    val last: AppOutcome? = null,
    val batch: AppBatch? = null,
    val back: Pair<GoneApp, BackStage>? = null,
)

private val DAYS = listOf(30, 60, 90, 180)

class AppsViewModel(private val container: AppContainer) : ViewModel() {
    val state = MutableStateFlow(AppsState())

    fun refresh() { read({ state.update { it.copy(failed = it.all.isEmpty()) } }) { reload() } }

    private suspend fun reload(freshSizes: Boolean = false) {
        try {
            val apps = container.apps.load(freshSizes)
            val roles = container.apps.activeRoles()
            val days = container.preferences.flow.first().unusedDays
            val now = System.currentTimeMillis()
            val unused = UnusedApps.find(apps, now, days, roles, container.apps.historySince)
            val archivable = unused.filter { container.apps.isArchivable(it) }.mapTo(HashSet()) { it.packageName }
            val gone = container.apps.gone()
            state.update { s ->
                s.copy(
                    failed = false, days = days, listedDays = days, unused = unused, archivable = archivable, gone = gone, all = apps.filter { !it.isSystem || it.launchable },
                    shortHistory = container.apps.historySince > now - days * UnusedApps.DAY,
                    factory = apps.filter { it.disabledByUser || (it.isSystem && it.isEnabled && it.packageName in FactoryExtras.catalog) }.sortedBy { it.label.lowercase() },
                    selected = s.selected intersect apps.mapTo(HashSet()) { it.packageName },
                )
            }
        } finally {
            state.update { it.copy(loading = false) }
        }
    }

    fun setDays(days: Int) {
        // El selector responde al momento; la lista llega en cuanto se vuelve a calcular.
        state.update { it.copy(days = days, selected = emptySet()) }
        viewModelScope.launch(container.onError) { container.preferences.setUnusedDays(days); reload() }
    }

    fun search(text: String) = state.update { it.copy(query = text) }
    fun sort(by: AppSort) = state.update { it.copy(sort = by) }
    fun toggle(pkg: String) = state.update { it.copy(selected = it.selected.flip(pkg)) }
    fun select(packages: Set<String>) = state.update { it.copy(selected = packages) }
    fun changeSection() = state.update { it.copy(selected = emptySet(), last = null, batch = null, back = null) }

    fun onDone(outcome: AppOutcome) {
        state.update { it.copy(last = outcome, batch = null, back = null) }
        refresh()
    }

    /**
     * Recibe justo las apps que se han confirmado: la lista puede cambiar con el diálogo abierto. Evalúa cada una por
     * separado: un fallo no detiene el resto y se informa de cuántas han salido de verdad.
     */
    fun run(targets: List<AppInfo>, action: AppAction) {
        if (state.value.busy || targets.isEmpty()) return
        state.update { it.copy(busy = true, last = null, batch = null, back = null) }
        container.scope.launch {
            try {
                val done = targets.count { container.perform(it, action).ok }
                container.monitor.spaceChanged()
                reload()
                state.update { it.copy(selected = emptySet(), batch = AppBatch(action, done, targets.size)) }
            } finally {
                state.update { it.copy(busy = false) }
            }
        }
    }

    fun bringBack(app: GoneApp) {
        if (state.value.busy) return
        state.update { it.copy(busy = true, last = null, batch = null, back = null) }
        container.scope.launch {
            try {
                val stage = if (!container.apps.bringBack(app).ok) BackStage.FAILED else if (app.kind == GoneKind.ARCHIVED) BackStage.ASKED else BackStage.DONE
                reload()
                state.update { it.copy(back = app to stage) }
                if (stage == BackStage.ASKED) viewModelScope.launch(container.onError) {
                    if (!container.apps.awaitBack(app)) return@launch
                    reload()
                    // Solo si sigue en pantalla el aviso de esta app: no se pisa el resultado de otra cosa.
                    state.update { if (it.back?.first == app) it.copy(back = app to BackStage.DONE) else it }
                }
            } finally {
                state.update { it.copy(busy = false) }
            }
        }
    }
}

@Composable
fun AppsScreen(container: AppContainer) {
    val vm = viewModel { AppsViewModel(container) }
    val state by vm.state.collectAsStateWithLifecycle()
    val access = rememberAccess(container)
    var section by rememberSaveable { mutableStateOf(AppsSection.ALL) }
    var open by remember { mutableStateOf<AppInfo?>(null) }
    var confirm by remember { mutableStateOf<Pair<AppAction, List<AppInfo>>?>(null) }
    WhenVisible(access) { vm.refresh() }

    val list = when (section) { AppsSection.UNUSED -> state.unused; AppsSection.FACTORY -> state.factory; else -> emptyList() }
    val chosen = list.filter { it.packageName in state.selected }
    val archivable = chosen.filter { it.packageName in state.archivable }
    val enabled = chosen.filter { it.isEnabled }
    // «De fábrica» enseña también apps tuyas que has desactivado: esas no se podrían recuperar después de quitarlas.
    val removable = if (container.apps.canRemoveFactory) chosen.filter { it.isSystem && it.packageName in FactoryExtras.catalog } else emptyList()
    val selection = if (access != Access.READY || chosen.isEmpty()) null else Selection(
        summary = pluralStringResource(R.plurals.apps_selected, chosen.size, chosen.size) + (if (section == AppsSection.UNUSED) " · " + bytes(chosen.sumOf { it.totalBytes ?: 0 }) else ""),
        action = stringResource(if (section == AppsSection.UNUSED) R.string.action_uninstall else if (enabled.isNotEmpty()) R.string.action_disable else R.string.action_enable),
        onAction = { if (section == AppsSection.UNUSED) confirm = AppAction.UNINSTALL to chosen else if (enabled.isNotEmpty()) confirm = AppAction.DISABLE to enabled else vm.run(chosen, AppAction.ENABLE) }, onClear = { vm.select(emptySet()) },
        all = { vm.select(list.map { it.packageName }.toSet()) }.takeIf { chosen.size < list.size }, busy = state.busy, danger = section == AppsSection.UNUSED,
        second = when {
            section == AppsSection.FACTORY && removable.isNotEmpty() -> stringResource(R.string.action_remove_n, removable.size) to { confirm = AppAction.UNINSTALL to removable }
            section == AppsSection.UNUSED && archivable.isNotEmpty() -> stringResource(R.string.action_archive_n, archivable.size) to { confirm = AppAction.ARCHIVE to archivable }
            else -> null
        },
    )
    val result = resultText(state)

    GlassList(selection = selection, result = result) {
        item("title") { ScreenTitle(stringResource(R.string.tab_apps)) }
        if (access != Access.READY) { item("access") { AccessCard(container, access) }; return@GlassList }
        item("segments") { Segments(AppsSection.entries.map { stringResource(it.title) }, section.ordinal, { section = AppsSection.entries[it]; vm.changeSection() }) }
        if (state.loading) { item("loading") { Loading(stringResource(R.string.apps_loading), rows = 6) }; return@GlassList }
        if (state.failed) { item("failed") { Failed(stringResource(R.string.apps_unreadable), vm::refresh) }; return@GlassList }
        when (section) {
            AppsSection.ALL -> all(state, vm, container, result) { open = it }
            AppsSection.UNUSED -> unused(state, vm, container, result) { open = it }
            AppsSection.FACTORY -> factory(state, vm, container, result) { open = it }
            AppsSection.GONE -> gone(state, vm, container, result)
        }
    }

    AppSheetHost(container, open, { open = null }, vm::onDone)
    confirm?.let { (action, targets) ->
        val count = targets.size
        val system = targets.all { it.isSystem }
        Confirm(
            stringResource(action.verb(system)) + " · " + pluralStringResource(R.plurals.apps_count, count, count), stringResource(action.warning(system)), stringResource(action.verb(system)),
            onConfirm = { vm.run(targets, action) }, onDismiss = { confirm = null }, danger = action == AppAction.UNINSTALL && !system,
        )
    }
}

private fun LazyListScope.all(state: AppsState, vm: AppsViewModel, container: AppContainer, result: String?, open: (AppInfo) -> Unit) {
    val key = state.query.trim().searchKey()
    val shown = state.all.filter { key.isEmpty() || key in it.label.searchKey() || key in it.packageName }.sortedWith(state.sort.order)
    item("search") { SearchField(state.query, vm::search, stringResource(R.string.apps_search)) }
    item("order") {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                pluralStringResource(R.plurals.apps_count, shown.size, shown.size) + " · " + bytes(shown.sumOf { it.totalBytes ?: 0 }),
                Modifier.weight(1f).padding(start = 4.dp), style = MaterialTheme.typography.titleSmall,
            )
            SortMenu(AppSort.entries.map { stringResource(it.title) }, state.sort.ordinal, { vm.sort(AppSort.entries[it]) })
        }
        ResultLine(result, Modifier.padding(horizontal = 4.dp))
    }
    if (shown.isEmpty()) item("nothing") { Hint(stringResource(R.string.search_nothing), Modifier.padding(8.dp)) }
    items(shown, key = { "all:" + it.packageName }, contentType = { "app" }) { app ->
        AppRow(app, container.apps, text = if (app.isEnabled) lastUse(app) else stringResource(R.string.disabled), value = (if (state.sort == AppSort.CACHE) app.cacheBytes else app.totalBytes)?.let { bytes(it) }, onClick = { open(app) })
    }
}

private fun LazyListScope.unused(state: AppsState, vm: AppsViewModel, container: AppContainer, result: String?, open: (AppInfo) -> Unit) {
    item("hero-unused") {
        Panel {
            if (state.unused.isEmpty()) Hint(stringResource(R.string.apps_unused_empty))
            else {
                RollingBytes(state.unused.sumOf { it.totalBytes ?: 0 }, MaterialTheme.typography.displaySmall)
                Hint(pluralStringResource(R.plurals.apps_unused_summary, state.unused.size, state.unused.size, state.listedDays))
            }
            if (state.shortHistory) Hint(stringResource(R.string.apps_short_history))
            Spacer(Modifier.height(12.dp))
            Segments(DAYS.map { stringResource(R.string.days_short, "$it") }, DAYS.indexOf(state.days).coerceAtLeast(0), { vm.setDays(DAYS[it]) })
            ResultLine(result)
        }
    }
    if (state.unused.isNotEmpty()) item("unused-hint") { Hint(stringResource(R.string.apps_pick_hint), Modifier.padding(horizontal = 4.dp)) }
    items(state.unused, key = { "unused:" + it.packageName }, contentType = { "app" }) { app ->
        ListRow(
            app.label, lastUse(app), leading = { AppIcon(app.packageName, container.apps) }, value = app.totalBytes?.let { bytes(it) },
            checked = app.packageName in state.selected, onCheck = { vm.toggle(app.packageName) }, onClick = { open(app) },
        )
    }
}

private fun LazyListScope.factory(state: AppsState, vm: AppsViewModel, container: AppContainer, result: String?, open: (AppInfo) -> Unit) {
    item("hero-factory") { Panel { Hint(stringResource(if (state.factory.isEmpty()) R.string.apps_factory_empty else if (container.apps.canRemoveFactory) R.string.apps_factory_text_remove else R.string.apps_factory_text)); ResultLine(result) } }
    items(state.factory, key = { "factory:" + it.packageName }, contentType = { "app" }) { app ->
        ListRow(
            app.label, listOfNotNull(FactoryExtras.catalog[app.packageName]?.let { stringResource(it.text) }, if (app.isEnabled) lastUse(app).takeIf { app.launchable } else stringResource(R.string.disabled)).joinToString("\n"), leading = { AppIcon(app.packageName, container.apps) },
            checked = app.packageName in state.selected, onCheck = { vm.toggle(app.packageName) }, onClick = { open(app) },
        )
    }
}

private fun LazyListScope.gone(state: AppsState, vm: AppsViewModel, container: AppContainer, result: String?) {
    item("hero-gone") { Panel { Hint(stringResource(if (state.gone.isEmpty()) R.string.apps_gone_empty else R.string.apps_gone_text)); ResultLine(result) } }
    items(state.gone, key = { "gone:" + it.packageName }, contentType = { "app" }) { app ->
        ListRow(
            app.label, stringResource(if (app.kind == GoneKind.ARCHIVED) R.string.gone_archived else R.string.gone_removed), leading = { AppIcon(app.packageName, container.apps) },
            value = stringResource(R.string.action_bring_back), onClick = { vm.bringBack(app) },
        )
    }
}

@Composable
private fun resultText(state: AppsState): String? {
    state.batch?.let { (action, done, asked) ->
        return stringResource(when (action) { AppAction.ARCHIVE -> R.string.batch_archived; AppAction.DISABLE -> R.string.batch_disabled; AppAction.ENABLE -> R.string.batch_enabled; else -> R.string.batch_removed }, done, asked)
    }
    state.back?.let { (app, stage) ->
        return stringResource(stage.text, app.label)
    }
    return outcomeText(state.last)
}

private val ExtraKind.text get() = when (this) {
    ExtraKind.ADS -> R.string.extra_ads
    ExtraKind.TELEMETRY -> R.string.extra_telemetry
    ExtraKind.STORE -> R.string.extra_store
    ExtraKind.CONTENT -> R.string.extra_content
    ExtraKind.PARTNER -> R.string.extra_partner
    ExtraKind.GOOGLE -> R.string.extra_google
    ExtraKind.TOOL -> R.string.extra_tool
}
