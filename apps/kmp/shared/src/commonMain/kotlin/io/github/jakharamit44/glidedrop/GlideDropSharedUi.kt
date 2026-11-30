package io.github.jakharamit44.glidedrop

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ds.tokens.LocalDsColors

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

    // 4 Separate Tabs: 0 = Send, 1 = Receive, 2 = History, 3 = Settings
    var activeTab by rememberSaveable { mutableIntStateOf(0) }
    var historyFilter by rememberSaveable { mutableIntStateOf(0) }
    var historyQuery by rememberSaveable { mutableStateOf("") }
    var showLogs by rememberSaveable { mutableStateOf(false) }
    var selectedPeerId by rememberSaveable { mutableStateOf<String?>(null) }
    var showDestinationPickerDialog by rememberSaveable { mutableStateOf(false) }
    var hadStagedItems by rememberSaveable { mutableStateOf(false) }

    LaunchedEffect(stagedItems.isEmpty()) {
        val isEmpty = stagedItems.isEmpty()
        if (isEmpty && hadStagedItems) {
            selectedPeerId = null
            showDestinationPickerDialog = false
        }
        hadStagedItems = !isEmpty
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

    LaunchedEffect(receivedItems.size, activeTab) {
        onRefreshStorage()
    }

    // Explicit Multi-Device Destination Picker Modal
    if (showDestinationPickerDialog && peers.isNotEmpty()) {
        AlertDialog(
            onDismissRequest = { showDestinationPickerDialog = false },
            containerColor = c.surfaceOverlay,
            titleContentColor = c.textPrimary,
            textContentColor = c.textSecondary,
            shape = RoundedCornerShape(20.dp),
            title = {
                Text(
                    text = "Choose Destination Device",
                    fontWeight = FontWeight.Bold,
                    fontSize = 18.sp
                )
            },
            text = {
                Column(
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = "Select which nearby device should receive your ${stagedItems.size} ${if (stagedItems.size == 1) "file" else "files"}:",
                        color = c.textSecondary,
                        fontSize = 13.sp
                    )
                    peers.forEach { peer ->
                        val cleanName = peer.name.substringBefore(" (PSM")
                        val isSelected = peer.id == selectedPeerId
                        Surface(
                            color = if (isSelected) c.bgAccentSubtle else c.surfaceSunken,
                            shape = RoundedCornerShape(12.dp),
                            border = BorderStroke(
                                width = if (isSelected) 1.5.dp else 1.dp,
                                color = if (isSelected) c.bgActionPrimary else c.borderSubtle
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .clickable(role = Role.Button) {
                                    selectedPeerId = peer.id
                                    showDestinationPickerDialog = false
                                    onSendStaged(peer.id)
                                }
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Surface(
                                    color = c.bgActionPrimary.copy(alpha = 0.16f),
                                    shape = RoundedCornerShape(10.dp),
                                    modifier = Modifier.size(38.dp)
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Text(
                                            text = cleanName.firstOrNull()?.uppercase() ?: "D",
                                            color = c.textAccent,
                                            fontWeight = FontWeight.Bold,
                                            fontSize = 16.sp
                                        )
                                    }
                                }
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = cleanName,
                                        color = c.textPrimary,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 14.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = "${peer.transport} · ${peer.rssi} dBm",
                                        color = c.textSecondary,
                                        fontSize = 11.sp,
                                        style = TextStyle(fontFeatureSettings = "tnum")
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
                TextButton(onClick = { showDestinationPickerDialog = false }) {
                    Text("Cancel", color = c.textSecondary)
                }
            }
        )
    }

    // Incoming Ask Consent Modal
    incomingAsk?.let { ask ->
        if (ask.verificationCode != null) {
            var rememberPeerChecked by rememberSaveable(ask.senderName, ask.verificationCode) { mutableStateOf(false) }
            AlertDialog(
                onDismissRequest = { ask.onRespond(false, false) },
                containerColor = c.surfaceOverlay,
                titleContentColor = c.textPrimary,
                textContentColor = c.textSecondary,
                shape = RoundedCornerShape(20.dp),
                title = {
                    Text(
                        text = "Allow connection from ${ask.senderName}?",
                        fontWeight = FontWeight.Bold,
                        fontSize = 18.sp
                    )
                },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(
                            text = "${ask.senderName} wants to open a secure 5 GHz Wi-Fi Direct link to send you files. Accept only if the code below matches the one on ${ask.senderName}.",
                            color = c.textSecondary,
                            fontSize = 14.sp
                        )
                        Surface(
                            color = c.surfaceSunken,
                            shape = RoundedCornerShape(12.dp),
                            border = BorderStroke(1.dp, c.borderSubtle),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = ask.verificationCode,
                                color = c.textPrimary,
                                fontWeight = FontWeight.Bold,
                                fontSize = 28.sp,
                                textAlign = TextAlign.Center,
                                style = TextStyle(fontFeatureSettings = "tnum"),
                                modifier = Modifier.padding(12.dp).fillMaxWidth()
                            )
                        }
                        if (ask.canRememberPeer) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .defaultMinSize(minHeight = 48.dp)
                                    .clip(RoundedCornerShape(8.dp))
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
                                Text("Always allow ${ask.senderName}", color = c.textPrimary, fontSize = 14.sp)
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
                        shape = RoundedCornerShape(10.dp)
                    ) {
                        Text("Allow", fontWeight = FontWeight.SemiBold)
                    }
                },
                dismissButton = {
                    OutlinedButton(
                        onClick = { ask.onRespond(false, false) },
                        border = BorderStroke(1.dp, c.borderDefault),
                        shape = RoundedCornerShape(10.dp)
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
                shape = RoundedCornerShape(20.dp),
                title = {
                    Text(
                        text = "Incoming Transfer",
                        fontWeight = FontWeight.Bold,
                        fontSize = 18.sp
                    )
                },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = "${ask.senderName} wants to send:",
                            color = c.textSecondary,
                            fontSize = 14.sp
                        )
                        Surface(
                            color = c.surfaceSunken,
                            shape = RoundedCornerShape(12.dp),
                            border = BorderStroke(1.dp, c.borderSubtle),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Text(
                                    text = ask.summary,
                                    color = c.textPrimary,
                                    fontWeight = FontWeight.SemiBold,
                                    fontSize = 13.sp,
                                    maxLines = 4,
                                    overflow = TextOverflow.Ellipsis
                                )
                                if (ask.totalBytes > 0L) {
                                    Text(
                                        text = "Total size: ${formatBytesShared(ask.totalBytes)}",
                                        color = c.textAccent,
                                        fontSize = 12.sp,
                                        style = TextStyle(fontFeatureSettings = "tnum")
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
                        shape = RoundedCornerShape(10.dp)
                    ) {
                        Text("Accept", fontWeight = FontWeight.SemiBold)
                    }
                },
                dismissButton = {
                    OutlinedButton(
                        onClick = { ask.onRespond(false, false) },
                        border = BorderStroke(1.dp, c.borderDefault),
                        shape = RoundedCornerShape(10.dp)
                    ) {
                        Text("Decline", color = c.textPrimary)
                    }
                }
            )
        }
    }

    // Add Link / Text Snippet Dialog (stages into selection queue)
    if (showTextModal) {
        AlertDialog(
            onDismissRequest = onDismissTextModal,
            containerColor = c.surfaceOverlay,
            shape = RoundedCornerShape(20.dp),
            title = {
                Text(
                    text = "Stage Link or Note",
                    color = c.textPrimary,
                    fontWeight = FontWeight.Bold,
                    fontSize = 18.sp
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Add a URL or text note to your send queue",
                            color = c.textSecondary,
                            fontSize = 13.sp,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(onClick = onPasteClipboardToDraft) {
                            Text("Paste", color = c.textAccent, fontWeight = FontWeight.SemiBold)
                        }
                    }
                    OutlinedTextField(
                        value = textSnippetDraft,
                        onValueChange = onUpdateTextSnippetDraft,
                        placeholder = { Text("https://example.com or note\u2026", color = c.textTertiary) },
                        colors = glideTextFieldColors(),
                        shape = RoundedCornerShape(12.dp),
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
                        contentColor = c.textOnAction
                    ),
                    shape = RoundedCornerShape(10.dp)
                ) {
                    Text("Add to Selection", fontWeight = FontWeight.SemiBold)
                }
            },
            dismissButton = {
                TextButton(onClick = onDismissTextModal) {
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
            shape = RoundedCornerShape(20.dp),
            title = {
                Text("Device Name", color = c.textPrimary, fontWeight = FontWeight.Bold, fontSize = 18.sp)
            },
            text = {
                OutlinedTextField(
                    value = renameText,
                    onValueChange = onUpdateRenameText,
                    singleLine = true,
                    label = { Text("Visible to nearby devices") },
                    colors = glideTextFieldColors(),
                    shape = RoundedCornerShape(12.dp),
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
                    shape = RoundedCornerShape(10.dp)
                ) {
                    Text("Save", fontWeight = FontWeight.SemiBold)
                }
            },
            dismissButton = {
                TextButton(onClick = onDismissRenameDialog) {
                    Text("Cancel", color = c.textSecondary)
                }
            }
        )
    }

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(c.surfaceBase)
    ) {
        val isDesktopWide = maxWidth >= 820.dp
        val isTabletMedium = maxWidth in 600.dp..819.dp

        val recentSent = remember(receivedItems) { receivedItems.filter { it.isOutgoing }.take(3) }
        val recentReceived = remember(receivedItems) { receivedItems.filter { !it.isOutgoing }.take(4) }

        @Composable
        fun RenderActiveTabContent(wideMode: Boolean) {
            when (activeTab) {
                0 -> SendHomeTab(
                    stagedItems = stagedItems,
                    peers = peers,
                    selectedPeerId = selectedPeerId,
                    transferActive = transferProgress != null,
                    storageState = storageState,
                    recentSent = recentSent,
                    isWideLayout = wideMode,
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
                    onSwitchToReceive = { activeTab = 1 },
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
                    isWideLayout = wideMode,
                    onToggleAutoAccept = onSelectAutoAccept,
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
                    isWideLayout = wideMode,
                    onQueryChange = { historyQuery = it },
                    onFilterChange = { historyFilter = it },
                    onCanOpenOrShareHistoryItem = onCanOpenOrShareHistoryItem,
                    onOpenItem = onOpenHistoryItem,
                    onShareItem = onShareHistoryItem,
                    onCopyText = onCopyText,
                    onClearAll = onClearHistory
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
                    logs = logs,
                    showLogs = showLogs,
                    isWideLayout = wideMode,
                    onSelectThemeMode = onSelectThemeMode,
                    onToggleRunning = onToggleRunning,
                    onSelectAutoAccept = onSelectAutoAccept,
                    onToggleShareCellularInternet = onToggleShareCellularInternet,
                    onRenameDevice = onOpenRenameDialog,
                    onOpenDownloads = onOpenDownloads,
                    onResetTrustedDevices = onResetTrustedDevices,
                    onRescanP2p = onRescanFromSettings,
                    onToggleLogs = { showLogs = !showLogs },
                    onClearLogs = onClearLogs
                )
            }
        }

        if (isDesktopWide) {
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
                        .fillMaxHeight(),
                    contentAlignment = Alignment.TopCenter
                ) {
                    Column(
                        modifier = Modifier
                            .widthIn(max = 1240.dp)
                            .fillMaxSize()
                            .padding(top = 12.dp)
                    ) {
                        if (!btEnabled || !wifiEnabled || !permsGranted) {
                            RadioReadinessCard(
                                btEnabled = btEnabled,
                                wifiEnabled = wifiEnabled,
                                permsGranted = permsGranted,
                                onEnableBluetooth = onEnableBluetooth,
                                onEnableWifi = onEnableWifi,
                                onGrantPerms = onGrantPerms
                            )
                        }
                        AnimatedVisibility(visible = transferProgress != null) {
                            transferProgress?.let { prog ->
                                LiveConnectionBridgeCard(
                                    localDeviceName = deviceName,
                                    progress = prog,
                                    onCancel = onCancelActiveTransfer
                                )
                            }
                        }
                        RenderActiveTabContent(wideMode = true)
                    }
                }
            }
        } else {
            Scaffold(
                containerColor = c.surfaceBase,
                topBar = {
                    QuickShareTopBar(
                        deviceName = deviceName,
                        running = running,
                        isDark = isDark,
                        stagedCount = stagedItems.size,
                        onToggleTheme = onToggleTheme,
                        onRenameClick = onOpenRenameDialog,
                        onRescanClick = onRescanFromTopBar
                    )
                },
                bottomBar = {
                    QuickShareBottomBar(
                        activeTab = activeTab,
                        stagedCount = stagedItems.size,
                        peerCount = peers.size,
                        historyCount = receivedItems.size,
                        onSelectTab = { activeTab = it }
                    )
                }
            ) { innerPadding ->
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding),
                    contentAlignment = Alignment.TopCenter
                ) {
                    Column(
                        modifier = if (isTabletMedium) {
                            Modifier.widthIn(max = 680.dp).fillMaxSize()
                        } else {
                            Modifier.fillMaxSize()
                        }
                    ) {
                        if (!btEnabled || !wifiEnabled || !permsGranted) {
                            RadioReadinessCard(
                                btEnabled = btEnabled,
                                wifiEnabled = wifiEnabled,
                                permsGranted = permsGranted,
                                onEnableBluetooth = onEnableBluetooth,
                                onEnableWifi = onEnableWifi,
                                onGrantPerms = onGrantPerms
                            )
                        }

                        AnimatedVisibility(visible = transferProgress != null) {
                            transferProgress?.let { prog ->
                                LiveConnectionBridgeCard(
                                    localDeviceName = deviceName,
                                    progress = prog,
                                    onCancel = onCancelActiveTransfer
                                )
                            }
                        }

                        RenderActiveTabContent(wideMode = false)
                    }
                }
            }
        }
    }
}

@Composable
private fun DesktopNavigationSidebar(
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
    Surface(
        color = c.surfaceRaised,
        border = BorderStroke(1.dp, c.borderSubtle),
        modifier = Modifier
            .width(248.dp)
            .fillMaxHeight()
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 16.dp, vertical = 20.dp),
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                // Brand Header
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Surface(
                        color = c.bgActionPrimary,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.size(38.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            QuickVectorIcon(kind = QuickIconKind.SEND, tint = Color.White, size = 18.dp)
                        }
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "GlideDrop",
                            color = c.textPrimary,
                            fontWeight = FontWeight.Bold,
                            fontSize = 18.sp,
                            maxLines = 1
                        )
                        Text(
                            text = platformSubtitle,
                            color = c.textSecondary,
                            fontSize = 11.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                // Device Identity & Live Radio Chip
                Surface(
                    color = c.surfaceSunken,
                    shape = RoundedCornerShape(14.dp),
                    border = BorderStroke(1.dp, c.borderSubtle),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .clickable(role = Role.Button, onClick = onRenameClick)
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
                                    .size(8.dp)
                                    .clip(CircleShape)
                                    .background(if (running) c.bgSuccessBold else c.textTertiary)
                            )
                            Text(
                                text = if (running) "Discoverable Nearby" else "Receiver Paused",
                                color = if (running) c.textSuccess else c.textSecondary,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                        Text(
                            text = deviceName,
                            color = c.textPrimary,
                            fontWeight = FontWeight.Bold,
                            fontSize = 14.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "Click to rename device",
                            color = c.textTertiary,
                            fontSize = 10.sp
                        )
                    }
                }

                HorizontalDivider(color = c.borderSeparator)

                // Navigation Rail Items
                val navItems = listOf(
                    Triple(0, "Send", QuickIconKind.SEND) to stagedCount,
                    Triple(1, "Receive", QuickIconKind.RECEIVE) to peerCount,
                    Triple(2, "History", QuickIconKind.HISTORY) to historyCount,
                    Triple(3, "Settings", QuickIconKind.SETTINGS) to 0
                )
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    navItems.forEach { (item, badge) ->
                        val (idx, label, icon) = item
                        val selected = activeTab == idx
                        Surface(
                            color = if (selected) c.bgAccentSubtle else Color.Transparent,
                            shape = RoundedCornerShape(12.dp),
                            border = if (selected) BorderStroke(1.dp, c.borderAccent) else null,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(46.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .clickable(role = Role.Tab) { onSelectTab(idx) }
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(horizontal = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                QuickVectorIcon(
                                    kind = icon,
                                    tint = if (selected) c.textAccent else c.textSecondary,
                                    size = 18.dp
                                )
                                Text(
                                    text = label,
                                    color = if (selected) c.textAccent else c.textPrimary,
                                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                    fontSize = 14.sp,
                                    modifier = Modifier.weight(1f)
                                )
                                if (badge > 0) {
                                    Surface(
                                        color = if (selected) c.bgActionPrimary else c.surfaceSunken,
                                        shape = CircleShape
                                    ) {
                                        Text(
                                            text = badge.toString(),
                                            color = if (selected) c.textOnAction else c.textSecondary,
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.Bold,
                                            style = TextStyle(fontFeatureSettings = "tnum"),
                                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Bottom Actions: Rescan + Theme Switch
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                HorizontalDivider(color = c.borderSeparator)
                OutlinedButton(
                    onClick = onRescanClick,
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, c.borderDefault),
                    modifier = Modifier.fillMaxWidth().height(42.dp)
                ) {
                    QuickVectorIcon(kind = QuickIconKind.REFRESH, tint = c.textAccent, size = 15.dp)
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Rescan Nearby", color = c.textAccent, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                }
                OutlinedButton(
                    onClick = onToggleTheme,
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, c.borderDefault),
                    modifier = Modifier.fillMaxWidth().height(42.dp)
                ) {
                    QuickVectorIcon(
                        kind = if (isDark) QuickIconKind.SUN else QuickIconKind.MOON,
                        tint = c.textPrimary,
                        size = 15.dp
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = if (isDark) "Switch to Day Theme" else "Switch to Dark Theme",
                        color = c.textPrimary,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium
                    )
                }
            }
        }
    }
}

// ============================================================================
// TAB 0: SEND — Staged Selection Queue + Categories + Storage Donut + Quick Actions
// ============================================================================
@Composable
fun SendHomeTab(
    stagedItems: List<SharedStagedItem>,
    peers: List<GlideDropPeer>,
    selectedPeerId: String?,
    transferActive: Boolean,
    storageState: StorageState,
    recentSent: List<ReceivedItem>,
    isWideLayout: Boolean = false,
    onSelectPeer: (String) -> Unit,
    onRemoveStaged: (SharedStagedItem) -> Unit,
    onClearStaged: () -> Unit,
    onSendStaged: () -> Unit,
    onSendToPeer: (String) -> Unit = { peerId ->
        onSelectPeer(peerId)
        onSendStaged()
    },
    onOpenDestinationPicker: () -> Unit = {},
    onPickImages: () -> Unit,
    onPickVideos: () -> Unit,
    onPickDocs: () -> Unit,
    onPickAudio: () -> Unit,
    onStageLinkOrText: () -> Unit,
    onPickAnyFiles: () -> Unit,
    onSwitchToReceive: () -> Unit,
    onSwitchToHistory: () -> Unit,
    onCanOpenOrShareHistoryItem: (ReceivedItem) -> Boolean,
    onOpenRecentSent: (ReceivedItem) -> Unit,
    onRescan: () -> Unit
) {
    val c = LocalDsColors.current
    val activePeer = peers.firstOrNull { it.id == selectedPeerId } ?: if (peers.size == 1) peers.firstOrNull() else null

    @Composable
    fun CategoriesGridCard() {
        Surface(
            color = c.surfaceRaised,
            shape = RoundedCornerShape(20.dp),
            border = BorderStroke(1.dp, c.borderSubtle),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = GlideDropStrings.CATEGORIES_TITLE,
                        color = c.textPrimary,
                        fontWeight = FontWeight.Bold,
                        fontSize = 16.sp,
                        maxLines = 1
                    )
                    Text(
                        text = GlideDropStrings.CATEGORIES_SUBTITLE,
                        color = c.textTertiary,
                        fontSize = 12.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        textAlign = TextAlign.End,
                        modifier = Modifier.weight(1f)
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    CategoryCircleItem(
                        label = "Images",
                        badgeBg = Color(0xFF0EA5E9),
                        icon = QuickIconKind.IMAGE,
                        onClick = onPickImages,
                        modifier = Modifier.weight(1f)
                    )
                    CategoryCircleItem(
                        label = "Videos",
                        badgeBg = Color(0xFFEC4899),
                        icon = QuickIconKind.VIDEO,
                        onClick = onPickVideos,
                        modifier = Modifier.weight(1f)
                    )
                    CategoryCircleItem(
                        label = "Docs",
                        badgeBg = Color(0xFF16A34A),
                        icon = QuickIconKind.DOC,
                        onClick = onPickDocs,
                        modifier = Modifier.weight(1f)
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    CategoryCircleItem(
                        label = "Music",
                        badgeBg = Color(0xFFF59E0B),
                        icon = QuickIconKind.AUDIO,
                        onClick = onPickAudio,
                        modifier = Modifier.weight(1f)
                    )
                    CategoryCircleItem(
                        label = "Link / Note",
                        badgeBg = Color(0xFFEF4444),
                        icon = QuickIconKind.LINK,
                        onClick = onStageLinkOrText,
                        modifier = Modifier.weight(1f)
                    )
                    CategoryCircleItem(
                        label = "Files",
                        badgeBg = Color(0xFF6366F1),
                        icon = QuickIconKind.FOLDER,
                        onClick = onPickAnyFiles,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }
    }

    @Composable
    fun NearbyDevicesDestinationCard() {
        Surface(
            color = c.surfaceRaised,
            shape = RoundedCornerShape(20.dp),
            border = BorderStroke(1.dp, c.borderSubtle),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = if (peers.isEmpty()) "Nearby Devices" else "Destination Device (${peers.size} Nearby)",
                        color = c.textPrimary,
                        fontWeight = FontWeight.Bold,
                        fontSize = 15.sp
                    )
                    Box(
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 36.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .clickable(role = Role.Button, onClick = onRescan)
                            .padding(horizontal = 6.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "Rescan",
                            color = c.textAccent,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
                if (peers.isEmpty()) {
                    Text(
                        text = "Scanning for nearby Android, Windows, and Mac devices\u2026",
                        color = c.textSecondary,
                        fontSize = 12.sp
                    )
                } else {
                    peers.forEach { peer ->
                        val cleanName = peer.name.substringBefore(" (PSM")
                        val isSelected = activePeer?.id == peer.id
                        Surface(
                            color = if (isSelected) c.bgAccentSubtle else c.surfaceSunken,
                            shape = RoundedCornerShape(12.dp),
                            border = BorderStroke(
                                width = if (isSelected) 1.5.dp else 1.dp,
                                color = if (isSelected) c.bgActionPrimary else c.borderSubtle
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .clickable(role = Role.Button) {
                                    onSelectPeer(peer.id)
                                }
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(16.dp)
                                        .clip(CircleShape)
                                        .background(if (isSelected) c.bgActionPrimary else c.borderDefault),
                                    contentAlignment = Alignment.Center
                                ) {
                                    if (isSelected) {
                                        Box(
                                            modifier = Modifier
                                                .size(7.dp)
                                                .clip(CircleShape)
                                                .background(Color.White)
                                        )
                                    }
                                }
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = cleanName,
                                        color = c.textPrimary,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 14.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = "${peer.transport} · ${peer.rssi} dBm",
                                        color = c.textSecondary,
                                        fontSize = 11.sp,
                                        style = TextStyle(fontFeatureSettings = "tnum")
                                    )
                                }
                                SignalStrengthBars(rssi = peer.rssi)
                                Button(
                                    enabled = !transferActive,
                                    onClick = {
                                        if (stagedItems.isEmpty()) {
                                            onSelectPeer(peer.id)
                                            onPickAnyFiles()
                                        } else {
                                            onSendToPeer(peer.id)
                                        }
                                    },
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = c.bgActionPrimary,
                                        contentColor = c.textOnAction,
                                        disabledContainerColor = c.bgDisabled,
                                        disabledContentColor = c.textDisabled
                                    ),
                                    shape = RoundedCornerShape(9.dp),
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                                ) {
                                    Text(
                                        text = if (stagedItems.isEmpty()) "Select Files" else "Send",
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    @Composable
    fun PrimaryActionButtonsRow() {
        val sendDisabled = transferActive && stagedItems.isNotEmpty()
        val peerSuffix = activePeer?.name?.substringBefore(" (PSM")?.let { " to ${middleTruncateShared(it, 14)}" }.orEmpty()
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Surface(
                color = if (sendDisabled) c.bgDisabled else c.bgActionPrimary,
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier
                    .weight(1f)
                    .height(54.dp)
                    .pressableScale(
                        enabled = !sendDisabled,
                        onClick = {
                            if (stagedItems.isEmpty()) onPickAnyFiles() else onSendStaged()
                        }
                    )
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center
                ) {
                    QuickVectorIcon(
                        kind = QuickIconKind.SEND,
                        tint = if (sendDisabled) c.textDisabled else c.textOnAction,
                        size = 18.dp
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = when {
                            sendDisabled -> "Sending\u2026"
                            stagedItems.isEmpty() -> "Select Files"
                            activePeer == null && peers.size > 1 -> "Choose Device & Send (${stagedItems.size})"
                            else -> "Send (${stagedItems.size})$peerSuffix"
                        },
                        color = if (sendDisabled) c.textDisabled else c.textOnAction,
                        fontWeight = FontWeight.Bold,
                        fontSize = 15.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            Surface(
                color = c.bgSuccessBold,
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier
                    .weight(1f)
                    .height(54.dp)
                    .pressableScale(onClick = onSwitchToReceive)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center
                ) {
                    QuickVectorIcon(kind = QuickIconKind.RECEIVE, tint = c.textOnSuccess, size = 18.dp)
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "Receive",
                        color = c.textOnSuccess,
                        fontWeight = FontWeight.Bold,
                        fontSize = 15.sp,
                        maxLines = 1
                    )
                }
            }
        }
    }

    @Composable
    fun RecentSentCard() {
        if (recentSent.isEmpty()) return
        Surface(
            color = c.surfaceRaised,
            shape = RoundedCornerShape(20.dp),
            border = BorderStroke(1.dp, c.borderSubtle),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Recently Sent",
                        color = c.textPrimary,
                        fontWeight = FontWeight.Bold,
                        fontSize = 15.sp
                    )
                    Box(
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .clickable(role = Role.Button, onClick = onSwitchToHistory)
                            .padding(horizontal = 6.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "View all",
                            color = c.textAccent,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
                recentSent.forEach { sent ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = 48.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .clickable(role = Role.Button) { onOpenRecentSent(sent) }
                            .padding(vertical = 6.dp, horizontal = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Surface(
                            color = c.bgAccentSubtle,
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier.size(36.dp)
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                QuickVectorIcon(kind = QuickIconKind.UPLOAD, tint = c.iconAccent, size = 16.dp)
                            }
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = middleTruncateShared(sent.title, 30),
                                color = c.textPrimary,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = "To ${sent.peerName} · ${formatBytesShared(sent.sizeBytes)}",
                                color = c.textSecondary,
                                fontSize = 11.sp,
                                style = TextStyle(fontFeatureSettings = "tnum"),
                                maxLines = 1
                            )
                        }
                        Text(
                            text = if (onCanOpenOrShareHistoryItem(sent)) "Open" else "Copy",
                            color = c.textAccent,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }
        }
    }

    if (isWideLayout) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 24.dp, vertical = 14.dp),
            horizontalArrangement = Arrangement.spacedBy(20.dp)
        ) {
            Column(
                modifier = Modifier
                    .weight(1.06f)
                    .fillMaxHeight()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                if (stagedItems.isNotEmpty()) {
                    SelectedFilesStagingCard(
                        stagedItems = stagedItems,
                        peers = peers,
                        selectedPeerId = selectedPeerId,
                        transferActive = transferActive,
                        onSelectPeer = onSelectPeer,
                        onOpenDestinationPicker = onOpenDestinationPicker,
                        onAddMore = onPickAnyFiles,
                        onRemoveItem = onRemoveStaged,
                        onClearAll = onClearStaged,
                        onSendClick = onSendStaged,
                        onRescan = onRescan
                    )
                }
                CategoriesGridCard()
                PrimaryActionButtonsRow()
            }

            Column(
                modifier = Modifier
                    .weight(0.94f)
                    .fillMaxHeight()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                NearbyDevicesDestinationCard()
                StorageOverviewCard(storageState = storageState)
                RecentSentCard()
            }
        }
    } else {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            if (stagedItems.isNotEmpty()) {
                item {
                    SelectedFilesStagingCard(
                        stagedItems = stagedItems,
                        peers = peers,
                        selectedPeerId = selectedPeerId,
                        transferActive = transferActive,
                        onSelectPeer = onSelectPeer,
                        onOpenDestinationPicker = onOpenDestinationPicker,
                        onAddMore = onPickAnyFiles,
                        onRemoveItem = onRemoveStaged,
                        onClearAll = onClearStaged,
                        onSendClick = onSendStaged,
                        onRescan = onRescan
                    )
                }
            } else if (peers.isNotEmpty()) {
                item {
                    NearbyDevicesDestinationCard()
                }
            }

            item {
                CategoriesGridCard()
            }

            item {
                StorageOverviewCard(storageState = storageState)
            }

            item {
                PrimaryActionButtonsRow()
            }

            if (recentSent.isNotEmpty()) {
                item {
                    RecentSentCard()
                }
            }
        }
    }
}

@Composable
fun SelectedFilesStagingCard(
    stagedItems: List<SharedStagedItem>,
    peers: List<GlideDropPeer>,
    selectedPeerId: String?,
    transferActive: Boolean,
    onSelectPeer: (String) -> Unit,
    onOpenDestinationPicker: () -> Unit = {},
    onAddMore: () -> Unit,
    onRemoveItem: (SharedStagedItem) -> Unit,
    onClearAll: () -> Unit,
    onSendClick: () -> Unit,
    onRescan: () -> Unit
) {
    val c = LocalDsColors.current
    val totalBytes = stagedItems.sumOf { it.sizeBytes }
    val activePeer = peers.firstOrNull { it.id == selectedPeerId } ?: if (peers.size == 1) peers.firstOrNull() else null

    Surface(
        color = c.surfaceRaised,
        shape = RoundedCornerShape(20.dp),
        border = BorderStroke(1.5.dp, c.borderAccent),
        shadowElevation = 2.dp,
        modifier = Modifier.fillMaxWidth()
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
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "${stagedItems.size} ${if (stagedItems.size == 1) "file" else "files"} selected",
                        color = c.textPrimary,
                        fontWeight = FontWeight.Bold,
                        fontSize = 16.sp
                    )
                    Text(
                        text = "Total ${formatBytesShared(totalBytes)} · Choose destination & send",
                        color = c.textSecondary,
                        fontSize = 12.sp,
                        style = TextStyle(fontFeatureSettings = "tnum")
                    )
                }

                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    Box(
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .pressableScale(onClick = onAddMore),
                        contentAlignment = Alignment.Center
                    ) {
                        Surface(
                            color = c.bgAccentSubtle,
                            shape = RoundedCornerShape(10.dp)
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                QuickVectorIcon(kind = QuickIconKind.PLUS, tint = c.textAccent, size = 13.dp)
                                Text("Add", color = c.textAccent, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                            }
                        }
                    }
                    Box(
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .pressableScale(onClick = onClearAll),
                        contentAlignment = Alignment.Center
                    ) {
                        Surface(
                            color = c.bgNeutralSubtle,
                            shape = RoundedCornerShape(10.dp)
                        ) {
                            Text(
                                text = "Clear",
                                color = c.textSecondary,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp)
                            )
                        }
                    }
                }
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 220.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                stagedItems.forEach { item ->
                    Surface(
                        color = c.surfaceSunken,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 9.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            val badgeTint = when (item.category) {
                                "Image" -> Color(0xFF0EA5E9)
                                "Video" -> Color(0xFFEC4899)
                                "Doc" -> Color(0xFF16A34A)
                                "Audio" -> Color(0xFFF59E0B)
                                "Link" -> Color(0xFFEF4444)
                                else -> Color(0xFF6366F1)
                            }
                            Surface(
                                color = badgeTint.copy(alpha = 0.16f),
                                shape = RoundedCornerShape(9.dp),
                                modifier = Modifier.size(34.dp)
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    QuickVectorIcon(
                                        kind = when (item.category) {
                                            "Image" -> QuickIconKind.IMAGE
                                            "Video" -> QuickIconKind.VIDEO
                                            "Doc" -> QuickIconKind.DOC
                                            "Audio" -> QuickIconKind.AUDIO
                                            "Link" -> QuickIconKind.LINK
                                            else -> QuickIconKind.FOLDER
                                        },
                                        tint = badgeTint,
                                        size = 16.dp
                                    )
                                }
                            }

                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = middleTruncateShared(item.name, 30),
                                    color = c.textPrimary,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = "${item.category} · ${formatBytesShared(item.sizeBytes)}",
                                    color = c.textSecondary,
                                    fontSize = 11.sp,
                                    style = TextStyle(fontFeatureSettings = "tnum")
                                )
                            }

                            Box(
                                modifier = Modifier
                                    .size(48.dp)
                                    .clip(CircleShape)
                                    .semantics { contentDescription = "Remove ${item.name}" }
                                    .clickable(role = Role.Button) { onRemoveItem(item) },
                                contentAlignment = Alignment.Center
                            ) {
                                QuickVectorIcon(kind = QuickIconKind.CLOSE, tint = c.textTertiary, size = 14.dp)
                            }
                        }
                    }
                }
            }

            // Explicit Multi-Device Destination Picker Section
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = if (peers.size > 1) {
                            "Choose Destination Device (${peers.size} Nearby)"
                        } else {
                            "Destination Device"
                        },
                        color = c.textSecondary,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold
                    )
                    if (peers.isNotEmpty()) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            if (peers.size > 1) {
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(6.dp))
                                        .clickable(role = Role.Button, onClick = onOpenDestinationPicker)
                                        .padding(horizontal = 6.dp, vertical = 2.dp)
                                ) {
                                    Text(
                                        text = "Choose Device\u2026",
                                        color = c.textAccent,
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                            }
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(6.dp))
                                    .clickable(role = Role.Button, onClick = onRescan)
                                    .padding(horizontal = 6.dp, vertical = 2.dp)
                            ) {
                                Text(
                                    text = "Rescan",
                                    color = c.textAccent,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                        }
                    }
                }

                if (peers.isEmpty()) {
                    Surface(
                        color = c.surfaceSunken,
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(1.dp, c.borderSubtle),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = "Scanning for nearby devices (Android, Windows, Mac)\u2026",
                                color = c.textSecondary,
                                fontSize = 12.sp,
                                modifier = Modifier.weight(1f)
                            )
                            Box(
                                modifier = Modifier
                                    .defaultMinSize(minWidth = 48.dp, minHeight = 40.dp)
                                    .clip(RoundedCornerShape(8.dp))
                                    .clickable(role = Role.Button, onClick = onRescan)
                                    .padding(horizontal = 8.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = "Rescan",
                                    color = c.textAccent,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                        }
                    }
                } else {
                    peers.forEach { peer ->
                        val cleanName = peer.name.substringBefore(" (PSM")
                        val isSelected = activePeer?.id == peer.id
                        Surface(
                            color = if (isSelected) c.bgAccentSubtle else c.surfaceSunken,
                            shape = RoundedCornerShape(12.dp),
                            border = BorderStroke(
                                width = if (isSelected) 1.5.dp else 1.dp,
                                color = if (isSelected) c.bgActionPrimary else c.borderSubtle
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .clickable(role = Role.RadioButton) {
                                    onSelectPeer(peer.id)
                                }
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .defaultMinSize(minHeight = 48.dp)
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(18.dp)
                                        .clip(CircleShape)
                                        .background(if (isSelected) c.bgActionPrimary else c.borderDefault),
                                    contentAlignment = Alignment.Center
                                ) {
                                    if (isSelected) {
                                        Box(
                                            modifier = Modifier
                                                .size(8.dp)
                                                .clip(CircleShape)
                                                .background(Color.White)
                                        )
                                    }
                                }
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = cleanName,
                                        color = c.textPrimary,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.Bold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = "${peer.transport} · ${peer.rssi} dBm",
                                        color = c.textSecondary,
                                        fontSize = 11.sp,
                                        style = TextStyle(fontFeatureSettings = "tnum")
                                    )
                                }
                                SignalStrengthBars(rssi = peer.rssi)
                            }
                        }
                    }
                }
            }

            val peerNameLabel = activePeer?.name?.substringBefore(" (PSM")
            Button(
                enabled = !transferActive,
                onClick = onSendClick,
                colors = ButtonDefaults.buttonColors(
                    containerColor = c.bgActionPrimary,
                    contentColor = c.textOnAction,
                    disabledContainerColor = c.bgDisabled,
                    disabledContentColor = c.textDisabled
                ),
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(50.dp)
            ) {
                QuickVectorIcon(
                    kind = QuickIconKind.SEND,
                    tint = if (!transferActive) c.textOnAction else c.textDisabled,
                    size = 18.dp
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = if (transferActive) {
                        "Transfer in progress\u2026"
                    } else if (peerNameLabel != null) {
                        "Send ${stagedItems.size} ${if (stagedItems.size == 1) "File" else "Files"} to $peerNameLabel (${formatBytesShared(totalBytes)})"
                    } else if (peers.size > 1) {
                        "Choose Device & Send ${stagedItems.size} ${if (stagedItems.size == 1) "File" else "Files"} (${formatBytesShared(totalBytes)})"
                    } else {
                        "Send ${stagedItems.size} ${if (stagedItems.size == 1) "File" else "Files"} (${formatBytesShared(totalBytes)})"
                    },
                    fontWeight = FontWeight.Bold,
                    fontSize = 15.sp,
                    style = TextStyle(fontFeatureSettings = "tnum"),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
fun CategoryCircleItem(
    label: String,
    badgeBg: Color,
    icon: QuickIconKind,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val c = LocalDsColors.current
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(14.dp))
            .pressableScale(onClick = onClick)
            .padding(vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(7.dp)
    ) {
        Surface(
            color = badgeBg,
            shape = CircleShape,
            shadowElevation = 2.dp,
            modifier = Modifier.size(52.dp)
        ) {
            Box(contentAlignment = Alignment.Center) {
                QuickVectorIcon(kind = icon, tint = Color.White, size = 22.dp)
            }
        }
        Text(
            text = label,
            color = c.textPrimary,
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

// ============================================================================
// TAB 1: RECEIVE — Concentric Pulse Radar ("Looking for Connections…") + Available Devices
// ============================================================================
@Composable
fun ReceiveRadarTab(
    running: Boolean,
    deviceName: String,
    saveLocationLabel: String,
    autoAccept: Boolean,
    peers: List<GlideDropPeer>,
    p2pStatus: String,
    recentReceived: List<ReceivedItem>,
    isWideLayout: Boolean = false,
    onToggleAutoAccept: (Boolean) -> Unit,
    onRescan: () -> Unit,
    onStartSendToPeer: (GlideDropPeer) -> Unit,
    onCanOpenOrShareHistoryItem: (ReceivedItem) -> Boolean,
    onOpenHistoryItem: (ReceivedItem) -> Unit,
    onViewAllReceived: () -> Unit
) {
    val c = LocalDsColors.current
    val animateRadar = running && rememberPlatformAnimatorsEnabled()
    val radarWaveState: State<Float>? = if (animateRadar) {
        val pulseTransition = rememberInfiniteTransition(label = "receiveRadar")
        pulseTransition.animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                animation = tween(2400, easing = LinearEasing),
                repeatMode = RepeatMode.Restart
            ),
            label = "radarWave"
        )
    } else {
        null
    }

    @Composable
    fun RadarScannerCard() {
        Surface(
            color = c.surfaceRaised,
            shape = RoundedCornerShape(22.dp),
            border = BorderStroke(1.dp, c.borderSubtle),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = "Nearby Bluetooth & 5GHz Wi-Fi Direct",
                    color = c.textSecondary,
                    fontSize = 13.sp
                )
                Text(
                    text = if (!running) {
                        "Receiver Paused"
                    } else if (peers.isEmpty()) {
                        "Looking for Connections\u2026"
                    } else {
                        "${peers.size} ${if (peers.size == 1) "Device" else "Devices"} Nearby"
                    },
                    color = c.textPrimary,
                    fontWeight = FontWeight.Bold,
                    fontSize = 22.sp
                )

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(232.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Box(
                        modifier = Modifier
                            .width(300.dp)
                            .height(228.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        val accentColor = c.bgActionPrimary
                        Canvas(modifier = Modifier.size(216.dp)) {
                            val center = Offset(size.width / 2f, size.height / 2f)
                            val maxR = size.minDimension / 2f
                            drawCircle(color = accentColor.copy(alpha = 0.08f), radius = maxR, center = center)
                            drawCircle(color = accentColor.copy(alpha = 0.14f), radius = maxR * 0.72f, center = center)
                            drawCircle(color = accentColor.copy(alpha = 0.24f), radius = maxR * 0.46f, center = center)
                            val radarWave = radarWaveState?.value
                            if (radarWave != null) {
                                val pulseR = maxR * (0.28f + 0.72f * radarWave)
                                drawCircle(
                                    color = accentColor.copy(alpha = (1f - radarWave) * 0.35f),
                                    radius = pulseR,
                                    center = center,
                                    style = Stroke(width = 2.5.dp.toPx())
                                )
                            }
                        }

                        Surface(
                            color = c.bgActionPrimary,
                            shape = CircleShape,
                            shadowElevation = 6.dp,
                            modifier = Modifier
                                .size(62.dp)
                                .pressableScale(
                                    contentDesc = "Scan for nearby devices",
                                    onClick = onRescan
                                )
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                QuickVectorIcon(kind = QuickIconKind.BLUETOOTH, tint = Color.White, size = 26.dp)
                            }
                        }

                        val orbitalPositions = listOf(
                            Alignment.TopEnd to PaddingValues(end = 6.dp, top = 12.dp),
                            Alignment.BottomStart to PaddingValues(start = 6.dp, bottom = 12.dp),
                            Alignment.TopStart to PaddingValues(start = 6.dp, top = 12.dp),
                            Alignment.BottomEnd to PaddingValues(end = 6.dp, bottom = 12.dp)
                        )
                        peers.take(4).forEachIndexed { idx, radarPeer ->
                            val cleanTitle = radarPeer.name.substringBefore(" (PSM")
                            val (posAlign, posPad) = orbitalPositions[idx]
                            Surface(
                                color = c.surfaceRaised,
                                shape = CircleShape,
                                border = BorderStroke(2.dp, c.bgSuccessBold),
                                shadowElevation = 4.dp,
                                modifier = Modifier
                                    .align(posAlign)
                                    .padding(posPad)
                                    .defaultMinSize(minWidth = 48.dp, minHeight = 40.dp)
                                    .pressableScale(
                                        role = Role.Button,
                                        contentDesc = "Send files to $cleanTitle"
                                    ) { onStartSendToPeer(radarPeer) }
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(8.dp)
                                            .clip(CircleShape)
                                            .background(c.bgSuccessBold)
                                    )
                                    Text(
                                        text = middleTruncateShared(cleanTitle, 14),
                                        color = c.textPrimary,
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1
                                    )
                                }
                            }
                        }
                    }
                }

                Surface(
                    color = c.surfaceSunken,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Visible as \"$deviceName\"",
                                color = c.textPrimary,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = if (autoAccept) "Auto-accepting incoming files to $saveLocationLabel" else "Ask before saving incoming files",
                                color = c.textSecondary,
                                fontSize = 11.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            FilterChipPill(
                                label = "Ask First",
                                selected = !autoAccept,
                                onClick = { onToggleAutoAccept(false) }
                            )
                            FilterChipPill(
                                label = "Auto",
                                selected = autoAccept,
                                onClick = { onToggleAutoAccept(true) }
                            )
                        }
                    }
                }
            }
        }
    }

    @Composable
    fun AvailableDevicesAndRecentColumn() {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(
                text = "Available Devices",
                color = c.textPrimary,
                fontWeight = FontWeight.Bold,
                fontSize = 16.sp,
                modifier = Modifier.padding(horizontal = 4.dp)
            )
            if (peers.isEmpty()) {
                Surface(
                    color = c.surfaceRaised,
                    shape = RoundedCornerShape(16.dp),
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
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Waiting for nearby devices\u2026",
                                color = c.textPrimary,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = p2pStatus,
                                color = c.textSecondary,
                                fontSize = 12.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        OutlinedButton(
                            onClick = onRescan,
                            shape = RoundedCornerShape(10.dp),
                            border = BorderStroke(1.dp, c.borderDefault)
                        ) {
                            Text("Rescan", color = c.textAccent, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            } else {
                peers.forEach { peer ->
                    val cleanName = peer.name.substringBefore(" (PSM")
                    Surface(
                        color = c.surfaceRaised,
                        shape = RoundedCornerShape(16.dp),
                        border = BorderStroke(1.dp, c.borderSubtle),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Surface(
                                color = c.bgAccentSubtle,
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier.size(46.dp)
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Text(
                                        text = cleanName.firstOrNull()?.uppercase() ?: "D",
                                        color = c.textAccent,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 18.sp
                                    )
                                }
                            }
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = cleanName,
                                    color = c.textPrimary,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 15.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = "${peer.transport} · ${peer.rssi} dBm",
                                    color = c.textSecondary,
                                    fontSize = 12.sp,
                                    style = TextStyle(fontFeatureSettings = "tnum")
                                )
                            }
                            SignalStrengthBars(rssi = peer.rssi)
                            Button(
                                onClick = { onStartSendToPeer(peer) },
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = c.bgActionPrimary,
                                    contentColor = c.textOnAction
                                ),
                                shape = RoundedCornerShape(10.dp),
                                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp)
                            ) {
                                Text("Send Files", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                            }
                        }
                    }
                }
            }

            if (recentReceived.isNotEmpty()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 4.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Recently Received",
                        color = c.textPrimary,
                        fontWeight = FontWeight.Bold,
                        fontSize = 16.sp
                    )
                    Box(
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .clickable(role = Role.Button, onClick = onViewAllReceived)
                            .padding(horizontal = 6.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "View all",
                            color = c.textAccent,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
                recentReceived.forEach { rx ->
                    val canOpen = remember(rx) { onCanOpenOrShareHistoryItem(rx) }
                    Surface(
                        color = c.surfaceRaised,
                        shape = RoundedCornerShape(14.dp),
                        border = BorderStroke(1.dp, c.borderSubtle),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onOpenHistoryItem(rx) }
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Surface(
                                color = c.bgSuccessSubtle,
                                shape = RoundedCornerShape(10.dp),
                                modifier = Modifier.size(38.dp)
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    QuickVectorIcon(kind = QuickIconKind.DOWNLOAD, tint = c.textSuccess, size = 16.dp)
                                }
                            }
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = middleTruncateShared(rx.title, 30),
                                    color = c.textPrimary,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = "From ${rx.peerName} · ${formatBytesShared(rx.sizeBytes)}",
                                    color = c.textSecondary,
                                    fontSize = 11.sp,
                                    style = TextStyle(fontFeatureSettings = "tnum")
                                )
                            }
                            Text(
                                text = if (canOpen) "Open" else "Copy",
                                color = c.textAccent,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                }
            }
        }
    }

    if (isWideLayout) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 24.dp, vertical = 14.dp),
            horizontalArrangement = Arrangement.spacedBy(20.dp)
        ) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                RadarScannerCard()
            }
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                AvailableDevicesAndRecentColumn()
            }
        }
    } else {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            item {
                RadarScannerCard()
            }
            item {
                AvailableDevicesAndRecentColumn()
            }
        }
    }
}

// ============================================================================
// TAB 2: HISTORY — Search Bar + Filter Pills + Received / Sent File Cards
// ============================================================================
@Composable
fun TransfersHistoryScreen(
    items: List<ReceivedItem>,
    filter: Int,
    query: String,
    isWideLayout: Boolean = false,
    onQueryChange: (String) -> Unit,
    onFilterChange: (Int) -> Unit,
    onCanOpenOrShareHistoryItem: (ReceivedItem) -> Boolean,
    onOpenItem: (ReceivedItem) -> Unit,
    onShareItem: (ReceivedItem) -> Unit,
    onCopyText: (String) -> Unit,
    onClearAll: (Int) -> Unit
) {
    val c = LocalDsColors.current
    val filtered = remember(items, filter, query) {
        items.filter { item ->
            val dirMatch = when (filter) {
                1 -> !item.isOutgoing
                2 -> item.isOutgoing
                else -> true
            }
            val q = query.trim()
            val qMatch = q.isEmpty() ||
                item.title.contains(q, ignoreCase = true) ||
                item.peerName.contains(q, ignoreCase = true) ||
                item.pathOrUrl.contains(q, ignoreCase = true)
            dirMatch && qMatch
        }
    }

    @Composable
    fun HistoryItemCard(item: ReceivedItem, modifier: Modifier = Modifier) {
        Surface(
            color = c.surfaceRaised,
            shape = RoundedCornerShape(16.dp),
            border = BorderStroke(1.dp, c.borderSubtle),
            modifier = modifier
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Surface(
                        color = if (item.isOutgoing) c.bgAccentSubtle else c.bgSuccessSubtle,
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.size(40.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            QuickVectorIcon(
                                kind = if (item.isOutgoing) QuickIconKind.UPLOAD else QuickIconKind.DOWNLOAD,
                                tint = if (item.isOutgoing) c.textAccent else c.textSuccess,
                                size = 18.dp
                            )
                        }
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = middleTruncateShared(item.title, 32),
                            color = c.textPrimary,
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 14.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "${if (item.isOutgoing) "Sent to" else "From"} ${item.peerName} · ${formatBytesShared(item.sizeBytes)} · ${formatTransferTimestamp(item.timestampMs)}",
                            color = c.textSecondary,
                            fontSize = 11.sp,
                            style = TextStyle(fontFeatureSettings = "tnum"),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                if (onCanOpenOrShareHistoryItem(item)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End
                    ) {
                        if (item.isUrl) {
                            TextButton(onClick = { onCopyText(item.pathOrUrl) }) {
                                Text("Copy Link", color = c.textSecondary, fontSize = 12.sp)
                            }
                        }
                        TextButton(onClick = { onShareItem(item) }) {
                            Text("Share", color = c.textSecondary, fontSize = 12.sp)
                        }
                        TextButton(onClick = { onOpenItem(item) }) {
                            Text("Open", color = c.textAccent, fontWeight = FontWeight.SemiBold, fontSize = 12.sp)
                        }
                    }
                } else {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End
                    ) {
                        TextButton(onClick = { onCopyText(item.title) }) {
                            Text("Copy Name", color = c.textSecondary, fontSize = 12.sp)
                        }
                    }
                }
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = if (isWideLayout) 24.dp else 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        if (isWideLayout) {
            val rxItems = remember(items) { items.filter { !it.isOutgoing } }
            val txItems = remember(items) { items.filter { it.isOutgoing } }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Surface(
                    color = c.surfaceRaised,
                    shape = RoundedCornerShape(16.dp),
                    border = BorderStroke(1.dp, c.borderSubtle),
                    modifier = Modifier.weight(1f)
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        Text("Received", color = c.textSuccess, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                        Text(
                            text = formatBytesShared(rxItems.sumOf { it.sizeBytes }),
                            color = c.textPrimary,
                            fontSize = 18.sp,
                            fontWeight = FontWeight.Bold,
                            style = TextStyle(fontFeatureSettings = "tnum")
                        )
                        Text("${rxItems.size} ${if (rxItems.size == 1) "item" else "items"}", color = c.textSecondary, fontSize = 11.sp)
                    }
                }
                Surface(
                    color = c.surfaceRaised,
                    shape = RoundedCornerShape(16.dp),
                    border = BorderStroke(1.dp, c.borderSubtle),
                    modifier = Modifier.weight(1f)
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        Text("Sent", color = c.textAccent, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                        Text(
                            text = formatBytesShared(txItems.sumOf { it.sizeBytes }),
                            color = c.textPrimary,
                            fontSize = 18.sp,
                            fontWeight = FontWeight.Bold,
                            style = TextStyle(fontFeatureSettings = "tnum")
                        )
                        Text("${txItems.size} ${if (txItems.size == 1) "item" else "items"}", color = c.textSecondary, fontSize = 11.sp)
                    }
                }
            }
        }

        OutlinedTextField(
            value = query,
            onValueChange = onQueryChange,
            singleLine = true,
            placeholder = { Text("Search for a file or device\u2026", color = c.textTertiary, fontSize = 13.sp) },
            leadingIcon = {
                QuickVectorIcon(kind = QuickIconKind.SEARCH, tint = c.iconSubtle, size = 17.dp)
            },
            trailingIcon = {
                if (query.isNotEmpty()) {
                    Box(
                        modifier = Modifier
                            .size(48.dp)
                            .clip(CircleShape)
                            .semantics { contentDescription = "Clear search" }
                            .clickable(role = Role.Button) { onQueryChange("") },
                        contentAlignment = Alignment.Center
                    ) {
                        QuickVectorIcon(kind = QuickIconKind.CLOSE, tint = c.iconSubtle, size = 13.dp)
                    }
                }
            },
            colors = glideTextFieldColors(),
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier.fillMaxWidth()
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChipPill("All (${items.size})", filter == 0) { onFilterChange(0) }
                FilterChipPill("Received", filter == 1) { onFilterChange(1) }
                FilterChipPill("Sent", filter == 2) { onFilterChange(2) }
            }
            if (items.isNotEmpty()) {
                Box(
                    modifier = Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .clickable(role = Role.Button) { onClearAll(filter) }
                        .padding(horizontal = 8.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "Clear",
                        color = c.textDanger,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
        }

        if (filtered.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = if (items.isEmpty()) "No transfer history yet" else "No matching files found",
                    color = c.textTertiary,
                    fontSize = 14.sp
                )
            }
        } else if (isWideLayout) {
            val rows = remember(filtered) { filtered.chunked(2) }
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                itemsIndexed(
                    rows,
                    key = { _, row -> "${row.first().timestampMs}:${row.first().isOutgoing}:${row.first().pathOrUrl}:${row.first().title}" }
                ) { _, row ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(14.dp)
                    ) {
                        HistoryItemCard(row[0], modifier = Modifier.weight(1f))
                        if (row.size > 1) {
                            HistoryItemCard(row[1], modifier = Modifier.weight(1f))
                        } else {
                            Spacer(modifier = Modifier.weight(1f))
                        }
                    }
                }
            }
        } else {
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                itemsIndexed(
                    filtered,
                    key = { _, item -> "${item.timestampMs}:${item.isOutgoing}:${item.pathOrUrl}:${item.title}" }
                ) { _, item ->
                    HistoryItemCard(item, modifier = Modifier.fillMaxWidth())
                }
            }
        }
    }
}

// ============================================================================
// TAB 3: SETTINGS — Theme Selector (Day / Dark / System) + Receive Mode + Radio
// ============================================================================
@Composable
fun SettingsScreenTab(
    running: Boolean,
    deviceName: String,
    platformSubtitle: String,
    appVersion: String,
    saveLocationLabel: String,
    themeMode: String,
    autoAccept: Boolean,
    shareCellularInternet: Boolean,
    proxyActualPort: Int,
    p2pStatus: String,
    endpoints: List<String>,
    logs: List<String>,
    showLogs: Boolean,
    isWideLayout: Boolean = false,
    onSelectThemeMode: (String) -> Unit,
    onToggleRunning: (Boolean) -> Unit,
    onSelectAutoAccept: (Boolean) -> Unit,
    onToggleShareCellularInternet: (Boolean) -> Unit,
    onRenameDevice: () -> Unit,
    onOpenDownloads: () -> Unit,
    onResetTrustedDevices: () -> Unit,
    onRescanP2p: () -> Unit,
    onToggleLogs: () -> Unit,
    onClearLogs: () -> Unit
) {
    val c = LocalDsColors.current

    @Composable
    fun AppearanceCard() {
        Surface(
            color = c.surfaceRaised,
            shape = RoundedCornerShape(20.dp),
            border = BorderStroke(1.dp, c.borderSubtle),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = "Appearance",
                    color = c.textPrimary,
                    fontWeight = FontWeight.Bold,
                    fontSize = 16.sp
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    ThemeOptionButton(
                        label = "Day",
                        selected = themeMode == "light",
                        icon = QuickIconKind.SUN,
                        onClick = { onSelectThemeMode("light") },
                        modifier = Modifier.weight(1f)
                    )
                    ThemeOptionButton(
                        label = "Dark",
                        selected = themeMode == "dark",
                        icon = QuickIconKind.MOON,
                        onClick = { onSelectThemeMode("dark") },
                        modifier = Modifier.weight(1f)
                    )
                    ThemeOptionButton(
                        label = "System",
                        selected = themeMode == "system",
                        icon = null,
                        onClick = { onSelectThemeMode("system") },
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }
    }

    @Composable
    fun ApprovalModeCard() {
        Surface(
            color = c.surfaceRaised,
            shape = RoundedCornerShape(20.dp),
            border = BorderStroke(1.dp, c.borderSubtle),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = "Incoming File Approval",
                    color = c.textPrimary,
                    fontWeight = FontWeight.Bold,
                    fontSize = 16.sp
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    FilterChipPill(
                        label = "Ask First",
                        selected = !autoAccept,
                        onClick = { onSelectAutoAccept(false) },
                        modifier = Modifier.weight(1f)
                    )
                    FilterChipPill(
                        label = "Auto-Accept",
                        selected = autoAccept,
                        onClick = { onSelectAutoAccept(true) },
                        modifier = Modifier.weight(1f)
                    )
                }
                Text(
                    text = if (autoAccept) {
                        "Incoming files save directly to $saveLocationLabel without prompting."
                    } else {
                        "Each incoming transfer shows sender name, file list, and size before saving."
                    },
                    color = c.textSecondary,
                    fontSize = 12.sp
                )
            }
        }
    }

    @Composable
    fun InternetSharingProxyCard() {
        Surface(
            color = c.surfaceRaised,
            shape = RoundedCornerShape(20.dp),
            border = BorderStroke(1.dp, c.borderSubtle),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = "P2P Internet Sharing Proxy",
                    color = c.textPrimary,
                    fontWeight = FontWeight.Bold,
                    fontSize = 16.sp
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    FilterChipPill(
                        label = "Share Internet",
                        selected = shareCellularInternet,
                        onClick = { onToggleShareCellularInternet(true) },
                        modifier = Modifier.weight(1f)
                    )
                    FilterChipPill(
                        label = "Disabled",
                        selected = !shareCellularInternet,
                        onClick = { onToggleShareCellularInternet(false) },
                        modifier = Modifier.weight(1f)
                    )
                }
                val proxyPortLabel = if (proxyActualPort > 0) {
                    "active on port $proxyActualPort"
                } else {
                    "OS-assigned port"
                }
                Text(
                    text = if (shareCellularInternet) {
                        "Runs an embedded Dual-Protocol Proxy (SOCKS5 + HTTP CONNECT, $proxyPortLabel). When a nearby Mac or PC connects to 5GHz Wi-Fi Direct, it can route internet traffic through this device."
                    } else {
                        "Proxy disabled. Nearby devices will not route internet traffic through this device during P2P transfers."
                    },
                    color = c.textSecondary,
                    fontSize = 12.sp
                )
            }
        }
    }

    @Composable
    fun DeviceIdentityCard() {
        Surface(
            color = c.surfaceRaised,
            shape = RoundedCornerShape(20.dp),
            border = BorderStroke(1.dp, c.borderSubtle),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Device Name", color = c.textSecondary, fontSize = 12.sp)
                        Text(
                            text = deviceName,
                            color = c.textPrimary,
                            fontWeight = FontWeight.Bold,
                            fontSize = 15.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    OutlinedButton(
                        onClick = onRenameDevice,
                        shape = RoundedCornerShape(10.dp),
                        border = BorderStroke(1.dp, c.borderDefault)
                    ) {
                        Text("Rename", color = c.textPrimary, fontSize = 12.sp)
                    }
                }

                HorizontalDivider(color = c.borderSeparator)

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Save Location", color = c.textSecondary, fontSize = 12.sp)
                        Text(saveLocationLabel, color = c.textPrimary, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                    }
                    OutlinedButton(
                        onClick = onOpenDownloads,
                        shape = RoundedCornerShape(10.dp),
                        border = BorderStroke(1.dp, c.borderDefault)
                    ) {
                        Text("Open Folder", color = c.textAccent, fontSize = 12.sp)
                    }
                }

                HorizontalDivider(color = c.borderSeparator)

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Paired Security", color = c.textSecondary, fontSize = 12.sp)
                        Text("Require verification code again", color = c.textPrimary, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                    }
                    OutlinedButton(
                        onClick = onResetTrustedDevices,
                        shape = RoundedCornerShape(10.dp),
                        border = BorderStroke(1.dp, c.borderDefault)
                    ) {
                        Text("Reset Trusted Devices", color = c.textDanger, fontSize = 12.sp)
                    }
                }
            }
        }
    }

    @Composable
    fun ServiceDiagnosticsCard() {
        Surface(
            color = c.surfaceRaised,
            shape = RoundedCornerShape(20.dp),
            border = BorderStroke(1.dp, c.borderSubtle),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Background P2P Service",
                            color = c.textPrimary,
                            fontWeight = FontWeight.Bold,
                            fontSize = 15.sp
                        )
                        Text(
                            text = p2pStatus,
                            color = c.textSecondary,
                            fontSize = 12.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Switch(
                        checked = running,
                        onCheckedChange = onToggleRunning,
                        colors = SwitchDefaults.colors(
                            checkedThumbColor = Color.White,
                            checkedTrackColor = c.bgActionPrimary,
                            checkedBorderColor = c.bgActionPrimary,
                            uncheckedThumbColor = c.textSecondary,
                            uncheckedTrackColor = c.surfaceSunken,
                            uncheckedBorderColor = c.borderDefault
                        )
                    )
                }

                if (endpoints.isNotEmpty()) {
                    endpoints.forEach { ep ->
                        Text(
                            text = "• $ep",
                            color = c.textTertiary,
                            fontSize = 11.sp,
                            fontFamily = FontFamily.Monospace
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    OutlinedButton(
                        onClick = onRescanP2p,
                        shape = RoundedCornerShape(10.dp),
                        border = BorderStroke(1.dp, c.borderDefault),
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("Refresh Radio", color = c.textPrimary, fontSize = 12.sp)
                    }
                    OutlinedButton(
                        onClick = onToggleLogs,
                        shape = RoundedCornerShape(10.dp),
                        border = BorderStroke(1.dp, c.borderDefault),
                        modifier = Modifier.weight(1f)
                    ) {
                        Text(if (showLogs) "Hide Logs" else "Show Logs", color = c.textSecondary, fontSize = 12.sp)
                    }
                }

                if (showLogs) {
                    Surface(
                        color = c.surfaceSunken,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text("Activity Log", color = c.textSecondary, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                Box(
                                    modifier = Modifier
                                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                        .clip(RoundedCornerShape(8.dp))
                                        .clickable(role = Role.Button, onClick = onClearLogs)
                                        .padding(horizontal = 8.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        text = "Clear",
                                        color = c.textAccent,
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                }
                            }
                            if (logs.isEmpty()) {
                                Text("No events logged yet.", color = c.textTertiary, fontSize = 11.sp)
                            } else {
                                logs.takeLast(20).forEach { line ->
                                    Text(
                                        text = line,
                                        color = c.textSecondary,
                                        fontSize = 10.sp,
                                        fontFamily = FontFamily.Monospace
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    @Composable
    fun AppVersionCard() {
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
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = "App Version",
                        color = c.textPrimary,
                        fontWeight = FontWeight.Bold,
                        fontSize = 15.sp
                    )
                    Text(
                        text = platformSubtitle,
                        color = c.textSecondary,
                        fontSize = 12.sp
                    )
                }
                Surface(
                    color = c.surfaceSunken,
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, c.borderSubtle)
                ) {
                    Text(
                        text = "v$appVersion",
                        color = c.textPrimary,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 12.sp,
                        fontFamily = FontFamily.Monospace,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                    )
                }
            }
        }
    }

    if (isWideLayout) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 24.dp, vertical = 14.dp),
            horizontalArrangement = Arrangement.spacedBy(20.dp)
        ) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                AppearanceCard()
                ApprovalModeCard()
                InternetSharingProxyCard()
            }
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                DeviceIdentityCard()
                ServiceDiagnosticsCard()
                AppVersionCard()
            }
        }
    } else {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            item { AppearanceCard() }
            item { ApprovalModeCard() }
            item { InternetSharingProxyCard() }
            item { DeviceIdentityCard() }
            item { ServiceDiagnosticsCard() }
            item { AppVersionCard() }
        }
    }
}
