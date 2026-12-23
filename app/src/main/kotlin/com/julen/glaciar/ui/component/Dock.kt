package com.julen.glaciar.ui.component

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.julen.glaciar.R
import com.julen.glaciar.ui.glass.glassRim
import com.julen.glaciar.ui.theme.tabular
import com.kyant.shapes.RoundedRectangle
import kotlinx.coroutines.delay

/**
 * Lo que hay marcado en una lista y qué se puede hacer con ello.
 * @param all null cuando ya está todo marcado. @param second otra cosa que se puede hacer con lo mismo, menos drástica.
 */
class Selection(
    val summary: String,
    val action: String,
    val onAction: () -> Unit,
    val onClear: () -> Unit,
    val all: (() -> Unit)? = null,
    val busy: Boolean = false,
    val danger: Boolean = false,
    val second: Pair<String, () -> Unit>? = null,
)

/** Añade o quita un elemento de lo marcado. */
fun <T> Set<T>.flip(item: T): Set<T> = if (item in this) this - item else this + item

/**
 * Lista de una pantalla con su zona flotante. Lo marcado y el resultado de la última acción se ven siempre, aunque la
 * tarjeta de arriba haya quedado fuera al desplazar.
 */
@Composable
fun GlassList(
    modifier: Modifier = Modifier,
    state: LazyListState = rememberLazyListState(),
    selection: Selection? = null,
    result: String? = null,
    spacing: androidx.compose.ui.unit.Dp = 12.dp,
    content: LazyListScope.() -> Unit,
) = Box(modifier.fillMaxSize()) {
    LazyColumn(Modifier.fillMaxSize(), state, contentPadding = LocalScreenPadding.current, verticalArrangement = Arrangement.spacedBy(spacing)) {
        content()
        // Hueco para que la última fila no quede debajo de la barra de selección.
        if (selection != null) item("dock-space") { Spacer(Modifier.height(96.dp)) }
    }
    Dock(state, selection, result)
}

@Composable
private fun BoxScope.Dock(list: LazyListState, selection: Selection?, result: String?) {
    val padding = LocalScreenPadding.current
    val direction = LocalLayoutDirection.current
    val scrolled by remember(list) { derivedStateOf { list.firstVisibleItemIndex > 1 } }
    var notice by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(result) {
        notice = result.takeIf { scrolled }
        if (notice != null) { delay(NOTICE_MS); notice = null }
    }
    // Lo último que se enseñó sigue dibujándose mientras la barra se va.
    var shown by remember { mutableStateOf(selection) }
    if (selection != null && shown !== selection) shown = selection
    Column(
        Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(
            start = padding.calculateStartPadding(direction), end = padding.calculateEndPadding(direction),
            bottom = (padding.calculateBottomPadding() - 14.dp).coerceAtLeast(0.dp),
        ),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        AnimatedVisibility(notice != null, enter = fadeIn() + slideInVertically { it / 2 }, exit = fadeOut() + slideOutVertically { it / 2 }) {
            Floating { Text(notice.orEmpty(), Modifier.padding(horizontal = 20.dp, vertical = 16.dp).semantics { liveRegion = LiveRegionMode.Polite }, style = MaterialTheme.typography.titleSmall) }
        }
        AnimatedVisibility(selection != null, enter = fadeIn() + slideInVertically { it / 2 }, exit = fadeOut() + slideOutVertically { it / 2 }) {
            shown?.let { s -> Floating { SelectionRow(s) } }
        }
    }
}

@Composable
private fun SelectionRow(selection: Selection) = Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(selection.summary, Modifier.weight(1f).padding(start = 10.dp), style = MaterialTheme.typography.titleSmall.tabular)
        if (!selection.busy) {
            selection.all?.let { TextAction(stringResource(R.string.select_all), it) }
            TextAction(stringResource(R.string.select_none), selection.onClear)
        }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
        if (!selection.busy) selection.second?.let { (text, onClick) -> SoftButton(text, onClick, Modifier.weight(1f)) }
        GlassButton(
            selection.action, selection.onAction, Modifier.weight(1f), busy = selection.busy,
            color = if (selection.danger) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
            contentColor = if (selection.danger) MaterialTheme.colorScheme.onError else MaterialTheme.colorScheme.onPrimary,
        )
    }
}

/** Opaca a propósito: flota sobre filas de texto y tiene que leerse sin esfuerzo. */
@Composable
private fun Floating(content: @Composable () -> Unit) {
    val shape = remember { RoundedRectangle(30.dp) }
    Box(
        Modifier.fillMaxWidth().shadow(18.dp, shape, clip = false).clip(shape)
            .background(MaterialTheme.colorScheme.surfaceContainerHigh).border(1.dp, glassRim(), shape),
    ) { content() }
}

private const val NOTICE_MS = 5_000L
