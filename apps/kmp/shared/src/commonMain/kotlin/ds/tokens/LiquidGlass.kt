package ds.tokens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.kyant.backdrop.Backdrop
import com.kyant.backdrop.drawBackdrop
import com.kyant.backdrop.effects.blur
import com.kyant.backdrop.effects.lens
import com.kyant.backdrop.effects.vibrancy
import com.kyant.backdrop.highlight.Highlight
import com.kyant.backdrop.shadow.Shadow

val LocalCardBackdrop = compositionLocalOf<Backdrop?> { null }
val LocalChromeBackdrop = compositionLocalOf<Backdrop?> { null }
val LocalIsDarkTheme = compositionLocalOf { false }
val LocalScrollBottomInset = compositionLocalOf { 16.dp }

/**
 * Unified iOS 26/27 atmospheric mesh-aurora canvas rendered as the root layerBackdrop
 * so translucent Liquid Glass cards, pills, and floating chrome refract rich ambient color.
 */
@Composable
fun LiquidGlassAmbientBackdrop(
    isDark: Boolean,
    modifier: Modifier = Modifier
) {
    val c = LocalDsColors.current
    val baseBrush = remember(isDark) {
        if (isDark) {
            Brush.verticalGradient(
                listOf(
                    Color(0xFF04060C),
                    Color(0xFF080C18),
                    Color(0xFF050811)
                )
            )
        } else {
            Brush.verticalGradient(
                listOf(
                    Color(0xFFD6E5FA),
                    Color(0xFFEBF2FC),
                    Color(0xFFDCE8F9)
                )
            )
        }
    }

    Spacer(
        modifier = modifier
            .fillMaxSize()
            .background(baseBrush)
            .drawWithCache {
                val w = size.width
                val h = size.height
                val orbBrushes = if (w > 0f && h > 0f) {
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
                    specs.map { (center, radius, color) ->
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
                } else {
                    emptyList()
                }
                onDrawBehind {
                    orbBrushes.forEach { (center, radius, brush) ->
                        drawCircle(brush = brush, radius = radius, center = center)
                    }
                }
            }
    )
}

/**
 * Real Kyant0 Backdrop Liquid Glass chrome for floating docks, top buttons, search pills,
 * filter chips, and sidebars with depth lens refraction and specular rim lighting.
 */
fun Modifier.liquidGlassChrome(
    shape: RoundedCornerShape = CircleShape,
    tintColor: Color? = null,
    shadowElevation: Dp = 14.dp
): Modifier = composed {
    val backdrop = LocalChromeBackdrop.current ?: LocalCardBackdrop.current
    val isDark = LocalIsDarkTheme.current
    val c = LocalDsColors.current

    if (backdrop != null) {
        val shadowColor = if (isDark) Color.Black.copy(alpha = 0.48f) else Color(0xFF0A1D3D).copy(alpha = 0.14f)
        val surfaceTint = if (tintColor != null) {
            tintColor.copy(alpha = 0.90f)
        } else if (isDark) {
            Color(0xFF10121A).copy(alpha = 0.34f)
        } else {
            Color.White.copy(alpha = 0.30f)
        }
        this.drawBackdrop(
            backdrop = backdrop,
            shape = { shape },
            effects = {
                vibrancy()
                blur(8f.dp.toPx())
                lens(14f.dp.toPx(), 28f.dp.toPx(), depthEffect = true, chromaticAberration = true)
            },
            highlight = { Highlight.Default },
            shadow = { Shadow(radius = shadowElevation, color = shadowColor) },
            onDrawSurface = { drawRect(surfaceTint) }
        )
    } else {
        val fallbackFill = tintColor ?: if (isDark) {
            Color(0xFF181B24).copy(alpha = 0.72f)
        } else {
            Color.White.copy(alpha = 0.74f)
        }
        val rimBrush = if (isDark) {
            Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.30f), Color.White.copy(alpha = 0.08f)))
        } else {
            Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.94f), c.borderDefault.copy(alpha = 0.55f)))
        }
        val ambientShadow = if (isDark) Color.Black.copy(alpha = 0.45f) else Color(0xFF0A1D3D).copy(alpha = 0.12f)
        this
            .shadow(elevation = shadowElevation, shape = shape, ambientColor = ambientShadow, spotColor = ambientShadow)
            .clip(shape)
            .background(fallbackFill)
            .border(width = 0.9.dp, brush = rimBrush, shape = shape)
    }
}

/**
 * Translucent Liquid Glass card container over the aurora backdrop via Kyant0 drawBackdrop,
 * eliminating flat opaque white surfaces in Day mode while maintaining crisp legibility.
 */
fun Modifier.liquidGlassCard(
    shape: RoundedCornerShape = DsShapes.card,
    tintColor: Color? = null,
    borderColor: Color? = null,
    borderWidth: Dp = 0.85.dp
): Modifier = composed {
    val backdrop = LocalCardBackdrop.current
    val isDark = LocalIsDarkTheme.current
    val c = LocalDsColors.current

    if (backdrop != null) {
        val surfaceTint = tintColor ?: if (isDark) {
            Color(0xFF141720).copy(alpha = 0.36f)
        } else {
            Color.White.copy(alpha = 0.36f)
        }
        val shadowColor = if (isDark) Color.Black.copy(alpha = 0.36f) else Color(0xFF0A224A).copy(alpha = 0.08f)
        val glassMod = this.drawBackdrop(
            backdrop = backdrop,
            shape = { shape },
            effects = {
                vibrancy()
                blur(14f.dp.toPx())
                lens(10f.dp.toPx(), 20f.dp.toPx(), chromaticAberration = true)
            },
            highlight = { Highlight.Default },
            shadow = { Shadow(radius = 12.dp, color = shadowColor) },
            onDrawSurface = { drawRect(surfaceTint) }
        )
        if (borderColor != null) {
            glassMod.border(
                width = borderWidth,
                brush = Brush.verticalGradient(listOf(borderColor, borderColor.copy(alpha = 0.55f))),
                shape = shape
            )
        } else {
            glassMod
        }
    } else {
        val fill = tintColor ?: if (isDark) {
            c.surfaceRaised.copy(alpha = 0.62f)
        } else {
            Color.White.copy(alpha = 0.52f)
        }
        val rimBrush = if (borderColor != null) {
            Brush.verticalGradient(listOf(borderColor, borderColor.copy(alpha = 0.60f)))
        } else if (isDark) {
            Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.22f), Color.White.copy(alpha = 0.05f)))
        } else {
            Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.92f), c.borderSubtle.copy(alpha = 0.70f)))
        }
        this
            .clip(shape)
            .background(fill)
            .border(width = borderWidth, brush = rimBrush, shape = shape)
    }
}

/**
 * Sliding inner glass lens pill for bottom tab dock, navigation rails, and segmented controls.
 */
fun Modifier.liquidGlassSelectionLens(
    shape: RoundedCornerShape = CircleShape
): Modifier = composed {
    val isDark = LocalIsDarkTheme.current
    val c = LocalDsColors.current
    val fillBrush = if (isDark) {
        Brush.verticalGradient(
            listOf(
                Color.White.copy(alpha = 0.22f),
                Color.White.copy(alpha = 0.12f)
            )
        )
    } else {
        Brush.verticalGradient(
            listOf(
                Color.White.copy(alpha = 0.76f),
                Color.White.copy(alpha = 0.44f)
            )
        )
    }
    val rimBrush = if (isDark) {
        Brush.verticalGradient(
            listOf(
                Color.White.copy(alpha = 0.42f),
                Color.White.copy(alpha = 0.08f)
            )
        )
    } else {
        Brush.verticalGradient(
            listOf(
                Color.White,
                c.bgActionPrimary.copy(alpha = 0.18f)
            )
        )
    }
    this
        .clip(shape)
        .background(fillBrush)
        .border(width = 0.8.dp, brush = rimBrush, shape = shape)
}
