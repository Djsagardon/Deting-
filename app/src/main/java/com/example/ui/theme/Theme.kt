package com.example.ui.theme

import android.app.Activity
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat

private val BondlyDarkColorScheme = darkColorScheme(
    primary = BondlyPink,
    onPrimary = TextWhite,
    primaryContainer = Color(0xFF47122B),
    onPrimaryContainer = Color(0xFFFFD8E4),
    secondary = BondlyPurple,
    onSecondary = TextWhite,
    secondaryContainer = CharcoalCardElevated,
    onSecondaryContainer = TextLightGrey,
    tertiary = BondlyGold,
    onTertiary = CharcoalDark,
    background = CharcoalDark,
    onBackground = TextWhite,
    surface = CharcoalSurface,
    onSurface = TextWhite,
    surfaceVariant = CharcoalCard,
    onSurfaceVariant = TextLightGrey,
    surfaceContainerLowest = CharcoalDark,
    surfaceContainerLow = CharcoalSurface,
    surfaceContainer = CharcoalCard,
    surfaceContainerHigh = CharcoalCardElevated,
    surfaceContainerHighest = Color(0xFF302C48),
    error = ErrorRed,
    onError = TextWhite,
    outline = CharcoalBorder,
    outlineVariant = Color(0xFF28253C)
)

private val BondlyLightColorScheme = lightColorScheme(
    primary = BondlyPinkDark,
    onPrimary = TextWhite,
    primaryContainer = Color(0xFFFFE2EC),
    onPrimaryContainer = Color(0xFF5D0A29),
    secondary = BondlyPurple,
    onSecondary = TextWhite,
    secondaryContainer = PorcelainCardElevated,
    onSecondaryContainer = InkSecondary,
    tertiary = Color(0xFFD98B00),
    onTertiary = TextWhite,
    background = PorcelainBackground,
    onBackground = InkPrimary,
    surface = PorcelainSurface,
    onSurface = InkPrimary,
    surfaceVariant = PorcelainCardElevated,
    onSurfaceVariant = InkSecondary,
    surfaceContainerLowest = PorcelainSurface,
    surfaceContainerLow = PorcelainBackground,
    surfaceContainer = PorcelainSurface,
    surfaceContainerHigh = PorcelainCardElevated,
    surfaceContainerHighest = Color(0xFFEAE1F2),
    error = ErrorRed,
    onError = TextWhite,
    outline = PorcelainBorder,
    outlineVariant = Color(0xFFEDE6F2)
)

val BondlyShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(18.dp),
    large = RoundedCornerShape(24.dp),
    extraLarge = RoundedCornerShape(30.dp)
)

val LocalBondlyColors = staticCompositionLocalOf { DarkBondlyPalette }

object BondlyTheme {
    val colors: BondlyPalette
        @Composable
        @ReadOnlyComposable
        get() = LocalBondlyColors.current
}

@Composable
fun BondlyTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit
) {
    val colorScheme = if (darkTheme) BondlyDarkColorScheme else BondlyLightColorScheme
    val bondlyColors = if (darkTheme) DarkBondlyPalette else LightBondlyPalette

    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = (view.context as? Activity)?.window
            if (window != null) {
                @Suppress("DEPRECATION")
                window.statusBarColor = Color.Transparent.toArgb()
                @Suppress("DEPRECATION")
                window.navigationBarColor = bondlyColors.navBarContainer.toArgb()
                val controller = WindowCompat.getInsetsController(window, view)
                controller.isAppearanceLightStatusBars = !darkTheme
                controller.isAppearanceLightNavigationBars = !darkTheme
            }
        }
    }

    CompositionLocalProvider(LocalBondlyColors provides bondlyColors) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = Typography,
            shapes = BondlyShapes,
            content = content
        )
    }
}
