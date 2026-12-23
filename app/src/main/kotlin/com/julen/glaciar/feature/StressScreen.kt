package com.julen.glaciar.feature

import androidx.activity.compose.LocalActivity
import androidx.annotation.StringRes
import androidx.compose.ui.keepScreenOn
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.julen.glaciar.AppContainer
import com.julen.glaciar.R
import com.julen.glaciar.domain.StressRules
import com.julen.glaciar.domain.StressSample
import com.julen.glaciar.domain.StressScore
import com.julen.glaciar.domain.ThermalReading
import com.julen.glaciar.ui.component.Fact
import com.julen.glaciar.ui.component.GlassButton
import com.julen.glaciar.ui.component.Hint
import com.julen.glaciar.ui.component.LevelTube
import com.julen.glaciar.ui.component.ListRow
import com.julen.glaciar.ui.component.LiveChart
import com.julen.glaciar.ui.component.LocalScreenPadding
import com.julen.glaciar.ui.component.SectionTitle
import com.julen.glaciar.ui.component.SoftButton
import com.julen.glaciar.ui.component.ago
import com.julen.glaciar.ui.glass.Panel
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class StressState(
    val running: Boolean = false,
    val samples: List<StressSample> = emptyList(),
    val first: ThermalReading? = null,
    val now: ThermalReading? = null,
    val stop: StressRules.Stop? = null,
    val score: StressScore? = null,
    /** Por qué no hay resultado, si se ha medido algo. */
    @StringRes val problem: Int? = null,
)

class StressViewModel(private val container: AppContainer) : ViewModel() {
    val state = MutableStateFlow(StressState())
    val previous = container.stress.previous
    private var job: Job? = null

    fun start() {
        if (state.value.running) return
        state.value = StressState(running = true)
        job = viewModelScope.launch(container.onError) {
            try {
                val blocker = container.stress.blocker()
                if (blocker != null) { state.update { it.copy(stop = blocker) }; return@launch }
                container.stress.run().collect { tick -> state.update { it.copy(samples = it.samples + tick.sample, first = tick.start, now = tick.now, stop = tick.stop) } }
            } finally {
                val samples = state.value.samples
                val score = StressRules.score(samples)
                val problem = when {
                    score != null || samples.isEmpty() -> null
                    samples.size >= StressRules.DURATION_S -> R.string.stress_uneven
                    else -> R.string.stress_short
                }
                state.update { it.copy(running = false, score = score, problem = problem) }
                if (score != null) container.scope.launch { container.stress.record(score) }
            }
        }
    }

    fun stop() { job?.cancel() }
}

@Composable
fun StressScreen(container: AppContainer, onBack: () -> Unit) {
    val vm = viewModel { StressViewModel(container) }
    val state by vm.state.collectAsStateWithLifecycle()
    val previous by vm.previous.collectAsStateWithLifecycle(emptyList())
    val stats by container.monitor.stats.collectAsStateWithLifecycle()
    val activity = LocalActivity.current
    // En segundo plano Android quita procesador: seguir daría un resultado falso y calentaría el móvil para nada.
    val leave = { if (activity?.isChangingConfigurations != true) vm.stop() }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { leave() }
    DisposableEffect(vm) { onDispose { leave() } }

    LazyColumn(if (state.running) Modifier.keepScreenOn() else Modifier, contentPadding = LocalScreenPadding.current, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item("title") { BackTitle(stringResource(R.string.tool_stress), onBack) }
        item("hero") {
            Panel {
                val chart = StressRules.relative(state.samples)
                when {
                    state.running -> {
                        Hint(stringResource(R.string.stress_now))
                        Text(if (chart.isEmpty()) stringResource(R.string.measuring) else stringResource(R.string.percent_whole, chart.takeLast(5).average().toInt().coerceAtMost(100)), style = MaterialTheme.typography.displaySmall)
                    }
                    state.score != null -> {
                        Hint(stringResource(R.string.stress_kept))
                        Text(stringResource(R.string.percent_whole, state.score!!.sustained), style = MaterialTheme.typography.displaySmall)
                        Hint(verdict(state.score!!))
                    }
                    else -> Text(stringResource(R.string.stress_title), style = MaterialTheme.typography.titleLarge)
                }
                state.stop?.let { Spacer(Modifier.height(6.dp)); Text(stringResource(if (it == StressRules.Stop.SAVING && state.samples.isEmpty()) R.string.stress_saver else it.text), color = MaterialTheme.colorScheme.tertiary, style = MaterialTheme.typography.bodyMedium) }
                state.problem?.let { Hint(stringResource(it)) }
                if (chart.isNotEmpty()) {
                    Spacer(Modifier.height(12.dp))
                    LiveChart(chart, stringResource(R.string.stress_chart), target = 100f, floor = 50f, live = false)
                    Spacer(Modifier.height(12.dp))
                    Temperatures(state.first, state.now)
                } else if (!state.running) { Spacer(Modifier.height(6.dp)); Hint(stringResource(R.string.stress_text)) }
                Spacer(Modifier.height(16.dp))
                if (state.running) {
                    LevelTube(state.samples.size / StressRules.DURATION_S.toFloat())
                    Spacer(Modifier.height(14.dp))
                    SoftButton(stringResource(R.string.stress_stop), vm::stop, Modifier.fillMaxWidth())
                } else GlassButton(stringResource(if (state.score == null) R.string.stress_start else R.string.stress_again), vm::start, Modifier.fillMaxWidth())
            }
        }
        if (stats?.powerSave == true && state.stop != StressRules.Stop.SAVING) item("saver") { Hint(stringResource(R.string.stress_saver)) }
        item("how") { Hint(stringResource(R.string.stress_how)) }
        if (previous.isNotEmpty()) {
            item("previous") { SectionTitle(stringResource(R.string.stress_previous)) }
            items(previous, key = { it.id }, contentType = { "test" }) { entry -> ListRow(ago(entry.at), null, value = stringResource(R.string.percent_whole, entry.count)) }
        }
    }
}

@Composable
private fun Temperatures(first: ThermalReading?, now: ThermalReading?) = Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
    @Composable fun change(from: Float?, to: Float?) = to?.let { if (from == null) stringResource(R.string.degrees, it) else stringResource(R.string.stress_change, from, it) }
    Fact(stringResource(R.string.sensor_cpu), change(first?.cpuMax, now?.cpuMax), Modifier.weight(1f))
    Fact(stringResource(R.string.sensor_skin), change(first?.skin, now?.skin), Modifier.weight(1f))
    Fact(stringResource(R.string.sensor_battery), change(first?.battery, now?.battery), Modifier.weight(1f))
}

@Composable
private fun verdict(score: StressScore): String = when (val after = score.slowedAfterS) {
    null -> stringResource(if (score.sustained >= STEADY) R.string.stress_steady else R.string.stress_slight)
    else -> stringResource(R.string.stress_slowed, after)
}

/** Dos o tres puntos son el ruido normal de la medida. */
private const val STEADY = 97

private val StressRules.Stop.text get() = when (this) {
    StressRules.Stop.BATTERY_HOT -> R.string.stress_battery_hot
    StressRules.Stop.THERMAL -> R.string.stress_thermal
    StressRules.Stop.BATTERY_LOW -> R.string.stress_battery_low
    StressRules.Stop.NO_SENSOR -> R.string.stress_no_sensor
    StressRules.Stop.SAVING -> R.string.stress_saving
}
