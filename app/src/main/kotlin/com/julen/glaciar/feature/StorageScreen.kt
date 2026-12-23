package com.julen.glaciar.feature

import android.content.Context
import android.content.Intent
import android.util.Log
import android.webkit.MimeTypeMap
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Android
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.FolderZip
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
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
import com.julen.glaciar.domain.searchKey
import com.julen.glaciar.ui.component.Confirm
import com.julen.glaciar.ui.component.Failed
import com.julen.glaciar.ui.component.GlassList
import com.julen.glaciar.ui.component.GlassSheet
import com.julen.glaciar.ui.component.Hint
import com.julen.glaciar.ui.component.LevelTube
import com.julen.glaciar.ui.component.ListRow
import com.julen.glaciar.ui.component.Loading
import com.julen.glaciar.ui.component.ResultLine
import com.julen.glaciar.ui.component.RollingBytes
import com.julen.glaciar.ui.component.SearchField
import com.julen.glaciar.ui.component.SectionTitle
import com.julen.glaciar.ui.component.SoftButton
import com.julen.glaciar.ui.component.ago
import com.julen.glaciar.ui.component.bytes
import com.julen.glaciar.ui.glass.Panel
import com.julen.glaciar.ui.theme.tabular
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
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
    val query: String = "",
    /** Archivos cuyo nombre contiene lo buscado, de mayor a menor. Null = no se está buscando. */
    val found: List<FileEntry>? = null,
    val result: CleanResult? = null,
)

class StorageViewModel(private val container: AppContainer) : ViewModel() {
    val root = container.files.rootPath
    val state = MutableStateFlow(StorageState(folder = root))
    private val counting = Mutex()
    private var moving: Job? = null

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
        counting.withLock {
            val now = state.value
            val files = now.files.orEmpty()
            // Android/media ya cuenta como datos de cada app: sumarlo aquí lo contaría dos veces.
            val categories = StorageMap.byCategory(files.filter { !it.path.startsWith("$root/Android/") })
            val nodes = StorageMap.children(files, now.folder)
            val found = match(files, now.query)
            state.update { it.copy(categories = categories, nodes = nodes, found = if (it.query == now.query) found else it.found) }
        }
    }

    /** La carpeta y su contenido cambian a la vez: así nunca se ve el nombre de una con los archivos de otra. */
    fun openFolder(path: String) {
        moving?.cancel()
        moving = viewModelScope.launch {
            counting.withLock {
                val nodes = withContext(Dispatchers.Default) { StorageMap.children(state.value.files.orEmpty(), path) }
                state.update { it.copy(folder = path, nodes = nodes, result = null) }
            }
        }
    }

    fun search(text: String) {
        state.update { it.copy(query = text) }
        viewModelScope.launch {
            val found = withContext(Dispatchers.Default) { match(state.value.files.orEmpty(), text) }
            // Solo vale para lo último que se ha escrito.
            state.update { if (it.query == text) it.copy(found = found) else it }
        }
    }

    private fun match(files: List<FileEntry>, query: String): List<FileEntry>? {
        val key = query.trim().searchKey()
        return if (key.length < 2) null else files.filter { key in it.name.searchKey() }.sortedByDescending { it.size }.take(MAX_FOUND)
    }

    fun up() = openFolder(state.value.folder.substringBeforeLast('/'))

    fun delete(file: FileEntry) {
        container.scope.launch {
            val done = container.files.delete(listOf(JunkFile(file, JunkKind.LARGE, preselected = false)))
            val space = container.storage.space()
            container.monitor.spaceChanged()
            state.update { s -> s.copy(files = s.files?.filter { it.path !in done.paths }, space = space, result = done.result) }
            recount()
        }
    }

    private companion object { const val MAX_FOUND = 200 }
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

    val result = state.result?.let { if (it.ok) filesText(it) else stringResource(R.string.file_failed) }
    // Cada carpeta recuerda por dónde iba: al volver atrás no se empieza desde arriba.
    val places = rememberSaveableStateHolder()
    places.SaveableStateProvider(state.folder) { GlassList(result = result) {
        item("title") { BackTitle(if (inside) state.folder.substringAfterLast('/') else stringResource(R.string.tool_storage), { if (inside) vm.up() else onBack() }) }
        if (!access.value) { item("access") { FilesAccessCard(container, access) }; return@GlassList }
        if (state.failed) { item("failed") { Failed(stringResource(R.string.storage_failed), vm::scan) }; return@GlassList }
        if (state.files == null) { item("scanning") { Loading(pluralStringResource(R.plurals.files_scanning, state.scanning ?: 0, state.scanning ?: 0)) }; return@GlassList }
        val space = state.space
        // Buscando, lo primero son los resultados: con el teclado abierto no cabe nada más.
        val searching = !inside && state.query.isNotEmpty()
        if (!inside && space != null && !searching) item("space") { SpacePanel(space, state) }
        if (!inside && usage == Access.USAGE) item("usage") { AccessCard(container, usage) }
        if (!inside) item("search") { SearchField(state.query, vm::search, stringResource(R.string.storage_search)) }
        val found = state.found
        if (!inside && found != null) {
            item("found") { Text(pluralStringResource(R.plurals.files_count, found.size, found.size) + " · " + bytes(found.sumOf { it.size }), Modifier.padding(horizontal = 4.dp), style = MaterialTheme.typography.titleSmall); ResultLine(result, Modifier.padding(horizontal = 4.dp)) }
            items(found, key = { "f:" + it.path }, contentType = { "node" }) { file ->
                ListRow(
                    file.name, file.path.removePrefix("${vm.root}/").substringBeforeLast('/', ""), leading = { Icon(FileCategory.of(file).icon, null, tint = MaterialTheme.colorScheme.primary) },
                    value = bytes(file.size), onClick = { open = file },
                )
            }
            return@GlassList
        }
        item("folders") {
            if (inside) Hint(state.folder.removePrefix("${vm.root}/"), Modifier.padding(horizontal = 4.dp)) else SectionTitle(stringResource(R.string.storage_folders))
            if (state.scanning != null) Hint(stringResource(R.string.measuring), Modifier.padding(horizontal = 4.dp))
            ResultLine(result, Modifier.padding(horizontal = 4.dp))
        }
        items(state.nodes, key = { it.path }, contentType = { "node" }) { node ->
            val file = node.file
            ListRow(
                node.name, if (file == null) pluralStringResource(R.plurals.files_count, node.count, node.count) else ago(file.modifiedAt),
                leading = { Icon(if (file == null) Icons.Rounded.Folder else FileCategory.of(file).icon, null, tint = MaterialTheme.colorScheme.primary) },
                value = bytes(node.bytes), onClick = { if (file == null) vm.openFolder(node.path) else open = file },
            )
        }
    } }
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
@Composable
fun FileSheet(container: AppContainer, file: FileEntry?, onClose: () -> Unit, onDelete: (FileEntry) -> Unit) {
    var confirm by remember { mutableStateOf<FileEntry?>(null) }
    val context = LocalContext.current
    if (file != null) GlassSheet(onClose) { close ->
        Text(file.name, style = MaterialTheme.typography.titleLarge)
        Hint(file.path.removePrefix("${container.files.rootPath}/").substringBeforeLast('/', "") + "\n" + bytes(file.size) + " · " + ago(file.modifiedAt))
        val canDelete by produceState<Boolean?>(null, file) { value = withContext(Dispatchers.IO) { container.files.canDelete(file) } }
        if (canDelete == false) Hint(stringResource(R.string.file_owned))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            SoftButton(stringResource(R.string.action_open), { context.openFile(file) })
            if (canDelete == true) SoftButton(stringResource(R.string.delete), { close { confirm = file } }, danger = true)
        }
    }
    confirm?.let { target ->
        Confirm(pluralStringResource(R.plurals.files_confirm_title, 1, 1), stringResource(R.string.files_confirm_text, bytes(target.size)) + "\n\n" + target.name, stringResource(R.string.delete), { onDelete(target) }, { confirm = null }, danger = true)
    }
}

internal fun Context.openFile(file: FileEntry) {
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
