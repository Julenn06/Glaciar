package com.julen.glaciar.feature

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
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
import com.julen.glaciar.ui.component.Failed
import com.julen.glaciar.ui.component.GlassList
import com.julen.glaciar.ui.component.Hint
import com.julen.glaciar.ui.component.ListRow
import com.julen.glaciar.ui.component.Loading
import com.julen.glaciar.ui.component.ResultLine
import com.julen.glaciar.ui.component.RollingBytes
import com.julen.glaciar.ui.component.SectionTitle
import com.julen.glaciar.ui.component.Selection
import com.julen.glaciar.ui.component.SoftButton
import com.julen.glaciar.ui.component.bytes
import com.julen.glaciar.ui.component.flip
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
    val emptyFailed: Boolean = false,
    val emptyDeleted: Int? = null,
)

class LeftoversViewModel(private val container: AppContainer) : ViewModel() {
    val state = MutableStateFlow(LeftoversState())

    fun loadResidues() { read({ state.update { it.copy(failed = true) } }) {
        val found = container.storage.leftovers()
        state.update { it.copy(residues = found, failed = found == null, selected = it.selected intersect found.orEmpty().toSet()) }
    } }

    private var search: Job? = null

    /** Solo cuenta la última búsqueda: una anterior más lenta traería carpetas ya borradas. */
    fun loadEmpty() {
        search?.cancel()
        search = read({ state.update { it.copy(emptyFailed = true) } }) { val found = container.files.emptyFolders(); state.update { it.copy(empty = found, emptyFailed = false) } }
    }

    fun toggle(residue: Residue) = state.update { it.copy(selected = it.selected.flip(residue))
    }
    fun select(residues: Set<Residue>) = state.update { it.copy(selected = residues) }

    fun delete() {
        val targets = state.value.selected.toList()
        if (state.value.busy || targets.isEmpty()) return
        state.update { it.copy(busy = true, result = null) }
        container.scope.launch {
            try {
                val result = container.storage.deleteLeftovers(targets)
                container.monitor.spaceChanged()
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
            try {
                val done = container.files.deleteEmpty(folders)
                state.update { it.copy(emptyDeleted = done) }
            } finally {
                loadEmpty()
            }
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
    var confirmEmpty by remember { mutableStateOf(false) }
    WhenVisible(access) { vm.loadResidues() }
    LaunchedEffect(files.value) { if (files.value) vm.loadEmpty() }

    val chosen = state.selected
    val all = state.residues.orEmpty()
    val result = state.result?.let { r -> pluralStringResource(R.plurals.leftovers_result, r.count, r.count, bytes(r.freedBytes ?: 0)) + if (r.ok) "" else "\n" + stringResource(R.string.leftovers_partial) }
    val selection = if (access != Access.READY || chosen.isEmpty()) null else Selection(
        summary = pluralStringResource(R.plurals.leftovers_selected, chosen.size, chosen.size, bytes(chosen.sumOf { it.bytes })), action = stringResource(R.string.delete),
        onAction = { confirm = true }, onClear = { vm.select(emptySet()) }, all = { vm.select(all.toSet()) }.takeIf { chosen.size < all.size }, busy = state.busy, danger = true,
    )
    GlassList(selection = selection, result = result) {
        item("title") { BackTitle(stringResource(R.string.tool_leftovers), onBack) }
        val residues = state.residues.orEmpty()
        if (access != Access.READY) item("access") { AccessCard(container, access) }
        else if (state.failed) item("failed") { Failed(stringResource(R.string.leftovers_failed), vm::loadResidues) }
        else if (state.residues == null) item("loading") { Loading(stringResource(R.string.leftovers_loading)) }
        else {
            item("hero") {
                Panel {
                    if (residues.isNotEmpty()) {
                        Hint(stringResource(R.string.leftovers_total))
                        RollingBytes(residues.sumOf { it.bytes }, MaterialTheme.typography.displaySmall)
                        Spacer(Modifier.height(6.dp))
                    }
                    Hint(stringResource(if (residues.isEmpty()) R.string.leftovers_empty else R.string.leftovers_text))
                    ResultLine(result)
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
        if (!files.value) item("files") { FilesAccessCard(container, files) }
        else if (state.emptyFailed) item("empty-failed") { Failed(stringResource(R.string.storage_failed), vm::loadEmpty) }
        else item("empty") {
            Panel {
                val empty = state.empty
                Text(if (empty == null) stringResource(R.string.measuring) else pluralStringResource(R.plurals.empty_folders_count, empty.size, empty.size), style = MaterialTheme.typography.titleMedium)
                Hint(stringResource(R.string.empty_folders_text))
                if (!empty.isNullOrEmpty()) Hint(folderNames(empty, container, 4), Modifier.padding(top = 8.dp))
                ResultLine(state.emptyDeleted?.let { pluralStringResource(R.plurals.empty_folders_result, it, it) })
                if (!empty.isNullOrEmpty()) { Spacer(Modifier.height(14.dp)); SoftButton(stringResource(R.string.empty_folders_action), { confirmEmpty = true }) }
            }
        }
    }
    if (confirm) Confirm(
        pluralStringResource(R.plurals.leftovers_confirm_title, state.selected.size, state.selected.size),
        stringResource(if (state.selected.any { it.mayHoldMemories }) R.string.leftovers_confirm_media else R.string.leftovers_confirm, bytes(state.selected.sumOf { it.bytes })),
        stringResource(R.string.delete), onConfirm = vm::delete, onDismiss = { confirm = false }, danger = true,
    )
    val empty = state.empty.orEmpty()
    if (confirmEmpty && empty.isNotEmpty()) Confirm(
        pluralStringResource(R.plurals.empty_folders_count, empty.size, empty.size), stringResource(R.string.empty_folders_text) + "\n\n" + folderNames(empty, container, 8), stringResource(R.string.delete),
        onConfirm = vm::deleteEmpty, onDismiss = { confirmEmpty = false },
    )
}

@Composable
private fun folderNames(folders: List<String>, container: AppContainer, limit: Int): String {
    val rest = folders.size - limit
    return (folders.take(limit).map { it.removePrefix("${container.files.rootPath}/") } + if (rest > 0) listOf(pluralStringResource(R.plurals.and_more, rest, rest)) else emptyList()).joinToString("\n")
}
