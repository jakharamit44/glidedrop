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
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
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
import com.kyant.backdrop.shadow.InnerShadow
import com.kyant.backdrop.shadow.Shadow
import com.kyant.shapes.Capsule

val LocalCardBackdrop = compositionLocalOf<Backdrop?> { null }
val LocalChromeBackdrop = compositionLocalOf<Backdrop?> { null }
val LocalIsDarkTheme = compositionLocalOf { false }
val LocalScrollBottomInset = compositionLocalOf { 16.dp }
val LocalLiquidGlassIntensity = compositionLocalOf { 0.75f }

/**
 * Root ambient wallpaper rendered once into bgBackdrop, supporting three user-selectable styles:
 * - "ribbons" (Waves): luminous sweeping ribbons + aurora bokeh for prominent edge lens() refraction
 * - "aurora" (Classic): the original soft 4-orb ambient aurora gradient
 * - "minimal" (Clean): serene vertical gradient with no ribbons or orbs
 */
@Composable
fun LiquidGlassAmbientBackdrop(
    isDark: Boolean,
    backgroundStyle: String = "ribbons",
    modifier: Modifier = Modifier
) {
    val c = LocalDsColors.current
    val normalizedStyle = when (backgroundStyle.trim().lowercase()) {
        "aurora", "classic" -> "aurora"
        "minimal", "clean" -> "minimal"
        else -> "ribbons"
    }

    val baseBrush = remember(isDark, normalizedStyle) {
        when (normalizedStyle) {
            "aurora" -> if (isDark) {
                Brush.verticalGradient(listOf(Color(0xFF04060C), Color(0xFF080C18), Color(0xFF050811)))
            } else {
                Brush.verticalGradient(listOf(Color(0xFFD6E5FA), Color(0xFFEBF2FC), Color(0xFFDCE8F9)))
            }
            "minimal" -> if (isDark) {
                Brush.verticalGradient(listOf(Color(0xFF05070D), Color(0xFF0B101D), Color(0xFF060912)))
            } else {
                Brush.verticalGradient(listOf(Color(0xFFE4EDF9), Color(0xFFF3F7FD), Color(0xFFE7EFFA)))
            }
            else -> if (isDark) {
                Brush.linearGradient(
                    colors = listOf(Color(0xFF050A1C), Color(0xFF0D173A), Color(0xFF08102A), Color(0xFF040814)),
                    start = Offset.Zero,
                    end = Offset(1200f, 2400f)
                )
            } else {
                Brush.linearGradient(
                    colors = listOf(Color(0xFFC2DEFF), Color(0xFFE7F2FF), Color(0xFFD0E7FF), Color(0xFFC0DCFF)),
                    start = Offset.Zero,
                    end = Offset(1200f, 2400f)
                )
            }
        }
    }

    Box(modifier = modifier.fillMaxSize()) {
        key(isDark, normalizedStyle) {
            Spacer(
                modifier = Modifier
                    .fillMaxSize()
                    .background(baseBrush)
                    .drawWithCache {
                        val w = size.width
                        val h = size.height
                        if (w <= 0f || h <= 0f || normalizedStyle == "minimal") {
                            onDrawBehind {}
                        } else if (normalizedStyle == "aurora") {
                            val specs = if (isDark) {
                                listOf(
                                    Triple(Offset(w * 0.16f, h * 0.14f), maxOf(w, h) * 0.60f, c.catBlue.copy(alpha = 0.28f)),
                                    Triple(Offset(w * 0.86f, h * 0.36f), maxOf(w, h) * 0.56f, c.catIndigo.copy(alpha = 0.22f)),
                                    Triple(Offset(w * 0.28f, h * 0.82f), maxOf(w, h) * 0.54f, c.catTeal.copy(alpha = 0.20f)),
                                    Triple(Offset(w * 0.84f, h * 0.90f), maxOf(w, h) * 0.50f, Color(0xFF5E5CE6).copy(alpha = 0.20f))
                                )
                            } else {
                                listOf(
                                    Triple(Offset(w * 0.14f, h * 0.14f), maxOf(w, h) * 0.62f, Color(0xFF47A3FF).copy(alpha = 0.34f)),
                                    Triple(Offset(w * 0.88f, h * 0.38f), maxOf(w, h) * 0.56f, Color(0xFFAF52DE).copy(alpha = 0.22f)),
                                    Triple(Offset(w * 0.30f, h * 0.80f), maxOf(w, h) * 0.58f, Color(0xFF32D4DE).copy(alpha = 0.28f)),
                                    Triple(Offset(w * 0.86f, h * 0.92f), maxOf(w, h) * 0.50f, Color(0xFFFF7EB3).copy(alpha = 0.18f))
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
                                orbBrushes.forEach { (center, radius, brush) ->
                                    drawCircle(brush = brush, radius = radius, center = center)
                                }
                            }
                        } else {
                            val orbSpecs = if (isDark) {
                                listOf(
                                    Triple(Offset(w * 0.14f, h * 0.13f), maxOf(w, h) * 0.42f, Color(0xFF00C2FF).copy(alpha = 0.46f)),
                                    Triple(Offset(w * 0.88f, h * 0.28f), maxOf(w, h) * 0.44f, Color(0xFF8B5CF6).copy(alpha = 0.40f)),
                                    Triple(Offset(w * 0.20f, h * 0.56f), maxOf(w, h) * 0.40f, Color(0xFF0A84FF).copy(alpha = 0.38f)),
                                    Triple(Offset(w * 0.84f, h * 0.78f), maxOf(w, h) * 0.45f, Color(0xFF14E0D8).copy(alpha = 0.38f)),
                                    Triple(Offset(w * 0.42f, h * 0.94f), maxOf(w, h) * 0.36f, Color(0xFF6366F1).copy(alpha = 0.36f))
                                )
                            } else {
                                listOf(
                                    Triple(Offset(w * 0.16f, h * 0.12f), maxOf(w, h) * 0.44f, Color(0xFF2896FF).copy(alpha = 0.40f)),
                                    Triple(Offset(w * 0.86f, h * 0.30f), maxOf(w, h) * 0.42f, Color(0xFFA855F7).copy(alpha = 0.30f)),
                                    Triple(Offset(w * 0.22f, h * 0.58f), maxOf(w, h) * 0.40f, Color(0xFF06D6E0).copy(alpha = 0.36f)),
                                    Triple(Offset(w * 0.82f, h * 0.82f), maxOf(w, h) * 0.42f, Color(0xFF38BDF8).copy(alpha = 0.38f)),
                                    Triple(Offset(w * 0.46f, h * 0.95f), maxOf(w, h) * 0.36f, Color(0xFFF472B6).copy(alpha = 0.26f))
                                )
                            }
                            val orbBrushes = orbSpecs.map { (center, radius, color) ->
                                Triple(
                                    center,
                                    radius,
                                    Brush.radialGradient(
                                        colors = listOf(color, color.copy(alpha = color.alpha * 0.35f), Color.Transparent),
                                        center = center,
                                        radius = radius
                                    )
                                )
                            }

                            val ribbonPrimary = Path().apply {
                                moveTo(-w * 0.12f, h * 0.24f)
                                cubicTo(w * 0.26f, h * 0.08f, w * 0.72f, h * 0.46f, w * 1.12f, h * 0.22f)
                            }
                            val ribbonSecondary = Path().apply {
                                moveTo(-w * 0.10f, h * 0.72f)
                                cubicTo(w * 0.32f, h * 0.48f, w * 0.68f, h * 0.92f, w * 1.12f, h * 0.64f)
                            }

                            val ribbonBrush1 = Brush.linearGradient(
                                colors = if (isDark) {
                                    listOf(
                                        Color(0xFF00E5FF).copy(alpha = 0.50f),
                                        Color(0xFF3B82F6).copy(alpha = 0.54f),
                                        Color(0xFFC084FC).copy(alpha = 0.48f)
                                    )
                                } else {
                                    listOf(
                                        Color(0xFF00A8FF).copy(alpha = 0.40f),
                                        Color(0xFF2563EB).copy(alpha = 0.38f),
                                        Color(0xFFA855F7).copy(alpha = 0.34f)
                                    )
                                },
                                start = Offset(0f, h * 0.1f),
                                end = Offset(w, h * 0.45f)
                            )
                            val ribbonBrush2 = Brush.linearGradient(
                                colors = if (isDark) {
                                    listOf(
                                        Color(0xFF2DD4BF).copy(alpha = 0.44f),
                                        Color(0xFF0EA5E9).copy(alpha = 0.48f),
                                        Color(0xFFF472B6).copy(alpha = 0.40f)
                                    )
                                } else {
                                    listOf(
                                        Color(0xFF06B6D4).copy(alpha = 0.36f),
                                        Color(0xFF3B82F6).copy(alpha = 0.34f),
                                        Color(0xFFEC4899).copy(alpha = 0.28f)
                                    )
                                },
                                start = Offset(0f, h * 0.55f),
                                end = Offset(w, h * 0.9f)
                            )
                            val haloStroke1 = Stroke(width = minOf(w, h) * 0.22f, cap = StrokeCap.Round)
                            val coreStroke1 = Stroke(width = minOf(w, h) * 0.085f, cap = StrokeCap.Round)
                            val haloStroke2 = Stroke(width = minOf(w, h) * 0.20f, cap = StrokeCap.Round)
                            val coreStroke2 = Stroke(width = minOf(w, h) * 0.075f, cap = StrokeCap.Round)

                            onDrawBehind {
                                orbBrushes.forEach { (center, radius, brush) ->
                                    drawCircle(brush = brush, radius = radius, center = center)
                                }
                                drawPath(ribbonPrimary, brush = ribbonBrush1, alpha = 0.38f, style = haloStroke1)
                                drawPath(ribbonPrimary, brush = ribbonBrush1, alpha = 0.72f, style = coreStroke1)
                                drawPath(ribbonSecondary, brush = ribbonBrush2, alpha = 0.35f, style = haloStroke2)
                                drawPath(ribbonSecondary, brush = ribbonBrush2, alpha = 0.68f, style = coreStroke2)
                            }
                        }
                    }
            )
        }
    }
}

/**
 * Liquid Glass chrome for floating docks, rails, sidebars, status badges, and toasts,
 * backed directly by Kyant0 AndroidLiquidGlass drawBackdrop with user-scalable glass intensity.
 */
@Composable
fun Modifier.liquidGlassChrome(
    shape: Shape = Capsule(),
    tintColor: Color? = null,
    shadowElevation: Dp = 14.dp
): Modifier {
    val intensity = LocalLiquidGlassIntensity.current.coerceIn(0f, 1f)
    val backdrop = LocalChromeBackdrop.current ?: LocalCardBackdrop.current ?: emptyBackdrop()
    val isDark = LocalIsDarkTheme.current
    val c = LocalDsColors.current

    if (intensity <= 0.02f) {
        val flatFill = tintColor ?: if (isDark) Color(0xFF141824).copy(alpha = 0.90f) else Color.White.copy(alpha = 0.90f)
        val borderBrush = remember(isDark) {
            if (isDark) Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.20f), Color.White.copy(alpha = 0.06f)))
            else Brush.verticalGradient(listOf(Color.White, c.borderDefault.copy(alpha = 0.6f)))
        }
        return this
            .clip(shape)
            .background(flatFill)
            .border(0.85.dp, borderBrush, shape)
    }

    val shadowColor = if (isDark) Color.Black.copy(alpha = 0.44f) else Color(0xFF0A1D3D).copy(alpha = 0.14f)
    val defaultTint = if (isDark) {
        Color(0xFF0C1224).copy(alpha = lerp(0.76f, 0.16f, intensity))
    } else {
        Color.White.copy(alpha = lerp(0.84f, 0.22f, intensity))
    }

    return drawBackdrop(
        backdrop = backdrop,
        shape = { shape },
        effects = {
            vibrancy()
            val blurRadius = (4.5f * intensity).dp.toPx()
            if (blurRadius > 0.25f) {
                blur(blurRadius)
            }
            lens(
                refractionHeight = (4f + 16f * intensity).dp.toPx(),
                refractionAmount = (8f + 26f * intensity).dp.toPx(),
                depthEffect = true,
                chromaticAberration = intensity >= 0.25f
            )
        },
        highlight = { Highlight.Default.copy(alpha = 0.35f + 0.65f * intensity) },
        shadow = { Shadow(radius = shadowElevation, color = shadowColor) },
        onDrawSurface = {
            if (tintColor != null && tintColor.isSpecified) {
                drawRect(tintColor, blendMode = BlendMode.Hue)
                drawRect(tintColor.copy(alpha = (tintColor.alpha * lerp(1f, 0.65f, intensity)).coerceIn(0.25f, 0.92f)))
            } else {
                drawRect(defaultTint)
            }
        }
    )
}

/**
 * Optical Liquid Glass card surface via Kyant0 drawBackdrop with continuous curvature,
 * depth lens refraction, chromatic aberration, and specular rim highlight.
 */
@Composable
fun Modifier.liquidGlassCard(
    shape: Shape = DsShapes.card,
    tintColor: Color? = null,
    borderColor: Color? = null,
    borderWidth: Dp = 0.85.dp
): Modifier {
    val intensity = LocalLiquidGlassIntensity.current.coerceIn(0f, 1f)
    val isDark = LocalIsDarkTheme.current
    val backdrop = LocalCardBackdrop.current ?: emptyBackdrop()

    if (intensity <= 0.02f) {
        val flatFill = tintColor ?: if (isDark) Color(0xFF141824).copy(alpha = 0.88f) else Color.White.copy(alpha = 0.88f)
        val rimBrush = remember(isDark, borderColor) {
            if (borderColor != null) {
                Brush.verticalGradient(listOf(borderColor, borderColor.copy(alpha = 0.55f)))
            } else if (isDark) {
                Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.24f), Color.White.copy(alpha = 0.07f)))
            } else {
                Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.95f), Color(0xFFB8C9E8).copy(alpha = 0.55f)))
            }
        }
        return this
            .clip(shape)
            .background(flatFill)
            .border(width = borderWidth, brush = rimBrush, shape = shape)
    }

    val surfaceTint = if (tintColor != null) {
        tintColor.copy(alpha = (tintColor.alpha * lerp(0.95f, 0.52f, intensity)).coerceIn(0.16f, 0.90f))
    } else if (isDark) {
        Color(0xFF0C1224).copy(alpha = lerp(0.76f, 0.14f, intensity))
    } else {
        Color.White.copy(alpha = lerp(0.84f, 0.18f, intensity))
    }
    val shadowColor = if (isDark) Color.Black.copy(alpha = 0.34f) else Color(0xFF0A224A).copy(alpha = 0.09f)

    val glassMod = drawBackdrop(
        backdrop = backdrop,
        shape = { shape },
        effects = {
            vibrancy()
            lens(
                refractionHeight = (4f + 16f * intensity).dp.toPx(),
                refractionAmount = (10f + 26f * intensity).dp.toPx(),
                depthEffect = true,
                chromaticAberration = intensity >= 0.30f
            )
        },
        highlight = { Highlight.Default.copy(alpha = 0.35f + 0.65f * intensity) },
        shadow = { Shadow(radius = (6f + 6f * intensity).dp, color = shadowColor) },
        onDrawSurface = { drawRect(surfaceTint) }
    )
    if (borderColor != null) {
        val borderBrush = remember(borderColor) {
            Brush.verticalGradient(listOf(borderColor, borderColor.copy(alpha = 0.55f)))
        }
        return glassMod.border(
            width = borderWidth,
            brush = borderBrush,
            shape = shape
        )
    }
    return glassMod
}

/**
 * Refractive active item highlight (e.g. selected desktop sidebar navigation row)
 * rendered through Kyant0 drawBackdrop with specular rim and inner glass shadow.
 */
@Composable
fun Modifier.liquidGlassActiveItem(
    shape: Shape = DsShapes.control
): Modifier {
    val intensity = LocalLiquidGlassIntensity.current.coerceIn(0f, 1f)
    val backdrop = LocalChromeBackdrop.current ?: LocalCardBackdrop.current ?: emptyBackdrop()
    val isDark = LocalIsDarkTheme.current
    val c = LocalDsColors.current
    val restFill = if (isDark) Color.White.copy(alpha = 0.16f) else Color.White.copy(alpha = 0.54f)

    if (intensity <= 0.02f) {
        return this
            .clip(shape)
            .background(c.bgActionPrimary.copy(alpha = if (isDark) 0.22f else 0.14f))
    }

    return drawBackdrop(
        backdrop = backdrop,
        shape = { shape },
        effects = {
            vibrancy()
            blur((3.5f * intensity).dp.toPx())
            lens(
                refractionHeight = (4f + 10f * intensity).dp.toPx(),
                refractionAmount = (8f + 16f * intensity).dp.toPx(),
                depthEffect = true,
                chromaticAberration = intensity >= 0.30f
            )
        },
        highlight = { Highlight.Default.copy(alpha = 0.35f + 0.65f * intensity) },
        innerShadow = {
            InnerShadow(
                radius = 4f.dp,
                alpha = (if (isDark) 0.25f else 0.12f) * intensity
            )
        },
        onDrawSurface = {
            drawRect(c.bgActionPrimary.copy(alpha = if (isDark) 0.14f else 0.08f))
            drawRect(restFill)
        }
    )
}
