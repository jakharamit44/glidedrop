package io.github.jakharamit44.glidedrop

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import ds.tokens.DsMotion
import ds.tokens.DsShapes
import ds.tokens.DsSpacing
import ds.tokens.DsType
import ds.tokens.tnum
import ds.tokens.LiquidGlassButton
import ds.tokens.LocalDsColors
import ds.tokens.LocalIsDarkTheme
import ds.tokens.liquidGlassCard
import kotlin.math.PI
import kotlin.math.sin

private const val PROTOCOL_CARD_PRESS_SCALE = DsMotion.scalePress

/**
 * Interactive Choose-Protocol picker rendered as a bottom sheet on compact mobile viewports
 * or a centered modal card on medium/expanded desktop viewports.
 */
@Composable
fun ProtocolPickerSheet(
    visible: Boolean,
    peerName: String,
    payloadSummary: String,
    availabilities: List<ProtocolAvailability>,
    selectedProtocol: TransferProtocol?,
    isProbing: Boolean,
    useBottomSheetLayout: Boolean, // true on COMPACT Android/iOS, false on MEDIUM/EXPANDED desktop modal
    animatorsEnabled: Boolean,
    onSelectProtocol: (TransferProtocol) -> Unit,
    onRefreshProbe: () -> Unit,
    onConfirmSend: (TransferProtocol) -> Unit,
    onDismiss: () -> Unit,
    peerBadgeLabel: String? = null
) {
    val c = LocalDsColors.current
    val isDark = LocalIsDarkTheme.current
    val availableOptions = remember(availabilities) {
        availabilities.filter { it.status == ProtocolStatus.AVAILABLE }
    }
    val probingOptions = remember(availabilities) {
        availabilities.filter { it.status == ProtocolStatus.PROBING }
    }
    val unavailableOptions = remember(availabilities) {
        availabilities.filter { it.status == ProtocolStatus.UNAVAILABLE }
    }
    val resolvedSelection = remember(availableOptions, selectedProtocol) {
        availableOptions.firstOrNull { it.protocol == selectedProtocol }
            ?: availableOptions.firstOrNull { it.recommended }
            ?: availableOptions.firstOrNull()
    }
    val previewProtocol = resolvedSelection?.protocol ?: probingOptions.firstOrNull()?.protocol
    var unavailableExpanded by rememberSaveable(peerName) { mutableStateOf(true) }

    if (!visible) return

    var contentVisible by remember(visible) { mutableStateOf(!animatorsEnabled) }
    LaunchedEffect(visible, animatorsEnabled) {
        contentVisible = true
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
    Box(modifier = Modifier.fillMaxSize()) {
        AnimatedVisibility(
            visible = contentVisible,
            enter = if (animatorsEnabled) fadeIn(tween(durationMillis = 220, easing = DsMotion.EaseOut)) else EnterTransition.None,
            exit = if (animatorsEnabled) fadeOut(tween(durationMillis = 150, easing = DsMotion.EaseExit)) else ExitTransition.None
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = if (isDark) 0.56f else 0.32f))
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = onDismiss
                    )
            )
        }

        val containerEnter = if (!animatorsEnabled) {
            EnterTransition.None
        } else if (useBottomSheetLayout) {
            slideInVertically(
                animationSpec = spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = 420f),
                initialOffsetY = { fullHeight -> (fullHeight * 0.45f).toInt() }
            ) + fadeIn(tween(durationMillis = 220, easing = DsMotion.EaseOut))
        } else {
            scaleIn(
                initialScale = 0.98f,
                animationSpec = spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = 420f)
            ) + fadeIn(tween(durationMillis = 200, easing = DsMotion.EaseOut))
        }

        val containerExit = if (!animatorsEnabled) {
            ExitTransition.None
        } else if (useBottomSheetLayout) {
            slideOutVertically(
                animationSpec = tween(durationMillis = 150, easing = DsMotion.EaseExit),
                targetOffsetY = { fullHeight -> (fullHeight * 0.35f).toInt() }
            ) + fadeOut(tween(durationMillis = 150, easing = DsMotion.EaseExit))
        } else {
            scaleOut(
                targetScale = 0.99f,
                animationSpec = tween(durationMillis = 150, easing = DsMotion.EaseExit)
            ) + fadeOut(tween(durationMillis = 150, easing = DsMotion.EaseExit))
        }

        AnimatedVisibility(
            visible = contentVisible,
            enter = containerEnter,
            exit = containerExit,
            modifier = Modifier
                .align(if (useBottomSheetLayout) Alignment.BottomCenter else Alignment.Center)
                .then(
                    if (useBottomSheetLayout) {
                        Modifier.fillMaxWidth().widthIn(max = 520.dp)
                    } else {
                        Modifier.padding(20.dp).widthIn(max = 420.dp).fillMaxWidth()
                    }
                )
        ) {
            val sheetShape = if (useBottomSheetLayout) {
                RoundedCornerShape(topStart = 26.dp, topEnd = 26.dp)
            } else {
                DsShapes.card
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .liquidGlassCard(
                        shape = sheetShape,
                        tintColor = c.surfaceOverlay.copy(alpha = if (isDark) 0.92f else 0.95f),
                        borderColor = c.borderDefault,
                        borderWidth = 1.dp,
                        preserveAlpha = true
                    )
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = {}
                    )
                    .then(if (useBottomSheetLayout) Modifier.navigationBarsPadding() else Modifier)
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    if (useBottomSheetLayout) {
                        Box(
                            modifier = Modifier
                                .align(Alignment.CenterHorizontally)
                                .width(36.dp)
                                .height(4.dp)
                                .clip(CircleShape)
                                .background(c.borderDefault.copy(alpha = 0.75f))
                        )
                    }

                    ProtocolPickerHeader(
                        peerName = peerName,
                        peerBadgeLabel = peerBadgeLabel,
                        payloadSummary = payloadSummary,
                        isProbing = isProbing,
                        useBottomSheetLayout = useBottomSheetLayout,
                        animatorsEnabled = animatorsEnabled,
                        onRefreshProbe = onRefreshProbe
                    )

                    ProtocolTransferPathPreview(
                        peerName = peerName,
                        protocol = previewProtocol,
                        hasAvailableProtocol = availableOptions.isNotEmpty(),
                        isProbing = isProbing,
                        animatorsEnabled = animatorsEnabled
                    )

                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = if (useBottomSheetLayout) 340.dp else 360.dp)
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        if (availableOptions.isNotEmpty()) {
                            availableOptions.forEach { item ->
                                val isSelected = resolvedSelection?.protocol == item.protocol
                                AvailableProtocolCard(
                                    item = item,
                                    isSelected = isSelected,
                                    animatorsEnabled = animatorsEnabled,
                                    onClick = { onSelectProtocol(item.protocol) }
                                )
                            }
                        }

                        if (probingOptions.isNotEmpty()) {
                            probingOptions.forEach { item ->
                                ProbingProtocolRow(
                                    item = item,
                                    animatorsEnabled = animatorsEnabled
                                )
                            }
                        }

                        if (availableOptions.isEmpty() && probingOptions.isEmpty()) {
                            EmptyAvailableProtocolsNotice(isProbing = isProbing)
                        }

                        if (unavailableOptions.isNotEmpty()) {
                            UnavailableProtocolsSection(
                                items = unavailableOptions,
                                expanded = unavailableExpanded,
                                animatorsEnabled = animatorsEnabled,
                                onToggle = { unavailableExpanded = !unavailableExpanded }
                            )
                        }
                    }

                    ProtocolPickerFooter(
                        selectedOption = resolvedSelection,
                        hasAvailable = availableOptions.isNotEmpty(),
                        isProbing = isProbing,
                        animatorsEnabled = animatorsEnabled,
                        onRefreshProbe = onRefreshProbe,
                        onConfirmSend = onConfirmSend,
                        onDismiss = onDismiss
                    )
                }
            }
        }
    }
    }
}

@Composable
private fun ProtocolPickerHeader(
    peerName: String,
    peerBadgeLabel: String? = null,
    payloadSummary: String,
    isProbing: Boolean,
    useBottomSheetLayout: Boolean,
    animatorsEnabled: Boolean,
    onRefreshProbe: () -> Unit
) {
    val c = LocalDsColors.current
    val isWindowFocused = LocalWindowInfo.current.isWindowFocused
    val spinAngleState: State<Float>? = if (animatorsEnabled && isProbing && isWindowFocused) {
        val spinTransition = rememberInfiniteTransition(label = "protocolProbeSpin")
        spinTransition.animateFloat(
            initialValue = 0f,
            targetValue = 360f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 900, easing = LinearEasing),
                repeatMode = RepeatMode.Restart
            ),
            label = "protocolProbeRotation"
        )
    } else {
        null
    }
    val touchSize = if (useBottomSheetLayout) DsSpacing.touchTarget else 40.dp

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = "Send to $peerName",
                    style = DsType.titleMd.copy(fontWeight = FontWeight.Bold),
                    color = c.textPrimary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
                if (!peerBadgeLabel.isNullOrBlank()) {
                    StatusChip(
                        label = peerBadgeLabel,
                        tone = if (peerBadgeLabel == "LocalSend") StatusTone.ACCENT else StatusTone.SUCCESS,
                        showDot = false
                    )
                }
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Box(
                    modifier = Modifier
                        .clip(DsShapes.pill)
                        .background(c.bgAccentSubtle)
                        .border(1.dp, c.borderAccent.copy(alpha = 0.28f), DsShapes.pill)
                        .padding(horizontal = 9.dp, vertical = 3.dp)
                ) {
                    Text(
                        text = payloadSummary,
                        style = DsType.labelMd.copy(
                            fontWeight = FontWeight.SemiBold).tnum(),
                        color = c.textAccent,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                if (isProbing) {
                    Text(
                        text = "Probing links…",
                        style = DsType.labelSm,
                        color = c.textSecondary,
                        maxLines = 1
                    )
                }
            }
        }

        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(touchSize)
                .clip(CircleShape)
                .then(
                    if (!isProbing) {
                        Modifier.protocolCardPress(
                            enabled = true,
                            animatorsEnabled = animatorsEnabled,
                            isSelected = false,
                            role = Role.Button,
                            contentDesc = "Re-probe transfer protocols",
                            onClick = onRefreshProbe
                        )
                    } else {
                        Modifier.semantics {
                            contentDescription = "Probing transfer protocols"
                            disabled()
                        }
                    }
                )
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(34.dp)
                    .clip(CircleShape)
                    .background(c.surfaceSunken)
                    .border(1.dp, c.borderSubtle, CircleShape)
            ) {
                if (isProbing) {
                    if (animatorsEnabled) {
                        Box(
                            modifier = Modifier.graphicsLayer { rotationZ = spinAngleState?.value ?: 0f }
                        ) {
                            QuickVectorIcon(
                                kind = QuickIconKind.REFRESH,
                                tint = c.iconAccent,
                                size = 15.dp
                            )
                        }
                    } else {
                        CircularProgressIndicator(
                            strokeWidth = 2.dp,
                            color = c.iconAccent,
                            modifier = Modifier.size(14.dp)
                        )
                    }
                } else {
                    QuickVectorIcon(
                        kind = QuickIconKind.REFRESH,
                        tint = c.iconDefault,
                        size = 15.dp
                    )
                }
            }
        }
    }
}

@Composable
private fun ProtocolTransferPathPreview(
    peerName: String,
    protocol: TransferProtocol?,
    hasAvailableProtocol: Boolean,
    isProbing: Boolean,
    animatorsEnabled: Boolean
) {
    val c = LocalDsColors.current
    val isWindowFocused = LocalWindowInfo.current.isWindowFocused
    val active = (hasAvailableProtocol || isProbing) && protocol != null
    val conduitActive = animatorsEnabled && active && isWindowFocused

    val accentColor by animateColorAsState(
        targetValue = when (protocol) {
            TransferProtocol.USB_CABLE -> c.catGreen
            TransferProtocol.SAME_WIFI_LAN -> c.bgActionPrimary
            TransferProtocol.WIFI_DIRECT_5GHZ -> c.catTeal
            TransferProtocol.BLE_L2CAP -> c.catIndigo
            TransferProtocol.LOCALSEND_HTTPS -> c.catTeal
            TransferProtocol.QUICK_SHARE_LAN -> c.catGreen
            null -> c.borderDefault
        },
        animationSpec = tween(durationMillis = if (animatorsEnabled) 240 else 0, easing = DsMotion.EaseOut),
        label = "previewAccentColor"
    )

    val phaseState: State<Float>? = if (conduitActive) {
        val phaseTransition = rememberInfiniteTransition(label = "protocolPreviewPhase")
        phaseTransition.animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                animation = tween(
                    durationMillis = when (protocol) {
                        TransferProtocol.USB_CABLE -> 950
                        TransferProtocol.WIFI_DIRECT_5GHZ -> 1150
                        TransferProtocol.SAME_WIFI_LAN -> 1450
                        TransferProtocol.BLE_L2CAP -> 1850
                        TransferProtocol.LOCALSEND_HTTPS -> 1400
                        TransferProtocol.QUICK_SHARE_LAN -> 1350
                    },
                    easing = LinearEasing
                ),
                repeatMode = RepeatMode.Restart
            ),
            label = "protocolPreviewT"
        )
    } else {
        null
    }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(54.dp)
            .clip(DsShapes.control)
            .background(c.surfaceSunken.copy(alpha = 0.85f))
            .border(1.dp, if (active) accentColor.copy(alpha = 0.35f) else c.borderSubtle, DsShapes.control)
            .padding(horizontal = 12.dp),
        contentAlignment = Alignment.Center
    ) {
        Row(
            modifier = Modifier.fillMaxSize(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            PreviewEndpointNode(
                kind = QuickIconKind.DEVICE_LAPTOP,
                accentColor = if (active) accentColor else c.iconSubtle,
                active = active
            )

            val tileSize = 20.dp
            val tilePx = with(LocalDensity.current) { tileSize.toPx() }
            val trackWidthState = remember { mutableIntStateOf(0) }
            val catTeal = c.catTeal
            val primaryColor = c.bgActionPrimary
            val surfaceRaised = c.surfaceRaised
            val borderDefault = c.borderDefault
            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(36.dp)
                    .onSizeChanged { trackWidthState.intValue = it.width },
                contentAlignment = Alignment.CenterStart
            ) {
                Spacer(
                    modifier = Modifier
                        .fillMaxSize()
                        .drawWithCache {
                            val midY = size.height * 0.5f
                            val strokePx = 2.5.dp.toPx()
                            val usbBrush = Brush.horizontalGradient(
                                listOf(accentColor.copy(alpha = 0.7f), accentColor, catTeal)
                            )
                            val wifiBrush = Brush.horizontalGradient(
                                listOf(accentColor.copy(alpha = 0.35f), accentColor, accentColor.copy(alpha = 0.35f))
                            )
                            val wifiDirectBrush = Brush.horizontalGradient(
                                listOf(accentColor.copy(alpha = 0.35f), accentColor, primaryColor)
                            )
                            val bleDash = PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 6.dp.toPx()), 0f)
                            val idleDash = PathEffect.dashPathEffect(floatArrayOf(5.dp.toPx(), 6.dp.toPx()), 0f)
                            val waveStroke = Stroke(width = 1.5.dp.toPx())
                            val routerStroke = Stroke(width = 1.6.dp.toPx())
                            val arcStroke = Stroke(width = 1.6.dp.toPx(), cap = StrokeCap.Round)
                            val travelPx = (size.width - tilePx).coerceAtLeast(0f)
                            onDrawBehind {
                                val t = phaseState?.value ?: 0.5f
                                when (protocol) {
                                    TransferProtocol.USB_CABLE -> {
                                        drawLine(
                                            color = accentColor.copy(alpha = 0.25f),
                                            start = Offset(0f, midY),
                                            end = Offset(size.width, midY),
                                            strokeWidth = 5.dp.toPx(),
                                            cap = StrokeCap.Round
                                        )
                                        drawLine(
                                            brush = usbBrush,
                                            start = Offset(0f, midY),
                                            end = Offset(size.width, midY),
                                            strokeWidth = 3.dp.toPx(),
                                            cap = StrokeCap.Round
                                        )
                                        drawRoundRect(
                                            color = accentColor,
                                            topLeft = Offset(0f, midY - 4.dp.toPx()),
                                            size = Size(6.dp.toPx(), 8.dp.toPx()),
                                            cornerRadius = CornerRadius(2.dp.toPx())
                                        )
                                        drawRoundRect(
                                            color = accentColor,
                                            topLeft = Offset(size.width - 6.dp.toPx(), midY - 4.dp.toPx()),
                                            size = Size(6.dp.toPx(), 8.dp.toPx()),
                                            cornerRadius = CornerRadius(2.dp.toPx())
                                        )
                                    }

                                    TransferProtocol.SAME_WIFI_LAN -> {
                                        val routerX = size.width * 0.5f
                                        val waveRadius = 8.dp.toPx() + (if (conduitActive) t else 0.4f) * 8.dp.toPx()
                                        val waveAlpha = if (conduitActive) (1f - t) * 0.35f else 0.22f
                                        drawLine(
                                            brush = wifiBrush,
                                            start = Offset(0f, midY),
                                            end = Offset(size.width, midY),
                                            strokeWidth = strokePx,
                                            cap = StrokeCap.Round
                                        )
                                        drawCircle(
                                            color = accentColor.copy(alpha = waveAlpha),
                                            radius = waveRadius,
                                            center = Offset(routerX, midY),
                                            style = waveStroke
                                        )
                                        drawCircle(
                                            color = surfaceRaised,
                                            radius = 6.dp.toPx(),
                                            center = Offset(routerX, midY)
                                        )
                                        drawCircle(
                                            color = accentColor,
                                            radius = 6.dp.toPx(),
                                            center = Offset(routerX, midY),
                                            style = routerStroke
                                        )
                                    }

                                    TransferProtocol.WIFI_DIRECT_5GHZ -> {
                                        drawLine(
                                            brush = wifiDirectBrush,
                                            start = Offset(0f, midY),
                                            end = Offset(size.width, midY),
                                            strokeWidth = 3.dp.toPx(),
                                            cap = StrokeCap.Round
                                        )
                                        val arcShift = if (conduitActive) t * 14.dp.toPx() else 0f
                                        for (i in 0..2) {
                                            val x = ((size.width * 0.22f) + i * (size.width * 0.24f) + arcShift) % size.width
                                            drawArc(
                                                color = accentColor.copy(alpha = 0.55f),
                                                startAngle = -50f,
                                                sweepAngle = 100f,
                                                useCenter = false,
                                                topLeft = Offset(x - 6.dp.toPx(), midY - 7.dp.toPx()),
                                                size = Size(12.dp.toPx(), 14.dp.toPx()),
                                                style = arcStroke
                                            )
                                        }
                                    }

                                    TransferProtocol.BLE_L2CAP -> {
                                        drawLine(
                                            color = accentColor.copy(alpha = 0.45f),
                                            start = Offset(0f, midY),
                                            end = Offset(size.width, midY),
                                            strokeWidth = 2.dp.toPx(),
                                            cap = StrokeCap.Round,
                                            pathEffect = bleDash
                                        )
                                        if (conduitActive) {
                                            val pulseX = t * travelPx + tilePx * 0.5f
                                            drawCircle(
                                                color = accentColor.copy(alpha = (1f - t) * 0.28f),
                                                radius = 12.dp.toPx(),
                                                center = Offset(pulseX, midY)
                                            )
                                        }
                                    }

                                    TransferProtocol.LOCALSEND_HTTPS,
                                    TransferProtocol.QUICK_SHARE_LAN -> {
                                        val midX = size.width * 0.5f
                                        val waveRadius = 7.dp.toPx() + (if (conduitActive) t else 0.4f) * 7.dp.toPx()
                                        val waveAlpha = if (conduitActive) (1f - t) * 0.35f else 0.22f
                                        drawLine(
                                            brush = wifiBrush,
                                            start = Offset(0f, midY),
                                            end = Offset(size.width, midY),
                                            strokeWidth = strokePx,
                                            cap = StrokeCap.Round
                                        )
                                        drawCircle(
                                            color = accentColor.copy(alpha = waveAlpha),
                                            radius = waveRadius,
                                            center = Offset(midX, midY),
                                            style = waveStroke
                                        )
                                    }

                                    null -> {
                                        drawLine(
                                            color = borderDefault,
                                            start = Offset(0f, midY),
                                            end = Offset(size.width, midY),
                                            strokeWidth = 2.dp.toPx(),
                                            cap = StrokeCap.Round,
                                            pathEffect = idleDash
                                        )
                                    }
                                }
                            }
                        }
                )

                if (protocol != null && (hasAvailableProtocol || isProbing)) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .size(tileSize)
                            .graphicsLayer {
                                val t = phaseState?.value ?: 0.5f
                                val travelPx = (trackWidthState.intValue.toFloat() - tilePx).coerceAtLeast(0f)
                                val packetX = t * travelPx
                                val packetLift = if (conduitActive) (-sin(t * PI) * 3.dp.toPx()).toFloat() else 0f
                                translationX = packetX
                                translationY = packetLift
                            }
                            .clip(RoundedCornerShape(6.dp))
                            .background(accentColor)
                            .border(0.75.dp, Color.White.copy(alpha = 0.55f), RoundedCornerShape(6.dp))
                    ) {
                        ProtocolGlyphIcon(
                            protocol = protocol,
                            tint = Color.White,
                            size = 11.dp
                        )
                    }
                }
            }

            PreviewEndpointNode(
                kind = if (peerName.lowercase().let {
                        it.contains("mac") || it.contains("book") || it.contains("desktop") || it.contains("linux") || it.contains("pc")
                    }) QuickIconKind.DEVICE_LAPTOP else QuickIconKind.DEVICE_PHONE,
                accentColor = if (active) accentColor else c.iconSubtle,
                active = active
            )
        }
    }
}

@Composable
private fun PreviewEndpointNode(
    kind: QuickIconKind,
    accentColor: Color,
    active: Boolean
) {
    val c = LocalDsColors.current
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(32.dp)
            .clip(DsShapes.inner)
            .background(if (active) accentColor.copy(alpha = 0.14f) else c.surfaceRaised)
            .border(1.dp, if (active) accentColor.copy(alpha = 0.42f) else c.borderSubtle, DsShapes.inner)
    ) {
        QuickVectorIcon(
            kind = kind,
            tint = if (active) accentColor else c.iconSubtle,
            size = 16.dp
        )
    }
}

@Composable
private fun AvailableProtocolCard(
    item: ProtocolAvailability,
    isSelected: Boolean,
    animatorsEnabled: Boolean,
    onClick: () -> Unit
) {
    val c = LocalDsColors.current
    val borderColor by animateColorAsState(
        targetValue = if (isSelected) c.borderAccent else c.borderSubtle,
        animationSpec = tween(durationMillis = if (animatorsEnabled) 180 else 0, easing = DsMotion.EaseOut),
        label = "protocolBorderColor"
    )
    val bgColor by animateColorAsState(
        targetValue = if (isSelected) c.bgAccentSubtle.copy(alpha = 0.72f) else c.surfaceRaised,
        animationSpec = tween(durationMillis = if (animatorsEnabled) 180 else 0, easing = DsMotion.EaseOut),
        label = "protocolBgColor"
    )
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(DsShapes.control)
            .background(bgColor)
            .border(
                width = if (isSelected) 1.5.dp else 1.dp,
                color = borderColor,
                shape = DsShapes.control
            )
            .protocolCardPress(
                enabled = true,
                animatorsEnabled = animatorsEnabled,
                isSelected = isSelected,
                contentDesc = null,
                onClick = onClick
            )
            .padding(12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(36.dp)
                .clip(DsShapes.inner)
                .background(if (isSelected) c.bgActionPrimary else c.surfaceSunken)
                .border(
                    width = 1.dp,
                    color = if (isSelected) c.bgActionPrimary else c.borderSubtle,
                    shape = DsShapes.inner
                )
        ) {
            ProtocolGlyphIcon(
                protocol = item.protocol,
                tint = if (isSelected) c.iconOnAction else c.iconAccent,
                size = 18.dp
            )
        }

        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(3.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = item.protocol.displayName,
                    style = DsType.titleXs.copy(fontWeight = FontWeight.SemiBold),
                    color = c.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (item.recommended) {
                    Box(
                        modifier = Modifier
                            .clip(DsShapes.pill)
                            .background(c.bgSuccessSubtle)
                            .border(1.dp, c.bgSuccessBold.copy(alpha = 0.28f), DsShapes.pill)
                            .padding(horizontal = 7.dp, vertical = 2.dp)
                    ) {
                        Text(
                            text = "Recommended",
                            style = DsType.labelSm.copy(fontWeight = FontWeight.SemiBold),
                            color = c.textSuccess,
                            maxLines = 1
                        )
                    }
                }
            }
            if (item.detail.isNotBlank()) {
                Text(
                    text = item.detail,
                    style = DsType.bodySm,
                    color = c.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

        Column(
            horizontalAlignment = Alignment.End,
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            if (item.speedBadge.isNotBlank()) {
                Box(
                    modifier = Modifier
                        .clip(DsShapes.pill)
                        .background(if (isSelected) c.surfaceRaised else c.surfaceSunken)
                        .border(1.dp, if (isSelected) c.borderAccent.copy(alpha = 0.4f) else c.borderSubtle, DsShapes.pill)
                        .padding(horizontal = 8.dp, vertical = 3.dp)
                ) {
                    Text(
                        text = item.speedBadge,
                        style = DsType.labelSm.copy(
                            fontWeight = FontWeight.SemiBold).tnum(),
                        color = if (isSelected) c.textAccent else c.textSecondary,
                        maxLines = 1
                    )
                }
            }
        }

        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(20.dp)
                .clip(CircleShape)
                .background(if (isSelected) c.bgActionPrimary else Color.Transparent)
                .border(
                    width = if (isSelected) 0.dp else 1.5.dp,
                    color = if (isSelected) Color.Transparent else c.borderDefault,
                    shape = CircleShape
                )
        ) {
            if (isSelected) {
                QuickVectorIcon(
                    kind = QuickIconKind.CHECK,
                    tint = c.iconOnAction,
                    size = 12.dp
                )
            }
        }
    }
}

@Composable
private fun ProbingProtocolRow(
    item: ProtocolAvailability,
    animatorsEnabled: Boolean
) {
    val c = LocalDsColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(DsShapes.control)
            .background(c.surfaceSunken.copy(alpha = 0.72f))
            .border(1.dp, c.borderSubtle, DsShapes.control)
            .semantics { disabled() }
            .padding(12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(34.dp)
                .clip(DsShapes.inner)
                .background(c.surfaceRaised)
                .border(1.dp, c.borderSubtle, DsShapes.inner)
        ) {
            ProtocolGlyphIcon(
                protocol = item.protocol,
                tint = c.iconSubtle,
                size = 16.dp
            )
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = item.protocol.displayName,
                style = DsType.titleXs,
                color = c.textSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = item.detail.ifBlank { "Checking availability…" },
                style = DsType.bodySm,
                color = c.textTertiary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        if (animatorsEnabled) {
            CircularProgressIndicator(
                strokeWidth = 2.dp,
                color = c.iconAccent,
                modifier = Modifier.size(15.dp)
            )
        } else {
            Text(
                text = "Checking",
                style = DsType.labelSm,
                color = c.textTertiary
            )
        }
    }
}

@Composable
private fun UnavailableProtocolsSection(
    items: List<ProtocolAvailability>,
    expanded: Boolean,
    animatorsEnabled: Boolean,
    onToggle: () -> Unit
) {
    val c = LocalDsColors.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .then(
                if (animatorsEnabled) {
                    Modifier.animateContentSize(
                        animationSpec = spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = 560f)
                    )
                } else {
                    Modifier
                }
            ),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = DsSpacing.touchTarget)
                .clip(DsShapes.inner)
                .clickable(
                    role = Role.Button,
                    onClick = onToggle
                )
                .padding(horizontal = 4.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = "Unavailable (${items.size})",
                style = DsType.labelMd.copy(fontWeight = FontWeight.SemiBold),
                color = c.textSecondary
            )
            QuickVectorIcon(
                kind = if (expanded) QuickIconKind.CHEVRON_UP else QuickIconKind.CHEVRON_DOWN,
                tint = c.iconSubtle,
                size = 14.dp
            )
        }

        if (expanded) {
            items.forEach { item ->
                UnavailableProtocolRow(item = item)
            }
        }
    }
}

@Composable
private fun UnavailableProtocolRow(item: ProtocolAvailability) {
    val c = LocalDsColors.current
    val reason = item.unavailableReason?.takeIf { it.isNotBlank() } ?: "Unavailable"
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = DsSpacing.touchTarget)
            .clip(DsShapes.control)
            .background(c.surfaceSunken)
            .border(DsSpacing.borderHairline, c.borderSubtle, DsShapes.control)
            .semantics {
                disabled()
                contentDescription = "${item.protocol.displayName}, unavailable: $reason"
            }
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(32.dp)
                .clip(DsShapes.inner)
                .background(c.bgDisabled.copy(alpha = 0.7f))
        ) {
            ProtocolGlyphIcon(
                protocol = item.protocol,
                tint = c.textDisabled,
                size = 16.dp
            )
        }
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(
                text = item.protocol.displayName,
                style = DsType.titleXs,
                color = c.textSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = reason,
                style = DsType.bodySm,
                color = c.textTertiary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun EmptyAvailableProtocolsNotice(isProbing: Boolean) {
    val c = LocalDsColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(DsShapes.control)
            .background(c.bgWarningSubtle.copy(alpha = 0.72f))
            .border(1.dp, c.borderWarning.copy(alpha = 0.4f), DsShapes.control)
            .padding(12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        QuickVectorIcon(
            kind = QuickIconKind.WARNING,
            tint = c.textWarning,
            size = 18.dp
        )
        Text(
            text = if (isProbing) {
                "Checking available links to peer…"
            } else {
                "No transfer links available. Connect a USB cable or join the same Wi-Fi, then Re-check."
            },
            style = DsType.bodySm,
            color = c.textWarning
        )
    }
}

@Composable
private fun ProtocolPickerFooter(
    selectedOption: ProtocolAvailability?,
    hasAvailable: Boolean,
    isProbing: Boolean,
    animatorsEnabled: Boolean,
    onRefreshProbe: () -> Unit,
    onConfirmSend: (TransferProtocol) -> Unit,
    onDismiss: () -> Unit
) {
    val c = LocalDsColors.current
    val ctaText = if (selectedOption != null) {
        "Send via ${selectedOption.protocol.shortLabel}"
    } else {
        "Send via Link"
    }

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        LiquidGlassButton(
            onClick = onDismiss,
            animatorsEnabled = animatorsEnabled,
            shape = DsShapes.pill,
            surfaceColor = c.surfaceSunken,
            shadowElevation = 0.dp,
            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
            modifier = Modifier.defaultMinSize(minHeight = DsSpacing.touchTarget)
        ) {
            Text(
                text = "Cancel",
                style = DsType.labelLg,
                color = c.textSecondary,
                maxLines = 1
            )
        }

        if (!hasAvailable) {
            LiquidGlassButton(
                onClick = onRefreshProbe,
                enabled = !isProbing,
                animatorsEnabled = animatorsEnabled,
                shape = DsShapes.pill,
                surfaceColor = c.bgAccentSubtle,
                shadowElevation = 0.dp,
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                modifier = Modifier.defaultMinSize(minHeight = DsSpacing.touchTarget)
            ) {
                QuickVectorIcon(
                    kind = QuickIconKind.REFRESH,
                    tint = if (!isProbing) c.textAccent else c.textDisabled,
                    size = 14.dp
                )
                Text(
                    text = if (isProbing) "Checking…" else "Re-check",
                    style = DsType.labelLg,
                    color = if (!isProbing) c.textAccent else c.textDisabled,
                    maxLines = 1
                )
            }
        } else {
            Spacer(modifier = Modifier.weight(0.15f))
        }

        LiquidGlassButton(
            onClick = {
                selectedOption?.let { onConfirmSend(it.protocol) }
            },
            enabled = hasAvailable && selectedOption != null,
            animatorsEnabled = animatorsEnabled,
            shape = DsShapes.pill,
            tint = if (hasAvailable && selectedOption != null) c.bgActionPrimary else Color.Unspecified,
            surfaceColor = if (hasAvailable && selectedOption != null) Color.Unspecified else c.bgDisabled.copy(alpha = 0.78f),
            shadowElevation = if (hasAvailable && selectedOption != null) 8.dp else 0.dp,
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
            modifier = Modifier
                .weight(1f)
                .defaultMinSize(minHeight = DsSpacing.touchTarget)
        ) {
            QuickVectorIcon(
                kind = QuickIconKind.SEND,
                tint = if (hasAvailable && selectedOption != null) c.iconOnAction else c.textDisabled,
                size = 15.dp,
                filled = true
            )
            Text(
                text = ctaText,
                style = DsType.labelLg.copy(fontWeight = FontWeight.SemiBold),
                color = if (hasAvailable && selectedOption != null) c.textOnAction else c.textDisabled,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun ProtocolGlyphIcon(
    protocol: TransferProtocol,
    tint: Color,
    size: Dp
) {
    when (protocol) {
        TransferProtocol.SAME_WIFI_LAN -> QuickVectorIcon(kind = QuickIconKind.WIFI_PROXY, tint = tint, size = size)
        TransferProtocol.WIFI_DIRECT_5GHZ -> QuickVectorIcon(kind = QuickIconKind.RECEIVE, tint = tint, size = size)
        TransferProtocol.LOCALSEND_HTTPS -> QuickVectorIcon(kind = QuickIconKind.SHIELD, tint = tint, size = size)
        TransferProtocol.QUICK_SHARE_LAN -> QuickVectorIcon(kind = QuickIconKind.SHARE, tint = tint, size = size)
        TransferProtocol.USB_CABLE -> {
            Spacer(
                modifier = Modifier
                    .size(size)
                    .drawWithCache {
                        val w = this.size.width
                        val h = this.size.height
                        val stroke = Stroke(width = w * 0.11f, cap = StrokeCap.Round, join = StrokeJoin.Round)
                        val plugTopLeft = Offset(w * 0.30f, h * 0.14f)
                        val plugSize = Size(w * 0.40f, h * 0.24f)
                        val plugCorner = CornerRadius(w * 0.06f)
                        val bodyTopLeft = Offset(w * 0.22f, h * 0.38f)
                        val bodySize = Size(w * 0.56f, h * 0.30f)
                        val bodyCorner = CornerRadius(w * 0.10f)
                        val stemStart = Offset(w * 0.50f, h * 0.68f)
                        val stemEnd = Offset(w * 0.50f, h * 0.90f)
                        val stemWidth = w * 0.12f
                        onDrawBehind {
                            drawRoundRect(
                                color = tint,
                                topLeft = plugTopLeft,
                                size = plugSize,
                                cornerRadius = plugCorner,
                                style = stroke
                            )
                            drawRoundRect(
                                color = tint,
                                topLeft = bodyTopLeft,
                                size = bodySize,
                                cornerRadius = bodyCorner,
                                style = stroke
                            )
                            drawLine(
                                color = tint,
                                start = stemStart,
                                end = stemEnd,
                                strokeWidth = stemWidth,
                                cap = StrokeCap.Round
                            )
                        }
                    }
            )
        }
        TransferProtocol.BLE_L2CAP -> {
            Spacer(
                modifier = Modifier
                    .size(size)
                    .drawWithCache {
                        val w = this.size.width
                        val h = this.size.height
                        val path = Path().apply {
                            moveTo(w * 0.30f, h * 0.30f)
                            lineTo(w * 0.72f, h * 0.66f)
                            lineTo(w * 0.50f, h * 0.86f)
                            lineTo(w * 0.50f, h * 0.14f)
                            lineTo(w * 0.72f, h * 0.34f)
                            lineTo(w * 0.30f, h * 0.70f)
                        }
                        val stroke = Stroke(width = w * 0.11f, cap = StrokeCap.Round, join = StrokeJoin.Round)
                        onDrawBehind {
                            drawPath(path = path, color = tint, style = stroke)
                        }
                    }
            )
        }
    }
}

private fun Modifier.protocolCardPress(
    enabled: Boolean,
    animatorsEnabled: Boolean,
    isSelected: Boolean,
    role: Role = Role.RadioButton,
    contentDesc: String? = null,
    onClick: () -> Unit
): Modifier = this
    .then(
        PressScaleElement(
            enabled = enabled,
            pressedScale = PROTOCOL_CARD_PRESS_SCALE,
            animatorsEnabledOverride = animatorsEnabled
        )
    )
    .semantics {
        if (role == Role.RadioButton) {
            selected = isSelected
        }
        if (contentDesc != null) {
            contentDescription = contentDesc
        }
    }
    .clickable(
        enabled = enabled,
        role = role,
        onClick = onClick
    )
