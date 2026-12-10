package io.github.cstone1983.homebrain.ui

import android.app.Activity
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import io.github.cstone1983.homebrain.Prefs

/** A foreground colour and the soft fill behind it, for a kind of item (task, event, ...). */
@Immutable
data class Tint(val ink: Color, val soft: Color)

/** The colours Material's scheme has no slot for: the hero card, the map and the kinds of item. */
@Immutable
data class HbColors(
    val dark: Boolean,
    val accent: Color,
    val accentSoft: Color,
    val accentInk: Color,
    val heroBg: Color,
    val heroInk: Color,
    val heroSub: Color,
    val heroTrack: Color,
    val heroBar: Color,
    val navBg: Color,
    val navActiveBg: Color,
    val navActive: Color,
    val navIdle: Color,
    val mapBg: Color,
    val road: Color,
    val park: Color,
    val water: Color,
    val danger: Color,
    val dangerSoft: Color,
    val task: Tint,
    val event: Tint,
    val maint: Tint,
    val note: Tint,
    val place: Tint,
    val warn: Tint,
    val ok: Tint,
) {
    /** The tint for an entry's type. */
    fun forType(type: String): Tint = when (type) {
        "task" -> task
        "event" -> event
        "maintenance" -> maint
        "agreement" -> place
        else -> note
    }
}

private fun c(hex: Long) = Color(hex)

/** Sunrise: warm and light. */
val SunriseColors = HbColors(
    dark = false,
    accent = c(0xFFC8442A), accentSoft = c(0xFFFFE1D6), accentInk = c(0xFF9E2F18),
    heroBg = c(0xFFC8442A), heroInk = c(0xFFFFFFFF), heroSub = c(0xFFFFF1EB), heroTrack = c(0xFFE58B73), heroBar = c(0xFFFFFFFF),
    navBg = c(0xFFFFFFFF), navActiveBg = c(0xFFFFE1D6), navActive = c(0xFF9E2F18), navIdle = c(0xFF6B5548),
    mapBg = c(0xFFF6EDE2), road = c(0xFFFFFFFF), park = c(0xFFDDF0D5), water = c(0xFFD6E9F8),
    danger = c(0xFFB42318), dangerSoft = c(0xFFFEE4E2),
    task = Tint(c(0xFF0F7B6C), c(0xFFD5F3EE)),
    event = Tint(c(0xFF5B3FD0), c(0xFFE9E3FF)),
    maint = Tint(c(0xFFA14D06), c(0xFFFFEFC7)),
    note = Tint(c(0xFFB3175A), c(0xFFFDE0EC)),
    place = Tint(c(0xFF1A64C0), c(0xFFDCEBFF)),
    warn = Tint(c(0xFFA14D06), c(0xFFFFEFC7)),
    ok = Tint(c(0xFF0F7B6C), c(0xFFD5F3EE)),
)

/** Lagoon: dark and bright. */
val LagoonColors = HbColors(
    dark = true,
    accent = c(0xFF2DD4BF), accentSoft = c(0xFF123B3D), accentInk = c(0xFF5EEAD4),
    heroBg = c(0xFF2DD4BF), heroInk = c(0xFF05221E), heroSub = c(0xFF0B4A42), heroTrack = c(0xFF1E9E8F), heroBar = c(0xFF05221E),
    navBg = c(0xFF16233A), navActiveBg = c(0xFF123B3D), navActive = c(0xFF5EEAD4), navIdle = c(0xFFA9B6CC),
    mapBg = c(0xFF1A2A44), road = c(0xFF2A3F63), park = c(0xFF173A2E), water = c(0xFF15304F),
    danger = c(0xFFF87171), dangerSoft = c(0xFF3B1A22),
    task = Tint(c(0xFF34D399), c(0xFF0F3329)),
    event = Tint(c(0xFFA78BFA), c(0xFF28214D)),
    maint = Tint(c(0xFFFBBF24), c(0xFF3A2E0E)),
    note = Tint(c(0xFFF472B6), c(0xFF3D1830)),
    place = Tint(c(0xFF60A5FA), c(0xFF132B4B)),
    warn = Tint(c(0xFFFBBF24), c(0xFF3A2E0E)),
    ok = Tint(c(0xFF34D399), c(0xFF0F3329)),
)

private val SunriseScheme: ColorScheme = lightColorScheme(
    primary = c(0xFFC8442A), onPrimary = c(0xFFFFFFFF),
    primaryContainer = c(0xFFFFE1D6), onPrimaryContainer = c(0xFF9E2F18),
    secondary = c(0xFF9E2F18), onSecondary = c(0xFFFFFFFF),
    secondaryContainer = c(0xFFFFE1D6), onSecondaryContainer = c(0xFF9E2F18),
    tertiary = c(0xFF0F7B6C), onTertiary = c(0xFFFFFFFF),
    tertiaryContainer = c(0xFFD5F3EE), onTertiaryContainer = c(0xFF0F7B6C),
    background = c(0xFFFFF7EF), onBackground = c(0xFF23170F),
    surface = c(0xFFFFF7EF), onSurface = c(0xFF23170F),
    surfaceVariant = c(0xFFFFEDE0), onSurfaceVariant = c(0xFF6B5548),
    surfaceTint = c(0xFFC8442A),
    surfaceBright = c(0xFFFFFFFF), surfaceDim = c(0xFFFFEDE0),
    surfaceContainerLowest = c(0xFFFFFFFF), surfaceContainerLow = c(0xFFFFFFFF),
    surfaceContainer = c(0xFFFFFFFF), surfaceContainerHigh = c(0xFFFFFFFF), surfaceContainerHighest = c(0xFFFFEDE0),
    outline = c(0xFFD9BFAD), outlineVariant = c(0xFFF1DDCC),
    error = c(0xFFB42318), onError = c(0xFFFFFFFF),
    errorContainer = c(0xFFFEE4E2), onErrorContainer = c(0xFFB42318),
    inverseSurface = c(0xFF23170F), inverseOnSurface = c(0xFFFFFFFF), inversePrimary = c(0xFFFFB59A),
    scrim = c(0xFF000000),
)

private val LagoonScheme: ColorScheme = darkColorScheme(
    primary = c(0xFF2DD4BF), onPrimary = c(0xFF05221E),
    primaryContainer = c(0xFF123B3D), onPrimaryContainer = c(0xFF5EEAD4),
    secondary = c(0xFF5EEAD4), onSecondary = c(0xFF05221E),
    secondaryContainer = c(0xFF123B3D), onSecondaryContainer = c(0xFF5EEAD4),
    tertiary = c(0xFFA78BFA), onTertiary = c(0xFF120B2E),
    tertiaryContainer = c(0xFF28214D), onTertiaryContainer = c(0xFFA78BFA),
    background = c(0xFF0E1726), onBackground = c(0xFFF2F6FF),
    surface = c(0xFF0E1726), onSurface = c(0xFFF2F6FF),
    surfaceVariant = c(0xFF1C2D49), onSurfaceVariant = c(0xFFA9B6CC),
    surfaceTint = c(0xFF2DD4BF),
    surfaceBright = c(0xFF1C2D49), surfaceDim = c(0xFF0E1726),
    surfaceContainerLowest = c(0xFF16233A), surfaceContainerLow = c(0xFF16233A),
    surfaceContainer = c(0xFF16233A), surfaceContainerHigh = c(0xFF1C2D49), surfaceContainerHighest = c(0xFF1C2D49),
    outline = c(0xFF3A5278), outlineVariant = c(0xFF263A5C),
    error = c(0xFFF87171), onError = c(0xFF2A0A0A),
    errorContainer = c(0xFF3B1A22), onErrorContainer = c(0xFFF87171),
    inverseSurface = c(0xFFF2F6FF), inverseOnSurface = c(0xFF0E1726), inversePrimary = c(0xFF0F766E),
    scrim = c(0xFF000000),
)

val LocalHb = staticCompositionLocalOf { SunriseColors }

/** The app's extra colours, for the look in use. */
val hb: HbColors
    @Composable get() = LocalHb.current

private val Rounded = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(18.dp),
    large = RoundedCornerShape(24.dp),
    extraLarge = RoundedCornerShape(28.dp),
)

private val AppType: Typography = Typography().let { t ->
    t.copy(
        headlineMedium = t.headlineMedium.copy(fontWeight = FontWeight.ExtraBold, letterSpacing = (-0.5).sp),
        headlineSmall = t.headlineSmall.copy(fontWeight = FontWeight.ExtraBold, letterSpacing = (-0.3).sp),
        titleLarge = t.titleLarge.copy(fontWeight = FontWeight.Bold),
        titleMedium = t.titleMedium.copy(fontWeight = FontWeight.Bold),
        titleSmall = t.titleSmall.copy(fontWeight = FontWeight.Bold),
        labelLarge = t.labelLarge.copy(fontWeight = FontWeight.Bold),
    )
}

/** Whether [look] comes out dark on this phone right now. */
@Composable
fun isDarkLook(look: String): Boolean = when (look) {
    Prefs.LOOK_SUNRISE -> false
    Prefs.LOOK_LAGOON -> true
    else -> isSystemInDarkTheme()
}

/**
 * Sunrise or Lagoon. [look] is one of Prefs.LOOK_*; "follow" uses Sunrise by day and Lagoon when
 * the phone is in dark mode. Left null, the saved choice is read (for screens with no view model).
 */
@Composable
fun HomeBrainTheme(look: String? = null, content: @Composable () -> Unit) {
    val ctx = LocalContext.current
    val chosen = look ?: Prefs(ctx).look
    val dark = isDarkLook(chosen)
    val view = LocalView.current
    if (!view.isInEditMode) SideEffect {
        val window = (view.context as? Activity)?.window ?: return@SideEffect
        val bars = WindowCompat.getInsetsController(window, view)
        bars.isAppearanceLightStatusBars = !dark
        bars.isAppearanceLightNavigationBars = !dark
    }
    CompositionLocalProvider(LocalHb provides if (dark) LagoonColors else SunriseColors) {
        MaterialTheme(colorScheme = if (dark) LagoonScheme else SunriseScheme, shapes = Rounded, typography = AppType, content = content)
    }
}
