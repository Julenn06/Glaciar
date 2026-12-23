package com.julen.glaciar.feature

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.spring
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.julen.glaciar.AppContainer
import com.julen.glaciar.R
import com.julen.glaciar.core.system.DeviceStats
import com.julen.glaciar.core.system.TuneUpPlan
import com.julen.glaciar.core.system.TuneUpResult
import com.julen.glaciar.core.system.TuneUpStep
import com.julen.glaciar.core.update.UpdateState
import com.julen.glaciar.domain.HeatLevel
import com.julen.glaciar.ui.component.GlassButton
import com.julen.glaciar.ui.component.GlassIconButton
import com.julen.glaciar.ui.component.Hint
import com.julen.glaciar.ui.component.LevelTube
import com.julen.glaciar.ui.component.ListRow
import com.julen.glaciar.ui.component.LocalScreenPadding
import com.julen.glaciar.ui.component.RollingBytes
import com.julen.glaciar.ui.component.bytes
import com.julen.glaciar.ui.glass.LocalIceBackdrop
import com.julen.glaciar.ui.glass.Panel
import com.julen.glaciar.ui.glass.glassRim
import com.julen.glaciar.ui.glass.glassTint
import com.julen.glaciar.ui.glass.liquidGlass
import com.julen.glaciar.ui.theme.LocalReducedMotion
import com.julen.glaciar.ui.theme.tabular
import com.kyant.shapes.RoundedRectangle
import kotlin.math.abs
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class HomeState(
    val analyzing: Boolean = false,
    val plan: TuneUpPlan? = null,
    val running: TuneUpStep? = null,
    val result: TuneUpResult? = null,
)

class HomeViewModel(private val container: AppContainer) : ViewModel() {
    val state = MutableStateFlow(HomeState())

    fun analyze() {
        if (state.value.analyzing || state.value.running != null) return
        state.update { it.copy(analyzing = true, result = null) }
        viewModelScope.launch(container.onError) {
            try {
                val plan = container.optimizer.plan()
                state.update { it.copy(plan = plan) }
            } finally {
                state.update { it.copy(analyzing = false) }
            }
        }
    }

    fun run(steps: Set<TuneUpStep>) {
        val plan = state.value.plan ?: return
        if (state.value.running != null || steps.isEmpty()) return
        state.update { it.copy(running = steps.first(), result = null) }
        // En el ámbito del contenedor: salir de la pantalla no puede dejar la puesta a punto a medias.
        container.scope.launch {
            try {
                val result = container.optimizer.run(plan, steps) { step -> state.update { it.copy(running = step) } }
                val next = container.optimizer.plan()
                state.update { it.copy(result = result, plan = next) }
            } finally {
                state.update { it.copy(running = null) }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(container: AppContainer, onTab: (Int) -> Unit, openSettings: () -> Unit, openHistory: () -> Unit, openTool: (Tool) -> Unit) {
    val vm = viewModel { HomeViewModel(container) }
    val state by vm.state.collectAsStateWithLifecycle()
    val stats by container.monitor.stats.collectAsStateWithLifecycle()
    val update by container.updater.state.collectAsStateWithLifecycle()
    val freed by remember { container.dao.freedStorage() }.collectAsStateWithLifecycle(0L)
    val access = rememberAccess(container)
    var sheet by remember { mutableStateOf(false) }
    WhenVisible(access) { vm.analyze() }

    LazyColumn(contentPadding = LocalScreenPadding.current, verticalArrangement = Arrangement.spacedBy(14.dp)) {
        item("bar") {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.app_name), Modifier.weight(1f), style = MaterialTheme.typography.headlineMedium)
                GlassIconButton(
                    Icons.Rounded.Settings,
                    stringResource(if (update is UpdateState.Available) R.string.settings_with_update else R.string.settings),
                    openSettings, badge = update is UpdateState.Available,
                )
            }
        }
        item("drop") { Drop(stats, Modifier.fillMaxWidth().padding(vertical = 14.dp)) }
        if (access != Access.READY) item("access") { AccessCard(container, access) }
        else item("tune") { TuneCard(state, onOpen = { sheet = true }, onAnalyze = vm::analyze) }
        item("metrics") { Metrics(stats, onTab) }
        item("tools") { ToolGrid(openTool) }
        if (freed > 0) item("freed") {
            Panel(onClick = openHistory, padding = 18.dp) {
                Hint(stringResource(R.string.home_freed_total))
                RollingBytes(freed, MaterialTheme.typography.headlineSmall)
            }
        }
    }

    val plan = state.plan
    if (sheet && plan != null) {
        ModalBottomSheet(
            onDismissRequest = { sheet = false },
            shape = RoundedRectangle(36.dp),
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        ) { TuneSheet(plan) { steps -> sheet = false; vm.run(steps) } }
    }
}

/** La gota: temperatura real de la batería dentro de una lente que refracta el hielo. Se puede arrastrar y estirar. */
@Composable
private fun Drop(stats: DeviceStats?, modifier: Modifier = Modifier) {
    val temperature = stats?.batteryTemperature
    val scope = rememberCoroutineScope()
    val offset = remember { Animatable(Offset.Zero, Offset.VectorConverter) }
    val reduced = LocalReducedMotion.current
    val mood = stringResource(
        when {
            temperature == null -> R.string.heat_unknown
            else -> when (HeatLevel.of(temperature)) {
                HeatLevel.COLD -> R.string.heat_cold
                HeatLevel.NORMAL -> R.string.heat_normal
                HeatLevel.WARM -> R.string.heat_warm
                HeatLevel.HOT -> R.string.heat_hot
            }
        },
    )
    val value = temperature?.let { stringResource(R.string.degrees, it) } ?: "—"
    val spoken = stringResource(R.string.drop_description, value, mood)
    Box(modifier, contentAlignment = Alignment.Center) {
        Column(
            Modifier
                .graphicsLayer {
                    val o = offset.value
                    translationX = o.x; translationY = o.y
                    // Se estira hacia donde se tira y adelgaza en el otro eje, conservando el volumen.
                    val sx = 1f + (abs(o.x) - abs(o.y)) / (size.width * 5f)
                    scaleX = sx; scaleY = 1f / sx
                }
                .then(
                    if (reduced) Modifier else Modifier.pointerInput(Unit) {
                        detectDragGestures(
                            onDragEnd = { scope.launch { offset.animateTo(Offset.Zero, spring(0.32f, 260f)) } },
                            onDragCancel = { scope.launch { offset.animateTo(Offset.Zero, spring(0.32f, 260f)) } },
                        ) { change, drag ->
                            change.consume()
                            // Resistencia creciente: la gota nunca se despega.
                            val pull = 1f / (1f + offset.value.getDistance() / 120f)
                            scope.launch { offset.snapTo(offset.value + drag * pull) }
                        }
                    },
                )
                .size(236.dp)
                .liquidGlass(LocalIceBackdrop.current, CircleShape, tint = glassTint(0.16f), blurRadius = 3.dp, refraction = 44.dp, prism = true)
                .border(1.dp, glassRim(), CircleShape)
                .clearAndSetSemantics { contentDescription = spoken },
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Text(
                buildAnnotatedString {
                    append(value.substringBefore(' '))
                    withStyle(SpanStyle(fontSize = 0.46.em)) { append(' ' + value.substringAfter(' ', "")) }
                },
                style = MaterialTheme.typography.displayMedium.tabular, maxLines = 1,
            )
            Text(mood, Modifier.padding(horizontal = 28.dp), style = MaterialTheme.typography.titleSmall, textAlign = TextAlign.Center)
        }
    }
}

@Composable
private fun TuneCard(state: HomeState, onOpen: () -> Unit, onAnalyze: () -> Unit) {
    Panel {
        AnimatedContent(Triple(state.running, state.result, state.plan), label = "tune") { (running, result, plan) ->
            Column {
                when {
                    running != null -> {
                        Text(stringResource(R.string.tune_running), style = MaterialTheme.typography.titleLarge)
                        Hint(stringResource(when (running) { TuneUpStep.CACHE -> R.string.step_cache_running; TuneUpStep.MEMORY -> R.string.step_memory_running; TuneUpStep.TWEAKS -> R.string.step_tweaks_running }))
                    }
                    result != null -> {
                        Text(stringResource(R.string.tune_done), style = MaterialTheme.typography.titleLarge)
                        result.cache?.let { Hint(if (it.ok) stringResource(R.string.result_cache, bytes(it.freedBytes)) else stringResource(R.string.result_cache_failed)) }
                        result.memory?.let { Hint(if (it.ok) pluralStringResource(R.plurals.result_memory, it.count, it.count, bytes(it.freedBytes)) else stringResource(R.string.result_memory_failed)) }
                        result.tweaks?.let { Hint(pluralStringResource(R.plurals.result_tweaks, it, it)) }
                    }
                    plan == null -> {
                        Text(stringResource(if (state.analyzing) R.string.tune_analyzing else R.string.tune_title), style = MaterialTheme.typography.titleLarge)
                        Hint(stringResource(R.string.tune_analyzing_text))
                    }
                    !plan.hasWork -> {
                        Text(stringResource(R.string.tune_nothing), style = MaterialTheme.typography.titleLarge)
                        Hint(stringResource(R.string.tune_nothing_text))
                    }
                    else -> {
                        Text(stringResource(R.string.tune_title), style = MaterialTheme.typography.titleLarge)
                        Hint(stringResource(R.string.tune_cache_line, bytes(plan.cacheBytes)))
                        if (plan.closable.isNotEmpty()) Hint(pluralStringResource(R.plurals.tune_memory_line, plan.closable.size, plan.closable.size, bytes(plan.closableBytes)))
                        if (plan.tweaks.isNotEmpty()) Hint(pluralStringResource(R.plurals.tune_tweaks_line, plan.tweaks.size, plan.tweaks.size))
                    }
                }
            }
        }
        Spacer(Modifier.height(16.dp))
        val ready = state.plan?.hasWork == true
        GlassButton(
            text = stringResource(if (ready) R.string.tune_action else R.string.tune_again),
            onClick = if (ready) onOpen else onAnalyze,
            modifier = Modifier.fillMaxWidth(),
            icon = Icons.Rounded.AutoAwesome,
            busy = state.running != null || state.analyzing,
        )
    }
}

/** Enseña exactamente qué se va a hacer y deja quitar pasos antes de empezar. */
@Composable
private fun TuneSheet(plan: TuneUpPlan, onRun: (Set<TuneUpStep>) -> Unit) {
    val available = remember(plan) {
        buildSet {
            if (plan.cacheBytes > 0) add(TuneUpStep.CACHE)
            if (plan.closable.isNotEmpty()) add(TuneUpStep.MEMORY)
            if (plan.tweaks.isNotEmpty()) add(TuneUpStep.TWEAKS)
        }
    }
    var chosen by remember(plan) { mutableStateOf(if (plan.cacheBytes < TuneUpPlan.MIN_CACHE) available - TuneUpStep.CACHE else available) }
    fun toggle(step: TuneUpStep) { chosen = if (step in chosen) chosen - step else chosen + step }
    Column(Modifier.padding(start = 20.dp, end = 20.dp, bottom = 28.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(stringResource(R.string.sheet_title), Modifier.padding(8.dp), style = MaterialTheme.typography.headlineSmall)
        if (TuneUpStep.CACHE in available) ListRow(stringResource(R.string.step_cache), stringResource(R.string.step_cache_text), value = bytes(plan.cacheBytes), checked = TuneUpStep.CACHE in chosen, onClick = { toggle(TuneUpStep.CACHE) })
        if (TuneUpStep.MEMORY in available) ListRow(stringResource(R.string.step_memory), plan.closable.take(4).joinToString { it.label } + if (plan.closable.size > 4) "…" else "", value = bytes(plan.closableBytes), checked = TuneUpStep.MEMORY in chosen, onClick = { toggle(TuneUpStep.MEMORY) })
        if (TuneUpStep.TWEAKS in available) {
            val names = plan.tweaks.map { stringResource(it.id.title) }
            ListRow(stringResource(R.string.step_tweaks), names.joinToString(), checked = TuneUpStep.TWEAKS in chosen, onClick = { toggle(TuneUpStep.TWEAKS) })
        }
        Spacer(Modifier.height(10.dp))
        GlassButton(stringResource(R.string.sheet_run), { onRun(chosen) }, Modifier.fillMaxWidth(), enabled = chosen.isNotEmpty())
    }
}

@Composable
private fun Metrics(stats: DeviceStats?, onTab: (Int) -> Unit) {
    if (stats == null) return
    Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        val used = stats.memoryTotal - stats.memoryAvailable
        Metric(stringResource(R.string.metric_memory), stringResource(R.string.metric_free, bytes(stats.memoryAvailable)), used.toFloat() / stats.memoryTotal.coerceAtLeast(1), Modifier.weight(1f)) { onTab(TAB_CLEAN) }
        val stored = stats.storageTotal - stats.storageFree
        Metric(stringResource(R.string.metric_storage), stringResource(R.string.metric_free, bytes(stats.storageFree)), stored.toFloat() / stats.storageTotal.coerceAtLeast(1), Modifier.weight(1f)) { onTab(TAB_APPS) }
    }
}

@Composable
private fun Metric(title: String, value: String, fraction: Float, modifier: Modifier, onClick: () -> Unit) {
    Panel(modifier, padding = 18.dp, onClick = onClick) {
        Hint(title)
        Text(value, style = MaterialTheme.typography.titleMedium.tabular, maxLines = 1)
        Spacer(Modifier.height(12.dp))
        LevelTube(fraction)
    }
}
