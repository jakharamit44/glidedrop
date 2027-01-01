package ds.tokens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.isSpecified
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import com.kyant.backdrop.Backdrop
import com.kyant.backdrop.backdrops.emptyBackdrop
import com.kyant.backdrop.drawBackdrop
import com.kyant.backdrop.effects.blur
import com.kyant.backdrop.effects.lens
import com.kyant.backdrop.effects.vibrancy
import com.kyant.backdrop.highlight.Highlight
import com.kyant.backdrop.highlight.HighlightStyle
import com.kyant.backdrop.shadow.InnerShadow
import com.kyant.backdrop.shadow.Shadow
import com.kyant.shapes.Capsule

enum class LiquidGlassStyle {
    FROSTED,
    CRYSTAL
}

fun normalizeLiquidGlassStyle(raw: String?): String =
    if (raw?.trim()?.lowercase() == "crystal") "crystal" else "frosted"

val LocalCardBackdrop = compositionLocalOf<Backdrop?> { null }
val LocalChromeBackdrop = compositionLocalOf<Backdrop?> { null }
val LocalIsDarkTheme = compositionLocalOf { false }
val LocalScrollBottomInset = compositionLocalOf { 16.dp }
val LocalScrollTopInset = compositionLocalOf { 0.dp }
val LocalLiquidGlassIntensity = compositionLocalOf { 0.75f }
val LocalLiquidGlassStyle = staticCompositionLocalOf { LiquidGlassStyle.FROSTED }

/**
 * Root ambient wallpaper rendered once into bgBackdrop, supporting three user-selectable styles:
 * - "minimal" (Clean, default): serene neutral-cool vertical gradient (or studio silk contours in Crystal)
 * - "aurora" (Classic): two subtle luminous horizon washes (with prism rim arcs in Crystal)
 * - "ribbons" (Waves): two low-chroma cool-sky/glacier light bands (with caustic filaments in Crystal)
 */
@Composable
fun LiquidGlassAmbientBackdrop(
    isDark: Boolean,
    backgroundStyle: String = "minimal",
    isCrystal: Boolean = LocalLiquidGlassStyle.current == LiquidGlassStyle.CRYSTAL,
    modifier: Modifier = Modifier
) {
    val normalizedStyle = when (backgroundStyle.trim().lowercase()) {
        "aurora", "classic" -> "aurora"
        "ribbons", "waves" -> "ribbons"
        else -> "minimal"
    }

    Box(modifier = modifier.fillMaxSize()) {
        key(isDark, normalizedStyle, isCrystal) {
            Spacer(
                modifier = Modifier
                    .fillMaxSize()
                    .drawWithCache {
                        val w = size.width
                        val h = size.height
                        if (w <= 0f || h <= 0f) {
                            return@drawWithCache onDrawBehind {}
                        }
                        val minDim = minOf(w, h)
                        val maxDim = maxOf(w, h)

                        if (isCrystal) {
                            val baseBrush = Brush.linearGradient(
                                colors = if (isDark) {
                                    listOf(Color(0xFF060911), Color(0xFF0A101C), Color(0xFF070B14))
                                } else {
                                    listOf(Color(0xFFEEF3FB), Color(0xFFF8FAFF), Color(0xFFEBF0FA))
                                },
                                start = Offset.Zero,
                                end = Offset(w, h)
                            )

                            when (normalizedStyle) {
                                "aurora" -> {
                                    val c1 = Offset(w * 0.14f, h * 0.16f)
                                    val r1 = maxDim * 0.60f
                                    val c2 = Offset(w * 0.86f, h * 0.82f)
                                    val r2 = maxDim * 0.56f
                                    val wash1 = Brush.radialGradient(
                                        colors = listOf(
                                            if (isDark) Color(0xFF122D58).copy(alpha = 0.30f) else Color(0xFFC8DFFC).copy(alpha = 0.22f),
                                            Color.Transparent
                                        ),
                                        center = c1,
                                        radius = r1
                                    )
                                    val wash2 = Brush.radialGradient(
                                        colors = listOf(
                                            if (isDark) Color(0xFF0E394C).copy(alpha = 0.26f) else Color(0xFFD6EEFA).copy(alpha = 0.20f),
                                            Color.Transparent
                                        ),
                                        center = c2,
                                        radius = r2
                                    )
                                    val arc1 = Path().apply {
                                        moveTo(-w * 0.08f, h * 0.44f)
                                        cubicTo(w * 0.26f, h * 0.36f, w * 0.42f, h * 0.12f, w * 0.54f, -h * 0.05f)
                                    }
                                    val arc2 = Path().apply {
                                        moveTo(w * 0.44f, h * 1.05f)
                                        cubicTo(w * 0.58f, h * 0.78f, w * 0.78f, h * 0.58f, w * 1.08f, h * 0.50f)
                                    }
                                    val rimStroke = Stroke(width = (if (isDark) 3.dp else 4.dp).toPx(), cap = StrokeCap.Round)
                                    val innerStroke = Stroke(width = (if (isDark) 2.dp else 2.5.dp).toPx(), cap = StrokeCap.Round)
                                    val rimColor1 = if (isDark) Color(0xFF3C72B2).copy(alpha = 0.18f) else Color(0xFFBCD6F6).copy(alpha = 0.16f)
                                    val rimColor2 = if (isDark) Color(0xFF4688A3).copy(alpha = 0.16f) else Color.White.copy(alpha = 0.84f)
                                    val crestColor = if (isDark) Color(0xFF3C72B2).copy(alpha = 0.14f) else Color.White.copy(alpha = 0.84f)
                                    onDrawBehind {
                                        drawRect(baseBrush)
                                        drawCircle(brush = wash1, radius = r1, center = c1)
                                        drawCircle(brush = wash2, radius = r2, center = c2)
                                        drawPath(arc1, color = rimColor1, style = rimStroke)
                                        drawPath(arc1, color = crestColor, style = innerStroke)
                                        drawPath(arc2, color = rimColor1, style = rimStroke)
                                        drawPath(arc2, color = rimColor2, style = innerStroke)
                                    }
                                }

                                "ribbons" -> {
                                    val curve1 = Path().apply {
                                        moveTo(-w * 0.12f, h * 0.24f)
                                        cubicTo(w * 0.26f, h * 0.08f, w * 0.72f, h * 0.44f, w * 1.12f, h * 0.20f)
                                    }
                                    val curve2 = Path().apply {
                                        moveTo(-w * 0.10f, h * 0.72f)
                                        cubicTo(w * 0.32f, h * 0.50f, w * 0.68f, h * 0.90f, w * 1.12f, h * 0.66f)
                                    }
                                    val troughOffsetPx = 3.dp.toPx()
                                    val trough1 = Path().apply {
                                        moveTo(-w * 0.12f, h * 0.24f + troughOffsetPx)
                                        cubicTo(
                                            w * 0.26f, h * 0.08f + troughOffsetPx,
                                            w * 0.72f, h * 0.44f + troughOffsetPx,
                                            w * 1.12f, h * 0.20f + troughOffsetPx
                                        )
                                    }
                                    val trough2 = Path().apply {
                                        moveTo(-w * 0.10f, h * 0.72f + troughOffsetPx)
                                        cubicTo(
                                            w * 0.32f, h * 0.50f + troughOffsetPx,
                                            w * 0.68f, h * 0.90f + troughOffsetPx,
                                            w * 1.12f, h * 0.66f + troughOffsetPx
                                        )
                                    }
                                    val bandBrush1 = Brush.linearGradient(
                                        colors = if (isDark) listOf(Color(0xFF122E5A), Color(0xFF0F394D)) else listOf(Color(0xFFC6DFFA), Color(0xFFD2ECFA)),
                                        start = Offset(0f, h * 0.08f),
                                        end = Offset(w, h * 0.44f)
                                    )
                                    val bandBrush2 = Brush.linearGradient(
                                        colors = if (isDark) listOf(Color(0xFF0F394D), Color(0xFF122E5A)) else listOf(Color(0xFFD2ECFA), Color(0xFFC6DFFA)),
                                        start = Offset(0f, h * 0.50f),
                                        end = Offset(w, h * 0.90f)
                                    )
                                    val haloStroke = Stroke(width = minDim * 0.22f, cap = StrokeCap.Round)
                                    val coreStroke = Stroke(width = minDim * 0.09f, cap = StrokeCap.Round)
                                    val haloAlpha = if (isDark) 0.24f else 0.16f
                                    val coreAlpha = if (isDark) 0.30f else 0.20f
                                    val causticColor = if (isDark) Color(0xFF3E76B8).copy(alpha = 0.18f) else Color.White.copy(alpha = 0.88f)
                                    val causticStroke = Stroke(width = (if (isDark) 2.5.dp else 3.dp).toPx(), cap = StrokeCap.Round)
                                    val troughColor = if (isDark) Color(0xFF03050A).copy(alpha = 0.45f) else Color(0xFFBBD1EB).copy(alpha = 0.12f)
                                    val troughStroke = Stroke(width = (if (isDark) 4.dp else 3.dp).toPx(), cap = StrokeCap.Round)
                                    onDrawBehind {
                                        drawRect(baseBrush)
                                        drawPath(curve1, brush = bandBrush1, alpha = haloAlpha, style = haloStroke)
                                        drawPath(curve1, brush = bandBrush1, alpha = coreAlpha, style = coreStroke)
                                        drawPath(curve2, brush = bandBrush2, alpha = haloAlpha, style = haloStroke)
                                        drawPath(curve2, brush = bandBrush2, alpha = coreAlpha, style = coreStroke)
                                        drawPath(trough1, color = troughColor, style = troughStroke)
                                        drawPath(trough2, color = troughColor, style = troughStroke)
                                        drawPath(curve1, color = causticColor, style = causticStroke)
                                        drawPath(curve2, color = causticColor, style = causticStroke)
                                    }
                                }

                                else -> {
                                    // Studio silk contours (Day Porcelain-Ice / Night Moonlit Titanium)
                                    val upperBand = Path().apply {
                                        moveTo(-w * 0.10f, h * 0.14f)
                                        cubicTo(w * 0.28f, h * 0.08f, w * 0.68f, h * 0.34f, w * 1.12f, h * 0.22f)
                                    }
                                    val lowerBand = Path().apply {
                                        moveTo(-w * 0.10f, h * 0.88f)
                                        cubicTo(w * 0.30f, h * 0.68f, w * 0.70f, h * 0.84f, w * 1.12f, h * 0.70f)
                                    }
                                    val troughOffsetPx = 3.dp.toPx()
                                    val upperTrough = Path().apply {
                                        moveTo(-w * 0.10f, h * 0.14f + troughOffsetPx)
                                        cubicTo(
                                            w * 0.28f, h * 0.08f + troughOffsetPx,
                                            w * 0.68f, h * 0.34f + troughOffsetPx,
                                            w * 1.12f, h * 0.22f + troughOffsetPx
                                        )
                                    }
                                    val hair1 = Path().apply {
                                        moveTo(-w * 0.06f, h * 0.36f)
                                        quadraticTo(w * 0.42f, h * 0.12f, w * 1.06f, -h * 0.04f)
                                    }
                                    val hair2 = Path().apply {
                                        moveTo(-w * 0.06f, h * 0.64f)
                                        quadraticTo(w * 0.48f, h * 0.40f, w * 1.06f, h * 0.26f)
                                    }
                                    val hair3 = Path().apply {
                                        moveTo(-w * 0.04f, h * 0.96f)
                                        quadraticTo(w * 0.56f, h * 0.72f, w * 1.08f, h * 0.56f)
                                    }
                                    val bandBrush = Brush.linearGradient(
                                        colors = if (isDark) listOf(Color(0xFF10284C), Color(0xFF0D3145)) else listOf(Color(0xFFD2E3FA), Color(0xFFDFEFFC)),
                                        start = Offset(0f, h * 0.10f),
                                        end = Offset(w, h * 0.88f)
                                    )
                                    val haloStroke = Stroke(width = minDim * 0.18f, cap = StrokeCap.Round)
                                    val coreStroke = Stroke(width = minDim * 0.07f, cap = StrokeCap.Round)
                                    val haloAlpha = if (isDark) 0.26f else 0.16f
                                    val coreAlpha = if (isDark) 0.32f else 0.20f
                                    val causticColor = if (isDark) Color(0xFF3A6EAD).copy(alpha = 0.20f) else Color.White.copy(alpha = 0.88f)
                                    val causticStroke = Stroke(width = (if (isDark) 2.5.dp else 3.dp).toPx(), cap = StrokeCap.Round)
                                    val troughColor = Color(0xFFC6D8EE).copy(alpha = 0.12f)
                                    val troughStroke = Stroke(width = 4.dp.toPx(), cap = StrokeCap.Round)
                                    val hairColor = if (isDark) Color(0xFF2D578C).copy(alpha = 0.16f) else Color(0xFFB8CDE6).copy(alpha = 0.11f)
                                    val hairStroke = Stroke(width = 1.5.dp.toPx(), cap = StrokeCap.Round)
                                    onDrawBehind {
                                        drawRect(baseBrush)
                                        drawPath(upperBand, brush = bandBrush, alpha = haloAlpha, style = haloStroke)
                                        drawPath(upperBand, brush = bandBrush, alpha = coreAlpha, style = coreStroke)
                                        drawPath(lowerBand, brush = bandBrush, alpha = haloAlpha, style = haloStroke)
                                        drawPath(lowerBand, brush = bandBrush, alpha = coreAlpha, style = coreStroke)
                                        if (!isDark) {
                                            drawPath(upperTrough, color = troughColor, style = troughStroke)
                                        }
                                        drawPath(upperBand, color = causticColor, style = causticStroke)
                                        drawPath(hair1, color = hairColor, style = hairStroke)
                                        drawPath(hair2, color = hairColor, style = hairStroke)
                                        drawPath(hair3, color = hairColor, style = hairStroke)
                                    }
                                }
                            }
                        } else {
                            // Frosted mode — preserved neutral-cool appearance, viewport-relative ribbons
                            val baseBrush = if (normalizedStyle == "ribbons") {
                                Brush.linearGradient(
                                    colors = if (isDark) {
                                        listOf(Color(0xFF080B12), Color(0xFF0E1422), Color(0xFF0A101B), Color(0xFF080B12))
                                    } else {
                                        listOf(Color(0xFFEEF2F8), Color(0xFFF7F9FC), Color(0xFFEDF2F8), Color(0xFFEAEFF6))
                                    },
                                    start = Offset.Zero,
                                    end = Offset(w, h)
                                )
                            } else {
                                Brush.verticalGradient(
                                    if (isDark) {
                                        listOf(Color(0xFF080B12), Color(0xFF0E131E), Color(0xFF090C14))
                                    } else {
                                        listOf(Color(0xFFEEF2F8), Color(0xFFF7F9FC), Color(0xFFECEFF6))
                                    }
                                )
                            }

                            when (normalizedStyle) {
                                "aurora" -> {
                                    val specs = if (isDark) {
                                        listOf(
                                            Triple(Offset(w * 0.14f, h * 0.16f), maxDim * 0.62f, Color(0xFF173B72).copy(alpha = 0.24f)),
                                            Triple(Offset(w * 0.86f, h * 0.82f), maxDim * 0.58f, Color(0xFF134A5E).copy(alpha = 0.18f))
                                        )
                                    } else {
                                        listOf(
                                            Triple(Offset(w * 0.14f, h * 0.16f), maxDim * 0.62f, Color(0xFF8EC5FC).copy(alpha = 0.16f)),
                                            Triple(Offset(w * 0.86f, h * 0.82f), maxDim * 0.58f, Color(0xFFB8E1F8).copy(alpha = 0.14f))
                                        )
                                    }
                                    val orbBrushes = specs.map { (center, radius, color) ->
                                        Triple(
                                            center,
                                            radius,
                                            Brush.radialGradient(
                                                colors = listOf(color, Color.Transparent),
                                                center = center,
                                                radius = radius
                                            )
                                        )
                                    }
                                    onDrawBehind {
                                        drawRect(baseBrush)
                                        orbBrushes.forEach { (center, radius, brush) ->
                                            drawCircle(brush = brush, radius = radius, center = center)
                                        }
                                    }
                                }

                                "ribbons" -> {
                                    val ribbonPrimary = Path().apply {
                                        moveTo(-w * 0.12f, h * 0.24f)
                                        cubicTo(w * 0.26f, h * 0.08f, w * 0.72f, h * 0.44f, w * 1.12f, h * 0.20f)
                                    }
                                    val ribbonSecondary = Path().apply {
                                        moveTo(-w * 0.10f, h * 0.72f)
                                        cubicTo(w * 0.32f, h * 0.50f, w * 0.68f, h * 0.90f, w * 1.12f, h * 0.66f)
                                    }

                                    val ribbonBrush1 = Brush.linearGradient(
                                        colors = if (isDark) {
                                            listOf(
                                                Color(0xFF1B4B8A).copy(alpha = 0.26f),
                                                Color(0xFF165B72).copy(alpha = 0.22f)
                                            )
                                        } else {
                                            listOf(
                                                Color(0xFF7FB7F7).copy(alpha = 0.14f),
                                                Color(0xFF98D4EC).copy(alpha = 0.13f)
                                            )
                                        },
                                        start = Offset(0f, h * 0.1f),
                                        end = Offset(w, h * 0.45f)
                                    )
                                    val ribbonBrush2 = Brush.linearGradient(
                                        colors = if (isDark) {
                                            listOf(
                                                Color(0xFF165B72).copy(alpha = 0.24f),
                                                Color(0xFF1B4B8A).copy(alpha = 0.20f)
                                            )
                                        } else {
                                            listOf(
                                                Color(0xFF98D4EC).copy(alpha = 0.16f),
                                                Color(0xFF7FB7F7).copy(alpha = 0.14f)
                                            )
                                        },
                                        start = Offset(0f, h * 0.55f),
                                        end = Offset(w, h * 0.9f)
                                    )
                                    val haloStroke1 = Stroke(width = minDim * 0.26f, cap = StrokeCap.Round)
                                    val coreStroke1 = Stroke(width = minDim * 0.10f, cap = StrokeCap.Round)
                                    val haloStroke2 = Stroke(width = minDim * 0.24f, cap = StrokeCap.Round)
                                    val coreStroke2 = Stroke(width = minDim * 0.09f, cap = StrokeCap.Round)

                                    onDrawBehind {
                                        drawRect(baseBrush)
                                        drawPath(ribbonPrimary, brush = ribbonBrush1, alpha = 0.42f, style = haloStroke1)
                                        drawPath(ribbonPrimary, brush = ribbonBrush1, alpha = 0.80f, style = coreStroke1)
                                        drawPath(ribbonSecondary, brush = ribbonBrush2, alpha = 0.40f, style = haloStroke2)
                                        drawPath(ribbonSecondary, brush = ribbonBrush2, alpha = 0.76f, style = coreStroke2)
                                    }
                                }

                                else -> {
                                    onDrawBehind {
                                        drawRect(baseBrush)
                                    }
                                }
                            }
                        }
                    }
            )
        }
    }
}

/**
 * Tier 2 Liquid Glass chrome for floating docks, rails, sidebars, status badges, and toasts,
 * backed directly by Kyant0 AndroidLiquidGlass drawBackdrop with user-scalable glass intensity.
 */
@Composable
fun Modifier.liquidGlassChrome(
    shape: Shape = Capsule(),
    tintColor: Color? = null,
    shadowElevation: Dp = 14.dp
): Modifier {
    val intensity = LocalLiquidGlassIntensity.current.coerceIn(0f, 1f)
    val isCrystal = LocalLiquidGlassStyle.current == LiquidGlassStyle.CRYSTAL
    val backdrop = LocalChromeBackdrop.current ?: LocalCardBackdrop.current ?: emptyBackdrop()
    val isDark = LocalIsDarkTheme.current
    val c = LocalDsColors.current

    if (intensity <= 0.02f) {
        val flatFill = tintColor ?: c.glassChromeSurface.copy(alpha = 0.94f)
        val borderBrush = remember(isDark, c.borderSubtle) {
            if (isDark) Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.20f), Color.White.copy(alpha = 0.06f)))
            else Brush.verticalGradient(listOf(Color.White, c.borderSubtle))
        }
        return this
            .clip(shape)
            .background(flatFill)
            .border(DsSpacing.borderHairline, borderBrush, shape)
    }

    val shadowColor = if (isDark) Color.Black.copy(alpha = 0.36f) else Color(0xFF0B1730).copy(alpha = 0.12f)
    val defaultTint = if (isCrystal) {
        if (isDark) {
            c.glassChromeSurface.copy(alpha = lerp(0.32f, 0.16f, intensity))
        } else {
            Color.White.copy(alpha = lerp(0.28f, 0.14f, intensity))
        }
    } else if (isDark) {
        c.glassChromeSurface.copy(alpha = lerp(0.90f, 0.48f, intensity))
    } else {
        c.glassChromeSurface.copy(alpha = lerp(0.90f, 0.50f, intensity))
    }

    val surfaceBrushCache = remember(isDark, intensity) { CrystalSurfaceBrushCache() }
    return drawBackdrop(
        backdrop = backdrop,
        shape = { shape },
        effects = {
            vibrancy()
            if (isCrystal) {
                val blurRadius = (1.0f * intensity).dp.toPx()
                if (blurRadius > 0.25f) {
                    blur(blurRadius)
                }
                lens(
                    refractionHeight = (10f + 10f * intensity).dp.toPx(),
                    refractionAmount = (18f + 14f * intensity).dp.toPx(),
                    depthEffect = true,
                    chromaticAberration = intensity >= 0.20f
                )
            } else {
                val blurRadius = (14f * intensity).dp.coerceAtMost(18.dp).toPx()
                if (blurRadius > 0.25f) {
                    blur(blurRadius)
                }
                lens(
                    refractionHeight = (4f + 14f * intensity).dp.toPx(),
                    refractionAmount = (8f + 20f * intensity).dp.toPx(),
                    depthEffect = true,
                    chromaticAberration = intensity >= 0.40f
                )
            }
        },
        highlight = {
            if (isCrystal) {
                Highlight.Ambient.copy(
                    width = Highlight.Ambient.width / 1.5f,
                    blurRadius = Highlight.Ambient.blurRadius / 1.5f,
                    alpha = 0.62f + 0.38f * intensity
                )
            } else {
                Highlight.Default.copy(alpha = 0.40f + 0.60f * intensity)
            }
        },
        shadow = { Shadow(radius = shadowElevation, color = shadowColor) },
        innerShadow = if (isCrystal) {
            {
                InnerShadow(
                    radius = 4.dp,
                    color = if (isDark) Color.Black else Color(0xFF7B9BC4),
                    alpha = if (isDark) 0.42f * intensity else 0.18f * intensity
                )
            }
        } else {
            null
        },
        onDrawSurface = {
            if (tintColor != null && tintColor.isSpecified) {
                drawRect(tintColor.copy(alpha = (tintColor.alpha * lerp(1f, 0.88f, intensity)).coerceIn(0.48f, 0.96f)))
            } else {
                drawRect(defaultTint)
            }
            if (isCrystal) {
                val h = size.height
                val (topBrush, bottomBrush) = surfaceBrushCache.chromeBrushes(h, isDark, intensity)
                drawRect(topBrush)
                drawRect(bottomBrush)
            }
        }
    )
}

/**
 * Tier 1 optical Liquid Glass card surface via Kyant0 drawBackdrop with calm frosting
 * (or clear rim refraction and subtle chromatic aberration in Crystal mode at intensity >= 0.35f).
 */
@Composable
fun Modifier.liquidGlassCard(
    shape: Shape = DsShapes.card,
    tintColor: Color? = null,
    borderColor: Color? = null,
    borderWidth: Dp = DsSpacing.borderHairline,
    preserveAlpha: Boolean = false
): Modifier {
    val intensity = LocalLiquidGlassIntensity.current.coerceIn(0f, 1f)
    val isCrystal = LocalLiquidGlassStyle.current == LiquidGlassStyle.CRYSTAL
    val isDark = LocalIsDarkTheme.current
    val c = LocalDsColors.current
    val backdrop = LocalCardBackdrop.current ?: emptyBackdrop()

    if (intensity <= 0.02f) {
        val flatFill = tintColor ?: c.surfaceRaised.copy(alpha = 0.94f)
        val rimBrush = remember(isDark, borderColor, c.borderSubtle) {
            if (borderColor != null) {
                Brush.verticalGradient(listOf(borderColor, borderColor.copy(alpha = 0.65f)))
            } else if (isDark) {
                Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.18f), Color.White.copy(alpha = 0.06f)))
            } else {
                Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.96f), c.borderSubtle))
            }
        }
        return this
            .clip(shape)
            .background(flatFill)
            .border(width = borderWidth, brush = rimBrush, shape = shape)
    }

    val surfaceTint = if (tintColor != null) {
        if (preserveAlpha) {
            tintColor
        } else {
            tintColor.copy(alpha = (tintColor.alpha * lerp(0.96f, 0.72f, intensity)).coerceIn(0.48f, 0.96f))
        }
    } else if (isCrystal) {
        if (isDark) {
            c.glassCardSurface.copy(alpha = lerp(0.56f, 0.30f, intensity))
        } else {
            Color.White.copy(alpha = lerp(0.56f, 0.34f, intensity))
        }
    } else if (isDark) {
        c.glassCardSurface.copy(alpha = lerp(0.90f, 0.52f, intensity))
    } else {
        Color.White.copy(alpha = lerp(0.92f, 0.58f, intensity))
    }
    val shadowColor = if (isDark) Color.Black.copy(alpha = 0.26f) else Color(0xFF0B1730).copy(alpha = 0.07f)

    val surfaceBrushCache = remember(isDark, intensity) { CrystalSurfaceBrushCache() }
    val glassMod = drawBackdrop(
        backdrop = backdrop,
        shape = { shape },
        effects = {
            vibrancy()
            if (isCrystal) {
                val blurRadius = lerp(1.5f, 3.0f, intensity).dp.toPx()
                if (blurRadius > 0.25f) {
                    blur(blurRadius)
                }
                lens(
                    refractionHeight = (5f + 5f * intensity).dp.toPx(),
                    refractionAmount = (9f + 9f * intensity).dp.toPx(),
                    depthEffect = true,
                    chromaticAberration = intensity >= 0.35f
                )
            } else {
                val blurRadius = (12f * intensity).dp.coerceAtMost(16.dp).toPx()
                if (blurRadius > 0.25f) {
                    blur(blurRadius)
                }
                lens(
                    refractionHeight = (2f + 6f * intensity).dp.toPx(),
                    refractionAmount = (4f + 10f * intensity).dp.toPx(),
                    depthEffect = false,
                    chromaticAberration = false
                )
            }
        },
        highlight = {
            if (isCrystal) {
                Highlight.Default.copy(
                    width = 0.9.dp,
                    blurRadius = 1.2.dp,
                    alpha = if (isDark) 0.38f + 0.42f * intensity else 0.65f + 0.30f * intensity,
                    style = HighlightStyle.Default(angle = 45f)
                )
            } else {
                Highlight.Default.copy(alpha = 0.28f + 0.42f * intensity)
            }
        },
        shadow = { Shadow(radius = (4f + 4f * intensity).dp, color = shadowColor) },
        innerShadow = if (isCrystal) {
            {
                InnerShadow(
                    radius = 3.dp,
                    color = if (isDark) Color.Black else Color(0xFF8AA8CE),
                    alpha = if (isDark) 0.30f * intensity else 0.14f * intensity
                )
            }
        } else {
            null
        },
        onDrawSurface = {
            drawRect(surfaceTint)
            if (isCrystal) {
                drawRect(surfaceBrushCache.cardTopBrush(size.height, isDark, intensity))
            }
        }
    )
    if (borderColor != null) {
        val borderBrush = remember(borderColor) {
            Brush.verticalGradient(listOf(borderColor, borderColor.copy(alpha = 0.65f)))
        }
        return glassMod.border(
            width = borderWidth,
            brush = borderBrush,
            shape = shape
        )
    }
    return glassMod
}

private class CrystalSurfaceBrushCache {
    private var lastChromeHeight = -1f
    private var chromeTop: Brush? = null
    private var chromeBottom: Brush? = null
    private var lastCardHeight = -1f
    private var cardTop: Brush? = null

    fun chromeBrushes(height: Float, isDark: Boolean, intensity: Float): Pair<Brush, Brush> {
        val cachedTop = chromeTop
        val cachedBottom = chromeBottom
        if (cachedTop != null && cachedBottom != null && lastChromeHeight == height) {
            return cachedTop to cachedBottom
        }
        val top = Brush.verticalGradient(
            colors = listOf(
                Color.White.copy(alpha = (if (isDark) 0.08f else 0.18f) * intensity),
                Color.Transparent
            ),
            startY = 0f,
            endY = height * 0.24f
        )
        val bottom = Brush.verticalGradient(
            colors = listOf(
                Color.Transparent,
                (if (isDark) Color(0xFF58A8FF) else Color(0xFFB8DCFF))
                    .copy(alpha = (if (isDark) 0.05f else 0.06f) * intensity)
            ),
            startY = height * 0.72f,
            endY = height
        )
        lastChromeHeight = height
        chromeTop = top
        chromeBottom = bottom
        return top to bottom
    }

    fun cardTopBrush(height: Float, isDark: Boolean, intensity: Float): Brush {
        val cached = cardTop
        if (cached != null && lastCardHeight == height) return cached
        val top = Brush.verticalGradient(
            colors = listOf(
                Color.White.copy(alpha = (if (isDark) 0.06f else 0.14f) * intensity),
                Color.Transparent
            ),
            startY = 0f,
            endY = height * 0.18f
        )
        lastCardHeight = height
        cardTop = top
        return top
    }
}
