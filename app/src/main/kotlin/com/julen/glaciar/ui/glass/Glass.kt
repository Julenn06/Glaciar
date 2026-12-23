package com.julen.glaciar.ui.glass

import android.graphics.RuntimeShader
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.layout
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.julen.glaciar.ui.theme.IcePalette
import com.julen.glaciar.ui.theme.LocalDarkTheme
import com.julen.glaciar.ui.theme.LocalReducedMotion
import com.kyant.backdrop.Backdrop
import com.kyant.backdrop.drawBackdrop
import com.kyant.backdrop.effects.blur
import com.kyant.backdrop.effects.lens
import com.kyant.backdrop.effects.vibrancy
import com.kyant.shapes.RoundedRectangle
import kotlinx.coroutines.delay

/** Solo el hielo del fondo: el vidrio que va dentro del contenido refracta esto y nunca a sí mismo. */
val LocalIceBackdrop = staticCompositionLocalOf<Backdrop?> { null }

/** Deformación de dominio con senos: parece agua bajo el hielo y cuesta una fracción de un ruido fractal. */
private const val ICE = """
uniform float2 size;
uniform float time;
uniform float strength;
layout(color) uniform half4 deep;
layout(color) uniform half4 mid;
layout(color) uniform half4 light;
layout(color) uniform half4 glow;
half4 main(float2 p) {
    float2 q = p / size.x * 1.7;
    float t = time * 0.11;
    for (int i = 1; i < 5; i++) {
        float f = float(i);
        q.x += 0.62 / f * sin(f * 1.6 * q.y + t * 1.2 + f * 1.7);
        q.y += 0.48 / f * cos(f * 1.4 * q.x - t + f * 2.1);
    }
    float v = 0.5 + 0.5 * sin(q.x * 1.5 + q.y * 1.2);
    float vein = pow(1.0 - abs(sin(q.x * 1.9 - q.y * 1.4)), 9.0);
    half3 c = mix(deep.rgb, mid.rgb, half(smoothstep(0.05, 0.85, v)));
    c = mix(c, light.rgb, half(smoothstep(0.55, 1.0, v) * 0.62));
    c = mix(c, glow.rgb, half(vein * 0.30));
    float fade = smoothstep(0.30, 0.95, p.y / size.y) * 0.72;
    float keep = strength * (1.0 - fade);
    return half4(mix(deep.rgb, c, half(keep)), 1.0);
}
"""

private const val DOWNSCALE = 4

/**
 * Fondo de hielo. Se dibuja a un cuarto de resolución (es suave: no se nota) y a 25 fps, y solo cuando [alive]: una
 * app que promete enfriar el móvil no puede calentarlo con su propio fondo.
 */
@Composable
fun IceBackground(palette: IcePalette, strength: Float, alive: Boolean, modifier: Modifier = Modifier) {
    val slow = tween<Color>(1_600)
    val deep by animateColorAsState(palette.deep, slow, label = "deep")
    val mid by animateColorAsState(palette.mid, slow, label = "mid")
    val light by animateColorAsState(palette.light, slow, label = "light")
    val glow by animateColorAsState(palette.glow, slow, label = "glow")
    val power by animateFloatAsState(strength, tween(700), label = "strength")
    var time by remember { mutableFloatStateOf(20f) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val moving = alive && !LocalReducedMotion.current
    LaunchedEffect(moving, lifecycle) {
        if (moving) lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) { delay(40); time += 0.04f }
        }
    }
    val shader = remember { RuntimeShader(ICE) }
    val brush = remember(shader) { ShaderBrush(shader) }
    Box(
        modifier
            .fillMaxSize()
            .layout { measurable, constraints ->
                val w = constraints.maxWidth; val h = constraints.maxHeight
                val small = measurable.measure(Constraints.fixed((w + DOWNSCALE - 1) / DOWNSCALE, (h + DOWNSCALE - 1) / DOWNSCALE))
                layout(w, h) {
                    small.placeWithLayer(0, 0) {
                        scaleX = DOWNSCALE.toFloat(); scaleY = DOWNSCALE.toFloat()
                        transformOrigin = TransformOrigin(0f, 0f)
                        compositingStrategy = CompositingStrategy.Offscreen
                    }
                }
            }
            .drawWithCache {
                shader.setFloatUniform("size", size.width, size.height)
                onDrawBehind {
                    shader.setFloatUniform("time", time)
                    shader.setFloatUniform("strength", power)
                    shader.setColorUniform("deep", deep.toArgb())
                    shader.setColorUniform("mid", mid.toArgb())
                    shader.setColorUniform("light", light.toArgb())
                    shader.setColorUniform("glow", glow.toArgb())
                    drawRect(brush)
                }
            },
    )
}

@Composable
@ReadOnlyComposable
fun glassTint(alpha: Float): Color = MaterialTheme.colorScheme.surfaceContainer.copy(alpha = alpha)

/** Filo que recoge la luz por arriba. */
@Composable
@ReadOnlyComposable
fun glassRim(): Brush = if (LocalDarkTheme.current) {
    Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.24f), Color.White.copy(alpha = 0.04f)))
} else {
    Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.95f), Color.White.copy(alpha = 0.45f)))
}

/** Vidrio de verdad: desenfoque, refracción y brillo. Reservado para la barra, el héroe y los botones principales. */
@Composable
fun Modifier.liquidGlass(
    backdrop: Backdrop?,
    shape: Shape,
    tint: Color = glassTint(0.40f),
    blurRadius: Dp = 10.dp,
    refraction: Dp = 20.dp,
    prism: Boolean = false,
): Modifier = if (backdrop == null) background(MaterialTheme.colorScheme.surfaceContainer, shape) else drawBackdrop(
    backdrop = backdrop,
    shape = { shape },
    effects = {
        vibrancy()
        blur(blurRadius.toPx())
        lens(refraction.toPx(), refraction.toPx() * 1.8f, depthEffect = prism, chromaticAberration = prism)
    },
    onDrawSurface = { drawRect(tint) },
)

/** Tarjeta esmerilada sin desenfoque en vivo: las listas largas tienen que seguir a 120 fps. */
@Composable
fun Panel(
    modifier: Modifier = Modifier,
    radius: Dp = 28.dp,
    padding: Dp = 20.dp,
    onClick: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val shape = remember(radius) { RoundedRectangle(radius) }
    val interaction = remember { MutableInteractionSource() }
    Column(
        modifier
            .fillMaxWidth()
            .then(if (onClick != null) Modifier.squish(interaction) else Modifier)
            .clip(shape)
            .background(glassTint(if (LocalDarkTheme.current) 0.62f else 0.72f))
            .border(1.dp, glassRim(), shape)
            .then(if (onClick != null) Modifier.clickable(interaction, null, role = Role.Button, onClick = onClick) else Modifier)
            .padding(padding),
        content = content,
    )
}

/** Al pulsar cede como una gota. La escala se lee en la fase de dibujo: no recompone. */
@Composable
fun Modifier.squish(interaction: MutableInteractionSource, amount: Float = 0.965f): Modifier {
    val pressed by interaction.collectIsPressedAsState()
    val reduced = LocalReducedMotion.current
    val scale = animateFloatAsState(if (pressed && !reduced) amount else 1f, spring(dampingRatio = 0.45f, stiffness = 500f), label = "squish")
    return graphicsLayer { scaleX = scale.value; scaleY = scale.value }
}
