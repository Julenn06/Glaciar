package com.julen.glaciar.feature

import android.content.Intent
import android.content.IntentSender
import android.util.Log
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.julen.glaciar.AppContainer
import com.julen.glaciar.R
import com.julen.glaciar.core.system.Photo
import com.julen.glaciar.core.system.PhotosRepository
import com.julen.glaciar.domain.SimilarPhotos
import com.julen.glaciar.domain.UnusedApps
import com.julen.glaciar.ui.component.CheckDrop
import com.julen.glaciar.ui.component.Confirm
import com.julen.glaciar.ui.component.Failed
import com.julen.glaciar.ui.component.GlassList
import com.julen.glaciar.ui.component.Hint
import com.julen.glaciar.ui.component.ResultLine
import com.julen.glaciar.ui.component.Segments
import com.julen.glaciar.ui.component.Selection
import com.julen.glaciar.ui.component.SoftButton
import com.julen.glaciar.ui.component.bytes
import com.julen.glaciar.ui.component.flip
import com.julen.glaciar.ui.glass.Panel
import com.kyant.shapes.RoundedRectangle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class PhotosState(
    val progress: Pair<Int, Int>? = null,
    /** Null = todavía sin comparar. */
    val groups: List<List<Photo>>? = null,
    val screenshots: List<Photo>? = null,
    val selected: Set<Long> = emptySet(),
    /** Enviadas por Glaciar en esta sesión que siguen en la papelera. */
    val trashed: List<Photo> = emptyList(),
    val failed: Boolean = false,
    /** Alguna marcada ya no se envió porque la que se iba a conservar ha desaparecido. */
    val changed: Boolean = false,
)

class PhotosViewModel(private val container: AppContainer) : ViewModel() {
    val state = MutableStateFlow(PhotosState())
    val requests = Channel<IntentSender>(Channel.CONFLATED)
    private var job: Job? = null

    /** Vive aquí y no en la pantalla: girar el móvil con el diálogo de Android abierto no puede perder qué se pidió. */
    private var asked: Pair<List<Photo>, Boolean>? = null

    /** Al volver a la pantalla la galería puede haber cambiado: se quita lo que ya no está o se compara desde cero. */
    fun refresh() {
        if (job?.isActive == true) return
        job = viewModelScope.launch {
            try {
                if (state.value.groups == null) compare() else prune(container.photos.load())
                state.update { it.copy(failed = false) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("Glaciar", "No se pudieron leer las fotos", e)
                state.update { it.copy(failed = true) }
            } finally {
                state.update { it.copy(progress = null) }
            }
        }
    }

    private suspend fun compare() {
        val photos = container.photos.load()
        state.update { it.copy(progress = 0 to 0, screenshots = photos.filter(Photo::isScreenshot).sortedBy { p -> p.takenAt }) }
        val groups = container.photos.similar(photos) { done, all -> if (done % 10 == 0) state.update { it.copy(progress = done to all) } }
        state.update { it.copy(groups = groups) }
    }

    private fun prune(now: List<Photo>) {
        val alive = now.mapTo(HashSet()) { it.id }
        state.update { s ->
            // Antes de rehacer los grupos: después ya no se sabría qué foto se iba a conservar en cada uno.
            val allowed = SimilarPhotos.sendable(s.groups.orEmpty().map { g -> g.map { it.id } }, s.selected, alive)
            s.copy(
                screenshots = now.filter(Photo::isScreenshot).sortedBy { it.takenAt }, selected = allowed, changed = s.changed || allowed.size < (s.selected intersect alive).size,
                groups = s.groups?.map { g -> g.filter { it.id in alive } }?.filter { it.size > 1 },
            )
        }
    }

    fun toggle(photo: Photo) = state.update { it.copy(selected = it.selected.flip(photo.id), changed = false) }
    fun select(photos: List<Photo>) = state.update { it.copy(selected = photos.mapTo(HashSet()) { p -> p.id }, changed = false) }

    /** Solo lo confirmado, y releyendo la galería: entre marcar y enviar puede haberse borrado la que se iba a conservar. */
    fun trash(confirmed: List<Photo>) = viewModelScope.launch(container.onError) {
        val ids = confirmed.mapTo(HashSet()) { it.id }
        val now = container.photos.load()
        state.update { it.copy(selected = it.selected intersect ids) }
        prune(now)
        val allowed = state.value.selected
        request(now.filter { it.id in allowed }, trash = true)
    }

    fun restore() = viewModelScope.launch(container.onError) { state.update { it.copy(changed = false) }; request(state.value.trashed, trash = false) }

    private suspend fun request(photos: List<Photo>, trash: Boolean) {
        val batch = photos.take(PhotosRepository.MAX_REQUEST)
        if (batch.isEmpty()) return
        val sender = container.photos.trashRequest(batch, trash)
        asked = batch to trash
        requests.send(sender)
    }

    /** Android puede preguntar y la respuesta puede ser que no: solo cuenta lo que la papelera dice después. */
    fun onAnswered() = viewModelScope.launch(container.onError) {
        val (batch, trash) = asked ?: return@launch
        asked = null
        val inTrash = container.photos.trashedIds()
        val sent = if (trash) batch.filter { it.id in inTrash } else emptyList()
        if (sent.isNotEmpty()) container.photos.recordTrashed(sent)
        state.update { s ->
            val left = (s.trashed + sent).distinctBy { it.id }.filter { it.id in inTrash }
            // Lo recuperado puede volver a formar grupo: se compara otra vez.
            s.copy(trashed = left, groups = if (!trash && left.size < s.trashed.size) null else s.groups)
        }
        job?.join()
        refresh()
    }
}

@Composable
fun PhotosScreen(container: AppContainer, onBack: () -> Unit) {
    val vm = viewModel { PhotosViewModel(container) }
    val state by vm.state.collectAsStateWithLifecycle()
    val access = rememberFilesAccess(container)
    var section by rememberSaveable { mutableIntStateOf(0) }
    var confirm by remember { mutableStateOf<List<Photo>?>(null) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { vm.onAnswered() }
    LaunchedEffect(Unit) { for (sender in vm.requests) launcher.launch(IntentSenderRequest.Builder(sender).build()) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(access.value, lifecycle) { if (access.value) lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) { vm.refresh() } }

    val shown = remember(section, state.groups, state.screenshots) { if (section == 0) state.groups.orEmpty().flatten() else state.screenshots.orEmpty() }
    val chosen = remember(shown, state.selected) { shown.filter { it.id in state.selected } }
    val trashed = state.trashed
    val result = if (state.changed) stringResource(R.string.photos_changed) else if (trashed.isEmpty()) null else pluralStringResource(R.plurals.photos_trashed, trashed.size, trashed.size, bytes(trashed.sumOf { it.bytes }))
    val selection = if (!access.value || chosen.isEmpty()) null else Selection(
        summary = pluralStringResource(R.plurals.photos_selected, chosen.size, chosen.size, bytes(chosen.sumOf { it.bytes })), action = stringResource(R.string.photos_trash_action),
        onAction = { confirm = chosen }, onClear = { vm.select(emptyList()) },
    )
    // En una pantalla ancha caben más fotos por fila sin que se hagan pequeñas.
    val columns = if (with(LocalDensity.current) { LocalWindowInfo.current.containerSize.width.toDp() } >= 600.dp) 5 else 3
    GlassList(selection = selection, result = result) {
        item("title") { BackTitle(stringResource(R.string.tool_photos), onBack) }
        if (!access.value) { item("access") { FilesAccessCard(container, access) }; return@GlassList }
        if (state.failed) { item("failed") { Failed(stringResource(R.string.photos_failed), vm::refresh) }; return@GlassList }
        item("segments") { Segments(listOf(stringResource(R.string.photos_similar), stringResource(R.string.photos_screenshots)), section, { section = it; vm.select(emptyList()) }) }
        item("hero") {
            Panel {
                val groups = state.groups
                val screenshots = state.screenshots
                val title = MaterialTheme.typography.titleLarge
                if (section == 0) {
                    if (groups != null) Text(pluralStringResource(R.plurals.photos_groups, groups.size, groups.size), style = title)
                    else Text(state.progress?.takeIf { it.second > 0 }?.let { (done, all) -> stringResource(R.string.photos_comparing, done, all) } ?: stringResource(R.string.measuring), style = title)
                } else if (screenshots == null) Text(stringResource(R.string.measuring), style = title)
                else Text(pluralStringResource(R.plurals.photos_captures, screenshots.size, screenshots.size, bytes(screenshots.sumOf { it.bytes })), style = title)
                Hint(stringResource(if (section == 0) R.string.photos_similar_text else R.string.photos_screenshots_text))
                if (shown.isNotEmpty()) {
                    Spacer(Modifier.height(14.dp))
                    if (section == 0) SoftButton(stringResource(R.string.photos_select_rest), { vm.select(state.groups.orEmpty().flatMap { it.drop(1) }) })
                    else SoftButton(stringResource(R.string.photos_select_old), { val limit = System.currentTimeMillis() - 30 * UnusedApps.DAY; vm.select(shown.filter { it.takenAt < limit }) })
                }
                ResultLine(result)
                if (trashed.isNotEmpty()) {
                    Spacer(Modifier.height(10.dp))
                    SoftButton(stringResource(R.string.photos_restore), vm::restore)
                }
            }
        }
        if (section == 0) items(state.groups.orEmpty(), key = { it.first().id }, contentType = { "group" }) { group ->
            Panel(padding = 12.dp) { group.chunked(columns).forEachIndexed { row, photos -> PhotoRow(photos, columns, state.selected, container, vm::toggle, best = row == 0) } }
        } else items(state.screenshots.orEmpty().chunked(columns), key = { it.first().id }, contentType = { "row" }) { photos -> PhotoRow(photos, columns, state.selected, container, vm::toggle, best = false) }
    }
    confirm?.let { photos ->
        Confirm(
            pluralStringResource(R.plurals.photos_confirm_title, photos.size, photos.size), stringResource(R.string.photos_confirm), stringResource(R.string.photos_confirm_action),
            onConfirm = { vm.trash(photos) }, onDismiss = { confirm = null },
        )
    }
}

@Composable
private fun PhotoRow(photos: List<Photo>, columns: Int, selected: Set<Long>, container: AppContainer, onToggle: (Photo) -> Unit, best: Boolean) =
    Row(Modifier.padding(vertical = 3.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        // Con la foto como clave: al borrar una, las demás no heredan su miniatura.
        photos.forEachIndexed { i, photo -> key(photo.id) { PhotoTile(photo, photo.id in selected, container, { onToggle(photo) }, best && i == 0, Modifier.weight(1f)) } }
        repeat(columns - photos.size) { Spacer(Modifier.weight(1f)) }
    }

/** Tocar marca; mantener pulsado abre la foto para verla bien antes de decidir. */
@Composable
private fun PhotoTile(photo: Photo, checked: Boolean, container: AppContainer, onToggle: () -> Unit, best: Boolean, modifier: Modifier) {
    val context = LocalContext.current
    var image by remember(photo.id) { mutableStateOf(container.photos.cachedThumbnail(photo.uri)) }
    LaunchedEffect(photo.id) { if (image == null) image = container.photos.thumbnail(photo.uri) }
    Box(
        modifier.aspectRatio(1f).clip(RoundedRectangle(16.dp)).background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f))
            .combinedClickable(
                role = Role.Checkbox, onClick = onToggle, onLongClickLabel = stringResource(R.string.action_open),
                onLongClick = { context.open(Intent(Intent.ACTION_VIEW).setDataAndType(photo.uri, "image/*").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)) },
            ).semantics { toggleableState = ToggleableState(checked) },
    ) {
        image?.let { Image(it, photo.name, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
        Box(Modifier.align(Alignment.TopEnd).padding(6.dp).clip(CircleShape).background(MaterialTheme.colorScheme.surface.copy(alpha = 0.8f))) { CheckDrop(checked) }
        if (best) Text(
            stringResource(R.string.photos_best),
            Modifier.align(Alignment.BottomStart).padding(6.dp).clip(CircleShape).background(MaterialTheme.colorScheme.surface.copy(alpha = 0.9f)).padding(horizontal = 8.dp, vertical = 2.dp),
            style = MaterialTheme.typography.labelMedium,
        )
    }
}
