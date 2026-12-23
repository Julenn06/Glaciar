package com.julen.glaciar.feature

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Android
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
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
import com.julen.glaciar.core.system.CleanResult
import com.julen.glaciar.core.system.DeviceStats
import com.julen.glaciar.core.system.FileScan
import com.julen.glaciar.domain.AppInfo
import com.julen.glaciar.domain.AppMemory
import com.julen.glaciar.domain.BackgroundPolicy
import com.julen.glaciar.domain.FileEntry
import com.julen.glaciar.domain.JunkFile
import com.julen.glaciar.domain.JunkKind
import com.julen.glaciar.domain.JunkRules
import com.julen.glaciar.ui.component.AppRow
import com.julen.glaciar.ui.component.Confirm
import com.julen.glaciar.ui.component.Failed
import com.julen.glaciar.ui.component.GlassButton
import com.julen.glaciar.ui.component.GlassList
import com.julen.glaciar.ui.component.Hint
import com.julen.glaciar.ui.component.LevelTube
import com.julen.glaciar.ui.component.ListRow
import com.julen.glaciar.ui.component.Loading
import com.julen.glaciar.ui.component.ResultLine
import com.julen.glaciar.ui.component.RollingBytes
import com.julen.glaciar.ui.component.ScreenTitle
import com.julen.glaciar.ui.component.SectionTitle
import com.julen.glaciar.ui.component.Segments
import com.julen.glaciar.ui.component.Selection
import com.julen.glaciar.ui.component.SoftButton
import com.julen.glaciar.ui.component.TextAction
import com.julen.glaciar.ui.component.ago
import com.julen.glaciar.ui.component.bytes
import com.julen.glaciar.ui.component.flip
import com.julen.glaciar.ui.glass.Panel
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class CleanState(
    val loading: Boolean = true,
    val cacheTotal: Long? = null,
    val cacheApps: List<AppInfo> = emptyList(),
    val trimming: Boolean = false,
    val cacheResult: CleanResult? = null,
    /** Null = no se ha podido medir la memoria o saber quién cumple una función. */
    val closable: List<Pair<AppInfo, AppMemory>>? = null,
    val keep: Set<String> = emptySet(),
    val closing: Boolean = false,
    val memoryResult: CleanResult? = null,
    val scanning: Int? = null,
    val scan: FileScan? = null,
    val selected: Set<String> = emptySet(),
    val deleting: Boolean = false,
    val fileResult: CleanResult? = null,
)

class CleanViewModel(private val container: AppContainer) : ViewModel() {
    val state = MutableStateFlow(CleanState())

    fun refresh() { viewModelScope.launch(container.onError) { reload() } }

    private suspend fun reload(freshSizes: Boolean = false) {
        try {
            val apps = container.apps.load(freshSizes)
            val total = container.cleaner.totalCache()
            val memory = container.cleaner.memoryByUid()
            val roles = container.apps.activeRoles()
            val closable = if (memory == null || !roles.complete) null else BackgroundPolicy.closable(apps, memory, System.currentTimeMillis(), roles)
            state.update { s -> s.copy(cacheTotal = total, closable = closable, cacheApps = apps.filter { (it.cacheBytes ?: 0) > MIN_ROW }.sortedByDescending { it.cacheBytes }) }
        } finally {
            state.update { it.copy(loading = false) }
        }
    }

    fun trim() {
        if (state.value.trimming) return
        state.update { it.copy(trimming = true, cacheResult = null) }
        container.scope.launch {
            try {
                val result = container.cleaner.trimCaches()
                container.monitor.spaceChanged()
                state.update { it.copy(cacheResult = result) }
            } finally {
                state.update { it.copy(trimming = false) }
            }
            reload(freshSizes = true)
        }
    }

    fun toggleKeep(pkg: String) = state.update { it.copy(keep = it.keep.flip(pkg)) }
    fun keepOnly(packages: Set<String>) = state.update { it.copy(keep = packages) }

    fun close() {
        val targets = state.value.run { closable.orEmpty().map { it.first }.filter { it.packageName !in keep } }
        if (state.value.closing || targets.isEmpty()) return
        state.update { it.copy(closing = true, memoryResult = null) }
        container.scope.launch {
            try {
                val result = container.cleaner.closeBackground(targets)
                state.update { it.copy(memoryResult = result) }
            } finally {
                state.update { it.copy(closing = false) }
            }
            reload()
        }
    }

    fun scan() {
        if (state.value.scanning != null) return
        state.update { it.copy(scanning = 0, scan = null, fileResult = null) }
        viewModelScope.launch(container.onError) {
            try {
                val scan = container.files.scan { n -> state.update { it.copy(scanning = n) } }
                state.update { it.copy(scan = scan, selected = scan.junk.filter(JunkFile::preselected).map { j -> j.file.path }.toSet()) }
            } finally {
                state.update { it.copy(scanning = null) }
            }
        }
    }

    fun toggleFile(path: String) = state.update { it.copy(selected = it.selected.flip(path)) }
    fun selectFiles(paths: Set<String>) = state.update { it.copy(selected = paths) }

    fun delete() {
        val scan = state.value.scan ?: return
        val targets = scan.junk.filter { it.file.path in state.value.selected }
        if (state.value.deleting || targets.isEmpty()) return
        state.update { it.copy(deleting = true) }
        container.scope.launch {
            try {
                val done = container.files.delete(targets)
                container.monitor.spaceChanged()
                // Lo borrado desaparece al momento; una copia cuyo original ya no está deja de proponerse.
                state.update { s ->
                    val left = s.scan?.junk.orEmpty().filter { it.file.path !in done.paths && it.keeper?.path !in done.paths }
                    s.copy(scan = s.scan?.copy(junk = left), fileResult = done.result, selected = emptySet())
                }
            } finally {
                state.update { it.copy(deleting = false) }
            }
        }
    }

    private companion object { const val MIN_ROW = 5L * 1024 * 1024 }
}

@Composable
fun CleanScreen(container: AppContainer) {
    val vm = viewModel { CleanViewModel(container) }
    val state by vm.state.collectAsStateWithLifecycle()
    val stats by container.monitor.stats.collectAsStateWithLifecycle()
    val access = rememberAccess(container)
    val context = LocalContext.current
    var section by rememberSaveable { mutableIntStateOf(0) }
    val filesAccess = rememberFilesAccess(container)
    var confirmDelete by remember { mutableStateOf(false) }
    WhenVisible(access) { vm.refresh() }

    val junk = state.scan?.junk.orEmpty()
    val picked = junk.filter { it.file.path in state.selected }
    val selection = if (section != FILES || !filesAccess.value || picked.isEmpty()) null else Selection(
        summary = pluralStringResource(R.plurals.files_selected_n, picked.size, picked.size, bytes(picked.sumOf { it.file.size })), action = stringResource(R.string.delete),
        onAction = { confirmDelete = true }, onClear = { vm.selectFiles(emptySet()) }, busy = state.deleting, danger = true,
    )
    val result = when (section) { 0 -> state.cacheResult?.let { cacheText(it) }; FILES -> state.fileResult?.let { filesText(it) }; else -> state.memoryResult?.let { memoryText(it) } }

    GlassList(selection = selection, result = result) {
        item("title") { ScreenTitle(stringResource(R.string.tab_clean)) }
        item("segments") {
            Segments(listOf(stringResource(R.string.clean_caches), stringResource(R.string.clean_memory), stringResource(R.string.clean_files)), section, { section = it })
        }
        when {
            section == FILES -> files(state, container, filesAccess, vm, open = context::openFile)
            access != Access.READY -> item("access") { AccessCard(container, access) }
            section == 0 -> caches(state, vm, container, context::openAppInfo)
            else -> memory(state, vm, container, stats)
        }
    }
    if (confirmDelete) {
        Confirm(
            pluralStringResource(R.plurals.files_confirm_title, picked.size, picked.size),
            stringResource(R.string.files_confirm_text, bytes(picked.sumOf { it.file.size })) + "\n\n" + biggest(picked.map { it.file }),
            stringResource(R.string.delete), onConfirm = vm::delete, onDismiss = { confirmDelete = false }, danger = true,
        )
    }
}

private const val FILES = 2

/** Los más grandes de lo que se va a borrar, por su nombre: la última ocasión de ver uno que no tocaba. */
@Composable
internal fun biggest(files: List<FileEntry>): String {
    val names = files.sortedByDescending { it.size }.take(4).map { "· ${it.name} (${bytes(it.size)})" }
    val rest = files.size - names.size
    return (names + if (rest > 0) listOf(pluralStringResource(R.plurals.and_more, rest, rest)) else emptyList()).joinToString("\n")
}

private fun LazyListScope.caches(state: CleanState, vm: CleanViewModel, container: AppContainer, openInfo: (String) -> Unit) {
    if (state.loading && state.cacheTotal == null) { item("cacheLoading") { Loading(stringResource(R.string.apps_loading)) }; return }
    val total = state.cacheTotal ?: run { item("cacheFailed") { Failed(stringResource(R.string.cache_unreadable), vm::refresh) }; return }
    item("cacheHero") {
        Panel {
            Hint(stringResource(R.string.cache_total))
            RollingBytes(total, MaterialTheme.typography.displaySmall)
            Spacer(Modifier.height(6.dp))
            Hint(stringResource(R.string.cache_text))
            ResultLine(state.cacheResult?.let { cacheText(it) })
            if (state.cacheResult?.ok == true) Hint(stringResource(R.string.cache_left))
            Spacer(Modifier.height(16.dp))
            GlassButton(stringResource(R.string.cache_action), vm::trim, Modifier.fillMaxWidth(), busy = state.trimming, enabled = total > 0)
        }
    }
    if (state.cacheApps.isNotEmpty()) {
        item("cacheTitle") { SectionTitle(stringResource(R.string.cache_by_app)); Hint(stringResource(R.string.cache_row_hint), Modifier.padding(horizontal = 4.dp)) }
        items(state.cacheApps, key = { it.packageName }, contentType = { "app" }) { app ->
            AppRow(app, container.apps, text = app.cacheBytes?.let { stringResource(R.string.cache_share, (it * 100 / total.coerceAtLeast(1)).toInt().coerceIn(0, 100)) }, value = bytes(app.cacheBytes ?: 0), onClick = { openInfo(app.packageName) })
        }
    }
}

private fun LazyListScope.memory(state: CleanState, vm: CleanViewModel, container: AppContainer, stats: DeviceStats?) {
    if (state.loading && state.closable == null) { item("memoryLoading") { Loading(stringResource(R.string.memory_loading)) }; return }
    val closable = state.closable ?: run { item("memoryFailed") { Failed(stringResource(R.string.result_memory_failed), vm::refresh) }; return }
    if (stats != null) item("memoryHero") {
        val available = stats.memoryAvailable; val total = stats.memoryTotal
        val chosen = closable.filter { it.first.packageName !in state.keep }
        Panel {
            Hint(stringResource(R.string.memory_available, bytes(total)))
            RollingBytes(available, MaterialTheme.typography.displaySmall)
            Spacer(Modifier.height(12.dp))
            LevelTube(if (total > 0) (total - available).toFloat() / total else 0f)
            Spacer(Modifier.height(12.dp))
            Hint(stringResource(R.string.memory_text))
            ResultLine(state.memoryResult?.let { memoryText(it) })
            if (chosen.isNotEmpty() || state.closing) {
                Spacer(Modifier.height(16.dp))
                GlassButton(stringResource(R.string.memory_action, bytes(chosen.distinctBy { it.first.uid }.sumOf { it.second.privateBytes })), vm::close, Modifier.fillMaxWidth(), busy = state.closing)
            }
        }
    }
    if (closable.isEmpty()) {
        item("memoryEmpty") { Hint(stringResource(R.string.memory_empty), Modifier.padding(8.dp)) }
    } else {
        item("memoryTitle") {
            Row(verticalAlignment = Alignment.CenterVertically) {
                SectionTitle(stringResource(R.string.memory_apps), Modifier.weight(1f))
                val all = closable.none { it.first.packageName in state.keep }
                TextAction(stringResource(if (all) R.string.select_none else R.string.select_all), { vm.keepOnly(if (all) closable.map { it.first.packageName }.toSet() else emptySet()) }, Modifier.padding(top = 10.dp))
            }
        }
        items(closable, key = { it.first.packageName }, contentType = { "app" }) { (app, mem) ->
            AppRow(app, container.apps, value = bytes(mem.privateBytes), checked = app.packageName !in state.keep, onClick = { vm.toggleKeep(app.packageName) })
        }
    }
}

private fun LazyListScope.files(state: CleanState, container: AppContainer, access: MutableState<Boolean>, vm: CleanViewModel, open: (FileEntry) -> Unit) {
    if (!access.value) { item("filesAccess") { FilesAccessCard(container, access) }; return }
    val scan = state.scan
    item("filesHero") {
        Panel {
            if (scan == null) {
                Text(stringResource(R.string.files_title), style = MaterialTheme.typography.titleLarge)
                Spacer(Modifier.height(6.dp))
                Hint(state.scanning?.let { pluralStringResource(R.plurals.files_scanning, it, it) } ?: stringResource(R.string.files_text))
                Spacer(Modifier.height(16.dp))
                GlassButton(stringResource(R.string.files_scan), vm::scan, Modifier.fillMaxWidth(), busy = state.scanning != null)
            } else {
                Hint(pluralStringResource(R.plurals.files_scanned, scan.scannedFiles, scan.scannedFiles))
                RollingBytes(scan.junk.distinctBy { it.file.path }.sumOf { it.file.size }, MaterialTheme.typography.displaySmall)
                Hint(stringResource(R.string.files_found))
                ResultLine(state.fileResult?.let { filesText(it) })
                Spacer(Modifier.height(14.dp))
                SoftButton(stringResource(R.string.files_rescan), vm::scan)
            }
        }
    }
    if (scan == null) return
    if (scan.junk.isEmpty()) item("filesEmpty") { Hint(stringResource(R.string.files_empty), Modifier.padding(8.dp)) }
    else item("filesHint") { Hint(stringResource(R.string.files_open_hint), Modifier.padding(horizontal = 4.dp)) }
    JunkKind.entries.forEach { kind ->
        val group = scan.junk.filter { it.kind == kind }
        if (group.isEmpty()) return@forEach
        item("kind-$kind") {
            Row(verticalAlignment = Alignment.CenterVertically) {
                SectionTitle(stringResource(kind.title), Modifier.weight(1f))
                val paths = group.map { it.file.path }.toSet()
                val all = state.selected.containsAll(paths)
                TextAction(stringResource(if (all) R.string.select_none else R.string.select_all), { vm.selectFiles(if (all) state.selected - paths else state.selected + paths) }, Modifier.padding(top = 10.dp))
            }
        }
        items(group, key = { it.file.path }, contentType = { "file" }) { junk ->
            val trash = if (kind == JunkKind.TRASHED) JunkRules.trashLabel(junk.file.name) else null
            ListRow(
                trash?.first ?: junk.file.name,
                when {
                    trash != null -> stringResource(R.string.trash_until, remember(trash.second) { DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(trash.second)) })
                    kind == JunkKind.OLD_DOWNLOAD -> ago(junk.file.modifiedAt)
                    else -> junk.file.path.removePrefix("/storage/emulated/0/").substringBeforeLast('/', "")
                },
                leading = { Icon(kind.icon, null, tint = MaterialTheme.colorScheme.primary) }, value = bytes(junk.file.size),
                checked = junk.file.path in state.selected, onLongClick = stringResource(R.string.action_open) to { open(junk.file) }, onClick = { vm.toggleFile(junk.file.path) },
            )
        }
    }
}

private val JunkKind.title get() = when (this) {
    JunkKind.APK_INSTALLED -> R.string.junk_apk_installed
    JunkKind.APK_OTHER -> R.string.junk_apk_other
    JunkKind.TEMPORARY -> R.string.junk_temporary
    JunkKind.LARGE -> R.string.junk_large
    JunkKind.OLD_DOWNLOAD -> R.string.junk_old_download
    JunkKind.DUPLICATE -> R.string.junk_duplicate
    JunkKind.TRASHED -> R.string.junk_trashed
}

private val JunkKind.icon get() = when (this) {
    JunkKind.APK_INSTALLED, JunkKind.APK_OTHER -> Icons.Rounded.Android
    JunkKind.TEMPORARY -> Icons.Rounded.Description
    JunkKind.LARGE -> Icons.Rounded.Movie
    JunkKind.OLD_DOWNLOAD -> Icons.Rounded.Download
    JunkKind.DUPLICATE -> Icons.Rounded.ContentCopy
    JunkKind.TRASHED -> Icons.Rounded.Delete
}
