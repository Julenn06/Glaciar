package com.julen.glaciar.ui.component

import android.text.format.DateUtils
import android.text.format.Formatter
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.julen.glaciar.R
import com.julen.glaciar.core.system.AppsRepository
import com.julen.glaciar.ui.glass.LocalIceBackdrop
import com.julen.glaciar.ui.glass.glassRim
import com.julen.glaciar.ui.glass.glassTint
import com.julen.glaciar.ui.glass.liquidGlass
import com.julen.glaciar.ui.glass.squish
import com.julen.glaciar.ui.theme.LocalReducedMotion
import com.julen.glaciar.ui.theme.tabular
import com.kyant.shapes.Capsule
import com.kyant.shapes.RoundedRectangle

/** Hueco que ocupan las barras flotantes: el contenido pasa por debajo, pero nada queda tapado al final. */
val LocalScreenPadding = staticCompositionLocalOf { PaddingValues(0.dp) }

@Composable
fun bytes(value: Long): String {
    val context = LocalContext.current
    return remember(value) { Formatter.formatShortFileSize(context, value) }
}

@Composable
fun ago(at: Long): String {
    val now = System.currentTimeMillis()
    if (now - at < DateUtils.MINUTE_IN_MILLIS) return stringResource(R.string.moments_ago)
    return remember(at, now / DateUtils.MINUTE_IN_MILLIS) {
        DateUtils.getRelativeTimeSpanString(at, now, DateUtils.MINUTE_IN_MILLIS).toString().replaceFirstChar(Char::lowercase)
    }
}

/** Cifra que sube o baja rodando hasta el valor medido. */
@Composable
fun RollingBytes(value: Long, style: TextStyle, modifier: Modifier = Modifier, color: Color = LocalContentColor.current) {
    val reduced = LocalReducedMotion.current
    val shown = remember { Animatable(value.toFloat()) }
    LaunchedEffect(value) { if (reduced) shown.snapTo(value.toFloat()) else shown.animateTo(value.toFloat(), tween(900, easing = FastOutSlowInEasing)) }
    val context = LocalContext.current
    // Solo recompone cuando cambia el texto, no en cada fotograma de la animación.
    val text by remember(context) { derivedStateOf { Formatter.formatShortFileSize(context, shown.value.toLong()) } }
    Text(text, modifier, color = color, style = style.tabular, maxLines = 1)
}

@Composable
fun ScreenTitle(title: String, subtitle: String? = null, trailing: @Composable RowScope.() -> Unit = {}) {
    Row(Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.headlineLarge, modifier = Modifier.semantics { heading() })
            if (subtitle != null) Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        trailing()
    }
}

@Composable
fun SectionTitle(text: String, modifier: Modifier = Modifier) = Text(
    text, modifier.padding(start = 4.dp, top = 10.dp).semantics { heading() },
    style = MaterialTheme.typography.titleMedium,
)

@Composable
fun Hint(text: String, modifier: Modifier = Modifier) =
    Text(text, modifier, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

/** Texto corto en un hueco fijo: con la letra del sistema muy grande se encoge antes que partir una palabra por la mitad. */
@Composable
fun FitText(text: String, style: TextStyle, modifier: Modifier = Modifier, color: Color = LocalContentColor.current, align: TextAlign = TextAlign.Start) = Text(
    text, modifier, color, style = style, textAlign = align, maxLines = if (text.any(Char::isWhitespace)) 2 else 1, overflow = TextOverflow.Ellipsis,
    autoSize = TextAutoSize.StepBased(minFontSize = 9.sp, maxFontSize = style.fontSize, stepSize = 0.5.sp),
)

/** Botón principal: una gota teñida del color de marca, opaca lo justo para que el texto siempre contraste. */
@Composable
fun GlassButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    enabled: Boolean = true,
    busy: Boolean = false,
    color: Color = MaterialTheme.colorScheme.primary,
    contentColor: Color = MaterialTheme.colorScheme.onPrimary,
) {
    val interaction = remember { MutableInteractionSource() }
    val active = enabled && !busy
    val tint = if (enabled) color.copy(alpha = 0.90f) else MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.7f)
    CompositionLocalProvider(LocalContentColor provides if (enabled) contentColor else MaterialTheme.colorScheme.onSurfaceVariant) {
        Row(
            modifier
                .squish(interaction, 0.95f)
                .heightIn(min = 54.dp)
                .liquidGlass(LocalIceBackdrop.current, Capsule(), tint = tint, blurRadius = 4.dp, refraction = 12.dp)
                .clip(Capsule())
                .clickable(interaction, null, enabled = active, role = Role.Button, onClick = onClick)
                .padding(horizontal = 24.dp, vertical = 14.dp),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (busy) CircularProgressIndicator(Modifier.size(20.dp), color = LocalContentColor.current, strokeWidth = 2.5.dp)
            else if (icon != null) Icon(icon, null, Modifier.size(20.dp))
            if (busy || icon != null) Spacer(Modifier.width(10.dp))
            Text(text, style = MaterialTheme.typography.labelLarge, textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
fun SoftButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, danger: Boolean = false) {
    val interaction = remember { MutableInteractionSource() }
    val scheme = MaterialTheme.colorScheme
    val color = when { !enabled -> scheme.onSurfaceVariant; danger -> scheme.error; else -> scheme.primary }
    Box(
        modifier
            .squish(interaction, 0.95f)
            .heightIn(min = 48.dp)
            .clip(Capsule())
            .background(color.copy(alpha = 0.14f))
            .clickable(interaction, null, enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 18.dp, vertical = 12.dp),
        contentAlignment = Alignment.Center,
    ) { Text(text, color = color, style = MaterialTheme.typography.labelLarge, textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis) }
}

@Composable
fun GlassIconButton(icon: ImageVector, description: String, onClick: () -> Unit, modifier: Modifier = Modifier, badge: Boolean = false) {
    val interaction = remember { MutableInteractionSource() }
    val dot = MaterialTheme.colorScheme.secondary
    Box(
        modifier
            .squish(interaction, 0.9f)
            .size(48.dp)
            .liquidGlass(LocalIceBackdrop.current, CircleShape, refraction = 10.dp, blurRadius = 6.dp)
            .border(1.dp, glassRim(), CircleShape)
            .clip(CircleShape)
            .clickable(interaction, null, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, null, Modifier.size(22.dp))
        if (badge) Box(Modifier.align(Alignment.TopEnd).padding(11.dp).size(9.dp).drawBehind { drawCircle(dot) })
    }
}

/** Selector segmentado con una lente que se desliza entre opciones. */
@Composable
fun Segments(options: List<String>, selected: Int, onSelect: (Int) -> Unit, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    val lens = scheme.primary.copy(alpha = 0.22f)
    val position = animateFloatAsState(selected.toFloat(), if (LocalReducedMotion.current) tween(0) else spring(0.75f, 420f), label = "segment")
    Row(
        modifier.fillMaxWidth().heightIn(min = 48.dp).height(IntrinsicSize.Min).clip(Capsule()).background(glassTint(0.55f)).border(1.dp, glassRim(), Capsule()).padding(4.dp)
            .drawBehind {
                val cell = size.width / options.size
                val x = if (layoutDirection == LayoutDirection.Rtl) size.width - cell * (position.value + 1) else cell * position.value
                drawRoundRect(lens, Offset(x, 0f), Size(cell, size.height), CornerRadius(size.height / 2))
            }.selectableGroup(),
    ) {
        options.forEachIndexed { i, label ->
            Box(
                Modifier.weight(1f).fillMaxHeight().selectable(i == selected, remember { MutableInteractionSource() }, null, role = Role.Tab) { onSelect(i) }.padding(horizontal = 4.dp, vertical = 8.dp),
                contentAlignment = Alignment.Center,
            ) { FitText(label, MaterialTheme.typography.labelLarge, color = if (i == selected) scheme.primary else scheme.onSurfaceVariant, align = TextAlign.Center) }
        }
    }
}

/** Filtros en una fila que se desplaza: para cuando no caben en [Segments]. */
@Composable
fun Chips(options: List<String>, selected: Int, onSelect: (Int) -> Unit, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    Row(modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).selectableGroup(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        options.forEachIndexed { i, label ->
            val on = i == selected
            Box(
                Modifier.heightIn(min = 48.dp).clip(Capsule()).background(if (on) scheme.primary.copy(alpha = 0.22f) else glassTint(0.55f)).border(1.dp, glassRim(), Capsule())
                    .selectable(on, role = Role.Tab) { onSelect(i) }.padding(horizontal = 18.dp),
                contentAlignment = Alignment.Center,
            ) { Text(label, style = MaterialTheme.typography.labelLarge, color = if (on) scheme.primary else scheme.onSurfaceVariant, maxLines = 1) }
        }
    }
}

/** Tubo de nivel: el líquido llega hasta la proporción medida. */
@Composable
fun LevelTube(fraction: Float, modifier: Modifier = Modifier, color: Color = MaterialTheme.colorScheme.primary, height: Dp = 12.dp) {
    val level = animateFloatAsState(fraction.coerceIn(0f, 1f), spring(0.8f, 90f), label = "level")
    val track = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.10f)
    Canvas(modifier.fillMaxWidth().height(height)) {
        val radius = CornerRadius(size.height / 2)
        drawRoundRect(track, cornerRadius = radius)
        val w = (size.width * level.value).coerceAtLeast(size.height)
        drawRoundRect(Brush.horizontalGradient(listOf(color.copy(alpha = 0.55f), color), endX = w), size = Size(w, size.height), cornerRadius = radius)
        drawRoundRect(Color.White.copy(alpha = 0.28f), Offset(size.height * 0.5f, size.height * 0.2f), Size((w - size.height).coerceAtLeast(0f), size.height * 0.18f), radius)
    }
}

@Composable
fun AppIcon(packageName: String, apps: AppsRepository, size: Dp = 42.dp) {
    // Con la app como clave: si la fila pasa a ser de otra, no se queda un instante con el icono anterior.
    var icon by remember(packageName) { mutableStateOf(apps.cachedIcon(packageName)) }
    LaunchedEffect(packageName) { if (icon == null) icon = apps.icon(packageName) }
    val bitmap = icon
    if (bitmap != null) Image(bitmap, null, Modifier.size(size).clip(RoundedRectangle(size * 0.27f)))
    else Box(Modifier.size(size).clip(RoundedRectangle(size * 0.27f)).background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f)))
}

/** Fila de lista. Con [checked] se comporta entera como casilla: objetivo grande y una sola parada para TalkBack. */
@Composable
fun ListRow(
    title: String,
    subtitle: String?,
    modifier: Modifier = Modifier,
    leading: @Composable () -> Unit = {},
    value: String? = null,
    checked: Boolean? = null,
    /** Con esto la casilla es un objetivo aparte: la fila abre y la casilla marca. */
    onCheck: (() -> Unit)? = null,
    onLongClick: Pair<String, () -> Unit>? = null,
    /** Opción única: TalkBack la anuncia como tal y no como casilla. */
    single: Boolean = false,
    trailing: @Composable () -> Unit = {},
    onClick: (() -> Unit)? = null,
) {
    val action = when {
        checked != null && onClick != null && onCheck == null && onLongClick != null -> Modifier
            .combinedClickable(role = Role.Checkbox, onLongClickLabel = onLongClick.first, onLongClick = onLongClick.second, onClick = onClick)
            .semantics { toggleableState = ToggleableState(checked) }
        checked != null && onClick != null && single -> Modifier.selectable(checked, role = Role.RadioButton, onClick = onClick)
        checked != null && onClick != null && onCheck == null -> Modifier.toggleable(checked, role = Role.Checkbox) { onClick() }
        onClick != null -> Modifier.clickable(role = Role.Button, onClick = onClick)
        else -> Modifier
    }
    Row(
        modifier.fillMaxWidth().clip(RoundedRectangle(20.dp)).then(action).heightIn(min = 60.dp).padding(horizontal = 8.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        leading()
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (subtitle != null) Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 4, overflow = TextOverflow.Ellipsis)
        }
        if (value != null) Text(value, style = MaterialTheme.typography.labelLarge.tabular, maxLines = 1)
        if (checked != null) {
            if (onCheck == null) CheckDrop(checked)
            else Box(Modifier.size(48.dp).clip(CircleShape).toggleable(checked, role = Role.Checkbox) { onCheck() }.semantics { contentDescription = title }, Alignment.Center) { CheckDrop(checked) }
        }
        trailing()
    }
}

@Composable
fun CheckDrop(checked: Boolean) {
    val fill = animateFloatAsState(if (checked) 1f else 0f, spring(0.55f, 700f), label = "check")
    val scheme = MaterialTheme.colorScheme
    Box(
        Modifier.size(26.dp).drawBehind {
            drawCircle(scheme.outline, style = Stroke(2.dp.toPx()), radius = size.minDimension / 2 - 1.dp.toPx())
            drawCircle(scheme.primary, radius = size.minDimension / 2 * fill.value.coerceAtLeast(0f))
        },
        contentAlignment = Alignment.Center,
    ) { if (checked) Icon(Icons.Rounded.Check, null, Modifier.size(17.dp), tint = scheme.onPrimary) }
}

/** Confirmación para lo que no tiene vuelta atrás o afecta a otra app. */
@Composable
fun Confirm(title: String, text: String, action: String, onConfirm: () -> Unit, onDismiss: () -> Unit, danger: Boolean = false) {
    AlertDialog(
        onDismissRequest = onDismiss,
        shape = RoundedRectangle(32.dp),
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        title = { Text(title, style = MaterialTheme.typography.titleLarge) },
        text = { Text(text, style = MaterialTheme.typography.bodyMedium) },
        confirmButton = {
            TextButton({ onDismiss(); onConfirm() }) { Text(action, color = if (danger) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary) }
        },
        dismissButton = { TextButton(onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

/**
 * Curva con lo medido en esta sesión. No interpola huecos ni inventa el principio.
 * @param live lo último queda siempre a la derecha y lo anterior se va alejando. Falso para una prueba que empieza y acaba.
 */
@Composable
fun LiveChart(
    samples: List<Float>, description: String, modifier: Modifier = Modifier, color: Color = MaterialTheme.colorScheme.primary, target: Float? = null, floor: Float = Float.MAX_VALUE, live: Boolean = true,
) {
    val guide = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.22f)
    val path = remember { Path() }
    Canvas(modifier.fillMaxWidth().height(120.dp).semantics { contentDescription = description }) {
        if (samples.isEmpty()) return@Canvas
        val low = minOf(samples.min(), target ?: Float.MAX_VALUE, floor) - 1f
        val high = maxOf(samples.max(), target ?: 0f) + 1f
        fun y(v: Float) = size.height * (1 - (v - low) / (high - low))
        target?.let { drawLine(guide, Offset(0f, y(it)), Offset(size.width, y(it)), 2.dp.toPx(), pathEffect = androidx.compose.ui.graphics.PathEffect.dashPathEffect(floatArrayOf(12f, 12f))) }
        val edge = 6.dp.toPx()
        val step = (size.width - edge) / (maxOf(samples.size, 24) - 1)
        fun x(i: Int) = if (live) size.width - edge - (samples.size - 1 - i) * step else i * step
        path.rewind()
        samples.forEachIndexed { i, v -> if (i == 0) path.moveTo(x(0), y(v)) else path.lineTo(x(i), y(v)) }
        drawPath(path, color, style = Stroke(3.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
        drawCircle(color, 5.dp.toPx(), Offset(x(samples.lastIndex), y(samples.last())))
    }
}

/** Mensaje de resultado que aparece dentro de la propia tarjeta, donde se está mirando. */
@Composable
fun ResultLine(text: String?, modifier: Modifier = Modifier) {
    AnimatedVisibility(text != null, modifier) {
        Text(text.orEmpty(), Modifier.padding(top = 12.dp).semantics { liveRegion = LiveRegionMode.Polite }, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
    }
}

/** @param note etiqueta corta junto a la explicación, como «Recomendado». */
@Composable
fun Toggle(title: String, text: String, checked: Boolean, enabled: Boolean = true, note: String? = null, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(checked, enabled, Role.Switch, onValueChange = onChange),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Hint(text)
            if (note != null) Text(note, Modifier.padding(top = 2.dp), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.tertiary)
        }
        Switch(checked, null, enabled = enabled)
    }
}

/** «45 min» o «3 h 20 min». */
@Composable
fun duration(ms: Long): String {
    val minutes = ms / 60_000
    return if (minutes < 60) stringResource(R.string.minutes, minutes.toInt()) else stringResource(R.string.hours_minutes, (minutes / 60).toInt(), (minutes % 60).toInt())
}

/** Dato suelto con su nombre. Null se enseña como «—»: el móvil no lo da. */
@Composable
fun Fact(label: String, value: String?, modifier: Modifier = Modifier) = Column(modifier) {
    Hint(label)
    Text(value ?: "—", style = MaterialTheme.typography.titleMedium.tabular, maxLines = 1)
}
