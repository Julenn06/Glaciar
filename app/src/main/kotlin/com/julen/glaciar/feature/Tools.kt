package com.julen.glaciar.feature

import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AspectRatio
import androidx.compose.material.icons.rounded.BatteryChargingFull
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.DonutLarge
import androidx.compose.material.icons.rounded.FolderOff
import androidx.compose.material.icons.rounded.Forum
import androidx.compose.material.icons.rounded.NetworkCheck
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.PrivacyTip
import androidx.compose.material.icons.rounded.RocketLaunch
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.SportsEsports
import androidx.compose.material.icons.rounded.Style
import androidx.compose.material.icons.rounded.TravelExplore
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.VideoSettings
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.julen.glaciar.AppContainer
import com.julen.glaciar.R
import com.julen.glaciar.ui.component.FitText
import com.julen.glaciar.ui.component.SectionTitle
import com.julen.glaciar.ui.glass.Panel
import com.kyant.shapes.RoundedRectangle

enum class ToolGroup(@StringRes val title: Int) { DEEP(R.string.group_deep), SPACE(R.string.group_space), ENERGY(R.string.group_energy), CONTROL(R.string.group_control), POWER(R.string.group_power), SYSTEM(R.string.tool_screens) }

/** El nombre se guarda en la pila de navegación: no renombrar. */
enum class Tool(val group: ToolGroup, val icon: ImageVector, @StringRes val title: Int, @StringRes val text: Int) {
    HIDDEN(ToolGroup.DEEP, Icons.Rounded.Tune, R.string.tool_hidden, R.string.tool_hidden_text),
    SCREENS(ToolGroup.SYSTEM, Icons.Rounded.TravelExplore, R.string.tool_screens, R.string.tool_screens_text),
    DISPLAY(ToolGroup.DEEP, Icons.Rounded.AspectRatio, R.string.tool_display, R.string.tool_display_text),
    STORAGE(ToolGroup.SPACE, Icons.Rounded.DonutLarge, R.string.tool_storage, R.string.tool_storage_text),
    PHOTOS(ToolGroup.SPACE, Icons.Rounded.PhotoLibrary, R.string.tool_photos, R.string.tool_photos_text),
    REVIEW(ToolGroup.SPACE, Icons.Rounded.Style, R.string.tool_review, R.string.tool_review_text),
    VIDEOS(ToolGroup.SPACE, Icons.Rounded.VideoSettings, R.string.tool_videos, R.string.tool_videos_text),
    CHATS(ToolGroup.SPACE, Icons.Rounded.Forum, R.string.tool_chats, R.string.tool_chats_text),
    LEFTOVERS(ToolGroup.SPACE, Icons.Rounded.FolderOff, R.string.tool_leftovers, R.string.tool_leftovers_text),
    BATTERY(ToolGroup.ENERGY, Icons.Rounded.BatteryChargingFull, R.string.tool_battery, R.string.tool_battery_text),
    BACKGROUND(ToolGroup.ENERGY, Icons.Rounded.Bedtime, R.string.tool_background, R.string.tool_background_text),
    CHARGERS(ToolGroup.ENERGY, Icons.Rounded.Bolt, R.string.tool_chargers, R.string.tool_chargers_text),
    NOTICES(ToolGroup.CONTROL, Icons.Rounded.NotificationsActive, R.string.tool_notices, R.string.tool_notices_text),
    FIREWALL(ToolGroup.CONTROL, Icons.Rounded.CloudOff, R.string.tool_firewall, R.string.tool_firewall_text),
    PRIVACY(ToolGroup.CONTROL, Icons.Rounded.PrivacyTip, R.string.tool_privacy, R.string.tool_privacy_text),
    NETWORK(ToolGroup.CONTROL, Icons.Rounded.NetworkCheck, R.string.tool_network, R.string.tool_network_text),
    STARTUP(ToolGroup.POWER, Icons.Rounded.RocketLaunch, R.string.tool_startup, R.string.tool_startup_text),
    STRESS(ToolGroup.POWER, Icons.Rounded.Speed, R.string.tool_stress, R.string.tool_stress_text),
    GAMES(ToolGroup.POWER, Icons.Rounded.SportsEsports, R.string.tool_games, R.string.tool_games_text),
}

@Composable
fun ToolGrid(onOpen: (Tool) -> Unit) = Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
    // Lo que solo abre pantallas del sistema no va en la portada: está al final de Mejoras.
    (ToolGroup.entries - ToolGroup.SYSTEM).forEach { group ->
        SectionTitle(stringResource(group.title))
        Tool.entries.filter { it.group == group }.chunked(2).forEach { pair ->
            Row(Modifier.height(IntrinsicSize.Max), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                pair.forEach { Tile(it, Modifier.weight(1f).fillMaxHeight()) { onOpen(it) } }
                if (pair.size == 1) Spacer(Modifier.weight(1f))
            }
        }
    }
}

/** Solo icono y nombre: qué hace cada una lo explica su pantalla, y TalkBack lo dice aquí. */
@Composable
private fun Tile(tool: Tool, modifier: Modifier, onClick: () -> Unit) {
    val title = stringResource(tool.title)
    val spoken = title + ". " + stringResource(tool.text)
    Panel(modifier.semantics(mergeDescendants = true) { contentDescription = spoken }, padding = 14.dp, onClick = onClick) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            ToolIcon(tool)
            FitText(title, MaterialTheme.typography.titleSmall, Modifier.weight(1f))
        }
    }
}

@Composable
internal fun ToolIcon(tool: Tool) = Box(Modifier.size(40.dp).background(MaterialTheme.colorScheme.primary.copy(alpha = 0.16f), RoundedRectangle(13.dp)), Alignment.Center) {
    Icon(tool.icon, null, Modifier.size(22.dp), tint = MaterialTheme.colorScheme.primary)
}

@Composable
fun ToolScreen(tool: Tool, container: AppContainer, onBack: () -> Unit) = when (tool) {
    Tool.HIDDEN -> HiddenScreen(container, onBack)
    Tool.SCREENS -> ScreensScreen(container, onBack)
    Tool.DISPLAY -> DisplayScreen(container, onBack)
    Tool.BATTERY -> BatteryScreen(container, onBack)
    Tool.STORAGE -> StorageScreen(container, onBack)
    Tool.PHOTOS -> PhotosScreen(container, onBack)
    Tool.REVIEW -> ReviewScreen(container, onBack)
    Tool.VIDEOS -> VideosScreen(container, onBack)
    Tool.CHATS -> ChatsScreen(container, onBack)
    Tool.LEFTOVERS -> LeftoversScreen(container, onBack)
    Tool.PRIVACY -> PrivacyScreen(container, onBack)
    Tool.NETWORK -> NetworkScreen(container, onBack)
    Tool.FIREWALL -> FirewallScreen(container, onBack)
    Tool.NOTICES -> NoticesScreen(container, onBack)
    Tool.CHARGERS -> ChargersScreen(container, onBack)
    Tool.STARTUP -> StartupScreen(container, onBack)
    Tool.STRESS -> StressScreen(container, onBack)
    Tool.GAMES -> GamesScreen(container, onBack)
    Tool.BACKGROUND -> BackgroundScreen(container, onBack)
}
