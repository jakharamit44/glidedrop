package io.github.jakharamit44.glidedrop

import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextFieldColors
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEvent
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.node.CompositionLocalConsumerModifierNode
import androidx.compose.ui.node.LayoutModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.PointerInputModifierNode
import androidx.compose.ui.node.currentValueOf
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import androidx.compose.ui.util.lerp
import ds.tokens.DsMotion
import ds.tokens.DsShapes
import ds.tokens.DsSpacing
import ds.tokens.DsType
import ds.tokens.tnum
import ds.tokens.LiquidGlassButton
import ds.tokens.LiquidGlassSlidingTabs
import ds.tokens.LocalAnimatorsEnabled
import ds.tokens.LocalDsColors
import ds.tokens.LocalIsDarkTheme
import ds.tokens.LocalSlidingTabAccentPass
import ds.tokens.LocalSlidingTabBadgeOverlayPass
import ds.tokens.LocalSlidingTabDeferBadgeToOverlay
import ds.tokens.liquidGlassCard
import ds.tokens.liquidGlassChrome
import ds.tokens.outerFocusRing
import com.kyant.shapes.Capsule
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.sin

enum class QuickIconKind {
    SEND, RECEIVE, HISTORY, SETTINGS,
    IMAGE, VIDEO, DOC, AUDIO, LINK, FOLDER,
    SUN, MOON, REFRESH, CLOSE, PLUS, SEARCH, UPLOAD, DOWNLOAD,
    CHEVRON_RIGHT, CHEVRON_DOWN, CHEVRON_UP, EYE, DEVICE_PHONE, DEVICE_LAPTOP,
    SHIELD, WIFI_PROXY, MORE_VERT, CHECK, SYSTEM_THEME, COPY, SHARE, TRASH, LOGS, WARNING,
    QR_CODE, QR_SCAN,
    FOLDER_PLUS, GRID, LIST, DRIVE, SORT, EDIT, INFO, CHEVRON_LEFT, ARROW_UP, EXTERNAL_OPEN,
    ARCHIVE, EYE_OFF
}

enum class StatusTone {
    NEUTRAL,
    ACCENT,
    SUCCESS,
    WARNING,
    ERROR
}

internal data class PressScaleElement(
    val enabled: Boolean,
    val pressedScale: Float,
    val animatorsEnabledOverride: Boolean? = null,
    val interactionSource: MutableInteractionSource? = null
) : ModifierNodeElement<PressScaleNode>() {
    override fun create(): PressScaleNode = PressScaleNode(
        enabled = enabled,
        pressedScale = pressedScale,
        animatorsEnabledOverride = animatorsEnabledOverride,
        interactionSource = interactionSource
    )

    override fun update(node: PressScaleNode) {
        node.updateParams(enabled, pressedScale, animatorsEnabledOverride, interactionSource)
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "pressScale"
        properties["enabled"] = enabled
        properties["pressedScale"] = pressedScale
    }
}

internal class PressScaleNode(
    private var enabled: Boolean,
    private var pressedScale: Float,
    private var animatorsEnabledOverride: Boolean?,
    private var interactionSource: MutableInteractionSource?
) : Modifier.Node(),
    LayoutModifierNode,
    PointerInputModifierNode,
    CompositionLocalConsumerModifierNode {

    private val progress = Animatable(0f)
    private var isPressed = false
    private var collectJob: Job? = null

    override fun onAttach() {
        restartCollection()
    }

    override fun onDetach() {
        collectJob?.cancel()
        collectJob = null
    }

    fun updateParams(
        enabled: Boolean,
        pressedScale: Float,
        animatorsEnabledOverride: Boolean?,
        interactionSource: MutableInteractionSource?
    ) {
        val sourceChanged = this.interactionSource !== interactionSource
        this.enabled = enabled
        this.pressedScale = pressedScale
        this.animatorsEnabledOverride = animatorsEnabledOverride
        this.interactionSource = interactionSource
        if (!enabled && isPressed) {
            setPressed(false)
        }
        if (isAttached && sourceChanged) {
            restartCollection()
        }
    }

    private fun restartCollection() {
        collectJob?.cancel()
        collectJob = null
        val source = interactionSource ?: return
        collectJob = coroutineScope.launch {
            source.interactions.collect { interaction ->
                when (interaction) {
                    is PressInteraction.Press -> setPressed(true)
                    is PressInteraction.Release, is PressInteraction.Cancel -> setPressed(false)
                }
            }
        }
    }

    private fun setPressed(pressed: Boolean) {
        if (isPressed == pressed) return
        isPressed = pressed
        if (!isAttached) return
        val animatorsOn = animatorsEnabledOverride ?: currentValueOf(LocalAnimatorsEnabled)
        val target = if (pressed && enabled && animatorsOn) 1f else 0f
        coroutineScope.launch {
            if (animatorsOn) {
                progress.animateTo(target, DsMotion.springEffectsDefault())
            } else {
                progress.snapTo(0f)
            }
        }
    }

    override fun onPointerEvent(
        pointerEvent: PointerEvent,
        pass: PointerEventPass,
        bounds: IntSize
    ) {
        if (interactionSource != null || pass != PointerEventPass.Initial) return
        when (pointerEvent.type) {
            PointerEventType.Press -> if (enabled) setPressed(true)
            PointerEventType.Release, PointerEventType.Exit -> setPressed(false)
        }
    }

    override fun onCancelPointerInput() {
        if (interactionSource == null) {
            setPressed(false)
        }
    }

    override fun MeasureScope.measure(
        measurable: Measurable,
        constraints: Constraints
    ): MeasureResult {
        val placeable = measurable.measure(constraints)
        return layout(placeable.width, placeable.height) {
            val scale = if (enabled) lerp(1f, pressedScale, progress.value) else 1f
            placeable.placeWithLayer(0, 0) {
                scaleX = scale
                scaleY = scale
            }
        }
    }
}

fun Modifier.pressableScale(
    enabled: Boolean = true,
    pressedScale: Float = DsMotion.scalePress,
    role: Role? = Role.Button,
    contentDesc: String? = null,
    interactionSource: MutableInteractionSource? = null,
    onClick: () -> Unit
): Modifier {
    val withScale = this.then(
        PressScaleElement(
            enabled = enabled,
            pressedScale = pressedScale,
            interactionSource = interactionSource
        )
    )
    val withSem = if (contentDesc != null) {
        withScale.semantics { contentDescription = contentDesc }
    } else {
        withScale
    }
    return if (interactionSource != null) {
        withSem.clickable(
            interactionSource = interactionSource,
            indication = null,
            enabled = enabled,
            role = role,
            onClick = onClick
        )
    } else {
        withSem.clickable(
            enabled = enabled,
            role = role,
            onClick = onClick
        )
    }
}

@Composable
fun glideTextFieldColors(): TextFieldColors {
    val c = LocalDsColors.current
    return OutlinedTextFieldDefaults.colors(
        focusedBorderColor = c.bgActionPrimary,
        unfocusedBorderColor = c.borderDefault,
        focusedLabelColor = c.bgActionPrimary,
        unfocusedLabelColor = c.textSecondary,
        cursorColor = c.bgActionPrimary,
        focusedTextColor = c.textPrimary,
        unfocusedTextColor = c.textPrimary,
        focusedPlaceholderColor = c.textTertiary,
        unfocusedPlaceholderColor = c.textTertiary,
        focusedLeadingIconColor = c.iconAccent,
        unfocusedLeadingIconColor = c.iconSubtle,
        focusedTrailingIconColor = c.iconDefault,
        unfocusedTrailingIconColor = c.iconSubtle,
        focusedContainerColor = c.surfaceRaised,
        unfocusedContainerColor = c.surfaceSunken
    )
}

@Composable
fun GlideDropBrandMark(size: Dp = 36.dp) {
    val c = LocalDsColors.current
    Box(
        modifier = Modifier.size(size),
        contentAlignment = Alignment.Center
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val w = this.size.width
            val h = this.size.height
            val center = Offset(w / 2f, h / 2f)
            drawCircle(color = c.bgActionPrimary, radius = w * 0.48f, center = center)
            val ringStroke = Stroke(width = w * 0.12f, cap = StrokeCap.Round)
            drawArc(
                color = c.iconOnAction,
                startAngle = 140f,
                sweepAngle = 260f,
                useCenter = false,
                topLeft = Offset(w * 0.24f, h * 0.24f),
                size = Size(w * 0.52f, h * 0.52f),
                style = ringStroke
            )
            drawCircle(
                color = c.iconOnAction,
                radius = w * 0.11f,
                center = Offset(w * 0.5f, h * 0.62f)
            )
        }
    }
}

@Composable
fun GlideTopBar(
    activeTab: Int,
    isDark: Boolean,
    stagedCount: Int,
    onToggleTheme: () -> Unit,
    onRescanClick: () -> Unit,
    onScanQrClick: (() -> Unit)? = null,
    showBrandMark: Boolean = true,
    showTrailingActions: Boolean = true
) {
    val c = LocalDsColors.current
    val animatorsEnabled = LocalAnimatorsEnabled.current
    var rescanSpinCount by remember { mutableIntStateOf(0) }
    val rescanRotation = remember { Animatable(0f) }

    LaunchedEffect(rescanSpinCount, animatorsEnabled) {
        if (rescanSpinCount > 0 && animatorsEnabled) {
            rescanRotation.animateTo(
                targetValue = rescanSpinCount * 360f,
                animationSpec = tween(durationMillis = 360, easing = DsMotion.EaseOut)
            )
        }
    }

    val screenTitle = when (activeTab) {
        GlideTab.FILES -> "Files"
        GlideTab.RECEIVE -> "Receive"
        GlideTab.HISTORY -> "History"
        GlideTab.SETTINGS -> "Settings"
        else -> "GlideDrop"
    }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .statusBarsPadding()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(
                    start = DsSpacing.screenHorizontalCompact,
                    end = if (showTrailingActions && activeTab != GlideTab.FILES && activeTab != GlideTab.HISTORY) {
                        DsSpacing.screenHorizontalCompact - 5.dp
                    } else {
                        DsSpacing.screenHorizontalCompact
                    },
                    top = DsSpacing.space2,
                    bottom = DsSpacing.space1
                ),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(DsSpacing.space2)
        ) {
            if (activeTab == 0) {
                if (showBrandMark) {
                    GlideDropBrandMark(size = 34.dp)
                }
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = screenTitle,
                        style = DsType.headline,
                        color = c.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    if (stagedCount > 0 && !showTrailingActions) {
                        Box(
                            modifier = Modifier
                                .liquidGlassChrome(
                                    shape = RoundedCornerShape(50),
                                    tintColor = c.bgAccentSubtle.copy(alpha = 0.72f),
                                    shadowElevation = 4.dp
                                )
                        ) {
                            Text(
                                text = "$stagedCount queued",
                                style = DsType.labelSm.copy(
                                    fontWeight = FontWeight.SemiBold).tnum(),
                                color = c.textAccent,
                                maxLines = 1,
                                softWrap = false,
                                modifier = Modifier.padding(horizontal = 9.dp, vertical = 3.dp)
                            )
                        }
                    }
                }
            } else {
                Text(
                    text = screenTitle,
                    style = DsType.headline,
                    color = c.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
            }

            // 1-tap theme switcher stays accessible from top bar on Send and Settings
            if (showTrailingActions && (activeTab == GlideTab.SEND || activeTab == GlideTab.SETTINGS)) {
                TopCircleActionButton(
                    icon = if (isDark) QuickIconKind.SUN else QuickIconKind.MOON,
                    tint = c.iconDefault,
                    contentDesc = if (isDark) "Switch to light theme" else "Switch to dark theme",
                    onClick = onToggleTheme
                )
            }
            if (showTrailingActions && (activeTab == GlideTab.SEND || activeTab == GlideTab.RECEIVE)) {
                if (onScanQrClick != null) {
                    TopCircleActionButton(
                        icon = QuickIconKind.QR_SCAN,
                        tint = c.iconAccent,
                        contentDesc = "Scan QR code",
                        onClick = onScanQrClick
                    )
                }
                TopCircleActionButton(
                    icon = QuickIconKind.REFRESH,
                    tint = c.iconAccent,
                    iconRotation = if (animatorsEnabled) rescanRotation.value else 0f,
                    contentDesc = "Rescan nearby devices",
                    onClick = {
                        rescanSpinCount++
                        onRescanClick()
                    }
                )
            }
        }
    }
}

@Composable
private fun TopCircleActionButton(
    icon: QuickIconKind,
    tint: Color,
    contentDesc: String,
    iconRotation: Float = 0f,
    onClick: () -> Unit
) {
    val animatorsEnabled = LocalAnimatorsEnabled.current
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier.size(DsSpacing.touchTarget)
    ) {
        LiquidGlassButton(
            onClick = onClick,
            animatorsEnabled = animatorsEnabled,
            shape = Capsule(),
            shadowElevation = 6.dp,
            contentPadding = PaddingValues(0.dp),
            modifier = Modifier
                .size(DsSpacing.touchTarget)
                .semantics { contentDescription = contentDesc }
        ) {
            Box(modifier = Modifier.graphicsLayer { rotationZ = iconRotation }) {
                QuickVectorIcon(kind = icon, tint = tint, size = 17.dp)
            }
        }
    }
}

@Composable
fun DeviceStatusCard(
    deviceName: String,
    running: Boolean,
    subtitle: String = if (running) "5 GHz P2P · Ready to share" else "Background service paused",
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val c = LocalDsColors.current
    Box(
        modifier = modifier
            .fillMaxWidth()
            .pressableScale(
                pressedScale = 0.985f,
                contentDesc = "Device $deviceName, tap to rename",
                onClick = onClick
            )
            .liquidGlassCard(shape = DsShapes.card)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = 56.dp)
                .padding(horizontal = DsSpacing.cardPadding, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(DsSpacing.space3)
        ) {
            Surface(
                color = if (running) c.bgSuccessSubtle else c.bgNeutralSubtle,
                shape = DsShapes.control,
                modifier = Modifier.size(36.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    QuickVectorIcon(
                        kind = QuickIconKind.DEVICE_PHONE,
                        tint = if (running) c.textSuccess else c.iconSubtle,
                        size = 18.dp
                    )
                }
            }
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                Text(
                    text = deviceName,
                    style = DsType.titleSm,
                    color = c.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(6.dp)
                            .clip(CircleShape)
                            .background(if (running) c.bgSuccessBold else c.textTertiary)
                    )
                    Text(
                        text = subtitle,
                        style = DsType.bodySm,
                        color = c.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            QuickVectorIcon(kind = QuickIconKind.CHEVRON_RIGHT, tint = c.iconSubtle, size = 15.dp)
        }
    }
}

@Composable
fun SectionHeader(
    title: String,
    actionLabel: String? = null,
    onActionClick: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val c = LocalDsColors.current
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = title,
            style = DsType.titleMd,
            color = c.textPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .weight(1f)
                .semantics { heading() }
        )
        if (actionLabel != null && onActionClick != null) {
            Box(
                modifier = Modifier
                    .defaultMinSize(minWidth = DsSpacing.touchTarget, minHeight = DsSpacing.touchTarget)
                    .clip(DsShapes.control)
                    .clickable(role = Role.Button, onClick = onActionClick)
                    .padding(horizontal = 8.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = actionLabel,
                    style = DsType.labelLg,
                    color = c.textAccent
                )
            }
        }
    }
}

@Composable
fun GroupedSectionCard(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit
) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .liquidGlassCard(shape = DsShapes.card)
    ) {
        Column(modifier = Modifier.fillMaxWidth(), content = content)
    }
}

@Composable
fun SettingRow(
    icon: QuickIconKind,
    iconTint: Color,
    iconContainer: Color,
    title: String,
    summary: String? = null,
    summaryMaxLines: Int = 3,
    summaryStyle: TextStyle = DsType.bodySm,
    onClick: (() -> Unit)? = null,
    trailing: @Composable () -> Unit = {}
) {
    val c = LocalDsColors.current
    val rowModifier = Modifier
        .fillMaxWidth()
        .defaultMinSize(minHeight = DsSpacing.rowMinHeight)
        .let { m ->
            if (onClick != null) {
                m.pressableScale(pressedScale = 0.985f, role = Role.Button, onClick = onClick)
            } else {
                m
            }
        }
        .padding(horizontal = DsSpacing.cardPadding, vertical = 10.dp)

    Row(
        modifier = rowModifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(DsSpacing.space3)
    ) {
        Surface(
            color = iconContainer,
            shape = DsShapes.control,
            border = BorderStroke(DsSpacing.borderHairline, c.borderSubtle),
            modifier = Modifier.size(36.dp)
        ) {
            Box(contentAlignment = Alignment.Center) {
                QuickVectorIcon(kind = icon, tint = iconTint, size = 17.dp)
            }
        }
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(
                text = title,
                style = DsType.titleSm.copy(fontWeight = FontWeight.Medium),
                color = c.textPrimary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            if (!summary.isNullOrBlank()) {
                Text(
                    text = summary,
                    style = summaryStyle,
                    color = c.textSecondary,
                    maxLines = summaryMaxLines,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        trailing()
    }
}

@Composable
fun StatusChip(
    label: String,
    tone: StatusTone,
    showDot: Boolean = true,
    modifier: Modifier = Modifier
) {
    val c = LocalDsColors.current
    val (bg, fg, border) = when (tone) {
        StatusTone.SUCCESS -> Triple(c.bgSuccessSubtle, c.textSuccess, c.bgSuccessBold.copy(alpha = 0.25f))
        StatusTone.ACCENT -> Triple(c.bgAccentSubtle, c.textAccent, c.borderAccent.copy(alpha = 0.25f))
        StatusTone.WARNING -> Triple(c.bgWarningSubtle, c.textWarning, c.borderWarning.copy(alpha = 0.30f))
        StatusTone.ERROR -> Triple(c.bgErrorSubtle, c.textDanger, c.textDanger.copy(alpha = 0.25f))
        StatusTone.NEUTRAL -> Triple(c.bgNeutralSubtle, c.textSecondary, c.borderSubtle)
    }
    Surface(
        color = bg,
        shape = DsShapes.pill,
        border = BorderStroke(DsSpacing.borderHairline, border),
        modifier = modifier
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 9.dp, vertical = 3.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            if (showDot) {
                Box(
                    modifier = Modifier
                        .size(6.dp)
                        .clip(CircleShape)
                        .background(fg)
                )
            }
            Text(
                text = label,
                style = DsType.labelSm.copy(
                    fontWeight = FontWeight.SemiBold).tnum(),
                color = fg,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
fun CategoryTile(
    label: String,
    badgeBg: Color,
    badgeIconTint: Color = LocalDsColors.current.iconOnCategory,
    icon: QuickIconKind,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val c = LocalDsColors.current
    Box(
        modifier = modifier
            .defaultMinSize(minHeight = 82.dp)
            .pressableScale(
                pressedScale = 0.965f,
                contentDesc = label,
                onClick = onClick
            )
            .liquidGlassCard(shape = DsShapes.card)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 11.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(7.dp)
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(40.dp)
                    .clip(DsShapes.control)
                    .background(badgeBg)
                    .border(
                        width = DsSpacing.borderHairline,
                        color = Color.White.copy(alpha = 0.24f),
                        shape = DsShapes.control
                    )
            ) {
                QuickVectorIcon(kind = icon, tint = badgeIconTint, size = 20.dp, filled = true)
            }
            Text(
                text = label,
                style = DsType.labelMd.copy(fontWeight = FontWeight.Medium),
                color = c.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center
            )
        }
    }
}

@Composable
fun PrimaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    icon: QuickIconKind? = null
) {
    val c = LocalDsColors.current
    val animatorsEnabled = LocalAnimatorsEnabled.current
    val contentColor = if (enabled) c.textOnAction else c.textDisabled

    LiquidGlassButton(
        onClick = onClick,
        enabled = enabled,
        animatorsEnabled = animatorsEnabled,
        shape = DsShapes.pill,
        tint = if (enabled) c.bgActionPrimary else Color.Unspecified,
        surfaceColor = if (enabled) Color.Unspecified else c.bgDisabled.copy(alpha = 0.78f),
        shadowElevation = if (enabled) 10.dp else 0.dp,
        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 12.dp),
        modifier = modifier.defaultMinSize(minHeight = DsSpacing.buttonHeight)
    ) {
        if (icon != null) {
            QuickVectorIcon(
                kind = icon,
                tint = if (enabled) c.iconOnAction else c.textDisabled,
                size = 17.dp,
                filled = true
            )
        }
        Text(
            text = text,
            style = DsType.labelXl.tnum(),
            color = contentColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
fun SecondaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    isDestructive: Boolean = false,
    icon: QuickIconKind? = null
) {
    val c = LocalDsColors.current
    val animatorsEnabled = LocalAnimatorsEnabled.current
    val content = when {
        !enabled -> c.textDisabled
        isDestructive -> c.textDanger
        else -> c.textPrimary
    }

    LiquidGlassButton(
        onClick = onClick,
        enabled = enabled,
        animatorsEnabled = animatorsEnabled,
        shape = Capsule(),
        surfaceColor = when {
            !enabled -> c.bgDisabled.copy(alpha = 0.65f)
            isDestructive -> c.bgErrorSubtle.copy(alpha = 0.85f)
            else -> Color.Unspecified
        },
        shadowElevation = if (enabled) 6.dp else 0.dp,
        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
        modifier = modifier.defaultMinSize(minHeight = DsSpacing.buttonHeight)
    ) {
        if (icon != null) {
            QuickVectorIcon(
                kind = icon,
                tint = content,
                size = 15.dp
            )
        }
        Text(
            text = text,
            style = DsType.labelLg,
            color = content,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
fun EmptyState(
    icon: QuickIconKind,
    title: String,
    message: String,
    actionLabel: String? = null,
    onActionClick: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val c = LocalDsColors.current
    Box(
        modifier = modifier
            .fillMaxWidth()
            .liquidGlassCard(shape = DsShapes.card)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 22.dp, vertical = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Surface(
                color = c.bgAccentSubtle,
                shape = CircleShape,
                modifier = Modifier.size(46.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    QuickVectorIcon(kind = icon, tint = c.iconAccent, size = 21.dp)
                }
            }
            Text(
                text = title,
                style = DsType.titleMd,
                color = c.textPrimary,
                textAlign = TextAlign.Center
            )
            Text(
                text = message,
                style = DsType.bodyMd,
                color = c.textSecondary,
                textAlign = TextAlign.Center
            )
            if (actionLabel != null && onActionClick != null) {
                Spacer(modifier = Modifier.height(4.dp))
                SecondaryButton(text = actionLabel, onClick = onActionClick)
            }
        }
    }
}

@Immutable
data class SegmentOption<T>(
    val value: T,
    val label: String,
    val icon: QuickIconKind? = null
)

@Composable
fun <T> AnimatedSegmentedControl(
    options: List<SegmentOption<T>>,
    selectedValue: T,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier
) {
    val c = LocalDsColors.current
    val isDark = LocalIsDarkTheme.current
    val animatorsEnabled = LocalAnimatorsEnabled.current
    val count = options.size.coerceAtLeast(1)
    val selectedIdx = options.indexOfFirst { it.value == selectedValue }.coerceAtLeast(0)
    val containerColor = c.surfaceContainer.copy(alpha = if (isDark) 0.52f else 0.46f)
    val accentColor = if (isDark) Color.White else c.textAccent

    LiquidGlassSlidingTabs(
        selectedIndex = selectedIdx,
        itemCount = count,
        onSelectIndex = { idx ->
            options.getOrNull(idx)?.let { onSelect(it.value) }
        },
        barHeight = 48.dp,
        lensHeight = 40.dp,
        innerPadding = 4.dp,
        accentColor = accentColor,
        containerColor = containerColor,
        animatorsEnabled = animatorsEnabled,
        recessed = true,
        modifier = modifier.fillMaxWidth()
    ) {
        options.forEach { option ->
            val isSelected = option.value == selectedValue
            val labelColor by animateColorAsState(
                targetValue = if (isSelected) accentColor else c.textSecondary,
                animationSpec = tween(durationMillis = if (animatorsEnabled) DsMotion.DurationFastMs else 0),
                label = "segmentLabelColor"
            )
            Row(
                modifier = Modifier
                    .weight(1f)
                    .defaultMinSize(minHeight = 40.dp)
                    .clip(Capsule())
                    .semantics {
                        role = Role.RadioButton
                        selected = isSelected
                    }
                    .clickable(
                        interactionSource = null,
                        indication = null,
                        role = Role.RadioButton
                    ) { onSelect(option.value) }
                    .padding(horizontal = 6.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center
            ) {
                if (option.icon != null) {
                    QuickVectorIcon(kind = option.icon, tint = labelColor, size = 14.dp, filled = isSelected)
                    Spacer(modifier = Modifier.width(6.dp))
                }
                Text(
                    text = option.label,
                    style = DsType.labelLg.copy(
                        fontSize = 12.5.sp,
                        fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium
                    ),
                    color = labelColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

// ============================================================================
// Active Transfer Card — Compact Transfer Bridge + Collapsible Bar
// ============================================================================
private fun deviceNodeIcon(deviceName: String): QuickIconKind {
    val lower = deviceName.lowercase()
    return if (lower.contains("mac") ||
        lower.contains("pc") ||
        lower.contains("desktop") ||
        lower.contains("book") ||
        lower.contains("windows") ||
        lower.contains("linux")
    ) {
        QuickIconKind.DEVICE_LAPTOP
    } else {
        QuickIconKind.DEVICE_PHONE
    }
}

@Composable
private fun TransferBridgeNode(
    name: String,
    isActive: Boolean,
    motionOn: Boolean,
    pulsePhaseProvider: () -> Float,
    accentColor: Color
) {
    val c = LocalDsColors.current
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(2.dp),
        modifier = Modifier.width(62.dp)
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.size(34.dp)
        ) {
            if (motionOn && isActive) {
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .graphicsLayer {
                            val pulseWave = sin(pulsePhaseProvider() * PI).toFloat().coerceIn(0f, 1f)
                            val s = 1f + 0.16f * pulseWave
                            scaleX = s
                            scaleY = s
                            alpha = (1f - pulseWave) * 0.35f
                        }
                        .border(1.5.dp, accentColor, DsShapes.control)
                )
            }
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(34.dp)
                    .graphicsLayer {
                        if (motionOn && isActive) {
                            val pulseWave = sin(pulsePhaseProvider() * PI).toFloat().coerceIn(0f, 1f)
                            val s = 1f + 0.04f * pulseWave
                            scaleX = s
                            scaleY = s
                        }
                    }
                    .clip(DsShapes.control)
                    .background(if (isActive) c.bgAccentSubtle else c.surfaceSunken)
                    .border(
                        width = DsSpacing.borderHairline,
                        color = if (isActive) c.borderAccent.copy(alpha = 0.5f) else c.borderSubtle,
                        shape = DsShapes.control
                    )
            ) {
                QuickVectorIcon(
                    kind = deviceNodeIcon(name),
                    tint = if (isActive) c.iconAccent else c.iconSubtle,
                    size = 17.dp
                )
            }
        }
        Text(
            text = name,
            style = DsType.labelSm.copy(fontSize = 11.sp),
            color = c.textSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center
        )
    }
}

@Composable
fun LiveConnectionBridgeCard(
    localDeviceName: String,
    progress: TransferProgress,
    onCancel: () -> Unit,
    expanded: Boolean = true,
    horizontalPadding: Dp = DsSpacing.screenHorizontalCompact,
    onToggleExpanded: (() -> Unit)? = null
) {
    val c = LocalDsColors.current
    val isDark = LocalIsDarkTheme.current
    val animatorsEnabled = LocalAnimatorsEnabled.current
    val isWindowFocused = LocalWindowInfo.current.isWindowFocused
    val motionOn = animatorsEnabled && isWindowFocused

    val peerDisplay = progress.peerName.ifEmpty { "Nearby Peer" }
    val targetFraction = (progress.percent / 100f).coerceIn(0f, 1f)
    val progressRangeInfo = if (progress.isConnecting) {
        ProgressBarRangeInfo.Indeterminate
    } else {
        ProgressBarRangeInfo(progress.percent.coerceIn(0, 100) / 100f, 0f..1f)
    }
    val animatedFractionState: State<Float>? = if (animatorsEnabled) {
        animateFloatAsState(
            targetValue = targetFraction,
            animationSpec = tween(DsMotion.DurationProgressMs, easing = DsMotion.EaseOut),
            label = "transferPct"
        )
    } else {
        null
    }

    val entrance = remember { Animatable(if (animatorsEnabled) 0f else 1f) }
    LaunchedEffect(animatorsEnabled) {
        if (animatorsEnabled) {
            entrance.animateTo(1f, tween(durationMillis = 240, easing = DsMotion.EaseOut))
        } else {
            entrance.snapTo(1f)
        }
    }

    val isFinalizing = !progress.isConnecting && (
        progress.phase.contains("Finalizing", ignoreCase = true) ||
            progress.phase.contains("Saving", ignoreCase = true) ||
            (progress.percent >= 99 && progress.speedBytesPerSec <= 0L)
        )

    val streamActive = motionOn && (progress.isConnecting || (expanded && !isFinalizing))
    val bridgePhaseState = if (streamActive) {
        val transition = rememberInfiniteTransition(label = "bridgeStream")
        transition.animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 1600, easing = LinearEasing),
                repeatMode = RepeatMode.Restart
            ),
            label = "bridgePhase"
        )
    } else {
        null
    }

    val statusText = when {
        progress.isConnecting -> "Connecting"
        isFinalizing -> "Finalizing"
        progress.isSending -> "Sending"
        else -> "Receiving"
    }
    val itemCategory = classifyFileCategoryShared(progress.label)
    val categoryIcon = when {
        progress.fileCount > 1 -> QuickIconKind.FOLDER
        itemCategory == "Image" -> QuickIconKind.IMAGE
        itemCategory == "Video" -> QuickIconKind.VIDEO
        itemCategory == "Doc" -> QuickIconKind.DOC
        itemCategory == "Audio" -> QuickIconKind.AUDIO
        itemCategory == "Link" -> QuickIconKind.LINK
        progress.isSending -> QuickIconKind.UPLOAD
        else -> QuickIconKind.DOWNLOAD
    }
    val accentDotColor = if (isFinalizing) c.bgSuccessBold else c.bgActionPrimary
    val statusTextColor = if (isFinalizing) c.textSuccess else c.textAccent
    val senderName = if (progress.isSending) localDeviceName else peerDisplay
    val receiverName = if (progress.isSending) peerDisplay else localDeviceName

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = horizontalPadding, vertical = DsSpacing.space1)
            .graphicsLayer {
                val p = if (animatorsEnabled) entrance.value else 1f
                alpha = p
                val s = lerp(0.97f, 1f, p)
                scaleX = s
                scaleY = s
            }
            .liquidGlassCard(
                shape = DsShapes.feature,
                borderColor = c.borderAccent.copy(alpha = 0.55f),
                borderWidth = 1.dp
            )
            .let { mod ->
                if (animatorsEnabled) mod.animateContentSize(DsMotion.springLayout()) else mod
            }
    ) {
        if (!expanded) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .semantics { progressBarRangeInfo = progressRangeInfo },
                    contentAlignment = Alignment.Center
                ) {
                    val trackColor = c.bgAccentSubtle
                    val activeColor = accentDotColor
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        val strokeW = 3.5.dp.toPx()
                        val inset = strokeW / 2f
                        val arcSize = Size(size.width - inset * 2, size.height - inset * 2)
                        drawArc(
                            color = trackColor,
                            startAngle = 0f,
                            sweepAngle = 360f,
                            useCenter = false,
                            topLeft = Offset(inset, inset),
                            size = arcSize,
                            style = Stroke(width = strokeW, cap = StrokeCap.Round)
                        )
                        val startAngle = if (progress.isConnecting) -90f + (bridgePhaseState?.value ?: 0.5f) * 360f else -90f
                        val sweep = if (progress.isConnecting) 96f else (animatedFractionState?.value ?: targetFraction) * 360f
                        drawArc(
                            color = activeColor,
                            startAngle = startAngle,
                            sweepAngle = sweep,
                            useCenter = false,
                            topLeft = Offset(inset, inset),
                            size = arcSize,
                            style = Stroke(width = strokeW, cap = StrokeCap.Round)
                        )
                    }
                    Text(
                        text = if (progress.isConnecting) "…" else "${progress.percent}%",
                        style = DsType.labelSm.copy(
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold).tnum(),
                        color = c.textPrimary
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = middleTruncateShared(progress.label, 28),
                        style = DsType.titleSm,
                        color = c.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.semantics { contentDescription = progress.label }
                    )
                    val speedPart = if (progress.speedBytesPerSec > 0L) " · ${formatSpeedShared(progress.speedBytesPerSec)}" else ""
                    Text(
                        text = "$statusText · $peerDisplay$speedPart",
                        style = DsType.bodySm.tnum(),
                        color = c.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                if (!progress.verificationCode.isNullOrBlank()) {
                    StatusChip(
                        label = "PIN ${progress.verificationCode}",
                        tone = StatusTone.SUCCESS,
                        showDot = false
                    )
                }
                if (onToggleExpanded != null) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .size(DsSpacing.touchTarget)
                            .clip(CircleShape)
                            .pressableScale(
                                pressedScale = 0.94f,
                                contentDesc = "Expand transfer details",
                                onClick = onToggleExpanded
                            )
                            .semantics { stateDescription = "Collapsed" }
                    ) {
                        QuickVectorIcon(kind = QuickIconKind.CHEVRON_DOWN, tint = c.iconDefault, size = 16.dp)
                    }
                }
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(DsSpacing.touchTarget)
                        .clip(CircleShape)
                        .pressableScale(
                            pressedScale = 0.92f,
                            contentDesc = "Cancel active transfer",
                            onClick = onCancel
                        )
                ) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .size(32.dp)
                            .clip(CircleShape)
                            .background(c.bgErrorSubtle)
                    ) {
                        QuickVectorIcon(kind = QuickIconKind.CLOSE, tint = c.textDanger, size = 14.dp)
                    }
                }
            }
        } else {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                // Row 1: Compact Header (pulsing dot + status + filename + file-count chip + % + collapse + cancel)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(7.dp)
                ) {
                    Box(contentAlignment = Alignment.Center, modifier = Modifier.size(14.dp)) {
                        if (streamActive) {
                            Box(
                                modifier = Modifier
                                    .size(12.dp)
                                    .graphicsLayer {
                                        val dotWave = sin((bridgePhaseState?.value ?: 0.5f) * PI).toFloat().coerceIn(0f, 1f)
                                        val s = 0.7f + 0.6f * dotWave
                                        scaleX = s
                                        scaleY = s
                                        alpha = (1f - dotWave) * 0.45f
                                    }
                                    .clip(CircleShape)
                                    .background(accentDotColor)
                            )
                        }
                        Box(
                            modifier = Modifier
                                .size(7.dp)
                                .clip(CircleShape)
                                .background(accentDotColor)
                        )
                    }
                    Text(
                        text = statusText,
                        style = DsType.labelMd.copy(fontWeight = FontWeight.Bold),
                        color = statusTextColor,
                        maxLines = 1,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
                    )
                    Text(
                        text = middleTruncateShared(progress.label, 28),
                        style = DsType.titleSm.copy(fontWeight = FontWeight.SemiBold),
                        color = c.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .weight(1f)
                            .semantics { contentDescription = progress.label }
                    )
                    if (progress.fileCount > 1) {
                        Surface(
                            color = c.bgAccentSubtle,
                            shape = DsShapes.pill
                        ) {
                            Text(
                                text = "${progress.fileCount} files",
                                style = DsType.labelSm.copy(
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.SemiBold).tnum(),
                                color = c.textAccent,
                                modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
                            )
                        }
                    }
                    Text(
                        text = if (progress.isConnecting) "Link" else "${progress.percent}%",
                        style = DsType.titleSm.copy(
                            fontWeight = FontWeight.Bold).tnum(),
                        color = c.textPrimary
                    )
                    if (onToggleExpanded != null) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .size(DsSpacing.touchTarget)
                                .clip(CircleShape)
                                .pressableScale(
                                    pressedScale = 0.94f,
                                    contentDesc = "Collapse transfer details",
                                    onClick = onToggleExpanded
                                )
                                .semantics { stateDescription = "Expanded" }
                        ) {
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .size(30.dp)
                                    .clip(CircleShape)
                                    .background(if (isDark) Color.White.copy(alpha = 0.09f) else Color.Black.copy(alpha = 0.05f))
                            ) {
                                QuickVectorIcon(kind = QuickIconKind.CHEVRON_UP, tint = c.iconDefault, size = 14.dp)
                            }
                        }
                    }
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .size(DsSpacing.touchTarget)
                            .clip(CircleShape)
                            .pressableScale(
                                pressedScale = 0.92f,
                                contentDesc = "Cancel active transfer",
                                onClick = onCancel
                            )
                    ) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .size(32.dp)
                                .clip(CircleShape)
                                .background(c.bgErrorSubtle)
                                .border(DsSpacing.borderHairline, c.textDanger.copy(alpha = 0.25f), CircleShape)
                        ) {
                            QuickVectorIcon(kind = QuickIconKind.CLOSE, tint = c.textDanger, size = 13.dp)
                        }
                    }
                }

                // Row 2: Transfer Bridge (Sender Node <-> Stream Track + Gliding Tile <-> Receiver Node)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    TransferBridgeNode(
                        name = senderName,
                        isActive = progress.isSending || progress.isConnecting,
                        motionOn = streamActive,
                        pulsePhaseProvider = { bridgePhaseState?.value ?: 0.5f },
                        accentColor = accentDotColor
                    )

                    val tileSize = 26.dp
                    val tileSizePx = with(LocalDensity.current) { tileSize.toPx() }
                    val trackWidthState = remember { mutableIntStateOf(0) }
                    val trackBgColor = c.bgAccentSubtle
                    val trackTeal = c.catTeal
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .height(38.dp)
                            .onSizeChanged { trackWidthState.intValue = it.width },
                        contentAlignment = Alignment.CenterStart
                    ) {
                        Spacer(
                            modifier = Modifier
                                .fillMaxSize()
                                .drawWithCache {
                                    val railY = size.height * 0.55f
                                    val railStroke = 4.dp.toPx()
                                    val beamBrush = Brush.horizontalGradient(
                                        colors = listOf(
                                            accentDotColor.copy(alpha = 0.30f),
                                            accentDotColor,
                                            trackTeal
                                        )
                                    )
                                    val haloColor = accentDotColor.copy(alpha = 0.22f)
                                    val haloRadius = 15.dp.toPx()
                                    val arcLiftPx = 5.dp.toPx()
                                    onDrawBehind {
                                        val t = bridgePhaseState?.value ?: 0.5f
                                        val travelPx = (size.width - tileSizePx).coerceAtLeast(0f)
                                        val activeBeamFrac = if (progress.isConnecting) {
                                            (0.25f + 0.65f * t).coerceIn(0f, 1f)
                                        } else {
                                            (animatedFractionState?.value ?: targetFraction).coerceAtLeast(0.08f)
                                        }
                                        drawLine(
                                            color = trackBgColor,
                                            start = Offset(0f, railY),
                                            end = Offset(size.width, railY),
                                            strokeWidth = railStroke,
                                            cap = StrokeCap.Round
                                        )
                                        val beamEnd = (size.width * activeBeamFrac).coerceIn(railStroke, size.width)
                                        drawLine(
                                            brush = beamBrush,
                                            start = Offset(0f, railY),
                                            end = Offset(beamEnd, railY),
                                            strokeWidth = railStroke,
                                            cap = StrokeCap.Round
                                        )
                                        if (streamActive) {
                                            val packetCenterX = t * travelPx + tileSizePx / 2f
                                            val arcLift = (sin(t * PI) * arcLiftPx).toFloat()
                                            drawCircle(
                                                color = haloColor,
                                                radius = haloRadius,
                                                center = Offset(packetCenterX, railY - arcLift)
                                            )
                                        }
                                    }
                                }
                        )

                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .size(tileSize)
                                .graphicsLayer {
                                    val t = bridgePhaseState?.value ?: 0.5f
                                    val travelPx = (trackWidthState.intValue.toFloat() - tileSizePx).coerceAtLeast(0f)
                                    translationX = t * travelPx
                                    translationY = if (streamActive) (-sin(t * PI) * 5.dp.toPx()).toFloat() else 0f
                                }
                                .clip(RoundedCornerShape(8.dp))
                                .background(
                                    Brush.linearGradient(
                                        listOf(accentDotColor, c.catTeal.copy(alpha = 0.90f))
                                    )
                                )
                                .border(
                                    width = 0.75.dp,
                                    color = Color.White.copy(alpha = 0.45f),
                                    shape = RoundedCornerShape(8.dp)
                                )
                        ) {
                            QuickVectorIcon(
                                kind = categoryIcon,
                                tint = Color.White,
                                size = 14.dp,
                                filled = true
                            )
                        }
                    }

                    TransferBridgeNode(
                        name = receiverName,
                        isActive = !progress.isSending || isFinalizing,
                        motionOn = streamActive,
                        pulsePhaseProvider = { ((bridgePhaseState?.value ?: 0.5f) + 0.5f) % 1f },
                        accentColor = accentDotColor
                    )
                }

                // Row 3: Smooth Progress Bar + Tabular Stats
                Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(5.dp)
                            .clip(CircleShape)
                            .background(c.bgAccentSubtle)
                            .semantics { progressBarRangeInfo = progressRangeInfo }
                    ) {
                        val barTeal = c.catTeal
                        Spacer(
                            modifier = Modifier
                                .fillMaxSize()
                                .drawWithCache {
                                    val indeterminateBrush = Brush.horizontalGradient(
                                        listOf(accentDotColor.copy(alpha = 0.4f), accentDotColor, barTeal)
                                    )
                                    val determinateBrush = Brush.horizontalGradient(
                                        listOf(accentDotColor, barTeal)
                                    )
                                    onDrawBehind {
                                        if (progress.isConnecting) {
                                            val segWidth = size.width * 0.34f
                                            val phase = bridgePhaseState?.value ?: 0.5f
                                            val startX = if (streamActive) {
                                                lerp(-segWidth * 0.4f, size.width - segWidth * 0.6f, phase)
                                            } else {
                                                (size.width - segWidth) * 0.5f
                                            }
                                            drawRoundRect(
                                                brush = indeterminateBrush,
                                                topLeft = Offset(startX.coerceAtLeast(0f), 0f),
                                                size = Size(segWidth.coerceAtMost(size.width), size.height)
                                            )
                                        } else {
                                            val frac = animatedFractionState?.value ?: targetFraction
                                            if (frac > 0f) {
                                                drawRect(
                                                    brush = determinateBrush,
                                                    size = Size((size.width * frac).coerceIn(0f, size.width), size.height)
                                                )
                                            }
                                        }
                                    }
                                }
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        val bytesSummary = if (progress.totalBytes > 0L) {
                            "${formatBytesShared(progress.doneBytes)} / ${formatBytesShared(progress.totalBytes)}"
                        } else {
                            "Preparing transfer…"
                        }
                        Text(
                            text = bytesSummary,
                            style = DsType.labelSm.tnum(),
                            color = c.textSecondary,
                            maxLines = 1
                        )
                        val rightStat = if (!progress.isConnecting && progress.speedBytesPerSec > 0L) {
                            val etaSuffix = formatDurationShared(progress.etaSeconds)
                                .takeIf { it.isNotEmpty() }
                                ?.let { " · $it left" }
                                .orEmpty()
                            "${formatSpeedShared(progress.speedBytesPerSec)}$etaSuffix"
                        } else {
                            progress.phase.ifEmpty {
                                when {
                                    progress.isConnecting -> "Handshake…"
                                    isFinalizing -> "Finalizing…"
                                    else -> "Syncing…"
                                }
                            }
                        }
                        Text(
                            text = rightStat,
                            style = DsType.labelSm.copy(
                                fontWeight = FontWeight.SemiBold).tnum(),
                            color = statusTextColor,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                if (!progress.verificationCode.isNullOrBlank()) {
                    Surface(
                        color = c.bgSuccessSubtle,
                        shape = DsShapes.control,
                        border = BorderStroke(DsSpacing.borderHairline, c.bgSuccessBold.copy(alpha = 0.35f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 9.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(2.dp)
                            ) {
                                Text(
                                    text = "Quick Share PIN",
                                    style = DsType.labelMd.copy(fontWeight = FontWeight.SemiBold),
                                    color = c.textSuccess
                                )
                                Text(
                                    text = progress.verificationHint?.takeIf { it.isNotBlank() }
                                        ?: "Verify this 4-digit PIN matches $peerDisplay",
                                    style = DsType.labelSm,
                                    color = c.textSecondary,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            Surface(
                                color = c.surfaceOverlay,
                                shape = DsShapes.inner,
                                border = BorderStroke(DsSpacing.borderHairline, c.bgSuccessBold.copy(alpha = 0.30f))
                            ) {
                                Text(
                                    text = progress.verificationCode,
                                    color = c.textPrimary,
                                    fontFamily = FontFamily.Monospace,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 20.sp,
                                    lineHeight = 24.sp,
                                    letterSpacing = 0.14.em,
                                    style = DsType.titleMd.tnum(),
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun StorageOverviewCard(storageState: StorageState) {
    val c = LocalDsColors.current
    val animatorsEnabled = LocalAnimatorsEnabled.current
    val storage = when (storageState) {
        is StorageState.Available -> storageState.breakdown
        StorageState.Loading -> return
        StorageState.Unavailable -> {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .liquidGlassCard(shape = DsShapes.card)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(DsSpacing.cardPadding),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "Storage",
                        style = DsType.titleSm,
                        color = c.textPrimary
                    )
                    Text(
                        text = GlideDropStrings.STORAGE_UNAVAILABLE,
                        style = DsType.bodySm,
                        color = c.textSecondary
                    )
                }
            }
            return
        }
    }

    val rawUsedRatio = (storage.usedBytes.toFloat() / storage.totalBytes.coerceAtLeast(1L).toFloat()).coerceIn(0f, 1f)
    val animatedUsedRatioState: State<Float>? = if (animatorsEnabled) {
        animateFloatAsState(
            targetValue = rawUsedRatio,
            animationSpec = tween(durationMillis = 280, easing = DsMotion.EaseOut),
            label = "storageArc"
        )
    } else {
        null
    }

    val usedPct = (rawUsedRatio * 100f).toInt().coerceIn(0, 100)
    val usedGb = storage.usedBytes.toDouble() / (1024.0 * 1024.0 * 1024.0)
    val freeGb = storage.freeBytes.toDouble() / (1024.0 * 1024.0 * 1024.0)
    val totalGb = storage.totalBytes.toDouble() / (1024.0 * 1024.0 * 1024.0)

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .liquidGlassCard(shape = DsShapes.card)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = DsSpacing.cardPadding, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(DsSpacing.space3)
        ) {
            Box(
                modifier = Modifier.size(58.dp),
                contentAlignment = Alignment.Center
            ) {
                val trackColor = c.surfaceSunken
                val primaryRing = c.bgActionPrimary
                val freeRing = c.bgSuccessBold
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val usedRatio = animatedUsedRatioState?.value ?: rawUsedRatio
                    val strokeW = 6.5.dp.toPx()
                    val inset = strokeW / 2f + 2f
                    val arcSize = Size(size.width - inset * 2, size.height - inset * 2)
                    drawArc(
                        color = trackColor,
                        startAngle = 0f,
                        sweepAngle = 360f,
                        useCenter = false,
                        topLeft = Offset(inset, inset),
                        size = arcSize,
                        style = Stroke(width = strokeW, cap = StrokeCap.Round)
                    )
                    if (usedRatio > 0f) {
                        drawArc(
                            color = primaryRing,
                            startAngle = -90f,
                            sweepAngle = usedRatio * 360f,
                            useCenter = false,
                            topLeft = Offset(inset, inset),
                            size = arcSize,
                            style = Stroke(width = strokeW, cap = StrokeCap.Round)
                        )
                    }
                    val remaining = (1f - usedRatio).coerceIn(0f, 1f)
                    if (remaining > 0.04f) {
                        drawArc(
                            color = freeRing,
                            startAngle = -90f + usedRatio * 360f + 10f,
                            sweepAngle = (remaining * 360f - 20f).coerceAtLeast(0f),
                            useCenter = false,
                            topLeft = Offset(inset, inset),
                            size = arcSize,
                            style = Stroke(width = strokeW, cap = StrokeCap.Round)
                        )
                    }
                }
                Text(
                    text = "$usedPct%",
                    style = DsType.labelMd.copy(fontWeight = FontWeight.Bold).tnum(),
                    color = c.textPrimary
                )
            }

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(3.dp)
            ) {
                Text(
                    text = "${formatGigabytes1Decimal(freeGb)} free of ${formatGigabytes0Decimal(totalGb)}",
                    style = DsType.titleSm.tnum(),
                    color = c.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    StorageLegendDot(
                        color = c.bgActionPrimary,
                        label = "Used ${formatGigabytes1Decimal(usedGb)}"
                    )
                    StorageLegendDot(
                        color = c.bgSuccessBold,
                        label = "Available ${formatGigabytes1Decimal(freeGb)}"
                    )
                }
            }
        }
    }
}

@Composable
fun StorageLegendDot(color: Color, label: String) {
    val c = LocalDsColors.current
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Box(
            modifier = Modifier
                .size(7.dp)
                .clip(CircleShape)
                .background(color)
        )
        Text(
            text = label,
            style = DsType.bodySm.tnum(),
            color = c.textSecondary,
            maxLines = 1
        )
    }
}

@Composable
fun FilterChipPill(
    label: String,
    selected: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val c = LocalDsColors.current
    val isDark = LocalIsDarkTheme.current
    val animatorsEnabled = LocalAnimatorsEnabled.current
    var isFocused by remember { mutableStateOf(false) }
    val content by animateColorAsState(
        targetValue = if (selected) c.textOnAction else c.textPrimary,
        animationSpec = tween(durationMillis = if (animatorsEnabled) DsMotion.DurationFastMs else 0),
        label = "chipContent"
    )
    val bgColor = if (selected) {
        c.bgActionPrimary
    } else if (isDark) {
        c.surfaceRaised.copy(alpha = 0.78f)
    } else {
        Color.White.copy(alpha = 0.82f)
    }
    val borderColor = if (selected) c.bgActionPrimary else c.borderDefault
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .defaultMinSize(minWidth = DsSpacing.touchTarget, minHeight = DsSpacing.touchTarget)
            .outerFocusRing(visible = isFocused, color = c.borderAccent, shape = DsShapes.pill)
            .clip(Capsule())
            .background(bgColor)
            .border(
                width = DsSpacing.borderHairline,
                color = borderColor,
                shape = Capsule()
            )
            .onFocusChanged { isFocused = it.isFocused }
            .semantics { this.selected = selected }
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 13.dp, vertical = 8.dp)
    ) {
        Text(
            text = label,
            style = DsType.labelMd.copy(
                fontWeight = FontWeight.SemiBold).tnum(),
            color = content,
            maxLines = 1
        )
    }
}

@Composable
fun RadioReadinessCard(
    btEnabled: Boolean,
    permsGranted: Boolean,
    onEnableBluetooth: () -> Unit,
    onEnableWifi: () -> Unit,
    onGrantPerms: () -> Unit,
    horizontalPadding: Dp = DsSpacing.screenHorizontalCompact
) {
    val c = LocalDsColors.current
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = horizontalPadding, vertical = 6.dp)
            .liquidGlassCard(
                shape = DsShapes.card,
                tintColor = c.bgWarningSubtle.copy(alpha = 0.96f),
                borderColor = c.borderWarning.copy(alpha = 0.45f),
                preserveAlpha = true
            )
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            QuickVectorIcon(kind = QuickIconKind.WARNING, tint = c.textWarning, size = 18.dp)
            Text(
                text = when {
                    !permsGranted -> "Bluetooth and Nearby Wi-Fi permissions are required"
                    !btEnabled -> "Bluetooth is off"
                    else -> "Wi-Fi is off (needed for Quick Share, Same Wi-Fi, & P2P)"
                },
                style = DsType.labelMd.copy(fontWeight = FontWeight.Medium),
                color = c.textWarning,
                modifier = Modifier.weight(1f)
            )
            val readinessActionLabel = when {
                !permsGranted -> "Grant"
                !btEnabled -> "Turn On"
                else -> "Enable"
            }
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .defaultMinSize(minWidth = DsSpacing.touchTarget, minHeight = DsSpacing.touchTarget)
                    .clip(RoundedCornerShape(10.dp))
                    .clickable(role = Role.Button) {
                        when {
                            !permsGranted -> onGrantPerms()
                            !btEnabled -> onEnableBluetooth()
                            else -> onEnableWifi()
                        }
                    }
                    .padding(horizontal = 10.dp)
            ) {
                Text(
                    text = readinessActionLabel,
                    style = DsType.labelMd.copy(fontWeight = FontWeight.Bold),
                    color = c.textAccent
                )
            }
        }
    }
}

@Composable
fun SignalStrengthBars(rssi: Int) {
    val c = LocalDsColors.current
    val activeBars = when {
        rssi >= -58 -> 4
        rssi >= -68 -> 3
        rssi >= -78 -> 2
        else -> 1
    }
    Row(
        verticalAlignment = Alignment.Bottom,
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        modifier = Modifier.height(16.dp)
    ) {
        for (i in 1..4) {
            Box(
                modifier = Modifier
                    .width(3.dp)
                    .height((4 * i).dp)
                    .clip(RoundedCornerShape(1.5.dp))
                    .background(if (i <= activeBars) c.bgSuccessBold else c.borderDefault)
            )
        }
    }
}

// ============================================================================
// Adaptive Liquid Glass Navigation Chrome (Floating Bottom Capsule, Rail, Sidebar)
// ============================================================================
@Composable
fun QuickShareBottomBar(
    activeTab: Int,
    stagedCount: Int,
    peerCount: Int,
    historyCount: Int,
    onSelectTab: (Int) -> Unit
) {
    val c = LocalDsColors.current
    val isDark = LocalIsDarkTheme.current
    val animatorsEnabled = LocalAnimatorsEnabled.current
    val safeTab = activeTab.coerceIn(0, GlideTab.COUNT - 1)
    val accentColor = if (isDark) Color.White else c.textAccent
    val containerColor = c.glassChromeSurface.copy(alpha = if (isDark) 0.72f else 0.78f)

    LiquidGlassSlidingTabs(
        selectedIndex = safeTab,
        itemCount = GlideTab.COUNT,
        onSelectIndex = onSelectTab,
        barHeight = 68.dp,
        lensHeight = 58.dp,
        innerPadding = 5.dp,
        accentColor = accentColor,
        containerColor = containerColor,
        animatorsEnabled = animatorsEnabled,
        modifier = Modifier
            .widthIn(max = 520.dp)
            .fillMaxWidth()
            .selectableGroup()
    ) {
        BottomNavTabItem(
            label = "Send",
            icon = QuickIconKind.SEND,
            badge = if (stagedCount > 0) stagedCount.toString() else null,
            selected = safeTab == GlideTab.SEND,
            onClick = { onSelectTab(GlideTab.SEND) },
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight()
        )
        BottomNavTabItem(
            label = "Files",
            icon = QuickIconKind.FOLDER,
            badge = null,
            selected = safeTab == GlideTab.FILES,
            onClick = { onSelectTab(GlideTab.FILES) },
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight()
        )
        BottomNavTabItem(
            label = "Receive",
            icon = QuickIconKind.RECEIVE,
            badge = if (peerCount > 0) peerCount.toString() else null,
            selected = safeTab == GlideTab.RECEIVE,
            onClick = { onSelectTab(GlideTab.RECEIVE) },
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight()
        )
        BottomNavTabItem(
            label = "History",
            icon = QuickIconKind.HISTORY,
            badge = if (historyCount > 0) historyCount.coerceAtMost(99).toString() else null,
            selected = safeTab == GlideTab.HISTORY,
            onClick = { onSelectTab(GlideTab.HISTORY) },
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight()
        )
        BottomNavTabItem(
            label = "Settings",
            icon = QuickIconKind.SETTINGS,
            badge = null,
            selected = safeTab == GlideTab.SETTINGS,
            onClick = { onSelectTab(GlideTab.SETTINGS) },
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight()
        )
    }
}

@Composable
fun BottomNavTabItem(
    label: String,
    icon: QuickIconKind,
    badge: String?,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    showPillBackground: Boolean = false,
    usePressScale: Boolean = showPillBackground
) {
    val c = LocalDsColors.current
    val isDark = LocalIsDarkTheme.current
    val animatorsEnabled = LocalAnimatorsEnabled.current
    val isAccentPass = LocalSlidingTabAccentPass.current
    val deferBadgeToOverlay = LocalSlidingTabDeferBadgeToOverlay.current
    val isBadgeOverlayPass = LocalSlidingTabBadgeOverlayPass.current
    val activeTint = if (isDark) Color.White else c.textAccent
    val inactiveTint = c.textSecondary

    val targetIconColor = if (selected) activeTint else inactiveTint
    val targetPillColor = if (showPillBackground && selected && !isAccentPass && !isBadgeOverlayPass) {
        c.bgAccentSubtle
    } else {
        Color.Transparent
    }
    val isOverlayOnlyPass = isAccentPass || isBadgeOverlayPass
    val iconColor = if (animatorsEnabled && !isOverlayOnlyPass) {
        val animated by animateColorAsState(
            targetValue = targetIconColor,
            animationSpec = tween(durationMillis = DsMotion.DurationFastMs),
            label = "navIcon"
        )
        animated
    } else {
        targetIconColor
    }
    val pillColor = if (animatorsEnabled && showPillBackground && !isOverlayOnlyPass) {
        val animated by animateColorAsState(
            targetValue = targetPillColor,
            animationSpec = tween(durationMillis = DsMotion.DurationFastMs),
            label = "railNavPill"
        )
        animated
    } else {
        targetPillColor
    }

    val tapModifier = when {
        isAccentPass || isBadgeOverlayPass -> Modifier
        usePressScale -> Modifier.pressableScale(role = Role.Tab, onClick = onClick)
        else -> Modifier.clickable(
            interactionSource = null,
            indication = null,
            role = Role.Tab,
            onClick = onClick
        )
    }
    val semModifier = if (isAccentPass || isBadgeOverlayPass) {
        Modifier
    } else {
        Modifier.semantics { this.selected = selected }
    }
    val ringColor = c.scrimBadgeRing
    val contentAlpha = if (isBadgeOverlayPass) 0f else 1f
    val showBadgeHere = badge != null && !isAccentPass && (!deferBadgeToOverlay || isBadgeOverlayPass)

    Column(
        modifier = modifier
            .defaultMinSize(minHeight = DsSpacing.touchTarget)
            .clip(CircleShape)
            .then(semModifier)
            .then(tapModifier)
            .background(pillColor)
            .padding(vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.size(width = 46.dp, height = 28.dp)
        ) {
            Box(modifier = Modifier.alpha(contentAlpha)) {
                QuickVectorIcon(kind = icon, tint = iconColor, size = 21.dp, filled = selected)
            }
            androidx.compose.animation.AnimatedVisibility(
                visible = showBadgeHere,
                enter = if (animatorsEnabled) {
                    fadeIn(tween(120)) + scaleIn(initialScale = 0.95f, animationSpec = tween(120))
                } else {
                    EnterTransition.None
                },
                exit = if (animatorsEnabled) {
                    fadeOut(tween(100)) + scaleOut(targetScale = 0.95f, animationSpec = tween(100))
                } else {
                    ExitTransition.None
                },
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .offset(x = 2.dp, y = (-2).dp)
            ) {
                Surface(
                    color = c.bgActionPrimary,
                    shape = CircleShape,
                    border = BorderStroke(1.5.dp, ringColor),
                    modifier = Modifier.defaultMinSize(minWidth = 17.dp, minHeight = 17.dp)
                ) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp)
                    ) {
                        Text(
                            text = badge.orEmpty(),
                            style = DsType.labelSm.copy(
                                fontSize = 11.sp,
                                lineHeight = 13.sp,
                                fontWeight = FontWeight.Bold).tnum(),
                            color = Color.White,
                            textAlign = TextAlign.Center
                        )
                    }
                }
            }
        }
        Text(
            text = label,
            style = DsType.labelMd.copy(
                fontSize = 11.sp,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium
            ),
            color = iconColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.alpha(contentAlpha)
        )
    }
}

@Composable
fun MediumNavigationRail(
    activeTab: Int,
    isDark: Boolean,
    stagedCount: Int,
    peerCount: Int,
    historyCount: Int,
    onSelectTab: (Int) -> Unit,
    onToggleTheme: () -> Unit,
    onRescanClick: () -> Unit,
    onScanQrClick: (() -> Unit)? = null
) {
    val c = LocalDsColors.current
    Box(
        modifier = Modifier
            .padding(start = 10.dp, top = 10.dp, bottom = 10.dp)
            .width(86.dp)
            .fillMaxHeight()
            .liquidGlassChrome(shape = DsShapes.feature, shadowElevation = 14.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(vertical = 14.dp, horizontal = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(18.dp)
            ) {
                GlideDropBrandMark(size = 38.dp)
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    BottomNavTabItem(
                        label = "Send",
                        icon = QuickIconKind.SEND,
                        badge = if (stagedCount > 0) stagedCount.toString() else null,
                        selected = activeTab == GlideTab.SEND,
                        showPillBackground = true,
                        onClick = { onSelectTab(GlideTab.SEND) },
                        modifier = Modifier.fillMaxWidth()
                    )
                    BottomNavTabItem(
                        label = "Files",
                        icon = QuickIconKind.FOLDER,
                        badge = null,
                        selected = activeTab == GlideTab.FILES,
                        showPillBackground = true,
                        onClick = { onSelectTab(GlideTab.FILES) },
                        modifier = Modifier.fillMaxWidth()
                    )
                    BottomNavTabItem(
                        label = "Receive",
                        icon = QuickIconKind.RECEIVE,
                        badge = if (peerCount > 0) peerCount.toString() else null,
                        selected = activeTab == GlideTab.RECEIVE,
                        showPillBackground = true,
                        onClick = { onSelectTab(GlideTab.RECEIVE) },
                        modifier = Modifier.fillMaxWidth()
                    )
                    BottomNavTabItem(
                        label = "History",
                        icon = QuickIconKind.HISTORY,
                        badge = if (historyCount > 0) historyCount.coerceAtMost(99).toString() else null,
                        selected = activeTab == GlideTab.HISTORY,
                        showPillBackground = true,
                        onClick = { onSelectTab(GlideTab.HISTORY) },
                        modifier = Modifier.fillMaxWidth()
                    )
                    BottomNavTabItem(
                        label = "Settings",
                        icon = QuickIconKind.SETTINGS,
                        badge = null,
                        selected = activeTab == GlideTab.SETTINGS,
                        showPillBackground = true,
                        onClick = { onSelectTab(GlideTab.SETTINGS) },
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                if (onScanQrClick != null) {
                    TopCircleActionButton(
                        icon = QuickIconKind.QR_SCAN,
                        tint = c.iconDefault,
                        contentDesc = "Scan GlideDrop QR code",
                        onClick = onScanQrClick
                    )
                }
                TopCircleActionButton(
                    icon = QuickIconKind.REFRESH,
                    tint = c.iconAccent,
                    contentDesc = "Rescan nearby devices",
                    onClick = onRescanClick
                )
                TopCircleActionButton(
                    icon = if (isDark) QuickIconKind.SUN else QuickIconKind.MOON,
                    tint = c.iconDefault,
                    contentDesc = if (isDark) "Switch to light theme" else "Switch to dark theme",
                    onClick = onToggleTheme
                )
            }
        }
    }
}

@Composable
fun DesktopNavigationSidebar(
    deviceName: String,
    platformSubtitle: String,
    running: Boolean,
    isDark: Boolean,
    activeTab: Int,
    stagedCount: Int,
    peerCount: Int,
    historyCount: Int,
    onSelectTab: (Int) -> Unit,
    onToggleTheme: () -> Unit,
    onRenameClick: () -> Unit,
    onRescanClick: () -> Unit,
    onScanQrClick: (() -> Unit)? = null
) {
    val c = LocalDsColors.current
    Box(
        modifier = Modifier
            .padding(start = 14.dp, top = 14.dp, bottom = 14.dp)
            .width(256.dp)
            .fillMaxHeight()
            .liquidGlassChrome(shape = DsShapes.feature, shadowElevation = 16.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 18.dp),
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    GlideDropBrandMark(size = 40.dp)
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "GlideDrop",
                            style = DsType.titleLg.copy(fontWeight = FontWeight.Bold),
                            color = c.textPrimary,
                            maxLines = 1
                        )
                        Text(
                            text = platformSubtitle,
                            style = DsType.bodySm,
                            color = c.textSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(DsShapes.control)
                        .background(c.surfaceRaised.copy(alpha = if (isDark) 0.74f else 0.82f))
                        .border(DsSpacing.borderHairline, c.borderSubtle, DsShapes.control)
                        .pressableScale(pressedScale = 0.985f, onClick = onRenameClick)
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(7.dp)
                                    .clip(CircleShape)
                                    .background(if (running) c.bgSuccessBold else c.textTertiary)
                            )
                            Text(
                                text = if (running) "5 GHz P2P · Ready" else "Service paused",
                                style = DsType.labelMd.copy(fontWeight = FontWeight.SemiBold),
                                color = if (running) c.textSuccess else c.textSecondary
                            )
                        }
                        Text(
                            text = deviceName,
                            style = DsType.titleSm,
                            color = c.textPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "Select to rename device",
                            style = DsType.bodySm,
                            color = c.textSecondary
                        )
                    }
                }

                HorizontalDivider(color = c.borderSeparator, thickness = DsSpacing.borderHairline)

                val navItems = listOf(
                    Triple(GlideTab.SEND, "Send", QuickIconKind.SEND) to stagedCount,
                    Triple(GlideTab.FILES, "Files", QuickIconKind.FOLDER) to 0,
                    Triple(GlideTab.RECEIVE, "Receive", QuickIconKind.RECEIVE) to peerCount,
                    Triple(GlideTab.HISTORY, "History", QuickIconKind.HISTORY) to historyCount,
                    Triple(GlideTab.SETTINGS, "Settings", QuickIconKind.SETTINGS) to 0
                )
                val navAnimEnabled = LocalAnimatorsEnabled.current
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    navItems.forEach { (item, badge) ->
                        val (idx, label, icon) = item
                        val selected = activeTab == idx
                        val sideIconColor by animateColorAsState(
                            targetValue = if (selected) {
                                if (isDark) Color.White else c.textAccent
                            } else {
                                c.iconSubtle
                            },
                            animationSpec = tween(durationMillis = if (navAnimEnabled) DsMotion.DurationFastMs else 0),
                            label = "sideIcon$idx"
                        )
                        val sideTextColor by animateColorAsState(
                            targetValue = if (selected) {
                                if (isDark) Color.White else c.textAccent
                            } else {
                                c.textPrimary
                            },
                            animationSpec = tween(durationMillis = if (navAnimEnabled) DsMotion.DurationFastMs else 0),
                            label = "sideText$idx"
                        )
                        val rowBase = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = DsSpacing.touchTarget)
                            .semantics { this.selected = selected }
                            .pressableScale(role = Role.Tab) { onSelectTab(idx) }
                        Box(
                            modifier = if (selected) {
                                rowBase
                                    .clip(DsShapes.control)
                                    .background(c.bgAccentSubtle)
                                    .border(
                                        width = DsSpacing.borderHairline,
                                        color = c.borderAccent.copy(alpha = 0.35f),
                                        shape = DsShapes.control
                                    )
                            } else {
                                rowBase.clip(DsShapes.control)
                            }
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                QuickVectorIcon(
                                    kind = icon,
                                    tint = sideIconColor,
                                    size = 18.dp,
                                    filled = selected
                                )
                                Text(
                                    text = label,
                                    style = DsType.labelLg.copy(
                                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium
                                    ),
                                    color = sideTextColor,
                                    modifier = Modifier.weight(1f)
                                )
                                androidx.compose.animation.AnimatedVisibility(
                                    visible = badge > 0,
                                    enter = if (navAnimEnabled) {
                                        fadeIn(tween(120)) + scaleIn(initialScale = 0.95f, animationSpec = tween(120))
                                    } else {
                                        EnterTransition.None
                                    },
                                    exit = if (navAnimEnabled) {
                                        fadeOut(tween(100)) + scaleOut(targetScale = 0.95f, animationSpec = tween(100))
                                    } else {
                                        ExitTransition.None
                                    }
                                ) {
                                    val badgeRingColor = c.scrimBadgeRing
                                    Surface(
                                        color = if (selected) c.bgActionPrimary else c.surfaceSunken,
                                        shape = CircleShape,
                                        border = if (selected) BorderStroke(1.25.dp, badgeRingColor) else null,
                                        modifier = Modifier.defaultMinSize(minWidth = 22.dp, minHeight = 20.dp)
                                    ) {
                                        Box(
                                            contentAlignment = Alignment.Center,
                                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
                                        ) {
                                            Text(
                                                text = badge.toString(),
                                                style = DsType.labelSm.copy(
                                                    fontWeight = FontWeight.Bold).tnum(),
                                                color = if (selected) c.textOnAction else c.textSecondary,
                                                textAlign = TextAlign.Center
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                HorizontalDivider(color = c.borderSeparator, thickness = DsSpacing.borderHairline)
                if (onScanQrClick != null) {
                    SecondaryButton(
                        text = "Scan QR / Link",
                        onClick = onScanQrClick,
                        icon = QuickIconKind.QR_SCAN,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                SecondaryButton(
                    text = "Rescan Nearby",
                    onClick = onRescanClick,
                    icon = QuickIconKind.REFRESH,
                    modifier = Modifier.fillMaxWidth()
                )
                SecondaryButton(
                    text = if (isDark) "Light Theme" else "Dark Theme",
                    onClick = onToggleTheme,
                    icon = if (isDark) QuickIconKind.SUN else QuickIconKind.MOON,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }
    }
}

// ============================================================================
// Apple SF-Style Vector Icon Mapping via GlideDropIcons (KMP Cross-Platform)
// ============================================================================
@Composable
fun QuickVectorIcon(
    kind: QuickIconKind,
    tint: Color,
    size: Dp,
    filled: Boolean = false,
    contentDesc: String? = null
) {
    val vector = when (kind) {
        QuickIconKind.SEND -> if (filled) GlideDropIcons.Filled.Paperplane else GlideDropIcons.Outlined.Paperplane
        QuickIconKind.RECEIVE -> GlideDropIcons.Outlined.DotRadiowavesLeftAndRight
        QuickIconKind.HISTORY -> if (filled) GlideDropIcons.Filled.Clock else GlideDropIcons.Outlined.Clock
        QuickIconKind.SETTINGS -> if (filled) GlideDropIcons.Filled.Gearshape else GlideDropIcons.Outlined.Gearshape
        QuickIconKind.IMAGE -> if (filled) GlideDropIcons.Filled.Photo else GlideDropIcons.Outlined.Photo
        QuickIconKind.VIDEO -> if (filled) GlideDropIcons.Filled.PlayCircle else GlideDropIcons.Outlined.PlayCircle
        QuickIconKind.DOC -> if (filled) GlideDropIcons.Filled.DocText else GlideDropIcons.Outlined.DocText
        QuickIconKind.AUDIO -> GlideDropIcons.Outlined.MusicNote
        QuickIconKind.LINK -> GlideDropIcons.Outlined.Link
        QuickIconKind.FOLDER -> if (filled) GlideDropIcons.Filled.Folder else GlideDropIcons.Outlined.Folder
        QuickIconKind.SUN -> if (filled) GlideDropIcons.Filled.SunMax else GlideDropIcons.Outlined.SunMax
        QuickIconKind.MOON -> if (filled) GlideDropIcons.Filled.MoonStars else GlideDropIcons.Outlined.MoonStars
        QuickIconKind.SYSTEM_THEME -> GlideDropIcons.Filled.CircleLefthalfed
        QuickIconKind.REFRESH -> GlideDropIcons.Outlined.ArrowClockwise
        QuickIconKind.CLOSE -> GlideDropIcons.Outlined.Xmark
        QuickIconKind.PLUS -> GlideDropIcons.Outlined.Plus
        QuickIconKind.SEARCH -> GlideDropIcons.Outlined.MagnifyingGlass
        QuickIconKind.UPLOAD -> if (filled) GlideDropIcons.Filled.ArrowUpDoc else GlideDropIcons.Outlined.ArrowUpDoc
        QuickIconKind.DOWNLOAD -> GlideDropIcons.Outlined.ArrowDownToLine
        QuickIconKind.CHEVRON_RIGHT -> GlideDropIcons.Outlined.ChevronForward
        QuickIconKind.CHEVRON_DOWN -> GlideDropIcons.Outlined.ChevronDown
        QuickIconKind.CHEVRON_UP -> GlideDropIcons.Outlined.ChevronUp
        QuickIconKind.EYE -> GlideDropIcons.Outlined.Eye
        QuickIconKind.DEVICE_PHONE -> GlideDropIcons.Outlined.Iphone
        QuickIconKind.DEVICE_LAPTOP -> GlideDropIcons.Outlined.Laptopcomputer
        QuickIconKind.SHIELD -> if (filled) GlideDropIcons.Filled.CheckmarkShield else GlideDropIcons.Outlined.CheckmarkShield
        QuickIconKind.WIFI_PROXY -> GlideDropIcons.Outlined.Wifi
        QuickIconKind.MORE_VERT -> GlideDropIcons.Outlined.Ellipsis
        QuickIconKind.CHECK -> GlideDropIcons.Outlined.Checkmark
        QuickIconKind.COPY -> GlideDropIcons.Outlined.DocOnDoc
        QuickIconKind.SHARE -> if (filled) GlideDropIcons.Filled.SquareAndArrowUp else GlideDropIcons.Outlined.SquareAndArrowUp
        QuickIconKind.TRASH -> GlideDropIcons.Outlined.Trash
        QuickIconKind.LOGS -> GlideDropIcons.Outlined.Terminal
        QuickIconKind.WARNING -> GlideDropIcons.Outlined.ExclamationmarkTriangle
        QuickIconKind.QR_CODE -> GlideDropIcons.Outlined.QrCode
        QuickIconKind.QR_SCAN -> GlideDropIcons.Outlined.QrScan
        QuickIconKind.FOLDER_PLUS -> GlideDropIcons.Outlined.FolderPlus
        QuickIconKind.GRID -> GlideDropIcons.Outlined.GridView
        QuickIconKind.LIST -> GlideDropIcons.Outlined.ListView
        QuickIconKind.DRIVE -> GlideDropIcons.Outlined.Drive
        QuickIconKind.SORT -> GlideDropIcons.Outlined.Sort
        QuickIconKind.EDIT -> GlideDropIcons.Outlined.Pencil
        QuickIconKind.INFO -> GlideDropIcons.Outlined.InfoCircle
        QuickIconKind.CHEVRON_LEFT -> GlideDropIcons.Outlined.ChevronBackward
        QuickIconKind.ARROW_UP -> GlideDropIcons.Outlined.ArrowUp
        QuickIconKind.EXTERNAL_OPEN -> GlideDropIcons.Outlined.ExternalOpen
        QuickIconKind.ARCHIVE -> GlideDropIcons.Outlined.Archivebox
        QuickIconKind.EYE_OFF -> GlideDropIcons.Outlined.EyeSlash
    }
    Icon(
        imageVector = vector,
        contentDescription = contentDesc,
        tint = tint,
        modifier = Modifier.size(size)
    )
}

private val HardwareModelSuffixRegex = Regex(
    """\s*\((?:MacBook(?:Pro|Air)?|Mac|iMac|iPhone|iPad|Watch)\d+,\d+\)\s*$""",
    RegexOption.IGNORE_CASE
)

fun formatPeerDisplayName(raw: String): String {
    val withoutPsm = raw.substringBefore(" (PSM")
    return withoutPsm.replace(HardwareModelSuffixRegex, "").trim().ifEmpty { withoutPsm.trim() }
}

fun peerProtocolBadgeLabel(peer: GlideDropPeer): String? {
    val explicit = peer.badgeLabel?.trim()?.takeIf { it.isNotEmpty() }
    if (explicit != null) return explicit
    return when (peer.protocolFamily) {
        PeerProtocolFamily.GLIDEDROP -> null
        PeerProtocolFamily.LOCALSEND_V2 -> "LocalSend"
        PeerProtocolFamily.QUICK_SHARE -> "Quick Share"
    }
}

@Composable
fun PeerProtocolBadgeChip(
    peer: GlideDropPeer,
    modifier: Modifier = Modifier
) {
    val label = peerProtocolBadgeLabel(peer) ?: return
    val tone = when (peer.protocolFamily) {
        PeerProtocolFamily.LOCALSEND_V2 -> StatusTone.ACCENT
        PeerProtocolFamily.QUICK_SHARE -> StatusTone.SUCCESS
        PeerProtocolFamily.GLIDEDROP -> StatusTone.NEUTRAL
    }
    StatusChip(
        label = label,
        tone = tone,
        showDot = false,
        modifier = modifier
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PeerRowIdentityColumn(
    peer: GlideDropPeer,
    cleanName: String,
    isPinned: Boolean = false,
    nameStyle: TextStyle = DsType.titleSm,
    subtitleStyle: TextStyle = DsType.labelSm.tnum(),
    modifier: Modifier = Modifier
) {
    val c = LocalDsColors.current
    val hasProtocolBadge = peerProtocolBadgeLabel(peer) != null
    val showHttpWarning = isUnencryptedLocalSendPeer(peer)
    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(3.dp)
    ) {
        Text(
            text = cleanName,
            style = nameStyle,
            color = c.textPrimary,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
        Text(
            text = "${peer.transport} · ${peer.rssi} dBm",
            style = subtitleStyle,
            color = c.textSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        if (hasProtocolBadge || isPinned || showHttpWarning) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                PeerProtocolBadgeChip(peer = peer)
                if (isPinned) {
                    StatusChip(
                        label = "Default",
                        tone = StatusTone.ACCENT,
                        showDot = false
                    )
                }
                if (showHttpWarning) {
                    StatusChip(
                        label = "HTTP",
                        tone = StatusTone.WARNING,
                        showDot = false
                    )
                }
            }
        }
    }
}

@Composable
fun PinPeerButton(
    pinned: Boolean,
    peerName: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val c = LocalDsColors.current
    val tint = if (pinned) c.textAccent else c.iconSubtle
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .defaultMinSize(minWidth = DsSpacing.touchTarget, minHeight = DsSpacing.touchTarget)
            .clip(CircleShape)
            .pressableScale(
                pressedScale = 0.92f,
                role = Role.Button,
                contentDesc = if (pinned) "Unpin $peerName as default target" else "Pin $peerName as default target",
                onClick = onClick
            )
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(30.dp)
                .clip(CircleShape)
                .background(if (pinned) c.bgAccentSubtle else Color.Transparent)
                .border(
                    width = if (pinned) DsSpacing.borderHairline else 0.dp,
                    color = if (pinned) c.borderAccent.copy(alpha = 0.4f) else Color.Transparent,
                    shape = CircleShape
                )
        ) {
            Spacer(
                modifier = Modifier
                    .size(14.dp)
                    .drawWithCache {
                        val w = size.width
                        val h = size.height
                        val strokeWidth = w * 0.13f
                        val headPath = androidx.compose.ui.graphics.Path().apply {
                            moveTo(w * 0.34f, h * 0.16f)
                            lineTo(w * 0.66f, h * 0.16f)
                            lineTo(w * 0.60f, h * 0.46f)
                            lineTo(w * 0.78f, h * 0.58f)
                            lineTo(w * 0.22f, h * 0.58f)
                            lineTo(w * 0.40f, h * 0.46f)
                            close()
                        }
                        val outlineStroke = Stroke(
                            width = strokeWidth,
                            cap = StrokeCap.Round,
                            join = androidx.compose.ui.graphics.StrokeJoin.Round
                        )
                        val pinStart = Offset(w * 0.50f, h * 0.58f)
                        val pinEnd = Offset(w * 0.50f, h * 0.88f)
                        onDrawBehind {
                            if (pinned) {
                                drawPath(path = headPath, color = tint)
                            } else {
                                drawPath(path = headPath, color = tint, style = outlineStroke)
                            }
                            drawLine(
                                color = tint,
                                start = pinStart,
                                end = pinEnd,
                                strokeWidth = strokeWidth,
                                cap = StrokeCap.Round
                            )
                        }
                    }
            )
        }
    }
}
