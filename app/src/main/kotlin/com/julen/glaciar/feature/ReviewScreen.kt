package com.julen.glaciar.feature

import android.content.Intent
import android.content.IntentSender
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CalendarMonth
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.julen.glaciar.AppContainer
import com.julen.glaciar.R
import com.julen.glaciar.core.system.Photo
import com.julen.glaciar.core.system.PhotosRepository
import com.julen.glaciar.domain.ReviewDeck
import com.julen.glaciar.domain.ReviewItem
import com.julen.glaciar.domain.ReviewMonth
import com.julen.glaciar.domain.ReviewRules
import com.julen.glaciar.domain.Seen
import com.julen.glaciar.ui.component.Failed
import com.julen.glaciar.ui.component.GlassButton
import com.julen.glaciar.ui.component.GlassList
import com.julen.glaciar.ui.component.Hint
import com.julen.glaciar.ui.component.LevelTube
import com.julen.glaciar.ui.component.ListRow
import com.julen.glaciar.ui.component.Loading
import com.julen.glaciar.ui.component.ResultLine
import com.julen.glaciar.ui.component.SoftButton
import com.julen.glaciar.ui.component.ago
import com.julen.glaciar.ui.component.bytes
import com.julen.glaciar.ui.glass.Panel
import com.kyant.shapes.RoundedRectangle
import java.time.Instant
import java.time.YearMonth
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlin.math.abs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Cuántas y cuánto ocupan las que Android confirma que están en la papelera, y cuántas se han quedado fuera. */
data class Sent(val count: Int, val bytes: Long, val missed: Int)

data class ReviewState(
    val months: List<ReviewMonth>? = null,
    val failed: Boolean = false,
    /** Mes abierto. */
    val key: String? = null,
    val deck: ReviewDeck? = null,
    /** Se ha dejado de pasar fotos y toca decidir qué hacer con las descartadas. */
    val summary: Boolean = false,
    /** Con el envío en marcha no se puede cambiar de idea: Android ya tiene la lista. */
    val sending: Boolean = false,
    val sent: Sent? = null,
    val rejected: Boolean = false,
)

class ReviewViewModel(private val container: AppContainer) : ViewModel() {
    val state = MutableStateFlow(ReviewState())
    val requests = Channel<IntentSender>(Channel.CONFLATED)
    private var photos: Map<Long, Photo> = emptyMap()
    private var asked: List<Photo> = emptyList()
    private var lastId = 0L

    fun photo(item: ReviewItem): Photo? = photos[item.id]

    fun refresh() {
        // Con un mes a medias no se recarga: cambiaría las fotos debajo de lo ya decidido.
        if (state.value.deck != null) return
        read({ state.update { it.copy(failed = true) } }) {
            val all = container.photos.load().associateBy { it.id }
            val seen = container.preferences.reviewed()
            val zone = ZoneId.systemDefault()
            val months = withContext(Dispatchers.Default) {
                ReviewRules.months(all.values.map { ReviewItem(it.id, it.takenAt, it.bytes) }, seen) { YearMonth.from(Instant.ofEpochMilli(it).atZone(zone)).toString() }
            }
            // Mientras se leían se puede haber abierto un mes: cambiarle las fotos ahora lo dejaría a medias.
            if (state.value.deck != null) return@read
            photos = all
            lastId = all.keys.maxOrNull() ?: 0
            state.update { it.copy(months = months, failed = false) }
        }
    }

    /** Un mes ya terminado se puede volver a repasar entero. */
    fun open(month: ReviewMonth) = state.update { it.copy(key = month.key, deck = ReviewDeck(month.left.ifEmpty { month.items }), summary = false, sent = null, rejected = false) }

    fun decide(keep: Boolean) = state.update { s -> val deck = s.deck?.decide(keep); s.copy(deck = deck, summary = deck != null && deck.current == null) }
    fun undo() = state.update { it.copy(deck = it.deck?.undo(), summary = false) }

    /** Del resumen al mazo sin perder nada; con todas vistas, a la última, que es la única a la que se puede volver. */
    fun resume() = if (state.value.deck?.current == null) undo() else state.update { it.copy(summary = false) }

    /** Salir del mazo: si hay descartadas, primero se pregunta qué hacer con ellas. */
    fun leave() {
        val s = state.value
        if (s.sending) return
        if (!s.summary && s.deck?.dropped?.isNotEmpty() == true) state.update { it.copy(summary = true) } else close(sent = false)
    }

    private fun close(sent: Boolean) {
        val s = state.value
        val until = s.deck?.seenUntil(sent)
        val seen = until?.let { Seen(it, lastId) }
        state.update { it.copy(key = null, deck = null, summary = false, sending = false) }
        viewModelScope.launch(container.onError) {
            if (seen != null && s.key != null) container.preferences.setReviewed(s.key, seen)
            refresh()
        }
    }

    fun trash() {
        if (state.value.sending) return
        state.update { it.copy(sending = true, rejected = false) }
        viewModelScope.launch(container.onError) {
            var asking = false
            try { asking = ask() } finally { if (!asking) state.update { it.copy(sending = false) } }
        }
    }

    /** @return si Android tiene ya la petición y falta su respuesta. */
    private suspend fun ask(): Boolean {
        val dropped = state.value.deck?.dropped.orEmpty().mapTo(HashSet()) { it.id }
        val batch = container.photos.load().filter { it.id in dropped }.take(PhotosRepository.MAX_REQUEST)
        // Alguien las ha borrado ya desde la galería: no queda nada que enviar.
        if (batch.isEmpty()) { close(sent = true); return false }
        val sender = container.photos.trashRequest(batch, trash = true)
        asked = batch
        requests.send(sender)
        return true
    }

    fun onAnswered() = viewModelScope.launch(container.onError) {
        val batch = asked
        asked = emptyList()
        if (batch.isEmpty()) return@launch
        try {
            val trashed = container.photos.trashedIds()
            val gone = batch.filter { it.id in trashed }
            if (gone.isEmpty()) { state.update { it.copy(rejected = true) }; return@launch }
            container.photos.recordTrashed(gone)
            // Puede faltar alguna porque ya no existía o porque pasaba del máximo por petición: esas vuelven a salir.
            val missed = state.value.deck?.dropped.orEmpty().size - gone.size
            state.update { it.copy(sent = Sent(gone.size, gone.sumOf { p -> p.bytes }, missed)) }
            close(sent = missed == 0)
        } finally {
            state.update { it.copy(sending = false) }
        }
    }
}

@Composable
fun ReviewScreen(container: AppContainer, onBack: () -> Unit) {
    val vm = viewModel { ReviewViewModel(container) }
    val state by vm.state.collectAsStateWithLifecycle()
    val access = rememberFilesAccess(container)
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { vm.onAnswered() }
    LaunchedEffect(Unit) { for (sender in vm.requests) launcher.launch(IntentSenderRequest.Builder(sender).build()) }
    // También al volver de la galería, donde se puede haber borrado algo.
    LifecycleResumeEffect(access.value) { if (access.value) vm.refresh(); onPauseOrDispose { } }
    BackHandler(state.deck != null) { vm.leave() }

    val deck = state.deck
    val month = DateTimeFormatter.ofPattern("LLLL yyyy")
    fun name(key: String) = YearMonth.parse(key).format(month).replaceFirstChar(Char::uppercase)
    GlassList {
        item("title") { BackTitle(state.key?.let(::name) ?: stringResource(R.string.tool_review), if (deck != null) vm::leave else onBack) }
        if (!access.value) { item("access") { FilesAccessCard(container, access) }; return@GlassList }
        if (deck != null) {
            if (state.summary) item("summary") { Summary(deck, state.rejected, state.sending, vm) } else item("deck") { Deck(deck, vm, container, Modifier.fillParentMaxHeight(0.58f)) }
            return@GlassList
        }
        if (state.failed) { item("failed") { Failed(stringResource(R.string.photos_failed), vm::refresh) }; return@GlassList }
        val months = state.months
        if (months == null) { item("loading") { Loading(stringResource(R.string.measuring)) }; return@GlassList }
        item("hero") {
            Panel {
                Hint(stringResource(if (months.isEmpty()) R.string.review_empty else R.string.review_text))
                ResultLine(state.sent?.let { pluralStringResource(R.plurals.photos_trashed, it.count, it.count, bytes(it.bytes)) })
                state.sent?.missed?.takeIf { it > 0 }?.let { Hint(pluralStringResource(R.plurals.review_missed, it, it)) }
            }
        }
        items(months, key = { it.key }, contentType = { "month" }) { m ->
            val note = when {
                m.left.isEmpty() -> stringResource(R.string.review_done)
                m.left.size < m.items.size -> pluralStringResource(R.plurals.review_left, m.left.size, m.left.size)
                else -> pluralStringResource(R.plurals.review_photos, m.items.size, m.items.size)
            }
            ListRow(name(m.key), note, leading = { Icon(Icons.Rounded.CalendarMonth, null, tint = MaterialTheme.colorScheme.primary) }, value = bytes(m.items.sumOf { it.bytes }), onClick = { vm.open(m) })
        }
    }
}

@Composable
private fun Summary(deck: ReviewDeck, rejected: Boolean, sending: Boolean, vm: ReviewViewModel) = Panel {
    val dropped = deck.dropped
    val left = deck.items.size - deck.decisions.size
    if (dropped.isEmpty()) {
        Text(stringResource(R.string.review_all_kept), style = MaterialTheme.typography.titleLarge)
        Spacer(Modifier.height(14.dp))
        GlassButton(stringResource(R.string.review_finish), vm::leave, Modifier.fillMaxWidth())
    } else {
        Text(pluralStringResource(R.plurals.photos_selected, dropped.size, dropped.size, bytes(dropped.sumOf { it.bytes })), style = MaterialTheme.typography.titleLarge)
        Hint(stringResource(R.string.photos_confirm))
        if (rejected) ResultLine(stringResource(R.string.review_rejected))
        Spacer(Modifier.height(14.dp))
        GlassButton(stringResource(R.string.photos_trash_action), vm::trash, Modifier.fillMaxWidth(), busy = sending)
        Spacer(Modifier.height(10.dp))
        SoftButton(stringResource(R.string.review_discard), vm::leave, Modifier.fillMaxWidth(), enabled = !sending)
    }
    Spacer(Modifier.height(10.dp))
    SoftButton(if (left > 0) pluralStringResource(R.plurals.review_continue, left, left) else stringResource(R.string.review_undo), vm::resume, Modifier.fillMaxWidth(), enabled = !sending)
}

/** La foto sigue al dedo y sale por el lado que se elige; los botones hacen lo mismo sin gestos. */
@Composable
private fun Deck(deck: ReviewDeck, vm: ReviewViewModel, container: AppContainer, modifier: Modifier) = Column(horizontalAlignment = Alignment.CenterHorizontally) {
    val item = deck.current ?: return@Column
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val shift = remember(item.id) { Animatable(0f) }
    var width by remember { mutableFloatStateOf(1f) }
    var leaving by remember(item.id) { mutableStateOf(false) }
    fun leave(keep: Boolean) {
        // Un segundo toque durante la salida decidiría también sobre la foto siguiente, que aún no se ha visto.
        if (leaving) return
        leaving = true
        scope.launch { shift.animateTo((if (keep) 1.2f else -1.2f) * width, spring(stiffness = 900f)); vm.decide(keep) }
    }
    val haptics = LocalHapticFeedback.current
    val drag = rememberDraggableState { delta ->
        if (leaving) return@rememberDraggableState
        val before = abs(shift.value) > width * DECIDED
        scope.launch {
            shift.snapTo(shift.value + delta)
            // El dedo nota el punto en que soltar ya decide, sin tener que mirar.
            if (before != abs(shift.value) > width * DECIDED) haptics.performHapticFeedback(HapticFeedbackType.GestureThresholdActivate)
        }
    }
    LevelTube(deck.decisions.size / deck.items.size.toFloat())
    Hint(stringResource(R.string.review_position, deck.decisions.size + 1, deck.items.size), Modifier.padding(vertical = 8.dp))
    Box(modifier.fillMaxWidth().onSizeChanged { width = it.width.toFloat().coerceAtLeast(1f) }, Alignment.Center) {
        // La siguiente ya está debajo y cargada, y al pasar delante es la misma tarjeta: no se vuelve a leer del disco.
        listOfNotNull(deck.items.getOrNull(deck.decisions.size + 1), item).forEach { shown ->
            val photo = vm.photo(shown)
            // Sin saltos (continue, return@key): con ellos el compilador de Compose genera código que D8 no puede leer.
            key(shown.id) {
                if (photo != null) Card(
                    photo, container,
                    if (shown.id != item.id) Modifier.graphicsLayer { val p = (abs(shift.value) / width).coerceIn(0f, 1f); scaleX = 0.94f + 0.06f * p; scaleY = scaleX; alpha = 0.35f + 0.65f * p }
                    else Modifier.graphicsLayer { translationX = shift.value; rotationZ = shift.value / width * 8f }
                        .draggable(drag, Orientation.Horizontal, enabled = !leaving, onDragStopped = { speed ->
                            if (abs(shift.value) > width * DECIDED || (abs(speed) > 1_800f && speed * shift.value > 0)) leave(keep = shift.value > 0) else scope.launch { shift.animateTo(0f) }
                        })
                        .clickable(onClickLabel = stringResource(R.string.action_open)) { context.open(Intent(Intent.ACTION_VIEW).setDataAndType(photo.uri, "image/*").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)) },
                )
            }
        }
        Verdict(stringResource(R.string.review_keep), MaterialTheme.colorScheme.primary, Modifier.align(Alignment.TopStart)) { shift.value / (width * DECIDED) }
        Verdict(stringResource(R.string.review_drop), MaterialTheme.colorScheme.error, Modifier.align(Alignment.TopEnd)) { -shift.value / (width * DECIDED) }
    }
    vm.photo(item)?.let { Text("${ago(it.takenAt)} · ${bytes(it.bytes)}", Modifier.padding(top = 10.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center) }
    Spacer(Modifier.height(12.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        SoftButton(stringResource(R.string.review_drop), { leave(false) }, Modifier.weight(1f), danger = true)
        SoftButton(stringResource(R.string.review_undo), vm::undo, Modifier.weight(1f), enabled = deck.decisions.isNotEmpty() && !leaving)
        SoftButton(stringResource(R.string.review_keep), { leave(true) }, Modifier.weight(1f))
    }
    Hint(stringResource(R.string.review_hint), Modifier.padding(top = 10.dp))
}

/** Fracción del ancho a partir de la cual soltar la foto ya decide. */
private const val DECIDED = 0.28f

/** Lo que pasará al soltar. Se lee al dibujar: arrastrar no recompone nada. */
@Composable
private fun Verdict(text: String, color: Color, modifier: Modifier, strength: () -> Float) = Text(
    text, modifier.padding(18.dp).graphicsLayer { alpha = strength().coerceIn(0f, 1f) }.clip(RoundedRectangle(18.dp)).background(color).padding(horizontal = 16.dp, vertical = 8.dp).clearAndSetSemantics { },
    color = MaterialTheme.colorScheme.surface, style = MaterialTheme.typography.titleMedium,
)

@Composable
private fun Card(photo: Photo, container: AppContainer, modifier: Modifier) {
    // La miniatura entra al momento y la buena la sustituye en cuanto está.
    var image by remember(photo.id) { mutableStateOf<ImageBitmap?>(container.photos.cachedThumbnail(photo.uri)) }
    LaunchedEffect(photo.id) {
        if (image == null) image = container.photos.thumbnail(photo.uri)
        container.photos.picture(photo.uri)?.let { image = it }
    }
    Box(modifier.fillMaxSize().clip(RoundedRectangle(28.dp)).background(MaterialTheme.colorScheme.surfaceContainerHigh)) {
        image?.let { Image(it, photo.name, Modifier.fillMaxSize(), contentScale = ContentScale.Fit) }
    }
}
