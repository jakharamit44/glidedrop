package io.github.jakharamit44.glidedrop

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import ds.tokens.DsShapes
import ds.tokens.DsSpacing
import ds.tokens.DsType
import ds.tokens.LocalDsColors
import ds.tokens.liquidGlassCard

private val QrModuleInk = Color(0xFF0A0F1D)

@Composable
fun QrCodeCanvas(
    data: String,
    modifier: Modifier = Modifier
) {
    val matrix = remember(data) {
        runCatching { QrCodeMatrix.encode(data) }.getOrNull()
    }
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .clip(RoundedCornerShape(14.dp))
            .background(Color.White)
            .padding(10.dp)
    ) {
        if (matrix != null) {
            Canvas(modifier = Modifier.size(164.dp)) {
                val quiet = 2
                val totalModules = matrix.size + quiet * 2
                val cell = size.width / totalModules
                for (r in 0 until matrix.size) {
                    for (c in 0 until matrix.size) {
                        if (matrix.isDark(r, c)) {
                            drawRect(
                                color = QrModuleInk,
                                topLeft = Offset((c + quiet) * cell, (r + quiet) * cell),
                                size = Size(cell + 0.4f, cell + 0.4f)
                            )
                        }
                    }
                }
            }
        } else {
            Text(
                text = "Link ready — copy below",
                style = DsType.bodySm,
                color = QrModuleInk
            )
        }
    }
}

@Composable
fun BrowserShareCreateDialog(
    fileCount: Int,
    totalBytes: Long,
    onDismiss: () -> Unit,
    onStartBrowserShare: (String) -> Unit
) {
    val c = LocalDsColors.current
    var pinDraft by remember { mutableStateOf("") }
    var showPin by remember { mutableStateOf(false) }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(dismissOnBackPress = true, dismissOnClickOutside = true)
    ) {
        Box(
            modifier = Modifier
                .widthIn(max = 420.dp)
                .fillMaxWidth()
                .imePadding()
                .liquidGlassCard(
                    shape = DsShapes.feature,
                    tintColor = c.surfaceOverlay.copy(alpha = if (ds.tokens.LocalIsDarkTheme.current) 0.92f else 0.95f),
                    borderColor = c.borderDefault,
                    borderWidth = 1.dp,
                    preserveAlpha = true
                )
                .padding(DsSpacing.cardPadding)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = "Share via Browser Link",
                    style = DsType.titleMd,
                    color = c.textPrimary
                )
                Text(
                    text = "$fileCount file(s) · ${formatBytesShared(totalBytes)}",
                    style = DsType.bodySm.copy(fontFeatureSettings = "tnum"),
                    color = c.textSecondary
                )
                Text(
                    text = "Optionally lock the link with a PIN. Keys and PIN verification stay in the browser #fragment.",
                    style = DsType.bodySm,
                    color = c.textSecondary
                )
                OutlinedTextField(
                    value = pinDraft,
                    onValueChange = { if (it.length <= 32) pinDraft = it else pinDraft = it.take(32) },
                    singleLine = true,
                    label = { Text("PIN (optional)") },
                    placeholder = { Text("Optional PIN (leave empty for no PIN)", color = c.textTertiary) },
                    visualTransformation = if (showPin) VisualTransformation.None else PasswordVisualTransformation(),
                    colors = glideTextFieldColors(),
                    shape = DsShapes.control,
                    trailingIcon = {
                        IconButton(
                            onClick = { showPin = !showPin },
                            modifier = Modifier.semantics {
                                contentDescription = if (showPin) "Hide PIN" else "Show PIN"
                            }
                        ) {
                            QuickVectorIcon(
                                kind = QuickIconKind.EYE,
                                tint = if (showPin) c.textAccent else c.iconSubtle,
                                size = 18.dp
                            )
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    SecondaryButton(
                        text = "Cancel",
                        onClick = onDismiss,
                        modifier = Modifier.weight(1f)
                    )
                    PrimaryButton(
                        text = "Create Link",
                        icon = QuickIconKind.LINK,
                        onClick = { onStartBrowserShare(pinDraft.trim()) },
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun BrowserShareSheetModal(
    state: SharedBrowserShareState,
    relayWorkerUrl: String,
    onCopyLink: (String) -> Unit,
    onShareLink: ((String) -> Unit)? = null,
    onShareQr: ((String) -> Unit)? = null,
    onSaveQr: ((String) -> Unit)? = null,
    onSaveRelayUrl: (String) -> Unit,
    onStartBrowserShare: ((String) -> Unit)? = null,
    onMinimize: () -> Unit,
    onStopSharing: () -> Unit
) {
    val c = LocalDsColors.current
    var mode by remember(state.roomId) {
        mutableStateOf(if (state.relayConfigured && state.wanUrl.isNotEmpty()) "wan" else "lan")
    }
    var relayDraft by remember(relayWorkerUrl) { mutableStateOf(relayWorkerUrl) }
    var editingRelay by remember(state.roomId, state.relayConfigured) {
        mutableStateOf(!state.relayConfigured)
    }
    var editingPin by remember(state.roomId) { mutableStateOf(false) }
    var pinDraft by remember(state.roomId) { mutableStateOf("") }
    var showPin by remember(state.roomId) { mutableStateOf(false) }

    val isWan = mode == "wan"
    val activeUrl = if (isWan) state.wanUrl else state.localUrl

    Dialog(
        onDismissRequest = onMinimize,
        properties = DialogProperties(dismissOnBackPress = true, dismissOnClickOutside = true)
    ) {
        Box(
            modifier = Modifier
                .widthIn(max = 440.dp)
                .fillMaxWidth()
                .imePadding()
                .liquidGlassCard(
                    shape = DsShapes.feature,
                    tintColor = c.surfaceOverlay.copy(alpha = if (ds.tokens.LocalIsDarkTheme.current) 0.92f else 0.95f),
                    borderColor = c.borderDefault,
                    borderWidth = 1.dp,
                    preserveAlpha = true
                )
                .padding(DsSpacing.cardPadding)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Share via Browser Link",
                            style = DsType.titleMd,
                            color = c.textPrimary
                        )
                        Text(
                            text = "${state.fileCount} file(s) · ${formatBytesShared(state.totalBytes)}",
                            style = DsType.bodySm.copy(fontFeatureSettings = "tnum"),
                            color = c.textSecondary
                        )
                    }
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .defaultMinSize(minWidth = DsSpacing.touchTarget, minHeight = DsSpacing.touchTarget)
                            .pressableScale(
                                pressedScale = 0.94f,
                                role = Role.Button,
                                contentDesc = "Minimize popup and keep sharing active",
                                onClick = onMinimize
                            )
                    ) {
                        Surface(
                            color = c.bgNeutralSubtle,
                            shape = DsShapes.control,
                            modifier = Modifier.size(34.dp)
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                QuickVectorIcon(kind = QuickIconKind.CLOSE, tint = c.iconDefault, size = 15.dp)
                            }
                        }
                    }
                }

                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    StatusChip(
                        label = if (isWan) (if (state.relayConfigured) state.relayStatus else "Setup needed") else "Same Wi-Fi · E2EE TLS",
                        tone = if (isWan && !state.relayConfigured) StatusTone.WARNING else StatusTone.SUCCESS
                    )
                    if (state.pinProtected) {
                        StatusChip(
                            label = "PIN Protected",
                            tone = StatusTone.ACCENT,
                            showDot = false
                        )
                    }
                }

                Surface(
                    color = c.bgSuccessSubtle.copy(alpha = 0.55f),
                    shape = DsShapes.control,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        QuickVectorIcon(kind = QuickIconKind.SHIELD, tint = c.textSuccess, size = 16.dp)
                        Text(
                            text = if (isWan) {
                                "End-to-End Encrypted (AES-256-GCM + HMAC) with zero browser cert prompts. Key stays in QR link."
                            } else {
                                "LAN TLS 1.3 · Self-signed cert (in browser click Advanced -> Proceed; Cert ID: ${state.localCertPin.ifBlank { "Ephemeral" }}). Use Cloudflare Relay for no warning."
                            },
                            style = DsType.labelSm.copy(fontFeatureSettings = "tnum"),
                            color = c.textPrimary
                        )
                    }
                }

                AnimatedSegmentedControl(
                    options = listOf(
                        SegmentOption("lan", "Same Wi-Fi"),
                        SegmentOption("wan", "Cloudflare Relay")
                    ),
                    selectedValue = mode,
                    onSelect = { mode = it }
                )

                if (isWan && (!state.relayConfigured || editingRelay)) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(DsShapes.control)
                            .background(c.surfaceRaised.copy(alpha = 0.55f))
                            .border(DsSpacing.borderHairline, c.borderSubtle, DsShapes.control)
                            .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = "Cloudflare Worker URL (Free Tier)",
                            style = DsType.titleXs,
                            color = c.textPrimary
                        )
                        Text(
                            text = "Deploy workers/glidedrop-relay with Wrangler and paste its URL here. Keys stay in #fragment and never reach Cloudflare.",
                            style = DsType.bodySm,
                            color = c.textSecondary
                        )
                        OutlinedTextField(
                            value = relayDraft,
                            onValueChange = { relayDraft = it },
                            singleLine = true,
                            label = { Text("Relay URL") },
                            placeholder = { Text("https://glidedrop-relay.yourname.workers.dev", color = c.textTertiary) },
                            colors = glideTextFieldColors(),
                            shape = DsShapes.control,
                            modifier = Modifier.fillMaxWidth()
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            if (state.relayConfigured) {
                                SecondaryButton(
                                    text = "Cancel",
                                    onClick = { editingRelay = false },
                                    modifier = Modifier.weight(1f)
                                )
                            }
                            PrimaryButton(
                                text = "Save & Connect",
                                enabled = relayDraft.trim().isNotEmpty(),
                                onClick = {
                                    onSaveRelayUrl(relayDraft.trim())
                                    editingRelay = false
                                },
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                } else if (activeUrl.isNotEmpty()) {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        QrCodeCanvas(data = activeUrl)
                        Surface(
                            color = c.surfaceRaised.copy(alpha = 0.55f),
                            shape = DsShapes.control,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = activeUrl,
                                style = DsType.labelSm.copy(fontFamily = FontFamily.Monospace),
                                color = c.textSecondary,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(10.dp)
                            )
                        }
                        if (onShareQr != null && onShareLink != null) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                PrimaryButton(
                                    text = "Share QR",
                                    icon = QuickIconKind.QR_CODE,
                                    onClick = { onShareQr(activeUrl) },
                                    modifier = Modifier.weight(1f)
                                )
                                SecondaryButton(
                                    text = "Share Link",
                                    icon = QuickIconKind.SHARE,
                                    onClick = { onShareLink(activeUrl) },
                                    modifier = Modifier.weight(1f)
                                )
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                SecondaryButton(
                                    text = "Copy Link",
                                    icon = QuickIconKind.COPY,
                                    onClick = { onCopyLink(activeUrl) },
                                    modifier = Modifier.weight(1f)
                                )
                                if (onSaveQr != null) {
                                    SecondaryButton(
                                        text = "Save QR",
                                        icon = QuickIconKind.IMAGE,
                                        onClick = { onSaveQr(activeUrl) },
                                        modifier = Modifier.weight(1f)
                                    )
                                } else if (isWan) {
                                    SecondaryButton(
                                        text = "Relay URL",
                                        onClick = { editingRelay = true },
                                        modifier = Modifier.weight(1f)
                                    )
                                }
                            }
                            if (onSaveQr != null && isWan) {
                                SecondaryButton(
                                    text = "Relay URL",
                                    onClick = { editingRelay = true },
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }
                        } else if (onShareQr != null) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                PrimaryButton(
                                    text = if (onSaveQr != null) "Copy QR" else "Share QR",
                                    icon = QuickIconKind.QR_CODE,
                                    onClick = { onShareQr(activeUrl) },
                                    modifier = Modifier.weight(1f)
                                )
                                SecondaryButton(
                                    text = "Copy Link",
                                    icon = QuickIconKind.COPY,
                                    onClick = { onCopyLink(activeUrl) },
                                    modifier = Modifier.weight(1f)
                                )
                            }
                            if (onSaveQr != null || isWan) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    if (onSaveQr != null) {
                                        SecondaryButton(
                                            text = "Save QR",
                                            icon = QuickIconKind.IMAGE,
                                            onClick = { onSaveQr(activeUrl) },
                                            modifier = Modifier.weight(1f)
                                        )
                                    }
                                    if (isWan) {
                                        SecondaryButton(
                                            text = "Relay URL",
                                            onClick = { editingRelay = true },
                                            modifier = Modifier.weight(1f)
                                        )
                                    }
                                }
                            }
                        } else {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                if (onShareLink != null) {
                                    PrimaryButton(
                                        text = "Share Link",
                                        icon = QuickIconKind.SHARE,
                                        onClick = { onShareLink(activeUrl) },
                                        modifier = Modifier.weight(1f)
                                    )
                                    SecondaryButton(
                                        text = "Copy Link",
                                        icon = QuickIconKind.COPY,
                                        onClick = { onCopyLink(activeUrl) },
                                        modifier = Modifier.weight(1f)
                                    )
                                } else {
                                    PrimaryButton(
                                        text = "Copy Link",
                                        icon = QuickIconKind.COPY,
                                        onClick = { onCopyLink(activeUrl) },
                                        modifier = Modifier.weight(1f)
                                    )
                                    if (isWan) {
                                        SecondaryButton(
                                            text = "Relay URL",
                                            onClick = { editingRelay = true },
                                            modifier = Modifier.weight(1f)
                                        )
                                    }
                                }
                            }
                            if (onShareLink != null && isWan) {
                                SecondaryButton(
                                    text = "Relay URL",
                                    onClick = { editingRelay = true },
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }
                        }
                    }
                }

                if (state.bytesSent > 0L || state.connectedBrowsers > 0) {
                    val frac = if (state.totalBytes > 0L) {
                        (state.bytesSent.toFloat() / state.totalBytes.toFloat()).coerceIn(0f, 1f)
                    } else 0f
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(DsShapes.control)
                            .background(c.surfaceRaised.copy(alpha = 0.45f))
                            .padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = state.statusText,
                                style = DsType.labelMd,
                                color = c.textPrimary,
                                modifier = Modifier.weight(1f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            if (state.speedBytesPerSec > 0L) {
                                Text(
                                    text = formatSpeedShared(state.speedBytesPerSec),
                                    style = DsType.labelMd.copy(fontWeight = FontWeight.SemiBold, fontFeatureSettings = "tnum"),
                                    color = c.textAccent
                                )
                            }
                        }
                        LinearProgressIndicator(
                            progress = { frac },
                            color = c.bgActionPrimary,
                            trackColor = c.bgNeutralSubtle,
                            modifier = Modifier.fillMaxWidth().clip(androidx.compose.foundation.shape.CircleShape)
                        )
                        Text(
                            text = "${formatBytesShared(state.bytesSent)} / ${formatBytesShared(state.totalBytes)}",
                            style = DsType.labelSm.copy(fontFeatureSettings = "tnum"),
                            color = c.textSecondary
                        )
                    }
                } else {
                    Text(
                        text = if (isWan) state.relayStatus else state.statusText,
                        style = DsType.bodySm,
                        color = c.textSecondary
                    )
                }

                if (onStartBrowserShare != null) {
                    if (editingPin) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(DsShapes.control)
                                .background(c.surfaceRaised.copy(alpha = 0.55f))
                                .border(DsSpacing.borderHairline, c.borderSubtle, DsShapes.control)
                                .padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = if (state.pinProtected) "Change PIN" else "Add PIN",
                                style = DsType.titleXs,
                                color = c.textPrimary
                            )
                            OutlinedTextField(
                                value = pinDraft,
                                onValueChange = { pinDraft = if (it.length <= 32) it else it.take(32) },
                                singleLine = true,
                                label = { Text("PIN (optional)") },
                                placeholder = { Text("Optional PIN (leave empty to remove)", color = c.textTertiary) },
                                visualTransformation = if (showPin) VisualTransformation.None else PasswordVisualTransformation(),
                                colors = glideTextFieldColors(),
                                shape = DsShapes.control,
                                trailingIcon = {
                                    IconButton(
                                        onClick = { showPin = !showPin },
                                        modifier = Modifier.semantics {
                                            contentDescription = if (showPin) "Hide PIN" else "Show PIN"
                                        }
                                    ) {
                                        QuickVectorIcon(
                                            kind = QuickIconKind.EYE,
                                            tint = if (showPin) c.textAccent else c.iconSubtle,
                                            size = 18.dp
                                        )
                                    }
                                },
                                modifier = Modifier.fillMaxWidth()
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                SecondaryButton(
                                    text = "Cancel",
                                    onClick = {
                                        editingPin = false
                                        pinDraft = ""
                                    },
                                    modifier = Modifier.weight(1f)
                                )
                                PrimaryButton(
                                    text = "Update Link",
                                    onClick = {
                                        val nextPin = pinDraft.trim()
                                        editingPin = false
                                        pinDraft = ""
                                        onStartBrowserShare(nextPin)
                                    },
                                    modifier = Modifier.weight(1f)
                                )
                            }
                        }
                    } else {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            SecondaryButton(
                                text = if (state.pinProtected) "Change PIN" else "Add PIN",
                                onClick = { editingPin = true },
                                modifier = Modifier.weight(1f)
                            )
                            if (state.pinProtected) {
                                SecondaryButton(
                                    text = "Remove PIN",
                                    onClick = { onStartBrowserShare("") },
                                    modifier = Modifier.weight(1f)
                                )
                            }
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    SecondaryButton(
                        text = "Keep in Background",
                        onClick = onMinimize,
                        modifier = Modifier.weight(1f)
                    )
                    SecondaryButton(
                        text = "Stop Sharing",
                        icon = QuickIconKind.CLOSE,
                        onClick = onStopSharing,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }
    }
}

@Composable
fun ActiveBrowserShareBanner(
    state: SharedBrowserShareState,
    horizontalPadding: androidx.compose.ui.unit.Dp,
    onOpenSheet: () -> Unit,
    onCopyLink: (String) -> Unit,
    onStopSharing: () -> Unit
) {
    val c = LocalDsColors.current
    val activeUrl = if (state.relayConfigured && state.wanUrl.isNotEmpty()) state.wanUrl else state.localUrl
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = horizontalPadding, vertical = 6.dp)
            .liquidGlassCard(shape = DsShapes.card)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = DsSpacing.cardPadding, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(DsSpacing.space3)
            ) {
                Surface(
                    color = c.bgSuccessSubtle,
                    shape = DsShapes.control,
                    modifier = Modifier.size(34.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        QuickVectorIcon(kind = QuickIconKind.SHIELD, tint = c.textSuccess, size = 17.dp)
                    }
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Browser Link Active · ${state.fileCount} file(s)" + if (state.pinProtected) " · PIN" else "",
                        style = DsType.titleSm,
                        color = c.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = if (state.bytesSent > 0L) {
                            val speedPart = if (state.speedBytesPerSec > 0L) " · ${formatSpeedShared(state.speedBytesPerSec)}" else ""
                            "${state.statusText} · ${formatBytesShared(state.bytesSent)} / ${formatBytesShared(state.totalBytes)}$speedPart"
                        } else if (state.connectedBrowsers > 0) {
                            state.statusText
                        } else if (state.relayConfigured) {
                            "${state.relayStatus} · Tap Show QR to scan or copy link"
                        } else {
                            state.statusText
                        },
                        style = DsType.labelSm.copy(fontFeatureSettings = "tnum"),
                        color = c.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            if (state.bytesSent > 0L && state.totalBytes > 0L) {
                LinearProgressIndicator(
                    progress = { (state.bytesSent.toFloat() / state.totalBytes.toFloat()).coerceIn(0f, 1f) },
                    color = c.bgActionPrimary,
                    trackColor = c.bgNeutralSubtle,
                    modifier = Modifier.fillMaxWidth().clip(androidx.compose.foundation.shape.CircleShape)
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                PrimaryButton(
                    text = "Show QR",
                    icon = QuickIconKind.QR_CODE,
                    onClick = onOpenSheet,
                    modifier = Modifier.weight(1f)
                )
                if (activeUrl.isNotEmpty()) {
                    SecondaryButton(
                        text = "Copy",
                        icon = QuickIconKind.COPY,
                        onClick = { onCopyLink(activeUrl) }
                    )
                }
                SecondaryButton(
                    text = "Stop",
                    icon = QuickIconKind.CLOSE,
                    onClick = onStopSharing
                )
            }
        }
    }
}

@Composable
fun RelayWorkerConfigDialog(
    initialUrl: String,
    onDismiss: () -> Unit,
    onSave: (String) -> Unit
) {
    val c = LocalDsColors.current
    var draft by remember(initialUrl) { mutableStateOf(initialUrl) }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = c.surfaceOverlay,
        titleContentColor = c.textPrimary,
        textContentColor = c.textSecondary,
        shape = DsShapes.feature,
        title = { Text("Cloudflare Relay URL", style = DsType.titleMd) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "Optional Worker URL (from workers/glidedrop-relay) for anywhere E2EE browser links. Leave blank for Same Wi-Fi links only.",
                    style = DsType.bodySm
                )
                OutlinedTextField(
                    value = draft,
                    onValueChange = { draft = it },
                    singleLine = true,
                    label = { Text("Relay URL") },
                    placeholder = { Text("https://glidedrop-relay.yourname.workers.dev", color = c.textTertiary) },
                    colors = glideTextFieldColors(),
                    shape = DsShapes.control,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            androidx.compose.material3.Button(
                onClick = { onSave(draft.trim()) },
                shape = DsShapes.pill,
                colors = androidx.compose.material3.ButtonDefaults.buttonColors(
                    containerColor = c.bgActionPrimary,
                    contentColor = c.textOnAction
                ),
                modifier = Modifier.defaultMinSize(minHeight = DsSpacing.touchTarget)
            ) {
                Text("Save", fontWeight = FontWeight.SemiBold)
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.defaultMinSize(minHeight = DsSpacing.touchTarget)
            ) {
                Text("Cancel", color = c.textSecondary)
            }
        }
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun InAppQrReceiveSheetModal(
    state: SharedQrReceiveState,
    saveLocationLabel: String,
    onConfirmCustomRelay: () -> Unit,
    onSubmitPin: (String) -> Unit,
    onDownloadFile: (Int) -> Unit,
    onDownloadAll: () -> Unit,
    onCancelDownload: () -> Unit = {},
    onOpenDownloads: () -> Unit,
    onClose: () -> Unit
) {
    val c = LocalDsColors.current
    var pinDraft by remember { mutableStateOf("") }
    var showPin by remember { mutableStateOf(false) }
    LaunchedEffect(state.phase, state.customRelayHost) {
        if (state.phase == SharedQrReceivePhase.CONNECTING ||
            state.phase == SharedQrReceivePhase.CONFIRM_CUSTOM_RELAY
        ) {
            pinDraft = ""
            showPin = false
        }
    }
    val isBusy = state.phase == SharedQrReceivePhase.DOWNLOADING || state.phase == SharedQrReceivePhase.VERIFYING_PIN

    Dialog(
        onDismissRequest = { if (!isBusy) onClose() },
        properties = DialogProperties(
            dismissOnBackPress = !isBusy,
            dismissOnClickOutside = !isBusy
        )
    ) {
        Box(
            modifier = Modifier
                .widthIn(max = 460.dp)
                .fillMaxWidth()
                .imePadding()
                .liquidGlassCard(
                    shape = DsShapes.feature,
                    tintColor = c.surfaceOverlay.copy(alpha = if (ds.tokens.LocalIsDarkTheme.current) 0.92f else 0.95f),
                    borderColor = c.borderDefault,
                    borderWidth = 1.dp,
                    preserveAlpha = true
                )
                .padding(DsSpacing.cardPadding)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Encrypted QR Receive",
                            style = DsType.titleMd,
                            color = c.textPrimary
                        )
                        Text(
                            text = if (state.senderName.isNotBlank()) {
                                "From ${state.senderName} · Saves to $saveLocationLabel"
                            } else {
                                "In-app E2EE download · Saves to $saveLocationLabel"
                            },
                            style = DsType.bodySm,
                            color = c.textSecondary,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .defaultMinSize(minWidth = DsSpacing.touchTarget, minHeight = DsSpacing.touchTarget)
                            .pressableScale(
                                pressedScale = 0.94f,
                                role = Role.Button,
                                contentDesc = "Close QR receive dialog",
                                onClick = onClose
                            )
                    ) {
                        Surface(
                            color = c.bgNeutralSubtle,
                            shape = DsShapes.control,
                            modifier = Modifier.size(34.dp)
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                QuickVectorIcon(kind = QuickIconKind.CLOSE, tint = c.iconDefault, size = 15.dp)
                            }
                        }
                    }
                }

                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    StatusChip(
                        label = if (state.mode == "lan") "Same Wi-Fi · TLS 1.3" else "Cloudflare E2EE",
                        tone = StatusTone.ACCENT,
                        showDot = false
                    )
                    val (phaseLabel, phaseTone) = when (state.phase) {
                        SharedQrReceivePhase.CONFIRM_CUSTOM_RELAY -> "Verify Relay" to StatusTone.WARNING
                        SharedQrReceivePhase.CONNECTING -> "Connecting" to StatusTone.ACCENT
                        SharedQrReceivePhase.PIN_REQUIRED, SharedQrReceivePhase.VERIFYING_PIN -> "PIN Protected" to StatusTone.WARNING
                        SharedQrReceivePhase.READY -> "Key Verified" to StatusTone.SUCCESS
                        SharedQrReceivePhase.DOWNLOADING -> "Downloading" to StatusTone.ACCENT
                        SharedQrReceivePhase.COMPLETED -> "Completed" to StatusTone.SUCCESS
                        SharedQrReceivePhase.ERROR -> "Error" to StatusTone.ERROR
                        SharedQrReceivePhase.IDLE -> "Idle" to StatusTone.NEUTRAL
                    }
                    StatusChip(label = phaseLabel, tone = phaseTone)
                }

                if (!state.errorText.isNullOrBlank()) {
                    Surface(
                        color = c.bgErrorSubtle,
                        shape = DsShapes.control,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = state.errorText,
                            style = DsType.bodySm,
                            color = c.textDanger,
                            modifier = Modifier
                                .padding(10.dp)
                                .semantics { liveRegion = LiveRegionMode.Polite }
                        )
                    }
                }
                val isRetryableReady = state.phase == SharedQrReceivePhase.READY && !state.errorText.isNullOrBlank()
                if (state.phase == SharedQrReceivePhase.ERROR) {
                    val recoveryText = when {
                        state.files.isEmpty() -> "Close this dialog and scan the QR code again to retry."
                        state.downloadedIndices.size == state.files.size -> "Open the Downloads folder or close this dialog."
                        else -> "Connection ended. Close this dialog and scan the QR code again."
                    }
                    Text(
                        text = recoveryText,
                        style = DsType.bodySm,
                        color = c.textSecondary
                    )
                } else if (isRetryableReady) {
                    Text(
                        text = "Your files are still available. Retry the download or close this dialog.",
                        style = DsType.bodySm,
                        color = c.textSecondary
                    )
                }

                when (state.phase) {
                    SharedQrReceivePhase.CONFIRM_CUSTOM_RELAY -> {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(DsShapes.control)
                                .background(c.surfaceRaised.copy(alpha = 0.55f))
                                .border(DsSpacing.borderHairline, c.borderSubtle, DsShapes.control)
                                .padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = "Custom Relay Server",
                                style = DsType.titleXs,
                                color = c.textPrimary
                            )
                            Text(
                                text = "This QR link uses relay server ${state.customRelayHost}. Decryption keys stay on your device, not on the relay.",
                                style = DsType.bodySm,
                                color = c.textSecondary
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                SecondaryButton(
                                    text = "Cancel",
                                    onClick = onClose,
                                    modifier = Modifier.weight(1f)
                                )
                                PrimaryButton(
                                    text = "Connect",
                                    onClick = onConfirmCustomRelay,
                                    modifier = Modifier.weight(1f)
                                )
                            }
                        }
                    }

                    SharedQrReceivePhase.CONNECTING -> {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(DsShapes.control)
                                .background(c.surfaceRaised.copy(alpha = 0.45f))
                                .padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = state.statusText.ifBlank { "Verifying E2EE handshake…" },
                                style = DsType.bodySm,
                                color = c.textPrimary
                            )
                            LinearProgressIndicator(
                            color = c.bgActionPrimary,
                            trackColor = c.bgNeutralSubtle,
                            modifier = Modifier.fillMaxWidth().clip(androidx.compose.foundation.shape.CircleShape)
                        )
                        }
                    }

                    SharedQrReceivePhase.PIN_REQUIRED, SharedQrReceivePhase.VERIFYING_PIN -> {
                        val verifying = state.phase == SharedQrReceivePhase.VERIFYING_PIN
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(DsShapes.control)
                                .background(c.surfaceRaised.copy(alpha = 0.55f))
                                .border(DsSpacing.borderHairline, c.borderSubtle, DsShapes.control)
                                .padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = "PIN Required",
                                style = DsType.titleXs,
                                color = c.textPrimary
                            )
                            Text(
                                text = if (state.remainingPinAttempts != null) {
                                    "Enter the sender's PIN (${state.remainingPinAttempts} attempt(s) remaining)."
                                } else {
                                    "Enter the PIN shared by the sender to unlock these files."
                                },
                                style = DsType.bodySm,
                                color = c.textSecondary
                            )
                            OutlinedTextField(
                                value = pinDraft,
                                onValueChange = { pinDraft = if (it.length <= 32) it else it.take(32) },
                                singleLine = true,
                                enabled = !verifying,
                                label = { Text("PIN") },
                                placeholder = { Text("Enter PIN", color = c.textTertiary) },
                                visualTransformation = if (showPin) VisualTransformation.None else PasswordVisualTransformation(),
                                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                                keyboardActions = KeyboardActions(
                                    onDone = {
                                        val clean = pinDraft.trim()
                                        if (!verifying && clean.isNotEmpty()) {
                                            onSubmitPin(clean)
                                        }
                                    }
                                ),
                                colors = glideTextFieldColors(),
                                shape = DsShapes.control,
                                trailingIcon = {
                                    IconButton(
                                        onClick = { showPin = !showPin },
                                        modifier = Modifier.semantics {
                                            contentDescription = if (showPin) "Hide PIN" else "Show PIN"
                                        }
                                    ) {
                                        QuickVectorIcon(
                                            kind = QuickIconKind.EYE,
                                            tint = if (showPin) c.textAccent else c.iconSubtle,
                                            size = 18.dp
                                        )
                                    }
                                },
                                modifier = Modifier.fillMaxWidth()
                            )
                            if (verifying) {
                                LinearProgressIndicator(
                            color = c.bgActionPrimary,
                            trackColor = c.bgNeutralSubtle,
                            modifier = Modifier.fillMaxWidth().clip(androidx.compose.foundation.shape.CircleShape)
                        )
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                SecondaryButton(
                                    text = "Cancel",
                                    onClick = onClose,
                                    modifier = Modifier.weight(1f)
                                )
                                PrimaryButton(
                                    text = if (verifying) "Unlocking…" else "Unlock Files",
                                    enabled = !verifying && pinDraft.trim().isNotEmpty(),
                                    onClick = { onSubmitPin(pinDraft.trim()) },
                                    modifier = Modifier.weight(1f)
                                )
                            }
                        }
                    }

                    else -> Unit
                }

                if (state.phase == SharedQrReceivePhase.READY && state.statusText.contains("cancelled", ignoreCase = true)) {
                    Text(
                        text = state.statusText,
                        style = DsType.bodySm,
                        color = c.textWarning
                    )
                }

                if (state.files.isNotEmpty()) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 240.dp)
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        for (file in state.files) {
                            val isSaved = file.index in state.downloadedIndices
                            val isSavingThis = state.phase == SharedQrReceivePhase.DOWNLOADING &&
                                state.activeFileIndex == file.index
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(DsShapes.control)
                                    .background(c.surfaceRaised.copy(alpha = 0.55f))
                                    .border(DsSpacing.borderHairline, c.borderSubtle, DsShapes.control)
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = middleTruncateShared(file.name, 38),
                                        style = DsType.labelLg,
                                        color = c.textPrimary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.semantics { contentDescription = file.name }
                                    )
                                    Text(
                                        text = formatBytesShared(file.sizeBytes),
                                        style = DsType.labelSm.copy(fontFeatureSettings = "tnum"),
                                        color = c.textSecondary
                                    )
                                }
                                when {
                                    isSaved -> {
                                        StatusChip(
                                            label = "Saved",
                                            tone = StatusTone.SUCCESS,
                                            showDot = false
                                        )
                                    }
                                    isSavingThis -> {
                                        Text(
                                            text = "Saving…",
                                            style = DsType.labelMd.copy(fontWeight = FontWeight.SemiBold),
                                            color = c.textAccent
                                        )
                                    }
                                    else -> {
                                        SecondaryButton(
                                            text = if (isRetryableReady) "Retry" else "Save",
                                            enabled = state.phase == SharedQrReceivePhase.READY,
                                            onClick = { onDownloadFile(file.index) }
                                        )
                                    }
                                }
                            }
                        }
                    }

                    if (state.phase == SharedQrReceivePhase.DOWNLOADING || state.phase == SharedQrReceivePhase.COMPLETED) {
                        val frac = if (state.totalTargetBytes > 0L) {
                            (state.bytesReceived.toFloat() / state.totalTargetBytes.toFloat()).coerceIn(0f, 1f)
                        } else if (state.phase == SharedQrReceivePhase.COMPLETED) {
                            1f
                        } else {
                            0f
                        }
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(DsShapes.control)
                                .background(c.surfaceRaised.copy(alpha = 0.45f))
                                .padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = state.statusText,
                                    style = DsType.labelMd,
                                    color = c.textPrimary,
                                    modifier = Modifier.weight(1f),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                if (state.phase == SharedQrReceivePhase.DOWNLOADING || state.speedBytesPerSec > 0L) {
                                    Text(
                                        text = formatSpeedShared(state.speedBytesPerSec),
                                        style = DsType.labelMd.copy(fontWeight = FontWeight.SemiBold, fontFeatureSettings = "tnum"),
                                        color = c.textAccent
                                    )
                                }
                            }
                            LinearProgressIndicator(
                                progress = { frac },
                                color = c.bgActionPrimary,
                                trackColor = c.bgNeutralSubtle,
                                modifier = Modifier.fillMaxWidth().clip(androidx.compose.foundation.shape.CircleShape)
                            )
                            Text(
                                text = "${formatBytesShared(state.bytesReceived)} / ${formatBytesShared(state.totalTargetBytes)}",
                                style = DsType.labelSm.copy(fontFeatureSettings = "tnum"),
                                color = c.textSecondary
                            )
                        }
                    }

                    val remainingFiles = state.files.filter { it.index !in state.downloadedIndices }
                    val remainingBytes = remainingFiles.sumOf { it.sizeBytes }
                    if (state.phase == SharedQrReceivePhase.DOWNLOADING) {
                        SecondaryButton(
                            text = "Cancel Download",
                            icon = QuickIconKind.CLOSE,
                            onClick = onCancelDownload,
                            modifier = Modifier.fillMaxWidth()
                        )
                    } else if (remainingFiles.isNotEmpty() && state.phase == SharedQrReceivePhase.READY) {
                        val btnLabel = when {
                            isRetryableReady -> "Retry Download"
                            state.downloadedIndices.isEmpty() -> if (state.files.size == 1) {
                                "Download (${formatBytesShared(remainingBytes)})"
                            } else {
                                "Download All ${state.files.size} Files (${formatBytesShared(remainingBytes)})"
                            }
                            else -> "Download Remaining ${remainingFiles.size} (${formatBytesShared(remainingBytes)})"
                        }
                        PrimaryButton(
                            text = btnLabel,
                            icon = QuickIconKind.RECEIVE,
                            onClick = onDownloadAll,
                            modifier = Modifier.fillMaxWidth()
                        )
                        if (state.downloadedIndices.isNotEmpty()) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                SecondaryButton(
                                    text = "Open Folder",
                                    icon = QuickIconKind.FOLDER,
                                    onClick = onOpenDownloads,
                                    modifier = Modifier.weight(1f)
                                )
                                SecondaryButton(
                                    text = "Done",
                                    onClick = onClose,
                                    modifier = Modifier.weight(1f)
                                )
                            }
                        }
                    } else if (state.downloadedIndices.isNotEmpty()) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            SecondaryButton(
                                text = "Open Folder",
                                icon = QuickIconKind.FOLDER,
                                onClick = onOpenDownloads,
                                modifier = Modifier.weight(1f)
                            )
                            PrimaryButton(
                                text = "Done",
                                onClick = onClose,
                                modifier = Modifier.weight(1f)
                            )
                        }
                    } else if (state.phase == SharedQrReceivePhase.ERROR) {
                        SecondaryButton(
                            text = "Close",
                            onClick = onClose,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                } else if (state.phase == SharedQrReceivePhase.ERROR || state.phase == SharedQrReceivePhase.READY) {
                    SecondaryButton(
                        text = "Close",
                        onClick = onClose,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
        }
    }
}
