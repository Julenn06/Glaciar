package com.julen.glaciar.feature

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Android
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.julen.glaciar.AppContainer
import com.julen.glaciar.R
import com.julen.glaciar.core.shizuku.Op
import com.julen.glaciar.core.system.CleanResult
import com.julen.glaciar.core.system.FileScan
import com.julen.glaciar.domain.AppInfo
import com.julen.glaciar.domain.AppMemory
import com.julen.glaciar.domain.BackgroundPolicy
import com.julen.glaciar.domain.JunkFile
import com.julen.glaciar.domain.JunkKind
import com.julen.glaciar.ui.component.AppIcon
import com.julen.glaciar.ui.component.Confirm
import com.julen.glaciar.ui.component.GlassButton
import com.julen.glaciar.ui.component.Hint
import com.julen.glaciar.ui.component.LevelTube
import com.julen.glaciar.ui.component.ListRow
import com.julen.glaciar.ui.component.LocalScreenPadding
import com.julen.glaciar.ui.component.ResultLine
import com.julen.glaciar.ui.component.RollingBytes
import com.julen.glaciar.ui.component.ScreenTitle
import com.julen.glaciar.ui.component.SectionTitle
import com.julen.glaciar.ui.component.Segments
import com.julen.glaciar.ui.component.SoftButton
import com.julen.glaciar.ui.component.ago
import com.julen.glaciar.ui.component.bytes
import com.julen.glaciar.ui.glass.Panel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class CleanState(
    val loading: Boolean = true,
    val cacheTotal: Long? = null,
    val cacheApps: List<AppInfo> = emptyList(),
    val trimming: Boolean = false,
    val cacheResult: CleanResult? = null,
    val closable: List<Pair<AppInfo, AppMemory>> = emptyList(),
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

    fun refresh() = viewModelScope.launch(container.onError) {
        val apps = container.apps.load()
        val total = container.cleaner.totalCache()
        val memory = container.cleaner.memoryByUid().orEmpty()
        val closable = BackgroundPolicy.closable(apps, memory, System.currentTimeMillis(), container.apps.activeRoles())
        state.update { s ->
            s.copy(loading = false, cacheTotal = total, closable = closable, cacheApps = apps.filter { (it.cacheBytes ?: 0) > MIN_ROW }.sortedByDescending { it.cacheBytes })
        }
    }

    fun trim() {
        if (state.value.trimming) return
        state.update { it.copy(trimming = true, cacheResult = null) }
        container.scope.launch {
            try {
                val result = container.cleaner.trimCaches()
                state.update { it.copy(cacheResult = result) }
            } finally {
                state.update { it.copy(trimming = false) }
            }
            refresh()
        }
    }

    fun toggleKeep(pkg: String) = state.update { it.copy(keep = if (pkg in it.keep) it.keep - pkg else it.keep + pkg) }

    fun close() {
        val targets = state.value.run { closable.map { it.first }.filter { it.packageName !in keep } }
        if (state.value.closing || targets.isEmpty()) return
        state.update { it.copy(closing = true, memoryResult = null) }
        container.scope.launch {
            try {
                val result = container.cleaner.closeBackground(targets)
                state.update { it.copy(memoryResult = result) }
            } finally {
                state.update { it.copy(closing = false) }
            }
            refresh()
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

    fun toggleFile(path: String) = state.update { it.copy(selected = if (path in it.selected) it.selected - path else it.selected + path) }

    fun delete() {
        val scan = state.value.scan ?: return
        val targets = scan.junk.filter { it.file.path in state.value.selected }
        if (state.value.deleting || targets.isEmpty()) return
        state.update { it.copy(deleting = true) }
        container.scope.launch {
            try {
                val done = container.files.delete(targets)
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
    val scope = rememberCoroutineScope()
    var section by rememberSaveable { mutableIntStateOf(0) }
    var filesAccess by remember { mutableStateOf(container.files.hasAccess) }
    var confirmDelete by remember { mutableStateOf(false) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { filesAccess = container.files.hasAccess }
    WhenVisible(access) { vm.refresh() }

    LazyColumn(contentPadding = LocalScreenPadding.current, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item("title") { ScreenTitle(stringResource(R.string.tab_clean)) }
        item("segments") {
            Segments(listOf(stringResource(R.string.clean_caches), stringResource(R.string.clean_memory), stringResource(R.string.clean_files)), section, { section = it })
        }
        when {
            section == 2 -> files(
                state, filesAccess, vm, container.privileged.isReady,
                onGrant = {
                    scope.launch {
                        if (container.privileged.isReady) container.privileged.onPackage(Op.GRANT_ALL_FILES, context.packageName)
                        filesAccess = container.files.hasAccess
                        if (!filesAccess) context.open(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.fromParts("package", context.packageName, null)))
                    }
                },
                onDelete = { confirmDelete = true },
            )
            access != Access.READY -> item("access") { AccessCard(container, access) }
            section == 0 -> caches(state, vm, container, context::openAppInfo)
            else -> memory(state, vm, container, stats?.memoryAvailable ?: 0, stats?.memoryTotal ?: 0)
        }
    }
    if (confirmDelete) {
        val chosen = state.scan?.junk.orEmpty().filter { it.file.path in state.selected }
        Confirm(
            pluralStringResource(R.plurals.files_confirm_title, chosen.size, chosen.size),
            stringResource(R.string.files_confirm_text, bytes(chosen.sumOf { it.file.size })),
            stringResource(R.string.delete), onConfirm = vm::delete, onDismiss = { confirmDelete = false }, danger = true,
        )
    }
}

private fun LazyListScope.caches(state: CleanState, vm: CleanViewModel, container: AppContainer, openInfo: (String) -> Unit) {
    item("cacheHero") {
        Panel {
            Hint(stringResource(R.string.cache_total))
            RollingBytes(state.cacheTotal ?: 0, MaterialTheme.typography.displaySmall)
            Spacer(Modifier.height(6.dp))
            Hint(stringResource(R.string.cache_text))
            ResultLine(state.cacheResult?.let { if (it.ok) stringResource(R.string.result_cache, bytes(it.freedBytes)) else stringResource(R.string.result_cache_failed) })
            if (state.cacheResult?.ok == true) Hint(stringResource(R.string.cache_left))
            Spacer(Modifier.height(16.dp))
            GlassButton(stringResource(R.string.cache_action), vm::trim, Modifier.fillMaxWidth(), busy = state.trimming, enabled = (state.cacheTotal ?: 0) > 0)
        }
    }
    if (state.cacheApps.isNotEmpty()) {
        item("cacheTitle") { SectionTitle(stringResource(R.string.cache_by_app)) }
        items(state.cacheApps, key = { it.packageName }, contentType = { "app" }) { app ->
            ListRow(app.label, stringResource(R.string.cache_row_hint), leading = { AppIcon(app.packageName, container.apps) }, value = bytes(app.cacheBytes ?: 0), onClick = { openInfo(app.packageName) })
        }
    }
}

private fun LazyListScope.memory(state: CleanState, vm: CleanViewModel, container: AppContainer, available: Long, total: Long) {
    item("memoryHero") {
        val chosen = state.closable.filter { it.first.packageName !in state.keep }
        Panel {
            Hint(stringResource(R.string.memory_available, bytes(total)))
            RollingBytes(available, MaterialTheme.typography.displaySmall)
            Spacer(Modifier.height(12.dp))
            LevelTube(if (total > 0) (total - available).toFloat() / total else 0f)
            Spacer(Modifier.height(12.dp))
            Hint(stringResource(R.string.memory_text))
            ResultLine(state.memoryResult?.let { if (it.ok) pluralStringResource(R.plurals.result_memory, it.count, it.count, bytes(it.freedBytes)) else stringResource(R.string.result_memory_failed) })
            if (chosen.isNotEmpty() || state.closing) {
                Spacer(Modifier.height(16.dp))
                GlassButton(stringResource(R.string.memory_action, bytes(chosen.distinctBy { it.first.uid }.sumOf { it.second.privateBytes })), vm::close, Modifier.fillMaxWidth(), busy = state.closing)
            }
        }
    }
    if (state.closable.isEmpty()) {
        if (!state.loading) item("memoryEmpty") { Hint(stringResource(R.string.memory_empty), Modifier.padding(8.dp)) }
    } else {
        item("memoryTitle") { SectionTitle(stringResource(R.string.memory_apps)) }
        items(state.closable, key = { it.first.packageName }, contentType = { "app" }) { (app, mem) ->
            ListRow(
                app.label, app.lastUsed?.takeIf { it > 0 }?.let { stringResource(R.string.used_ago, ago(it)) } ?: stringResource(R.string.never_opened),
                leading = { AppIcon(app.packageName, container.apps) }, value = bytes(mem.privateBytes),
                checked = app.packageName !in state.keep, onClick = { vm.toggleKeep(app.packageName) },
            )
        }
    }
}

private fun LazyListScope.files(state: CleanState, hasAccess: Boolean, vm: CleanViewModel, shizuku: Boolean, onGrant: () -> Unit, onDelete: () -> Unit) {
    if (!hasAccess) {
        item("filesAccess") {
            Panel {
                Text(stringResource(R.string.files_access_title), style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(6.dp))
                Hint(stringResource(R.string.files_access_text))
                Spacer(Modifier.height(16.dp))
                GlassButton(stringResource(if (shizuku) R.string.access_usage_action else R.string.open_settings), onGrant)
            }
        }
        return
    }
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
                val chosen = scan.junk.filter { it.file.path in state.selected }.sumOf { it.file.size }
                Hint(pluralStringResource(R.plurals.files_scanned, scan.scannedFiles, scan.scannedFiles))
                RollingBytes(chosen, MaterialTheme.typography.displaySmall)
                Hint(stringResource(R.string.files_selected))
                ResultLine(state.fileResult?.let { pluralStringResource(R.plurals.result_files, it.count, it.count, bytes(it.freedBytes)) })
                Spacer(Modifier.height(16.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    GlassButton(stringResource(R.string.delete), onDelete, Modifier.weight(1f), enabled = state.selected.isNotEmpty(), busy = state.deleting)
                    SoftButton(stringResource(R.string.files_rescan), vm::scan)
                }
            }
        }
    }
    if (scan == null) return
    if (scan.junk.isEmpty()) item("filesEmpty") { Hint(stringResource(R.string.files_empty), Modifier.padding(8.dp)) }
    JunkKind.entries.forEach { kind ->
        val group = scan.junk.filter { it.kind == kind }
        if (group.isEmpty()) return@forEach
        item("kind-$kind") { SectionTitle(stringResource(kind.title)) }
        items(group, key = { it.file.path }, contentType = { "file" }) { junk ->
            ListRow(
                junk.file.name, junk.file.path.removePrefix("/storage/emulated/0/").substringBeforeLast('/', ""),
                leading = { Icon(kind.icon, null, tint = MaterialTheme.colorScheme.primary) }, value = bytes(junk.file.size),
                checked = junk.file.path in state.selected, onClick = { vm.toggleFile(junk.file.path) },
            )
        }
    }
}

private val JunkKind.title get() = when (this) {
    JunkKind.APK_INSTALLED -> R.string.junk_apk_installed
    JunkKind.APK_OTHER -> R.string.junk_apk_other
    JunkKind.TEMPORARY -> R.string.junk_temporary
    JunkKind.LARGE -> R.string.junk_large
    JunkKind.DUPLICATE -> R.string.junk_duplicate
}

private val JunkKind.icon get() = when (this) {
    JunkKind.APK_INSTALLED, JunkKind.APK_OTHER -> Icons.Rounded.Android
    JunkKind.TEMPORARY -> Icons.Rounded.Description
    JunkKind.LARGE -> Icons.Rounded.Movie
    JunkKind.DUPLICATE -> Icons.Rounded.ContentCopy
}
