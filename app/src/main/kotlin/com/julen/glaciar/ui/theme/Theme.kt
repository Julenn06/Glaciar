package com.julen.glaciar.ui.theme

import android.provider.Settings
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.julen.glaciar.R
import com.julen.glaciar.core.data.ThemeMode
import com.julen.glaciar.domain.HeatLevel

/** Los cuatro tonos del hielo: el fondo es una lectura de temperatura, no un adorno. */
@Immutable
data class IcePalette(val deep: Color, val mid: Color, val light: Color, val glow: Color)

fun icePalette(level: HeatLevel, dark: Boolean): IcePalette = if (dark) when (level) {
    HeatLevel.COLD -> IcePalette(Color(0xFF061B2B), Color(0xFF0D4E70), Color(0xFF5CC4DE), Color(0xFFD3F6FF))
    HeatLevel.NORMAL -> IcePalette(Color(0xFF061D25), Color(0xFF0C5560), Color(0xFF43B5AE), Color(0xFFD6FAEC))
    HeatLevel.WARM -> IcePalette(Color(0xFF1B1626), Color(0xFF6E3850), Color(0xFFEB9068), Color(0xFFFFE2BC))
    HeatLevel.HOT -> IcePalette(Color(0xFF210D0E), Color(0xFF8E2A22), Color(0xFFFF7A40), Color(0xFFFFD391))
} else when (level) {
    HeatLevel.COLD -> IcePalette(Color(0xFFE9F3F8), Color(0xFFB5DCEB), Color(0xFF7CC3DC), Color(0xFFFFFFFF))
    HeatLevel.NORMAL -> IcePalette(Color(0xFFEAF4F4), Color(0xFFB4DEDC), Color(0xFF7FC9C2), Color(0xFFFFFFFF))
    HeatLevel.WARM -> IcePalette(Color(0xFFF9F0EC), Color(0xFFF3CDBB), Color(0xFFEFA98A), Color(0xFFFFFFFF))
    HeatLevel.HOT -> IcePalette(Color(0xFFFBEDE8), Color(0xFFF5B9A6), Color(0xFFEE8365), Color(0xFFFFFFFF))
}

private val Night = darkColorScheme(
    primary = Color(0xFF83E1E4), onPrimary = Color(0xFF00282C), primaryContainer = Color(0xFF0E4A52), onPrimaryContainer = Color(0xFFC6F6F6),
    secondary = Color(0xFFFFA68E), onSecondary = Color(0xFF3B0F05), secondaryContainer = Color(0xFF5E2A1C), onSecondaryContainer = Color(0xFFFFDBD0),
    tertiary = Color(0xFFF2C873), onTertiary = Color(0xFF3A2800),
    background = Color(0xFF061B24), onBackground = Color(0xFFEAF5F6),
    surface = Color(0xFF0A222C), onSurface = Color(0xFFEAF5F6), onSurfaceVariant = Color(0xFFABC4CB),
    surfaceContainerLowest = Color(0xFF05161D), surfaceContainerLow = Color(0xFF0B242E), surfaceContainer = Color(0xFF0F2C37),
    surfaceContainerHigh = Color(0xFF143642), surfaceContainerHighest = Color(0xFF1B414E),
    outline = Color(0xFF6D8A93), outlineVariant = Color(0xFF274653), error = Color(0xFFFF9C8F), onError = Color(0xFF450A05),
    errorContainer = Color(0xFF6A2018), onErrorContainer = Color(0xFFFFDAD4),
)

private val Snow = lightColorScheme(
    primary = Color(0xFF07606B), onPrimary = Color.White, primaryContainer = Color(0xFFBFECEE), onPrimaryContainer = Color(0xFF00363D),
    secondary = Color(0xFFA83F25), onSecondary = Color.White, secondaryContainer = Color(0xFFFFDBD0), onSecondaryContainer = Color(0xFF5B1A08),
    tertiary = Color(0xFF7A5200), onTertiary = Color.White,
    background = Color(0xFFEAF4F4), onBackground = Color(0xFF0A232C),
    surface = Color(0xFFF7FBFB), onSurface = Color(0xFF0A232C), onSurfaceVariant = Color(0xFF3F5A64),
    surfaceContainerLowest = Color.White, surfaceContainerLow = Color(0xFFF4FAFA), surfaceContainer = Color(0xFFFFFFFF),
    surfaceContainerHigh = Color(0xFFEAF2F3), surfaceContainerHighest = Color(0xFFDDEAEC),
    outline = Color(0xFF63808A), outlineVariant = Color(0xFFBFD3D8), error = Color(0xFFB3261E), onError = Color.White,
    errorContainer = Color(0xFFFFDAD4), onErrorContainer = Color(0xFF6B120B),
)

/** Google Sans Flex (OFL), con las puntas redondeadas al máximo: la letra también parece agua. */
@OptIn(ExperimentalTextApi::class)
private fun flex(weight: Int, width: Float = 100f, round: Float = 100f, optical: Float = 18f) = Font(
    R.font.google_sans_flex, FontWeight(weight),
    variationSettings = FontVariation.Settings(
        FontVariation.weight(weight), FontVariation.width(width), FontVariation.Setting("ROND", round), FontVariation.Setting("opsz", optical),
    ),
)

private val Text = FontFamily(flex(400), flex(500), flex(600), flex(700))
val DisplayFamily = FontFamily(flex(600, width = 116f, optical = 96f), flex(700, width = 116f, optical = 96f))

private fun style(size: Int, line: Int, weight: Int, family: FontFamily = Text, tracking: Double = 0.0) =
    TextStyle(fontFamily = family, fontWeight = FontWeight(weight), fontSize = size.sp, lineHeight = line.sp, letterSpacing = tracking.sp)

private val Type = Typography(
    displayLarge = style(76, 80, 600, DisplayFamily, -2.0), displayMedium = style(48, 52, 600, DisplayFamily, -1.0), displaySmall = style(36, 42, 600, DisplayFamily, -0.5),
    headlineLarge = style(30, 36, 700, DisplayFamily), headlineMedium = style(26, 32, 600, DisplayFamily), headlineSmall = style(22, 28, 600, DisplayFamily),
    titleLarge = style(20, 26, 600), titleMedium = style(17, 23, 600), titleSmall = style(15, 20, 600),
    bodyLarge = style(16, 23, 400), bodyMedium = style(14, 20, 400), bodySmall = style(13, 18, 400),
    labelLarge = style(15, 20, 600), labelMedium = style(13, 17, 500), labelSmall = style(12, 15, 500),
)

/** Números que cambian en directo: cifras de ancho fijo para que no bailen. */
val TextStyle.tabular: TextStyle get() = copy(fontFeatureSettings = "tnum")

val LocalDarkTheme = staticCompositionLocalOf { true }
val LocalReducedMotion = staticCompositionLocalOf { false }

@Composable
fun GlaciarTheme(mode: ThemeMode, content: @Composable () -> Unit) {
    val dark = when (mode) { ThemeMode.SYSTEM -> isSystemInDarkTheme(); ThemeMode.LIGHT -> false; ThemeMode.DARK -> true }
    val resolver = LocalContext.current.contentResolver
    val reduced = remember { Settings.Global.getFloat(resolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f }
    CompositionLocalProvider(LocalDarkTheme provides dark, LocalReducedMotion provides reduced) {
        MaterialTheme(colorScheme = if (dark) Night else Snow, typography = Type, content = content)
    }
}
