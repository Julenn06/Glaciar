package com.julen.glaciar.feature

import android.content.Context
import android.text.format.DateUtils
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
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
import com.julen.glaciar.core.system.CapReading
import com.julen.glaciar.core.system.SettingsSnapshot
import com.julen.glaciar.domain.Knob
import com.julen.glaciar.domain.KnobId
import com.julen.glaciar.domain.KnobReading
import com.julen.glaciar.domain.Knobs
import com.julen.glaciar.domain.Profile
import com.julen.glaciar.domain.ProfileChanges
import com.julen.glaciar.domain.ProfileId
import com.julen.glaciar.domain.Profiles
import com.julen.glaciar.domain.Tweak
import com.julen.glaciar.domain.TweakGroup
import com.julen.glaciar.domain.TweakId
import com.julen.glaciar.domain.TweakState
import com.julen.glaciar.domain.Tweaks
import com.julen.glaciar.ui.component.Confirm
import com.julen.glaciar.ui.component.Failed
import com.julen.glaciar.ui.component.GlassButton
import com.julen.glaciar.ui.component.GlassList
import com.julen.glaciar.ui.component.GlassSheet
import com.julen.glaciar.ui.component.Hint
import com.julen.glaciar.ui.component.ListRow
import com.julen.glaciar.ui.component.Loading
import com.julen.glaciar.ui.component.ResultLine
import com.julen.glaciar.ui.component.SectionTitle
import com.julen.glaciar.ui.component.SoftButton
import com.julen.glaciar.ui.component.Toggle
import com.julen.glaciar.ui.glass.Panel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Lo último que se ha pedido. [done] de [total] es lo que el sistema ha confirmado. */
sealed interface HiddenResult {
    data class Changed(val done: Int, val total: Int) : HiddenResult
    data class Undone(val ok: Boolean) : HiddenResult
    data object MarksCleared : HiddenResult
}

data class HiddenState(
    val settings: SettingsSnapshot? = null,
    val unreadable: Boolean = false,
    val marks: List<String> = emptyList(),
    /** Hay algo fuera de los ajustes que también habría que devolver: la pantalla o el tope de los juegos. */
    val othersChanged: Boolean = false,
    val busy: Boolean = false,
    val result: HiddenResult? = null,
)

class HiddenViewModel(private val container: AppContainer) : ViewModel() {
    val state = MutableStateFlow(HiddenState())
    val knobs = container.tweaks.knobs
    val profiles = Profiles.all(container.maxHz)
    val lastProfile = container.preferences.lastProfile.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)
    val knobsOurs = container.tweaks.knobsChangedByUs.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptySet())

    fun refresh() { read({ state.update { it.copy(unreadable = it.settings == null) } }) { reload() } }

    private suspend fun reload() {
        val settings = container.tweaks.snapshot()
        val marks = container.tweaks.debugMarks()
        val others = container.display.isChangedByUs() || container.preferences.areGamesFree()
        state.update { it.copy(settings = settings ?: it.settings, unreadable = settings == null, marks = marks ?: it.marks, othersChanged = others) }
    }

    fun changes(profile: Profile, settings: SettingsSnapshot): ProfileChanges = Profiles.changes(profile, settings.tweaks, settings.knobs, settings.ours)

    fun apply(id: ProfileId, changes: ProfileChanges) = change {
        container.preferences.setLastProfile(id)
        // Sin nada que cambiar, elegirlo ya es tenerlo.
        if (changes.count == 0) null else HiddenResult.Changed(container.tweaks.apply(changes), changes.count)
    }
    fun apply(tweak: Tweak) = change { HiddenResult.Changed(container.tweaks.apply(listOf(tweak)).count, 1) }
    fun set(id: KnobId, option: String) = change { HiddenResult.Changed(if (container.tweaks.set(id, option)) 1 else 0, 1) }
    fun undo(id: TweakId) = change { HiddenResult.Undone(container.tweaks.undo(id)) }
    fun undo(id: KnobId) = change { HiddenResult.Undone(container.tweaks.undo(id)) }
    fun clearMarks() = change { if (container.tweaks.clearDebugMarks()) HiddenResult.MarksCleared else HiddenResult.Changed(0, 1) }

    fun reapply(settings: SettingsSnapshot) = change { HiddenResult.Changed(container.tweaks.reapply(settings), settings.lostTweaks.size + settings.lostKnobs.size) }
    fun accept(settings: SettingsSnapshot) = change { if (container.tweaks.accept(settings)) null else HiddenResult.Changed(0, 1) }

    fun undoAll() = change {
        val settings = container.tweaks.undoAll()
        val display = container.display.undo()
        val games = !container.preferences.areGamesFree() || container.games.setCapLifted(false)
        HiddenResult.Undone(settings && display && games)
    }

    private fun change(block: suspend () -> HiddenResult?) {
        if (state.value.busy) return
        state.update { it.copy(busy = true, result = null) }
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
}

@Composable
fun HiddenScreen(container: AppContainer, onBack: () -> Unit) {
    val vm = viewModel { HiddenViewModel(container) }
    val state by vm.state.collectAsStateWithLifecycle()
    val lastProfile by vm.lastProfile.collectAsStateWithLifecycle()
    val knobsOurs by vm.knobsOurs.collectAsStateWithLifecycle()
    val access = rememberAccess(container)
    val context = LocalContext.current
    var openKnob by remember { mutableStateOf<KnobId?>(null) }
    var openProfile by remember { mutableStateOf<Profile?>(null) }
    var confirmUndo by remember { mutableStateOf(false) }
    WhenVisible(access) { vm.refresh() }

    val result = state.result?.text()
    GlassList(result = result) {
        item("title") { BackTitle(stringResource(R.string.tool_hidden), onBack) }
        if (access != Access.READY) { item("access") { AccessCard(container, access) }; return@GlassList }
        val settings = state.settings
        if (settings == null || state.unreadable) {
            if (state.unreadable) item("unreadable") { Failed(stringResource(R.string.tweaks_unreadable), vm::refresh) }
            else item("loading") { Loading(stringResource(R.string.tweaks_loading)) }
            return@GlassList
        }
        val lost = settings.lostTweaks.size + settings.lostKnobs.size
        if (lost > 0) item("lost") { LostCard(settings, lost, state.busy, { vm.reapply(settings) }, { vm.accept(settings) }) }
        val active = Profiles.active(vm.profiles.filter { vm.changes(it, settings).count == 0 }.map { it.id }.toSet(), lastProfile)
        item("profiles") {
            Panel {
                Text(stringResource(R.string.profiles_title), style = MaterialTheme.typography.titleLarge)
                Hint(stringResource(R.string.profiles_text), Modifier.padding(top = 6.dp, bottom = 8.dp))
                vm.profiles.forEach { profile ->
                    ListRow(
                        stringResource(profile.id.title), stringResource(if (profile.id == ProfileId.FLUID && settings.vendorRefresh) R.string.profile_fluid_vendor else profile.id.text), checked = profile.id == active, single = true,
                        onClick = {
                            val changes = vm.changes(profile, settings)
                            if (!state.busy && profile.id != active) { if (changes.count == 0) vm.apply(profile.id, changes) else openProfile = profile }
                        },
                    )
                }
                ResultLine(result)
            }
        }
        item("knobs") { SectionTitle(stringResource(R.string.knobs_title)) }
        if (settings.cooling) item("cooling") { Hint(stringResource(R.string.knobs_cooling), Modifier.padding(horizontal = 4.dp)) }
        vm.knobs.forEach { knob ->
            val reading = settings.knobs[knob.id] ?: return@forEach
            item(knob.id.name, contentType = "knob") { KnobCard(knob.id, knob.id.label(context, reading), knob.id in knobsOurs, state.busy, { openKnob = knob.id }, { vm.undo(knob.id) }) }
        }
        item("cap") { GameCapCard(container) }
        TweakGroup.entries.filter { it.hidden }.forEach { group ->
            val tweaks = Tweaks.all.filter { it.group == group && settings.tweaks[it.id] != TweakState.UNAVAILABLE }
            if (tweaks.isEmpty()) return@forEach
            item("group-$group") { SectionTitle(stringResource(group.title)) }
            tweaks.forEach { tweak ->
                item(tweak.id.name, contentType = "tweak") {
                    TweakCard(tweak, settings.tweaks[tweak.id] == TweakState.APPLIED, tweak.id in settings.ours, state.busy, { vm.apply(tweak) }, { vm.undo(tweak.id) })
                }
            }
        }
        if (state.marks.isNotEmpty()) item("marks") {
            Panel {
                Text(stringResource(R.string.marks_title), style = MaterialTheme.typography.titleMedium)
                Hint(stringResource(R.string.marks_text, state.marks.joinToString(", ") { it.substringAfterLast('.') }), Modifier.padding(top = 6.dp, bottom = 14.dp))
                SoftButton(stringResource(R.string.marks_clear), vm::clearMarks, enabled = !state.busy)
            }
        }
        item("myths") {
            Panel {
                Text(stringResource(R.string.myths_title), style = MaterialTheme.typography.titleMedium)
                Hint(stringResource(R.string.myths_text), Modifier.padding(top = 6.dp))
            }
        }
        if (settings.ours.isNotEmpty() || knobsOurs.isNotEmpty() || state.othersChanged) item("undo") {
            SoftButton(stringResource(R.string.undo_everything), { confirmUndo = true }, Modifier.fillMaxWidth(), enabled = !state.busy)
        }
    }

    val settings = state.settings
    openKnob?.let { id ->
        val knob = vm.knobs.first { it.id == id }
        val now = settings?.knobs?.get(id)
        KnobSheet(knob, now, { openKnob = null }) { option -> vm.set(id, option) }
    }
    openProfile?.let { profile ->
        if (settings != null) ProfileSheet(profile, vm.changes(profile, settings), { openProfile = null }) { vm.apply(profile.id, it) }
    }
    if (confirmUndo) Confirm(stringResource(R.string.undo_everything), stringResource(R.string.undo_everything_text), stringResource(R.string.undo), vm::undoAll, { confirmUndo = false })
}

@Composable
private fun HiddenResult.text(): String = when (this) {
    is HiddenResult.Changed -> when (done) {
        0 -> stringResource(R.string.hidden_failed)
        total -> pluralStringResource(R.plurals.result_tweaks, done, done)
        else -> stringResource(R.string.hidden_partly, done, total)
    }
    is HiddenResult.Undone -> stringResource(if (ok) R.string.hidden_undone else R.string.undo_failed)
    HiddenResult.MarksCleared -> stringResource(R.string.marks_done)
}

/** Algo que se dejó puesto y ya no está. Se dice qué es: puede haber sido una actualización o la propia persona. */
@Composable
private fun LostCard(settings: SettingsSnapshot, count: Int, busy: Boolean, onReapply: () -> Unit, onAccept: () -> Unit) = Panel {
    val names = settings.lostTweaks.map { stringResource(it.title) } + settings.lostKnobs.map { stringResource(it.title) }
    Text(pluralStringResource(R.plurals.lost_title, count, count), style = MaterialTheme.typography.titleMedium)
    Hint(stringResource(R.string.lost_text, names.joinToString(" · ")), Modifier.padding(top = 6.dp, bottom = 14.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        SoftButton(stringResource(R.string.lost_reapply), onReapply, enabled = !busy)
        SoftButton(stringResource(R.string.lost_accept), onAccept, enabled = !busy)
    }
}

@Composable
private fun KnobCard(id: KnobId, value: String, ours: Boolean, busy: Boolean, onOpen: () -> Unit, onUndo: () -> Unit) {
    val name = stringResource(id.title)
    val undo = stringResource(R.string.undo)
    Panel(radius = 24.dp, padding = 18.dp, onClick = if (busy) null else onOpen) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Column(Modifier.weight(1f)) {
                Text(name, style = MaterialTheme.typography.titleSmall)
                Text(value, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
                Hint(stringResource(id.text))
            }
            if (ours) SoftButton(undo, onUndo, Modifier.semantics { contentDescription = "$undo: $name" }, enabled = !busy)
        }
    }
}

@Composable
private fun KnobSheet(knob: Knob, now: KnobReading?, onClose: () -> Unit, onChoose: (String) -> Unit) = GlassSheet(onClose) { close ->
    val context = LocalContext.current
    Text(stringResource(knob.id.title), Modifier.padding(start = 4.dp, bottom = 4.dp), style = MaterialTheme.typography.titleLarge)
    Hint(stringResource(knob.id.text), Modifier.padding(start = 4.dp, end = 4.dp, bottom = 6.dp))
    knob.options.forEach { option ->
        val chosen = now?.option == option
        ListRow(knob.id.label(context, KnobReading(option, option)), knob.id.note(option)?.let { stringResource(it) }, checked = chosen, single = true, onClick = { close { if (!chosen) onChoose(option) } })
    }
}

/** Antes de cambiar nada se enseña todo lo que va a cambiar. */
@Composable
private fun ProfileSheet(profile: Profile, changes: ProfileChanges, onClose: () -> Unit, onApply: (ProfileChanges) -> Unit) = GlassSheet(onClose) { close ->
    val context = LocalContext.current
    Text(stringResource(profile.id.title), Modifier.padding(start = 4.dp), style = MaterialTheme.typography.titleLarge)
    Hint(stringResource(R.string.profile_preview), Modifier.padding(start = 4.dp, end = 4.dp, bottom = 6.dp))
    changes.knobs.forEach { (id, option) -> ListRow(stringResource(id.title), id.label(context, KnobReading(option, option))) }
    changes.on.forEach { ListRow(stringResource(it.id.title), stringResource(R.string.profile_on)) }
    changes.release.forEach { ListRow(stringResource(it.title), stringResource(R.string.profile_release)) }
    Spacer(Modifier.height(12.dp))
    GlassButton(stringResource(R.string.apply), { close { onApply(changes) } }, Modifier.fillMaxWidth())
}

data class GameCapState(val reading: CapReading? = null, val busy: Boolean = false, val failed: Boolean = false)

class GameCapViewModel(private val container: AppContainer) : ViewModel() {
    val state = MutableStateFlow(GameCapState())

    fun refresh() { read({}) { val now = container.games.cap(); state.update { it.copy(reading = now ?: it.reading) } } }

    fun set(lifted: Boolean) {
        if (state.value.busy) return
        state.update { it.copy(busy = true, failed = false) }
        container.scope.launch {
            try {
                val ok = container.games.setCapLifted(lifted)
                val now = container.games.cap()
                state.update { it.copy(reading = now ?: it.reading, failed = !ok) }
            } finally {
                state.update { it.copy(busy = false) }
            }
        }
    }
}

/** No se enseña si el móvil no pone tope o si su pantalla no pasa de él: no serviría de nada. */
@Composable
internal fun GameCapCard(container: AppContainer) {
    val vm = viewModel { GameCapViewModel(container) }
    val state by vm.state.collectAsStateWithLifecycle()
    WhenVisible(rememberAccess(container)) { vm.refresh() }
    val reading = state.reading ?: return
    val limit = reading.limit ?: return
    if (container.maxHz <= limit) return
    Panel(radius = 24.dp, padding = 18.dp) {
        Toggle(stringResource(R.string.cap_title, limit), stringResource(R.string.cap_text, limit), reading.lifted, enabled = !state.busy, onChange = vm::set)
        ResultLine(if (state.failed) stringResource(R.string.hidden_failed) else null)
    }
}

internal val KnobId.title get() = when (this) {
    KnobId.ANIMATION_SPEED -> R.string.knob_animations
    KnobId.HOME_ANIMATION -> R.string.knob_home
    KnobId.STEADY_REFRESH -> R.string.knob_refresh
    KnobId.TOUCH_HOLD -> R.string.knob_hold
    KnobId.SCREEN_OFF -> R.string.knob_screen_off
}

private val KnobId.text get() = when (this) {
    KnobId.ANIMATION_SPEED -> R.string.knob_animations_text
    KnobId.HOME_ANIMATION -> R.string.knob_home_text
    KnobId.STEADY_REFRESH -> R.string.knob_refresh_text
    KnobId.TOUCH_HOLD -> R.string.knob_hold_text
    KnobId.SCREEN_OFF -> R.string.knob_screen_off_text
}

/** Aclaración solo en las opciones que tienen un coste o un aviso propio. */
private fun KnobId.note(option: String): Int? = when (this) {
    KnobId.ANIMATION_SPEED -> if (option == "0") R.string.knob_animations_none else null
    KnobId.STEADY_REFRESH -> if (option == Knobs.AUTO) R.string.knob_refresh_auto else R.string.knob_refresh_max
    else -> null
}

/** Lo que hay puesto, en palabras. Un valor que no está en la lista se dice igual, sin redondearlo al más parecido. */
internal fun KnobId.label(context: Context, reading: KnobReading): String {
    val option = reading.option ?: reading.raw ?: return context.getString(if (this == KnobId.ANIMATION_SPEED) R.string.knob_mixed else R.string.knob_unknown)
    val number = option.toFloatOrNull() ?: return context.getString(R.string.knob_other, option)
    if (reading.option == null) return when (this) {
        KnobId.STEADY_REFRESH -> context.getString(R.string.refresh_from, number)
        KnobId.TOUCH_HOLD -> context.getString(R.string.milliseconds, number)
        KnobId.SCREEN_OFF -> if (number >= DateUtils.DAY_IN_MILLIS) context.getString(R.string.screen_never) else screenOff(context, number.toLong())
        else -> context.getString(R.string.knob_other, option)
    }
    return when (this) {
        KnobId.ANIMATION_SPEED -> context.getString(
            when (option) { "0" -> R.string.speed_none; "0.25" -> R.string.speed_fastest; "0.5" -> R.string.speed_fast; "0.75" -> R.string.speed_quick; else -> R.string.speed_normal },
        )
        KnobId.HOME_ANIMATION -> context.getString(when (option) { "0" -> R.string.home_calm; "1" -> R.string.home_balanced; else -> R.string.home_fast })
        KnobId.STEADY_REFRESH -> if (option == Knobs.AUTO) context.getString(R.string.refresh_auto) else context.getString(R.string.refresh_always, option)
        KnobId.TOUCH_HOLD -> context.getString(R.string.milliseconds, number)
        KnobId.SCREEN_OFF -> screenOff(context, number.toLong())
    }
}

private fun screenOff(context: Context, ms: Long): String {
    val seconds = (ms / 1000).toInt()
    return if (seconds < 60 || seconds % 60 != 0) context.getString(R.string.seconds_short, seconds) else context.getString(R.string.minutes, seconds / 60)
}

private val ProfileId.title get() = when (this) {
    ProfileId.FLUID -> R.string.profile_fluid
    ProfileId.BALANCED -> R.string.profile_balanced
    ProfileId.SAVER -> R.string.profile_saver
}

private val ProfileId.text get() = when (this) {
    ProfileId.FLUID -> R.string.profile_fluid_text
    ProfileId.BALANCED -> R.string.profile_balanced_text
    ProfileId.SAVER -> R.string.profile_saver_text
}
