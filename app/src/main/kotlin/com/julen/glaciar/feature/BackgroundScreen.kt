package com.julen.glaciar.feature

import android.content.Intent
import android.provider.Settings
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
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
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
import com.julen.glaciar.domain.AppInfo
import com.julen.glaciar.domain.ProtectedPackages
import com.julen.glaciar.ui.component.AppRow
import com.julen.glaciar.ui.component.Failed
import com.julen.glaciar.ui.component.GlassList
import com.julen.glaciar.ui.component.Hint
import com.julen.glaciar.ui.component.Loading
import com.julen.glaciar.ui.component.ResultLine
import com.julen.glaciar.ui.component.Segments
import com.julen.glaciar.ui.component.Selection
import com.julen.glaciar.ui.component.SoftButton
import com.julen.glaciar.ui.component.flip
import com.julen.glaciar.ui.glass.Panel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class BackgroundState(
    val loading: Boolean = true,
    /** Null = no se ha podido leer. */
    val exempt: List<AppInfo>? = null,
    /** Null = este móvil no tiene autoarranque gestionable. */
    val autostart: List<AppInfo>? = null,
    val restricted: List<AppInfo> = emptyList(),
    val selected: Set<String> = emptySet(),
    val busy: Boolean = false,
    val batch: Pair<Int, Int>? = null,
    val last: AppOutcome? = null,
)

class BackgroundViewModel(private val container: AppContainer) : ViewModel() {
    val state = MutableStateFlow(BackgroundState())

    fun refresh() { viewModelScope.launch(container.onError) { try { reload() } finally { state.update { it.copy(loading = false) } } } }

    private suspend fun reload() {
        val access = container.background.load()
        if (access == null) { state.update { it.copy(exempt = null) }; return }
        val roles = container.apps.activeRoles().packages
        val apps = container.apps.load().filter { it.isEnabled && it.packageName !in roles && !ProtectedPackages.isProtected(it.packageName) }
        // Primero lo que menos se usa: es lo que con más seguridad sobra.
        fun pick(names: Set<String>) = apps.filter { it.packageName in names }.sortedBy { it.lastUsed ?: 0 }
        state.update { s ->
            s.copy(
                exempt = pick(access.exempt), autostart = access.autostart?.let { names -> pick(names).filter { !it.isSystem || it.launchable } },
                restricted = apps.filter { it.backgroundRestricted && !it.isSystem }.sortedBy { it.label.lowercase() },
                selected = s.selected intersect apps.map { it.packageName }.toSet(),
            )
        }
    }

    fun toggle(pkg: String) = state.update { it.copy(selected = it.selected.flip(pkg), batch = null) }
    fun select(packages: Set<String>) = state.update { it.copy(selected = packages, batch = null) }
    fun changeSection() = state.update { it.copy(selected = emptySet(), batch = null, last = null) }
    fun onDone(outcome: AppOutcome) { state.update { it.copy(last = outcome, batch = null) }; refresh() }

    /** Quita el permiso a las marcadas, una a una: si una falla, el resto sigue. */
    fun removeSelected(autostart: Boolean) {
        val s = state.value
        val targets = (if (autostart) s.autostart else s.exempt).orEmpty().filter { it.packageName in s.selected }
        if (s.busy || targets.isEmpty()) return
        state.update { it.copy(busy = true, batch = null, last = null) }
        container.scope.launch {
            try {
                val done = targets.count {
                    (if (autostart) container.background.setAutostart(it.packageName, it.label, false) else container.background.setExempt(it.packageName, it.label, false)).ok
                }
                reload()
                state.update { it.copy(batch = done to targets.size, selected = emptySet()) }
            } finally {
                state.update { it.copy(busy = false) }
            }
        }
    }
}

@Composable
fun BackgroundScreen(container: AppContainer, onBack: () -> Unit) {
    val vm = viewModel { BackgroundViewModel(container) }
    val state by vm.state.collectAsStateWithLifecycle()
    val access = rememberAccess(container)
    val context = LocalContext.current
    var section by rememberSaveable { mutableIntStateOf(0) }
    var open by remember { mutableStateOf<AppInfo?>(null) }
    WhenVisible(access) { vm.refresh() }

    val autostart = state.autostart
    // El orden de las secciones no cambia aunque falte el autoarranque.
    val sections = listOfNotNull(BackgroundSection.DOZE, BackgroundSection.AUTOSTART.takeIf { autostart != null }, BackgroundSection.RESTRICTED)
    val current = sections.getOrElse(section) { BackgroundSection.DOZE }
    val list = when (current) { BackgroundSection.DOZE -> state.exempt.orEmpty(); BackgroundSection.AUTOSTART -> autostart.orEmpty(); BackgroundSection.RESTRICTED -> state.restricted }
    val chosen = list.count { it.packageName in state.selected }
    val result = state.batch?.let { (done, all) -> stringResource(R.string.background_result, done, all) } ?: outcomeText(state.last)
    val selection = if (access != Access.READY || current == BackgroundSection.RESTRICTED || chosen == 0) null else Selection(
        summary = pluralStringResource(R.plurals.apps_selected, chosen, chosen), action = stringResource(R.string.background_remove_action),
        onAction = { vm.removeSelected(current == BackgroundSection.AUTOSTART) }, onClear = { vm.select(emptySet()) },
        all = { vm.select(list.map { it.packageName }.toSet()) }.takeIf { chosen < list.size }, busy = state.busy,
    )

    GlassList(selection = selection, result = result) {
        item("title") { BackTitle(stringResource(R.string.tool_background), onBack) }
        when {
            access != Access.READY -> { item("access") { AccessCard(container, access) }; return@GlassList }
            state.loading -> { item("loading") { Loading(stringResource(R.string.apps_loading)) }; return@GlassList }
            state.exempt == null -> { item("failed") { Failed(stringResource(R.string.background_unreadable), vm::refresh) }; return@GlassList }
        }
        item("segments") { Segments(sections.map { stringResource(it.title) }, sections.indexOf(current), { section = it; vm.changeSection() }) }
        item("hero") {
            Panel {
                Text(pluralStringResource(R.plurals.apps_count, list.size, list.size), style = MaterialTheme.typography.titleLarge)
                Spacer(Modifier.height(6.dp))
                Hint(stringResource(if (list.isEmpty()) current.none else current.text))
                ResultLine(result)
            }
        }
        items(list, key = { "$current:${it.packageName}" }, contentType = { "app" }) { app ->
            if (current == BackgroundSection.RESTRICTED) AppRow(app, container.apps, onClick = { open = app })
            else AppRow(app, container.apps, checked = app.packageName in state.selected, onClick = { vm.toggle(app.packageName) })
        }
        if (current == BackgroundSection.RESTRICTED && list.isNotEmpty()) item("note") { Hint(stringResource(R.string.restrict_note), Modifier.padding(horizontal = 4.dp)) }
        if (current == BackgroundSection.DOZE) item("system") {
            SoftButton(stringResource(R.string.background_system), { context.open(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) })
        }
    }
    AppSheetHost(container, open, { open = null }, vm::onDone)
}

private enum class BackgroundSection(val title: Int, val text: Int, val none: Int) {
    DOZE(R.string.background_doze, R.string.background_doze_text, R.string.background_doze_none),
    AUTOSTART(R.string.background_autostart, R.string.background_autostart_text, R.string.background_autostart_none),
    RESTRICTED(R.string.background_restricted, R.string.background_restricted_text, R.string.background_restricted_none),
}
