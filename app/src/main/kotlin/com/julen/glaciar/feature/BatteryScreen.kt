package com.julen.glaciar.feature

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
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
import com.julen.glaciar.core.system.BatteryLive
import com.julen.glaciar.domain.AppInfo
import com.julen.glaciar.domain.BatteryHealth
import com.julen.glaciar.domain.BatteryUsage
import com.julen.glaciar.ui.component.AppIcon
import com.julen.glaciar.ui.component.Fact
import com.julen.glaciar.ui.component.Failed
import com.julen.glaciar.ui.component.GlassList
import com.julen.glaciar.ui.component.Hint
import com.julen.glaciar.ui.component.LevelTube
import com.julen.glaciar.ui.component.ListRow
import com.julen.glaciar.ui.component.LiveChart
import com.julen.glaciar.ui.component.Loading
import com.julen.glaciar.ui.component.ResultLine
import com.julen.glaciar.ui.component.SectionTitle
import com.julen.glaciar.ui.component.duration
import com.julen.glaciar.ui.glass.Panel
import com.julen.glaciar.ui.theme.tabular
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** [app] null = trabajo del propio Android, que no se puede restringir. */
data class PowerRow(val key: String, val app: AppInfo?, val mah: Double, val percent: Int, val awakeMs: Long)

data class BatteryState(
    val live: BatteryLive? = null,
    val watts: List<Float> = emptyList(),
    val usage: BatteryUsage? = null,
    /** Android no ha dado el consumo por app: no es lo mismo que «nadie ha gastado». */
    val failed: Boolean = false,
    val rows: List<PowerRow>? = null,
    val last: AppOutcome? = null,
)

class BatteryViewModel(private val container: AppContainer) : ViewModel() {
    val state = MutableStateFlow(BatteryState())

    suspend fun watch() {
        while (true) {
            val live = container.battery.live()
            state.update { it.copy(live = live, watts = (it.watts + listOfNotNull(live.watts)).takeLast(90)) }
            delay(1_000)
        }
    }

    fun refresh() { read({ state.update { it.copy(failed = true, rows = it.rows.orEmpty()) } }) {
        val usage = container.battery.usage()
        // Varias apps pueden compartir uid: se enseña la más grande, que es la que da nombre al consumo.
        val byUid = container.apps.load().groupBy { it.uid }.mapValues { (_, apps) -> apps.maxBy { it.totalBytes ?: 0 } }
        state.update { it.copy(usage = usage, failed = usage == null, rows = usage?.let { u -> rows(u, byUid) }.orEmpty()) }
    } }

    fun onDone(outcome: AppOutcome) { state.update { it.copy(last = outcome) }; refresh() }

    private fun rows(usage: BatteryUsage, byUid: Map<Int, AppInfo>): List<PowerRow> {
        val total = usage.totalMah.takeIf { it > 0 } ?: return emptyList()
        val (apps, system) = usage.byUid.entries.partition { it.key in byUid && it.key >= FIRST_APP }
        val rows = apps.map { (uid, mah) -> PowerRow("$uid", byUid.getValue(uid), mah, (mah * 100 / total).roundToInt(), usage.awake[uid] ?: 0) }
        val rest = system.sumOf { it.value }
        val android = PowerRow("android", null, rest, (rest * 100 / total).roundToInt(), system.sumOf { usage.awake[it.key] ?: 0 })
        return (rows + android).filter { it.mah >= MIN_MAH }.sortedByDescending { it.mah }.take(15)
    }

    private companion object { const val FIRST_APP = 10_000; const val MIN_MAH = 0.1 }
}

@Composable
fun BatteryScreen(container: AppContainer, onBack: () -> Unit) {
    val vm = viewModel { BatteryViewModel(container) }
    val state by vm.state.collectAsStateWithLifecycle()
    val access = rememberAccess(container)
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var open by remember { mutableStateOf<AppInfo?>(null) }
    LaunchedEffect(lifecycle) { lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) { vm.watch() } }
    WhenVisible(access) { vm.refresh() }

    GlassList(result = outcomeText(state.last)) {
        item("title") { BackTitle(stringResource(R.string.tool_battery), onBack) }
        state.live?.let { live ->
            item("live") { LivePanel(live, state.watts) }
            item("health") { HealthPanel(live, state.usage?.designMah) }
        }
        if (access != Access.READY) { item("access") { AccessCard(container, access) }; return@GlassList }
        val usage = state.usage
        usage?.awakeShare?.let { share ->
            item("idle") {
                Panel {
                    Text(stringResource(R.string.battery_idle, (share * 100).roundToInt()), style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.height(10.dp))
                    LevelTube(share)
                    Spacer(Modifier.height(8.dp))
                    Hint(stringResource(R.string.battery_idle_text, duration(usage.screenOffMs)))
                }
            }
        }
        if (state.failed) { item("failed") { Failed(stringResource(R.string.battery_unreadable), vm::refresh) }; return@GlassList }
        if (usage == null) { item("loading") { Loading(stringResource(R.string.battery_loading)) }; return@GlassList }
        item("who") {
            SectionTitle(stringResource(R.string.battery_who))
            Hint(stringResource(R.string.battery_since, duration(usage.elapsedMs), usage.totalMah.roundToInt()), Modifier.padding(horizontal = 4.dp))
            ResultLine(outcomeText(state.last), Modifier.padding(horizontal = 4.dp))
        }
        val rows = state.rows.orEmpty()
        if (rows.isEmpty()) item("empty") { Hint(stringResource(R.string.battery_empty), Modifier.padding(horizontal = 4.dp)) }
        items(rows, key = { it.key }, contentType = { "power" }) { row ->
            val awake = if (row.awakeMs >= 60_000) " · " + stringResource(R.string.battery_awake, duration(row.awakeMs)) else ""
            ListRow(
                row.app?.label ?: stringResource(R.string.android_system), stringResource(R.string.mah, row.mah.toFloat()) + awake,
                leading = { AppIcon(row.app?.packageName ?: "android", container.apps) },
                value = stringResource(R.string.percent, row.percent.toFloat()), onClick = row.app?.let { app -> { open = app } },
            )
        }
    }
    AppSheetHost(container, open, { open = null }, vm::onDone)
}

@Composable
private fun LivePanel(live: BatteryLive, watts: List<Float>) = Panel {
    Hint(stringResource(if (live.charging) R.string.battery_charging else R.string.battery_draining, live.level))
    Text(live.watts?.let { stringResource(R.string.watts, it) } ?: "—", style = MaterialTheme.typography.displaySmall.tabular)
    live.remainingMs?.let { Hint(stringResource(if (live.charging) R.string.battery_full_in else R.string.battery_empty_in, duration(it))) }
    if (watts.size > 1) {
        Spacer(Modifier.height(12.dp))
        LiveChart(watts, stringResource(R.string.battery_chart, watts.min(), watts.max()))
    }
}

@Composable
private fun HealthPanel(live: BatteryLive, design: Int?) = Panel {
    val capacity = live.capacityMah
    val percent = if (capacity != null && design != null) BatteryHealth.percent(capacity, design) else null
    Text(if (percent != null) stringResource(R.string.battery_health, percent) else stringResource(R.string.battery_health_title), style = MaterialTheme.typography.titleMedium)
    Spacer(Modifier.height(10.dp))
    if (percent != null) { LevelTube(percent / 100f); Spacer(Modifier.height(8.dp)) }
    Hint(
        when {
            capacity == null -> stringResource(if (live.level < BatteryHealth.MIN_LEVEL) R.string.battery_health_low else R.string.battery_health_none)
            design == null -> stringResource(R.string.battery_capacity, capacity)
            else -> stringResource(R.string.battery_capacity_of, capacity, design)
        },
    )
    Spacer(Modifier.height(12.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Fact(stringResource(R.string.battery_cycles), live.cycles?.toString(), Modifier.weight(1f))
        Fact(stringResource(R.string.battery_voltage), live.voltage?.let { stringResource(R.string.volts, it) }, Modifier.weight(1f))
        Fact(stringResource(R.string.battery_temperature), live.temperature?.let { stringResource(R.string.degrees, it) }, Modifier.weight(1f))
    }
}
