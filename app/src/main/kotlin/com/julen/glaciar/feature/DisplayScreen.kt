package com.julen.glaciar.feature

import android.os.SystemClock
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.julen.glaciar.AppContainer
import com.julen.glaciar.R
import com.julen.glaciar.core.system.TrialEnd
import com.julen.glaciar.domain.DisplayNow
import com.julen.glaciar.domain.DisplayRules
import com.julen.glaciar.ui.component.Fact
import com.julen.glaciar.ui.component.Failed
import com.julen.glaciar.ui.component.GlassButton
import com.julen.glaciar.ui.component.GlassList
import com.julen.glaciar.ui.component.Hint
import com.julen.glaciar.ui.component.Loading
import com.julen.glaciar.ui.component.ResultLine
import com.julen.glaciar.ui.component.Segments
import com.julen.glaciar.ui.component.SoftButton
import com.julen.glaciar.ui.glass.Panel
import com.kyant.shapes.RoundedRectangle
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

enum class DisplayResult { FAILED, KEPT, WENT_BACK, UNKNOWN, UNDO_FAILED }

private fun TrialEnd.result() = when (this) { TrialEnd.KEPT -> DisplayResult.KEPT; TrialEnd.WENT_BACK -> DisplayResult.WENT_BACK; TrialEnd.UNKNOWN -> DisplayResult.UNKNOWN }

/** @param scale y @param zoom lo elegido en pantalla, todavía sin aplicar. Null = lo que hay ahora. */
data class DisplayState(
    val now: DisplayNow? = null, val changeable: Boolean = true, val ours: Boolean = false, val failed: Boolean = false, val scale: Int? = null, val zoom: Int? = null,
    val busy: Boolean = false, val result: DisplayResult? = null,
)

class DisplayViewModel(private val container: AppContainer) : ViewModel() {
    val state = MutableStateFlow(DisplayState())
    val trialEnds = container.display.trialEnds

    fun refresh() { read({ state.update { it.copy(failed = it.now == null) } }) { reload() } }

    private suspend fun reload() {
        // Si una prueba anterior no pudo volver, este es el momento de insistir.
        container.display.recover()
        val now = container.display.now()
        val ours = container.display.isChangedByUs()
        state.update { it.copy(now = now ?: it.now, changeable = now?.let(container.display::canChange) ?: it.changeable, ours = ours, failed = now == null) }
    }

    fun scale(value: Int) = state.update { it.copy(scale = value, result = null) }
    fun zoom(value: Int) = state.update { it.copy(zoom = value, result = null) }

    fun tryOut(scale: Int, zoom: Int) = change { if (container.display.tryOut(scale, zoom)) null else DisplayResult.FAILED }
    fun keep() = change { container.display.keep().result() }
    fun cancel() = change { container.display.cancel().result() }
    fun undo() = change { if (container.display.undo()) DisplayResult.WENT_BACK else DisplayResult.UNDO_FAILED }

    private fun change(block: suspend () -> DisplayResult?) {
        if (state.value.busy) return
        state.update { it.copy(busy = true, result = null) }
        container.scope.launch {
            try {
                val result = block()
                reload()
                // Al terminar, lo elegido vuelve a ser lo que hay puesto.
                state.update { if (result == null) it else it.copy(result = result, scale = null, zoom = null) }
            } finally {
                state.update { it.copy(busy = false) }
            }
        }
    }
}

@Composable
fun DisplayScreen(container: AppContainer, onBack: () -> Unit) {
    val vm = viewModel { DisplayViewModel(container) }
    val state by vm.state.collectAsStateWithLifecycle()
    val trialEnds by vm.trialEnds.collectAsStateWithLifecycle()
    val access = rememberAccess(container)
    WhenVisible(access, trialEnds) { vm.refresh() }

    val result = when (state.result) {
        null -> null
        DisplayResult.FAILED -> stringResource(R.string.display_failed)
        DisplayResult.KEPT -> stringResource(R.string.display_kept)
        DisplayResult.WENT_BACK -> stringResource(R.string.display_back)
        DisplayResult.UNKNOWN -> stringResource(R.string.display_unknown)
        DisplayResult.UNDO_FAILED -> stringResource(R.string.undo_failed)
    }
    GlassList(result = result) {
        item("title") { BackTitle(stringResource(R.string.tool_display), onBack) }
        if (access != Access.READY) { item("access") { AccessCard(container, access) }; return@GlassList }
        val now = state.now
        if (now == null || state.failed) {
            item("wait") { if (state.failed) Failed(stringResource(R.string.display_unreadable), vm::refresh) else Loading(stringResource(R.string.display_loading), rows = 2) }
            return@GlassList
        }
        item("now") {
            Panel {
                Text(stringResource(R.string.display_title), style = MaterialTheme.typography.titleLarge)
                Hint(stringResource(R.string.display_text), Modifier.padding(top = 6.dp, bottom = 14.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                    Fact(stringResource(R.string.display_resolution), "${now.size.width} × ${now.size.height}")
                    Fact(stringResource(R.string.display_density), now.dpi.toString())
                }
                ResultLine(result)
                if (state.ours) { Spacer(Modifier.height(14.dp)); SoftButton(stringResource(R.string.display_undo), vm::undo, enabled = !state.busy && trialEnds == null) }
            }
        }
        if (!state.changeable) { item("other") { Hint(stringResource(R.string.display_other), Modifier.padding(8.dp)) }; return@GlassList }
        item("choose") { Chooser(now, state, vm) }
        item("care") { Hint(stringResource(R.string.display_care), Modifier.padding(horizontal = 8.dp)) }
    }
    trialEnds?.let { TrialDialog(it, state.busy, vm::keep, vm::cancel) }
}

@Composable
private fun Chooser(now: DisplayNow, state: DisplayState, vm: DisplayViewModel) = Panel {
    val currentScale = DisplayRules.scaleOf(now) ?: 100
    val currentZoom = DisplayRules.zoomOf(now)
    val scale = state.scale ?: currentScale
    val zooms = remember(now, scale) { DisplayRules.zooms(now, scale) }
    val zoom = (state.zoom ?: currentZoom)?.takeIf { it in zooms } ?: 100
    val size = DisplayRules.size(now.physical, scale)
    Text(stringResource(R.string.display_resolution), style = MaterialTheme.typography.titleMedium)
    Hint(
        if (scale == 100) stringResource(R.string.display_native, size.width, size.height)
        else stringResource(R.string.display_fewer, size.width, size.height, DisplayRules.fewerPixels(scale)),
        Modifier.padding(top = 4.dp, bottom = 10.dp),
    )
    Segments(DisplayRules.SCALES.map { stringResource(R.string.percent_whole, it) }, DisplayRules.SCALES.indexOf(scale), { vm.scale(DisplayRules.SCALES[it]) })
    Spacer(Modifier.height(18.dp))
    Text(stringResource(R.string.display_zoom), style = MaterialTheme.typography.titleMedium)
    Hint(stringResource(if (zoom < 100) R.string.zoom_small else if (zoom > 100) R.string.zoom_big else R.string.zoom_normal), Modifier.padding(top = 4.dp, bottom = 10.dp))
    Segments(zooms.map { stringResource(R.string.percent_whole, it) }, zooms.indexOf(zoom), { vm.zoom(zooms[it]) })
    Spacer(Modifier.height(18.dp))
    val target = DisplayRules.target(now, scale, zoom)
    GlassButton(
        stringResource(R.string.display_try, DisplayRules.TRIAL_SECONDS), { vm.tryOut(scale, zoom) }, Modifier.fillMaxWidth(),
        enabled = (target.size ?: now.physical) != now.size || (target.dpi ?: now.physicalDpi) != now.dpi, busy = state.busy,
    )
}

/** No se cierra tocando fuera: hay que decidir o esperar a que vuelva sola. */
@Composable
private fun TrialDialog(ends: Long, busy: Boolean, onKeep: () -> Unit, onCancel: () -> Unit) {
    var left by remember(ends) { mutableIntStateOf(secondsTo(ends)) }
    LaunchedEffect(ends) { while (left > 0) { delay(200); left = secondsTo(ends) } }
    AlertDialog(
        onDismissRequest = {}, shape = RoundedRectangle(32.dp), containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        title = { Text(stringResource(R.string.trial_title), style = MaterialTheme.typography.titleLarge) },
        text = { Text(stringResource(R.string.trial_text, left), style = MaterialTheme.typography.bodyMedium) },
        confirmButton = { TextButton(onKeep, enabled = !busy && left > 0) { Text(stringResource(R.string.trial_keep)) } },
        dismissButton = { TextButton(onCancel, enabled = !busy) { Text(stringResource(R.string.trial_back)) } },
    )
}

private fun secondsTo(at: Long) = ((at - SystemClock.elapsedRealtime() + 999) / 1000).toInt().coerceAtLeast(0)
