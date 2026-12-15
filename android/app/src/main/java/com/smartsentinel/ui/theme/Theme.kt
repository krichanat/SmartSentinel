package com.smartsentinel.ui.theme

import android.annotation.SuppressLint
import android.app.UiModeManager
import android.content.Context
import android.os.Build
import androidx.annotation.StringRes
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import com.google.android.material.color.utilities.DynamicColor
import com.google.android.material.color.utilities.DynamicScheme
import com.google.android.material.color.utilities.Hct
import com.google.android.material.color.utilities.MaterialDynamicColors
import com.google.android.material.color.utilities.SchemeMonochrome
import com.google.android.material.color.utilities.SchemeRainbow
import com.smartsentinel.R

/**
 * The colour choices offered when dynamic colour is off.
 *
 * BASELINE is Material's static baseline scheme (m3.material.io "Choosing a scheme": Material provides
 * a static baseline color scheme), i.e. Compose's own lightColorScheme() / darkColorScheme().
 *
 * The others are the "basic colors" of Android's own Wallpaper & style picker (AOSP
 * packages/apps/ThemePicker, themes/res/values/colors.xml and strings.xml): the same seed colours, the
 * same names, and the same scheme style the picker uses for them (RAINBOW for the seven colours,
 * MONOCHROMATIC for the grey one). Schemes are generated with Material Color Utilities, Google's colour
 * library, which ships inside Material Components for Android.
 */
enum class Palette(val key: String, val seed: Int, @StringRes val label: Int) {
    BASELINE("baseline", 0xFF6750A4.toInt(), R.string.palette_baseline),
    RED("red", 0xFFFFB2B5.toInt(), R.string.palette_red),
    ORANGE("orange", 0xFFFFB868.toInt(), R.string.palette_orange),
    YELLOW("yellow", 0xFFE9C44A.toInt(), R.string.palette_yellow),
    GREEN("green", 0xFFBAF293.toInt(), R.string.palette_green),
    BLUE("blue", 0xFF96CBFF.toInt(), R.string.palette_blue),
    PURPLE("purple", 0xFFCBBFFF.toInt(), R.string.palette_purple),
    MAGENTA("magenta", 0xFFF5ACFB.toInt(), R.string.palette_magenta),
    MONOCHROME("monochrome", 0xFFFFFF00.toInt(), R.string.palette_monochrome);

    companion object {
        fun of(key: String) = entries.firstOrNull { it.key == key } ?: BASELINE
    }
}

/** What the theme needs from the settings. */
data class ThemeChoice(val dynamic: Boolean = true, val palette: Palette = Palette.BASELINE)

/**
 * Material 3 Expressive theme with the expressive motion scheme and the default type and shape scales.
 * Colour: the wallpaper's dynamic colours when [choice] asks for them (every supported device is
 * Android 13+, so they are always available), otherwise the chosen static palette.
 */
@Composable
fun SentinelTheme(choice: ThemeChoice = ThemeChoice(), content: @Composable () -> Unit) {
    val context = LocalContext.current
    val dark = isSystemInDarkTheme()
    val colors = when {
        choice.dynamic -> if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        else -> remember(choice.palette, dark) { paletteScheme(choice.palette, dark, systemContrast(context)) }
    }
    MaterialExpressiveTheme(colorScheme = colors, motionScheme = MotionScheme.expressive(), content = content)
}

/** The user's contrast setting (Android 14+, -1..1); standard contrast before that. */
private fun systemContrast(context: Context): Double =
    if (Build.VERSION.SDK_INT >= 34) context.getSystemService(UiModeManager::class.java).contrast.toDouble() else 0.0

/** The scheme for a palette: the baseline as is, the others generated from their seed. */
fun paletteScheme(p: Palette, dark: Boolean, contrast: Double = 0.0): ColorScheme {
    if (p == Palette.BASELINE) return if (dark) darkColorScheme() else lightColorScheme()
    val hct = Hct.fromInt(p.seed)
    val scheme = if (p == Palette.MONOCHROME) SchemeMonochrome(hct, dark, contrast) else SchemeRainbow(hct, dark, contrast)
    return scheme.toColorScheme(dark)
}

/** Every Material colour role, read from the generated scheme. */
@SuppressLint("RestrictedApi")
private fun DynamicScheme.toColorScheme(dark: Boolean): ColorScheme {
    val m = MaterialDynamicColors()
    val s = this
    fun c(d: DynamicColor) = Color(d.getArgb(s))
    val base = if (dark) darkColorScheme() else lightColorScheme()
    return base.copy(
        primary = c(m.primary()), onPrimary = c(m.onPrimary()),
        primaryContainer = c(m.primaryContainer()), onPrimaryContainer = c(m.onPrimaryContainer()),
        inversePrimary = c(m.inversePrimary()),
        secondary = c(m.secondary()), onSecondary = c(m.onSecondary()),
        secondaryContainer = c(m.secondaryContainer()), onSecondaryContainer = c(m.onSecondaryContainer()),
        tertiary = c(m.tertiary()), onTertiary = c(m.onTertiary()),
        tertiaryContainer = c(m.tertiaryContainer()), onTertiaryContainer = c(m.onTertiaryContainer()),
        background = c(m.background()), onBackground = c(m.onBackground()),
        surface = c(m.surface()), onSurface = c(m.onSurface()),
        surfaceVariant = c(m.surfaceVariant()), onSurfaceVariant = c(m.onSurfaceVariant()),
        surfaceTint = c(m.surfaceTint()),
        inverseSurface = c(m.inverseSurface()), inverseOnSurface = c(m.inverseOnSurface()),
        error = c(m.error()), onError = c(m.onError()),
        errorContainer = c(m.errorContainer()), onErrorContainer = c(m.onErrorContainer()),
        outline = c(m.outline()), outlineVariant = c(m.outlineVariant()), scrim = c(m.scrim()),
        surfaceBright = c(m.surfaceBright()), surfaceDim = c(m.surfaceDim()),
        surfaceContainer = c(m.surfaceContainer()), surfaceContainerHigh = c(m.surfaceContainerHigh()),
        surfaceContainerHighest = c(m.surfaceContainerHighest()), surfaceContainerLow = c(m.surfaceContainerLow()),
        surfaceContainerLowest = c(m.surfaceContainerLowest()),
        primaryFixed = c(m.primaryFixed()), primaryFixedDim = c(m.primaryFixedDim()),
        onPrimaryFixed = c(m.onPrimaryFixed()), onPrimaryFixedVariant = c(m.onPrimaryFixedVariant()),
        secondaryFixed = c(m.secondaryFixed()), secondaryFixedDim = c(m.secondaryFixedDim()),
        onSecondaryFixed = c(m.onSecondaryFixed()), onSecondaryFixedVariant = c(m.onSecondaryFixedVariant()),
        tertiaryFixed = c(m.tertiaryFixed()), tertiaryFixedDim = c(m.tertiaryFixedDim()),
        onTertiaryFixed = c(m.onTertiaryFixed()), onTertiaryFixedVariant = c(m.onTertiaryFixedVariant()),
    )
}
