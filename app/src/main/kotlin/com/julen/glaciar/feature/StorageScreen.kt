package com.julen.glaciar.feature

import android.content.Context
import android.content.Intent
import android.util.Log
import android.webkit.MimeTypeMap
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Android
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.FolderZip
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.julen.glaciar.AppContainer
import com.julen.glaciar.R
import com.julen.glaciar.core.system.CleanResult
import com.julen.glaciar.core.system.StorageSpace
import com.julen.glaciar.domain.FileCategory
import com.julen.glaciar.domain.FileEntry
import com.julen.glaciar.domain.JunkFile
import com.julen.glaciar.domain.JunkKind
import com.julen.glaciar.domain.StorageMap
import com.julen.glaciar.domain.StorageNode
import com.julen.glaciar.ui.component.Confirm
import com.julen.glaciar.ui.component.Hint
import com.julen.glaciar.ui.component.LevelTube
import com.julen.glaciar.ui.component.ListRow
import com.julen.glaciar.ui.component.LocalScreenPadding
import com.julen.glaciar.ui.component.ResultLine
import com.julen.glaciar.ui.component.RollingBytes
import com.julen.glaciar.ui.component.SectionTitle
import com.julen.glaciar.ui.component.SoftButton
import com.julen.glaciar.ui.component.ago
import com.julen.glaciar.ui.component.bytes
import com.julen.glaciar.ui.glass.Panel
import com.julen.glaciar.ui.theme.tabular
import com.kyant.shapes.RoundedRectangle
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class StorageState(
    val scanning: Int? = null,
    val files: List<FileEntry>? = null,
    val space: StorageSpace? = null,
    /** Null = Android no deja medirlo sin el acceso a datos de uso. */
    val appsBytes: Long? = null,
    val failed: Boolean = false,
    val categories: List<Pair<FileCategory, Long>> = emptyList(),
    val folder: String = "",
    val nodes: List<StorageNode> = emptyList(),
    val result: CleanResult? = null,
)

class StorageViewModel(private val container: AppContainer) : ViewModel() {
    val root = container.files.rootPath
    val state = MutableStateFlow(StorageState(folder = root))

    fun scan() {
        if (state.value.scanning != null) return
        state.update { it.copy(scanning = 0, failed = false) }
        viewModelScope.launch {
            try {
                val files = container.files.all { n -> state.update { it.copy(scanning = n) } }
                val apps = if (container.apps.checkUsageAccess()) container.apps.load().sumOf { it.totalBytes ?: 0 } else null
                state.update { it.copy(files = files, space = container.storage.space(), appsBytes = apps) }
                recount()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("Glaciar", "No se pudo recorrer el almacenamiento", e)
                state.update { it.copy(failed = true) }
            } finally {
                state.update { it.copy(scanning = null) }
            }
        }
    }

    /** Siempre sobre la lista más reciente: dos borrados seguidos no pueden devolver a la pantalla lo que ya no está. */
    private suspend fun recount() = withContext(Dispatchers.Default) {
        val files = state.value.files.orEmpty()
        // Android/media ya cuenta como datos de cada app: sumarlo aquí lo contaría dos veces.
        val categories = StorageMap.byCategory(files.filter { !it.path.startsWith("$root/Android/") })
        state.update { it.copy(categories = categories, nodes = StorageMap.children(files, it.folder)) }
    }

    fun openFolder(path: String) {
        state.update { it.copy(folder = path, result = null) }
        viewModelScope.launch { recount() }
    }

    fun up() = openFolder(state.value.folder.substringBeforeLast('/'))

    fun delete(file: FileEntry) {
        container.scope.launch {
            val done = container.files.delete(listOf(JunkFile(file, JunkKind.LARGE, preselected = false)))
            val space = container.storage.space()
            state.update { s -> s.copy(files = s.files?.filter { it.path !in done.paths }, space = space, result = done.result) }
            recount()
        }
    }
}

@Composable
fun StorageScreen(container: AppContainer, onBack: () -> Unit) {
    val vm = viewModel { StorageViewModel(container) }
    val state by vm.state.collectAsStateWithLifecycle()
    val access = rememberFilesAccess(container)
    var open by remember { mutableStateOf<FileEntry?>(null) }
    val inside = state.folder != vm.root
    val usage = rememberAccess(container)
    // En cada visita: lo borrado desde otra pantalla tiene que notarse aquí. Mientras, se sigue viendo lo anterior.
    LaunchedEffect(access.value, usage) { if (access.value) vm.scan() }
    BackHandler(inside) { vm.up() }

    LazyColumn(contentPadding = LocalScreenPadding.current, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item("title") { BackTitle(if (inside) state.folder.substringAfterLast('/') else stringResource(R.string.tool_storage), { if (inside) vm.up() else onBack() }) }
        if (!access.value) { item("access") { FilesAccessCard(container, access) }; return@LazyColumn }
        if (state.failed) { item("failed") { Panel { Text(stringResource(R.string.storage_failed), style = MaterialTheme.typography.titleMedium); Spacer(Modifier.height(14.dp)); SoftButton(stringResource(R.string.files_rescan), vm::scan) } }; return@LazyColumn }
        if (state.files == null) { item("scanning") { Hint(pluralStringResource(R.plurals.files_scanning, state.scanning ?: 0, state.scanning ?: 0), Modifier.padding(8.dp)) }; return@LazyColumn }
        val space = state.space
        if (!inside && space != null) item("space") { SpacePanel(space, state) }
        if (!inside && usage == Access.USAGE) item("usage") { AccessCard(container, usage) }
        item("folders") {
            if (inside) Hint(state.folder.removePrefix("${vm.root}/"), Modifier.padding(horizontal = 4.dp)) else SectionTitle(stringResource(R.string.storage_folders))
            if (state.scanning != null) Hint(stringResource(R.string.measuring), Modifier.padding(horizontal = 4.dp))
            ResultLine(state.result?.let { if (it.ok) pluralStringResource(R.plurals.result_files, it.count, it.count, bytes(it.freedBytes)) else stringResource(R.string.file_failed) }, Modifier.padding(horizontal = 4.dp))
        }
        items(state.nodes, key = { it.path }, contentType = { "node" }) { node ->
            val file = node.file
            ListRow(
                node.name, if (file == null) pluralStringResource(R.plurals.files_count, node.count, node.count) else ago(file.modifiedAt),
                leading = { Icon(if (file == null) Icons.Rounded.Folder else FileCategory.of(file).icon, null, tint = MaterialTheme.colorScheme.primary) },
                value = bytes(node.bytes), onClick = { if (file == null) vm.openFolder(node.path) else open = file },
            )
        }
    }
    FileSheet(container, open, { open = null }, vm::delete)
}

@Composable
private fun SpacePanel(space: StorageSpace, state: StorageState) = Panel {
    Hint(stringResource(R.string.storage_used, bytes(space.total)))
    RollingBytes(space.used, MaterialTheme.typography.displaySmall)
    Spacer(Modifier.height(12.dp))
    LevelTube(space.used.toFloat() / space.total)
    Spacer(Modifier.height(16.dp))
    val files = state.categories.sumOf { it.second }
    val apps = state.appsBytes
    val rest = (space.used - files - (apps ?: 0)).coerceAtLeast(0)
    val rows = listOf(stringResource(R.string.category_apps) to (apps ?: 0)) + state.categories.map { (category, size) -> stringResource(category.title) to size } + (stringResource(if (apps == null) R.string.category_apps_system else R.string.category_system) to rest)
    rows.filter { it.second > 0 }.sortedByDescending { it.second }.forEach { (name, size) ->
        Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(name, style = MaterialTheme.typography.bodyMedium)
            Text(bytes(size), style = MaterialTheme.typography.bodyMedium.tabular)
        }
        Spacer(Modifier.height(4.dp))
        LevelTube(size.toFloat() / space.used, height = 5.dp)
    }
}

/** Un archivo suelto: abrirlo para saber qué es y, si se puede, borrarlo. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FileSheet(container: AppContainer, file: FileEntry?, onClose: () -> Unit, onDelete: (FileEntry) -> Unit) {
    var confirm by remember { mutableStateOf<FileEntry?>(null) }
    val context = LocalContext.current
    if (file != null) ModalBottomSheet(onClose, shape = RoundedRectangle(36.dp), containerColor = MaterialTheme.colorScheme.surfaceContainerHigh) {
        Column(Modifier.padding(start = 24.dp, end = 24.dp, bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(file.name, style = MaterialTheme.typography.titleLarge)
            Hint(file.path.removePrefix("${container.files.rootPath}/").substringBeforeLast('/', "") + "\n" + bytes(file.size) + " · " + ago(file.modifiedAt))
            val canDelete by produceState<Boolean?>(null, file) { value = withContext(Dispatchers.IO) { container.files.canDelete(file) } }
            if (canDelete == false) Hint(stringResource(R.string.file_owned))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                SoftButton(stringResource(R.string.action_open), { context.openFile(file) })
                if (canDelete == true) SoftButton(stringResource(R.string.delete), { onClose(); confirm = file }, danger = true)
            }
        }
    }
    confirm?.let { target ->
        Confirm(pluralStringResource(R.plurals.files_confirm_title, 1, 1), stringResource(R.string.files_confirm_text, bytes(target.size)), stringResource(R.string.delete), { onDelete(target) }, { confirm = null }, danger = true)
    }
}

private fun Context.openFile(file: FileEntry) {
    val uri = runCatching { FileProvider.getUriForFile(this, "$packageName.files", File(file.path)) }.getOrNull() ?: return
    val type = MimeTypeMap.getSingleton().getMimeTypeFromExtension(file.extension) ?: "*/*"
    open(Intent(Intent.ACTION_VIEW).setDataAndType(uri, type).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
}

private val FileCategory.title get() = when (this) {
    FileCategory.PHOTOS -> R.string.category_photos
    FileCategory.VIDEOS -> R.string.category_videos
    FileCategory.AUDIO -> R.string.category_audio
    FileCategory.DOCUMENTS -> R.string.category_documents
    FileCategory.INSTALLERS -> R.string.category_installers
    FileCategory.ARCHIVES -> R.string.category_archives
    FileCategory.OTHER -> R.string.category_other
}

private val FileCategory.icon get() = when (this) {
    FileCategory.PHOTOS -> Icons.Rounded.Image
    FileCategory.VIDEOS -> Icons.Rounded.Movie
    FileCategory.AUDIO -> Icons.Rounded.MusicNote
    FileCategory.INSTALLERS -> Icons.Rounded.Android
    FileCategory.ARCHIVES -> Icons.Rounded.FolderZip
    FileCategory.DOCUMENTS, FileCategory.OTHER -> Icons.Rounded.Description
}
