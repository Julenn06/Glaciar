package com.julen.glaciar.feature

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Edit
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
import androidx.compose.ui.keepScreenOn
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.julen.glaciar.AppContainer
import com.julen.glaciar.R
import com.julen.glaciar.core.data.HistoryEntry
import com.julen.glaciar.core.data.HistoryKind
import com.julen.glaciar.core.system.BatteryLive
import com.julen.glaciar.domain.ChargeRules
import com.julen.glaciar.ui.component.Confirm
import com.julen.glaciar.ui.component.GlassButton
import com.julen.glaciar.ui.component.Hint
import com.julen.glaciar.ui.component.LevelTube
import com.julen.glaciar.ui.component.ListRow
import com.julen.glaciar.ui.component.LiveChart
import com.julen.glaciar.ui.component.LocalScreenPadding
import com.julen.glaciar.ui.component.SearchField
import com.julen.glaciar.ui.component.SectionTitle
import com.julen.glaciar.ui.component.SoftButton
import com.julen.glaciar.ui.component.ago
import com.julen.glaciar.ui.glass.Panel
import com.julen.glaciar.ui.theme.tabular
import kotlin.math.roundToLong
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Medida terminada, aún sin nombre. @param level batería al empezar: sin él dos cargadores no se pueden comparar.
 * @param confirmed el contador de carga del móvil ha subido mientras se medía.
 */
data class Charge(val watts: Float, val level: Int, val wireless: Boolean, val confirmed: Boolean)

data class ChargersState(
    val live: BatteryLive? = null,
    val running: Boolean = false,
    val samples: List<Float> = emptyList(),
    val result: Charge? = null,
    val name: String = "",
    @StringRes val problem: Int? = null,
)

class ChargersViewModel(private val container: AppContainer) : ViewModel() {
    val state = MutableStateFlow(ChargersState())
    val saved = container.dao.chargers()
    private var job: Job? = null

    /** Para saber si hay algo enchufado antes de empezar. Midiendo, la medida ya lo lee. */
    suspend fun watch() {
        while (true) {
            if (!state.value.running) { val live = container.battery.live(); state.update { it.copy(live = live) } }
            delay(1_000)
        }
    }

    fun start() {
        if (state.value.running) return
        state.update { it.copy(running = true, samples = emptyList(), result = null, problem = null) }
        job = viewModelScope.launch(container.onError) {
            try { measure() } finally { state.update { it.copy(running = false) } }
        }
    }

    private suspend fun measure() {
        val first = container.battery.live()
        var last = first
        repeat(ChargeRules.DURATION_S) {
            val live = container.battery.live()
            last = live
            state.update { it.copy(live = live) }
            // Desenchufarlo a medias mezclaría lo que entra con lo que sale.
            if (!live.charging) { state.update { it.copy(problem = R.string.charger_unplugged) }; return }
            val watts = live.watts ?: run { state.update { it.copy(problem = R.string.charger_no_data) }; return }
            state.update { it.copy(samples = it.samples + watts) }
            delay(1_000)
        }
        val rose = ChargeRules.rose(first.counterUah, last.counterUah)
        if (rose == false) { state.update { it.copy(problem = R.string.charger_weak) }; return }
        val average = ChargeRules.average(state.value.samples)
        state.update { it.copy(result = average?.let { w -> Charge(w, first.level, first.wireless, rose == true) }, problem = R.string.charger_no_data.takeIf { average == null }) }
    }

    fun stop() { job?.cancel() }
    fun rename(name: String) = state.update { it.copy(name = name.take(MAX_NAME)) }

    fun save(fallback: String) {
        val result = state.value.result ?: return
        val name = state.value.name.trim().ifEmpty { fallback }
        state.update { it.copy(result = null, samples = emptyList(), name = "") }
        container.scope.launch {
            container.dao.addHistory(HistoryEntry(at = System.currentTimeMillis(), kind = HistoryKind.CHARGER.name, bytes = (result.watts * 1000).roundToLong(), count = result.level, label = name))
        }
    }

    fun delete(entry: HistoryEntry) { container.scope.launch { container.dao.deleteHistory(entry.id) } }

    private companion object { const val MAX_NAME = 40 }
}

@Composable
fun ChargersScreen(container: AppContainer, onBack: () -> Unit) {
    val vm = viewModel { ChargersViewModel(container) }
    val state by vm.state.collectAsStateWithLifecycle()
    val saved by vm.saved.collectAsStateWithLifecycle(emptyList())
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var remove by remember { mutableStateOf<HistoryEntry?>(null) }
    LaunchedEffect(lifecycle) { lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) { vm.watch() } }

    LazyColumn(if (state.running) Modifier.keepScreenOn() else Modifier, contentPadding = LocalScreenPadding.current, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item("title") { BackTitle(stringResource(R.string.tool_chargers), onBack) }
        item("hero") { Meter(state, vm) }
        item("how") { Hint(stringResource(R.string.charger_how)) }
        if (saved.isNotEmpty()) {
            item("saved") { SectionTitle(stringResource(R.string.charger_saved)) }
            items(saved, key = { it.id }, contentType = { "charger" }) { entry ->
                ListRow(
                    entry.label.orEmpty(), stringResource(R.string.charger_when, ago(entry.at), entry.count), leading = { Icon(Icons.Rounded.Bolt, null, tint = MaterialTheme.colorScheme.primary) },
                    value = stringResource(R.string.watts, entry.bytes / 1000f), onClick = { remove = entry },
                )
            }
            item("remove") { Hint(stringResource(R.string.charger_remove_hint)) }
        }
    }
    remove?.let { entry -> Confirm(entry.label.orEmpty(), stringResource(R.string.charger_remove), stringResource(R.string.delete), { vm.delete(entry) }, { remove = null }, danger = true) }
}

@Composable
private fun Meter(state: ChargersState, vm: ChargersViewModel) = Panel {
    val result = state.result
    val live = state.live
    val figure = MaterialTheme.typography.displaySmall.tabular
    when {
        state.running -> {
            Hint(stringResource(R.string.charger_now))
            Text(state.samples.lastOrNull()?.let { stringResource(R.string.watts, it) } ?: stringResource(R.string.measuring), style = figure)
        }
        result != null -> {
            Hint(stringResource(R.string.charger_result))
            Text(stringResource(R.string.watts, result.watts), style = figure)
            if (result.level > ChargeRules.SLOW_LEVEL) Hint(stringResource(R.string.charger_full, result.level))
            if (!result.confirmed) Hint(stringResource(R.string.charger_unconfirmed))
        }
        else -> {
            Text(stringResource(R.string.charger_title), style = MaterialTheme.typography.titleLarge)
            Spacer(Modifier.height(6.dp))
            Hint(stringResource(R.string.charger_text))
        }
    }
    if (state.samples.size > 1) { Spacer(Modifier.height(12.dp)); LiveChart(state.samples, stringResource(R.string.battery_chart, state.samples.min(), state.samples.max()), live = false) }
    state.problem?.let { Spacer(Modifier.height(6.dp)); Text(stringResource(it), color = MaterialTheme.colorScheme.tertiary, style = MaterialTheme.typography.bodyMedium) }
    Spacer(Modifier.height(16.dp))
    when {
        state.running -> {
            LevelTube(state.samples.size / ChargeRules.DURATION_S.toFloat())
            Spacer(Modifier.height(14.dp))
            SoftButton(stringResource(R.string.stress_stop), vm::stop, Modifier.fillMaxWidth())
        }
        result != null -> {
            val fallback = stringResource(if (result.wireless) R.string.charger_wireless else R.string.charger_wired)
            SearchField(state.name, vm::rename, stringResource(R.string.charger_name), icon = Icons.Rounded.Edit, words = true)
            Spacer(Modifier.height(12.dp))
            GlassButton(stringResource(R.string.charger_save), { vm.save(fallback) }, Modifier.fillMaxWidth())
            Spacer(Modifier.height(10.dp))
            SoftButton(stringResource(R.string.stress_again), vm::start, Modifier.fillMaxWidth(), enabled = live?.charging == true)
        }
        live?.charging == true -> GlassButton(stringResource(R.string.charger_start), vm::start, Modifier.fillMaxWidth())
        else -> SoftButton(stringResource(R.string.charger_plug), {}, Modifier.fillMaxWidth(), enabled = false)
    }
}
