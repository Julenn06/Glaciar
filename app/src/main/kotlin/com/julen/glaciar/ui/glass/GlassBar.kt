package com.julen.glaciar.ui.glass

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.julen.glaciar.ui.theme.LocalReducedMotion
import com.kyant.backdrop.Backdrop
import com.kyant.shapes.Capsule

data class BarItem(val label: String, val icon: ImageVector)

val BarHeight = 68.dp

/** Barra flotante: el contenido pasa por debajo y se refracta en ella. */
@Composable
fun GlassBar(items: List<BarItem>, selected: Int, onSelect: (Int) -> Unit, backdrop: Backdrop?, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    BoxWithConstraints(
        modifier
            .fillMaxWidth()
            .height(BarHeight)
            .liquidGlass(backdrop, Capsule(), tint = glassTint(0.56f), blurRadius = 12.dp, refraction = 24.dp)
            .border(1.dp, glassRim(), Capsule())
            .padding(5.dp),
    ) {
        val cell = maxWidth / items.size
        val x = animateDpAsState(cell * selected, if (LocalReducedMotion.current) snap() else spring(dampingRatio = 0.68f, stiffness = 380f), label = "bar")
        Box(
            Modifier.offset { IntOffset(x.value.roundToPx(), 0) }.width(cell).fillMaxHeight()
                .background(scheme.primary.copy(alpha = 0.18f), Capsule()).border(1.dp, scheme.primary.copy(alpha = 0.30f), Capsule()),
        )
        Row(Modifier.fillMaxWidth().fillMaxHeight().selectableGroup()) {
            items.forEachIndexed { i, item ->
                val interaction = remember { MutableInteractionSource() }
                val color = if (i == selected) scheme.primary else scheme.onSurfaceVariant
                Column(
                    Modifier.weight(1f).fillMaxHeight()
                        .selectable(i == selected, interaction, null, role = Role.Tab) { onSelect(i) }
                        .squish(interaction, 0.88f),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Icon(item.icon, null, Modifier.size(24.dp), tint = color)
                    Text(item.label, Modifier.padding(top = 2.dp), color = color, style = MaterialTheme.typography.labelSmall, maxLines = 1)
                }
            }
        }
    }
}
