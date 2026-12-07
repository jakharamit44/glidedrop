package ds.tokens

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import com.kyant.shapes.Capsule
import com.kyant.shapes.RoundedRectangle

@Immutable
data class DsColors(
    val bgAccentSubtle: Color,
    val bgActionPrimary: Color,
    val bgDisabled: Color,
    val bgErrorSubtle: Color,
    val bgNeutralSubtle: Color,
    val bgSuccessBold: Color,
    val bgSuccessSubtle: Color,
    val bgWarningSubtle: Color,
    val borderAccent: Color,
    val borderDefault: Color,
    val borderSeparator: Color,
    val borderSubtle: Color,
    val borderWarning: Color,
    val catBlue: Color,
    val catPink: Color,
    val catGreen: Color,
    val catAmber: Color,
    val catIndigo: Color,
    val catTeal: Color,
    val iconAccent: Color,
    val iconDefault: Color,
    val iconOnAction: Color,
    val iconSubtle: Color,
    val surfaceBase: Color,
    val surfaceContainer: Color,
    val surfaceNav: Color,
    val surfaceOverlay: Color,
    val surfaceRaised: Color,
    val surfaceSunken: Color,
    val textAccent: Color,
    val textDanger: Color,
    val textDisabled: Color,
    val textOnAction: Color,
    val textOnDanger: Color,
    val textOnSuccess: Color,
    val textOnSurface: Color,
    val textPrimary: Color,
    val textSecondary: Color,
    val textSuccess: Color,
    val textTertiary: Color,
    val textWarning: Color,
)

val DsLightColors = DsColors(
    bgAccentSubtle = Color(0xFFE0EEFF),
    bgActionPrimary = Color(0xFF006CE0),
    bgDisabled = Color(0xFFDCE1EA),
    bgErrorSubtle = Color(0xFFFFE5E4),
    bgNeutralSubtle = Color(0xFFE7ECF5),
    bgSuccessBold = Color(0xFF28A745),
    bgSuccessSubtle = Color(0xFFE1F9E8),
    bgWarningSubtle = Color(0xFFFFF1DB),
    borderAccent = Color(0xFF006CE0),
    borderDefault = Color(0xFFC5CEE0),
    borderSeparator = Color(0xFFD6DFEE),
    borderSubtle = Color(0xFFE2E9F5),
    borderWarning = Color(0xFFFF9500),
    catBlue = Color(0xFF007AFF),
    catPink = Color(0xFFFF2D55),
    catGreen = Color(0xFF34C759),
    catAmber = Color(0xFFFF9500),
    catIndigo = Color(0xFFAF52DE),
    catTeal = Color(0xFF30B0C7),
    iconAccent = Color(0xFF007AFF),
    iconDefault = Color(0xFF1C1C1E),
    iconOnAction = Color(0xFFFFFFFF),
    iconSubtle = Color(0xFF525866),
    surfaceBase = Color(0xFFDCE8FA),
    surfaceContainer = Color(0xFFE4ECFA),
    surfaceNav = Color(0xFFEEF4FC),
    surfaceOverlay = Color(0xFFF6F9FF),
    surfaceRaised = Color(0xFFFFFFFF),
    surfaceSunken = Color(0xFFE8EEF8),
    textAccent = Color(0xFF005ECB),
    textDanger = Color(0xFFC40013),
    textDisabled = Color(0xFF8E8E93),
    textOnAction = Color(0xFFFFFFFF),
    textOnDanger = Color(0xFFFFFFFF),
    textOnSuccess = Color(0xFFFFFFFF),
    textOnSurface = Color(0xFF000000),
    textPrimary = Color(0xFF000000),
    textSecondary = Color(0xFF3C3C43),
    textSuccess = Color(0xFF146C2E),
    textTertiary = Color(0xFF5A5A64),
    textWarning = Color(0xFFB25000),
)

val DsDarkColors = DsColors(
    bgAccentSubtle = Color(0xFF0E2B50),
    bgActionPrimary = Color(0xFF0A84FF),
    bgDisabled = Color(0xFF2C2C2E),
    bgErrorSubtle = Color(0xFF3A1618),
    bgNeutralSubtle = Color(0xFF1E222D),
    bgSuccessBold = Color(0xFF30D158),
    bgSuccessSubtle = Color(0xFF0F2F1C),
    bgWarningSubtle = Color(0xFF33220B),
    borderAccent = Color(0xFF409CFF),
    borderDefault = Color(0xFF353A48),
    borderSeparator = Color(0xFF252936),
    borderSubtle = Color(0xFF252936),
    borderWarning = Color(0xFFFF9F0A),
    catBlue = Color(0xFF0A84FF),
    catPink = Color(0xFFFF375F),
    catGreen = Color(0xFF30D158),
    catAmber = Color(0xFFFF9F0A),
    catIndigo = Color(0xFFBF5AF2),
    catTeal = Color(0xFF40C8E0),
    iconAccent = Color(0xFF409CFF),
    iconDefault = Color(0xFFF2F2F7),
    iconOnAction = Color(0xFFFFFFFF),
    iconSubtle = Color(0xFFA0A5B2),
    surfaceBase = Color(0xFF05070D),
    surfaceContainer = Color(0xFF232734),
    surfaceNav = Color(0xFF131620),
    surfaceOverlay = Color(0xFF1A1D27),
    surfaceRaised = Color(0xFF1C1F2A),
    surfaceSunken = Color(0xFF212532),
    textAccent = Color(0xFF409CFF),
    textDanger = Color(0xFFFF5A52),
    textDisabled = Color(0xFF6E717C),
    textOnAction = Color(0xFFFFFFFF),
    textOnDanger = Color(0xFF05070D),
    textOnSuccess = Color(0xFF05070D),
    textOnSurface = Color(0xFFFFFFFF),
    textPrimary = Color(0xFFFFFFFF),
    textSecondary = Color(0xFFAEAEB2),
    textSuccess = Color(0xFF30D158),
    textTertiary = Color(0xFF98989F),
    textWarning = Color(0xFFFF9F0A),
)

val LocalDsColors = compositionLocalOf { DsLightColors }

fun lerpDsColors(from: DsColors, to: DsColors, fraction: Float): DsColors {
    val t = fraction.coerceIn(0f, 1f)
    if (t <= 0f) return from
    if (t >= 1f) return to
    return DsColors(
        bgAccentSubtle = lerp(from.bgAccentSubtle, to.bgAccentSubtle, t),
        bgActionPrimary = lerp(from.bgActionPrimary, to.bgActionPrimary, t),
        bgDisabled = lerp(from.bgDisabled, to.bgDisabled, t),
        bgErrorSubtle = lerp(from.bgErrorSubtle, to.bgErrorSubtle, t),
        bgNeutralSubtle = lerp(from.bgNeutralSubtle, to.bgNeutralSubtle, t),
        bgSuccessBold = lerp(from.bgSuccessBold, to.bgSuccessBold, t),
        bgSuccessSubtle = lerp(from.bgSuccessSubtle, to.bgSuccessSubtle, t),
        bgWarningSubtle = lerp(from.bgWarningSubtle, to.bgWarningSubtle, t),
        borderAccent = lerp(from.borderAccent, to.borderAccent, t),
        borderDefault = lerp(from.borderDefault, to.borderDefault, t),
        borderSeparator = lerp(from.borderSeparator, to.borderSeparator, t),
        borderSubtle = lerp(from.borderSubtle, to.borderSubtle, t),
        borderWarning = lerp(from.borderWarning, to.borderWarning, t),
        catBlue = lerp(from.catBlue, to.catBlue, t),
        catPink = lerp(from.catPink, to.catPink, t),
        catGreen = lerp(from.catGreen, to.catGreen, t),
        catAmber = lerp(from.catAmber, to.catAmber, t),
        catIndigo = lerp(from.catIndigo, to.catIndigo, t),
        catTeal = lerp(from.catTeal, to.catTeal, t),
        iconAccent = lerp(from.iconAccent, to.iconAccent, t),
        iconDefault = lerp(from.iconDefault, to.iconDefault, t),
        iconOnAction = lerp(from.iconOnAction, to.iconOnAction, t),
        iconSubtle = lerp(from.iconSubtle, to.iconSubtle, t),
        surfaceBase = lerp(from.surfaceBase, to.surfaceBase, t),
        surfaceContainer = lerp(from.surfaceContainer, to.surfaceContainer, t),
        surfaceNav = lerp(from.surfaceNav, to.surfaceNav, t),
        surfaceOverlay = lerp(from.surfaceOverlay, to.surfaceOverlay, t),
        surfaceRaised = lerp(from.surfaceRaised, to.surfaceRaised, t),
        surfaceSunken = lerp(from.surfaceSunken, to.surfaceSunken, t),
        textAccent = lerp(from.textAccent, to.textAccent, t),
        textDanger = lerp(from.textDanger, to.textDanger, t),
        textDisabled = lerp(from.textDisabled, to.textDisabled, t),
        textOnAction = lerp(from.textOnAction, to.textOnAction, t),
        textOnDanger = lerp(from.textOnDanger, to.textOnDanger, t),
        textOnSuccess = lerp(from.textOnSuccess, to.textOnSuccess, t),
        textOnSurface = lerp(from.textOnSurface, to.textOnSurface, t),
        textPrimary = lerp(from.textPrimary, to.textPrimary, t),
        textSecondary = lerp(from.textSecondary, to.textSecondary, t),
        textSuccess = lerp(from.textSuccess, to.textSuccess, t),
        textTertiary = lerp(from.textTertiary, to.textTertiary, t),
        textWarning = lerp(from.textWarning, to.textWarning, t),
    )
}

val DsTextFamily: FontFamily = FontFamily.Default

object DsType {
    val displayTitle = TextStyle(fontFamily = DsTextFamily, fontSize = 24.sp, lineHeight = 30.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.02).em)
    val headline = TextStyle(fontFamily = DsTextFamily, fontSize = 20.sp, lineHeight = 26.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.015).em)
    val titleLg = TextStyle(fontFamily = DsTextFamily, fontSize = 18.sp, lineHeight = 24.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.em)
    val titleMd = TextStyle(fontFamily = DsTextFamily, fontSize = 16.sp, lineHeight = 22.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.em)
    val titleSm = TextStyle(fontFamily = DsTextFamily, fontSize = 14.5.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.em)
    val titleXs = TextStyle(fontFamily = DsTextFamily, fontSize = 13.5.sp, lineHeight = 18.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.em)
    val bodyLg = TextStyle(fontFamily = DsTextFamily, fontSize = 15.sp, lineHeight = 22.sp, fontWeight = FontWeight.Normal, letterSpacing = 0.em)
    val bodyMd = TextStyle(fontFamily = DsTextFamily, fontSize = 13.5.sp, lineHeight = 19.sp, fontWeight = FontWeight.Normal, letterSpacing = 0.em)
    val bodySm = TextStyle(fontFamily = DsTextFamily, fontSize = 12.sp, lineHeight = 16.sp, fontWeight = FontWeight.Normal, letterSpacing = 0.005.em)
    val labelXl = TextStyle(fontFamily = DsTextFamily, fontSize = 15.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.em)
    val labelLg = TextStyle(fontFamily = DsTextFamily, fontSize = 13.5.sp, lineHeight = 18.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.em)
    val labelMd = TextStyle(fontFamily = DsTextFamily, fontSize = 12.sp, lineHeight = 16.sp, fontWeight = FontWeight.Medium, letterSpacing = 0.005.em)
    val labelSm = TextStyle(fontFamily = DsTextFamily, fontSize = 11.sp, lineHeight = 14.sp, fontWeight = FontWeight.Medium, letterSpacing = 0.01.em)
}

object DsSpacing {
    val space1 = 4.dp
    val space2 = 8.dp
    val space3 = 12.dp
    val space4 = 16.dp
    val space5 = 20.dp
    val space6 = 24.dp
    val space8 = 32.dp
    val screenHorizontalCompact = 16.dp
    val screenHorizontalWide = 28.dp
    val cardPadding = 14.dp
    val cardGap = 12.dp
    val rowMinHeight = 52.dp
    val buttonHeight = 48.dp
    val touchTarget = 48.dp
    val borderHairline = 0.75.dp
}

object DsShapes {
    val inner: Shape = RoundedRectangle(10.dp)
    val control: Shape = RoundedRectangle(12.dp)
    val button: Shape = RoundedRectangle(14.dp)
    val card: Shape = RoundedRectangle(22.dp)
    val feature: Shape = RoundedRectangle(26.dp)
    val pill: Shape = Capsule()
}

object DsMotion {
    val EaseOut = CubicBezierEasing(0.23f, 1f, 0.32f, 1f)
    val EaseExit = CubicBezierEasing(0.23f, 1f, 0.32f, 1f)
    val EaseInOut = CubicBezierEasing(0.77f, 0f, 0.175f, 1f)
    const val scalePress = 0.97f
    const val enterScale = 0.96f
    const val DurationExitMs = 120
    const val DurationFastMs = 135
    const val DurationDefaultMs = 185
    const val DurationThemeMs = 175
    const val DurationProgressMs = 220

    fun <T> springEffectsDefault() = spring<T>(dampingRatio = 1f, stiffness = 1600f)
    fun <T> springSegmented() = spring<T>(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = 620f)
    fun <T> springGlassPill() = spring<T>(dampingRatio = 0.84f, stiffness = 460f)
    fun <T> springLayout() = spring<T>(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessMediumLow)
}
