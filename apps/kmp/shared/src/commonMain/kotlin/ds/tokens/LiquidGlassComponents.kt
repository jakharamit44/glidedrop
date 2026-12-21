package ds.tokens

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.EaseOut
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.core.spring
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.MutatorMutex
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.progressSemantics
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.isSpecified
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.fastCoerceAtMost
import androidx.compose.ui.util.fastCoerceIn
import androidx.compose.ui.util.fastFirstOrNull
import androidx.compose.ui.util.fastRoundToInt
import androidx.compose.ui.util.lerp
import com.kyant.backdrop.Backdrop
import com.kyant.backdrop.RuntimeShader
import com.kyant.backdrop.asComposeShader
import com.kyant.backdrop.backdrops.emptyBackdrop
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberBackdrop
import com.kyant.backdrop.backdrops.rememberCombinedBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import com.kyant.backdrop.drawBackdrop
import com.kyant.backdrop.effects.blur
import com.kyant.backdrop.effects.lens
import com.kyant.backdrop.effects.vibrancy
import com.kyant.backdrop.highlight.Highlight
import com.kyant.backdrop.isRuntimeShaderSupported
import com.kyant.backdrop.shadow.InnerShadow
import com.kyant.backdrop.shadow.Shadow
import com.kyant.shapes.Capsule
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sign
import kotlin.math.sin
import kotlin.math.tanh
import kotlin.time.TimeSource

/**
 * Multiplatform pointer gesture inspector matching Kyant0/AndroidLiquidGlass catalog mechanics:
 * tracks press/drag alongside child clickables without swallowing taps.
 */
suspend fun PointerInputScope.inspectDragGestures(
    onDragStart: (down: PointerInputChange) -> Unit = {},
    onDragEnd: (change: PointerInputChange) -> Unit = {},
    onDragCancel: () -> Unit = {},
    onDrag: (change: PointerInputChange, dragAmount: Offset) -> Unit
) {
    awaitEachGesture {
        val initialDown = awaitFirstDown(false, PointerEventPass.Initial)
        val down = awaitFirstDown(false)

        onDragStart(down)
        onDrag(initialDown, Offset.Zero)
        val upEvent = drag(
            pointerId = initialDown.id,
            onDrag = { onDrag(it, it.positionChange()) }
        )
        if (upEvent == null) {
            onDragCancel()
        } else {
            onDragEnd(upEvent)
        }
    }
}

private suspend inline fun AwaitPointerEventScope.drag(
    pointerId: PointerId,
    onDrag: (PointerInputChange) -> Unit
): PointerInputChange? {
    val isPointerUp = currentEvent.changes.fastFirstOrNull { it.id == pointerId }?.pressed != true
    if (isPointerUp) return null

    var pointer = pointerId
    while (true) {
        val change = awaitDragOrUp(pointer) ?: return null
        if (change.isConsumed) return null
        if (change.changedToUpIgnoreConsumed()) return change
        onDrag(change)
        pointer = change.id
    }
}

private suspend inline fun AwaitPointerEventScope.awaitDragOrUp(
    pointerId: PointerId
): PointerInputChange? {
    var pointer = pointerId
    while (true) {
        val event = awaitPointerEvent()
        val dragEvent = event.changes.fastFirstOrNull { it.id == pointer } ?: return null
        if (dragEvent.changedToUpIgnoreConsumed()) {
            val otherDown = event.changes.fastFirstOrNull { it.pressed }
            if (otherDown == null) {
                return dragEvent
            } else {
                pointer = otherDown.id
            }
        } else if (dragEvent.previousPosition != dragEvent.position) {
            return dragEvent
        }
    }
}

/**
 * Radial specular press highlight backed by AndroidLiquidGlass RuntimeShader (AGSL/SkSL).
 */
class InteractiveHighlight(
    val animationScope: CoroutineScope,
    val position: (size: Size, offset: Offset) -> Offset = { _, offset -> offset }
) {
    private val pressProgressAnimationSpec = spring(0.5f, 300f, 0.001f)
    private val positionAnimationSpec = spring(0.5f, 300f, Offset.VisibilityThreshold)

    private val pressProgressAnimation = Animatable(0f, 0.001f)
    private val positionAnimation = Animatable(Offset.Zero, Offset.VectorConverter, Offset.VisibilityThreshold)

    private var startPosition = Offset.Zero
    val pressProgress: Float get() = pressProgressAnimation.value
    val offset: Offset get() = positionAnimation.value - startPosition

    private val shader: RuntimeShader? by lazy(LazyThreadSafetyMode.NONE) {
        if (isRuntimeShaderSupported()) {
            RuntimeShader(
                """
uniform float2 size;
layout(color) uniform half4 color;
uniform float radius;
uniform float2 position;

half4 main(float2 coord) {
    float dist = distance(coord, position);
    float intensity = smoothstep(radius, radius * 0.5, dist);
    return color * intensity;
}"""
            )
        } else {
            null
        }
    }

    val modifier: Modifier = Modifier.drawWithContent {
        val progress = pressProgressAnimation.value
        if (progress > 0f) {
            val activeShader = shader
            if (activeShader != null) {
                drawRect(
                    Color.White.copy(0.08f * progress),
                    blendMode = BlendMode.Plus
                )
                activeShader.apply {
                    val resolved = position(size, positionAnimation.value)
                    setFloatUniform("size", size.width, size.height)
                    setColorUniform("color", Color.White.copy(0.15f * progress))
                    setFloatUniform("radius", size.minDimension * 1.5f)
                    setFloatUniform(
                        "position",
                        resolved.x.fastCoerceIn(0f, size.width),
                        resolved.y.fastCoerceIn(0f, size.height)
                    )
                }
                drawRect(
                    ShaderBrush(activeShader.asComposeShader()),
                    blendMode = BlendMode.Plus
                )
            } else {
                drawRect(
                    Color.White.copy(0.25f * progress),
                    blendMode = BlendMode.Plus
                )
            }
        }
        drawContent()
    }

    val gestureModifier: Modifier = Modifier.pointerInput(animationScope) {
        inspectDragGestures(
            onDragStart = { down ->
                startPosition = down.position
                animationScope.launch {
                    launch { pressProgressAnimation.animateTo(1f, pressProgressAnimationSpec) }
                    launch { positionAnimation.snapTo(startPosition) }
                }
            },
            onDragEnd = {
                animationScope.launch {
                    launch { pressProgressAnimation.animateTo(0f, pressProgressAnimationSpec) }
                    launch { positionAnimation.animateTo(startPosition, positionAnimationSpec) }
                }
            },
            onDragCancel = {
                animationScope.launch {
                    launch { pressProgressAnimation.animateTo(0f, pressProgressAnimationSpec) }
                    launch { positionAnimation.animateTo(startPosition, positionAnimationSpec) }
                }
            }
        ) { change, _ ->
            animationScope.launch { positionAnimation.snapTo(change.position) }
        }
    }
}

/**
 * Spring-driven damped drag & velocity deformation controller for sliding glass lenses and toggles.
 */
class DampedDragAnimation(
    private val animationScope: CoroutineScope,
    val initialValue: Float,
    val valueRange: ClosedRange<Float>,
    val visibilityThreshold: Float,
    val initialScale: Float,
    val pressedScale: Float,
    val onDragStarted: DampedDragAnimation.(position: Offset) -> Unit,
    val onDragStopped: DampedDragAnimation.() -> Unit,
    val onDrag: DampedDragAnimation.(size: IntSize, dragAmount: Offset) -> Unit,
) {
    private val valueAnimationSpec = spring(0.92f, 900f, visibilityThreshold)
    private val velocityAnimationSpec = spring(0.6f, 420f, visibilityThreshold * 10f)
    private val pressProgressAnimationSpec = spring(1f, 1200f, 0.001f)
    private val scaleXAnimationSpec = spring(0.78f, 520f, 0.001f)
    private val scaleYAnimationSpec = spring(0.80f, 520f, 0.001f)

    private val valueAnimation = Animatable(initialValue, visibilityThreshold)
    private val velocityAnimation = Animatable(0f, 5f)
    private val pressProgressAnimation = Animatable(0f, 0.001f)
    private val scaleXAnimation = Animatable(initialScale, 0.001f)
    private val scaleYAnimation = Animatable(initialScale, 0.001f)

    private val mutatorMutex = MutatorMutex()
    private val velocityTracker = VelocityTracker()
    private val timeOrigin = TimeSource.Monotonic.markNow()

    val value: Float get() = valueAnimation.value
    val progress: Float
        get() = ((value - valueRange.start) / (valueRange.endInclusive - valueRange.start).coerceAtLeast(0.0001f))
            .fastCoerceIn(0f, 1f)
    val targetValue: Float get() = valueAnimation.targetValue
    val pressProgress: Float get() = pressProgressAnimation.value
    val scaleX: Float get() = scaleXAnimation.value
    val scaleY: Float get() = scaleYAnimation.value
    val velocity: Float get() = velocityAnimation.value

    val modifier: Modifier = Modifier.pointerInput(animationScope, valueRange) {
        inspectDragGestures(
            onDragStart = { down ->
                onDragStarted(down.position)
                press()
            },
            onDragEnd = {
                onDragStopped()
                release()
            },
            onDragCancel = {
                onDragStopped()
                release()
            }
        ) { _, dragAmount ->
            onDrag(size, dragAmount)
        }
    }

    fun press() {
        velocityTracker.resetTracking()
        animationScope.launch {
            launch { pressProgressAnimation.animateTo(1f, pressProgressAnimationSpec) }
            launch { scaleXAnimation.animateTo(pressedScale, scaleXAnimationSpec) }
            launch { scaleYAnimation.animateTo(pressedScale, scaleYAnimationSpec) }
        }
    }

    fun release() {
        animationScope.launch {
            withFrameNanos {}
            if (value != targetValue) {
                val threshold = (valueRange.endInclusive - valueRange.start) * 0.08f
                snapshotFlow { valueAnimation.value }
                    .filter { abs(it - valueAnimation.targetValue) < threshold }
                    .first()
            }
            launch { pressProgressAnimation.animateTo(0f, pressProgressAnimationSpec) }
            launch { scaleXAnimation.animateTo(initialScale, scaleXAnimationSpec) }
            launch { scaleYAnimation.animateTo(initialScale, scaleYAnimationSpec) }
        }
    }

    fun updateValue(value: Float) {
        val target = value.coerceIn(valueRange)
        animationScope.launch {
            valueAnimation.animateTo(target, valueAnimationSpec) { updateVelocity() }
        }
    }

    fun animateToValue(value: Float) {
        animationScope.launch {
            mutatorMutex.mutate {
                press()
                val target = value.coerceIn(valueRange)
                launch { valueAnimation.animateTo(target, valueAnimationSpec) }
                if (velocity != 0f) {
                    launch { velocityAnimation.animateTo(0f, velocityAnimationSpec) }
                }
                release()
            }
        }
    }

    fun snapToValue(value: Float) {
        val target = value.coerceIn(valueRange)
        animationScope.launch {
            valueAnimation.snapTo(target)
            velocityAnimation.snapTo(0f)
            pressProgressAnimation.snapTo(0f)
            scaleXAnimation.snapTo(initialScale)
            scaleYAnimation.snapTo(initialScale)
        }
    }

    private fun updateVelocity() {
        velocityTracker.addPosition(
            timeOrigin.elapsedNow().inWholeMilliseconds,
            Offset(value, 0f)
        )
        val span = (valueRange.endInclusive - valueRange.start).coerceAtLeast(0.001f)
        val targetVelocity = velocityTracker.calculateVelocity().x / span
        animationScope.launch { velocityAnimation.animateTo(targetVelocity, velocityAnimationSpec) }
    }
}

/**
 * Interactive Liquid Glass button modeled after Kyant0's official LiquidButton component.
 */
@Composable
fun LiquidGlassButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    animatorsEnabled: Boolean = true,
    role: Role = Role.Button,
    shape: Shape = Capsule(),
    tint: Color = Color.Unspecified,
    surfaceColor: Color = Color.Unspecified,
    shadowElevation: Dp = 8.dp,
    horizontalArrangement: Arrangement.Horizontal = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
    contentPadding: PaddingValues = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
    content: @Composable RowScope.() -> Unit
) {
    val backdrop = LocalChromeBackdrop.current ?: LocalCardBackdrop.current ?: emptyBackdrop()
    val isDark = LocalIsDarkTheme.current
    val intensity = LocalLiquidGlassIntensity.current.coerceIn(0f, 1f)
    val animationScope = rememberCoroutineScope()
    val interactiveHighlight = remember(animationScope) { InteractiveHighlight(animationScope) }
    val isInteractive = enabled && animatorsEnabled
    val shadowColor = if (isDark) Color.Black.copy(alpha = 0.42f) else Color(0xFF0A1D3D).copy(alpha = 0.14f)
    val defaultSurface = if (isDark) {
        Color(0xFF0E1426).copy(alpha = lerp(0.74f, 0.16f, intensity))
    } else {
        Color.White.copy(alpha = lerp(0.84f, 0.22f, intensity))
    }

    val backdropMod = if (intensity <= 0.02f) {
        val flatColor = when {
            tint.isSpecified && tint.alpha > 0f -> tint
            surfaceColor.isSpecified -> surfaceColor
            else -> defaultSurface
        }
        val flatBorder = if (isDark) Color.White.copy(alpha = 0.18f) else Color.Black.copy(alpha = 0.08f)
        Modifier
            .clip(shape)
            .background(flatColor)
            .then(if (!(tint.isSpecified && tint.alpha > 0f)) Modifier.border(0.8.dp, flatBorder, shape) else Modifier)
    } else {
        Modifier.drawBackdrop(
            backdrop = backdrop,
            shape = { shape },
            effects = {
                vibrancy()
                val blurPx = (2.5f * intensity).dp.toPx()
                if (blurPx > 0.25f) {
                    blur(blurPx)
                }
                lens(
                    refractionHeight = (3f + 13f * intensity).dp.toPx(),
                    refractionAmount = (6f + 22f * intensity).dp.toPx(),
                    depthEffect = true,
                    chromaticAberration = intensity >= 0.30f
                )
            },
            highlight = { Highlight.Default.copy(alpha = 0.35f + 0.65f * intensity) },
            shadow = if (shadowElevation > 0.dp && enabled) {
                { Shadow(radius = shadowElevation, color = shadowColor) }
            } else {
                null
            },
            layerBlock = if (isInteractive) {
                {
                    val width = size.width
                    val height = size.height
                    val progress = interactiveHighlight.pressProgress
                    val scale = lerp(1f, 1f + 4f.dp.toPx() / height.coerceAtLeast(1f), progress)

                    val maxOffset = size.minDimension
                    val initialDerivative = 0.05f
                    val offset = interactiveHighlight.offset
                    translationX = maxOffset * tanh(initialDerivative * offset.x / maxOffset.coerceAtLeast(1f))
                    translationY = maxOffset * tanh(initialDerivative * offset.y / maxOffset.coerceAtLeast(1f))

                    val maxDragScale = 4f.dp.toPx() / height.coerceAtLeast(1f)
                    val offsetAngle = atan2(offset.y, offset.x)
                    scaleX = scale +
                        maxDragScale * abs(cos(offsetAngle) * offset.x / size.maxDimension.coerceAtLeast(1f)) *
                        (width / height.coerceAtLeast(1f)).fastCoerceAtMost(1f)
                    scaleY = scale +
                        maxDragScale * abs(sin(offsetAngle) * offset.y / size.maxDimension.coerceAtLeast(1f)) *
                        (height / width.coerceAtLeast(1f)).fastCoerceAtMost(1f)
                }
            } else {
                null
            },
            onDrawSurface = {
                when {
                    tint.isSpecified && tint.alpha > 0f -> {
                        drawRect(tint, blendMode = BlendMode.Hue)
                        drawRect(tint.copy(alpha = lerp(0.92f, 0.62f, intensity)))
                    }
                    surfaceColor.isSpecified -> {
                        drawRect(surfaceColor)
                    }
                    else -> {
                        drawRect(defaultSurface)
                    }
                }
            }
        )
    }

    Row(
        modifier = modifier
            .then(backdropMod)
            .clickable(
                interactionSource = null,
                indication = if (isInteractive) null else LocalIndication.current,
                enabled = enabled,
                role = role,
                onClick = onClick
            )
            .then(
                if (isInteractive) {
                    Modifier
                        .then(interactiveHighlight.modifier)
                        .then(interactiveHighlight.gestureModifier)
                } else {
                    Modifier
                }
            )
            .padding(contentPadding),
        horizontalArrangement = horizontalArrangement,
        verticalAlignment = Alignment.CenterVertically,
        content = content
    )
}

val LocalSlidingTabAccentPass = compositionLocalOf { false }
val LocalSlidingTabDeferBadgeToOverlay = compositionLocalOf { false }
val LocalSlidingTabBadgeOverlayPass = compositionLocalOf { false }

/**
 * Reusable refractive sliding-lens tab / segment bar modeled after Kyant0's LiquidBottomTabs.
 * Supports both tap selection and draggable droplet refraction over an accented layerBackdrop.
 */
@Composable
fun LiquidGlassSlidingTabs(
    selectedIndex: Int,
    itemCount: Int,
    onSelectIndex: (Int) -> Unit,
    barHeight: Dp,
    lensHeight: Dp,
    accentColor: Color,
    containerColor: Color,
    modifier: Modifier = Modifier,
    innerPadding: Dp = 4.dp,
    animatorsEnabled: Boolean = true,
    backdrop: Backdrop = LocalChromeBackdrop.current ?: LocalCardBackdrop.current ?: emptyBackdrop(),
    content: @Composable RowScope.() -> Unit
) {
    val safeCount = itemCount.coerceAtLeast(1)
    val safeSelected = selectedIndex.coerceIn(0, safeCount - 1)
    val isDark = LocalIsDarkTheme.current
    val tabsBackdrop = rememberLayerBackdrop()
    val density = LocalDensity.current
    val isLtr = LocalLayoutDirection.current == LayoutDirection.Ltr
    val animationScope = rememberCoroutineScope()
    val latestSelected by androidx.compose.runtime.rememberUpdatedState(safeSelected)
    val latestOnSelect by androidx.compose.runtime.rememberUpdatedState(onSelectIndex)

    BoxWithConstraints(
        modifier = modifier,
        contentAlignment = Alignment.CenterStart
    ) {
        val tabWidth = with(density) {
            ((constraints.maxWidth.toFloat() - (innerPadding * 2).toPx()) / safeCount).coerceAtLeast(1f)
        }
        val latestTabWidth by rememberUpdatedState(tabWidth)
        val latestIsLtr by rememberUpdatedState(isLtr)
        val offsetAnimation = remember { Animatable(0f) }
        val panelOffsetState = remember(density, constraints.maxWidth, animatorsEnabled) {
            derivedStateOf {
                if (!animatorsEnabled || constraints.maxWidth <= 0) {
                    0f
                } else {
                    val fraction = (offsetAnimation.value / constraints.maxWidth).fastCoerceIn(-1f, 1f)
                    with(density) {
                        4f.dp.toPx() * fraction.sign * EaseOut.transform(abs(fraction))
                    }
                }
            }
        }

        val dampedDragAnimation = remember(animationScope, safeCount) {
            DampedDragAnimation(
                animationScope = animationScope,
                initialValue = safeSelected.toFloat(),
                valueRange = 0f..(safeCount - 1).toFloat(),
                visibilityThreshold = 0.001f,
                initialScale = 1f,
                pressedScale = 1.24f,
                onDragStarted = {},
                onDragStopped = {
                    val targetIndex = targetValue.fastRoundToInt().fastCoerceIn(0, safeCount - 1)
                    if (animatorsEnabled) {
                        animateToValue(targetIndex.toFloat())
                        animationScope.launch {
                            offsetAnimation.animateTo(0f, spring(1f, 450f, 0.5f))
                        }
                    } else {
                        snapToValue(targetIndex.toFloat())
                    }
                    if (targetIndex != latestSelected) {
                        latestOnSelect(targetIndex)
                    }
                },
                onDrag = { _, dragAmount ->
                    if (!animatorsEnabled) return@DampedDragAnimation
                    val sign = if (latestIsLtr) 1f else -1f
                    updateValue(
                        (targetValue + dragAmount.x / latestTabWidth * sign)
                            .fastCoerceIn(0f, (safeCount - 1).toFloat())
                    )
                    animationScope.launch {
                        offsetAnimation.snapTo(offsetAnimation.value + dragAmount.x)
                    }
                }
            )
        }

        LaunchedEffect(safeSelected, animatorsEnabled, dampedDragAnimation) {
            val target = safeSelected.toFloat()
            if (animatorsEnabled) {
                if (abs(dampedDragAnimation.targetValue - target) > 0.001f ||
                    abs(dampedDragAnimation.value - target) > 0.001f
                ) {
                    dampedDragAnimation.animateToValue(target)
                }
            } else {
                dampedDragAnimation.snapToValue(target)
            }
        }

        val interactiveHighlight = remember(animationScope) {
            InteractiveHighlight(
                animationScope = animationScope,
                position = { size, _ ->
                    val offset = panelOffsetState.value
                    val width = latestTabWidth
                    Offset(
                        if (latestIsLtr) (dampedDragAnimation.value + 0.5f) * width + offset
                        else size.width - (dampedDragAnimation.value + 0.5f) * width + offset,
                        size.height / 2f
                    )
                }
            )
        }

        val shadowColor = if (isDark) Color.Black.copy(alpha = 0.44f) else Color(0xFF0A1D3D).copy(alpha = 0.14f)
        val intensity = LocalLiquidGlassIntensity.current.coerceIn(0f, 1f)
        val useOverlayPass = intensity > 0.02f
        val effectiveContainerColor = containerColor.copy(
            alpha = (containerColor.alpha * lerp(1.65f, 0.52f, intensity)).coerceIn(0.14f, 0.90f)
        )

        // 1. Main interactive glass container track
        val outerTrackBackdropMod = if (intensity <= 0.02f) {
            Modifier
                .clip(Capsule())
                .background(effectiveContainerColor)
                .border(
                    width = 0.85.dp,
                    color = if (isDark) Color.White.copy(alpha = 0.16f) else Color.Black.copy(alpha = 0.08f),
                    shape = Capsule()
                )
        } else {
            Modifier.drawBackdrop(
                backdrop = backdrop,
                shape = { Capsule() },
                effects = {
                    vibrancy()
                    val blurPx = (4f * intensity).dp.toPx()
                    if (blurPx > 0.25f) {
                        blur(blurPx)
                    }
                    lens(
                        refractionHeight = (4f + 16f * intensity).dp.toPx(),
                        refractionAmount = (10f + 22f * intensity).dp.toPx(),
                        depthEffect = true,
                        chromaticAberration = intensity >= 0.30f
                    )
                },
                highlight = { Highlight.Default.copy(alpha = 0.35f + 0.65f * intensity) },
                shadow = { Shadow(radius = 14.dp, color = shadowColor) },
                layerBlock = if (animatorsEnabled) {
                    {
                        val progress = dampedDragAnimation.pressProgress
                        val scale = lerp(1f, 1f + 10f.dp.toPx() / size.width.coerceAtLeast(1f), progress)
                        scaleX = scale
                        scaleY = scale
                    }
                } else {
                    null
                },
                onDrawSurface = { drawRect(effectiveContainerColor) }
            )
        }

        val restLensFill = if (isDark) Color.White.copy(alpha = lerp(0.20f, 0.10f, intensity)) else Color.Black.copy(alpha = lerp(0.10f, 0.06f, intensity))
        val lensBackdrop = rememberCombinedBackdrop(backdrop, tabsBackdrop)
        val lensMod = if (!useOverlayPass) {
            Modifier
                .clip(Capsule())
                .background(if (isDark) Color.White.copy(alpha = 0.16f) else Color.White.copy(alpha = 0.88f))
                .border(0.8.dp, Color.White.copy(alpha = if (isDark) 0.24f else 0.95f), Capsule())
        } else {
            Modifier.drawBackdrop(
                backdrop = lensBackdrop,
                shape = { Capsule() },
                effects = {
                    val progress = dampedDragAnimation.pressProgress
                    val baseH = (5f * intensity).dp.toPx()
                    val baseA = (10f * intensity).dp.toPx()
                    val activeH = (12f * intensity).dp.toPx()
                    val activeA = (18f * intensity).dp.toPx()
                    lens(
                        refractionHeight = lerp(baseH, activeH, progress),
                        refractionAmount = lerp(baseA, activeA, progress),
                        depthEffect = progress > 0.1f || intensity >= 0.65f,
                        chromaticAberration = intensity >= 0.25f && (progress > 0.05f || intensity >= 0.5f)
                    )
                },
                highlight = {
                    val progress = dampedDragAnimation.pressProgress
                    Highlight.Default.copy(alpha = (0.35f + 0.65f * progress) * (0.4f + 0.6f * intensity))
                },
                shadow = {
                    val progress = dampedDragAnimation.pressProgress
                    Shadow(radius = 8.dp, alpha = 0.20f + 0.75f * progress)
                },
                innerShadow = {
                    val progress = dampedDragAnimation.pressProgress
                    if (progress > 0.001f) {
                        InnerShadow(
                            radius = 6f.dp,
                            alpha = progress * intensity
                        )
                    } else {
                        null
                    }
                },
                layerBlock = if (animatorsEnabled) {
                    {
                        scaleX = dampedDragAnimation.scaleX
                        scaleY = dampedDragAnimation.scaleY
                        val velocity = dampedDragAnimation.velocity / 10f
                        scaleX /= 1f - (velocity * 0.75f).fastCoerceIn(-0.2f, 0.2f)
                        scaleY *= 1f - (velocity * 0.25f).fastCoerceIn(-0.2f, 0.2f)
                    }
                } else {
                    null
                },
                onDrawSurface = {
                    val progress = dampedDragAnimation.pressProgress
                    drawRect(restLensFill, alpha = 1f - progress)
                    drawRect(Color.Black.copy(alpha = 0.03f * progress))
                }
            )
        }

        val lensPositionModifier = Modifier
            .padding(horizontal = innerPadding)
            .graphicsLayer {
                val width = latestTabWidth
                val offset = panelOffsetState.value
                translationX = if (latestIsLtr) {
                    dampedDragAnimation.value * width + offset
                } else {
                    (safeCount - 1f - dampedDragAnimation.value) * width + offset
                }
            }

        // Base track background
        Box(
            modifier = Modifier
                .graphicsLayer { translationX = panelOffsetState.value }
                .then(outerTrackBackdropMod)
                .then(if (animatorsEnabled) interactiveHighlight.modifier else Modifier)
                .height(barHeight)
                .fillMaxWidth()
        )

        // In flat mode, draw the active capsule behind Row 1 so labels, icons, and badges stay crisp.
        if (!useOverlayPass) {
            Box(
                modifier = lensPositionModifier
                    .then(lensMod)
                    .height(lensHeight)
                    .fillMaxWidth(1f / safeCount)
            )
        }

        // 1. Interactive base tab row
        CompositionLocalProvider(LocalSlidingTabDeferBadgeToOverlay provides useOverlayPass) {
            Row(
                modifier = Modifier
                    .graphicsLayer { translationX = panelOffsetState.value }
                    .height(barHeight)
                    .fillMaxWidth()
                    .padding(innerPadding),
                verticalAlignment = Alignment.CenterVertically,
                content = content
            )
        }

        // 2. Invisible accented backdrop row captured for magnification inside the sliding glass droplet.
        // Badges are skipped in this pass so ColorFilter.tint never turns active notification counts into solid dots.
        if (useOverlayPass) {
            CompositionLocalProvider(LocalSlidingTabAccentPass provides true) {
                Row(
                    modifier = Modifier
                        .clearAndSetSemantics {}
                        .alpha(0f)
                        .layerBackdrop(tabsBackdrop)
                        .graphicsLayer { translationX = panelOffsetState.value }
                        .height(lensHeight)
                        .fillMaxWidth()
                        .padding(horizontal = innerPadding)
                        .graphicsLayer(colorFilter = ColorFilter.tint(accentColor)),
                    verticalAlignment = Alignment.CenterVertically,
                    content = content
                )
            }
        }

        // 3. Sliding refractive Liquid Glass droplet lens (or drag input layer in flat mode)
        Box(
            modifier = lensPositionModifier
                .then(if (animatorsEnabled) interactiveHighlight.gestureModifier else Modifier)
                .then(if (safeCount > 1) dampedDragAnimation.modifier else Modifier)
                .then(if (useOverlayPass) lensMod else Modifier)
                .height(lensHeight)
                .fillMaxWidth(1f / safeCount)
        )

        // 4. Un-tinted badge overlay pass drawn above the glass lens so notification counts stay sharp and legible.
        if (useOverlayPass) {
            CompositionLocalProvider(LocalSlidingTabBadgeOverlayPass provides true) {
                Row(
                    modifier = Modifier
                        .clearAndSetSemantics {}
                        .graphicsLayer { translationX = panelOffsetState.value }
                        .height(barHeight)
                        .fillMaxWidth()
                        .padding(innerPadding),
                    verticalAlignment = Alignment.CenterVertically,
                    content = content
                )
            }
        }
    }
}

/**
 * Interactive Liquid Glass switch modeled after Kyant0's official LiquidToggle component.
 */
@Composable
fun LiquidGlassToggle(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    animatorsEnabled: Boolean = true,
    backdrop: Backdrop = LocalChromeBackdrop.current ?: LocalCardBackdrop.current ?: emptyBackdrop()
) {
    val isDark = LocalIsDarkTheme.current
    val c = LocalDsColors.current
    val intensity = LocalLiquidGlassIntensity.current.coerceIn(0f, 1f)
    val accentColor = c.bgSuccessBold
    val trackColor = if (isDark) Color(0xFF787880).copy(alpha = 0.38f) else Color(0xFF787878).copy(alpha = 0.22f)

    val density = LocalDensity.current
    val isLtr = LocalLayoutDirection.current == LayoutDirection.Ltr
    val dragWidth = with(density) { 20f.dp.toPx() }
    val animationScope = rememberCoroutineScope()
    var didDrag by remember { mutableStateOf(false) }
    var isFocused by remember { mutableStateOf(false) }
    var fraction by remember { mutableFloatStateOf(if (checked) 1f else 0f) }
    val latestChecked by androidx.compose.runtime.rememberUpdatedState(checked)
    val latestOnCheckedChange by androidx.compose.runtime.rememberUpdatedState(onCheckedChange)

    val dampedDragAnimation = remember(animationScope) {
        DampedDragAnimation(
            animationScope = animationScope,
            initialValue = fraction,
            valueRange = 0f..1f,
            visibilityThreshold = 0.001f,
            initialScale = 1f,
            pressedScale = 1.45f,
            onDragStarted = {},
            onDragStopped = {
                if (didDrag) {
                    fraction = if (targetValue >= 0.5f) 1f else 0f
                    didDrag = false
                } else {
                    fraction = if (latestChecked) 0f else 1f
                }
                val newState = fraction == 1f
                if (newState != latestChecked) {
                    latestOnCheckedChange(newState)
                }
            },
            onDrag = { _, dragAmount ->
                if (!didDrag) {
                    didDrag = dragAmount.x != 0f
                }
                val delta = dragAmount.x / dragWidth
                fraction = if (isLtr) {
                    (fraction + delta).fastCoerceIn(0f, 1f)
                } else {
                    (fraction - delta).fastCoerceIn(0f, 1f)
                }
            }
        )
    }

    LaunchedEffect(dampedDragAnimation, animatorsEnabled) {
        snapshotFlow { fraction }
            .collectLatest { f ->
                if (animatorsEnabled) {
                    dampedDragAnimation.updateValue(f)
                } else {
                    dampedDragAnimation.snapToValue(f)
                }
            }
    }

    LaunchedEffect(checked, animatorsEnabled) {
        val target = if (checked) 1f else 0f
        if (target != fraction) {
            fraction = target
            if (animatorsEnabled) {
                dampedDragAnimation.animateToValue(target)
            } else {
                dampedDragAnimation.snapToValue(target)
            }
        }
    }

    val trackBackdrop = rememberLayerBackdrop()

    Box(
        modifier = modifier
            .onFocusChanged { isFocused = it.isFocused }
            .focusable()
            .onKeyEvent { event ->
                if (event.type == KeyEventType.KeyUp &&
                    (event.key == Key.Spacebar || event.key == Key.Enter)
                ) {
                    latestOnCheckedChange(!latestChecked)
                    true
                } else {
                    false
                }
            }
            .semantics {
                role = Role.Switch
                toggleableState = ToggleableState(checked)
                onClick {
                    latestOnCheckedChange(!latestChecked)
                    true
                }
            },
        contentAlignment = Alignment.CenterStart
    ) {
        Box(
            modifier = Modifier
                .layerBackdrop(trackBackdrop)
                .clip(Capsule())
                .drawBehind {
                    drawRect(lerp(trackColor, accentColor, dampedDragAnimation.value))
                }
                .size(64f.dp, 28f.dp)
        )

        Box(
            modifier = Modifier
                .graphicsLayer {
                    val value = dampedDragAnimation.value
                    val padding = 2f.dp.toPx()
                    translationX = if (isLtr) {
                        lerp(padding, padding + dragWidth, value)
                    } else {
                        lerp(-padding, -(padding + dragWidth), value)
                    }
                }
                .then(dampedDragAnimation.modifier)
                .drawBackdrop(
                    backdrop = rememberCombinedBackdrop(
                        backdrop,
                        rememberBackdrop(trackBackdrop) { drawBackdrop ->
                            val progress = dampedDragAnimation.pressProgress
                            val scaleX = lerp(2f / 3f, 0.75f, progress)
                            val scaleY = lerp(0f, 0.75f, progress)
                            scale(scaleX, scaleY) {
                                drawBackdrop()
                            }
                        }
                    ),
                    shape = { Capsule() },
                    effects = {
                        val progress = dampedDragAnimation.pressProgress
                        if (intensity > 0.02f) {
                            if (progress < 0.999f) {
                                blur((4f * intensity).dp.toPx() * (1f - progress))
                            }
                            if (progress > 0.001f) {
                                lens(
                                    (6f * intensity).dp.toPx() * progress,
                                    (12f * intensity).dp.toPx() * progress,
                                    chromaticAberration = intensity >= 0.25f
                                )
                            }
                        }
                    },
                    highlight = {
                        val progress = dampedDragAnimation.pressProgress
                        if (progress > 0.001f && intensity > 0.02f) {
                            Highlight.Ambient.copy(
                                width = Highlight.Ambient.width / 1.5f,
                                blurRadius = Highlight.Ambient.blurRadius / 1.5f,
                                alpha = progress * intensity
                            )
                        } else {
                            null
                        }
                    },
                    shadow = {
                        Shadow(
                            radius = 4f.dp,
                            color = Color.Black.copy(alpha = 0.08f)
                        )
                    },
                    innerShadow = {
                        val progress = dampedDragAnimation.pressProgress
                        if (progress > 0.001f && intensity > 0.02f) {
                            InnerShadow(
                                radius = 4f.dp,
                                alpha = progress * intensity
                            )
                        } else {
                            null
                        }
                    },
                    layerBlock = if (animatorsEnabled) {
                        {
                            scaleX = dampedDragAnimation.scaleX
                            scaleY = dampedDragAnimation.scaleY
                            val velocity = dampedDragAnimation.velocity / 50f
                            scaleX /= 1f - (velocity * 0.75f).fastCoerceIn(-0.2f, 0.2f)
                            scaleY *= 1f - (velocity * 0.25f).fastCoerceIn(-0.2f, 0.2f)
                        }
                    } else {
                        null
                    },
                    onDrawSurface = {
                        val progress = dampedDragAnimation.pressProgress
                        drawRect(Color.White.copy(alpha = 1f - progress * intensity))
                    }
                )
                .then(
                    if (isFocused) {
                        Modifier.border(width = 2.dp, color = c.borderAccent, shape = Capsule())
                    } else {
                        Modifier
                    }
                )
                .size(40f.dp, 24f.dp)
        )
    }
}

/**
 * Interactive Liquid Glass slider modeled after Kyant0's official LiquidSlider component,
 * featuring tap-to-seek, damped spring thumb deformation, and live optical glass magnification.
 */
@Composable
fun LiquidGlassSlider(
    value: Float,
    onValueChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
    valueRange: ClosedFloatingPointRange<Float> = 0f..1f,
    contentDescription: String? = "Liquid Glass intensity",
    animatorsEnabled: Boolean = true,
    backdrop: Backdrop = LocalChromeBackdrop.current ?: LocalCardBackdrop.current ?: emptyBackdrop()
) {
    val isDark = LocalIsDarkTheme.current
    val c = LocalDsColors.current
    val intensity = LocalLiquidGlassIntensity.current.coerceIn(0f, 1f)
    val accentColor = c.bgActionPrimary
    val trackColor = if (isDark) Color(0xFF787880).copy(alpha = 0.36f) else Color(0xFF787878).copy(alpha = 0.20f)
    val trackBackdrop = rememberLayerBackdrop()
    val latestOnValueChange by rememberUpdatedState(onValueChange)
    val latestValue by rememberUpdatedState(value.coerceIn(valueRange))
    val span = (valueRange.endInclusive - valueRange.start).coerceAtLeast(0.0001f)
    var isFocused by remember { mutableStateOf(false) }
    var trackWidthState by remember { mutableStateOf(1) }
    val isLtr = LocalLayoutDirection.current == LayoutDirection.Ltr
    val latestIsLtr by rememberUpdatedState(isLtr)
    val latestTrackWidth by rememberUpdatedState(trackWidthState)
    val animationScope = rememberCoroutineScope()
    var didDrag by remember { mutableStateOf(false) }

    val dampedDragAnimation = remember(animationScope, valueRange) {
        DampedDragAnimation(
            animationScope = animationScope,
            initialValue = latestValue,
            valueRange = valueRange,
            visibilityThreshold = 0.001f,
            initialScale = 1f,
            pressedScale = 1.45f,
            onDragStarted = {},
            onDragStopped = {
                if (didDrag) {
                    latestOnValueChange(targetValue.coerceIn(valueRange))
                    didDrag = false
                }
            },
            onDrag = { _, dragAmount ->
                if (!didDrag) {
                    didDrag = dragAmount.x != 0f
                }
                val sign = if (latestIsLtr) 1f else -1f
                val delta = span * (dragAmount.x / latestTrackWidth.toFloat()) * sign
                val next = (targetValue + delta).coerceIn(valueRange)
                if (animatorsEnabled) {
                    updateValue(next)
                } else {
                    snapToValue(next)
                }
                latestOnValueChange(next)
            }
        )
    }

    BoxWithConstraints(
        modifier = modifier
            .fillMaxWidth()
            .onFocusChanged { isFocused = it.isFocused }
            .focusable()
            .onKeyEvent { event ->
                if (event.type != KeyEventType.KeyDown) return@onKeyEvent false
                val step = span * 0.05f
                val dir = if (latestIsLtr) 1f else -1f
                val next = when (event.key) {
                    Key.DirectionRight -> (latestValue + step * dir).coerceIn(valueRange)
                    Key.DirectionLeft -> (latestValue - step * dir).coerceIn(valueRange)
                    Key.MoveHome -> valueRange.start
                    Key.MoveEnd -> valueRange.endInclusive
                    else -> return@onKeyEvent false
                }
                if (abs(next - latestValue) > 0.0001f) {
                    if (animatorsEnabled) {
                        dampedDragAnimation.animateToValue(next)
                    } else {
                        dampedDragAnimation.snapToValue(next)
                    }
                    latestOnValueChange(next)
                }
                true
            }
            .progressSemantics(latestValue, valueRange, steps = 0)
            .semantics {
                if (!contentDescription.isNullOrBlank()) {
                    this.contentDescription = contentDescription
                }
                setProgress { targetValue ->
                    val clamped = targetValue.coerceIn(valueRange)
                    if (abs(clamped - latestValue) <= 0.0001f) {
                        false
                    } else {
                        if (animatorsEnabled) {
                            dampedDragAnimation.animateToValue(clamped)
                        } else {
                            dampedDragAnimation.snapToValue(clamped)
                        }
                        latestOnValueChange(clamped)
                        true
                    }
                }
            },
        contentAlignment = Alignment.CenterStart
    ) {
        val trackWidth = constraints.maxWidth.coerceAtLeast(1)
        trackWidthState = trackWidth

        LaunchedEffect(latestValue, animatorsEnabled, dampedDragAnimation) {
            if (abs(dampedDragAnimation.targetValue - latestValue) > 0.002f) {
                if (animatorsEnabled) {
                    dampedDragAnimation.updateValue(latestValue)
                } else {
                    dampedDragAnimation.snapToValue(latestValue)
                }
            }
        }

        Box(modifier = Modifier.layerBackdrop(trackBackdrop)) {
            Box(
                modifier = Modifier
                    .clip(Capsule())
                    .background(trackColor)
                    .pointerInput(animationScope, trackWidth, isLtr) {
                        detectTapGestures { position ->
                            val frac = (position.x / trackWidth.toFloat()).fastCoerceIn(0f, 1f)
                            val targetValue = (if (isLtr) valueRange.start + span * frac else valueRange.endInclusive - span * frac)
                                .coerceIn(valueRange)
                            if (animatorsEnabled) {
                                dampedDragAnimation.animateToValue(targetValue)
                            } else {
                                dampedDragAnimation.snapToValue(targetValue)
                            }
                            latestOnValueChange(targetValue)
                        }
                    }
                    .height(6f.dp)
                    .fillMaxWidth()
            )

            Box(
                modifier = Modifier
                    .clip(Capsule())
                    .background(accentColor)
                    .height(6f.dp)
                    .layout { measurable, constraints ->
                        val placeable = measurable.measure(constraints)
                        val width = (constraints.maxWidth * dampedDragAnimation.progress)
                            .fastRoundToInt()
                            .coerceIn(0, constraints.maxWidth)
                        layout(width, placeable.height) {
                            placeable.place(0, 0)
                        }
                    }
            )
        }

        val thumbBackdrop = rememberCombinedBackdrop(
            backdrop,
            rememberBackdrop(trackBackdrop) { drawBackdrop ->
                val progress = dampedDragAnimation.pressProgress
                val sx = lerp(2f / 3f, 1f, progress)
                val sy = lerp(0f, 1f, progress)
                scale(sx, sy) {
                    drawBackdrop()
                }
            }
        )

        Box(
            modifier = Modifier
                .graphicsLayer {
                    val rawX = (-size.width / 2f + trackWidth * dampedDragAnimation.progress)
                        .fastCoerceIn(-size.width / 4f, trackWidth - size.width * 3f / 4f)
                    translationX = if (isLtr) rawX else trackWidth - size.width - rawX
                }
                .then(dampedDragAnimation.modifier)
                .drawBackdrop(
                    backdrop = thumbBackdrop,
                    shape = { Capsule() },
                    effects = {
                        val progress = dampedDragAnimation.pressProgress
                        if (intensity > 0.02f) {
                            if (progress < 0.999f) {
                                blur((4f * intensity).dp.toPx() * (1f - progress))
                            }
                            if (progress > 0.001f) {
                                lens(
                                    (10f * intensity).dp.toPx() * progress,
                                    (16f * intensity).dp.toPx() * progress,
                                    depthEffect = true,
                                    chromaticAberration = intensity >= 0.25f
                                )
                            }
                        }
                    },
                    highlight = {
                        val progress = dampedDragAnimation.pressProgress
                        if (progress > 0.001f && intensity > 0.02f) {
                            Highlight.Ambient.copy(
                                width = Highlight.Ambient.width / 1.5f,
                                blurRadius = Highlight.Ambient.blurRadius / 1.5f,
                                alpha = progress * intensity
                            )
                        } else {
                            null
                        }
                    },
                    shadow = {
                        Shadow(
                            radius = 4f.dp,
                            color = Color.Black.copy(alpha = 0.08f)
                        )
                    },
                    innerShadow = {
                        val progress = dampedDragAnimation.pressProgress
                        if (progress > 0.001f && intensity > 0.02f) {
                            InnerShadow(
                                radius = 4f.dp,
                                alpha = progress * intensity
                            )
                        } else {
                            null
                        }
                    },
                    layerBlock = if (animatorsEnabled) {
                        {
                            scaleX = dampedDragAnimation.scaleX
                            scaleY = dampedDragAnimation.scaleY
                            val velocity = dampedDragAnimation.velocity / 10f
                            scaleX /= 1f - (velocity * 0.75f).fastCoerceIn(-0.2f, 0.2f)
                            scaleY *= 1f - (velocity * 0.25f).fastCoerceIn(-0.2f, 0.2f)
                        }
                    } else {
                        null
                    },
                    onDrawSurface = {
                        val progress = dampedDragAnimation.pressProgress
                        drawRect(Color.White.copy(alpha = 1f - progress * intensity.coerceAtLeast(0.25f)))
                    }
                )
                .then(
                    if (isFocused) {
                        Modifier.border(width = 2.dp, color = c.borderAccent, shape = Capsule())
                    } else {
                        Modifier
                    }
                )
                .size(40f.dp, 24f.dp)
        )
    }
}

