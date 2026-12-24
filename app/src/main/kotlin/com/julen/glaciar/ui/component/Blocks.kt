package com.julen.glaciar.ui.component

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Sort
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import com.julen.glaciar.R
import com.julen.glaciar.core.system.AppsRepository
import com.julen.glaciar.domain.AppInfo
import com.julen.glaciar.ui.glass.Panel
import com.julen.glaciar.ui.glass.glassRim
import com.julen.glaciar.ui.glass.glassTint
import com.julen.glaciar.ui.theme.LocalReducedMotion
import com.kyant.shapes.Capsule
import com.kyant.shapes.RoundedRectangle
import kotlinx.coroutines.launch

/** Silueta de una lista que se está leyendo. Con las animaciones quitadas se queda quieta. */
@Composable
fun Loading(text: String, modifier: Modifier = Modifier, rows: Int = 4) {
    val reduced = LocalReducedMotion.current
    val pulse = if (reduced) null else rememberInfiniteTransition(label = "loading").animateFloat(0.45f, 1f, infiniteRepeatable(tween(900, easing = LinearEasing), RepeatMode.Reverse), label = "pulse")
    val color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.09f)
    Column(modifier.fillMaxWidth().semantics(mergeDescendants = true) {}, verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Hint(text, Modifier.padding(horizontal = 8.dp))
        Column(Modifier.graphicsLayer { alpha = pulse?.value ?: 0.8f }, verticalArrangement = Arrangement.spacedBy(18.dp)) {
            repeat(rows) { i ->
                Row(Modifier.padding(horizontal = 8.dp), horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(42.dp).background(color, RoundedRectangle(12.dp)))
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Box(Modifier.fillMaxWidth(0.62f - i % 3 * 0.1f).height(13.dp).background(color, Capsule()))
                        Box(Modifier.fillMaxWidth(0.4f + i % 2 * 0.12f).height(10.dp).background(color, Capsule()))
                    }
                }
            }
        }
    }
}

/** Una lectura que ha fallado: nunca se enseña como cero ni como «no hay nada». */
@Composable
fun Failed(text: String, onRetry: () -> Unit, modifier: Modifier = Modifier) = Panel(modifier) {
    Text(text, style = MaterialTheme.typography.titleMedium)
    Spacer(Modifier.height(14.dp))
    SoftButton(stringResource(R.string.retry), onRetry)
}

/**
 * Hoja inferior común: siempre se puede desplazar (texto grande, móvil tumbado) y se cierra con su animación antes de
 * hacer lo que se ha elegido.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GlassSheet(onClose: () -> Unit, content: @Composable ColumnScope.(close: (then: () -> Unit) -> Unit) -> Unit) {
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    var leaving by remember { mutableStateOf(false) }
    val close: (() -> Unit) -> Unit = { then ->
        if (!leaving) {
            leaving = true
            scope.launch { sheet.hide() }.invokeOnCompletion { onClose(); then() }
        }
    }
    ModalBottomSheet(onClose, sheetState = sheet, shape = RoundedRectangle(36.dp), containerColor = MaterialTheme.colorScheme.surfaceContainerHigh) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(start = 22.dp, end = 22.dp, bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) { content(close) }
    }
}

/** Campo de una línea. Con [words] es para escribir un nombre y no para buscar: mayúsculas y corrector normales. */
@Composable
fun SearchField(value: String, onChange: (String) -> Unit, hint: String, modifier: Modifier = Modifier, icon: ImageVector = Icons.Rounded.Search, words: Boolean = false) {
    val scheme = MaterialTheme.colorScheme
    val keyboard = LocalSoftwareKeyboardController.current
    BasicTextField(
        value, onChange, modifier.fillMaxWidth().semantics { contentDescription = hint }, singleLine = true,
        textStyle = MaterialTheme.typography.bodyLarge.copy(color = scheme.onSurface), cursorBrush = SolidColor(scheme.primary),
        keyboardOptions = KeyboardOptions(if (words) KeyboardCapitalization.Sentences else KeyboardCapitalization.None, autoCorrectEnabled = words, imeAction = if (words) ImeAction.Done else ImeAction.Search), keyboardActions = KeyboardActions { keyboard?.hide() },
    ) { field ->
        Row(
            Modifier.heightIn(min = 52.dp).clip(Capsule()).background(glassTint(0.72f)).border(1.dp, glassRim(), Capsule()).padding(start = 18.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Icon(icon, null, Modifier.size(20.dp), tint = scheme.onSurfaceVariant)
            Box(Modifier.weight(1f)) {
                if (value.isEmpty()) Text(hint, style = MaterialTheme.typography.bodyLarge, color = scheme.onSurfaceVariant, maxLines = 1)
                field()
            }
            if (value.isNotEmpty()) IconButton({ onChange("") }) { Icon(Icons.Rounded.Close, stringResource(R.string.search_clear), Modifier.size(20.dp)) } else Spacer(Modifier.size(18.dp))
        }
    }
}

/** Orden de una lista: enseña el actual y despliega el resto. */
@Composable
fun SortMenu(options: List<String>, selected: Int, onSelect: (Int) -> Unit, modifier: Modifier = Modifier) {
    var open by remember { mutableStateOf(false) }
    val label = stringResource(R.string.sort_by, options[selected])
    Box(modifier) {
        Row(
            Modifier.heightIn(min = 48.dp).clip(Capsule()).clickable(role = Role.DropdownList) { open = true }.padding(horizontal = 12.dp).semantics(mergeDescendants = true) { contentDescription = label },
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(Icons.AutoMirrored.Rounded.Sort, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.primary)
            Text(options[selected], style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
        }
        DropdownMenu(open, { open = false }, shape = RoundedRectangle(22.dp), containerColor = MaterialTheme.colorScheme.surfaceContainerHigh) {
            options.forEachIndexed { i, option ->
                DropdownMenuItem({ Text(option) }, { open = false; onSelect(i) }, trailingIcon = if (i == selected) { { Icon(Icons.Rounded.Check, stringResource(R.string.option_selected)) } } else null)
            }
        }
    }
}

/** Botón de solo texto para acciones secundarias, con el mismo objetivo táctil que el resto. */
@Composable
fun TextAction(text: String, onClick: () -> Unit, modifier: Modifier = Modifier) = Box(
    modifier.heightIn(min = 48.dp).clip(Capsule()).clickable(role = Role.Button, onClick = onClick).padding(horizontal = 14.dp), Alignment.Center,
) { Text(text, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary) }

/** «Usada hace 3 días», o que no consta que se haya abierto. Null = Android no deja saberlo. */
@Composable
fun lastUse(app: AppInfo): String? = app.lastUsed?.let { if (it > 0) stringResource(R.string.used_ago, ago(it)) else stringResource(R.string.never_opened) }

@Composable
fun AppRow(app: AppInfo, apps: AppsRepository, modifier: Modifier = Modifier, text: String? = lastUse(app), value: String? = null, checked: Boolean? = null, onClick: (() -> Unit)? = null) =
    ListRow(app.label, text, modifier, leading = { AppIcon(app.packageName, apps) }, value = value, checked = checked, onClick = onClick)
