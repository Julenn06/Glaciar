package com.julen.glaciar.feature

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.julen.glaciar.AppContainer
import com.julen.glaciar.R
import com.julen.glaciar.core.system.SettingsSnapshot
import com.julen.glaciar.domain.Tweak
import com.julen.glaciar.domain.TweakGroup
import com.julen.glaciar.domain.TweakId
import com.julen.glaciar.domain.TweakState
import com.julen.glaciar.domain.Tweaks
import com.julen.glaciar.domain.UnusedApps
import com.julen.glaciar.ui.component.Chips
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
import com.julen.glaciar.ui.component.Toggle
import com.julen.glaciar.ui.glass.Panel
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class TuneState(
    val settings: SettingsSnapshot? = null,
    /** Aplicando varios a la vez. */
    val busy: Boolean = false,
    /** Interruptores a medio cambiar y a qué lado van: se ven ya donde se han puesto. */
    val working: Map<TweakId, Boolean> = emptyMap(),
    /** Los que el móvil no ha aceptado, con lo que ha pasado. */
    val failed: Map<TweakId, Int> = emptyMap(),
    /** Lo último que se ha pedido para varios a la vez. */
    val result: HiddenResult? = null,
    /** Hay algo fuera de los ajustes que también habría que devolver: la pantalla o el tope de los juegos. */
    val othersChanged: Boolean = false,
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
)

class TuneViewModel(private val container: AppContainer) : ViewModel() {
    val state = MutableStateFlow(TuneState())
    val knobsOurs = container.tweaks.knobsChangedByUs.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptySet())
    private var compileJob: Job? = null

    fun refresh() { read({ state.update { it.copy(unreadable = it.settings == null) } }) {
        reload()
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

    private suspend fun reload() {
        val settings = container.tweaks.snapshot()
        val others = container.hasOtherChanges()
        state.update { it.copy(settings = settings ?: it.settings, unreadable = settings == null, othersChanged = others) }
    }

    /** Un toque y puesto; otro y quitado. Se pueden tocar varios seguidos: el repositorio los hace en orden. */
    fun flip(id: TweakId, on: Boolean) {
        if (state.value.busy || id in state.value.working) return
        state.update { it.copy(working = it.working + (id to on), failed = it.failed - id, result = null) }
        container.scope.launch {
            try {
                val result = container.tweaks.set(id, on)
                val settings = container.tweaks.snapshot()
                // Sin poder releer no se sabe cómo ha quedado: se dice eso, y no que el móvil lo haya rechazado.
                val refused = result.checked && !result.ok
                state.update {
                    it.copy(
                        settings = settings ?: it.settings, unreadable = settings == null,
                        failed = if (refused) it.failed + (id to (result.dns?.message ?: R.string.hidden_failed)) else it.failed,
                    )
                }
            } finally {
                state.update { it.copy(working = it.working - id) }
            }
        }
    }

    fun apply(tweaks: List<Tweak>) = change { HiddenResult.Changed(container.tweaks.apply(tweaks).count, tweaks.size) }
    fun reapply(settings: SettingsSnapshot) = change { HiddenResult.Changed(container.tweaks.reapply(settings), settings.lostTweaks.size + settings.lostKnobs.size) }
    fun accept(settings: SettingsSnapshot) = change { if (container.tweaks.accept(settings)) null else HiddenResult.Changed(0, 1) }
    fun undoAll() = change { HiddenResult.Undone(container.undoEverything()) }

    /** El resultado sale a la vez que los interruptores ya cambiados: antes diría «aplicados» con la lista de antes. */
    private fun change(block: suspend () -> HiddenResult?) {
        if (state.value.busy || state.value.working.isNotEmpty()) return
        state.update { it.copy(busy = true, result = null, failed = emptyMap()) }
        container.scope.launch {
            try {
                val result = block()
                reload()
                state.update { it.copy(result = result) }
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

/** Todos los interruptores en un solo sitio. Lo que no se puede cambiar desde aquí queda aparte, al final. */
@Composable
fun TuneScreen(container: AppContainer, openTool: (Tool) -> Unit) {
    val vm = viewModel { TuneViewModel(container) }
    val state by vm.state.collectAsStateWithLifecycle()
    val knobsOurs by vm.knobsOurs.collectAsStateWithLifecycle()
    val access = rememberAccess(container)
    // 0 = todos; después, los grupos en su orden.
    var filter by rememberSaveable { mutableIntStateOf(0) }
    WhenVisible(access) { vm.refresh() }

    val result = state.result?.text()
    GlassList(result = result) {
        item("title") { ScreenTitle(stringResource(R.string.tab_tune)) }
        if (access != Access.READY) { item("access") { AccessCard(container, access) }; return@GlassList }
        val settings = state.settings
        if (settings == null || state.unreadable) {
            if (state.unreadable) item("unreadable") { Failed(stringResource(R.string.tweaks_unreadable), vm::refresh) }
            else item("loading") { Loading(stringResource(R.string.tweaks_loading)) }
            return@GlassList
        }
        val shown = Tweaks.all.filter { Tweaks.isShown(it, settings.tweaks[it.id], it.id in settings.ours) }
        fun isOn(id: TweakId) = state.working[id] ?: (settings.tweaks[id] == TweakState.APPLIED)
        val lost = settings.lostTweaks.size + settings.lostKnobs.size
        val busy = state.busy || state.working.isNotEmpty()
        if (lost > 0) item("lost") { LostCard(settings, lost, busy, { vm.reapply(settings) }, { vm.accept(settings) }) }
        item("auto") { SummaryCard(settings.pending, shown.count { isOn(it.id) }, shown.size, busy, state.busy, result) { vm.apply(settings.pending) } }
        item("filter") { Chips(listOf(stringResource(R.string.filter_all)) + TweakGroup.entries.map { stringResource(it.title) }, filter, { filter = it }) }
        TweakGroup.entries.forEachIndexed { i, group ->
            if (filter != 0 && filter != i + 1) return@forEachIndexed
            val tweaks = shown.filter { it.group == group }
            if (tweaks.isEmpty()) {
                if (filter != 0) item("none") { Hint(stringResource(R.string.tweaks_none), Modifier.padding(8.dp)) }
                return@forEachIndexed
            }
            if (filter == 0) item("group-$group", contentType = "section") { SectionTitle(stringResource(group.title)) }
            tweaks.forEach { tweak ->
                item(tweak.id.name, contentType = "tweak") {
                    TweakRow(tweak, isOn(tweak.id), enabled = !state.busy && tweak.id !in state.working, state.failed[tweak.id]) { vm.flip(tweak.id, it) }
                }
            }
            if (group == TweakGroup.FLUIDITY) item("compile") { CompileCard(state, vm) }
        }
        if (filter != 0) return@GlassList
        item("more") { SectionTitle(stringResource(R.string.tweaks_more)) }
        item("tools") {
            Panel(padding = 10.dp) {
                Tool.entries.filter { it.group == ToolGroup.DEEP || it.group == ToolGroup.SYSTEM }.forEach { tool ->
                    ListRow(stringResource(tool.title), stringResource(tool.text), leading = { ToolIcon(tool) }) { openTool(tool) }
                }
            }
        }
        if (settings.ours.isNotEmpty() || knobsOurs.isNotEmpty() || state.othersChanged) item("undo") { UndoEverything(enabled = !busy, vm::undoAll) }
    }
}

@Composable
private fun SummaryCard(pending: List<Tweak>, on: Int, total: Int, disabled: Boolean, applying: Boolean, result: String?, onApply: () -> Unit) = Panel {
    Text(
        if (pending.isEmpty()) stringResource(R.string.tweaks_all_done) else pluralStringResource(R.plurals.tweaks_pending, pending.size, pending.size),
        style = MaterialTheme.typography.titleLarge,
    )
    Hint(stringResource(R.string.tweaks_how, on, total), Modifier.padding(top = 6.dp))
    if (pending.isNotEmpty()) Hint(pending.map { stringResource(it.id.title) }.joinToString(" · "), Modifier.padding(top = 8.dp))
    ResultLine(result)
    if (pending.isNotEmpty()) {
        Spacer(Modifier.height(16.dp))
        GlassButton(stringResource(R.string.tweaks_apply_all), onApply, Modifier.fillMaxWidth(), enabled = !disabled || applying, busy = applying)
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
private fun TweakRow(tweak: Tweak, on: Boolean, enabled: Boolean, failed: Int?, onFlip: (Boolean) -> Unit) = Panel(radius = 24.dp, padding = 18.dp) {
    Toggle(
        stringResource(tweak.id.title), stringResource(tweak.id.text), on, enabled,
        note = if (tweak.recommended && !on) stringResource(R.string.tweak_recommended) else null, onChange = onFlip,
    )
    if (failed != null) Text(
        stringResource(failed), Modifier.padding(top = 8.dp).semantics { liveRegion = LiveRegionMode.Polite },
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error,
    )
}

internal val TweakGroup.title get() = when (this) {
    TweakGroup.FLUIDITY -> R.string.group_fluidity
    TweakGroup.BATTERY -> R.string.group_battery
    TweakGroup.PRIVACY -> R.string.group_privacy
    TweakGroup.SCREEN -> R.string.group_screen
    TweakGroup.NETWORK -> R.string.group_network
    TweakGroup.NOTICES -> R.string.group_notices
    TweakGroup.DEVELOPER -> R.string.group_developer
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
    TweakId.NO_TEXTURES -> R.string.tweak_textures
    TweakId.SPEED_MODE -> R.string.tweak_speed_mode
    TweakId.NO_SCREEN_WATCH -> R.string.tweak_screen_watch
    TweakId.NO_PICKUP_WAKE -> R.string.tweak_pickup
    TweakId.HIDE_GESTURE_LINE -> R.string.tweak_gesture_line
    TweakId.SHOW_NET_SPEED -> R.string.tweak_net_speed
    TweakId.ANY_SPLIT -> R.string.tweak_split
    TweakId.FAST_DOZE -> R.string.tweak_doze
    TweakId.DATA_SAVER -> R.string.tweak_data_saver
    TweakId.NO_WIFI_TO_DATA -> R.string.tweak_wifi_to_data
    TweakId.NO_OPEN_WIFI_NOTICE -> R.string.tweak_open_wifi
    TweakId.HIDE_LOCK_CONTENT -> R.string.tweak_lock_content
    TweakId.HIDE_PASSWORDS -> R.string.tweak_passwords
    TweakId.NO_SCREEN_READING -> R.string.tweak_screen_reading
    TweakId.CLIPBOARD_NOTICE -> R.string.tweak_clipboard
    TweakId.NO_CIRCLE_SEARCH -> R.string.tweak_circle
    TweakId.NO_SYSTEM_DOWNLOADS -> R.string.tweak_system_downloads
    TweakId.NO_TOUCH_SOUND -> R.string.tweak_touch_sound
    TweakId.NO_LOCK_SOUND -> R.string.tweak_lock_sound
    TweakId.NO_CHARGE_SOUND -> R.string.tweak_charge_sound
    TweakId.NO_TOUCH_VIBRATION -> R.string.tweak_touch_vibration
    TweakId.NO_KEY_VIBRATION -> R.string.tweak_key_vibration
    TweakId.NO_BUBBLES -> R.string.tweak_bubbles
    TweakId.KEEP_NOTICE_HISTORY -> R.string.tweak_notice_history
    TweakId.NO_CHILD_LIMIT -> R.string.tweak_child_limit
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
    TweakId.NO_TEXTURES -> R.string.tweak_textures_text
    TweakId.SPEED_MODE -> R.string.tweak_speed_mode_text
    TweakId.NO_SCREEN_WATCH -> R.string.tweak_screen_watch_text
    TweakId.NO_PICKUP_WAKE -> R.string.tweak_pickup_text
    TweakId.HIDE_GESTURE_LINE -> R.string.tweak_gesture_line_text
    TweakId.SHOW_NET_SPEED -> R.string.tweak_net_speed_text
    TweakId.ANY_SPLIT -> R.string.tweak_split_text
    TweakId.FAST_DOZE -> R.string.tweak_doze_text
    TweakId.DATA_SAVER -> R.string.tweak_data_saver_text
    TweakId.NO_WIFI_TO_DATA -> R.string.tweak_wifi_to_data_text
    TweakId.NO_OPEN_WIFI_NOTICE -> R.string.tweak_open_wifi_text
    TweakId.HIDE_LOCK_CONTENT -> R.string.tweak_lock_content_text
    TweakId.HIDE_PASSWORDS -> R.string.tweak_passwords_text
    TweakId.NO_SCREEN_READING -> R.string.tweak_screen_reading_text
    TweakId.CLIPBOARD_NOTICE -> R.string.tweak_clipboard_text
    TweakId.NO_CIRCLE_SEARCH -> R.string.tweak_circle_text
    TweakId.NO_SYSTEM_DOWNLOADS -> R.string.tweak_system_downloads_text
    TweakId.NO_TOUCH_SOUND -> R.string.tweak_touch_sound_text
    TweakId.NO_LOCK_SOUND -> R.string.tweak_lock_sound_text
    TweakId.NO_CHARGE_SOUND -> R.string.tweak_charge_sound_text
    TweakId.NO_TOUCH_VIBRATION -> R.string.tweak_touch_vibration_text
    TweakId.NO_KEY_VIBRATION -> R.string.tweak_key_vibration_text
    TweakId.NO_BUBBLES -> R.string.tweak_bubbles_text
    TweakId.KEEP_NOTICE_HISTORY -> R.string.tweak_notice_history_text
    TweakId.NO_CHILD_LIMIT -> R.string.tweak_child_limit_text
}
