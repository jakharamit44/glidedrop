package io.github.jakharamit44.glidedrop

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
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
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextFieldColors
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ds.tokens.DsMotion
import ds.tokens.LocalDsColors

enum class QuickIconKind {
    SEND, RECEIVE, HISTORY, SETTINGS,
    IMAGE, VIDEO, DOC, AUDIO, LINK, FOLDER,
    SUN, MOON, REFRESH, CLOSE, PLUS, SEARCH, BLUETOOTH, UPLOAD, DOWNLOAD
}

fun Modifier.pressableScale(
    enabled: Boolean = true,
    pressedScale: Float = DsMotion.scalePress,
    role: Role? = Role.Button,
    contentDesc: String? = null,
    onClick: () -> Unit
): Modifier = composed {
    val animatorsEnabled = rememberPlatformAnimatorsEnabled()
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()
    val targetScale = if (isPressed && enabled) pressedScale else 1f
    val scale = if (animatorsEnabled) {
        val animated by animateFloatAsState(
            targetValue = targetScale,
            animationSpec = DsMotion.springEffectsDefault(),
            label = "pressScale"
        )
        animated
    } else {
        targetScale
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
        interactionSource = interactionSource,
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
        focusedLeadingIconColor = c.iconDefault,
        unfocusedLeadingIconColor = c.iconSubtle,
        focusedTrailingIconColor = c.iconDefault,
        unfocusedTrailingIconColor = c.iconSubtle,
        focusedContainerColor = c.surfaceSunken,
        unfocusedContainerColor = c.surfaceSunken
    )
}

// ============================================================================
// Top Bar — Greeting + Device Chip + Day/Dark Quick Switch + Rescan
// ============================================================================
@Composable
fun QuickShareTopBar(
    deviceName: String,
    running: Boolean,
    isDark: Boolean,
    stagedCount: Int,
    onToggleTheme: () -> Unit,
    onRenameClick: () -> Unit,
    onRescanClick: () -> Unit
) {
    val c = LocalDsColors.current
    Surface(
        color = c.surfaceBase,
        modifier = Modifier
            .fillMaxWidth()
            .statusBarsPadding()
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 18.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = timeOfDayGreetingShared(),
                            color = c.textPrimary,
                            fontSize = 21.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (stagedCount > 0) {
                            Surface(
                                color = c.bgAccentSubtle,
                                shape = CircleShape
                            ) {
                                Text(
                                    text = "$stagedCount queued",
                                    color = c.textAccent,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    style = TextStyle(fontFeatureSettings = "tnum"),
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                                )
                            }
                        }
                    }
                    Spacer(modifier = Modifier.height(2.dp))
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .clickable(role = Role.Button, onClick = onRenameClick)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(7.dp)
                                .clip(CircleShape)
                                .background(if (running) c.bgSuccessBold else c.textTertiary)
                        )
                        Text(
                            text = "$deviceName · 5GHz P2P",
                            color = c.textSecondary,
                            fontSize = 12.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                // 1-Tap Day / Dark Theme Button
                Surface(
                    color = c.surfaceRaised,
                    shape = CircleShape,
                    border = BorderStroke(1.dp, c.borderSubtle),
                    modifier = Modifier
                        .size(48.dp)
                        .pressableScale(
                            contentDesc = if (isDark) "Switch to light theme" else "Switch to dark theme",
                            onClick = onToggleTheme
                        )
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        QuickVectorIcon(
                            kind = if (isDark) QuickIconKind.SUN else QuickIconKind.MOON,
                            tint = c.iconDefault,
                            size = 18.dp
                        )
                    }
                }

                // Rescan Radio Button
                Surface(
                    color = c.surfaceRaised,
                    shape = CircleShape,
                    border = BorderStroke(1.dp, c.borderSubtle),
                    modifier = Modifier
                        .size(48.dp)
                        .pressableScale(
                            contentDesc = "Rescan nearby devices",
                            onClick = onRescanClick
                        )
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        QuickVectorIcon(
                            kind = QuickIconKind.REFRESH,
                            tint = c.iconAccent,
                            size = 18.dp
                        )
                    }
                }
            }
            HorizontalDivider(color = c.borderSeparator, thickness = 1.dp)
        }
    }
}

// ============================================================================
// Connected / Connecting Live Bridge Card (Sender <-> Receiver + Items | Size | Speed)
// ============================================================================
@Composable
fun LiveConnectionBridgeCard(
    localDeviceName: String,
    progress: TransferProgress,
    onCancel: () -> Unit
) {
    val c = LocalDsColors.current
    val animatorsEnabled = rememberPlatformAnimatorsEnabled()
    val senderName = if (progress.isSending) localDeviceName else progress.peerName.ifEmpty { "Nearby Peer" }
    val receiverName = if (progress.isSending) progress.peerName.ifEmpty { "Nearby Peer" } else localDeviceName
    val targetFraction = (progress.percent / 100f).coerceIn(0f, 1f)
    val animatedFraction = if (animatorsEnabled) {
        val animated by animateFloatAsState(
            targetValue = targetFraction,
            animationSpec = tween(250, easing = LinearOutSlowInEasing),
            label = "transferPct"
        )
        animated
    } else {
        targetFraction
    }
    val shouldAnimateBridge = animatorsEnabled && (progress.isConnecting || progress.speedBytesPerSec > 0L)
    val dashPhaseState: androidx.compose.runtime.State<Float>? = if (shouldAnimateBridge) {
        val pulseTransition = rememberInfiniteTransition(label = "bridgePulse")
        pulseTransition.animateFloat(
            initialValue = 0f,
            targetValue = 36f,
            animationSpec = infiniteRepeatable(
                animation = tween(900, easing = LinearEasing),
                repeatMode = RepeatMode.Restart
            ),
            label = "dashPhase"
        )
    } else {
        null
    }

    Surface(
        color = c.surfaceRaised,
        shape = RoundedCornerShape(20.dp),
        border = BorderStroke(1.dp, c.borderAccent.copy(alpha = 0.45f)),
        shadowElevation = 4.dp,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp)
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    val isFinalizing = !progress.isConnecting && (
                        progress.phase.contains("Finalizing", ignoreCase = true) ||
                            progress.phase.contains("Saving", ignoreCase = true) ||
                            (progress.percent >= 99 && progress.speedBytesPerSec <= 0L)
                        )
                    Box(
                        modifier = Modifier
                            .size(9.dp)
                            .clip(CircleShape)
                            .background(if (progress.isConnecting) c.bgActionPrimary else c.bgSuccessBold)
                    )
                    Text(
                        text = when {
                            progress.isConnecting -> "Connecting\u2026"
                            isFinalizing -> "Finalizing\u2026"
                            else -> "Connected"
                        },
                        color = c.textPrimary,
                        fontWeight = FontWeight.Bold,
                        fontSize = 16.sp,
                        maxLines = 1
                    )
                }
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .clip(CircleShape)
                        .pressableScale(
                            contentDesc = "Cancel active transfer",
                            onClick = onCancel
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    Surface(
                        color = c.bgNeutralSubtle,
                        shape = CircleShape,
                        modifier = Modifier.size(32.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            QuickVectorIcon(kind = QuickIconKind.CLOSE, tint = c.textSecondary, size = 14.dp)
                        }
                    }
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                PeerAvatarNode(
                    title = senderName,
                    badgeColor = c.bgAccentSubtle,
                    textColor = c.textAccent,
                    modifier = Modifier.width(92.dp)
                )

                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(52.dp),
                    contentAlignment = Alignment.Center
                ) {
                    val arcColor = c.borderAccent
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        val dashPhase = dashPhaseState?.value ?: 0f
                        val p = Path().apply {
                            moveTo(8f, size.height * 0.65f)
                            quadraticTo(
                                size.width * 0.5f,
                                0f,
                                size.width - 8f,
                                size.height * 0.65f
                            )
                        }
                        drawPath(
                            path = p,
                            color = arcColor,
                            style = Stroke(
                                width = 2.dp.toPx(),
                                cap = StrokeCap.Round,
                                pathEffect = PathEffect.dashPathEffect(floatArrayOf(10f, 8f), -dashPhase)
                            )
                        )
                    }
                    Surface(
                        color = c.bgAccentSubtle,
                        shape = RoundedCornerShape(10.dp),
                        border = BorderStroke(1.dp, c.borderAccent.copy(alpha = 0.5f)),
                        modifier = Modifier.size(34.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            QuickVectorIcon(
                                kind = if (progress.isSending) QuickIconKind.UPLOAD else QuickIconKind.DOWNLOAD,
                                tint = c.iconAccent,
                                size = 17.dp
                            )
                        }
                    }
                }

                PeerAvatarNode(
                    title = receiverName,
                    badgeColor = c.bgSuccessSubtle,
                    textColor = c.textSuccess,
                    modifier = Modifier.width(92.dp)
                )
            }

            Text(
                text = progress.phase.ifEmpty {
                    if (progress.isConnecting) "Establishing 5GHz P2P link\u2026"
                    else if (progress.isSending) "Sending files"
                    else "Receiving files"
                },
                color = if (progress.isConnecting) c.textAccent else c.textSecondary,
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                textAlign = TextAlign.Center,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.fillMaxWidth()
            )

            Surface(
                color = c.bgActionPrimary,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 10.dp, horizontal = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    MetricColumn(
                        label = "Items",
                        value = "${progress.fileCount} ${if (progress.fileCount == 1) "file" else "files"}",
                        textColor = c.textOnAction,
                        modifier = Modifier.weight(0.85f)
                    )
                    Box(
                        modifier = Modifier
                            .width(1.dp)
                            .height(26.dp)
                            .background(c.textOnAction.copy(alpha = 0.25f))
                    )
                    MetricColumn(
                        label = "Size",
                        value = when {
                            progress.isConnecting && progress.totalBytes > 0L -> formatBytesShared(progress.totalBytes)
                            progress.isConnecting -> "Preparing\u2026"
                            else -> "${formatBytesShared(progress.doneBytes)} / ${formatBytesShared(progress.totalBytes)}"
                        },
                        textColor = c.textOnAction,
                        modifier = Modifier.weight(1.4f)
                    )
                    Box(
                        modifier = Modifier
                            .width(1.dp)
                            .height(26.dp)
                            .background(c.textOnAction.copy(alpha = 0.25f))
                    )
                    MetricColumn(
                        label = "Speed",
                        value = when {
                            progress.isConnecting -> "Handshake\u2026"
                            progress.speedBytesPerSec <= 0L && progress.percent >= 99 -> "Finalizing\u2026"
                            progress.speedBytesPerSec <= 0L -> "Starting\u2026"
                            else -> formatSpeedShared(progress.speedBytesPerSec)
                        },
                        textColor = c.textOnAction,
                        modifier = Modifier.weight(0.95f)
                    )
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = middleTruncateShared(progress.label, 32),
                        color = c.textPrimary,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = if (progress.isConnecting) {
                            "Connecting\u2026"
                        } else if (progress.etaSeconds > 0L) {
                            val etaText = formatDurationShared(progress.etaSeconds)
                            if (etaText.isNotEmpty()) "${progress.percent}% · $etaText left" else "${progress.percent}%"
                        } else {
                            "${progress.percent}%"
                        },
                        color = c.textSecondary,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        style = TextStyle(fontFeatureSettings = "tnum")
                    )
                }

                if (progress.isConnecting) {
                    if (animatorsEnabled) {
                        LinearProgressIndicator(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(6.dp)
                                .clip(CircleShape),
                            color = c.bgActionPrimary,
                            trackColor = c.bgAccentSubtle
                        )
                    } else {
                        LinearProgressIndicator(
                            progress = { 0.35f },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(6.dp)
                                .clip(CircleShape),
                            color = c.bgActionPrimary,
                            trackColor = c.bgAccentSubtle
                        )
                    }
                } else {
                    LinearProgressIndicator(
                        progress = { animatedFraction },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(6.dp)
                            .clip(CircleShape),
                        color = c.bgActionPrimary,
                        trackColor = c.bgAccentSubtle
                    )
                }
            }
        }
    }
}

@Composable
fun PeerAvatarNode(
    title: String,
    badgeColor: Color,
    textColor: Color,
    modifier: Modifier = Modifier
) {
    val c = LocalDsColors.current
    val initial = title.trim().firstOrNull()?.uppercaseChar()?.toString() ?: "D"
    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        Surface(
            color = badgeColor,
            shape = CircleShape,
            border = BorderStroke(1.5.dp, textColor.copy(alpha = 0.35f)),
            modifier = Modifier.size(48.dp)
        ) {
            Box(contentAlignment = Alignment.Center) {
                Text(
                    text = initial,
                    color = textColor,
                    fontWeight = FontWeight.Bold,
                    fontSize = 19.sp
                )
            }
        }
        Text(
            text = title,
            color = c.textPrimary,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center
        )
    }
}

@Composable
fun MetricColumn(
    label: String,
    value: String,
    textColor: Color,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier.padding(horizontal = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        Text(
            text = label,
            color = textColor.copy(alpha = 0.8f),
            fontSize = 11.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1
        )
        Text(
            text = value,
            color = textColor,
            fontSize = if (value.length > 14) 11.sp else 12.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            style = TextStyle(fontFeatureSettings = "tnum")
        )
    }
}

@Composable
fun StorageOverviewCard(storageState: StorageState) {
    val c = LocalDsColors.current
    val storage = when (storageState) {
        is StorageState.Available -> storageState.breakdown
        StorageState.Loading -> return
        StorageState.Unavailable -> {
            Surface(
                color = c.surfaceRaised,
                shape = RoundedCornerShape(20.dp),
                border = BorderStroke(1.dp, c.borderSubtle),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "Internal Storage",
                        color = c.textPrimary,
                        fontWeight = FontWeight.Bold,
                        fontSize = 15.sp
                    )
                    Text(
                        text = GlideDropStrings.STORAGE_UNAVAILABLE,
                        color = c.textTertiary,
                        fontSize = 12.sp
                    )
                }
            }
            return
        }
    }
    val rawUsedRatio = (storage.usedBytes.toFloat() / storage.totalBytes.coerceAtLeast(1L).toFloat()).coerceIn(0f, 1f)
    val usedPct = (rawUsedRatio * 100f).toInt().coerceIn(0, 100)
    val freePct = (100 - usedPct).coerceIn(0, 100)
    val usedGb = storage.usedBytes.toDouble() / (1024.0 * 1024.0 * 1024.0)
    val freeGb = storage.freeBytes.toDouble() / (1024.0 * 1024.0 * 1024.0)
    val totalGb = storage.totalBytes.toDouble() / (1024.0 * 1024.0 * 1024.0)

    Surface(
        color = c.surfaceRaised,
        shape = RoundedCornerShape(20.dp),
        border = BorderStroke(1.dp, c.borderSubtle),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(18.dp)
        ) {
            Box(
                modifier = Modifier.size(104.dp),
                contentAlignment = Alignment.Center
            ) {
                val trackColor = c.surfaceSunken
                val usedColor = c.bgActionPrimary
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val strokeW = 11.dp.toPx()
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
                    if (rawUsedRatio > 0f) {
                        drawArc(
                            color = usedColor,
                            startAngle = -90f,
                            sweepAngle = rawUsedRatio * 360f,
                            useCenter = false,
                            topLeft = Offset(inset, inset),
                            size = arcSize,
                            style = Stroke(width = strokeW, cap = StrokeCap.Round)
                        )
                    }
                }
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        text = formatGigabytes1Decimal(freeGb),
                        color = c.textPrimary,
                        fontWeight = FontWeight.Bold,
                        fontSize = 14.sp,
                        style = TextStyle(fontFeatureSettings = "tnum")
                    )
                    Text(
                        text = "Available",
                        color = c.textTertiary,
                        fontSize = 10.sp
                    )
                }
            }

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = "Internal Storage",
                    color = c.textPrimary,
                    fontWeight = FontWeight.Bold,
                    fontSize = 15.sp
                )
                Text(
                    text = "${formatGigabytes1Decimal(freeGb)} free of ${formatGigabytes0Decimal(totalGb)}",
                    color = c.textSecondary,
                    fontSize = 12.sp,
                    style = TextStyle(fontFeatureSettings = "tnum")
                )
                Spacer(modifier = Modifier.height(2.dp))
                StorageLegendDot(
                    color = c.bgActionPrimary,
                    label = "Used · ${formatGigabytes1Decimal(usedGb)} ($usedPct%)"
                )
                StorageLegendDot(
                    color = c.surfaceSunken,
                    label = "Free · ${formatGigabytes1Decimal(freeGb)} ($freePct%)"
                )
            }
        }
    }
}

@Composable
fun StorageLegendDot(color: Color, label: String) {
    val c = LocalDsColors.current
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(7.dp)
    ) {
        Box(
            modifier = Modifier
                .size(8.dp)
                .clip(RoundedCornerShape(2.dp))
                .background(color)
        )
        Text(text = label, color = c.textSecondary, fontSize = 11.sp, maxLines = 1)
    }
}

@Composable
fun ThemeOptionButton(
    label: String,
    selected: Boolean,
    icon: QuickIconKind?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val c = LocalDsColors.current
    Surface(
        color = if (selected) c.bgActionPrimary else c.surfaceSunken,
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(1.dp, if (selected) c.bgActionPrimary else c.borderSubtle),
        modifier = modifier
            .defaultMinSize(minHeight = 48.dp)
            .pressableScale(onClick = onClick)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center
        ) {
            if (icon != null) {
                QuickVectorIcon(
                    kind = icon,
                    tint = if (selected) c.textOnAction else c.textSecondary,
                    size = 15.dp
                )
                Spacer(modifier = Modifier.width(6.dp))
            }
            Text(
                text = label,
                color = if (selected) c.textOnAction else c.textPrimary,
                fontWeight = FontWeight.SemiBold,
                fontSize = 13.sp
            )
        }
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
    Surface(
        color = if (selected) c.bgActionPrimary else c.surfaceRaised,
        shape = RoundedCornerShape(10.dp),
        border = BorderStroke(1.dp, if (selected) c.bgActionPrimary else c.borderSubtle),
        modifier = modifier
            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
            .pressableScale(onClick = onClick)
    ) {
        Box(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = label,
                color = if (selected) c.textOnAction else c.textSecondary,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1
            )
        }
    }
}

@Composable
fun RadioReadinessCard(
    btEnabled: Boolean,
    wifiEnabled: Boolean,
    permsGranted: Boolean,
    onEnableBluetooth: () -> Unit,
    onEnableWifi: () -> Unit,
    onGrantPerms: () -> Unit
) {
    val c = LocalDsColors.current
    Surface(
        color = c.bgWarningSubtle,
        shape = RoundedCornerShape(14.dp),
        border = BorderStroke(1.dp, c.borderWarning),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = when {
                    !permsGranted -> "Bluetooth & Nearby Wi-Fi permissions required"
                    !btEnabled -> "Bluetooth is off"
                    else -> "Wi-Fi is off (needed for 5GHz speed)"
                },
                color = c.textWarning,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f)
            )
            Spacer(modifier = Modifier.width(8.dp))
            val readinessActionLabel = when {
                !permsGranted -> "Grant"
                !btEnabled -> "Turn On"
                else -> "Enable"
            }
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .clickable(role = Role.Button) {
                        when {
                            !permsGranted -> onGrantPerms()
                            !btEnabled -> onEnableBluetooth()
                            else -> onEnableWifi()
                        }
                    }
                    .padding(horizontal = 8.dp)
            ) {
                Text(
                    text = readinessActionLabel,
                    color = c.textAccent,
                    fontWeight = FontWeight.Bold,
                    fontSize = 12.sp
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
// Bottom Navigation Bar — 4 Separate Tabs: Send, Receive, History, Settings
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
    Surface(
        color = c.surfaceNav,
        modifier = Modifier
            .fillMaxWidth()
            .navigationBarsPadding()
    ) {
        Column {
            HorizontalDivider(color = c.borderSeparator, thickness = 1.dp)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.SpaceAround,
                verticalAlignment = Alignment.CenterVertically
            ) {
                BottomNavTabItem(
                    label = "Send",
                    icon = QuickIconKind.SEND,
                    badge = if (stagedCount > 0) stagedCount.toString() else null,
                    selected = activeTab == 0,
                    onClick = { onSelectTab(0) },
                    modifier = Modifier.weight(1f)
                )
                BottomNavTabItem(
                    label = "Receive",
                    icon = QuickIconKind.RECEIVE,
                    badge = if (peerCount > 0) peerCount.toString() else null,
                    selected = activeTab == 1,
                    onClick = { onSelectTab(1) },
                    modifier = Modifier.weight(1f)
                )
                BottomNavTabItem(
                    label = "History",
                    icon = QuickIconKind.HISTORY,
                    badge = if (historyCount > 0) historyCount.coerceAtMost(99).toString() else null,
                    selected = activeTab == 2,
                    onClick = { onSelectTab(2) },
                    modifier = Modifier.weight(1f)
                )
                BottomNavTabItem(
                    label = "Settings",
                    icon = QuickIconKind.SETTINGS,
                    badge = null,
                    selected = activeTab == 3,
                    onClick = { onSelectTab(3) },
                    modifier = Modifier.weight(1f)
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
    modifier: Modifier = Modifier
) {
    val c = LocalDsColors.current
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .pressableScale(onClick = onClick)
            .padding(vertical = 5.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(3.dp)
    ) {
        Box {
            Surface(
                color = if (selected) c.bgAccentSubtle else Color.Transparent,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.size(width = 48.dp, height = 28.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    QuickVectorIcon(
                        kind = icon,
                        tint = if (selected) c.iconAccent else c.iconSubtle,
                        size = 18.dp
                    )
                }
            }
            if (badge != null) {
                Surface(
                    color = c.bgActionPrimary,
                    shape = CircleShape,
                    modifier = Modifier.align(Alignment.TopEnd)
                ) {
                    Text(
                        text = badge,
                        color = Color.White,
                        fontSize = 9.sp,
                        fontWeight = FontWeight.Bold,
                        style = TextStyle(fontFeatureSettings = "tnum"),
                        modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp)
                    )
                }
            }
        }
        Text(
            text = label,
            color = if (selected) c.textAccent else c.textSecondary,
            fontSize = 11.sp,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            maxLines = 1
        )
    }
}

// ============================================================================
// Clean Custom Vector Icons (Zero external icon-pack bloat, works on all KMP targets)
// ============================================================================
@Composable
fun QuickVectorIcon(
    kind: QuickIconKind,
    tint: Color,
    size: Dp,
    contentDesc: String? = null
) {
    val iconModifier = if (contentDesc != null) {
        Modifier
            .size(size)
            .semantics { contentDescription = contentDesc }
    } else {
        Modifier.size(size)
    }
    Canvas(modifier = iconModifier) {
        val w = this.size.width
        val h = this.size.height
        val sw = (w * 0.095f).coerceAtLeast(1.6.dp.toPx())
        val stroke = Stroke(width = sw, cap = StrokeCap.Round, join = StrokeJoin.Round)

        when (kind) {
            QuickIconKind.SEND -> {
                val p = Path().apply {
                    moveTo(w * 0.14f, h * 0.48f)
                    lineTo(w * 0.86f, h * 0.16f)
                    lineTo(w * 0.56f, h * 0.86f)
                    lineTo(w * 0.44f, h * 0.56f)
                    close()
                }
                drawPath(p, color = tint, style = stroke)
            }
            QuickIconKind.RECEIVE, QuickIconKind.DOWNLOAD -> {
                drawLine(tint, Offset(w * 0.5f, h * 0.16f), Offset(w * 0.5f, h * 0.66f), strokeWidth = sw, cap = StrokeCap.Round)
                val arrow = Path().apply {
                    moveTo(w * 0.28f, h * 0.46f)
                    lineTo(w * 0.5f, h * 0.68f)
                    lineTo(w * 0.72f, h * 0.46f)
                }
                drawPath(arrow, color = tint, style = stroke)
                drawLine(tint, Offset(w * 0.2f, h * 0.84f), Offset(w * 0.8f, h * 0.84f), strokeWidth = sw, cap = StrokeCap.Round)
            }
            QuickIconKind.UPLOAD -> {
                drawLine(tint, Offset(w * 0.5f, h * 0.68f), Offset(w * 0.5f, h * 0.2f), strokeWidth = sw, cap = StrokeCap.Round)
                val arrow = Path().apply {
                    moveTo(w * 0.28f, h * 0.42f)
                    lineTo(w * 0.5f, h * 0.18f)
                    lineTo(w * 0.72f, h * 0.42f)
                }
                drawPath(arrow, color = tint, style = stroke)
                drawLine(tint, Offset(w * 0.2f, h * 0.84f), Offset(w * 0.8f, h * 0.84f), strokeWidth = sw, cap = StrokeCap.Round)
            }
            QuickIconKind.HISTORY -> {
                drawCircle(color = tint, radius = w * 0.38f, center = Offset(w * 0.5f, h * 0.5f), style = stroke)
                val hands = Path().apply {
                    moveTo(w * 0.5f, h * 0.28f)
                    lineTo(w * 0.5f, h * 0.52f)
                    lineTo(w * 0.66f, h * 0.62f)
                }
                drawPath(hands, color = tint, style = stroke)
            }
            QuickIconKind.SETTINGS -> {
                drawCircle(color = tint, radius = w * 0.22f, center = Offset(w * 0.5f, h * 0.5f), style = stroke)
                drawCircle(color = tint, radius = w * 0.38f, center = Offset(w * 0.5f, h * 0.5f), style = Stroke(width = sw * 0.75f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(sw * 1.4f, sw * 1.2f))))
            }
            QuickIconKind.IMAGE -> {
                drawRoundRect(tint, Offset(w * 0.14f, h * 0.18f), Size(w * 0.72f, h * 0.64f), CornerRadius(w * 0.12f), style = stroke)
                drawCircle(tint, radius = w * 0.08f, center = Offset(w * 0.34f, h * 0.38f))
                val mtn = Path().apply {
                    moveTo(w * 0.2f, h * 0.74f)
                    lineTo(w * 0.46f, h * 0.48f)
                    lineTo(w * 0.62f, h * 0.64f)
                    lineTo(w * 0.74f, h * 0.52f)
                    lineTo(w * 0.84f, h * 0.74f)
                }
                drawPath(mtn, color = tint, style = stroke)
            }
            QuickIconKind.VIDEO -> {
                val tri = Path().apply {
                    moveTo(w * 0.34f, h * 0.24f)
                    lineTo(w * 0.78f, h * 0.5f)
                    lineTo(w * 0.34f, h * 0.76f)
                    close()
                }
                drawPath(tri, color = tint, style = stroke)
            }
            QuickIconKind.DOC -> {
                drawRoundRect(tint, Offset(w * 0.2f, h * 0.14f), Size(w * 0.6f, h * 0.72f), CornerRadius(w * 0.1f), style = stroke)
                drawLine(tint, Offset(w * 0.32f, h * 0.38f), Offset(w * 0.68f, h * 0.38f), strokeWidth = sw, cap = StrokeCap.Round)
                drawLine(tint, Offset(w * 0.32f, h * 0.54f), Offset(w * 0.68f, h * 0.54f), strokeWidth = sw, cap = StrokeCap.Round)
                drawLine(tint, Offset(w * 0.32f, h * 0.7f), Offset(w * 0.54f, h * 0.7f), strokeWidth = sw, cap = StrokeCap.Round)
            }
            QuickIconKind.AUDIO -> {
                drawLine(tint, Offset(w * 0.42f, h * 0.7f), Offset(w * 0.42f, h * 0.22f), strokeWidth = sw, cap = StrokeCap.Round)
                drawLine(tint, Offset(w * 0.42f, h * 0.22f), Offset(w * 0.76f, h * 0.16f), strokeWidth = sw, cap = StrokeCap.Round)
                drawLine(tint, Offset(w * 0.76f, h * 0.16f), Offset(w * 0.76f, h * 0.62f), strokeWidth = sw, cap = StrokeCap.Round)
                drawCircle(tint, radius = w * 0.12f, center = Offset(w * 0.3f, h * 0.72f))
                drawCircle(tint, radius = w * 0.12f, center = Offset(w * 0.64f, h * 0.64f))
            }
            QuickIconKind.LINK -> {
                drawRoundRect(tint, Offset(w * 0.14f, h * 0.34f), Size(w * 0.42f, h * 0.32f), CornerRadius(w * 0.16f), style = stroke)
                drawRoundRect(tint, Offset(w * 0.44f, h * 0.34f), Size(w * 0.42f, h * 0.32f), CornerRadius(w * 0.16f), style = stroke)
            }
            QuickIconKind.FOLDER -> {
                val p = Path().apply {
                    moveTo(w * 0.14f, h * 0.26f)
                    lineTo(w * 0.4f, h * 0.26f)
                    lineTo(w * 0.48f, h * 0.36f)
                    lineTo(w * 0.86f, h * 0.36f)
                    lineTo(w * 0.86f, h * 0.78f)
                    lineTo(w * 0.14f, h * 0.78f)
                    close()
                }
                drawPath(p, color = tint, style = stroke)
            }
            QuickIconKind.SUN -> {
                drawCircle(tint, radius = w * 0.22f, center = Offset(w * 0.5f, h * 0.5f), style = stroke)
                drawLine(tint, Offset(w * 0.5f, h * 0.1f), Offset(w * 0.5f, h * 0.2f), strokeWidth = sw, cap = StrokeCap.Round)
                drawLine(tint, Offset(w * 0.5f, h * 0.8f), Offset(w * 0.5f, h * 0.9f), strokeWidth = sw, cap = StrokeCap.Round)
                drawLine(tint, Offset(w * 0.1f, h * 0.5f), Offset(w * 0.2f, h * 0.5f), strokeWidth = sw, cap = StrokeCap.Round)
                drawLine(tint, Offset(w * 0.8f, h * 0.5f), Offset(w * 0.9f, h * 0.5f), strokeWidth = sw, cap = StrokeCap.Round)
            }
            QuickIconKind.MOON -> {
                val crescent = Path().apply {
                    moveTo(w * 0.66f, h * 0.18f)
                    quadraticTo(w * 0.24f, h * 0.28f, w * 0.28f, h * 0.66f)
                    quadraticTo(w * 0.36f, h * 0.88f, w * 0.78f, h * 0.74f)
                    quadraticTo(w * 0.48f, h * 0.66f, w * 0.66f, h * 0.18f)
                }
                drawPath(crescent, color = tint, style = stroke)
            }
            QuickIconKind.REFRESH -> {
                drawArc(tint, startAngle = -35f, sweepAngle = 290f, useCenter = false, topLeft = Offset(w * 0.18f, h * 0.18f), size = Size(w * 0.64f, h * 0.64f), style = stroke)
            }
            QuickIconKind.CLOSE -> {
                drawLine(tint, Offset(w * 0.24f, h * 0.24f), Offset(w * 0.76f, h * 0.76f), strokeWidth = sw, cap = StrokeCap.Round)
                drawLine(tint, Offset(w * 0.76f, h * 0.24f), Offset(w * 0.24f, h * 0.76f), strokeWidth = sw, cap = StrokeCap.Round)
            }
            QuickIconKind.PLUS -> {
                drawLine(tint, Offset(w * 0.5f, h * 0.2f), Offset(w * 0.5f, h * 0.8f), strokeWidth = sw, cap = StrokeCap.Round)
                drawLine(tint, Offset(w * 0.2f, h * 0.5f), Offset(w * 0.8f, h * 0.5f), strokeWidth = sw, cap = StrokeCap.Round)
            }
            QuickIconKind.SEARCH -> {
                drawCircle(tint, radius = w * 0.28f, center = Offset(w * 0.44f, h * 0.44f), style = stroke)
                drawLine(tint, Offset(w * 0.65f, h * 0.65f), Offset(w * 0.84f, h * 0.84f), strokeWidth = sw, cap = StrokeCap.Round)
            }
            QuickIconKind.BLUETOOTH -> {
                val bt = Path().apply {
                    moveTo(w * 0.32f, h * 0.3f)
                    lineTo(w * 0.68f, h * 0.68f)
                    lineTo(w * 0.5f, h * 0.86f)
                    lineTo(w * 0.5f, h * 0.14f)
                    lineTo(w * 0.68f, h * 0.32f)
                    lineTo(w * 0.32f, h * 0.7f)
                }
                drawPath(bt, color = tint, style = stroke)
            }
        }
    }
}
