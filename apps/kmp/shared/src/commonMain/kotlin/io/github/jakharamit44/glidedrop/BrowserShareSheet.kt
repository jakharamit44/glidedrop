package io.github.jakharamit44.glidedrop

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import ds.tokens.DsShapes
import ds.tokens.DsSpacing
import ds.tokens.DsType
import ds.tokens.LocalDsColors
import ds.tokens.liquidGlassCard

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
                                color = Color(0xFF0A0F1D),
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
                color = Color(0xFF0A0F1D)
            )
        }
    }
}

@Composable
fun BrowserShareSheetModal(
    state: SharedBrowserShareState,
    relayWorkerUrl: String,
    onCopyLink: (String) -> Unit,
    onSaveRelayUrl: (String) -> Unit,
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

    val isWan = mode == "wan"
    val activeUrl = if (isWan) state.wanUrl else state.localUrl

    Dialog(onDismissRequest = onStopSharing) {
        Box(
            modifier = Modifier
                .widthIn(max = 440.dp)
                .fillMaxWidth()
                .liquidGlassCard(shape = DsShapes.feature)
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
                    horizontalArrangement = Arrangement.SpaceBetween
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
                    StatusChip(
                        label = if (isWan) (if (state.relayConfigured) state.relayStatus else "Setup needed") else "Same Wi-Fi · E2EE TLS",
                        tone = if (isWan && !state.relayConfigured) StatusTone.WARNING else StatusTone.SUCCESS
                    )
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
                            placeholder = { Text("https://glidedrop-relay.yourname.workers.dev") },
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
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            PrimaryButton(
                                text = "Copy link",
                                icon = QuickIconKind.COPY,
                                onClick = { onCopyLink(activeUrl) },
                                modifier = Modifier.weight(1f)
                            )
                            if (isWan) {
                                SecondaryButton(
                                    text = "Relay URL",
                                    onClick = { editingRelay = true }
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
                            modifier = Modifier.fillMaxWidth()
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

                SecondaryButton(
                    text = "Stop sharing",
                    icon = QuickIconKind.CLOSE,
                    onClick = onStopSharing,
                    modifier = Modifier.fillMaxWidth()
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
                    placeholder = { Text("https://glidedrop-relay.yourname.workers.dev") },
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { onSave(draft.trim()) }) {
                Text("Save", fontWeight = FontWeight.SemiBold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        }
    )
}
