package com.example.ui.theme

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color

// Brand Accents
val BondlyPink = Color(0xFFFF2D75)
val BondlyPinkDark = Color(0xFFD91B5C)
val BondlyMagenta = Color(0xFFE02885)
val BondlyPurple = Color(0xFF832CE5)
val BondlyViolet = Color(0xFF4A00E0)
val BondlyRose = Color(0xFFFF6584)
val BondlyGold = Color(0xFFFFB800)

// Dark Palette Tokens
val CharcoalDark = Color(0xFF0C0B13)
val CharcoalSurface = Color(0xFF141220)
val CharcoalCard = Color(0xFF1C1A2C)
val CharcoalCardElevated = Color(0xFF26233B)
val CharcoalBorder = Color(0xFF34304E)

// Light Palette Tokens
val PorcelainBackground = Color(0xFFFAF7FB)
val PorcelainSurface = Color(0xFFFFFFFF)
val PorcelainCard = Color(0xFFFFFFFF)
val PorcelainCardElevated = Color(0xFFF3EDF7)
val PorcelainBorder = Color(0xFFE5DCEB)

// Text Tokens (Static)
val TextWhite = Color(0xFFFFFFFF)
val TextLightGrey = Color(0xFFD4D1E0)
val TextMuted = Color(0xFF8E8AA3)

val InkPrimary = Color(0xFF171324)
val InkSecondary = Color(0xFF4A435C)
val InkMuted = Color(0xFF776F8B)

// Semantic Status Colors
val OnlineGreen = Color(0xFF00C853)
val OnlineGreenBright = Color(0xFF00E676)
val VerifiedBlue = Color(0xFF2979FF)
val ErrorRed = Color(0xFFE53950)
val SuperLikeBlue = Color(0xFF00B0FF)
val WarningOrange = Color(0xFFFF9100)

// Gradients
val BondlyGradient = Brush.horizontalGradient(
    listOf(BondlyPink, BondlyMagenta, BondlyPurple)
)

val BondlyVerticalGradient = Brush.verticalGradient(
    listOf(BondlyPink, BondlyPurple)
)

val CardOverlayGradient = Brush.verticalGradient(
    listOf(Color.Transparent, Color(0x66000000), Color(0xF00C0B13))
)

val PhotoTopScrim = Brush.verticalGradient(
    listOf(Color(0x99000000), Color.Transparent)
)

val GoldGradient = Brush.horizontalGradient(
    listOf(Color(0xFFFFB800), Color(0xFFFF9800))
)

@Immutable
data class BondlyPalette(
    val isDark: Boolean,
    val background: Color,
    val surface: Color,
    val card: Color,
    val cardElevated: Color,
    val border: Color,
    val textPrimary: Color,
    val textSecondary: Color,
    val textMuted: Color,
    val brandPrimary: Color,
    val brandPrimarySoft: Color,
    val brandSecondary: Color,
    val brandSecondarySoft: Color,
    val incomingBubble: Color,
    val incomingBubbleBorder: Color,
    val incomingBubbleText: Color,
    val outgoingBubbleText: Color,
    val navBarContainer: Color,
    val navBarIndicator: Color,
    val shimmerBase: Color,
    val destructiveSoft: Color,
    val successSoft: Color,
    val warningSoft: Color
)

val DarkBondlyPalette = BondlyPalette(
    isDark = true,
    background = CharcoalDark,
    surface = CharcoalSurface,
    card = CharcoalCard,
    cardElevated = CharcoalCardElevated,
    border = CharcoalBorder,
    textPrimary = TextWhite,
    textSecondary = TextLightGrey,
    textMuted = TextMuted,
    brandPrimary = BondlyPink,
    brandPrimarySoft = BondlyPink.copy(alpha = 0.16f),
    brandSecondary = BondlyPurple,
    brandSecondarySoft = BondlyPurple.copy(alpha = 0.18f),
    incomingBubble = CharcoalCardElevated,
    incomingBubbleBorder = CharcoalBorder,
    incomingBubbleText = TextWhite,
    outgoingBubbleText = TextWhite,
    navBarContainer = CharcoalSurface,
    navBarIndicator = BondlyPink.copy(alpha = 0.16f),
    shimmerBase = CharcoalCardElevated,
    destructiveSoft = ErrorRed.copy(alpha = 0.16f),
    successSoft = OnlineGreenBright.copy(alpha = 0.16f),
    warningSoft = WarningOrange.copy(alpha = 0.16f)
)

val LightBondlyPalette = BondlyPalette(
    isDark = false,
    background = PorcelainBackground,
    surface = PorcelainSurface,
    card = PorcelainCard,
    cardElevated = PorcelainCardElevated,
    border = PorcelainBorder,
    textPrimary = InkPrimary,
    textSecondary = InkSecondary,
    textMuted = InkMuted,
    brandPrimary = BondlyPinkDark,
    brandPrimarySoft = BondlyPink.copy(alpha = 0.10f),
    brandSecondary = BondlyPurple,
    brandSecondarySoft = BondlyPurple.copy(alpha = 0.10f),
    incomingBubble = Color(0xFFF0EAF5),
    incomingBubbleBorder = Color(0xFFE2D7EC),
    incomingBubbleText = InkPrimary,
    outgoingBubbleText = TextWhite,
    navBarContainer = PorcelainSurface,
    navBarIndicator = BondlyPink.copy(alpha = 0.12f),
    shimmerBase = PorcelainCardElevated,
    destructiveSoft = ErrorRed.copy(alpha = 0.10f),
    successSoft = OnlineGreen.copy(alpha = 0.12f),
    warningSoft = WarningOrange.copy(alpha = 0.12f)
)
