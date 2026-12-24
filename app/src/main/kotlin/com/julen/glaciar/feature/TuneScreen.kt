package com.julen.glaciar.feature

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.julen.glaciar.AppContainer
import com.julen.glaciar.R
import com.julen.glaciar.core.system.SettingsSnapshot
import com.julen.glaciar.domain.DnsOutcome
import com.julen.glaciar.domain.Tweak
import com.julen.glaciar.domain.TweakGroup
import com.julen.glaciar.domain.TweakId
import com.julen.glaciar.domain.TweakState
import com.julen.glaciar.domain.Tweaks
import com.julen.glaciar.domain.UnusedApps
import com.julen.glaciar.ui.component.Failed
import com.julen.glaciar.ui.component.GlassButton
import com.julen.glaciar.ui.component.GlassList
import com.julen.glaciar.ui.component.Hint
import com.julen.glaciar.ui.component.LevelTube
import com.julen.glaciar.ui.component.ListRow
import com.julen.glaciar.ui.component.Loading
import com.julen.glaciar.ui.component.ResultLine
import com.julen.glaciar.ui.component.ScreenTitle
import com.julen.glaciar.ui.component.SectionTitle
import com.julen.glaciar.ui.component.SoftButton
import com.julen.glaciar.ui.glass.Panel
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class TuneState(
    val settings: SettingsSnapshot? = null,
    val busy: Boolean = false,
    val applied: Int? = null,
    val undoFailed: Boolean = false,
    /** Shizuku está listo pero no se han podido leer los ajustes. */
    val unreadable: Boolean = false,
    /** Apps que se usan de verdad y siguen sin compilar; null mientras se consulta. */
    val slowApps: List<String>? = null,
    val compiling: Pair<Int, Int>? = null,
    val compiled: Int? = null,
    /** No se ha podido saber qué apps están sin compilar. */
    val slowFailed: Boolean = false,
    val stopped: Boolean = false,
    /** Apps que Android ha dejado igual por no tener aún perfil de uso. */
    val withoutProfile: Int = 0,
    val dns: DnsOutcome? = null,
)

class TuneViewModel(private val container: AppContainer) : ViewModel() {
    val state = MutableStateFlow(TuneState())
    val ours = container.tweaks.changedByUs.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptySet())
    private var compileJob: Job? = null

    fun refresh() { read({ state.update { it.copy(unreadable = it.settings == null) } }) {
        val settings = container.tweaks.snapshot()
        state.update { it.copy(settings = settings ?: it.settings, unreadable = settings == null) }
        if (state.value.compiling == null) loadSlowApps()
    } }

    private suspend fun loadSlowApps() {
        val slow = container.cleaner.notOptimized()
        state.update { it.copy(slowFailed = slow == null) }
        if (slow == null) return
        val recent = System.currentTimeMillis() - 30 * UnusedApps.DAY
        val used = container.apps.load().filter { it.packageName in slow && (it.lastUsed ?: 0) > recent }.sortedByDescending { it.lastUsed }
        state.update { it.copy(slowApps = used.map { a -> a.packageName }) }
    }

    fun apply(tweaks: List<Tweak>) = change {
        val result = container.tweaks.apply(tweaks)
        state.update { it.copy(applied = result.count, dns = result.dns) }
    }

    fun undo(id: TweakId) = change {
        val ok = container.tweaks.undo(id)
        state.update { it.copy(undoFailed = !ok) }
    }

    private fun change(block: suspend () -> Unit) {
        if (state.value.busy) return
        state.update { it.copy(busy = true, applied = null, dns = null, undoFailed = false) }
        container.scope.launch {
            try {
                block()
                val settings = container.tweaks.snapshot()
                state.update { it.copy(settings = settings ?: it.settings) }
            } finally {
                state.update { it.copy(busy = false) }
            }
        }
    }

    fun compile() {
        val packages = state.value.slowApps.orEmpty()
        if (state.value.compiling != null || packages.isEmpty()) return
        state.update { it.copy(compiling = 0 to packages.size, compiled = null, withoutProfile = 0, stopped = false) }
        compileJob = container.scope.launch {
            try {
                val result = container.cleaner.compile(packages) { done -> state.update { it.copy(compiling = done to packages.size) } }
                state.update { it.copy(compiled = result.count, withoutProfile = if (result.ok) packages.size - result.count else 0) }
            } finally {
                state.update { it.copy(compiling = null) }
                // Aparte: si se ha detenido, esta corrutina ya está cancelada y la cuenta se quedaría en la de antes.
                container.scope.launch(container.onError) { loadSlowApps() }
            }
        }
    }

    /** Lo ya compilado se queda compilado: solo se deja de seguir. */
    fun cancelCompile() {
        compileJob?.cancel()
        state.update { it.copy(stopped = true) }
    }
}

@Composable
fun TuneScreen(container: AppContainer, openTool: (Tool) -> Unit) {
    val vm = viewModel { TuneViewModel(container) }
    val state by vm.state.collectAsStateWithLifecycle()
    val ours by vm.ours.collectAsStateWithLifecycle()
    val access = rememberAccess(container)
    WhenVisible(access) { vm.refresh() }

    val result = when (val n = state.applied) {
        null -> if (state.undoFailed) stringResource(R.string.undo_failed) else null
        0 -> stringResource(state.dns?.message ?: R.string.tweaks_failed)
        else -> pluralStringResource(R.plurals.result_tweaks, n, n)
    }
    GlassList(result = result) {
        item("title") { ScreenTitle(stringResource(R.string.tab_tune)) }
        if (access != Access.READY) { item("access") { AccessCard(container, access) }; return@GlassList }
        val settings = state.settings
        if (settings == null || state.unreadable) {
            if (state.unreadable) item("unreadable") { Failed(stringResource(R.string.tweaks_unreadable), vm::refresh) }
            else item("loading") { Loading(stringResource(R.string.tweaks_loading)) }
            return@GlassList
        }
        val states = settings.tweaks
        val pending = settings.pending
        item("auto") {
            Panel {
                Text(
                    if (pending.isEmpty()) stringResource(R.string.tweaks_all_done) else pluralStringResource(R.plurals.tweaks_pending, pending.size, pending.size),
                    style = MaterialTheme.typography.titleLarge,
                )
                Spacer(Modifier.height(6.dp))
                Hint(stringResource(if (pending.isEmpty()) R.string.tweaks_all_done_text else R.string.tweaks_pending_text))
                // Con su nombre: algunas están en «Ajustes ocultos» y aquí abajo no se verían.
                if (pending.isNotEmpty()) Hint(pending.map { stringResource(it.id.title) }.joinToString(" · "), Modifier.padding(top = 8.dp))
                ResultLine(result)
                if (pending.isNotEmpty()) {
                    Spacer(Modifier.height(16.dp))
                    GlassButton(stringResource(R.string.tweaks_apply_all), { vm.apply(pending) }, Modifier.fillMaxWidth(), busy = state.busy)
                }
            }
        }
        item("compile") { CompileCard(state, vm) }
        item("deep") {
            Panel(padding = 10.dp) {
                Tool.entries.filter { it.group == ToolGroup.DEEP }.forEach { tool ->
                    ListRow(stringResource(tool.title), stringResource(tool.text), leading = { ToolIcon(tool) }) { openTool(tool) }
                }
            }
        }
        TweakGroup.entries.filterNot { it.hidden }.forEach { group ->
            val tweaks = Tweaks.all.filter { it.group == group && states[it.id] != TweakState.UNAVAILABLE }
            if (tweaks.isEmpty()) return@forEach
            item("group-$group") { SectionTitle(stringResource(group.title)) }
            tweaks.forEach { tweak ->
                item(tweak.id.name, contentType = "tweak") {
                    TweakCard(tweak, states[tweak.id] == TweakState.APPLIED, tweak.id in ours && (tweak.id != TweakId.AD_BLOCK_DNS || states[tweak.id] == TweakState.APPLIED), state.busy, { vm.apply(listOf(tweak)) }, { vm.undo(tweak.id) })
                }
            }
        }
    }
}

@Composable
private fun CompileCard(state: TuneState, vm: TuneViewModel) {
    val slow = state.slowApps
    Panel {
        Text(stringResource(R.string.compile_title), style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(6.dp))
        val progress = state.compiling
        Hint(
            when {
                progress != null -> stringResource(R.string.compile_progress, progress.first, progress.second)
                state.slowFailed -> stringResource(R.string.compile_unreadable)
                slow == null -> stringResource(R.string.compile_checking)
                slow.isEmpty() -> stringResource(R.string.compile_none)
                else -> pluralStringResource(R.plurals.compile_text, slow.size, slow.size)
            },
        )
        if (progress != null) { Spacer(Modifier.height(12.dp)); LevelTube(progress.first.toFloat() / progress.second) }
        ResultLine(if (state.stopped) stringResource(R.string.compile_stopped) else state.compiled?.let { pluralStringResource(R.plurals.result_compile, it, it) })
        if (state.withoutProfile > 0) Hint(pluralStringResource(R.plurals.compile_no_profile, state.withoutProfile, state.withoutProfile))
        if (progress != null || state.slowFailed || !slow.isNullOrEmpty()) Spacer(Modifier.height(14.dp))
        if (progress != null) SoftButton(stringResource(R.string.cancel), vm::cancelCompile)
        else if (state.slowFailed) SoftButton(stringResource(R.string.retry), vm::refresh)
        else if (!slow.isNullOrEmpty()) SoftButton(stringResource(R.string.compile_action), vm::compile)
    }
}

@Composable
internal fun TweakCard(tweak: Tweak, applied: Boolean, ours: Boolean, busy: Boolean, onApply: () -> Unit, onUndo: () -> Unit) {
    val name = stringResource(tweak.id.title)
    // Hay un botón igual en cada fila: TalkBack tiene que decir de qué ajuste es.
    @Composable fun Action(text: String, onClick: () -> Unit) = SoftButton(text, onClick, Modifier.semantics { contentDescription = "$text: $name" }, enabled = !busy)
    Panel(radius = 24.dp, padding = 18.dp) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Column(Modifier.weight(1f)) {
                Text(name, style = MaterialTheme.typography.titleSmall)
                Hint(stringResource(tweak.id.text))
                if (!tweak.recommended && !applied) Text(stringResource(R.string.tweak_optional), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.tertiary)
            }
            when {
                ours -> Action(stringResource(R.string.undo), onUndo)
                applied -> Icon(Icons.Rounded.CheckCircle, stringResource(R.string.tweak_applied), tint = MaterialTheme.colorScheme.primary)
                else -> Action(stringResource(R.string.apply), onApply)
            }
        }
    }
}

internal val TweakGroup.title get() = when (this) {
    TweakGroup.FLUIDITY -> R.string.group_fluidity
    TweakGroup.BATTERY -> R.string.group_battery
    TweakGroup.PRIVACY -> R.string.group_privacy
    TweakGroup.PROCESSOR -> R.string.group_processor
    TweakGroup.POWER -> R.string.group_battery
}

val TweakId.title get() = when (this) {
    TweakId.FAST_ANIMATIONS -> R.string.tweak_animations
    TweakId.FREEZE_CACHED_APPS -> R.string.tweak_freezer
    TweakId.NO_WINDOW_BLUR -> R.string.tweak_blur
    TweakId.NO_WIFI_SCAN -> R.string.tweak_wifi_scan
    TweakId.NO_BLUETOOTH_SCAN -> R.string.tweak_ble_scan
    TweakId.NO_WIFI_WAKEUP -> R.string.tweak_wifi_wakeup
    TweakId.APP_STANDBY -> R.string.tweak_standby
    TweakId.NO_SUGGESTIONS -> R.string.tweak_suggestions
    TweakId.NO_DIAGNOSTICS -> R.string.tweak_diagnostics
    TweakId.AD_BLOCK_DNS -> R.string.tweak_dns
    TweakId.NO_MEMORY_PROFILING -> R.string.tweak_profiling
    TweakId.KEEP_ACTIVITIES -> R.string.tweak_activities
    TweakId.NO_DEBUG_MARKS -> R.string.tweak_marks
    TweakId.NO_SPEED_LIMIT -> R.string.tweak_download
    TweakId.NO_IDLE_DATA -> R.string.tweak_idle_data
    TweakId.ADAPTIVE_BATTERY -> R.string.tweak_adaptive
    TweakId.NO_STAY_AWAKE -> R.string.tweak_awake
    TweakId.NO_ALWAYS_ON -> R.string.tweak_always_on
    TweakId.NO_TAP_TO_WAKE -> R.string.tweak_tap_wake
    TweakId.TETHER_OFFLOAD -> R.string.tweak_tether
}

private val TweakId.text get() = when (this) {
    TweakId.FAST_ANIMATIONS -> R.string.tweak_animations_text
    TweakId.FREEZE_CACHED_APPS -> R.string.tweak_freezer_text
    TweakId.NO_WINDOW_BLUR -> R.string.tweak_blur_text
    TweakId.NO_WIFI_SCAN -> R.string.tweak_wifi_scan_text
    TweakId.NO_BLUETOOTH_SCAN -> R.string.tweak_ble_scan_text
    TweakId.NO_WIFI_WAKEUP -> R.string.tweak_wifi_wakeup_text
    TweakId.APP_STANDBY -> R.string.tweak_standby_text
    TweakId.NO_SUGGESTIONS -> R.string.tweak_suggestions_text
    TweakId.NO_DIAGNOSTICS -> R.string.tweak_diagnostics_text
    TweakId.AD_BLOCK_DNS -> R.string.tweak_dns_text
    TweakId.NO_MEMORY_PROFILING -> R.string.tweak_profiling_text
    TweakId.KEEP_ACTIVITIES -> R.string.tweak_activities_text
    TweakId.NO_DEBUG_MARKS -> R.string.tweak_marks_text
    TweakId.NO_SPEED_LIMIT -> R.string.tweak_download_text
    TweakId.NO_IDLE_DATA -> R.string.tweak_idle_data_text
    TweakId.ADAPTIVE_BATTERY -> R.string.tweak_adaptive_text
    TweakId.NO_STAY_AWAKE -> R.string.tweak_awake_text
    TweakId.NO_ALWAYS_ON -> R.string.tweak_always_on_text
    TweakId.NO_TAP_TO_WAKE -> R.string.tweak_tap_wake_text
    TweakId.TETHER_OFFLOAD -> R.string.tweak_tether_text
}
