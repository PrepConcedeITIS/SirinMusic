package ru.rainedev.sirinmusic.ui.theme

import android.database.ContentObserver
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.setValue
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import ru.rainedev.sirinmusic.R
import androidx.activity.compose.LocalActivity
import androidx.core.view.WindowCompat
import ru.rainedev.sirinmusic.data.*

/**
 * Фиксированная тёмная палитра веб-издания rainedev (player/internal/static/rainedev.css):
 * фон #141218, акцент #d0bcff, второй акцент #adcab7, приглушённый текст #c1b7cb.
 * Контейнеры — те же color-mix-проценты: primaryContainer = accent 15% поверх фона,
 * secondaryContainer = accent2 13%.
 */
internal fun raineDevDarkScheme(): ColorScheme = darkColorScheme().copy(
    primary = Color(0xFFD0BCFF),
    onPrimary = Color(0xFF362452),
    primaryContainer = Color(0xFF302C3B),
    onPrimaryContainer = Color(0xFFD0BCFF),
    inversePrimary = Color(0xFF6750A4),
    secondary = Color(0xFFADCAB7),
    onSecondary = Color(0xFF17301F),
    secondaryContainer = Color(0xFF282A2D),
    onSecondaryContainer = Color(0xFFADCAB7),
    tertiary = Color(0xFFB6C1D6),
    onTertiary = Color(0xFF22303A),
    tertiaryContainer = Color(0xFF2B2535),
    onTertiaryContainer = Color(0xFFB6C1D6),
    background = Color(0xFF141218),
    onBackground = Color(0xFFE8E0ED),
    surface = Color(0xFF211E27),
    onSurface = Color(0xFFE8E0ED),
    surfaceVariant = Color(0xFF2B2535),
    onSurfaceVariant = Color(0xFFC1B7CB),
    surfaceTint = Color(0xFFD0BCFF),
    inverseSurface = Color(0xFFE8E0ED),
    inverseOnSurface = Color(0xFF211E27),
    error = Color(0xFFFFB4AB),
    onError = Color(0xFF690005),
    errorContainer = Color(0xFF93000A),
    onErrorContainer = Color(0xFFFFDAD6),
    outline = Color(0xFF938DA0),
    outlineVariant = Color(0xFF4A4354),
    scrim = Color(0xFF000000),
    surfaceBright = Color(0xFF2C2834),
    surfaceDim = Color(0xFF141218),
    surfaceContainer = Color(0xFF211E27),
    surfaceContainerHigh = Color(0xFF292530),
    surfaceContainerHighest = Color(0xFF2F2B37),
    surfaceContainerLow = Color(0xFF1C1921),
    surfaceContainerLowest = Color(0xFF191620),
)

/**
 * IBM Plex — шрифты веб-издания rainedev (--font/--display: IBM Plex Sans,
 * --mono: IBM Plex Mono). Лицензии OFL — в res/font.
 */
internal val musikFont = FontFamily(
    Font(R.font.ibm_plex_sans_regular, FontWeight.Normal),
    Font(R.font.ibm_plex_sans_medium, FontWeight.Medium),
    Font(R.font.ibm_plex_sans_semibold, FontWeight.SemiBold),
    Font(R.font.ibm_plex_sans_bold, FontWeight.Bold),
)

internal val musikMono = FontFamily(
    Font(R.font.ibm_plex_mono_regular, FontWeight.Normal),
    Font(R.font.ibm_plex_mono_medium, FontWeight.Medium),
)

/** Вся типографика M3 на IBM Plex Sans — как у веб-издания rainedev. */
internal fun raineDevTypography(): Typography {
    val base = Typography()
    fun TextStyle.sans() = copy(fontFamily = musikFont)
    return base.copy(
        displayLarge = base.displayLarge.sans(),
        displayMedium = base.displayMedium.sans(),
        displaySmall = base.displaySmall.sans(),
        headlineLarge = base.headlineLarge.sans(),
        headlineMedium = base.headlineMedium.sans(),
        headlineSmall = base.headlineSmall.sans(),
        titleLarge = base.titleLarge.sans(),
        titleMedium = base.titleMedium.sans(),
        titleSmall = base.titleSmall.sans(),
        bodyLarge = base.bodyLarge.sans(),
        bodyMedium = base.bodyMedium.sans(),
        bodySmall = base.bodySmall.sans(),
        labelLarge = base.labelLarge.sans(),
        labelMedium = base.labelMedium.sans(),
        labelSmall = base.labelSmall.sans(),
    )
}

/** Скругления веб-издания: карточки 24–32, мелочи 16, кнопки-пилюли остаются full. */
internal val raineDevShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(16.dp),
    medium = RoundedCornerShape(20.dp),
    large = RoundedCornerShape(24.dp),
    extraLarge = RoundedCornerShape(32.dp),
)

internal fun seedColors(seed: Int, dark: Boolean): ColorScheme {
    // Палитра RaineDev в тёмной теме воспроизводит фиксированные токены веб-издания,
    // а не тон из material-color-utilities.
    if (dark && seed == 0xFFD0BCFF.toInt()) return raineDevDarkScheme()
    val scheme = com.materialkolor.scheme.SchemeTonalSpot(
        com.materialkolor.hct.Hct.fromInt(seed), dark, 0.0)
    return (if (dark) darkColorScheme() else lightColorScheme()).copy(
        primary = Color(scheme.primary),
        onPrimary = Color(scheme.onPrimary),
        primaryContainer = Color(scheme.primaryContainer),
        onPrimaryContainer = Color(scheme.onPrimaryContainer),
        inversePrimary = Color(scheme.inversePrimary),
        secondary = Color(scheme.secondary),
        onSecondary = Color(scheme.onSecondary),
        secondaryContainer = Color(scheme.secondaryContainer),
        onSecondaryContainer = Color(scheme.onSecondaryContainer),
        tertiary = Color(scheme.tertiary),
        onTertiary = Color(scheme.onTertiary),
        tertiaryContainer = Color(scheme.tertiaryContainer),
        onTertiaryContainer = Color(scheme.onTertiaryContainer),
        background = Color(scheme.background),
        onBackground = Color(scheme.onBackground),
        surface = Color(scheme.surface),
        onSurface = Color(scheme.onSurface),
        surfaceVariant = Color(scheme.surfaceVariant),
        onSurfaceVariant = Color(scheme.onSurfaceVariant),
        surfaceTint = Color(scheme.surfaceTint),
        inverseSurface = Color(scheme.inverseSurface),
        inverseOnSurface = Color(scheme.inverseOnSurface),
        error = Color(scheme.error),
        onError = Color(scheme.onError),
        errorContainer = Color(scheme.errorContainer),
        onErrorContainer = Color(scheme.onErrorContainer),
        outline = Color(scheme.outline),
        outlineVariant = Color(scheme.outlineVariant),
        scrim = Color(scheme.scrim),
        surfaceBright = Color(scheme.surfaceBright),
        surfaceDim = Color(scheme.surfaceDim),
        surfaceContainer = Color(scheme.surfaceContainer),
        surfaceContainerHigh = Color(scheme.surfaceContainerHigh),
        surfaceContainerHighest = Color(scheme.surfaceContainerHighest),
        surfaceContainerLow = Color(scheme.surfaceContainerLow),
        surfaceContainerLowest = Color(scheme.surfaceContainerLowest),
    )
}

@Composable
fun SirinMusicTheme(appearance: Appearance = Appearance(), content: @Composable () -> Unit) {
    val dark = when (appearance.theme) {
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
        ThemeMode.LIGHT -> false
        ThemeMode.DARK -> true
    }
    val context = LocalContext.current
    val activity = LocalActivity.current
    SideEffect {
        activity?.window?.let { window ->
            WindowCompat.getInsetsController(window, window.decorView).apply {
                isAppearanceLightStatusBars = !dark
                isAppearanceLightNavigationBars = !dark
            }
        }
    }
    // Системная палитра может смениться на живом процессе (новые обои, смена пресета).
    // Счётчик наблюдения заставляет пересчитать динамическую схему без перезапуска.
    var systemPaletteKey by remember { mutableIntStateOf(0) }
    DisposableEffect(context) {
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) { systemPaletteKey++ }
        }
        context.contentResolver.registerContentObserver(
            Settings.Secure.getUriFor("theme_customization_overlay_packages"), true, observer)
        onDispose { context.contentResolver.unregisterContentObserver(observer) }
    }
    val colors = if (appearance.dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        remember(systemPaletteKey, dark) { if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context) }
    } else androidx.compose.runtime.remember(appearance.palette, appearance.customColor, dark) {
        seedColors(if (appearance.palette == Palette.CUSTOM) appearance.customColor else appearance.palette.seed, dark)
    }
    MaterialTheme(colorScheme = colors, shapes = raineDevShapes, typography = raineDevTypography(), content = content)
}
