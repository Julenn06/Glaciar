package com.julen.glaciar.feature

import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AcUnit
import androidx.compose.material.icons.rounded.AutoFixHigh
import androidx.compose.material.icons.rounded.CleaningServices
import androidx.compose.material.icons.rounded.GridView
import androidx.compose.material.icons.rounded.WaterDrop
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.runtime.rememberNavBackStack
import androidx.navigation3.ui.NavDisplay
import com.julen.glaciar.AppContainer
import com.julen.glaciar.R
import com.julen.glaciar.core.data.Prefs
import com.julen.glaciar.domain.HeatLevel
import com.julen.glaciar.ui.component.LocalScreenPadding
import com.julen.glaciar.ui.glass.BarHeight
import com.julen.glaciar.ui.glass.BarItem
import com.julen.glaciar.ui.glass.GlassBar
import com.julen.glaciar.ui.glass.IceBackground
import com.julen.glaciar.ui.glass.LocalIceBackdrop
import com.julen.glaciar.ui.theme.GlaciarTheme
import com.julen.glaciar.ui.theme.LocalDarkTheme
import com.julen.glaciar.ui.theme.icePalette
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import kotlinx.serialization.Serializable

@Serializable data object MainRoute : NavKey
@Serializable data object SettingsRoute : NavKey
@Serializable data object HistoryRoute : NavKey
@Serializable data object CompatibilityRoute : NavKey
@Serializable data class ToolRoute(val tool: Tool) : NavKey

const val TAB_HOME = 0
const val TAB_CLEAN = 1
const val TAB_APPS = 2
const val TAB_COOL = 3
const val TAB_TUNE = 4

@Composable
fun Root(container: AppContainer) {
    val prefs by container.preferences.flow.collectAsStateWithLifecycle(Prefs())
    GlaciarTheme(prefs.theme) {
        val dark = LocalDarkTheme.current
        val activity = LocalActivity.current as? ComponentActivity
        LaunchedEffect(dark) {
            val transparent = android.graphics.Color.TRANSPARENT
            val bars = if (dark) SystemBarStyle.dark(transparent) else SystemBarStyle.light(transparent, transparent)
            activity?.enableEdgeToEdge(bars, bars)
        }
        CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onBackground) { Shell(container, prefs) }
    }
}

@Composable
private fun Shell(container: AppContainer, prefs: Prefs) {
    val stats by container.monitor.stats.collectAsStateWithLifecycle()
    val backStack = rememberNavBackStack(MainRoute)
    var tab by rememberSaveable { mutableIntStateOf(TAB_HOME) }
    val onMain = backStack.lastOrNull() == MainRoute
    val heroVisible = onMain && (tab == TAB_HOME || tab == TAB_COOL)
    // El fondo se detiene si el móvil está caliente, en ahorro de batería o si no se está viendo.
    val alive = prefs.livingBackground && heroVisible && stats?.powerSave == false && stats?.thermalStatus == 0

    val ice = rememberLayerBackdrop()
    val content = rememberLayerBackdrop()
    val direction = LocalLayoutDirection.current
    val safe = WindowInsets.safeDrawing.asPaddingValues()
    val bottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()

    fun padding(extra: androidx.compose.ui.unit.Dp) = PaddingValues(
        start = 20.dp + safe.calculateStartPadding(direction), end = 20.dp + safe.calculateEndPadding(direction),
        top = safe.calculateTopPadding() + 8.dp, bottom = bottom + extra,
    )

    Box(Modifier.fillMaxSize()) {
        Box(Modifier.fillMaxSize().layerBackdrop(content)) {
            IceBackground(
                palette = icePalette(HeatLevel.of(stats?.batteryTemperature), LocalDarkTheme.current),
                strength = if (heroVisible) 1f else 0.42f,
                alive = alive,
                modifier = Modifier.layerBackdrop(ice),
            )
            CompositionLocalProvider(LocalIceBackdrop provides ice) {
                NavDisplay(
                    backStack = backStack,
                    onBack = { backStack.removeLastOrNull() },
                    entryProvider = entryProvider {
                        entry<MainRoute> {
                            CompositionLocalProvider(LocalScreenPadding provides padding(BarHeight + 28.dp)) {
                                Tabs(container, tab, { tab = it }, openSettings = { backStack.add(SettingsRoute) }, openHistory = { backStack.add(HistoryRoute) }, openTool = { backStack.add(ToolRoute(it)) })
                            }
                        }
                        entry<ToolRoute> { route ->
                            CompositionLocalProvider(LocalScreenPadding provides padding(24.dp)) { ToolScreen(route.tool, container, onBack = { backStack.removeLastOrNull() }) }
                        }
                        entry<SettingsRoute> {
                            CompositionLocalProvider(LocalScreenPadding provides padding(24.dp)) {
                                SettingsScreen(container, prefs, onBack = { backStack.removeLastOrNull() }, openHistory = { backStack.add(HistoryRoute) }, openCompatibility = { backStack.add(CompatibilityRoute) })
                            }
                        }
                        entry<CompatibilityRoute> {
                            CompositionLocalProvider(LocalScreenPadding provides padding(24.dp)) { CompatibilityScreen(container, onBack = { backStack.removeLastOrNull() }) }
                        }
                        entry<HistoryRoute> {
                            CompositionLocalProvider(LocalScreenPadding provides padding(24.dp)) { HistoryScreen(container, onBack = { backStack.removeLastOrNull() }) }
                        }
                    },
                )
            }
            // Velos: el contenido se disuelve antes de llegar a la barra de estado y al cristal de la barra inferior.
            val deep = MaterialTheme.colorScheme.background
            Box(
                Modifier.fillMaxWidth().height(safe.calculateTopPadding() + 6.dp)
                    .background(Brush.verticalGradient(0f to deep.copy(alpha = 0.7f), 0.7f to deep.copy(alpha = 0.45f), 1f to deep.copy(alpha = 0f))),
            )
            if (onMain) {
                Box(
                    Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(bottom + BarHeight + 34.dp).background(
                        Brush.verticalGradient(0f to deep.copy(alpha = 0f), 0.55f to deep.copy(alpha = 0.72f), 1f to deep.copy(alpha = 0.94f)),
                    ),
                )
            }
        }
        if (onMain) {
            GlassBar(
                items = listOf(
                    BarItem(stringResource(R.string.tab_home), Icons.Rounded.WaterDrop),
                    BarItem(stringResource(R.string.tab_clean), Icons.Rounded.CleaningServices),
                    BarItem(stringResource(R.string.tab_apps), Icons.Rounded.GridView),
                    BarItem(stringResource(R.string.tab_cool), Icons.Rounded.AcUnit),
                    BarItem(stringResource(R.string.tab_tune), Icons.Rounded.AutoFixHigh),
                ),
                selected = tab,
                onSelect = { tab = it },
                backdrop = content,
                modifier = Modifier.align(Alignment.BottomCenter).padding(start = 16.dp, end = 16.dp, bottom = bottom + 10.dp).widthIn(max = 520.dp),
            )
        }
    }
}

@Composable
private fun Tabs(container: AppContainer, tab: Int, onTab: (Int) -> Unit, openSettings: () -> Unit, openHistory: () -> Unit, openTool: (Tool) -> Unit) {
    BackHandler(tab != TAB_HOME) { onTab(TAB_HOME) }
    val states = rememberSaveableStateHolder()
    AnimatedContent(
        tab,
        transitionSpec = { (fadeIn(tween(220, 60)) + scaleIn(tween(260, 40), 0.985f)) togetherWith fadeOut(tween(110)) },
        label = "tabs",
    ) { current ->
        states.SaveableStateProvider(current) {
            when (current) {
                TAB_HOME -> HomeScreen(container, onTab, openSettings, openHistory, openTool)
                TAB_CLEAN -> CleanScreen(container)
                TAB_APPS -> AppsScreen(container)
                TAB_COOL -> CoolScreen(container)
                else -> TuneScreen(container)
            }
        }
    }
}
