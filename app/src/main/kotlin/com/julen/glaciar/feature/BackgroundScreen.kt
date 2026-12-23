package com.julen.glaciar.feature

import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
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
import com.julen.glaciar.ui.component.AppIcon
import com.julen.glaciar.ui.component.GlassButton
import com.julen.glaciar.ui.component.Hint
import com.julen.glaciar.ui.component.ListRow
import com.julen.glaciar.ui.component.LocalScreenPadding
import com.julen.glaciar.ui.component.ResultLine
import com.julen.glaciar.ui.component.Segments
import com.julen.glaciar.ui.component.SoftButton
import com.julen.glaciar.ui.component.ago
import com.julen.glaciar.ui.glass.Panel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class BackgroundState(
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

    fun refresh() = viewModelScope.launch(container.onError) { reload() }

    private suspend fun reload() {
        val access = container.background.load()
        val roles = container.apps.activeRoles().packages
        val apps = container.apps.load().filter { it.isEnabled && it.packageName !in roles && !ProtectedPackages.isProtected(it.packageName) }
        // Primero lo que menos se usa: es lo que con más seguridad sobra.
        fun pick(names: Set<String>) = apps.filter { it.packageName in names }.sortedBy { it.lastUsed ?: 0 }
        state.update { s ->
            s.copy(
                exempt = pick(access?.exempt.orEmpty()), autostart = access?.autostart?.let(::pick),
                restricted = apps.filter { it.backgroundRestricted && !it.isSystem }.sortedBy { it.label.lowercase() },
                selected = s.selected intersect apps.map { it.packageName }.toSet(),
            )
        }
    }

    fun toggle(pkg: String) = state.update { it.copy(selected = if (pkg in it.selected) it.selected - pkg else it.selected + pkg, batch = null) }
    fun clearSelection() = state.update { it.copy(selected = emptySet(), batch = null, last = null) }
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
                state.update { it.copy(batch = done to targets.size, selected = emptySet()) }
                reload()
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
    var section by rememberSaveable { mutableIntStateOf(0) }
    var open by remember { mutableStateOf<AppInfo?>(null) }
    WhenVisible(access) { vm.refresh() }

    LazyColumn(contentPadding = LocalScreenPadding.current, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item("title") { BackTitle(stringResource(R.string.tool_background), onBack) }
        if (access != Access.READY) { item("access") { AccessCard(container, access) }; return@LazyColumn }
        val exempt = state.exempt ?: run { item("loading") { Hint(stringResource(R.string.apps_loading), Modifier.padding(8.dp)) }; return@LazyColumn }
        val autostart = state.autostart
        // El orden de las secciones no cambia aunque falte el autoarranque.
        val sections = listOfNotNull(BackgroundSection.DOZE, BackgroundSection.AUTOSTART.takeIf { autostart != null }, BackgroundSection.RESTRICTED)
        val current = sections.getOrElse(section) { BackgroundSection.DOZE }
        item("segments") { Segments(sections.map { stringResource(it.title) }, sections.indexOf(current), { section = it; vm.clearSelection() }) }
        val list = when (current) { BackgroundSection.DOZE -> exempt; BackgroundSection.AUTOSTART -> autostart.orEmpty(); BackgroundSection.RESTRICTED -> state.restricted }
        item("hero") {
            Panel {
                Text(pluralStringResource(R.plurals.apps_count, list.size, list.size), style = MaterialTheme.typography.titleLarge)
                Spacer(Modifier.height(6.dp))
                Hint(stringResource(current.text))
                val chosen = list.count { it.packageName in state.selected }
                if (current != BackgroundSection.RESTRICTED && (chosen > 0 || state.busy)) {
                    Spacer(Modifier.height(14.dp))
                    GlassButton(pluralStringResource(R.plurals.background_remove, chosen, chosen), { vm.removeSelected(current == BackgroundSection.AUTOSTART) }, Modifier.fillMaxWidth(), busy = state.busy)
                }
                ResultLine(state.batch?.let { (done, all) -> stringResource(R.string.background_result, done, all) } ?: outcomeText(state.last))
            }
        }
        items(list, key = { "$current:${it.packageName}" }, contentType = { "app" }) { app ->
            val used = app.lastUsed?.takeIf { it > 0 }?.let { stringResource(R.string.used_ago, ago(it)) } ?: stringResource(R.string.never_opened)
            val checked = if (current == BackgroundSection.RESTRICTED) null else app.packageName in state.selected
            ListRow(app.label, used, leading = { AppIcon(app.packageName, container.apps) }, checked = checked, onClick = { if (checked == null) open = app else vm.toggle(app.packageName) })
        }
        if (current == BackgroundSection.RESTRICTED && list.isNotEmpty()) item("note") { Hint(stringResource(R.string.restrict_note), Modifier.padding(horizontal = 4.dp)) }
        if (current == BackgroundSection.DOZE) item("system") {
            val context = LocalContext.current
            SoftButton(stringResource(R.string.background_system), { context.open(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) })
        }
    }
    AppSheetHost(container, open, { open = null }, vm::onDone)
}

private enum class BackgroundSection(val title: Int, val text: Int) {
    DOZE(R.string.background_doze, R.string.background_doze_text),
    AUTOSTART(R.string.background_autostart, R.string.background_autostart_text),
    RESTRICTED(R.string.background_restricted, R.string.background_restricted_text),
}
