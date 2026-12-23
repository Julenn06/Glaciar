package com.julen.glaciar.feature

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BatteryChargingFull
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.material.icons.rounded.DonutLarge
import androidx.compose.material.icons.rounded.FolderOff
import androidx.compose.material.icons.rounded.Forum
import androidx.compose.material.icons.rounded.NetworkCheck
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.PrivacyTip
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.SportsEsports
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.julen.glaciar.AppContainer
import com.julen.glaciar.R
import com.julen.glaciar.ui.component.Hint
import com.julen.glaciar.ui.component.SectionTitle
import com.julen.glaciar.ui.glass.Panel

/** El nombre se guarda en la pila de navegación: no renombrar. */
enum class Tool(val icon: ImageVector, @StringRes val title: Int, @StringRes val text: Int) {
    BATTERY(Icons.Rounded.BatteryChargingFull, R.string.tool_battery, R.string.tool_battery_text),
    STORAGE(Icons.Rounded.DonutLarge, R.string.tool_storage, R.string.tool_storage_text),
    PHOTOS(Icons.Rounded.PhotoLibrary, R.string.tool_photos, R.string.tool_photos_text),
    CHATS(Icons.Rounded.Forum, R.string.tool_chats, R.string.tool_chats_text),
    LEFTOVERS(Icons.Rounded.FolderOff, R.string.tool_leftovers, R.string.tool_leftovers_text),
    PRIVACY(Icons.Rounded.PrivacyTip, R.string.tool_privacy, R.string.tool_privacy_text),
    NETWORK(Icons.Rounded.NetworkCheck, R.string.tool_network, R.string.tool_network_text),
    STRESS(Icons.Rounded.Speed, R.string.tool_stress, R.string.tool_stress_text),
    GAMES(Icons.Rounded.SportsEsports, R.string.tool_games, R.string.tool_games_text),
    BACKGROUND(Icons.Rounded.Bedtime, R.string.tool_background, R.string.tool_background_text),
}

@Composable
fun ToolGrid(onOpen: (Tool) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        SectionTitle(stringResource(R.string.tools))
        Tool.entries.chunked(2).forEach { pair ->
            Row(Modifier.height(IntrinsicSize.Max), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                pair.forEach { tool ->
                    Panel(Modifier.weight(1f).fillMaxHeight(), padding = 18.dp, onClick = { onOpen(tool) }) {
                        Icon(tool.icon, null, tint = MaterialTheme.colorScheme.primary)
                        Spacer(Modifier.height(12.dp))
                        Text(stringResource(tool.title), style = MaterialTheme.typography.titleMedium)
                        Hint(stringResource(tool.text))
                    }
                }
                if (pair.size == 1) Spacer(Modifier.weight(1f))
            }
        }
    }
}

@Composable
fun ToolScreen(tool: Tool, container: AppContainer, onBack: () -> Unit) = when (tool) {
    Tool.BATTERY -> BatteryScreen(container, onBack)
    Tool.STORAGE -> StorageScreen(container, onBack)
    Tool.PHOTOS -> PhotosScreen(container, onBack)
    Tool.CHATS -> ChatsScreen(container, onBack)
    Tool.LEFTOVERS -> LeftoversScreen(container, onBack)
    Tool.PRIVACY -> PrivacyScreen(container, onBack)
    Tool.NETWORK -> NetworkScreen(container, onBack)
    Tool.STRESS -> StressScreen(container, onBack)
    Tool.GAMES -> GamesScreen(container, onBack)
    Tool.BACKGROUND -> BackgroundScreen(container, onBack)
}
