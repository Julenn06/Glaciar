package com.julen.glaciar.feature

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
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
import androidx.lifecycle.viewmodel.compose.viewModel
import com.julen.glaciar.AppContainer
import com.julen.glaciar.R
import com.julen.glaciar.core.system.ChatFile
import com.julen.glaciar.core.system.CleanResult
import com.julen.glaciar.domain.ChatMedia
import com.julen.glaciar.domain.JunkFile
import com.julen.glaciar.domain.JunkKind
import com.julen.glaciar.domain.UnusedApps
import com.julen.glaciar.ui.component.Confirm
import com.julen.glaciar.ui.component.Failed
import com.julen.glaciar.ui.component.GlassList
import com.julen.glaciar.ui.component.Hint
import com.julen.glaciar.ui.component.ListRow
import com.julen.glaciar.ui.component.Loading
import com.julen.glaciar.ui.component.ResultLine
import com.julen.glaciar.ui.component.RollingBytes
import com.julen.glaciar.ui.component.Segments
import com.julen.glaciar.ui.component.Selection
import com.julen.glaciar.ui.component.bytes
import com.julen.glaciar.ui.component.flip
import com.julen.glaciar.ui.glass.Panel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class ChatsState(
    val files: List<ChatFile>? = null,
    val age: Int = 0,
    val selected: Set<ChatMedia> = emptySet(),
    val deleting: Boolean = false,
    val result: CleanResult? = null,
    val failed: Boolean = false,
) {
    /** Lo que entra en el filtro de antigüedad elegido. */
    fun shown(now: Long): List<ChatFile> = files.orEmpty().filter { now - it.file.modifiedAt >= AGES[age] * UnusedApps.DAY }

    companion object { val AGES = listOf(0L, 30L, 180L) }
}

class ChatsViewModel(private val container: AppContainer) : ViewModel() {
    val state = MutableStateFlow(ChatsState())

    fun load() { read({ state.update { it.copy(failed = it.files == null) } }) { val files = container.files.chats(); state.update { it.copy(files = files, failed = false) } } }
    fun setAge(age: Int) = state.update { it.copy(age = age, selected = emptySet(), result = null) }
    fun toggle(kind: ChatMedia) = state.update { it.copy(selected = it.selected.flip(kind))
    }
    fun select(kinds: Set<ChatMedia>) = state.update { it.copy(selected = kinds) }

    fun delete(targets: List<ChatFile>) {
        if (state.value.deleting || targets.isEmpty()) return
        state.update { it.copy(deleting = true, result = null) }
        container.scope.launch {
            try {
                val done = container.files.delete(targets.map { JunkFile(it.file, JunkKind.LARGE, preselected = false) })
                container.monitor.spaceChanged()
                state.update { s -> s.copy(result = done.result, selected = emptySet(), files = s.files?.filter { it.file.path !in done.paths }) }
            } finally {
                state.update { it.copy(deleting = false) }
            }
        }
    }
}

@Composable
fun ChatsScreen(container: AppContainer, onBack: () -> Unit) {
    val vm = viewModel { ChatsViewModel(container) }
    val state by vm.state.collectAsStateWithLifecycle()
    val access = rememberFilesAccess(container)
    var confirm by remember { mutableStateOf(false) }
    LaunchedEffect(access.value) { if (access.value) vm.load() }
    val shown = remember(state.files, state.age) { state.shown(System.currentTimeMillis()) }
    val chosen = remember(shown, state.selected) { shown.filter { it.kind in state.selected } }

    val kinds = remember(shown) { shown.groupBy { it.kind }.entries.sortedByDescending { e -> e.value.sumOf { it.file.size } } }
    val result = state.result?.let { filesText(it) }
    val selection = if (!access.value || chosen.isEmpty()) null else Selection(
        summary = pluralStringResource(R.plurals.files_selected_n, chosen.size, chosen.size, bytes(chosen.sumOf { it.file.size })), action = stringResource(R.string.delete),
        onAction = { confirm = true }, onClear = { vm.select(emptySet()) }, all = { vm.select(kinds.map { it.key }.toSet()) }.takeIf { state.selected.size < kinds.size }, busy = state.deleting, danger = true,
    )
    GlassList(selection = selection, result = result) {
        item("title") { BackTitle(stringResource(R.string.tool_chats), onBack) }
        if (!access.value) { item("access") { FilesAccessCard(container, access) }; return@GlassList }
        if (state.failed) { item("failed") { Failed(stringResource(R.string.storage_failed), vm::load) }; return@GlassList }
        val files = state.files ?: run { item("loading") { Loading(stringResource(R.string.chats_loading)) }; return@GlassList }
        if (files.isEmpty()) { item("empty") { Hint(stringResource(R.string.chats_empty), Modifier.padding(8.dp)); ResultLine(result, Modifier.padding(8.dp)) }; return@GlassList }
        item("age") { Segments(listOf(stringResource(R.string.chats_all), stringResource(R.string.chats_month), stringResource(R.string.chats_half_year)), state.age, vm::setAge) }
        item("hero") {
            Panel {
                Hint(stringResource(R.string.chats_total))
                RollingBytes(shown.sumOf { it.file.size }, MaterialTheme.typography.displaySmall)
                Spacer(Modifier.height(6.dp))
                Hint(stringResource(R.string.chats_text))
                ResultLine(result)
            }
        }
        items(kinds, key = { it.key }, contentType = { "kind" }) { (kind, list) ->
            ListRow(
                stringResource(kind.title), pluralStringResource(R.plurals.files_count, list.size, list.size),
                leading = { Icon(kind.icon, null, tint = MaterialTheme.colorScheme.primary) }, value = bytes(list.sumOf { it.file.size }),
                checked = kind in state.selected, onClick = { vm.toggle(kind) },
            )
        }
    }
    if (confirm) Confirm(
        pluralStringResource(R.plurals.files_confirm_title, chosen.size, chosen.size), stringResource(R.string.chats_confirm, bytes(chosen.sumOf { it.file.size })) + "\n\n" + biggest(chosen.map { it.file }), stringResource(R.string.delete),
        onConfirm = { vm.delete(chosen) }, onDismiss = { confirm = false }, danger = true,
    )
}

private val ChatMedia.title get() = when (this) {
    ChatMedia.VIDEOS -> R.string.category_videos
    ChatMedia.IMAGES -> R.string.category_photos
    ChatMedia.VOICE -> R.string.chats_voice
    ChatMedia.AUDIO -> R.string.category_audio
    ChatMedia.DOCUMENTS -> R.string.category_documents
    ChatMedia.GIFS -> R.string.chats_gifs
    ChatMedia.STICKERS -> R.string.chats_stickers
    ChatMedia.STATUSES -> R.string.chats_statuses
}

private val ChatMedia.icon get() = when (this) {
    ChatMedia.VIDEOS, ChatMedia.GIFS -> Icons.Rounded.Movie
    ChatMedia.IMAGES, ChatMedia.STICKERS, ChatMedia.STATUSES -> Icons.Rounded.Image
    ChatMedia.VOICE -> Icons.Rounded.Mic
    ChatMedia.AUDIO -> Icons.Rounded.MusicNote
    ChatMedia.DOCUMENTS -> Icons.Rounded.Description
}
