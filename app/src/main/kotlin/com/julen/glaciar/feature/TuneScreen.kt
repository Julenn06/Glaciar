package com.julen.glaciar.feature

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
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
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.julen.glaciar.AppContainer
import com.julen.glaciar.R
import com.julen.glaciar.domain.DnsOutcome
import com.julen.glaciar.domain.Tweak
import com.julen.glaciar.domain.TweakGroup
import com.julen.glaciar.domain.TweakId
import com.julen.glaciar.domain.TweakState
import com.julen.glaciar.domain.Tweaks
import com.julen.glaciar.domain.UnusedApps
import com.julen.glaciar.ui.component.GlassButton
import com.julen.glaciar.ui.component.Hint
import com.julen.glaciar.ui.component.LevelTube
import com.julen.glaciar.ui.component.LocalScreenPadding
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
    val states: Map<TweakId, TweakState>? = null,
    val busy: Boolean = false,
    val applied: Int? = null,
    val undoFailed: Boolean = false,
    /** Shizuku está listo pero no se han podido leer los ajustes. */
    val unreadable: Boolean = false,
    /** Apps que se usan de verdad y siguen sin compilar; null mientras se consulta. */
    val slowApps: List<String>? = null,
    val compiling: Pair<Int, Int>? = null,
    val compiled: Int? = null,
    /** Apps que Android ha dejado igual por no tener aún perfil de uso. */
    val withoutProfile: Int = 0,
    val dns: DnsOutcome? = null,
)

class TuneViewModel(private val container: AppContainer) : ViewModel() {
    val state = MutableStateFlow(TuneState())
    val ours = container.tweaks.changedByUs.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptySet())
    private var compileJob: Job? = null

    fun refresh() = viewModelScope.launch(container.onError) {
        val states = container.tweaks.states()
        state.update { it.copy(states = states ?: it.states, unreadable = states == null) }
        if (state.value.compiling == null) loadSlowApps()
    }

    private suspend fun loadSlowApps() {
        val slow = container.cleaner.notOptimized() ?: return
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
                val states = container.tweaks.states()
                state.update { it.copy(states = states ?: it.states) }
            } finally {
                state.update { it.copy(busy = false) }
            }
        }
    }

    fun compile() {
        val packages = state.value.slowApps.orEmpty()
        if (state.value.compiling != null || packages.isEmpty()) return
        state.update { it.copy(compiling = 0 to packages.size, compiled = null) }
        compileJob = container.scope.launch {
            try {
                val result = container.cleaner.compile(packages) { done -> state.update { it.copy(compiling = done to packages.size) } }
                state.update { it.copy(compiled = result.count, withoutProfile = if (result.ok) packages.size - result.count else 0) }
            } finally {
                state.update { it.copy(compiling = null) }
            }
            loadSlowApps()
        }
    }

    fun cancelCompile() = compileJob?.cancel()
}

@Composable
fun TuneScreen(container: AppContainer) {
    val vm = viewModel { TuneViewModel(container) }
    val state by vm.state.collectAsStateWithLifecycle()
    val ours by vm.ours.collectAsStateWithLifecycle()
    val access = rememberAccess(container)
    WhenVisible(access) { vm.refresh() }

    LazyColumn(contentPadding = LocalScreenPadding.current, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item("title") { ScreenTitle(stringResource(R.string.tab_tune)) }
        if (access != Access.READY) { item("access") { AccessCard(container, access) }; return@LazyColumn }
        val states = state.states
        if (states == null) {
            if (state.unreadable) item("unreadable") {
                Panel {
                    Hint(stringResource(R.string.tweaks_unreadable))
                    Spacer(Modifier.height(14.dp))
                    SoftButton(stringResource(R.string.retry), { vm.refresh() })
                }
            }
            return@LazyColumn
        }
        val pending = Tweaks.all.filter { it.recommended && states[it.id] == TweakState.NOT_APPLIED }
        item("auto") {
            Panel {
                Text(
                    if (pending.isEmpty()) stringResource(R.string.tweaks_all_done) else pluralStringResource(R.plurals.tweaks_pending, pending.size, pending.size),
                    style = MaterialTheme.typography.titleLarge,
                )
                Spacer(Modifier.height(6.dp))
                Hint(stringResource(if (pending.isEmpty()) R.string.tweaks_all_done_text else R.string.tweaks_pending_text))
                ResultLine(
                    when (val n = state.applied) {
                        null -> if (state.undoFailed) stringResource(R.string.undo_failed) else null
                        0 -> stringResource(state.dns?.message ?: R.string.tweaks_failed)
                        else -> pluralStringResource(R.plurals.result_tweaks, n, n)
                    },
                )
                if (pending.isNotEmpty()) {
                    Spacer(Modifier.height(16.dp))
                    GlassButton(stringResource(R.string.tweaks_apply_all), { vm.apply(pending) }, Modifier.fillMaxWidth(), busy = state.busy)
                }
            }
        }
        item("compile") { CompileCard(state, vm) }
        TweakGroup.entries.forEach { group ->
            val tweaks = Tweaks.all.filter { it.group == group && states[it.id] != TweakState.UNAVAILABLE }
            if (tweaks.isEmpty()) return@forEach
            item("group-$group") { SectionTitle(stringResource(when (group) { TweakGroup.FLUIDITY -> R.string.group_fluidity; TweakGroup.BATTERY -> R.string.group_battery; TweakGroup.PRIVACY -> R.string.group_privacy })) }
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
                slow == null -> stringResource(R.string.compile_checking)
                slow.isEmpty() -> stringResource(R.string.compile_none)
                else -> pluralStringResource(R.plurals.compile_text, slow.size, slow.size)
            },
        )
        if (progress != null) { Spacer(Modifier.height(12.dp)); LevelTube(progress.first.toFloat() / progress.second) }
        ResultLine(state.compiled?.let { pluralStringResource(R.plurals.result_compile, it, it) })
        if (state.withoutProfile > 0) Hint(pluralStringResource(R.plurals.compile_no_profile, state.withoutProfile, state.withoutProfile))
        Spacer(Modifier.height(14.dp))
        if (progress != null) SoftButton(stringResource(R.string.cancel), { vm.cancelCompile() })
        else if (!slow.isNullOrEmpty()) SoftButton(stringResource(R.string.compile_action), vm::compile)
    }
}

@Composable
private fun TweakCard(tweak: Tweak, applied: Boolean, ours: Boolean, busy: Boolean, onApply: () -> Unit, onUndo: () -> Unit) {
    Panel(radius = 24.dp, padding = 18.dp) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Column(Modifier.weight(1f)) {
                Text(stringResource(tweak.id.title), style = MaterialTheme.typography.titleSmall)
                Hint(stringResource(tweak.id.text))
                if (!tweak.recommended && !applied) Text(stringResource(R.string.tweak_optional), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.tertiary)
            }
            when {
                ours -> SoftButton(stringResource(R.string.undo), onUndo, enabled = !busy)
                applied -> Icon(Icons.Rounded.CheckCircle, stringResource(R.string.tweak_applied), tint = MaterialTheme.colorScheme.primary)
                else -> SoftButton(stringResource(R.string.apply), onApply, enabled = !busy)
            }
        }
    }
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
}
