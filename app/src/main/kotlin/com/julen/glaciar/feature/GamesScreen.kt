package com.julen.glaciar.feature

import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.julen.glaciar.AppContainer
import com.julen.glaciar.R
import com.julen.glaciar.core.system.Game
import com.julen.glaciar.domain.GameProfile
import com.julen.glaciar.domain.GameReading
import com.julen.glaciar.ui.component.AppIcon
import com.julen.glaciar.ui.component.Failed
import com.julen.glaciar.ui.component.GlassList
import com.julen.glaciar.ui.component.GlassSheet
import com.julen.glaciar.ui.component.Hint
import com.julen.glaciar.ui.component.ListRow
import com.julen.glaciar.ui.component.Loading
import com.julen.glaciar.ui.component.ResultLine
import com.julen.glaciar.ui.glass.Panel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class GamesState(val games: List<Game>? = null, val busy: String? = null, val last: Pair<String, Boolean>? = null, val failed: Boolean = false)

class GamesViewModel(private val container: AppContainer) : ViewModel() {
    val state = MutableStateFlow(GamesState())

    fun refresh() { read({ state.update { it.copy(failed = it.games == null) } }) { val games = container.games.load(); state.update { it.copy(games = games, failed = false) } } }

    fun set(game: Game, profile: GameProfile?) {
        if (state.value.busy != null) return
        state.update { it.copy(busy = game.app.packageName, last = null) }
        container.scope.launch {
            try {
                val ok = container.games.set(game.app, profile)
                val games = container.games.load()
                state.update { it.copy(games = games, last = game.app.label to ok) }
            } finally {
                state.update { it.copy(busy = null) }
            }
        }
    }
}

@Composable
fun GamesScreen(container: AppContainer, onBack: () -> Unit) {
    val vm = viewModel { GamesViewModel(container) }
    val state by vm.state.collectAsStateWithLifecycle()
    val access = rememberAccess(container)
    var open by remember { mutableStateOf<Game?>(null) }
    WhenVisible(access) { vm.refresh() }

    val result = state.last?.let { (label, ok) -> stringResource(if (ok) R.string.game_done else R.string.game_failed, label) }
    GlassList(result = result) {
        item("title") { BackTitle(stringResource(R.string.tool_games), onBack) }
        if (access != Access.READY) { item("access") { AccessCard(container, access) }; return@GlassList }
        item("hero") {
            Panel {
                Text(stringResource(R.string.games_title), style = MaterialTheme.typography.titleLarge)
                Hint(stringResource(R.string.games_text), Modifier.padding(top = 6.dp))
                ResultLine(result)
            }
        }
        item("cap") { GameCapCard(container) }
        if (state.failed) { item("failed") { Failed(stringResource(R.string.games_unreadable), vm::refresh) }; return@GlassList }
        val games = state.games ?: run { item("loading") { Loading(stringResource(R.string.games_loading)) }; return@GlassList }
        if (games.isEmpty()) item("empty") { Hint(stringResource(R.string.games_none), Modifier.padding(8.dp)) }
        items(games, key = { it.app.packageName }, contentType = { "game" }) { game ->
            ListRow(
                game.app.label, stringResource(if (state.busy == game.app.packageName) R.string.game_applying else game.reading.title),
                leading = { AppIcon(game.app.packageName, container.apps) }, onClick = if (state.busy == null && game.reading != null) { { open = game } } else null,
            )
        }
    }
    open?.let { game ->
        GlassSheet({ open = null }) { close ->
            Text(game.app.label, Modifier.padding(start = 4.dp, bottom = 4.dp), style = MaterialTheme.typography.titleLarge)
            if (game.reading?.custom == true && game.reading.profile == null) Hint(stringResource(R.string.game_other_text), Modifier.padding(horizontal = 4.dp))
            (listOf(null) + GameProfile.entries).forEach { profile ->
                val target = GameReading(profile != null, profile)
                ListRow(stringResource(target.title), stringResource(profile.text), checked = game.reading == target, single = true, onClick = { close { if (game.reading != target) vm.set(game, profile) } })
            }
        }
    }
}

private val GameReading?.title get() = when {
    this == null -> R.string.game_unread
    !custom -> R.string.game_factory
    else -> when (profile) {
        GameProfile.SHARP -> R.string.game_sharp
        GameProfile.COOL -> R.string.game_cool
        GameProfile.SAVER -> R.string.game_saver
        null -> R.string.game_other
    }
}

private val GameProfile?.text get() = when (this) {
    null -> R.string.game_factory_text
    GameProfile.SHARP -> R.string.game_sharp_text
    GameProfile.COOL -> R.string.game_cool_text
    GameProfile.SAVER -> R.string.game_saver_text
}
