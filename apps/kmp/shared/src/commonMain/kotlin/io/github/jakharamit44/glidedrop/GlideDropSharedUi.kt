package io.github.jakharamit44.glidedrop

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberCombinedBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import ds.tokens.DsMotion
import ds.tokens.DsShapes
import ds.tokens.DsSpacing
import ds.tokens.DsType
import ds.tokens.LiquidGlassAmbientBackdrop
import ds.tokens.LocalCardBackdrop
import ds.tokens.LocalChromeBackdrop
import ds.tokens.LocalDsColors
import ds.tokens.LocalScrollBottomInset

@Composable
fun GlideDropSharedScreen(
    running: Boolean,
    isDark: Boolean,
    themeMode: String,
    deviceName: String,
    platformSubtitle: String,
    appVersion: String,
    saveLocationLabel: String = "Downloads/GlideDrop",
    autoAccept: Boolean,
    shareCellularInternet: Boolean,
    proxyActualPort: Int,
    p2pStatus: String,
    endpoints: List<String>,
    peers: List<GlideDropPeer>,
    stagedItems: List<SharedStagedItem>,
    receivedItems: List<ReceivedItem>,
    transferProgress: TransferProgress?,
    incomingAsk: SharedIncomingAsk?,
    storageState: StorageState,
    logs: List<String>,
    btEnabled: Boolean = true,
    wifiEnabled: Boolean = true,
    permsGranted: Boolean = true,
    showTextModal: Boolean,
    textSnippetDraft: String,
    showRenameDialog: Boolean,
    renameText: String,
    externalTabRequest: Int? = null,
    onConsumeExternalTabRequest: () -> Unit = {},
    onToggleTheme: () -> Unit,
    onSelectThemeMode: (String) -> Unit,
    onToggleRunning: (Boolean) -> Unit,
    onSelectAutoAccept: (Boolean) -> Unit,
    onToggleShareCellularInternet: (Boolean) -> Unit,
    onOpenRenameDialog: () -> Unit,
    onDismissRenameDialog: () -> Unit,
    onUpdateRenameText: (String) -> Unit,
    onConfirmRenameDevice: (String) -> Unit,
    onOpenTextModal: () -> Unit,
    onDismissTextModal: () -> Unit,
    onUpdateTextSnippetDraft: (String) -> Unit,
    onPasteClipboardToDraft: () -> Unit,
    onStageTextOrUrl: (String) -> Unit,
    onPickImages: () -> Unit,
    onPickVideos: () -> Unit,
    onPickDocs: () -> Unit,
    onPickAudio: () -> Unit,
    onPickAnyFiles: () -> Unit,
    onRemoveStagedItem: (SharedStagedItem) -> Unit,
    onClearStagedItems: () -> Unit,
    onSendStaged: (selectedPeerId: String?) -> Unit,
    onCancelActiveTransfer: () -> Unit,
    onRescan: () -> Unit,
    onRescanFromTopBar: () -> Unit,
    onRescanFromSettings: () -> Unit,
    onEnableBluetooth: () -> Unit = {},
    onEnableWifi: () -> Unit = {},
    onGrantPerms: () -> Unit = {},
    onCanOpenOrShareHistoryItem: (ReceivedItem) -> Boolean,
    onOpenRecentSent: (ReceivedItem) -> Unit,
    onOpenRecentReceived: (ReceivedItem) -> Unit,
    onOpenHistoryItem: (ReceivedItem) -> Unit,
    onShareHistoryItem: (ReceivedItem) -> Unit,
    onCopyText: (String) -> Unit,
    onClearHistory: (filter: Int) -> Unit,
    onOpenDownloads: () -> Unit,
    onResetTrustedDevices: () -> Unit,
    onClearLogs: () -> Unit,
    onRefreshStorage: () -> Unit
) {
    val c = LocalDsColors.current
    val animatorsEnabled = rememberPlatformAnimatorsEnabled()

    // 4 Primary Destinations: 0 = Send, 1 = Receive, 2 = History, 3 = Settings
    var activeTab by rememberSaveable { mutableIntStateOf(0) }
    var historyFilter by rememberSaveable { mutableIntStateOf(0) }
    var historyQuery by rememberSaveable { mutableStateOf("") }
    var selectedPeerId by rememberSaveable { mutableStateOf<String?>(null) }
    var showDestinationPickerDialog by rememberSaveable { mutableStateOf(false) }
    var hadStagedItems by rememberSaveable { mutableStateOf(false) }

    var showLogsDialog by rememberSaveable { mutableStateOf(false) }
    var showAutoAcceptConfirm by rememberSaveable { mutableStateOf(false) }
    var pendingClearHistoryFilter by rememberSaveable { mutableStateOf<Int?>(null) }
    var showResetTrustedConfirm by rememberSaveable { mutableStateOf(false) }
    var showCancelTransferConfirm by rememberSaveable { mutableStateOf(false) }
    var transferCardExpanded by rememberSaveable { mutableStateOf(true) }

    LaunchedEffect(stagedItems.isEmpty()) {
        val isEmpty = stagedItems.isEmpty()
        if (isEmpty && hadStagedItems) {
            selectedPeerId = null
            showDestinationPickerDialog = false
        }
        hadStagedItems = !isEmpty
    }

    LaunchedEffect(transferProgress == null) {
        if (transferProgress == null) {
            transferCardExpanded = true
            showCancelTransferConfirm = false
        }
    }

    val triggerSendWithTargetCheck: () -> Unit = {
        val validSelection = selectedPeerId != null && peers.any { it.id == selectedPeerId }
        if (peers.size > 1 && !validSelection) {
            showDestinationPickerDialog = true
        } else {
            val resolvedId = if (validSelection) selectedPeerId else peers.firstOrNull()?.id
            selectedPeerId = resolvedId
            onSendStaged(resolvedId)
        }
    }

    val handleRequestAutoAccept: (Boolean) -> Unit = { target ->
        if (target && !autoAccept) {
            showAutoAcceptConfirm = true
        } else {
            onSelectAutoAccept(target)
        }
    }

    val handleRequestCancelTransfer: () -> Unit = {
        val p = transferProgress
        if (p != null && !p.isConnecting && p.percent in 1..99) {
            showCancelTransferConfirm = true
        } else {
            onCancelActiveTransfer()
        }
    }

    LaunchedEffect(externalTabRequest) {
        if (externalTabRequest != null) {
            activeTab = externalTabRequest.coerceIn(0, 3)
            onConsumeExternalTabRequest()
        }
    }

    LaunchedEffect(peers.isEmpty()) {
        if (peers.isEmpty()) {
            showDestinationPickerDialog = false
        }
    }

    LaunchedEffect(receivedItems.size) {
        onRefreshStorage()
    }

    // Destination Picker Modal (when multiple peers are available)
    if (showDestinationPickerDialog && peers.isNotEmpty()) {
        AlertDialog(
            onDismissRequest = { showDestinationPickerDialog = false },
            containerColor = c.surfaceOverlay,
            titleContentColor = c.textPrimary,
            textContentColor = c.textSecondary,
            shape = DsShapes.feature,
            title = {
                Text("Choose destination", style = DsType.titleMd)
            },
            text = {
                Column(
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = "Select which nearby device receives ${stagedItems.size} ${if (stagedItems.size == 1) "file" else "files"}:",
                        style = DsType.bodyMd,
                        color = c.textSecondary
                    )
                    peers.forEach { peer ->
                        val cleanName = peer.name.substringBefore(" (PSM")
                        val isSelected = peer.id == selectedPeerId
                        Surface(
                            color = if (isSelected) c.bgAccentSubtle else c.surfaceSunken,
                            shape = DsShapes.control,
                            border = BorderStroke(
                                width = if (isSelected) 1.5.dp else DsSpacing.borderHairline,
                                color = if (isSelected) c.bgActionPrimary else c.borderSubtle
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(DsShapes.control)
                                .semantics { selected = isSelected }
                                .clickable(role = Role.RadioButton) {
                                    selectedPeerId = peer.id
                                    showDestinationPickerDialog = false
                                    onSendStaged(peer.id)
                                }
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .defaultMinSize(minHeight = DsSpacing.rowMinHeight)
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Surface(
                                    color = c.bgActionPrimary.copy(alpha = 0.16f),
                                    shape = DsShapes.inner,
                                    modifier = Modifier.size(38.dp)
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Text(
                                            text = cleanName.firstOrNull()?.uppercase() ?: "D",
                                            style = DsType.titleSm.copy(fontWeight = FontWeight.Bold),
                                            color = c.textAccent
                                        )
                                    }
                                }
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = cleanName,
                                        style = DsType.titleSm.copy(fontSize = 14.sp),
                                        color = c.textPrimary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = "${peer.transport} · ${peer.rssi} dBm",
                                        style = DsType.bodySm.copy(fontFeatureSettings = "tnum"),
                                        color = c.textSecondary
                                    )
                                }
                                SignalStrengthBars(rssi = peer.rssi)
                            }
                        }
                    }
                }
            },
            confirmButton = {},
            dismissButton = {
                TextButton(
                    onClick = { showDestinationPickerDialog = false },
                    modifier = Modifier.defaultMinSize(minHeight = DsSpacing.touchTarget)
                ) {
                    Text("Cancel", color = c.textSecondary)
                }
            }
        )
    }

    // Incoming Transfer / SAS Verification Consent Modal
    incomingAsk?.let { ask ->
        if (ask.verificationCode != null) {
            var rememberPeerChecked by rememberSaveable(ask.senderName, ask.verificationCode) { mutableStateOf(false) }
            AlertDialog(
                onDismissRequest = { ask.onRespond(false, false) },
                containerColor = c.surfaceOverlay,
                titleContentColor = c.textPrimary,
                textContentColor = c.textSecondary,
                shape = DsShapes.feature,
                title = {
                    Text("Allow connection from ${ask.senderName}?", style = DsType.titleMd)
                },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(
                            text = "${ask.senderName} wants to open a verified 5 GHz Wi-Fi Direct link. Allow only if this code matches ${ask.senderName}.",
                            style = DsType.bodyMd,
                            color = c.textSecondary
                        )
                        Surface(
                            color = c.surfaceSunken,
                            shape = DsShapes.control,
                            border = BorderStroke(DsSpacing.borderHairline, c.borderSubtle),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = ask.verificationCode,
                                color = c.textPrimary,
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.Bold,
                                fontSize = 28.sp,
                                lineHeight = 34.sp,
                                letterSpacing = 0.14.em,
                                textAlign = TextAlign.Center,
                                style = DsType.displayTitle.copy(fontFeatureSettings = "tnum"),
                                modifier = Modifier.padding(14.dp).fillMaxWidth()
                            )
                        }
                        if (ask.canRememberPeer) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .defaultMinSize(minHeight = DsSpacing.touchTarget)
                                    .clip(DsShapes.inner)
                                    .clickable(role = Role.Checkbox) {
                                        rememberPeerChecked = !rememberPeerChecked
                                    }
                            ) {
                                Checkbox(
                                    checked = rememberPeerChecked,
                                    onCheckedChange = null,
                                    colors = CheckboxDefaults.colors(
                                        checkedColor = c.bgActionPrimary,
                                        uncheckedColor = c.textSecondary,
                                        checkmarkColor = c.textOnAction
                                    )
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text("Always allow ${ask.senderName}", color = c.textPrimary, style = DsType.bodyMd)
                            }
                        }
                    }
                },
                confirmButton = {
                    Button(
                        onClick = { ask.onRespond(true, rememberPeerChecked) },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = c.bgActionPrimary,
                            contentColor = c.textOnAction
                        ),
                        shape = CircleShape,
                        modifier = Modifier.defaultMinSize(minHeight = DsSpacing.touchTarget)
                    ) {
                        Text("Allow", fontWeight = FontWeight.SemiBold)
                    }
                },
                dismissButton = {
                    OutlinedButton(
                        onClick = { ask.onRespond(false, false) },
                        border = BorderStroke(DsSpacing.borderHairline, c.borderDefault),
                        shape = CircleShape,
                        modifier = Modifier.defaultMinSize(minHeight = DsSpacing.touchTarget)
                    ) {
                        Text("Decline", color = c.textPrimary)
                    }
                }
            )
        } else {
            AlertDialog(
                onDismissRequest = { ask.onRespond(false, false) },
                containerColor = c.surfaceOverlay,
                titleContentColor = c.textPrimary,
                textContentColor = c.textSecondary,
                shape = DsShapes.feature,
                title = {
                    Text("Incoming transfer", style = DsType.titleMd)
                },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = "${ask.senderName} wants to send:",
                            style = DsType.bodyMd,
                            color = c.textSecondary
                        )
                        Surface(
                            color = c.surfaceSunken,
                            shape = DsShapes.control,
                            border = BorderStroke(DsSpacing.borderHairline, c.borderSubtle),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Text(
                                    text = ask.summary,
                                    color = c.textPrimary,
                                    style = DsType.bodyMd.copy(fontWeight = FontWeight.SemiBold),
                                    maxLines = 4,
                                    overflow = TextOverflow.Ellipsis
                                )
                                if (ask.totalBytes > 0L) {
                                    Text(
                                        text = "Total size: ${formatBytesShared(ask.totalBytes)}",
                                        color = c.textAccent,
                                        style = DsType.bodySm.copy(fontFeatureSettings = "tnum")
                                    )
                                }
                            }
                        }
                    }
                },
                confirmButton = {
                    Button(
                        onClick = { ask.onRespond(true, false) },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = c.bgActionPrimary,
                            contentColor = c.textOnAction
                        ),
                        shape = CircleShape,
                        modifier = Modifier.defaultMinSize(minHeight = DsSpacing.touchTarget)
                    ) {
                        Text("Accept", fontWeight = FontWeight.SemiBold)
                    }
                },
                dismissButton = {
                    OutlinedButton(
                        onClick = { ask.onRespond(false, false) },
                        border = BorderStroke(DsSpacing.borderHairline, c.borderDefault),
                        shape = CircleShape,
                        modifier = Modifier.defaultMinSize(minHeight = DsSpacing.touchTarget)
                    ) {
                        Text("Decline", color = c.textPrimary)
                    }
                }
            )
        }
    }

    // Link / Text Note Modal
    if (showTextModal) {
        AlertDialog(
            onDismissRequest = onDismissTextModal,
            containerColor = c.surfaceOverlay,
            shape = DsShapes.feature,
            title = {
                Text("Stage link or note", color = c.textPrimary, style = DsType.titleMd)
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Add a URL or text snippet to your send queue",
                            color = c.textSecondary,
                            style = DsType.bodySm,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(
                            onClick = onPasteClipboardToDraft,
                            modifier = Modifier.defaultMinSize(minHeight = DsSpacing.touchTarget)
                        ) {
                            Text("Paste", color = c.textAccent, fontWeight = FontWeight.SemiBold)
                        }
                    }
                    OutlinedTextField(
                        value = textSnippetDraft,
                        onValueChange = onUpdateTextSnippetDraft,
                        placeholder = { Text("https://example.com or note…", color = c.textTertiary) },
                        colors = glideTextFieldColors(),
                        shape = DsShapes.control,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 96.dp, max = 180.dp)
                    )
                }
            },
            confirmButton = {
                Button(
                    enabled = textSnippetDraft.isNotBlank(),
                    onClick = {
                        onStageTextOrUrl(textSnippetDraft)
                        onUpdateTextSnippetDraft("")
                        onDismissTextModal()
                        activeTab = 0
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = c.bgActionPrimary,
                        contentColor = c.textOnAction,
                        disabledContainerColor = c.bgDisabled,
                        disabledContentColor = c.textDisabled
                    ),
                    shape = CircleShape,
                    modifier = Modifier.defaultMinSize(minHeight = DsSpacing.touchTarget)
                ) {
                    Text("Add", fontWeight = FontWeight.SemiBold)
                }
            },
            dismissButton = {
                TextButton(
                    onClick = onDismissTextModal,
                    modifier = Modifier.defaultMinSize(minHeight = DsSpacing.touchTarget)
                ) {
                    Text("Cancel", color = c.textSecondary)
                }
            }
        )
    }

    // Rename Device Modal
    if (showRenameDialog) {
        AlertDialog(
            onDismissRequest = onDismissRenameDialog,
            containerColor = c.surfaceOverlay,
            shape = DsShapes.feature,
            title = {
                Text("Device name", color = c.textPrimary, style = DsType.titleMd)
            },
            text = {
                OutlinedTextField(
                    value = renameText,
                    onValueChange = onUpdateRenameText,
                    singleLine = true,
                    label = { Text("Visible to nearby devices") },
                    colors = glideTextFieldColors(),
                    shape = DsShapes.control,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                Button(
                    enabled = renameText.trim().isNotEmpty(),
                    onClick = {
                        onConfirmRenameDevice(renameText.trim())
                        onDismissRenameDialog()
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = c.bgActionPrimary,
                        contentColor = c.textOnAction,
                        disabledContainerColor = c.bgDisabled,
                        disabledContentColor = c.textDisabled
                    ),
                    shape = CircleShape,
                    modifier = Modifier.defaultMinSize(minHeight = DsSpacing.touchTarget)
                ) {
                    Text("Save", fontWeight = FontWeight.SemiBold)
                }
            },
            dismissButton = {
                TextButton(
                    onClick = onDismissRenameDialog,
                    modifier = Modifier.defaultMinSize(minHeight = DsSpacing.touchTarget)
                ) {
                    Text("Cancel", color = c.textSecondary)
                }
            }
        )
    }

    // Privacy Confirmation for Auto-Accept
    if (showAutoAcceptConfirm) {
        AlertDialog(
            onDismissRequest = { showAutoAcceptConfirm = false },
            containerColor = c.surfaceOverlay,
            shape = DsShapes.feature,
            title = { Text("Enable Auto-Accept?", color = c.textPrimary, style = DsType.titleMd) },
            text = {
                Text(
                    text = "Nearby authenticated devices will save incoming files directly into $saveLocationLabel without asking first.",
                    color = c.textSecondary,
                    style = DsType.bodyMd
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        showAutoAcceptConfirm = false
                        onSelectAutoAccept(true)
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = c.bgActionPrimary,
                        contentColor = c.textOnAction
                    ),
                    shape = CircleShape,
                    modifier = Modifier.defaultMinSize(minHeight = DsSpacing.touchTarget)
                ) {
                    Text("Enable", fontWeight = FontWeight.SemiBold)
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { showAutoAcceptConfirm = false },
                    modifier = Modifier.defaultMinSize(minHeight = DsSpacing.touchTarget)
                ) {
                    Text("Keep Ask First", color = c.textSecondary)
                }
            }
        )
    }

    // Destructive Confirmation: Clear History
    pendingClearHistoryFilter?.let { filterToClear ->
        AlertDialog(
            onDismissRequest = { pendingClearHistoryFilter = null },
            containerColor = c.surfaceOverlay,
            shape = DsShapes.feature,
            title = { Text("Clear transfer history?", color = c.textPrimary, style = DsType.titleMd) },
            text = {
                Text(
                    text = "This removes entries from the History list. Transferred files in $saveLocationLabel will not be deleted.",
                    color = c.textSecondary,
                    style = DsType.bodyMd
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        pendingClearHistoryFilter = null
                        onClearHistory(filterToClear)
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = c.textDanger,
                        contentColor = c.textOnDanger
                    ),
                    shape = CircleShape,
                    modifier = Modifier.defaultMinSize(minHeight = DsSpacing.touchTarget)
                ) {
                    Text("Clear", fontWeight = FontWeight.SemiBold)
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { pendingClearHistoryFilter = null },
                    modifier = Modifier.defaultMinSize(minHeight = DsSpacing.touchTarget)
                ) {
                    Text("Cancel", color = c.textSecondary)
                }
            }
        )
    }

    // Destructive Confirmation: Reset Trusted Devices
    if (showResetTrustedConfirm) {
        AlertDialog(
            onDismissRequest = { showResetTrustedConfirm = false },
            containerColor = c.surfaceOverlay,
            shape = DsShapes.feature,
            title = { Text("Reset trusted devices?", color = c.textPrimary, style = DsType.titleMd) },
            text = {
                Text(
                    text = "All previously remembered peers will be cleared. Future transfers will require verification codes again.",
                    color = c.textSecondary,
                    style = DsType.bodyMd
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        showResetTrustedConfirm = false
                        onResetTrustedDevices()
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = c.textDanger,
                        contentColor = c.textOnDanger
                    ),
                    shape = CircleShape,
                    modifier = Modifier.defaultMinSize(minHeight = DsSpacing.touchTarget)
                ) {
                    Text("Reset", fontWeight = FontWeight.SemiBold)
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { showResetTrustedConfirm = false },
                    modifier = Modifier.defaultMinSize(minHeight = DsSpacing.touchTarget)
                ) {
                    Text("Cancel", color = c.textSecondary)
                }
            }
        )
    }

    // Cancel Active Transfer Confirmation
    if (showCancelTransferConfirm) {
        AlertDialog(
            onDismissRequest = { showCancelTransferConfirm = false },
            containerColor = c.surfaceOverlay,
            shape = DsShapes.feature,
            title = { Text("Cancel transfer?", color = c.textPrimary, style = DsType.titleMd) },
            text = {
                Text(
                    text = "The active 5 GHz Wi-Fi Direct transfer will stop immediately and incomplete data will be discarded.",
                    color = c.textSecondary,
                    style = DsType.bodyMd
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        showCancelTransferConfirm = false
                        onCancelActiveTransfer()
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = c.textDanger,
                        contentColor = c.textOnDanger
                    ),
                    shape = CircleShape,
                    modifier = Modifier.defaultMinSize(minHeight = DsSpacing.touchTarget)
                ) {
                    Text("Stop Transfer", fontWeight = FontWeight.SemiBold)
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { showCancelTransferConfirm = false },
                    modifier = Modifier.defaultMinSize(minHeight = DsSpacing.touchTarget)
                ) {
                    Text("Continue", color = c.textSecondary)
                }
            }
        )
    }

    // Selectable Logs Dialog (Copy & Clear support)
    if (showLogsDialog) {
        val logText = remember(logs) {
            if (logs.isEmpty()) "No events logged yet." else logs.takeLast(80).joinToString("\n")
        }
        AlertDialog(
            onDismissRequest = { showLogsDialog = false },
            containerColor = c.surfaceOverlay,
            shape = DsShapes.feature,
            title = {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Activity log", color = c.textPrimary, style = DsType.titleMd)
                    TextButton(
                        onClick = { onCopyText(logText) },
                        modifier = Modifier.defaultMinSize(minHeight = DsSpacing.touchTarget)
                    ) {
                        Text("Copy", color = c.textAccent, fontWeight = FontWeight.SemiBold)
                    }
                }
            },
            text = {
                Surface(
                    color = c.surfaceSunken,
                    shape = DsShapes.control,
                    border = BorderStroke(DsSpacing.borderHairline, c.borderSubtle),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 140.dp, max = 320.dp)
                ) {
                    SelectionContainer {
                        Text(
                            text = logText,
                            color = c.textSecondary,
                            fontSize = 11.sp,
                            lineHeight = 16.sp,
                            fontFamily = FontFamily.Monospace,
                            modifier = Modifier
                                .fillMaxWidth()
                                .verticalScroll(rememberScrollState())
                                .padding(12.dp)
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = { showLogsDialog = false },
                    modifier = Modifier.defaultMinSize(minHeight = DsSpacing.touchTarget)
                ) {
                    Text("Close", color = c.textPrimary, fontWeight = FontWeight.SemiBold)
                }
            },
            dismissButton = {
                if (logs.isNotEmpty()) {
                    TextButton(
                        onClick = onClearLogs,
                        modifier = Modifier.defaultMinSize(minHeight = DsSpacing.touchTarget)
                    ) {
                        Text("Clear", color = c.textDanger)
                    }
                }
            }
        )
    }

    val bgBackdrop = rememberLayerBackdrop()
    val contentBackdrop = rememberLayerBackdrop()
    val chromeBackdrop = rememberCombinedBackdrop(bgBackdrop, contentBackdrop)
    CompositionLocalProvider(
        LocalCardBackdrop provides bgBackdrop,
        LocalChromeBackdrop provides chromeBackdrop
    ) {
    BoxWithConstraints(
        modifier = Modifier.fillMaxSize()
    ) {
        LiquidGlassAmbientBackdrop(
            isDark = isDark,
            modifier = Modifier.layerBackdrop(bgBackdrop)
        )
        val windowClass = resolveWindowClass(maxWidth.value)
        val availWidthDp = maxWidth.value
        val availHeight = maxHeight
        val isShortViewport = availHeight < 680.dp
        val recentSent = remember(receivedItems) { receivedItems.filter { it.isOutgoing }.take(3) }
        val recentReceived = remember(receivedItems) { receivedItems.filter { !it.isOutgoing }.take(4) }

        @Composable
        fun RenderActiveTabContent(contentWidthDp: Float) {
            AnimatedContent(
                targetState = activeTab,
                transitionSpec = {
                    if (!animatorsEnabled) {
                        EnterTransition.None togetherWith ExitTransition.None
                    } else {
                        fadeIn(tween(durationMillis = 150, easing = DsMotion.EaseOut)) togetherWith
                            fadeOut(tween(durationMillis = DsMotion.DurationExitMs, easing = DsMotion.EaseExit))
                    }
                },
                label = "tabTransition",
                modifier = Modifier.fillMaxSize()
            ) { tab ->
                when (tab) {
                    0 -> SendHomeTab(
                        deviceName = deviceName,
                        running = running,
                        windowClass = windowClass,
                        stagedItems = stagedItems,
                        peers = peers,
                        selectedPeerId = selectedPeerId,
                        transferActive = transferProgress != null,
                        storageState = storageState,
                        recentSent = recentSent,
                        onRenameDeviceClick = onOpenRenameDialog,
                        onSelectPeer = { selectedPeerId = it },
                        onRemoveStaged = onRemoveStagedItem,
                        onClearStaged = onClearStagedItems,
                        onSendStaged = triggerSendWithTargetCheck,
                        onSendToPeer = { peerId ->
                            selectedPeerId = peerId
                            onSendStaged(peerId)
                        },
                        onOpenDestinationPicker = { showDestinationPickerDialog = true },
                        onPickImages = onPickImages,
                        onPickVideos = onPickVideos,
                        onPickDocs = onPickDocs,
                        onPickAudio = onPickAudio,
                        onStageLinkOrText = onOpenTextModal,
                        onPickAnyFiles = onPickAnyFiles,
                        onSwitchToHistory = {
                            historyFilter = 2
                            activeTab = 2
                        },
                        onCanOpenOrShareHistoryItem = onCanOpenOrShareHistoryItem,
                        onOpenRecentSent = onOpenRecentSent,
                        onRescan = onRescan
                    )
                    1 -> ReceiveRadarTab(
                        running = running,
                        deviceName = deviceName,
                        saveLocationLabel = saveLocationLabel,
                        autoAccept = autoAccept,
                        peers = peers,
                        p2pStatus = p2pStatus,
                        recentReceived = recentReceived,
                        windowClass = windowClass,
                        onRequestAutoAcceptChange = handleRequestAutoAccept,
                        onRescan = onRescan,
                        onStartSendToPeer = { peer ->
                            selectedPeerId = peer.id
                            activeTab = 0
                            if (stagedItems.isEmpty()) {
                                onPickAnyFiles()
                            }
                        },
                        onCanOpenOrShareHistoryItem = onCanOpenOrShareHistoryItem,
                        onOpenHistoryItem = onOpenRecentReceived,
                        onViewAllReceived = {
                            historyFilter = 1
                            activeTab = 2
                        }
                    )
                    2 -> TransfersHistoryScreen(
                        items = receivedItems,
                        filter = historyFilter,
                        query = historyQuery,
                        windowClass = windowClass,
                        maxContentWidthDp = contentWidthDp,
                        onQueryChange = { historyQuery = it },
                        onFilterChange = { historyFilter = it },
                        onCanOpenOrShareHistoryItem = onCanOpenOrShareHistoryItem,
                        onOpenItem = onOpenHistoryItem,
                        onShareItem = onShareHistoryItem,
                        onCopyText = onCopyText,
                        onRequestClearAll = { filterToClear -> pendingClearHistoryFilter = filterToClear }
                    )
                    else -> SettingsScreenTab(
                        running = running,
                        deviceName = deviceName,
                        platformSubtitle = platformSubtitle,
                        appVersion = appVersion,
                        saveLocationLabel = saveLocationLabel,
                        themeMode = themeMode,
                        autoAccept = autoAccept,
                        shareCellularInternet = shareCellularInternet,
                        proxyActualPort = proxyActualPort,
                        p2pStatus = p2pStatus,
                        endpoints = endpoints,
                        windowClass = windowClass,
                        onSelectThemeMode = onSelectThemeMode,
                        onToggleRunning = onToggleRunning,
                        onRequestAutoAcceptChange = handleRequestAutoAccept,
                        onToggleShareCellularInternet = onToggleShareCellularInternet,
                        onRenameDevice = onOpenRenameDialog,
                        onOpenDownloads = onOpenDownloads,
                        onRequestResetTrustedDevices = { showResetTrustedConfirm = true },
                        onRescanP2p = onRescanFromSettings,
                        onOpenLogsDialog = { showLogsDialog = true }
                    )
                }
            }
        }

        @Composable
        fun BannersAndProgressOverlay(horizontalPadding: Dp = DsSpacing.screenHorizontalCompact) {
            AnimatedVisibility(
                visible = !btEnabled || !wifiEnabled || !permsGranted,
                enter = if (animatorsEnabled) {
                    fadeIn(tween(DsMotion.DurationDefaultMs, easing = DsMotion.EaseOut)) +
                        expandVertically(tween(DsMotion.DurationDefaultMs, easing = DsMotion.EaseOut))
                } else {
                    fadeIn(tween(0))
                },
                exit = if (animatorsEnabled) {
                    fadeOut(tween(DsMotion.DurationFastMs, easing = DsMotion.EaseExit)) +
                        shrinkVertically(tween(DsMotion.DurationFastMs, easing = DsMotion.EaseExit))
                } else {
                    fadeOut(tween(0))
                }
            ) {
                RadioReadinessCard(
                    btEnabled = btEnabled,
                    wifiEnabled = wifiEnabled,
                    permsGranted = permsGranted,
                    onEnableBluetooth = onEnableBluetooth,
                    onEnableWifi = onEnableWifi,
                    onGrantPerms = onGrantPerms,
                    horizontalPadding = horizontalPadding
                )
            }
            AnimatedVisibility(
                visible = transferProgress != null,
                enter = if (animatorsEnabled) {
                    fadeIn(tween(DsMotion.DurationDefaultMs, easing = DsMotion.EaseOut)) +
                        expandVertically(tween(DsMotion.DurationDefaultMs, easing = DsMotion.EaseOut))
                } else {
                    fadeIn(tween(0))
                },
                exit = if (animatorsEnabled) {
                    fadeOut(tween(DsMotion.DurationFastMs, easing = DsMotion.EaseExit)) +
                        shrinkVertically(tween(DsMotion.DurationFastMs, easing = DsMotion.EaseExit))
                } else {
                    fadeOut(tween(0))
                }
            ) {
                transferProgress?.let { prog ->
                    Box(
                        modifier = if (isShortViewport && transferCardExpanded) {
                            Modifier
                                .heightIn(max = (availHeight * 0.56f).coerceAtLeast(220.dp))
                                .verticalScroll(rememberScrollState())
                        } else {
                            Modifier
                        }
                    ) {
                        LiveConnectionBridgeCard(
                            localDeviceName = deviceName,
                            progress = prog,
                            expanded = transferCardExpanded,
                            horizontalPadding = horizontalPadding,
                            onToggleExpanded = { transferCardExpanded = !transferCardExpanded },
                            onCancel = handleRequestCancelTransfer
                        )
                    }
                }
            }
        }

        when (windowClass) {
            GlideWindowClass.EXPANDED -> {
                Row(modifier = Modifier.fillMaxSize()) {
                    DesktopNavigationSidebar(
                        deviceName = deviceName,
                        platformSubtitle = platformSubtitle,
                        running = running,
                        isDark = isDark,
                        activeTab = activeTab,
                        stagedCount = stagedItems.size,
                        peerCount = peers.size,
                        historyCount = receivedItems.size,
                        onSelectTab = { activeTab = it },
                        onToggleTheme = onToggleTheme,
                        onRenameClick = onOpenRenameDialog,
                        onRescanClick = onRescanFromTopBar
                    )
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .layerBackdrop(contentBackdrop),
                        contentAlignment = Alignment.TopCenter
                    ) {
                        CompositionLocalProvider(
                            LocalScrollBottomInset provides DsSpacing.space4,
                            LocalChromeBackdrop provides bgBackdrop
                        ) {
                            Column(
                                modifier = Modifier
                                    .widthIn(max = 1280.dp)
                                    .fillMaxSize()
                                    .statusBarsPadding()
                                    .navigationBarsPadding()
                                    .padding(top = 16.dp)
                            ) {
                                val wideTitle = when (activeTab) {
                                    1 -> "Receive"
                                    2 -> "History"
                                    3 -> "Settings"
                                    else -> "Send"
                                }
                                Text(
                                    text = wideTitle,
                                    style = DsType.headline,
                                    color = c.textPrimary,
                                    modifier = Modifier.padding(horizontal = DsSpacing.screenHorizontalWide, vertical = DsSpacing.space1)
                                )
                                BannersAndProgressOverlay(horizontalPadding = DsSpacing.screenHorizontalWide)
                                RenderActiveTabContent(contentWidthDp = (availWidthDp - 264f).coerceAtLeast(520f))
                            }
                        }
                    }
                }
            }

            GlideWindowClass.MEDIUM -> {
                Row(modifier = Modifier.fillMaxSize()) {
                    MediumNavigationRail(
                        activeTab = activeTab,
                        isDark = isDark,
                        stagedCount = stagedItems.size,
                        peerCount = peers.size,
                        historyCount = receivedItems.size,
                        onSelectTab = { activeTab = it },
                        onToggleTheme = onToggleTheme,
                        onRescanClick = onRescanFromTopBar
                    )
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .layerBackdrop(contentBackdrop),
                        contentAlignment = Alignment.TopCenter
                    ) {
                        CompositionLocalProvider(
                            LocalScrollBottomInset provides DsSpacing.space4,
                            LocalChromeBackdrop provides bgBackdrop
                        ) {
                            Column(
                                modifier = Modifier
                                    .widthIn(max = 760.dp)
                                    .fillMaxSize()
                                    .navigationBarsPadding()
                            ) {
                                GlideTopBar(
                                    activeTab = activeTab,
                                    isDark = isDark,
                                    stagedCount = stagedItems.size,
                                    onToggleTheme = onToggleTheme,
                                    onRescanClick = onRescanFromTopBar,
                                    showBrandMark = false,
                                    showTrailingActions = false
                                )
                                BannersAndProgressOverlay(horizontalPadding = DsSpacing.screenHorizontalCompact)
                                RenderActiveTabContent(contentWidthDp = (availWidthDp - 88f).coerceAtLeast(420f))
                            }
                        }
                    }
                }
            }

            GlideWindowClass.COMPACT -> {
                Box(modifier = Modifier.fillMaxSize()) {
                    Column(modifier = Modifier.fillMaxSize()) {
                        GlideTopBar(
                            activeTab = activeTab,
                            isDark = isDark,
                            stagedCount = stagedItems.size,
                            onToggleTheme = onToggleTheme,
                            onRescanClick = onRescanFromTopBar
                        )
                        val compactBottomInset = 104.dp + WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxWidth()
                                .layerBackdrop(contentBackdrop)
                        ) {
                            CompositionLocalProvider(
                                LocalScrollBottomInset provides compactBottomInset,
                                LocalChromeBackdrop provides bgBackdrop
                            ) {
                                Column(modifier = Modifier.fillMaxSize()) {
                                    BannersAndProgressOverlay(horizontalPadding = DsSpacing.screenHorizontalCompact)
                                    RenderActiveTabContent(contentWidthDp = availWidthDp)
                                }
                            }
                        }
                    }
                    Box(
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .fillMaxWidth()
                            .navigationBarsPadding()
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        QuickShareBottomBar(
                            activeTab = activeTab,
                            stagedCount = stagedItems.size,
                            peerCount = peers.size,
                            historyCount = receivedItems.size,
                            onSelectTab = { activeTab = it }
                        )
                    }
                }
            }
        }
    }
    }
}
