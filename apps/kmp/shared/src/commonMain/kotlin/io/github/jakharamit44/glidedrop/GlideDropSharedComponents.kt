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
import androidx.compose.animation.core.animateDpAsState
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
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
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
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextFieldColors
import io.github.robinpcrd.cupertino.icons.CupertinoIcons
import io.github.robinpcrd.cupertino.icons.filled.ArrowUpDoc
import io.github.robinpcrd.cupertino.icons.filled.CheckmarkShield
import io.github.robinpcrd.cupertino.icons.filled.CircleLefthalfed
import io.github.robinpcrd.cupertino.icons.filled.Clock
import io.github.robinpcrd.cupertino.icons.filled.DocOnDoc
import io.github.robinpcrd.cupertino.icons.filled.DocText
import io.github.robinpcrd.cupertino.icons.filled.ExclamationmarkTriangle
import io.github.robinpcrd.cupertino.icons.filled.Eye
import io.github.robinpcrd.cupertino.icons.filled.Folder
import io.github.robinpcrd.cupertino.icons.filled.Gearshape
import io.github.robinpcrd.cupertino.icons.filled.MoonStars
import io.github.robinpcrd.cupertino.icons.filled.Paperplane
import io.github.robinpcrd.cupertino.icons.filled.Photo
import io.github.robinpcrd.cupertino.icons.filled.PlayCircle
import io.github.robinpcrd.cupertino.icons.filled.SquareAndArrowUp
import io.github.robinpcrd.cupertino.icons.filled.SunMax
import io.github.robinpcrd.cupertino.icons.filled.Terminal
import io.github.robinpcrd.cupertino.icons.filled.Trash
import io.github.robinpcrd.cupertino.icons.outlined.ArrowClockwise
import io.github.robinpcrd.cupertino.icons.outlined.ArrowDownToLine
import io.github.robinpcrd.cupertino.icons.outlined.ArrowUpDoc
import io.github.robinpcrd.cupertino.icons.outlined.Checkmark
import io.github.robinpcrd.cupertino.icons.outlined.CheckmarkShield
import io.github.robinpcrd.cupertino.icons.outlined.ChevronDown
import io.github.robinpcrd.cupertino.icons.outlined.ChevronForward
import io.github.robinpcrd.cupertino.icons.outlined.ChevronUp
import io.github.robinpcrd.cupertino.icons.outlined.Clock
import io.github.robinpcrd.cupertino.icons.outlined.DocOnDoc
import io.github.robinpcrd.cupertino.icons.outlined.DocText
import io.github.robinpcrd.cupertino.icons.outlined.DotRadiowavesLeftAndRight
import io.github.robinpcrd.cupertino.icons.outlined.Ellipsis
import io.github.robinpcrd.cupertino.icons.outlined.ExclamationmarkTriangle
import io.github.robinpcrd.cupertino.icons.outlined.Eye
import io.github.robinpcrd.cupertino.icons.outlined.Folder
import io.github.robinpcrd.cupertino.icons.outlined.Gearshape
import io.github.robinpcrd.cupertino.icons.outlined.Iphone
import io.github.robinpcrd.cupertino.icons.outlined.Laptopcomputer
import io.github.robinpcrd.cupertino.icons.outlined.Link
import io.github.robinpcrd.cupertino.icons.outlined.MagnifyingGlass
import io.github.robinpcrd.cupertino.icons.outlined.MoonStars
import io.github.robinpcrd.cupertino.icons.outlined.MusicNote
import io.github.robinpcrd.cupertino.icons.outlined.Paperplane
import io.github.robinpcrd.cupertino.icons.outlined.Photo
import io.github.robinpcrd.cupertino.icons.outlined.PlayCircle
import io.github.robinpcrd.cupertino.icons.outlined.Plus
import io.github.robinpcrd.cupertino.icons.outlined.SquareAndArrowUp
import io.github.robinpcrd.cupertino.icons.outlined.SunMax
import io.github.robinpcrd.cupertino.icons.outlined.Terminal
import io.github.robinpcrd.cupertino.icons.outlined.Trash
import io.github.robinpcrd.cupertino.icons.outlined.Wifi
import io.github.robinpcrd.cupertino.icons.outlined.Xmark
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ds.tokens.DsMotion
import ds.tokens.DsShapes
import ds.tokens.DsSpacing
import ds.tokens.DsType
import ds.tokens.LocalDsColors
import ds.tokens.LocalIsDarkTheme
import ds.tokens.liquidGlassCard
import ds.tokens.liquidGlassChrome
import ds.tokens.liquidGlassSelectionLens

enum class QuickIconKind {
    SEND, RECEIVE, HISTORY, SETTINGS,
    IMAGE, VIDEO, DOC, AUDIO, LINK, FOLDER,
    SUN, MOON, REFRESH, CLOSE, PLUS, SEARCH, BLUETOOTH, UPLOAD, DOWNLOAD,
    CHEVRON_RIGHT, CHEVRON_DOWN, CHEVRON_UP, EYE, DEVICE_PHONE, DEVICE_LAPTOP,
    SHIELD, WIFI_PROXY, MORE_VERT, CHECK, SYSTEM_THEME, COPY, SHARE, TRASH, LOGS, WARNING
}

enum class StatusTone {
    NEUTRAL,
    ACCENT,
    SUCCESS,
    WARNING,
    ERROR
}

fun Modifier.pressableScale(
    enabled: Boolean = true,
    pressedScale: Float = DsMotion.scalePress,
    role: Role? = Role.Button,
    contentDesc: String? = null,
    interactionSource: MutableInteractionSource? = null,
    onClick: () -> Unit
): Modifier = composed {
    val animatorsEnabled = rememberPlatformAnimatorsEnabled()
    val resolvedInteractionSource = interactionSource ?: remember { MutableInteractionSource() }
    val isPressed by resolvedInteractionSource.collectIsPressedAsState()
    val targetScale = if (isPressed && enabled && animatorsEnabled) pressedScale else 1f
    val scale = if (animatorsEnabled) {
        val animated by animateFloatAsState(
            targetValue = targetScale,
            animationSpec = DsMotion.springEffectsDefault(),
            label = "pressScale"
        )
        animated
    } else {
        1f
    }
    val base = this
        .graphicsLayer {
            scaleX = scale
            scaleY = scale
        }
        .let { mod ->
            if (contentDesc != null) {
                mod.semantics { contentDescription = contentDesc }
            } else {
                mod
            }
        }
    base.clickable(
        interactionSource = resolvedInteractionSource,
        indication = LocalIndication.current,
        enabled = enabled,
        role = role,
        onClick = onClick
    )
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
    showBrandMark: Boolean = true,
    showTrailingActions: Boolean = true
) {
    val c = LocalDsColors.current
    val animatorsEnabled = rememberPlatformAnimatorsEnabled()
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
        1 -> "Receive"
        2 -> "History"
        3 -> "Settings"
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
                    end = DsSpacing.screenHorizontalCompact - 5.dp,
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
                        overflow = TextOverflow.Ellipsis
                    )
                    if (stagedCount > 0) {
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
                                    fontWeight = FontWeight.SemiBold,
                                    fontFeatureSettings = "tnum"
                                ),
                                color = c.textAccent,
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
            if (showTrailingActions && (activeTab == 0 || activeTab == 3)) {
                TopCircleActionButton(
                    icon = if (isDark) QuickIconKind.SUN else QuickIconKind.MOON,
                    tint = c.iconDefault,
                    contentDesc = if (isDark) "Switch to light theme" else "Switch to dark theme",
                    onClick = onToggleTheme
                )
            }
            if (showTrailingActions && (activeTab == 0 || activeTab == 1)) {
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
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()
    val animatorsEnabled = rememberPlatformAnimatorsEnabled()
    val scale = if (animatorsEnabled) {
        val s by animateFloatAsState(
            targetValue = if (isPressed) DsMotion.scalePress else 1f,
            animationSpec = DsMotion.springEffectsDefault(),
            label = "topGlassScale"
        )
        s
    } else {
        1f
    }
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(DsSpacing.touchTarget)
            .clip(CircleShape)
            .semantics { contentDescription = contentDesc }
            .clickable(
                interactionSource = interactionSource,
                indication = LocalIndication.current,
                role = Role.Button,
                onClick = onClick
            )
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(38.dp)
                .graphicsLayer {
                    scaleX = scale
                    scaleY = scale
                }
                .liquidGlassChrome(
                    shape = CircleShape,
                    shadowElevation = 6.dp
                )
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
                    color = c.textOnSurface,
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
            modifier = Modifier.weight(1f)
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
    onClick: (() -> Unit)? = null,
    trailing: @Composable () -> Unit = {}
) {
    val c = LocalDsColors.current
    val rowModifier = Modifier
        .fillMaxWidth()
        .defaultMinSize(minHeight = DsSpacing.rowMinHeight)
        .let { m ->
            if (onClick != null) m.clickable(role = Role.Button, onClick = onClick) else m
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
                color = c.textOnSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            if (!summary.isNullOrBlank()) {
                Text(
                    text = summary,
                    style = DsType.bodySm,
                    color = c.textSecondary,
                    maxLines = 2,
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
                    fontWeight = FontWeight.SemiBold,
                    fontFeatureSettings = "tnum"
                ),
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
    badgeIconTint: Color = Color.White,
    icon: QuickIconKind,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val c = LocalDsColors.current
    Box(
        modifier = modifier
            .defaultMinSize(minHeight = 82.dp)
            .pressableScale(pressedScale = 0.965f, contentDesc = label, onClick = onClick)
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
                    .background(
                        Brush.verticalGradient(
                            listOf(
                                badgeBg,
                                badgeBg.copy(alpha = 0.84f)
                            )
                        )
                    )
                    .border(
                        width = 0.75.dp,
                        color = Color.White.copy(alpha = 0.28f),
                        shape = DsShapes.control
                    )
            ) {
                QuickVectorIcon(kind = icon, tint = badgeIconTint, size = 20.dp, filled = true)
            }
            Text(
                text = label,
                style = DsType.labelMd.copy(fontWeight = FontWeight.Medium),
                color = c.textOnSurface,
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
    val animatorsEnabled = rememberPlatformAnimatorsEnabled()
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()
    val targetScale = if (isPressed && enabled && animatorsEnabled) DsMotion.scalePress else 1f
    val scale = if (animatorsEnabled) {
        val animated by animateFloatAsState(
            targetValue = targetScale,
            animationSpec = DsMotion.springEffectsDefault(),
            label = "primaryBtnScale"
        )
        animated
    } else {
        1f
    }

    Button(
        enabled = enabled,
        onClick = onClick,
        interactionSource = interactionSource,
        shape = DsShapes.pill,
        colors = ButtonDefaults.buttonColors(
            containerColor = c.bgActionPrimary,
            contentColor = c.textOnAction,
            disabledContainerColor = c.bgDisabled,
            disabledContentColor = c.textDisabled
        ),
        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 12.dp),
        modifier = modifier
            .defaultMinSize(minHeight = DsSpacing.buttonHeight)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
    ) {
        if (icon != null) {
            QuickVectorIcon(
                kind = icon,
                tint = if (enabled) c.iconOnAction else c.textDisabled,
                size = 17.dp,
                filled = true
            )
            Spacer(modifier = Modifier.width(8.dp))
        }
        Text(
            text = text,
            style = DsType.labelXl,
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
    val content = when {
        !enabled -> c.textDisabled
        isDestructive -> c.textDanger
        else -> c.textPrimary
    }
    val tintColor = when {
        !enabled -> c.bgDisabled.copy(alpha = 0.65f)
        isDestructive -> c.bgErrorSubtle
        else -> null
    }

    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .defaultMinSize(minHeight = DsSpacing.buttonHeight)
            .pressableScale(enabled = enabled, onClick = onClick)
            .liquidGlassChrome(
                shape = CircleShape,
                tintColor = tintColor,
                shadowElevation = if (enabled) 6.dp else 0.dp
            )
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center
        ) {
            if (icon != null) {
                QuickVectorIcon(
                    kind = icon,
                    tint = content,
                    size = 15.dp
                )
                Spacer(modifier = Modifier.width(6.dp))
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
    val animatorsEnabled = rememberPlatformAnimatorsEnabled()
    val count = options.size.coerceAtLeast(1)
    val selectedIdx = options.indexOfFirst { it.value == selectedValue }.coerceAtLeast(0)
    val animatedIndex = if (animatorsEnabled) {
        val idx by animateFloatAsState(
            targetValue = selectedIdx.toFloat(),
            animationSpec = DsMotion.springGlassPill(),
            label = "segmentThumbIndex"
        )
        idx
    } else {
        selectedIdx.toFloat()
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .liquidGlassCard(
                shape = DsShapes.pill,
                tintColor = c.surfaceContainer.copy(alpha = if (isDark) 0.72f else 0.78f)
            )
    ) {
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxWidth()
                .padding(3.5.dp)
        ) {
            val slotWidth = maxWidth / count.toFloat()
            Box(
                modifier = Modifier
                    .offset(x = slotWidth * animatedIndex)
                    .width(slotWidth)
                    .height(40.dp)
                    .liquidGlassSelectionLens(shape = CircleShape)
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                options.forEach { option ->
                    val isSelected = option.value == selectedValue
                    val labelColor by animateColorAsState(
                        targetValue = if (isSelected) {
                            if (isDark) Color.White else c.textAccent
                        } else {
                            c.textSecondary
                        },
                        animationSpec = tween(durationMillis = if (animatorsEnabled) DsMotion.DurationFastMs else 0),
                        label = "segmentLabelColor"
                    )
                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .defaultMinSize(minHeight = 40.dp)
                            .clip(CircleShape)
                            .semantics {
                                role = Role.RadioButton
                                selected = isSelected
                            }
                            .clickable(role = Role.RadioButton) { onSelect(option.value) }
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
    }
}

// ============================================================================
// Active Transfer Card — Expanded Transfer Progress Ring + Collapsible Bar
// ============================================================================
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
    val animatorsEnabled = rememberPlatformAnimatorsEnabled()
    val peerDisplay = progress.peerName.ifEmpty { "Nearby Peer" }
    val targetFraction = (progress.percent / 100f).coerceIn(0f, 1f)
    val animatedFraction = if (animatorsEnabled) {
        val animated by animateFloatAsState(
            targetValue = targetFraction,
            animationSpec = tween(DsMotion.DurationProgressMs, easing = DsMotion.EaseOut),
            label = "transferPct"
        )
        animated
    } else {
        targetFraction
    }

    val isFinalizing = !progress.isConnecting && (
        progress.phase.contains("Finalizing", ignoreCase = true) ||
            progress.phase.contains("Saving", ignoreCase = true) ||
            (progress.percent >= 99 && progress.speedBytesPerSec <= 0L)
        )

    val sweepOffsetState = if (animatorsEnabled && progress.isConnecting) {
        val spin = rememberInfiniteTransition(label = "connectingArc")
        spin.animateFloat(
            initialValue = 0f,
            targetValue = 360f,
            animationSpec = infiniteRepeatable(
                animation = tween(1100, easing = LinearEasing),
                repeatMode = RepeatMode.Restart
            ),
            label = "connectingAngle"
        )
    } else {
        null
    }

    val statusTone = when {
        progress.isConnecting -> StatusTone.ACCENT
        isFinalizing -> StatusTone.SUCCESS
        else -> StatusTone.ACCENT
    }
    val statusText = when {
        progress.isConnecting -> "Connecting"
        isFinalizing -> "Finalizing"
        progress.isSending -> "Sending"
        else -> "Transferring"
    }
    val itemCategory = classifyFileCategoryShared(progress.label)
    val categoryIcon = when (itemCategory) {
        "Image" -> QuickIconKind.IMAGE
        "Video" -> QuickIconKind.VIDEO
        "Doc" -> QuickIconKind.DOC
        "Audio" -> QuickIconKind.AUDIO
        "Link" -> QuickIconKind.LINK
        else -> if (progress.isSending) QuickIconKind.UPLOAD else QuickIconKind.DOWNLOAD
    }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = horizontalPadding, vertical = DsSpacing.space2)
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
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Box(modifier = Modifier.size(40.dp), contentAlignment = Alignment.Center) {
                    val trackColor = c.bgAccentSubtle
                    val activeColor = c.bgActionPrimary
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        val strokeW = 4.dp.toPx()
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
                        val startAngle = if (progress.isConnecting) -90f + (sweepOffsetState?.value ?: 0f) else -90f
                        val sweep = if (progress.isConnecting) 90f else animatedFraction * 360f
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
                        text = if (progress.isConnecting) "..." else "${progress.percent}%",
                        style = DsType.labelMd.copy(
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            fontFeatureSettings = "tnum"
                        ),
                        color = c.textPrimary
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = middleTruncateShared(progress.label, 28),
                        style = DsType.titleSm,
                        color = c.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    val speedPart = if (progress.speedBytesPerSec > 0L) " · ${formatSpeedShared(progress.speedBytesPerSec)}" else ""
                    Text(
                        text = "$statusText · $peerDisplay$speedPart",
                        style = DsType.bodySm.copy(fontFeatureSettings = "tnum"),
                        color = c.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                if (onToggleExpanded != null) {
                    TopCircleActionButton(
                        icon = QuickIconKind.CHEVRON_DOWN,
                        tint = c.iconDefault,
                        contentDesc = "Expand transfer details",
                        onClick = onToggleExpanded
                    )
                }
                TopCircleActionButton(
                    icon = QuickIconKind.CLOSE,
                    tint = c.textDanger,
                    contentDesc = "Cancel active transfer",
                    onClick = onCancel
                )
            }
        } else {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(DsSpacing.cardPadding),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(DsSpacing.space3)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    StatusChip(label = statusText, tone = statusTone)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (onToggleExpanded != null) {
                            TopCircleActionButton(
                                icon = QuickIconKind.CHEVRON_UP,
                                tint = c.iconDefault,
                                contentDesc = "Collapse transfer view",
                                onClick = onToggleExpanded
                            )
                        }
                    }
                }

                Surface(
                    color = c.bgAccentSubtle,
                    shape = DsShapes.button,
                    modifier = Modifier.size(46.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        QuickVectorIcon(kind = categoryIcon, tint = c.iconAccent, size = 22.dp)
                    }
                }

                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        text = middleTruncateShared(progress.label, 42),
                        style = DsType.titleMd.copy(fontWeight = FontWeight.Bold),
                        color = c.textPrimary,
                        textAlign = TextAlign.Center,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    val directionLine = if (progress.isSending) {
                        "From $localDeviceName to $peerDisplay"
                    } else {
                        "From $peerDisplay to $localDeviceName"
                    }
                    Text(
                        text = directionLine,
                        style = DsType.bodyMd,
                        color = c.textSecondary,
                        textAlign = TextAlign.Center,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                Box(
                    modifier = Modifier.size(164.dp),
                    contentAlignment = Alignment.Center
                ) {
                    val trackColor = c.bgAccentSubtle
                    val activeColor = c.bgActionPrimary
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        val strokeW = 12.dp.toPx()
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
                        if (progress.isConnecting) {
                            drawArc(
                                color = activeColor,
                                startAngle = -90f + (sweepOffsetState?.value ?: 0f),
                                sweepAngle = 96f,
                                useCenter = false,
                                topLeft = Offset(inset, inset),
                                size = arcSize,
                                style = Stroke(width = strokeW, cap = StrokeCap.Round)
                            )
                        } else if (animatedFraction > 0f) {
                            drawArc(
                                color = activeColor,
                                startAngle = -90f,
                                sweepAngle = animatedFraction * 360f,
                                useCenter = false,
                                topLeft = Offset(inset, inset),
                                size = arcSize,
                                style = Stroke(width = strokeW, cap = StrokeCap.Round)
                            )
                        }
                    }
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(
                            text = if (progress.isConnecting) "Link" else "${progress.percent}%",
                            style = DsType.displayTitle.copy(
                                fontSize = if (progress.isConnecting) 22.sp else 30.sp,
                                fontFeatureSettings = "tnum"
                            ),
                            color = c.textPrimary
                        )
                        if (progress.fileCount > 1) {
                            Text(
                                text = "${progress.fileCount} files",
                                style = DsType.bodySm.copy(fontFeatureSettings = "tnum"),
                                color = c.textSecondary
                            )
                        }
                    }
                }

                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(3.dp)
                ) {
                    Text(
                        text = progress.phase.ifEmpty {
                            when {
                                progress.isConnecting -> "Establishing 5 GHz Wi-Fi Direct link…"
                                isFinalizing -> "Finalizing…"
                                progress.isSending -> "Sending…"
                                else -> "Transferring…"
                            }
                        },
                        style = DsType.titleSm,
                        color = c.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    val bytesSummary = if (progress.totalBytes > 0L) {
                        "${formatBytesShared(progress.doneBytes)} of ${formatBytesShared(progress.totalBytes)}"
                    } else {
                        "Preparing transfer…"
                    }
                    Text(
                        text = bytesSummary,
                        style = DsType.bodyMd.copy(fontFeatureSettings = "tnum"),
                        color = c.textSecondary,
                        maxLines = 1
                    )
                    // Only display measured speed and ETA when live throughput is positive
                    if (!progress.isConnecting && progress.speedBytesPerSec > 0L) {
                        val etaSuffix = formatDurationShared(progress.etaSeconds)
                            .takeIf { it.isNotEmpty() }
                            ?.let { " · $it left" }
                            .orEmpty()
                        Text(
                            text = "${formatSpeedShared(progress.speedBytesPerSec)}$etaSuffix",
                            style = DsType.bodySm.copy(fontFeatureSettings = "tnum"),
                            color = c.textAccent,
                            maxLines = 1
                        )
                    }
                }

                SecondaryButton(
                    text = "Cancel Transfer",
                    onClick = onCancel,
                    isDestructive = true,
                    icon = QuickIconKind.CLOSE,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun StorageOverviewCard(storageState: StorageState) {
    val c = LocalDsColors.current
    val animatorsEnabled = rememberPlatformAnimatorsEnabled()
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
    val animatedUsedRatio = if (animatorsEnabled) {
        val ratio by animateFloatAsState(
            targetValue = rawUsedRatio,
            animationSpec = tween(durationMillis = 280, easing = DsMotion.EaseOut),
            label = "storageArc"
        )
        ratio
    } else {
        rawUsedRatio
    }

    val usedPct = (animatedUsedRatio * 100f).toInt().coerceIn(0, 100)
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
                    if (animatedUsedRatio > 0f) {
                        drawArc(
                            color = primaryRing,
                            startAngle = -90f,
                            sweepAngle = animatedUsedRatio * 360f,
                            useCenter = false,
                            topLeft = Offset(inset, inset),
                            size = arcSize,
                            style = Stroke(width = strokeW, cap = StrokeCap.Round)
                        )
                    }
                    val remaining = (1f - animatedUsedRatio).coerceIn(0f, 1f)
                    if (remaining > 0.04f) {
                        drawArc(
                            color = freeRing,
                            startAngle = -90f + animatedUsedRatio * 360f + 10f,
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
                    style = DsType.labelMd.copy(fontWeight = FontWeight.Bold, fontFeatureSettings = "tnum"),
                    color = c.textPrimary
                )
            }

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(3.dp)
            ) {
                Text(
                    text = "${formatGigabytes1Decimal(freeGb)} free of ${formatGigabytes0Decimal(totalGb)}",
                    style = DsType.titleSm.copy(fontFeatureSettings = "tnum"),
                    color = c.textOnSurface,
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
            style = DsType.bodySm.copy(fontFeatureSettings = "tnum"),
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
    val animatorsEnabled = rememberPlatformAnimatorsEnabled()
    val content by animateColorAsState(
        targetValue = if (selected) c.textOnAction else c.textPrimary,
        animationSpec = tween(durationMillis = if (animatorsEnabled) DsMotion.DurationFastMs else DsMotion.DurationExitMs),
        label = "chipContent"
    )
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .defaultMinSize(minWidth = DsSpacing.touchTarget, minHeight = 36.dp)
            .semantics { this.selected = selected }
            .pressableScale(onClick = onClick)
            .liquidGlassChrome(
                shape = CircleShape,
                tintColor = if (selected) c.bgActionPrimary else null,
                shadowElevation = if (selected) 8.dp else 4.dp
            )
    ) {
        Text(
            text = label,
            style = DsType.labelMd.copy(
                fontWeight = FontWeight.SemiBold,
                fontFeatureSettings = "tnum"
            ),
            color = content,
            maxLines = 1,
            modifier = Modifier.padding(horizontal = 13.dp, vertical = 7.dp)
        )
    }
}

@Composable
fun RadioReadinessCard(
    btEnabled: Boolean,
    wifiEnabled: Boolean,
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
            .padding(horizontal = horizontalPadding, vertical = DsSpacing.space2)
            .liquidGlassCard(
                shape = DsShapes.card,
                tintColor = c.bgWarningSubtle.copy(alpha = 0.88f),
                borderColor = c.borderWarning.copy(alpha = 0.55f)
            )
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            QuickVectorIcon(kind = QuickIconKind.WARNING, tint = c.textWarning, size = 18.dp)
            Text(
                text = when {
                    !permsGranted -> "Bluetooth and Nearby Wi-Fi permissions are required"
                    !btEnabled -> "Bluetooth is off"
                    else -> "Wi-Fi is off (required for 5 GHz Wi-Fi Direct)"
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
    val animatorsEnabled = rememberPlatformAnimatorsEnabled()
    val safeTab = activeTab.coerceIn(0, 3)

    Box(
        modifier = Modifier
            .widthIn(max = 460.dp)
            .fillMaxWidth()
            .height(68.dp)
            .liquidGlassChrome(
                shape = RoundedCornerShape(50),
                shadowElevation = 18.dp
            )
    ) {
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 5.dp, vertical = 5.dp)
        ) {
            val slotWidth = maxWidth / 4f
            val lensOffsetX = if (animatorsEnabled) {
                val animatedOffsetX by animateDpAsState(
                    targetValue = slotWidth * safeTab,
                    animationSpec = DsMotion.springGlassPill(),
                    label = "bottomGlassLens"
                )
                animatedOffsetX
            } else {
                slotWidth * safeTab
            }
            Box(
                modifier = Modifier
                    .offset(x = lensOffsetX)
                    .width(slotWidth)
                    .fillMaxHeight()
                    .liquidGlassSelectionLens(shape = CircleShape)
            )
            Row(
                modifier = Modifier.fillMaxSize(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                BottomNavTabItem(
                    label = "Send",
                    icon = QuickIconKind.SEND,
                    badge = if (stagedCount > 0) stagedCount.toString() else null,
                    selected = safeTab == 0,
                    onClick = { onSelectTab(0) },
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                )
                BottomNavTabItem(
                    label = "Receive",
                    icon = QuickIconKind.RECEIVE,
                    badge = if (peerCount > 0) peerCount.toString() else null,
                    selected = safeTab == 1,
                    onClick = { onSelectTab(1) },
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                )
                BottomNavTabItem(
                    label = "History",
                    icon = QuickIconKind.HISTORY,
                    badge = if (historyCount > 0) historyCount.coerceAtMost(99).toString() else null,
                    selected = safeTab == 2,
                    onClick = { onSelectTab(2) },
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                )
                BottomNavTabItem(
                    label = "Settings",
                    icon = QuickIconKind.SETTINGS,
                    badge = null,
                    selected = safeTab == 3,
                    onClick = { onSelectTab(3) },
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                )
            }
        }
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
    showPillBackground: Boolean = false
) {
    val c = LocalDsColors.current
    val isDark = LocalIsDarkTheme.current
    val animatorsEnabled = rememberPlatformAnimatorsEnabled()
    val activeTint = if (isDark) Color.White else c.textAccent
    val inactiveTint = if (isDark) Color.White.copy(alpha = 0.72f) else c.textSecondary

    val targetIconColor = if (selected) activeTint else inactiveTint
    val targetPillColor = if (showPillBackground && selected) c.bgAccentSubtle else Color.Transparent
    val iconColor = if (animatorsEnabled) {
        val animated by animateColorAsState(
            targetValue = targetIconColor,
            animationSpec = tween(durationMillis = DsMotion.DurationFastMs),
            label = "navIcon"
        )
        animated
    } else {
        targetIconColor
    }
    val pillColor = if (animatorsEnabled) {
        val animated by animateColorAsState(
            targetValue = targetPillColor,
            animationSpec = tween(durationMillis = DsMotion.DurationFastMs),
            label = "railNavPill"
        )
        animated
    } else {
        targetPillColor
    }

    Column(
        modifier = modifier
            .defaultMinSize(minHeight = DsSpacing.touchTarget)
            .clip(CircleShape)
            .semantics { this.selected = selected }
            .pressableScale(role = Role.Tab, onClick = onClick)
            .background(pillColor)
            .padding(vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.size(width = 46.dp, height = 28.dp)
        ) {
            QuickVectorIcon(kind = icon, tint = iconColor, size = 21.dp, filled = selected)
            androidx.compose.animation.AnimatedVisibility(
                visible = badge != null,
                enter = if (animatorsEnabled) {
                    fadeIn(tween(120)) + scaleIn(initialScale = 0.8f, animationSpec = tween(120))
                } else {
                    EnterTransition.None
                },
                exit = if (animatorsEnabled) {
                    fadeOut(tween(100)) + scaleOut(targetScale = 0.8f, animationSpec = tween(100))
                } else {
                    ExitTransition.None
                },
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .offset(x = 2.dp, y = (-2).dp)
            ) {
                Surface(
                    color = c.bgActionPrimary,
                    shape = CircleShape
                ) {
                    Text(
                        text = badge.orEmpty(),
                        style = DsType.labelSm.copy(
                            fontSize = 9.5.sp,
                            fontWeight = FontWeight.Bold,
                            fontFeatureSettings = "tnum"
                        ),
                        color = c.textOnAction,
                        modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp)
                    )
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
            overflow = TextOverflow.Ellipsis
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
    onRescanClick: () -> Unit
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
                        selected = activeTab == 0,
                        showPillBackground = true,
                        onClick = { onSelectTab(0) },
                        modifier = Modifier.fillMaxWidth()
                    )
                    BottomNavTabItem(
                        label = "Receive",
                        icon = QuickIconKind.RECEIVE,
                        badge = if (peerCount > 0) peerCount.toString() else null,
                        selected = activeTab == 1,
                        showPillBackground = true,
                        onClick = { onSelectTab(1) },
                        modifier = Modifier.fillMaxWidth()
                    )
                    BottomNavTabItem(
                        label = "History",
                        icon = QuickIconKind.HISTORY,
                        badge = if (historyCount > 0) historyCount.coerceAtMost(99).toString() else null,
                        selected = activeTab == 2,
                        showPillBackground = true,
                        onClick = { onSelectTab(2) },
                        modifier = Modifier.fillMaxWidth()
                    )
                    BottomNavTabItem(
                        label = "Settings",
                        icon = QuickIconKind.SETTINGS,
                        badge = null,
                        selected = activeTab == 3,
                        showPillBackground = true,
                        onClick = { onSelectTab(3) },
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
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
    onRescanClick: () -> Unit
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
                        .pressableScale(pressedScale = 0.985f, onClick = onRenameClick)
                        .liquidGlassCard(shape = DsShapes.card)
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
                    Triple(0, "Send", QuickIconKind.SEND) to stagedCount,
                    Triple(1, "Receive", QuickIconKind.RECEIVE) to peerCount,
                    Triple(2, "History", QuickIconKind.HISTORY) to historyCount,
                    Triple(3, "Settings", QuickIconKind.SETTINGS) to 0
                )
                val navAnimEnabled = rememberPlatformAnimatorsEnabled()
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
                            animationSpec = tween(durationMillis = if (navAnimEnabled) DsMotion.DurationFastMs else DsMotion.DurationExitMs),
                            label = "sideIcon$idx"
                        )
                        val sideTextColor by animateColorAsState(
                            targetValue = if (selected) {
                                if (isDark) Color.White else c.textAccent
                            } else {
                                c.textPrimary
                            },
                            animationSpec = tween(durationMillis = if (navAnimEnabled) DsMotion.DurationFastMs else DsMotion.DurationExitMs),
                            label = "sideText$idx"
                        )
                        val rowBase = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = DsSpacing.touchTarget)
                            .semantics { this.selected = selected }
                            .pressableScale(role = Role.Tab) { onSelectTab(idx) }
                        Box(
                            modifier = if (selected) {
                                rowBase.liquidGlassSelectionLens(shape = DsShapes.control)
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
                                        fadeIn(tween(120)) + scaleIn(initialScale = 0.85f, animationSpec = tween(120))
                                    } else {
                                        EnterTransition.None
                                    },
                                    exit = if (navAnimEnabled) {
                                        fadeOut(tween(100)) + scaleOut(targetScale = 0.85f, animationSpec = tween(100))
                                    } else {
                                        ExitTransition.None
                                    }
                                ) {
                                    Surface(
                                        color = if (selected) c.bgActionPrimary else c.surfaceSunken,
                                        shape = CircleShape
                                    ) {
                                        Text(
                                            text = badge.toString(),
                                            style = DsType.labelSm.copy(
                                                fontWeight = FontWeight.Bold,
                                                fontFeatureSettings = "tnum"
                                            ),
                                            color = if (selected) c.textOnAction else c.textSecondary,
                                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                HorizontalDivider(color = c.borderSeparator, thickness = DsSpacing.borderHairline)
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
// Apple SF Symbols Vector Icon Mapping via compose-cupertino (KMP Cross-Platform)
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
        QuickIconKind.SEND -> if (filled) CupertinoIcons.Filled.Paperplane else CupertinoIcons.Outlined.Paperplane
        QuickIconKind.RECEIVE -> CupertinoIcons.Outlined.DotRadiowavesLeftAndRight
        QuickIconKind.HISTORY -> if (filled) CupertinoIcons.Filled.Clock else CupertinoIcons.Outlined.Clock
        QuickIconKind.SETTINGS -> if (filled) CupertinoIcons.Filled.Gearshape else CupertinoIcons.Outlined.Gearshape
        QuickIconKind.IMAGE -> if (filled) CupertinoIcons.Filled.Photo else CupertinoIcons.Outlined.Photo
        QuickIconKind.VIDEO -> if (filled) CupertinoIcons.Filled.PlayCircle else CupertinoIcons.Outlined.PlayCircle
        QuickIconKind.DOC -> if (filled) CupertinoIcons.Filled.DocText else CupertinoIcons.Outlined.DocText
        QuickIconKind.AUDIO -> CupertinoIcons.Outlined.MusicNote
        QuickIconKind.LINK -> CupertinoIcons.Outlined.Link
        QuickIconKind.FOLDER -> if (filled) CupertinoIcons.Filled.Folder else CupertinoIcons.Outlined.Folder
        QuickIconKind.SUN -> if (filled) CupertinoIcons.Filled.SunMax else CupertinoIcons.Outlined.SunMax
        QuickIconKind.MOON -> if (filled) CupertinoIcons.Filled.MoonStars else CupertinoIcons.Outlined.MoonStars
        QuickIconKind.SYSTEM_THEME -> CupertinoIcons.Filled.CircleLefthalfed
        QuickIconKind.REFRESH -> CupertinoIcons.Outlined.ArrowClockwise
        QuickIconKind.CLOSE -> CupertinoIcons.Outlined.Xmark
        QuickIconKind.PLUS -> CupertinoIcons.Outlined.Plus
        QuickIconKind.SEARCH -> CupertinoIcons.Outlined.MagnifyingGlass
        QuickIconKind.BLUETOOTH -> CupertinoIcons.Outlined.DotRadiowavesLeftAndRight
        QuickIconKind.UPLOAD -> if (filled) CupertinoIcons.Filled.ArrowUpDoc else CupertinoIcons.Outlined.ArrowUpDoc
        QuickIconKind.DOWNLOAD -> CupertinoIcons.Outlined.ArrowDownToLine
        QuickIconKind.CHEVRON_RIGHT -> CupertinoIcons.Outlined.ChevronForward
        QuickIconKind.CHEVRON_DOWN -> CupertinoIcons.Outlined.ChevronDown
        QuickIconKind.CHEVRON_UP -> CupertinoIcons.Outlined.ChevronUp
        QuickIconKind.EYE -> if (filled) CupertinoIcons.Filled.Eye else CupertinoIcons.Outlined.Eye
        QuickIconKind.DEVICE_PHONE -> CupertinoIcons.Outlined.Iphone
        QuickIconKind.DEVICE_LAPTOP -> CupertinoIcons.Outlined.Laptopcomputer
        QuickIconKind.SHIELD -> if (filled) CupertinoIcons.Filled.CheckmarkShield else CupertinoIcons.Outlined.CheckmarkShield
        QuickIconKind.WIFI_PROXY -> CupertinoIcons.Outlined.Wifi
        QuickIconKind.MORE_VERT -> CupertinoIcons.Outlined.Ellipsis
        QuickIconKind.CHECK -> CupertinoIcons.Outlined.Checkmark
        QuickIconKind.COPY -> if (filled) CupertinoIcons.Filled.DocOnDoc else CupertinoIcons.Outlined.DocOnDoc
        QuickIconKind.SHARE -> if (filled) CupertinoIcons.Filled.SquareAndArrowUp else CupertinoIcons.Outlined.SquareAndArrowUp
        QuickIconKind.TRASH -> if (filled) CupertinoIcons.Filled.Trash else CupertinoIcons.Outlined.Trash
        QuickIconKind.LOGS -> if (filled) CupertinoIcons.Filled.Terminal else CupertinoIcons.Outlined.Terminal
        QuickIconKind.WARNING -> if (filled) CupertinoIcons.Filled.ExclamationmarkTriangle else CupertinoIcons.Outlined.ExclamationmarkTriangle
    }
    Icon(
        imageVector = vector,
        contentDescription = contentDesc,
        tint = tint,
        modifier = Modifier.size(size)
    )
}
