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
import com.julen.glaciar.R
import com.julen.glaciar.core.system.NoticeApp
import com.julen.glaciar.domain.NoticeRules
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
import com.julen.glaciar.ui.component.flip
import com.julen.glaciar.ui.glass.Panel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class MuteBatch(val mute: Boolean, val done: Int, val total: Int)

data class NoticesState(
    val days: Int = NoticeRules.DAYS,
    /** Las que han avisado, de más a menos. Null = aún sin leer. */
    val loud: List<NoticeApp>? = null,
    /** De todas, también de las recién silenciadas: lo que ya han avisado no se deshace. */
    val total: Int = 0,
    /** Las que no tienen permiso para avisar. */
    val muted: List<NoticeApp> = emptyList(),
    val failed: Boolean = false,
    val selected: Set<String> = emptySet(),
    val busy: Boolean = false,
    val batch: MuteBatch? = null,
)

class NoticesViewModel(private val container: AppContainer) : ViewModel() {
    val state = MutableStateFlow(NoticesState())

    fun refresh() { read({ state.update { it.copy(failed = it.loud == null) } }) { reload() } }

    private suspend fun reload() {
        val notices = container.notices.load()
        if (notices == null) { state.update { it.copy(failed = true) }; return }
        val byName = compareBy<NoticeApp> { it.app.label.lowercase() }
        state.update { s ->
            s.copy(
                days = notices.days, failed = false, selected = s.selected intersect notices.apps.mapTo(HashSet()) { it.app.packageName },
                total = notices.apps.sumOf { it.count },
                loud = notices.apps.filter { it.allowed && it.count > 0 }.sortedWith(compareByDescending<NoticeApp> { it.count }.then(byName)),
                muted = notices.apps.filter { !it.allowed && (!it.app.isSystem || it.app.launchable || it.byGlaciar) }.sortedWith(byName),
            )
        }
    }

    fun toggle(pkg: String) = state.update { it.copy(selected = it.selected.flip(pkg), batch = null) }
    fun select(packages: Set<String>) = state.update { it.copy(selected = packages, batch = null) }

    fun change(mute: Boolean) {
        val s = state.value
        val targets = (if (mute) s.loud.orEmpty().filter { !it.fixed } else s.muted).map { it.app }.filter { it.packageName in s.selected }
        if (s.busy || targets.isEmpty()) return
        state.update { it.copy(busy = true, batch = null) }
        container.scope.launch {
            try {
                val done = targets.count { container.notices.setAllowed(it, !mute).ok }
                reload()
                state.update { it.copy(batch = MuteBatch(mute, done, targets.size), selected = emptySet()) }
            } finally {
                state.update { it.copy(busy = false) }
            }
        }
    }
}

@Composable
fun NoticesScreen(container: AppContainer, onBack: () -> Unit) {
    val vm = viewModel { NoticesViewModel(container) }
    val state by vm.state.collectAsStateWithLifecycle()
    val access = rememberAccess(container)
    val context = LocalContext.current
    var section by rememberSaveable { mutableIntStateOf(0) }
    var query by rememberSaveable { mutableStateOf("") }
    val key = query.trim().searchKey()
    WhenVisible(access) { vm.refresh() }

    val muting = section == 0
    val list = if (muting) state.loud.orEmpty() else state.muted
    val free = list.filter { !muting || !it.fixed }.map { it.app.packageName }
    val chosen = free.count { it in state.selected }
    val result = state.batch?.let { stringResource(if (it.mute) R.string.notices_mute_result else R.string.notices_allow_result, it.done, it.total) }
    val selection = if (access != Access.READY || state.failed || chosen == 0) null else Selection(
        summary = pluralStringResource(R.plurals.apps_selected, chosen, chosen), action = stringResource(if (muting) R.string.notices_mute_action else R.string.notices_allow_action),
        onAction = { vm.change(muting) }, onClear = { vm.select(emptySet()) }, busy = state.busy,
    )

    GlassList(selection = selection, result = result) {
        item("title") { BackTitle(stringResource(R.string.tool_notices), onBack) }
        when {
            access != Access.READY -> { item("access") { AccessCard(container, access) }; return@GlassList }
            state.failed -> { item("failed") { Failed(stringResource(R.string.notices_unreadable), vm::refresh) }; return@GlassList }
            state.loud == null -> { item("loading") { Loading(stringResource(R.string.notices_loading)) }; return@GlassList }
        }
        item("segments") { Segments(listOf(stringResource(R.string.notices_loud), stringResource(R.string.notices_muted)), section, { section = it; vm.select(emptySet()) }) }
        item("hero") {
            Panel {
                Text(if (muting) pluralStringResource(R.plurals.notices_total, state.total, state.total) else pluralStringResource(R.plurals.apps_count, list.size, list.size), style = MaterialTheme.typography.titleLarge)
                if (muting) Hint(pluralStringResource(R.plurals.notices_period, state.days, state.days))
                Spacer(Modifier.height(6.dp))
                Hint(stringResource(if (muting) R.string.notices_loud_text else R.string.notices_muted_text))
                ResultLine(result)
            }
        }
        // Con pocas apps el buscador solo estorba.
        if (list.size > SEARCH_FROM) item("search") { SearchField(query, { query = it }, stringResource(R.string.apps_search)) }
        val shown = if (list.size > SEARCH_FROM) list.filter { key in it.app.label.searchKey() || key in it.app.packageName } else list
        if (shown.isEmpty() && list.isNotEmpty()) item("nothing") { Hint(stringResource(R.string.search_nothing), Modifier.padding(8.dp)) }
        items(shown, key = { "$muting:${it.app.packageName}" }, contentType = { "app" }) { row ->
            val pkg = row.app.packageName
            val fixed = muting && row.fixed
            // Con un solo día de registro, la media diaria repetiría el total.
            val daily = if (muting && state.days > 1) NoticeRules.perDay(row.count, state.days)?.let { pluralStringResource(R.plurals.notices_daily, it, it) } ?: stringResource(R.string.notices_rare) else null
            AppRow(
                row.app, container.apps, text = listOfNotNull(daily, stringResource(R.string.notices_fixed).takeIf { fixed }, row.sharedWith.takeIf { it.isNotEmpty() && !fixed }?.let { stringResource(R.string.shared_uid, it.joinToString(", ")) }).joinToString("\n").ifEmpty { null }, value = "${row.count}".takeIf { muting },
                checked = if (fixed) null else pkg in state.selected,
                onClick = { if (fixed) context.open(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, pkg)) else vm.toggle(pkg) },
            )
        }
    }
}
