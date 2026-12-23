package com.julen.glaciar.feature

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AcUnit
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.julen.glaciar.AppContainer
import com.julen.glaciar.R
import com.julen.glaciar.core.system.CoolingAction
import com.julen.glaciar.core.system.CoolingProblem
import com.julen.glaciar.core.system.CoolingRestoreWorker
import com.julen.glaciar.core.system.CoolingSession
import com.julen.glaciar.domain.AppInfo
import com.julen.glaciar.domain.ProtectedPackages
import com.julen.glaciar.domain.ThermalReading
import com.julen.glaciar.ui.component.AppIcon
import com.julen.glaciar.ui.component.GlassButton
import com.julen.glaciar.ui.component.Hint
import com.julen.glaciar.ui.component.ListRow
import com.julen.glaciar.ui.component.LiveChart
import com.julen.glaciar.ui.component.LocalScreenPadding
import com.julen.glaciar.ui.component.ResultLine
import com.julen.glaciar.ui.component.ScreenTitle
import com.julen.glaciar.ui.component.SectionTitle
import com.julen.glaciar.ui.component.SoftButton
import com.julen.glaciar.ui.glass.Panel
import com.julen.glaciar.ui.theme.tabular
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** @param closable false = de sistema o con un papel activo: se enseña como causa, pero no se ofrece cerrarla. */
data class CpuRow(val app: AppInfo, val percent: Float, val closable: Boolean)

data class CoolState(
    val reading: ThermalReading? = null,
    val history: List<Float> = emptyList(),
    val cpu: List<CpuRow> = emptyList(),
    val stop: Set<String> = emptySet(),
)

class CoolViewModel(private val container: AppContainer) : ViewModel() {
    val state = MutableStateFlow(CoolState())
    private var apps: Map<String, AppInfo> = emptyMap()

    /** Mientras la pantalla está visible: sensores cada 3 s y CPU cada 15 s (`cpuinfo` cuesta más). */
    suspend fun watch() {
        var round = 0
        while (true) {
            val reading = container.monitor.readThermal()
            state.update { s -> s.copy(reading = reading, history = (s.history + listOfNotNull(reading.battery)).takeLast(200)) }
            if (round++ % 5 == 0 && container.privileged.isReady) readCpu()
            delay(3_000)
        }
    }

    private suspend fun readCpu() {
        if (apps.isEmpty()) apps = container.apps.load().associateBy { it.packageName }
        val roles = container.apps.activeRoles()
        val use = container.cleaner.cpuUse(apps.keys) ?: return
        state.update { s ->
            s.copy(cpu = use.filter { it.percent >= 1f }.take(8).map { u ->
                val app = apps.getValue(u.packageName)
                CpuRow(app, u.percent, !app.isSystem && roles.complete && u.packageName !in roles.packages && !ProtectedPackages.isProtected(u.packageName))
            })
        }
    }

    fun toggle(pkg: String) = state.update { it.copy(stop = if (pkg in it.stop) it.stop - pkg else it.stop + pkg) }
    /** Solo las marcadas que siguen a la vista: una que ha salido de la lista ya no gasta y nadie espera que se cierre. */
    fun start() {
        val visible = state.value.run { cpu.filter { it.closable && it.app.packageName in stop }.map { it.app.packageName } }
        container.cooling.start(visible)
        state.update { it.copy(stop = emptySet()) }
    }
    fun restore() { container.scope.launch { if (!container.cooling.recover()) CoolingRestoreWorker.retryNow(container.context) } }
    fun stop() = container.cooling.stop()
}

@Composable
fun CoolScreen(container: AppContainer) {
    val vm = viewModel { CoolViewModel(container) }
    val state by vm.state.collectAsStateWithLifecycle()
    val session by container.cooling.session.collectAsStateWithLifecycle()
    val problem by container.cooling.problem.collectAsStateWithLifecycle()
    val pending by remember { container.cooling.pendingRestore }.collectAsStateWithLifecycle(false)
    val access = rememberAccess(container)
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(access, lifecycle) { lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) { vm.watch() } }
    // La notificación solo informa: el modo frío arranca igual si se rechaza el permiso.
    val askNotifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { vm.start() }

    LazyColumn(contentPadding = LocalScreenPadding.current, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item("title") { ScreenTitle(stringResource(R.string.tab_cool)) }
        item("live") { Live(state, session) }
        if (pending) item("pending") {
            Panel {
                Text(stringResource(R.string.cooling_stuck_title), style = MaterialTheme.typography.titleMedium)
                Hint(stringResource(R.string.cooling_stuck))
                Spacer(Modifier.height(14.dp))
                SoftButton(stringResource(R.string.cooling_restore_now), vm::restore)
            }
        }
        if (access != Access.READY) {
            item("access") { AccessCard(container, access) }
            if (problem != null) item("problem") { ResultLine(problem?.let { stringResource(it.text) }) }
        } else item("mode") {
            val active = session
            Panel {
                if (active == null) {
                    Text(stringResource(R.string.cooling_title), style = MaterialTheme.typography.titleLarge)
                    Spacer(Modifier.height(6.dp))
                    Hint(stringResource(R.string.cooling_text))
                    ResultLine(problem?.let { stringResource(it.text) })
                    Spacer(Modifier.height(16.dp))
                    GlassButton(stringResource(R.string.cooling_start), { askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS) }, Modifier.fillMaxWidth(), icon = Icons.Rounded.AcUnit)
                } else {
                    Text(stringResource(R.string.cooling_active), style = MaterialTheme.typography.titleLarge)
                    Spacer(Modifier.height(6.dp))
                    Hint(stringResource(R.string.cooling_until, DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(active.endsAt))))
                    active.target?.let { Hint(stringResource(R.string.cooling_target, it)) }
                    Spacer(Modifier.height(8.dp))
                    active.actions.forEach { action ->
                        // El ajuste es una cosa y lo que hace el panel, otra: si no ha bajado, se dice.
                        val text = if (action == CoolingAction.REFRESH_60 && active.displayHz > 61) stringResource(R.string.cooling_refresh_ignored, active.displayHz) else stringResource(action.text)
                        Text("· $text", style = MaterialTheme.typography.bodyMedium)
                    }
                    if (active.alreadySaving) Text("· " + stringResource(R.string.cooling_already_saving), style = MaterialTheme.typography.bodyMedium)
                    else if (CoolingAction.POWER_SAVE !in active.actions && active.samples.size > 1) Hint(stringResource(R.string.cooling_no_power_save))
                    Spacer(Modifier.height(16.dp))
                    GlassButton(stringResource(R.string.cooling_stop), vm::stop, Modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.secondary, contentColor = MaterialTheme.colorScheme.onSecondary)
                }
            }
        }
        if (access == Access.READY && state.cpu.isNotEmpty()) {
            item("cpuTitle") { SectionTitle(stringResource(R.string.cpu_title)) }
            if (session == null) item("cpuHint") { Hint(stringResource(R.string.cpu_text), Modifier.padding(horizontal = 4.dp)) }
            items(state.cpu, key = { it.app.packageName }, contentType = { "cpu" }) { row ->
                ListRow(
                    row.app.label, stringResource(if (row.closable) R.string.cpu_closable else R.string.cpu_system),
                    leading = { AppIcon(row.app.packageName, container.apps) }, value = stringResource(R.string.percent, row.percent),
                    checked = if (row.closable && session == null) row.app.packageName in state.stop else null,
                    onClick = if (row.closable && session == null) ({ vm.toggle(row.app.packageName) }) else null,
                )
            }
        }
    }
}

@Composable
private fun Live(state: CoolState, session: CoolingSession?) {
    val reading = state.reading
    val samples = session?.samples?.takeIf { it.size > 1 } ?: state.history
    Panel {
        Hint(stringResource(R.string.sensor_battery))
        Text(reading?.battery?.let { stringResource(R.string.degrees, it) } ?: "—", style = MaterialTheme.typography.displaySmall.tabular)
        Spacer(Modifier.height(10.dp))
        LiveChart(samples, stringResource(R.string.chart_description, samples.minOrNull() ?: 0f, samples.maxOrNull() ?: 0f), target = session?.target)
        Spacer(Modifier.height(14.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Sensor(stringResource(R.string.sensor_skin), reading?.skin, Modifier.weight(1f))
            Sensor(stringResource(R.string.sensor_cpu), reading?.cpuMax, Modifier.weight(1f))
            Sensor(stringResource(R.string.sensor_gpu), reading?.gpuMax, Modifier.weight(1f))
        }
        val limit = reading?.skinThrottle
        val skin = reading?.skin
        if (limit != null && skin != null) {
            Spacer(Modifier.height(12.dp))
            Hint(if (skin < limit) stringResource(R.string.throttle_far, limit, limit - skin) else stringResource(R.string.throttle_now, limit))
        }
    }
}

@Composable
private fun Sensor(name: String, value: Float?, modifier: Modifier) = androidx.compose.foundation.layout.Column(modifier) {
    Hint(name)
    Text(value?.let { stringResource(R.string.degrees, it) } ?: "—", style = MaterialTheme.typography.titleMedium.tabular, maxLines = 1)
}

private val CoolingProblem.text get() = when (this) {
    CoolingProblem.NOT_READY -> R.string.cooling_not_ready
    CoolingProblem.NOT_RESTORED -> R.string.cooling_not_restored
    CoolingProblem.NOTHING_APPLIED -> R.string.cooling_failed
    CoolingProblem.NOTHING_LEFT -> R.string.cooling_nothing_left
    CoolingProblem.LOST -> R.string.cooling_lost
}

private val CoolingAction.text get() = when (this) {
    CoolingAction.STOPPED_APPS -> R.string.cooling_did_stop
    CoolingAction.REFRESH_60 -> R.string.cooling_did_refresh
    CoolingAction.POWER_SAVE -> R.string.cooling_did_power
}
