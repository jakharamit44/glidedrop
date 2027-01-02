package io.github.jakharamit44.glidedrop

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalWindowInfo
import ds.tokens.DsMotion
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import ds.tokens.DsShapes
import ds.tokens.DsSpacing
import ds.tokens.DsType
import ds.tokens.tnum
import ds.tokens.LiquidGlassButton
import ds.tokens.LocalAnimatorsEnabled
import ds.tokens.LocalDsColors
import ds.tokens.LocalIsDarkTheme
import ds.tokens.LocalScrollBottomInset
import ds.tokens.LocalScrollTopInset
import ds.tokens.liquidGlassCard
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

internal fun shouldUseCompactPeerFlow(containerWidthDp: Float): Boolean = containerWidthDp < 360f

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ReceiveRadarTab(
    running: Boolean,
    deviceName: String,
    saveLocationLabel: String,
    autoAccept: Boolean,
    peers: List<GlideDropPeer>,
    p2pStatus: String,
    recentReceived: List<ReceivedItem>,
    windowClass: GlideWindowClass,
    onRequestAutoAcceptChange: (Boolean) -> Unit,
    onRescan: () -> Unit,
    onStartSendToPeer: (GlideDropPeer) -> Unit,
    onCanOpenOrShareHistoryItem: (ReceivedItem) -> Boolean,
    onOpenHistoryItem: (ReceivedItem) -> Unit,
    onViewAllReceived: () -> Unit,
    onScanQr: (() -> Unit)? = null,
    isActiveTabProvider: () -> Boolean = { true }
) {
    val c = LocalDsColors.current
    val isDark = LocalIsDarkTheme.current
    val isWide = windowClass == GlideWindowClass.EXPANDED
    val horizPad = if (isWide) DsSpacing.screenHorizontalWide else DsSpacing.screenHorizontalCompact

    val animatorsEnabled = LocalAnimatorsEnabled.current
    val isWindowFocused = LocalWindowInfo.current.isWindowFocused
    val isActiveTab by remember(isActiveTabProvider) { derivedStateOf { isActiveTabProvider() } }
    val animateRadar = isActiveTab && running && animatorsEnabled && isWindowFocused
    val radarWaveState: State<Float>? = if (animateRadar) {
        val pulseTransition = rememberInfiniteTransition(label = "receiveRadar")
        pulseTransition.animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 2400, easing = DsMotion.EaseOut),
                repeatMode = RepeatMode.Restart
            ),
            label = "radarWave"
        )
    } else {
        null
    }

    @Composable
    fun RadarSurface() {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .liquidGlassCard(shape = DsShapes.feature)
        ) {
            Column(
                modifier = Modifier.padding(DsSpacing.cardPadding),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(DsSpacing.space3)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Nearby devices",
                            style = DsType.titleLg,
                            color = c.textPrimary
                        )
                        Text(
                            text = if (!running) {
                                "Turn on Background P2P Service in Settings to receive."
                            } else {
                                "Keep this screen open while the other device is discoverable."
                            },
                            style = DsType.bodySm,
                            color = c.textSecondary,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    StatusChip(
                        label = when {
                            !running -> "Unavailable"
                            peers.isEmpty() -> "Scanning"
                            else -> "${peers.size} found"
                        },
                        tone = if (!running) StatusTone.NEUTRAL else StatusTone.ACCENT
                    )
                }

                BoxWithConstraints(
                    modifier = Modifier.fillMaxWidth(),
                    contentAlignment = Alignment.Center
                ) {
                    val useCompactFlow = shouldUseCompactPeerFlow(maxWidth.value)
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Box(
                            modifier = Modifier
                                .widthIn(max = 312.dp)
                                .fillMaxWidth()
                                .height(224.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            val accentColor = c.bgActionPrimary
                            Canvas(
                                modifier = Modifier.size(214.dp)
                            ) {
                                val center = Offset(size.width / 2f, size.height / 2f)
                                val maxR = size.minDimension / 2f
                                drawCircle(color = accentColor.copy(alpha = 0.06f), radius = maxR, center = center)
                                drawCircle(color = accentColor.copy(alpha = 0.11f), radius = maxR * 0.72f, center = center)
                                drawCircle(color = accentColor.copy(alpha = 0.18f), radius = maxR * 0.46f, center = center)
                                val wave = radarWaveState?.value
                                if (wave != null) {
                                    val pulseR1 = maxR * (0.30f + 0.70f * wave)
                                    drawCircle(
                                        color = accentColor.copy(alpha = (1f - wave) * 0.34f),
                                        radius = pulseR1,
                                        center = center,
                                        style = Stroke(width = 2.dp.toPx())
                                    )
                                    val wave2 = (wave + 0.5f) % 1f
                                    val pulseR2 = maxR * (0.30f + 0.70f * wave2)
                                    drawCircle(
                                        color = accentColor.copy(alpha = (1f - wave2) * 0.24f),
                                        radius = pulseR2,
                                        center = center,
                                        style = Stroke(width = 1.5.dp.toPx())
                                    )
                                }
                            }

                            LiquidGlassButton(
                                onClick = onRescan,
                                animatorsEnabled = animatorsEnabled,
                                shape = CircleShape,
                                tint = if (running) c.bgActionPrimary.copy(alpha = 0.96f) else Color.Unspecified,
                                surfaceColor = if (running) Color.Unspecified else c.surfaceRaised.copy(alpha = 0.90f),
                                shadowElevation = 10.dp,
                                contentPadding = PaddingValues(0.dp),
                                modifier = Modifier
                                    .size(60.dp)
                                    .semantics { contentDescription = "Scan for nearby devices" }
                            ) {
                                QuickVectorIcon(
                                    kind = QuickIconKind.RECEIVE,
                                    tint = if (running) c.iconOnAction else c.iconSubtle,
                                    size = 25.dp
                                )
                            }

                            if (!useCompactFlow) {
                                peers.take(4).forEachIndexed { idx, radarPeer ->
                                    key(radarPeer.id) {
                                        val cleanTitle = formatPeerDisplayName(radarPeer.name)
                                        val angleRad = (-50.0 + idx * 90.0) * (PI / 180.0)
                                        val orbitRx = 82.dp
                                        val orbitRy = 76.dp
                                        Box(
                                            contentAlignment = Alignment.Center,
                                            modifier = Modifier
                                                .align(Alignment.Center)
                                                .offset {
                                                    IntOffset(
                                                        x = (orbitRx.toPx() * cos(angleRad)).roundToInt(),
                                                        y = (orbitRy.toPx() * sin(angleRad)).roundToInt()
                                                    )
                                                }
                                                .defaultMinSize(minWidth = DsSpacing.touchTarget, minHeight = DsSpacing.touchTarget)
                                                .clip(DsShapes.pill)
                                                .pressableScale(
                                                    role = Role.Button,
                                                    contentDesc = "Discovered $cleanTitle, tap to send files"
                                                ) { onStartSendToPeer(radarPeer) }
                                        ) {
                                            Box(
                                                modifier = Modifier
                                                    .widthIn(max = 148.dp)
                                                    .clip(DsShapes.pill)
                                                    .background(c.surfaceRaised.copy(alpha = if (isDark) 0.90f else 0.94f))
                                                    .border(DsSpacing.borderHairline, c.borderSubtle, DsShapes.pill)
                                            ) {
                                                Row(
                                                    modifier = Modifier.padding(horizontal = 11.dp, vertical = 6.dp),
                                                    verticalAlignment = Alignment.CenterVertically,
                                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                                ) {
                                                    Box(
                                                        modifier = Modifier
                                                            .size(7.dp)
                                                            .clip(CircleShape)
                                                            .background(c.bgActionPrimary)
                                                    )
                                                    Text(
                                                        text = cleanTitle,
                                                        style = DsType.labelMd.copy(fontWeight = FontWeight.SemiBold),
                                                        color = c.textPrimary,
                                                        maxLines = 1,
                                                        overflow = TextOverflow.Ellipsis,
                                                        modifier = Modifier.semantics { contentDescription = cleanTitle }
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                        if (useCompactFlow && peers.isNotEmpty()) {
                            FlowRow(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                peers.take(4).forEach { radarPeer ->
                                    key(radarPeer.id) {
                                        val cleanTitle = formatPeerDisplayName(radarPeer.name)
                                        Box(
                                            contentAlignment = Alignment.Center,
                                            modifier = Modifier
                                                .defaultMinSize(minWidth = DsSpacing.touchTarget, minHeight = DsSpacing.touchTarget)
                                                .clip(DsShapes.pill)
                                                .pressableScale(
                                                    role = Role.Button,
                                                    contentDesc = "Discovered $cleanTitle, tap to send files"
                                                ) { onStartSendToPeer(radarPeer) }
                                        ) {
                                            Box(
                                                modifier = Modifier
                                                    .widthIn(max = 180.dp)
                                                    .clip(DsShapes.pill)
                                                    .background(c.surfaceRaised.copy(alpha = if (isDark) 0.90f else 0.94f))
                                                    .border(DsSpacing.borderHairline, c.borderSubtle, DsShapes.pill)
                                            ) {
                                                Row(
                                                    modifier = Modifier.padding(horizontal = 11.dp, vertical = 6.dp),
                                                    verticalAlignment = Alignment.CenterVertically,
                                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                                ) {
                                                    Box(
                                                        modifier = Modifier
                                                            .size(7.dp)
                                                            .clip(CircleShape)
                                                            .background(c.bgActionPrimary)
                                                    )
                                                    Text(
                                                        text = cleanTitle,
                                                        style = DsType.labelMd.copy(fontWeight = FontWeight.SemiBold),
                                                        color = c.textPrimary,
                                                        maxLines = 1,
                                                        overflow = TextOverflow.Ellipsis,
                                                        modifier = Modifier.semantics { contentDescription = cleanTitle }
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                if (peers.size > 4) {
                    Box(
                        modifier = Modifier
                            .clip(DsShapes.pill)
                            .background(c.surfaceRaised.copy(alpha = if (isDark) 0.84f else 0.88f))
                            .border(DsSpacing.borderHairline, c.borderSubtle, DsShapes.pill)
                    ) {
                        Text(
                            text = "+${peers.size - 4} more",
                            style = DsType.labelSm.copy(
                                fontWeight = FontWeight.SemiBold).tnum(),
                            color = c.textSecondary,
                            maxLines = 1,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                        )
                    }
                }
            }
        }
    }

    @Composable
    fun VisibilityApprovalCard() {
        GroupedSectionCard {
            Column(
                modifier = Modifier.padding(DsSpacing.cardPadding),
                verticalArrangement = Arrangement.spacedBy(DsSpacing.space3)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(DsSpacing.space3)
                ) {
                    Surface(
                        color = c.bgAccentSubtle,
                        shape = DsShapes.control,
                        modifier = Modifier.size(38.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            QuickVectorIcon(kind = QuickIconKind.EYE, tint = c.iconAccent, size = 19.dp)
                        }
                    }
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = "Visible as \"$deviceName\"",
                            style = DsType.titleSm,
                            color = c.textPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = if (autoAccept) {
                                "Saving incoming files directly to $saveLocationLabel."
                            } else {
                                "Ask before saving incoming files to $saveLocationLabel."
                            },
                            style = DsType.bodySm,
                            color = c.textSecondary,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                AnimatedSegmentedControl(
                    options = listOf(
                        SegmentOption(value = false, label = "Ask First"),
                        SegmentOption(value = true, label = "Auto-Accept")
                    ),
                    selectedValue = autoAccept,
                    onSelect = onRequestAutoAcceptChange
                )
            }
        }
    }

    @Composable
    fun ScanQrActionCard() {
        val scanQr = onScanQr ?: return
        GroupedSectionCard {
            SettingRow(
                icon = QuickIconKind.QR_SCAN,
                iconTint = c.iconAccent,
                iconContainer = c.bgAccentSubtle,
                title = "Scan QR Code",
                summary = "Open an encrypted browser share link from another device",
                onClick = scanQr,
                trailing = {
                    Surface(
                        color = c.bgAccentSubtle,
                        shape = DsShapes.pill,
                        border = androidx.compose.foundation.BorderStroke(1.dp, c.borderAccent.copy(alpha = 0.35f))
                    ) {
                        Text(
                            text = "Scan",
                            style = DsType.labelMd.copy(fontWeight = FontWeight.SemiBold),
                            color = c.textAccent,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp)
                        )
                    }
                }
            )
        }
    }

    @Composable
    fun DevicesAndRecentColumn() {
        Column(verticalArrangement = Arrangement.spacedBy(DsSpacing.space3)) {
            SectionHeader(
                title = "Available devices",
                actionLabel = "Rescan",
                onActionClick = onRescan
            )

            if (peers.isEmpty()) {
                EmptyState(
                    icon = QuickIconKind.RECEIVE,
                    title = if (running) "No devices nearby" else "Receiver paused",
                    message = if (running) {
                        "Keep this screen open while the other device is discoverable. Tip: set phone to Everyone for 10 min for Android Quick Share. $p2pStatus"
                    } else {
                        "Enable Background P2P Service in Settings to advertise and discover nearby peers."
                    }
                )
            } else {
                GroupedSectionCard {
                    peers.forEachIndexed { idx, peer ->
                        if (idx > 0) {
                            HorizontalDivider(
                                color = c.borderSeparator,
                                thickness = DsSpacing.borderHairline,
                                modifier = Modifier.padding(horizontal = DsSpacing.cardPadding)
                            )
                        }
                        val cleanName = formatPeerDisplayName(peer.name)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = 60.dp)
                                .padding(start = DsSpacing.cardPadding, top = 8.dp, bottom = 8.dp, end = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(DsSpacing.space3)
                        ) {
                            Surface(
                                color = c.bgAccentSubtle,
                                shape = DsShapes.control,
                                modifier = Modifier.size(38.dp)
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Text(
                                        text = cleanName.firstOrNull()?.uppercase() ?: "D",
                                        style = DsType.titleMd.copy(fontWeight = FontWeight.Bold),
                                        color = c.textAccent
                                    )
                                }
                            }
                            PeerRowIdentityColumn(
                                peer = peer,
                                cleanName = cleanName,
                                nameStyle = DsType.titleSm,
                                modifier = Modifier.weight(1f)
                            )
                            SignalStrengthBars(rssi = peer.rssi)
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .defaultMinSize(minWidth = DsSpacing.touchTarget, minHeight = DsSpacing.touchTarget)
                                    .clip(CircleShape)
                                    .pressableScale { onStartSendToPeer(peer) }
                                    .padding(horizontal = 4.dp)
                            ) {
                                Surface(
                                    color = c.bgAccentSubtle,
                                    shape = DsShapes.pill,
                                    border = androidx.compose.foundation.BorderStroke(1.dp, c.borderAccent.copy(alpha = 0.35f))
                                ) {
                                    Text(
                                        text = "Send",
                                        style = DsType.labelMd.copy(fontWeight = FontWeight.SemiBold),
                                        color = c.textAccent,
                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }

            if (recentReceived.isNotEmpty()) {
                Spacer(modifier = Modifier.height(4.dp))
                SectionHeader(
                    title = "Recently received",
                    actionLabel = "View all",
                    onActionClick = onViewAllReceived
                )
                GroupedSectionCard {
                    recentReceived.forEachIndexed { idx, rx ->
                        if (idx > 0) {
                            HorizontalDivider(
                                color = c.borderSeparator,
                                modifier = Modifier.padding(horizontal = DsSpacing.cardPadding)
                            )
                        }
                        val canOpen = onCanOpenOrShareHistoryItem(rx)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = DsSpacing.rowMinHeight)
                                .pressableScale(pressedScale = 0.985f, role = Role.Button) { onOpenHistoryItem(rx) }
                                .padding(horizontal = DsSpacing.cardPadding, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(DsSpacing.space3)
                        ) {
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .size(38.dp)
                                    .clip(DsShapes.control)
                                    .background(c.bgSuccessBold)
                            ) {
                                QuickVectorIcon(kind = QuickIconKind.DOWNLOAD, tint = c.textOnSuccess, size = 17.dp, filled = true)
                            }
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = middleTruncateShared(rx.title, 32),
                                    style = DsType.bodyMd.copy(fontWeight = FontWeight.Medium),
                                    color = c.textPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.semantics { contentDescription = rx.title }
                                )
                                Text(
                                    text = "From ${rx.peerName} · ${formatBytesShared(rx.sizeBytes)}",
                                    style = DsType.bodySm.tnum(),
                                    color = c.textSecondary,
                                    maxLines = 1
                                )
                            }
                            Text(
                                text = if (canOpen) "Open" else "Copy",
                                style = DsType.labelMd.copy(fontWeight = FontWeight.SemiBold),
                                color = c.textAccent,
                                textAlign = TextAlign.End
                            )
                        }
                    }
                }
            }
        }
    }

    if (isWide) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = horizPad, vertical = DsSpacing.space4),
            horizontalArrangement = Arrangement.spacedBy(DsSpacing.space6)
        ) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(DsSpacing.cardGap)
            ) {
                RadarSurface()
                VisibilityApprovalCard()
                ScanQrActionCard()
            }
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(DsSpacing.cardGap)
            ) {
                DevicesAndRecentColumn()
            }
        }
    } else {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                start = horizPad,
                end = horizPad,
                top = LocalScrollTopInset.current + DsSpacing.space4,
                bottom = LocalScrollBottomInset.current
            ),
            verticalArrangement = Arrangement.spacedBy(DsSpacing.cardGap)
        ) {
            item { RadarSurface() }
            item { VisibilityApprovalCard() }
            if (onScanQr != null) {
                item { ScanQrActionCard() }
            }
            item { DevicesAndRecentColumn() }
        }
    }
}
