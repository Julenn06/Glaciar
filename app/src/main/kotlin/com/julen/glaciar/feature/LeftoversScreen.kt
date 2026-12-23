package com.julen.glaciar.feature

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.FolderOff
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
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
import com.julen.glaciar.core.system.CleanResult
import com.julen.glaciar.domain.Residue
import com.julen.glaciar.ui.component.Confirm
import com.julen.glaciar.ui.component.GlassButton
import com.julen.glaciar.ui.component.Hint
import com.julen.glaciar.ui.component.ListRow
import com.julen.glaciar.ui.component.LocalScreenPadding
import com.julen.glaciar.ui.component.ResultLine
import com.julen.glaciar.ui.component.RollingBytes
import com.julen.glaciar.ui.component.SectionTitle
import com.julen.glaciar.ui.component.SoftButton
import com.julen.glaciar.ui.component.bytes
import com.julen.glaciar.ui.glass.Panel
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class LeftoversState(
    val residues: List<Residue>? = null,
    val failed: Boolean = false,
    val selected: Set<Residue> = emptySet(),
    val busy: Boolean = false,
    val result: CleanResult? = null,
    /** Null = todavía buscando. */
    val empty: List<String>? = null,
    val emptyDeleted: Int? = null,
)

class LeftoversViewModel(private val container: AppContainer) : ViewModel() {
    val state = MutableStateFlow(LeftoversState())

    fun loadResidues() = viewModelScope.launch(container.onError) {
        val found = container.storage.leftovers()
        state.update { it.copy(residues = found, failed = found == null, selected = it.selected intersect found.orEmpty().toSet()) }
    }

    private var search: Job? = null

    /** Solo cuenta la última búsqueda: una anterior más lenta traería carpetas ya borradas. */
    fun loadEmpty() {
        search?.cancel()
        search = viewModelScope.launch(container.onError) { val found = container.files.emptyFolders(); state.update { it.copy(empty = found) } }
    }

    fun toggle(residue: Residue) = state.update { it.copy(selected = if (residue in it.selected) it.selected - residue else it.selected + residue) }

    fun delete() {
        val targets = state.value.selected.toList()
        if (state.value.busy || targets.isEmpty()) return
        state.update { it.copy(busy = true, result = null) }
        container.scope.launch {
            try {
                val result = container.storage.deleteLeftovers(targets)
                state.update { it.copy(result = result, selected = emptySet()) }
                loadResidues()
            } finally {
                state.update { it.copy(busy = false) }
            }
        }
    }

    fun deleteEmpty() {
        val folders = state.value.empty.orEmpty()
        if (folders.isEmpty()) return
        // Se vacía antes de empezar para que un doble toque no las cuente dos veces.
        state.update { it.copy(empty = null, emptyDeleted = null) }
        container.scope.launch {
            val done = container.files.deleteEmpty(folders)
            state.update { it.copy(emptyDeleted = done) }
            loadEmpty()
        }
    }
}

@Composable
fun LeftoversScreen(container: AppContainer, onBack: () -> Unit) {
    val vm = viewModel { LeftoversViewModel(container) }
    val state by vm.state.collectAsStateWithLifecycle()
    val access = rememberAccess(container)
    val files = rememberFilesAccess(container)
    var confirm by remember { mutableStateOf(false) }
    WhenVisible(access) { vm.loadResidues() }
    LaunchedEffect(files.value) { if (files.value) vm.loadEmpty() }

    LazyColumn(contentPadding = LocalScreenPadding.current, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item("title") { BackTitle(stringResource(R.string.tool_leftovers), onBack) }
        if (access != Access.READY) item("access") { AccessCard(container, access) } else {
            val residues = state.residues.orEmpty()
            item("hero") {
                Panel {
                    Hint(stringResource(if (state.selected.isEmpty()) R.string.leftovers_total else R.string.files_selected))
                    if (state.residues == null) Text(stringResource(if (state.failed) R.string.no_data else R.string.measuring), style = MaterialTheme.typography.titleLarge)
                    else RollingBytes(state.selected.ifEmpty { residues }.sumOf { it.bytes }, MaterialTheme.typography.displaySmall)
                    Spacer(Modifier.height(6.dp))
                    Hint(stringResource(if (state.failed) R.string.leftovers_failed else if (state.residues != null && residues.isEmpty()) R.string.leftovers_empty else R.string.leftovers_text))
                    ResultLine(state.result?.let { pluralStringResource(R.plurals.leftovers_result, it.count, it.count, bytes(it.freedBytes)) })
                    if (state.result?.ok == false) Hint(stringResource(R.string.leftovers_partial))
                    if (residues.isNotEmpty()) {
                        Spacer(Modifier.height(16.dp))
                        GlassButton(stringResource(R.string.delete), { confirm = true }, Modifier.fillMaxWidth(), enabled = state.selected.isNotEmpty(), busy = state.busy)
                    }
                }
            }
            items(residues, key = { "${it.area}/${it.packageName}" }, contentType = { "residue" }) { residue ->
                val kind = when (residue.area) { "data" -> R.string.leftovers_data; "obb" -> R.string.leftovers_obb; else -> R.string.leftovers_media }
                ListRow(
                    residue.packageName, stringResource(kind), leading = { Icon(Icons.Rounded.FolderOff, null, tint = MaterialTheme.colorScheme.primary) },
                    value = bytes(residue.bytes), checked = residue in state.selected, onClick = { vm.toggle(residue) },
                )
            }
        }
        item("emptyTitle") { SectionTitle(stringResource(R.string.empty_folders)) }
        if (!files.value) item("files") { FilesAccessCard(container, files) } else item("empty") {
            Panel {
                val empty = state.empty
                Text(if (empty == null) stringResource(R.string.measuring) else pluralStringResource(R.plurals.empty_folders_count, empty.size, empty.size), style = MaterialTheme.typography.titleMedium)
                Hint(stringResource(R.string.empty_folders_text))
                if (!empty.isNullOrEmpty()) Hint(empty.take(4).joinToString("\n") { it.removePrefix("${container.files.rootPath}/") }, Modifier.padding(top = 8.dp))
                ResultLine(state.emptyDeleted?.let { pluralStringResource(R.plurals.empty_folders_result, it, it) })
                if (!empty.isNullOrEmpty()) { Spacer(Modifier.height(14.dp)); SoftButton(stringResource(R.string.empty_folders_action), vm::deleteEmpty) }
            }
        }
    }
    if (confirm) Confirm(
        pluralStringResource(R.plurals.leftovers_confirm_title, state.selected.size, state.selected.size),
        stringResource(if (state.selected.any { it.mayHoldMemories }) R.string.leftovers_confirm_media else R.string.leftovers_confirm, bytes(state.selected.sumOf { it.bytes })),
        stringResource(R.string.delete), onConfirm = vm::delete, onDismiss = { confirm = false }, danger = true,
    )
}
