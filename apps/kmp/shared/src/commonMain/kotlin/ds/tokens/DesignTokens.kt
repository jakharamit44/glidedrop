package ds.tokens

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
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
    val glassCardSurface: Color,
    val glassChromeSurface: Color,
    val iconAccent: Color,
    val iconDanger: Color,
    val iconDefault: Color,
    val iconOnAction: Color,
    val iconOnCategory: Color,
    val iconSubtle: Color,
    val iconSuccess: Color,
    val scrimBadgeRing: Color,
    val surfaceBase: Color,
    val surfaceContainer: Color,
    val surfaceOverlay: Color,
    val surfaceRaised: Color,
    val surfaceSunken: Color,
    val textAccent: Color,
    val textDanger: Color,
    val textDisabled: Color,
    val textOnAction: Color,
    val textOnDanger: Color,
    val textOnSuccess: Color,
    val textPrimary: Color,
    val textSecondary: Color,
    val textSuccess: Color,
    val textTertiary: Color,
    val textWarning: Color,
    val trackInactive: Color,
)

val DsLightColors = DsColors(
    bgAccentSubtle = Color(0xFFE8F2FF),
    bgActionPrimary = Color(0xFF006AE6),
    bgDisabled = Color(0xFFE5E7EB),
    bgErrorSubtle = Color(0xFFFEEBEC),
    bgNeutralSubtle = Color(0xFFECEFF4),
    bgSuccessBold = Color(0xFF1B7F37),
    bgSuccessSubtle = Color(0xFFE4F7EA),
    bgWarningSubtle = Color(0xFFFFF3DF),
    borderAccent = Color(0xFF006AE6),
    borderDefault = Color(0xFF7F8796),
    borderSeparator = Color(0xFFD8DDE6),
    borderSubtle = Color(0xFFE4E8F0),
    borderWarning = Color(0xFFC26A00),
    catBlue = Color(0xFF006AE6),
    catPink = Color(0xFFE11D48),
    catGreen = Color(0xFF1B873A),
    catAmber = Color(0xFFC26A00),
    catIndigo = Color(0xFF6D4AFF),
    catTeal = Color(0xFF0E8399),
    glassCardSurface = Color(0xFFFFFFFF),
    glassChromeSurface = Color(0xFFFAFAFA),
    iconAccent = Color(0xFF006AE6),
    iconDanger = Color(0xFFC81E1E),
    iconDefault = Color(0xFF1C1F26),
    iconOnAction = Color(0xFFFFFFFF),
    iconOnCategory = Color(0xFFFFFFFF),
    iconSubtle = Color(0xFF525866),
    iconSuccess = Color(0xFF136B2D),
    scrimBadgeRing = Color(0xFFFFFFFF),
    surfaceBase = Color(0xFFF2F4F8),
    surfaceContainer = Color(0xFFECEFF5),
    surfaceOverlay = Color(0xFFFFFFFF),
    surfaceRaised = Color(0xFFFFFFFF),
    surfaceSunken = Color(0xFFE9EDF4),
    textAccent = Color(0xFF005CC8),
    textDanger = Color(0xFFC81E1E),
    textDisabled = Color(0xFF59606D),
    textOnAction = Color(0xFFFFFFFF),
    textOnDanger = Color(0xFFFFFFFF),
    textOnSuccess = Color(0xFFFFFFFF),
    textPrimary = Color(0xFF0B0F17),
    textSecondary = Color(0xFF3C414B),
    textSuccess = Color(0xFF136B2D),
    textTertiary = Color(0xFF575E6B),
    textWarning = Color(0xFF9A4A00),
    trackInactive = Color(0xFF6B7280),
)

val DsDarkColors = DsColors(
    bgAccentSubtle = Color(0xFF122B4D),
    bgActionPrimary = Color(0xFF006FE6),
    bgDisabled = Color(0xFF262A36),
    bgErrorSubtle = Color(0xFF361619),
    bgNeutralSubtle = Color(0xFF1E2330),
    bgSuccessBold = Color(0xFF22A84B),
    bgSuccessSubtle = Color(0xFF102B1A),
    bgWarningSubtle = Color(0xFF2E200B),
    borderAccent = Color(0xFF4DA3FF),
    borderDefault = Color(0xFF687084),
    borderSeparator = Color(0xFF262B38),
    borderSubtle = Color(0xFF222734),
    borderWarning = Color(0xFFFFB340),
    catBlue = Color(0xFF006FE6),
    catPink = Color(0xFFE62E5C),
    catGreen = Color(0xFF229A45),
    catAmber = Color(0xFFC86D00),
    catIndigo = Color(0xFF8257FF),
    catTeal = Color(0xFF0E8BA3),
    glassCardSurface = Color(0xFF141824),
    glassChromeSurface = Color(0xFF101420),
    iconAccent = Color(0xFF58A8FF),
    iconDanger = Color(0xFFFF6467),
    iconDefault = Color(0xFFF2F4F8),
    iconOnAction = Color(0xFFFFFFFF),
    iconOnCategory = Color(0xFFFFFFFF),
    iconSubtle = Color(0xFFA0A6B4),
    iconSuccess = Color(0xFF4ADE80),
    scrimBadgeRing = Color(0xFF12151E),
    surfaceBase = Color(0xFF0B0E16),
    surfaceContainer = Color(0xFF1C202B),
    surfaceOverlay = Color(0xFF181C26),
    surfaceRaised = Color(0xFF1B1F2A),
    surfaceSunken = Color(0xFF141822),
    textAccent = Color(0xFF58A8FF),
    textDanger = Color(0xFFFF6467),
    textDisabled = Color(0xFF939AA8),
    textOnAction = Color(0xFFFFFFFF),
    textOnDanger = Color(0xFF090B10),
    textOnSuccess = Color(0xFF05070D),
    textPrimary = Color(0xFFF7F8FA),
    textSecondary = Color(0xFFB4BAC6),
    textSuccess = Color(0xFF4ADE80),
    textTertiary = Color(0xFF939AA8),
    textWarning = Color(0xFFFFB340),
    trackInactive = Color(0xFF687084),
)

val LocalDsColors = compositionLocalOf { DsLightColors }
val LocalAnimatorsEnabled = staticCompositionLocalOf { true }

private val DsTextFamily: FontFamily = FontFamily.Default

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
    val labelSm = TextStyle(fontFamily = DsTextFamily, fontSize = 12.sp, lineHeight = 16.sp, fontWeight = FontWeight.Medium, letterSpacing = 0.01.em)
}

fun TextStyle.tnum(): TextStyle = copy(fontFeatureSettings = "tnum")

object DsSpacing {
    val space1 = 4.dp
    val space2 = 8.dp
    val space3 = 12.dp
    val space4 = 16.dp
    val space6 = 24.dp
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
    val tile: Shape = RoundedRectangle(14.dp)
    val card: Shape = RoundedRectangle(22.dp)
    val feature: Shape = RoundedRectangle(26.dp)
    val pill: Shape = Capsule()
}

object DsMotion {
    val EaseOut = CubicBezierEasing(0.23f, 1f, 0.32f, 1f)
    val EaseExit = CubicBezierEasing(0.23f, 1f, 0.32f, 1f)
    const val scalePress = 0.97f
    const val DurationExitMs = 120
    const val DurationFastMs = 135
    const val DurationDefaultMs = 185
    const val DurationProgressMs = 220

    fun <T> springEffectsDefault() = spring<T>(dampingRatio = 1f, stiffness = 1600f)
    fun <T> springLayout() = spring<T>(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessMediumLow)
}
