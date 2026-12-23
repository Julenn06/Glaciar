package com.julen.glaciar.feature

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.MusicNote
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
import com.julen.glaciar.core.system.ChatFile
import com.julen.glaciar.core.system.CleanResult
import com.julen.glaciar.domain.ChatMedia
import com.julen.glaciar.domain.JunkFile
import com.julen.glaciar.domain.JunkKind
import com.julen.glaciar.domain.UnusedApps
import com.julen.glaciar.ui.component.Confirm
import com.julen.glaciar.ui.component.GlassButton
import com.julen.glaciar.ui.component.Hint
import com.julen.glaciar.ui.component.ListRow
import com.julen.glaciar.ui.component.LocalScreenPadding
import com.julen.glaciar.ui.component.ResultLine
import com.julen.glaciar.ui.component.RollingBytes
import com.julen.glaciar.ui.component.Segments
import com.julen.glaciar.ui.component.bytes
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
) {
    /** Lo que entra en el filtro de antigüedad elegido. */
    fun shown(now: Long): List<ChatFile> = files.orEmpty().filter { now - it.file.modifiedAt >= AGES[age] * UnusedApps.DAY }

    companion object { val AGES = listOf(0L, 30L, 180L) }
}

class ChatsViewModel(private val container: AppContainer) : ViewModel() {
    val state = MutableStateFlow(ChatsState())

    fun load() = viewModelScope.launch(container.onError) { val files = container.files.chats(); state.update { it.copy(files = files) } }
    fun setAge(age: Int) = state.update { it.copy(age = age, selected = emptySet(), result = null) }
    fun toggle(kind: ChatMedia) = state.update { it.copy(selected = if (kind in it.selected) it.selected - kind else it.selected + kind) }

    fun delete(targets: List<ChatFile>) {
        if (state.value.deleting || targets.isEmpty()) return
        state.update { it.copy(deleting = true, result = null) }
        container.scope.launch {
            try {
                val done = container.files.delete(targets.map { JunkFile(it.file, JunkKind.LARGE, preselected = false) })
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

    LazyColumn(contentPadding = LocalScreenPadding.current, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item("title") { BackTitle(stringResource(R.string.tool_chats), onBack) }
        if (!access.value) { item("access") { FilesAccessCard(container, access) }; return@LazyColumn }
        val files = state.files ?: return@LazyColumn
        if (files.isEmpty()) { item("empty") { Hint(stringResource(R.string.chats_empty), Modifier.padding(8.dp)); ResultLine(state.result?.let { filesResult(it) }, Modifier.padding(8.dp)) }; return@LazyColumn }
        item("age") { Segments(listOf(stringResource(R.string.chats_all), stringResource(R.string.chats_month), stringResource(R.string.chats_half_year)), state.age, vm::setAge) }
        item("hero") {
            Panel {
                Hint(stringResource(if (chosen.isEmpty()) R.string.chats_total else R.string.files_selected))
                RollingBytes((chosen.ifEmpty { shown }).sumOf { it.file.size }, MaterialTheme.typography.displaySmall)
                Spacer(Modifier.height(6.dp))
                Hint(stringResource(R.string.chats_text))
                ResultLine(state.result?.let { filesResult(it) })
                Spacer(Modifier.height(16.dp))
                GlassButton(stringResource(R.string.delete), { confirm = true }, Modifier.fillMaxWidth(), enabled = chosen.isNotEmpty(), busy = state.deleting)
            }
        }
        val kinds = shown.groupBy { it.kind }.entries.sortedByDescending { e -> e.value.sumOf { it.file.size } }
        items(kinds, key = { it.key }, contentType = { "kind" }) { (kind, list) ->
            ListRow(
                stringResource(kind.title), pluralStringResource(R.plurals.files_count, list.size, list.size),
                leading = { Icon(kind.icon, null, tint = MaterialTheme.colorScheme.primary) }, value = bytes(list.sumOf { it.file.size }),
                checked = kind in state.selected, onClick = { vm.toggle(kind) },
            )
        }
    }
    if (confirm) Confirm(
        pluralStringResource(R.plurals.files_confirm_title, chosen.size, chosen.size), stringResource(R.string.chats_confirm, bytes(chosen.sumOf { it.file.size })), stringResource(R.string.delete),
        onConfirm = { vm.delete(chosen) }, onDismiss = { confirm = false }, danger = true,
    )
}

@Composable
private fun filesResult(result: CleanResult): String = pluralStringResource(R.plurals.result_files, result.count, result.count, bytes(result.freedBytes))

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
