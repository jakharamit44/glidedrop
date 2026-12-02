package io.github.jakharamit44.glidedrop.theme

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import ds.tokens.DsColors
import ds.tokens.DsDarkColors
import ds.tokens.DsLightColors
import ds.tokens.DsMotion
import ds.tokens.LocalDsColors
import ds.tokens.LocalIsDarkTheme
import ds.tokens.lerpDsColors
import io.github.jakharamit44.glidedrop.rememberPlatformAnimatorsEnabled

enum class GlideThemeMode {
    LIGHT,
    DARK,
    SYSTEM;

    companion object {
        fun fromKey(raw: String): GlideThemeMode = when (raw.trim().lowercase()) {
            "light", "day" -> LIGHT
            "dark", "night" -> DARK
            else -> SYSTEM
        }
    }
}

private fun buildDarkColorScheme(c: DsColors) = darkColorScheme(
    primary = c.bgActionPrimary,
    onPrimary = c.textOnAction,
    primaryContainer = c.bgAccentSubtle,
    onPrimaryContainer = c.textPrimary,
    secondary = c.bgSuccessBold,
    onSecondary = c.textOnSuccess,
    secondaryContainer = c.bgSuccessSubtle,
    onSecondaryContainer = c.textPrimary,
    background = c.surfaceBase,
    onBackground = c.textPrimary,
    surface = c.surfaceRaised,
    onSurface = c.textOnSurface,
    surfaceVariant = c.surfaceSunken,
    onSurfaceVariant = c.textSecondary,
    surfaceContainerLowest = c.surfaceBase,
    surfaceContainerLow = c.surfaceSunken,
    surfaceContainer = c.surfaceContainer,
    surfaceContainerHigh = c.surfaceOverlay,
    surfaceContainerHighest = c.bgNeutralSubtle,
    outline = c.borderDefault,
    outlineVariant = c.borderSubtle,
    error = c.textDanger,
    onError = c.textOnDanger
)

private fun buildLightColorScheme(c: DsColors) = lightColorScheme(
    primary = c.bgActionPrimary,
    onPrimary = c.textOnAction,
    primaryContainer = c.bgAccentSubtle,
    onPrimaryContainer = c.textPrimary,
    secondary = c.bgSuccessBold,
    onSecondary = c.textOnSuccess,
    secondaryContainer = c.bgSuccessSubtle,
    onSecondaryContainer = c.textPrimary,
    background = c.surfaceBase,
    onBackground = c.textPrimary,
    surface = c.surfaceRaised,
    onSurface = c.textOnSurface,
    surfaceVariant = c.surfaceSunken,
    onSurfaceVariant = c.textSecondary,
    surfaceContainerLowest = c.surfaceBase,
    surfaceContainerLow = c.surfaceSunken,
    surfaceContainer = c.surfaceContainer,
    surfaceContainerHigh = c.surfaceOverlay,
    surfaceContainerHighest = c.bgNeutralSubtle,
    outline = c.borderDefault,
    outlineVariant = c.borderSubtle,
    error = c.textDanger,
    onError = c.textOnDanger
)

@Composable
expect fun PlatformSystemBarsEffect(darkTheme: Boolean)

@Composable
fun GlideDropTheme(
    themeMode: GlideThemeMode,
    content: @Composable () -> Unit
) {
    val isDark = when (themeMode) {
        GlideThemeMode.LIGHT -> false
        GlideThemeMode.DARK -> true
        GlideThemeMode.SYSTEM -> isSystemInDarkTheme()
    }
    GlideDropTheme(darkTheme = isDark, content = content)
}

@Composable
fun GlideDropTheme(
    darkTheme: Boolean = false,
    content: @Composable () -> Unit
) {
    val animatorsEnabled = rememberPlatformAnimatorsEnabled()
    val resolvedColors = if (!animatorsEnabled) {
        if (darkTheme) DsDarkColors else DsLightColors
    } else {
        val themeFraction by animateFloatAsState(
            targetValue = if (darkTheme) 1f else 0f,
            animationSpec = tween(
                durationMillis = DsMotion.DurationThemeMs,
                easing = DsMotion.EaseOut
            ),
            label = "themeBlend"
        )
        lerpDsColors(DsLightColors, DsDarkColors, themeFraction)
    }
    val colorScheme = if (darkTheme) buildDarkColorScheme(resolvedColors) else buildLightColorScheme(resolvedColors)
    PlatformSystemBarsEffect(darkTheme)
    CompositionLocalProvider(
        LocalDsColors provides resolvedColors,
        LocalIsDarkTheme provides darkTheme
    ) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = Typography,
            shapes = GlideShapes,
            content = content
        )
    }
}
