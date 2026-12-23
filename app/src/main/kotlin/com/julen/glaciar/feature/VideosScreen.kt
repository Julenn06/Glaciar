package com.julen.glaciar.feature

import android.Manifest
import android.content.Intent
import android.content.IntentSender
import android.content.pm.PackageManager
import android.text.format.DateUtils
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.julen.glaciar.AppContainer
import com.julen.glaciar.R
import com.julen.glaciar.core.system.LightVideo
import com.julen.glaciar.core.system.Video
import com.julen.glaciar.core.system.VideoSession
import com.julen.glaciar.domain.VideoRules
import com.julen.glaciar.domain.VideoSize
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
import com.julen.glaciar.ui.component.SectionTitle
import com.julen.glaciar.ui.component.Segments
import com.julen.glaciar.ui.component.Selection
import com.julen.glaciar.ui.component.SoftButton
import com.julen.glaciar.ui.component.bytes
import com.julen.glaciar.ui.component.flip
import com.julen.glaciar.ui.glass.Panel
import com.kyant.shapes.RoundedRectangle
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class VideosState(
    /** Null = todavía mirando cada archivo. */
    val videos: List<Video>? = null,
    /** Originales cuya copia ligera ya existe. */
    val paired: List<LightVideo> = emptyList(),
    val unreadable: Int = 0,
    val progress: Pair<Int, Int> = 0 to 0,
    val failed: Boolean = false,
    val size: VideoSize = VideoSize.ORIGINAL,
    val selected: Set<Long> = emptySet(),
    /** Originales que se pueden quitar ya, mientras se pregunta. */
    val ready: List<LightVideo>? = null,
    /** Los que se quedan porque les falta la copia. */
    val orphans: Int = 0,
    /** Originales de otras veces que Android confirma que están en la papelera. Los de esta van en la sesión. */
    val replaced: List<LightVideo>? = null,
)

class VideosViewModel(private val container: AppContainer) : ViewModel() {
    val state = MutableStateFlow(VideosState())
    val session = container.compressor.session
    val requests = Channel<IntentSender>(Channel.CONFLATED)
    private var asked: List<LightVideo> = emptyList()
    /** Aquí y no en la pantalla: girar el móvil con la pregunta de Android abierta la perdería. */
    private var waiting: List<Video> = emptyList()
    private var job: Job? = null

    fun refresh() {
        if (job?.isActive == true || session.value?.running == true) return
        job = read({ state.update { it.copy(failed = true) } }) {
            val (videos, paired, unreadable) = container.videos.load { done, all -> if (done % 5 == 0) state.update { it.copy(progress = done to all) } }
            val alive = videos.mapTo(HashSet()) { it.id }
            state.update { it.copy(videos = videos, paired = paired, unreadable = unreadable, failed = false, selected = it.selected intersect alive) }
        }
    }

    fun setSize(size: VideoSize) = state.update { it.copy(size = size, selected = emptySet()) }
    fun toggle(video: Video) = state.update { it.copy(selected = it.selected.flip(video.id)) }
    fun select(ids: Set<Long>) = state.update { it.copy(selected = ids) }

    fun prepare(videos: List<Video>) { waiting = videos }

    fun compress() = viewModelScope.launch(container.onError) {
        val videos = waiting.ifEmpty { return@launch }
        waiting = emptyList()
        state.update { it.copy(selected = emptySet(), replaced = null) }
        container.compressor.start(videos, state.value.size)
    }

    fun stop() = container.compressor.stop()
    fun forget() { container.compressor.forget(); state.update { it.copy(replaced = null) }; refresh() }

    /** Se vuelve a mirar que cada copia siga entera: si se ha borrado, su original es ya el único vídeo que queda. */
    fun askToTrash(videos: List<LightVideo>) = viewModelScope.launch(container.onError) {
        val ready = container.videos.replaceable(videos)
        if (ready.isEmpty()) setReplaced(emptyList()) else state.update { it.copy(ready = ready, orphans = videos.size - ready.size) }
    }

    /** El de la sesión sobrevive a la pantalla: al volver a entrar no puede ofrecer lo que ya está en la papelera. */
    private fun setReplaced(videos: List<LightVideo>) = if (session.value != null) container.compressor.markReplaced(videos) else state.update { it.copy(replaced = videos) }

    fun dismissTrash() = state.update { it.copy(ready = null) }

    fun trash(confirmed: List<LightVideo>) = viewModelScope.launch(container.onError) {
        val ready = container.videos.replaceable(confirmed)
        if (ready.isEmpty()) { setReplaced(emptyList()); return@launch }
        val sender = container.videos.trashRequest(ready)
        asked = ready
        requests.send(sender)
    }

    /** Android puede preguntar y la respuesta puede ser que no: cuenta lo que dice la papelera. */
    fun onAnswered() = viewModelScope.launch(container.onError) {
        val batch = asked
        asked = emptyList()
        if (batch.isEmpty()) return@launch
        val trashed = container.videos.trashedIds()
        val gone = batch.filter { it.original.id in trashed }
        if (gone.isNotEmpty()) container.videos.recordReplaced(gone)
        setReplaced(gone)
        refresh()
    }
}

@Composable
fun VideosScreen(container: AppContainer, onBack: () -> Unit) {
    val vm = viewModel { VideosViewModel(container) }
    val state by vm.state.collectAsStateWithLifecycle()
    val session by vm.session.collectAsStateWithLifecycle()
    val access = rememberFilesAccess(container)
    var confirm by remember { mutableStateOf<List<Video>?>(null) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { vm.onAnswered() }
    val context = LocalContext.current
    // Se comprime igual si no se concede: solo se pierde el lugar, y el aviso ya lo dice.
    val place = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { vm.compress() }
    fun knowsPlace() = context.checkSelfPermission(Manifest.permission.ACCESS_MEDIA_LOCATION) == PackageManager.PERMISSION_GRANTED
    LaunchedEffect(Unit) { for (sender in vm.requests) launcher.launch(IntentSenderRequest.Builder(sender).build()) }
    // También al volver de la galería, donde se puede haber borrado algo.
    LifecycleResumeEffect(access.value) { if (access.value) vm.refresh(); onPauseOrDispose { } }

    val candidates = remember(state.videos, state.size) { state.videos.orEmpty().filter { VideoRules.isCandidate(it.facts, state.size) && container.videos.canEncode(it.facts, state.size) } }
    val chosen = remember(candidates, state.selected) { candidates.filter { it.id in state.selected } }
    fun saving(list: List<Video>) = list.sumOf { it.facts.bytes - VideoRules.estimatedBytes(it.facts, state.size) }
    val selection = if (!access.value || session != null || chosen.isEmpty()) null else Selection(
        summary = pluralStringResource(R.plurals.videos_selected, chosen.size, chosen.size, bytes(saving(chosen))), action = stringResource(R.string.videos_compress),
        onAction = { confirm = chosen }, onClear = { vm.select(emptySet()) }, all = { vm.select(candidates.mapTo(HashSet()) { it.id }) }.takeIf { chosen.size < candidates.size },
    )
    GlassList(selection = selection) {
        item("title") { BackTitle(stringResource(R.string.tool_videos), onBack) }
        if (!access.value) { item("access") { FilesAccessCard(container, access) }; return@GlassList }
        session?.let { s ->
            if (s.running) item("working") { Working(s, vm::stop) } else {
                item("finished") { Finished(s, { vm.askToTrash(s.done) }, vm::forget) }
                if (s.done.isNotEmpty()) item("done-title") { SectionTitle(stringResource(R.string.videos_done)) }
                items(s.done, key = { "done:${it.original.id}" }, contentType = { "video" }) { v -> Replaceable(v, container) }
                if (s.kept.isNotEmpty()) item("kept-title") { SectionTitle(stringResource(R.string.videos_kept)) }
                items(s.kept, key = { "kept:${it.video.id}" }, contentType = { "video" }) { (video, reason) -> VideoRow(video, container, stringResource(reason)) }
            }
            return@GlassList
        }
        if (state.failed) { item("failed") { Failed(stringResource(R.string.videos_failed), vm::refresh) }; return@GlassList }
        val (done, all) = state.progress
        if (state.videos == null) { item("loading") { Loading(if (all > 0) stringResource(R.string.videos_checking, done, all) else stringResource(R.string.measuring)) }; return@GlassList }
        item("size") { Segments(VideoSize.entries.map { stringResource(it.title) }, state.size.ordinal, { vm.setSize(VideoSize.entries[it]) }) }
        item("hero") {
            Panel {
                if (candidates.isEmpty()) Hint(stringResource(R.string.videos_none)) else {
                    Hint(stringResource(R.string.videos_could_free))
                    RollingBytes(saving(candidates), MaterialTheme.typography.displaySmall)
                    Hint(pluralStringResource(R.plurals.videos_candidates, candidates.size, candidates.size))
                }
                Spacer(Modifier.height(8.dp))
                Hint(stringResource(R.string.videos_text))
                if (state.unreadable > 0) Hint(pluralStringResource(R.plurals.videos_unreadable, state.unreadable, state.unreadable))
                ResultLine(replacedText(state.replaced))
            }
        }
        if (state.paired.isNotEmpty()) item("paired") {
            Panel {
                Text(pluralStringResource(R.plurals.videos_paired, state.paired.size, state.paired.size), style = MaterialTheme.typography.titleMedium)
                Hint(stringResource(R.string.videos_paired_text, bytes(state.paired.sumOf { it.original.facts.bytes })))
                Spacer(Modifier.height(12.dp))
                SoftButton(stringResource(R.string.videos_trash_action), { vm.askToTrash(state.paired) }, Modifier.fillMaxWidth())
            }
        }
        items(state.paired, key = { "pair:${it.original.id}" }, contentType = { "video" }) { v -> Replaceable(v, container) }
        if (state.paired.isNotEmpty() && candidates.isNotEmpty()) item("candidates-title") { SectionTitle(stringResource(R.string.videos_candidates_title)) }
        items(candidates, key = { it.id }, contentType = { "video" }) { video ->
            VideoRow(video, container, stringResource(R.string.videos_estimate, bytes(VideoRules.estimatedBytes(video.facts, state.size))), checked = video.id in state.selected) { vm.toggle(video) }
        }
    }
    confirm?.let { list ->
        Confirm(
            pluralStringResource(R.plurals.videos_confirm_title, list.size, list.size), stringResource(R.string.videos_confirm) + if (knowsPlace()) "" else "\n\n" + stringResource(R.string.videos_confirm_place), stringResource(R.string.videos_compress),
            onConfirm = { vm.prepare(list); if (knowsPlace()) vm.compress() else place.launch(Manifest.permission.ACCESS_MEDIA_LOCATION) }, onDismiss = { confirm = null },
        )
    }
    state.ready?.let { ready ->
        val orphans = state.orphans
        Confirm(
            pluralStringResource(R.plurals.videos_trash_title, ready.size, ready.size),
            stringResource(R.string.videos_trash_text) + if (orphans > 0) "\n\n" + pluralStringResource(R.plurals.videos_trash_orphans, orphans, orphans) else "",
            stringResource(R.string.photos_confirm_action), onConfirm = { vm.trash(ready) }, onDismiss = vm::dismissTrash,
        )
    }
}

@Composable
private fun Working(session: VideoSession, onStop: () -> Unit) = Panel {
    Text(stringResource(R.string.videos_working, session.position.coerceAtLeast(1), session.total), style = MaterialTheme.typography.titleLarge)
    Hint(session.name)
    Spacer(Modifier.height(14.dp))
    LevelTube(session.percent / 100f)
    Spacer(Modifier.height(10.dp))
    Hint(stringResource(R.string.videos_working_text))
    Spacer(Modifier.height(14.dp))
    SoftButton(stringResource(R.string.videos_stop), onStop, Modifier.fillMaxWidth(), enabled = session.stop == null)
}

@Composable
private fun Finished(session: VideoSession, onTrash: () -> Unit, onClose: () -> Unit) = Panel {
    val replaced = session.replaced
    session.stop?.let { Text(stringResource(it.message), color = MaterialTheme.colorScheme.tertiary, style = MaterialTheme.typography.bodyMedium); Spacer(Modifier.height(8.dp)) }
    if (session.done.isEmpty()) Text(stringResource(R.string.videos_nothing), style = MaterialTheme.typography.titleLarge) else {
        RollingBytes(session.savedBytes, MaterialTheme.typography.displaySmall)
        Hint(pluralStringResource(R.plurals.videos_smaller, session.done.size, session.done.size))
        Spacer(Modifier.height(8.dp))
        if (replaced.isNullOrEmpty()) Hint(stringResource(R.string.videos_originals))
        ResultLine(replacedText(replaced))
        if (replaced.isNullOrEmpty()) { Spacer(Modifier.height(14.dp)); GlassButton(stringResource(R.string.videos_trash_action), onTrash, Modifier.fillMaxWidth()) }
    }
    Spacer(Modifier.height(10.dp))
    SoftButton(stringResource(R.string.videos_close), onClose, Modifier.fillMaxWidth())
}

@Composable
private fun replacedText(replaced: List<LightVideo>?): String? =
    replaced?.let { if (it.isEmpty()) stringResource(R.string.videos_not_replaced) else pluralStringResource(R.plurals.videos_replaced, it.size, it.size) }

@Composable
private fun Replaceable(video: LightVideo, container: AppContainer) =
    VideoRow(video.original, container, stringResource(R.string.videos_before_after, bytes(video.original.facts.bytes), bytes(video.copyBytes)), copy = video)

/** Tocar marca y mantener pulsado reproduce; con el trabajo hecho, tocar reproduce la copia, que es la que hay que juzgar. */
@Composable
private fun VideoRow(video: Video, container: AppContainer, note: String, checked: Boolean? = null, copy: LightVideo? = null, onToggle: (() -> Unit)? = null) {
    val context = LocalContext.current
    fun play(uri: android.net.Uri) = context.open(Intent(Intent.ACTION_VIEW).setDataAndType(uri, "video/*").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
    val facts = video.facts
    ListRow(
        video.name, stringResource(R.string.videos_facts, facts.shortSide, DateUtils.formatElapsedTime(facts.durationMs / 1000)) + "\n" + note, leading = { VideoThumbnail(video, container, 56.dp) },
        value = if (copy == null) bytes(facts.bytes) else null, checked = checked, onLongClick = (stringResource(R.string.action_open) to { play(video.uri) }).takeIf { onToggle != null },
        onClick = onToggle ?: { play(copy?.uri ?: video.uri) },
    )
}

@Composable
private fun VideoThumbnail(video: Video, container: AppContainer, side: Dp) {
    var image by remember(video.id) { mutableStateOf(container.photos.cachedThumbnail(video.uri)) }
    LaunchedEffect(video.id) { if (image == null) image = container.photos.thumbnail(video.uri) }
    Box(Modifier.size(side).clip(RoundedRectangle(14.dp)).background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f))) {
        image?.let { Image(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
    }
}

private val VideoSize.title get() = when (this) {
    VideoSize.ORIGINAL -> R.string.videos_size_original
    VideoSize.FULL_HD -> R.string.videos_size_full_hd
    VideoSize.HD -> R.string.videos_size_hd
}
