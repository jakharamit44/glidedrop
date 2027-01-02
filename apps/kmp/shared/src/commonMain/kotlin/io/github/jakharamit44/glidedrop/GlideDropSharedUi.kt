package io.github.jakharamit44.glidedrop

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.statusBars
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
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layoutId
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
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
import androidx.compose.ui.util.lerp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberCombinedBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import ds.tokens.DsMotion
import ds.tokens.DsShapes
import ds.tokens.DsSpacing
import ds.tokens.DsType
import ds.tokens.tnum
import ds.tokens.LiquidGlassAmbientBackdrop
import ds.tokens.LiquidGlassStyle
import ds.tokens.LocalScrollTopInset
import ds.tokens.LocalAnimatorsEnabled
import ds.tokens.LocalCardBackdrop
import ds.tokens.LocalChromeBackdrop
import ds.tokens.LocalDsColors
import ds.tokens.LocalLiquidGlassIntensity
import ds.tokens.LocalLiquidGlassStyle
import ds.tokens.LocalScrollBottomInset
import ds.tokens.liquidGlassCard
import ds.tokens.normalizeLiquidGlassStyle
import kotlinx.coroutines.flow.collectLatest

@Composable
fun GlideDropSharedScreen(
    running: Boolean,
    isDark: Boolean,
    themeMode: String,
    glassIntensity: Float = 0.75f,
    onGlassIntensityChange: (Float) -> Unit = {},
    glassStyle: String = "frosted",
    onSelectGlassStyle: (String) -> Unit = {},
    backgroundStyle: String = "minimal",
    onSelectBackgroundStyle: (String) -> Unit = {},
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
    onPickFolder: () -> Unit = {},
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
    onRefreshStorage: () -> Unit,
    probeProtocolsForPeer: suspend (peerId: String, payloadBytes: Long) -> List<ProtocolAvailability> = { _, _ -> emptyList() },
    onSendToPeerWithProtocol: ((peerId: String, protocol: TransferProtocol) -> Unit)? = null,
    browserShareState: SharedBrowserShareState? = null,
    relayWorkerUrl: String = "",
    onStartBrowserShare: (String?) -> Unit = {},
    onStopBrowserShare: () -> Unit = {},
    onSaveRelayWorkerUrl: (String) -> Unit = {},
    onShareText: ((String) -> Unit)? = null,
    onShareQr: ((String) -> Unit)? = null,
    onSaveQr: ((String) -> Unit)? = null,
    onScanQr: (() -> Unit)? = null,
    qrReceiveState: SharedQrReceiveState? = null,
    onConfirmQrCustomRelay: () -> Unit = {},
    onSubmitQrReceivePin: (String) -> Unit = {},
    onDownloadQrFile: (Int) -> Unit = {},
    onDownloadAllQrFiles: () -> Unit = {},
    onCancelQrDownload: () -> Unit = {},
    onCloseQrReceive: () -> Unit = {},
    cacheSizeBytes: Long = 0L,
    onClearCache: () -> Unit = {},
    updateState: SharedAppUpdateUiState = SharedAppUpdateUiState(),
    onToggleAutoCheckUpdates: (Boolean) -> Unit = {},
    onCheckForUpdates: () -> Unit = {},
    onDownloadAndInstallUpdate: () -> Unit = {},
    localSendInteropEnabled: Boolean = true,
    onToggleLocalSendInterop: ((Boolean) -> Unit)? = null,
    quickShareInteropEnabled: Boolean = true,
    onToggleQuickShareInterop: ((Boolean) -> Unit)? = null,
    pinnedPeerId: String? = null,
    onTogglePinPeer: ((String) -> Unit)? = null,
    onStageClipboard: (() -> Unit)? = null,
    onOverlayBlockingShortcutChanged: ((Boolean) -> Unit)? = null,
    localSendPinRequiredHost: String? = null,
    onSubmitLocalSendPin: ((String) -> Unit)? = null,
    onDismissLocalSendPin: (() -> Unit)? = null,
    incomingLocalSendPin: String = "",
    onUpdateIncomingLocalSendPin: ((String) -> Unit)? = null,
    autoRelayToPinnedEnabled: Boolean = false,
    onToggleAutoRelayToPinned: ((Boolean) -> Unit)? = null,
    onCopyReceivedItem: ((ReceivedItem) -> Unit)? = null,
    explorerState: ExplorerUiState? = null,
    explorerActions: ExplorerActions? = null,
    onActiveTabChanged: ((Int) -> Unit)? = null,
    openBrowserShareDialogNonce: Int = 0
) {
    val c = LocalDsColors.current
    val animatorsEnabled = rememberPlatformAnimatorsEnabled()

    // 5 Primary Destinations: 0 = Send, 1 = Files, 2 = Receive, 3 = History, 4 = Settings
    // Stored as MutableIntState without reading .intValue in the root scope so switching tabs
    // never recomposes the screen root or inactive keep-alive tabs.
    val activeTabState = rememberSaveable { mutableIntStateOf(GlideTab.SEND) }
    var historyFilter by rememberSaveable { mutableIntStateOf(0) }
    var historyQuery by rememberSaveable { mutableStateOf("") }
    var selectedPeerId by rememberSaveable { mutableStateOf<String?>(null) }
    var showDestinationPickerDialog by rememberSaveable { mutableStateOf(false) }
    var hadStagedItems by rememberSaveable { mutableStateOf(false) }

    var showLogsDialog by rememberSaveable { mutableStateOf(false) }
    var showAutoAcceptConfirm by rememberSaveable { mutableStateOf(false) }
    var showRelayConfigDialog by rememberSaveable { mutableStateOf(false) }
    var pendingClearHistoryFilter by rememberSaveable { mutableStateOf<Int?>(null) }
    var showResetTrustedConfirm by rememberSaveable { mutableStateOf(false) }
    var showCancelTransferConfirm by rememberSaveable { mutableStateOf(false) }
    var transferCardExpanded by rememberSaveable { mutableStateOf(true) }
    var browserShareSheetVisible by rememberSaveable { mutableStateOf(false) }
    var showBrowserShareCreateDialog by rememberSaveable { mutableStateOf(false) }
    var activeBrowserSharePin by remember { mutableStateOf<String?>(null) }
    var lastBrowserShareRoomId by rememberSaveable { mutableStateOf<String?>(null) }
    var dismissedUpdateVersion by rememberSaveable { mutableStateOf<String?>(null) }
    var forceShowUpdateDialog by rememberSaveable { mutableStateOf(false) }
    var wasCheckingUpdate by remember { mutableStateOf(false) }
    LaunchedEffect(updateState.checking, updateState.availableUpdate?.latestVersion) {
        if (wasCheckingUpdate && !updateState.checking && updateState.availableUpdate != null) {
            dismissedUpdateVersion = null
            forceShowUpdateDialog = true
        }
        wasCheckingUpdate = updateState.checking
    }
    val activeBrowserShare = browserShareState?.takeIf { it.active }
    LaunchedEffect(activeBrowserShare?.roomId) {
        val rid = activeBrowserShare?.roomId
        if (rid != null) {
            if (rid != lastBrowserShareRoomId) {
                lastBrowserShareRoomId = rid
                browserShareSheetVisible = true
            }
        } else {
            lastBrowserShareRoomId = null
            browserShareSheetVisible = false
        }
    }
    var protocolPickerPeerId by rememberSaveable { mutableStateOf<String?>(null) }
    var protocolAvailabilities by remember { mutableStateOf<List<ProtocolAvailability>>(emptyList()) }
    var selectedProtocol by remember { mutableStateOf<TransferProtocol?>(null) }
    var isProbingProtocols by remember { mutableStateOf(false) }
    var protocolProbeNonce by remember { mutableIntStateOf(0) }

    val totalStagedBytes = remember(stagedItems) {
        stagedItems.sumOf { it.sizeBytes.coerceAtLeast(0L) }
    }
    val totalStagedFiles = remember(stagedItems) {
        stagedItems.sumOf { if (it.isFolder) it.fileCount.coerceAtLeast(1) else 1 }
    }
    val pickerPayloadSummary = remember(totalStagedFiles, totalStagedBytes) {
        val noun = if (totalStagedFiles == 1) "file" else "files"
        "$totalStagedFiles $noun · ${formatBytesShared(totalStagedBytes)}"
    }

    LaunchedEffect(stagedItems.isEmpty()) {
        val isEmpty = stagedItems.isEmpty()
        if (isEmpty && hadStagedItems) {
            selectedPeerId = null
            showDestinationPickerDialog = false
            protocolPickerPeerId = null
        }
        hadStagedItems = !isEmpty
    }

    LaunchedEffect(transferProgress == null) {
        if (transferProgress == null) {
            transferCardExpanded = true
            showCancelTransferConfirm = false
        }
    }

    LaunchedEffect(protocolPickerPeerId, totalStagedBytes, protocolProbeNonce) {
        val targetId = protocolPickerPeerId ?: return@LaunchedEffect
        val targetFamily = peers.firstOrNull { it.id == targetId }?.protocolFamily ?: PeerProtocolFamily.GLIDEDROP
        isProbingProtocols = true
        protocolAvailabilities = defaultProbingAvailability(targetFamily)
        val probed = runCatching {
            probeProtocolsForPeer(targetId, totalStagedBytes)
        }.getOrElse { emptyList() }
        if (protocolPickerPeerId == targetId) {
            protocolAvailabilities = probed
            isProbingProtocols = false
            val currentStillValid = selectedProtocol != null && probed.any {
                it.protocol == selectedProtocol && it.status == ProtocolStatus.AVAILABLE
            }
            if (!currentStillValid) {
                selectedProtocol = probed.firstOrNull { it.status == ProtocolStatus.AVAILABLE && it.recommended }?.protocol
                    ?: probed.firstOrNull { it.status == ProtocolStatus.AVAILABLE }?.protocol
            }
        }
    }

    val dispatchSendToPeer: (String) -> Unit = { peerId ->
        selectedPeerId = peerId
        if (onSendToPeerWithProtocol != null && peers.any { it.id == peerId } && stagedItems.isNotEmpty()) {
            selectedProtocol = null
            protocolPickerPeerId = peerId
        } else {
            onSendStaged(peerId)
        }
    }

    val triggerSendWithTargetCheck: () -> Unit = {
        val validSelection = selectedPeerId != null && peers.any { it.id == selectedPeerId }
        if (peers.size > 1 && !validSelection) {
            showDestinationPickerDialog = true
        } else {
            val resolvedId = if (validSelection) selectedPeerId else peers.firstOrNull()?.id
            if (resolvedId != null) {
                dispatchSendToPeer(resolvedId)
            } else {
                selectedPeerId = null
                onSendStaged(null)
            }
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
            activeTabState.intValue = externalTabRequest.coerceIn(0, GlideTab.COUNT - 1)
            onConsumeExternalTabRequest()
        }
    }

    LaunchedEffect(onActiveTabChanged) {
        snapshotFlow { activeTabState.intValue }
            .collectLatest { tab -> onActiveTabChanged?.invoke(tab) }
    }

    LaunchedEffect(openBrowserShareDialogNonce) {
        if (openBrowserShareDialogNonce > 0) {
            if (activeBrowserShare != null) {
                browserShareSheetVisible = true
            } else {
                showBrowserShareCreateDialog = true
            }
        }
    }

    LaunchedEffect(peers.isEmpty()) {
        if (peers.isEmpty()) {
            showDestinationPickerDialog = false
            protocolPickerPeerId = null
        }
    }

    LaunchedEffect(peers, pinnedPeerId, selectedPeerId) {
        val pin = pinnedPeerId
        if (selectedPeerId == null && pin != null && peers.any { it.id == pin }) {
            selectedPeerId = pin
        }
    }

    LaunchedEffect(
        showTextModal,
        showRenameDialog,
        showRelayConfigDialog,
        showBrowserShareCreateDialog,
        browserShareSheetVisible,
        showLogsDialog,
        showAutoAcceptConfirm,
        pendingClearHistoryFilter,
        showResetTrustedConfirm,
        showCancelTransferConfirm,
        showDestinationPickerDialog,
        protocolPickerPeerId,
        incomingAsk,
        localSendPinRequiredHost,
        qrReceiveState?.active,
        explorerState?.details,
        explorerState?.detailsLoading,
        explorerState?.showNewFolderDialog,
        explorerState?.renameTarget,
        explorerState?.deleteTargets
    ) {
        val blocking = showTextModal ||
            showRenameDialog ||
            showRelayConfigDialog ||
            showBrowserShareCreateDialog ||
            browserShareSheetVisible ||
            showLogsDialog ||
            showAutoAcceptConfirm ||
            pendingClearHistoryFilter != null ||
            showResetTrustedConfirm ||
            showCancelTransferConfirm ||
            showDestinationPickerDialog ||
            protocolPickerPeerId != null ||
            incomingAsk != null ||
            !localSendPinRequiredHost.isNullOrBlank() ||
            (qrReceiveState?.active == true) ||
            isExplorerOverlayOpen(explorerState)
        onOverlayBlockingShortcutChanged?.invoke(blocking)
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
                        val cleanName = formatPeerDisplayName(peer.name)
                        val isSelected = peer.id == selectedPeerId
                        val isPinned = peer.id == pinnedPeerId
                        Surface(
                            color = when {
                                isSelected -> c.bgAccentSubtle
                                isPinned -> c.bgAccentSubtle.copy(alpha = 0.45f)
                                else -> c.surfaceSunken
                            },
                            shape = DsShapes.control,
                            border = BorderStroke(
                                width = if (isSelected || isPinned) 1.5.dp else DsSpacing.borderHairline,
                                color = when {
                                    isSelected -> c.bgActionPrimary
                                    isPinned -> c.borderAccent.copy(alpha = 0.65f)
                                    else -> c.borderSubtle
                                }
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(DsShapes.control)
                                .semantics { selected = isSelected }
                                .clickable(role = Role.RadioButton) {
                                    showDestinationPickerDialog = false
                                    dispatchSendToPeer(peer.id)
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
                                PeerRowIdentityColumn(
                                    peer = peer,
                                    cleanName = cleanName,
                                    isPinned = isPinned,
                                    nameStyle = DsType.titleSm.copy(fontSize = 14.sp),
                                    subtitleStyle = DsType.bodySm.tnum(),
                                    modifier = Modifier.weight(1f)
                                )
                                if (onTogglePinPeer != null) {
                                    PinPeerButton(
                                        pinned = isPinned,
                                        peerName = cleanName,
                                        onClick = { onTogglePinPeer(peer.id) }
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
            val consentBody = incomingConsentBodyText(ask)
            AlertDialog(
                onDismissRequest = { ask.onRespond(false, false) },
                containerColor = c.surfaceOverlay,
                titleContentColor = c.textPrimary,
                textContentColor = c.textSecondary,
                shape = DsShapes.feature,
                title = {
                    Text(
                        text = if (ask.isQuickShare) {
                            "Quick Share from ${ask.senderName}"
                        } else {
                            "Allow connection from ${ask.senderName}?"
                        },
                        style = DsType.titleMd
                    )
                },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(
                            text = consentBody,
                            style = DsType.bodyMd,
                            color = c.textSecondary
                        )
                        if (ask.isQuickShare && !ask.detailHint.isNullOrBlank()) {
                            Text(
                                text = ask.detailHint,
                                style = DsType.bodySm,
                                color = c.textSecondary
                            )
                        }
                        if (ask.isQuickShare && (ask.summary.isNotBlank() || ask.totalBytes > 0L)) {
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
                                    if (ask.summary.isNotBlank()) {
                                        Text(
                                            text = ask.summary,
                                            color = c.textPrimary,
                                            style = DsType.bodyMd.copy(fontWeight = FontWeight.SemiBold),
                                            maxLines = 3,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    if (ask.totalBytes > 0L) {
                                        Text(
                                            text = "Total size: ${formatBytesShared(ask.totalBytes)}",
                                            color = c.textAccent,
                                            style = DsType.bodySm.tnum()
                                        )
                                    }
                                }
                            }
                        }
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
                                style = DsType.displayTitle.tnum(),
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
                        Text(if (ask.isQuickShare) "Accept" else "Allow", fontWeight = FontWeight.SemiBold)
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
                    Text(
                        text = if (ask.isQuickShare) "Incoming Quick Share" else "Incoming transfer",
                        style = DsType.titleMd
                    )
                },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = "${ask.senderName} wants to send:",
                            style = DsType.bodyMd,
                            color = c.textSecondary
                        )
                        if (!ask.detailHint.isNullOrBlank()) {
                            Text(
                                text = ask.detailHint,
                                style = DsType.bodySm,
                                color = c.textSecondary
                            )
                        }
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
                                        style = DsType.bodySm.tnum()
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

    localSendPinRequiredHost?.takeIf { it.isNotBlank() }?.let { pinHost ->
        var pinInput by rememberSaveable(pinHost) { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { onDismissLocalSendPin?.invoke() },
            containerColor = c.surfaceOverlay,
            titleContentColor = c.textPrimary,
            textContentColor = c.textSecondary,
            shape = DsShapes.feature,
            title = {
                Text("LocalSend PIN required", style = DsType.titleMd)
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = "$pinHost requires a PIN to accept files. Enter the PIN configured on that device.",
                        style = DsType.bodyMd,
                        color = c.textSecondary
                    )
                    OutlinedTextField(
                        value = pinInput,
                        onValueChange = { pinInput = it },
                        singleLine = true,
                        label = { Text("LocalSend PIN") },
                        placeholder = { Text("Enter LocalSend PIN", color = c.textTertiary) },
                        colors = glideTextFieldColors(),
                        shape = DsShapes.control,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = { onSubmitLocalSendPin?.invoke(pinInput.trim()) },
                    enabled = pinInput.isNotBlank() && onSubmitLocalSendPin != null,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = c.bgActionPrimary,
                        contentColor = c.textOnAction
                    ),
                    shape = CircleShape,
                    modifier = Modifier.defaultMinSize(minHeight = DsSpacing.touchTarget)
                ) {
                    Text("Continue", fontWeight = FontWeight.SemiBold)
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { onDismissLocalSendPin?.invoke() },
                    modifier = Modifier.defaultMinSize(minHeight = DsSpacing.touchTarget)
                ) {
                    Text("Cancel", color = c.textSecondary)
                }
            }
        )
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
                        label = { Text("URL or note") },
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
                        activeTabState.intValue = GlideTab.SEND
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
    val resolvedGlassStyle = if (normalizeLiquidGlassStyle(glassStyle) == "crystal") {
        LiquidGlassStyle.CRYSTAL
    } else {
        LiquidGlassStyle.FROSTED
    }
    CompositionLocalProvider(
        LocalCardBackdrop provides bgBackdrop,
        LocalChromeBackdrop provides bgBackdrop,
        LocalLiquidGlassIntensity provides glassIntensity.coerceIn(0f, 1f),
        LocalLiquidGlassStyle provides resolvedGlassStyle,
        LocalAnimatorsEnabled provides animatorsEnabled
    ) {
    BoxWithConstraints(
        modifier = Modifier.fillMaxSize()
    ) {
        LiquidGlassAmbientBackdrop(
            isDark = isDark,
            backgroundStyle = backgroundStyle,
            modifier = Modifier.layerBackdrop(bgBackdrop)
        )
        val windowClass = resolveWindowClass(maxWidth.value)
        val availWidthDp = maxWidth.value
        val recentSent = remember(receivedItems) { receivedItems.filter { it.isOutgoing }.take(3) }
        val recentReceived = remember(receivedItems) { receivedItems.filter { !it.isOutgoing }.take(4) }

        @Composable
        fun RenderActiveTabContent(contentWidthDp: Float) {
            KeepAliveTabHost(
                activeTabProvider = { activeTabState.intValue },
                animatorsEnabled = animatorsEnabled,
                tab0 = {
                    SendHomeTab(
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
                            dispatchSendToPeer(peerId)
                        },
                        onOpenDestinationPicker = { showDestinationPickerDialog = true },
                        onPickImages = onPickImages,
                        onPickVideos = onPickVideos,
                        onPickDocs = onPickDocs,
                        onPickAudio = onPickAudio,
                        onStageLinkOrText = onOpenTextModal,
                        onPickAnyFiles = onPickAnyFiles,
                        onPickFolder = onPickFolder,
                        onShareViaBrowser = {
                            if (activeBrowserShare != null) {
                                browserShareSheetVisible = true
                            } else {
                                showBrowserShareCreateDialog = true
                            }
                        },
                        onSwitchToHistory = {
                            historyFilter = 2
                            activeTabState.intValue = GlideTab.HISTORY
                        },
                        onCanOpenOrShareHistoryItem = onCanOpenOrShareHistoryItem,
                        onOpenRecentSent = onOpenRecentSent,
                        onRescan = onRescan,
                        pinnedPeerId = pinnedPeerId,
                        onTogglePinPeer = onTogglePinPeer,
                        onStageClipboard = onStageClipboard,
                        onOpenFilesExplorer = if (explorerState != null) {
                            { activeTabState.intValue = GlideTab.FILES }
                        } else {
                            null
                        }
                    )
                },
                tab1 = {
                    if (explorerState != null && explorerActions != null) {
                        FilesExplorerTab(
                            state = explorerState,
                            actions = explorerActions,
                            windowClass = windowClass
                        )
                    } else {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(DsSpacing.screenHorizontalCompact),
                            contentAlignment = Alignment.Center
                        ) {
                            EmptyState(
                                icon = QuickIconKind.FOLDER,
                                title = "File Explorer",
                                message = "Browse and send files directly from your device storage.",
                                actionLabel = "Pick Files",
                                onActionClick = onPickAnyFiles
                            )
                        }
                    }
                },
                tab2 = {
                    ReceiveRadarTab(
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
                            activeTabState.intValue = GlideTab.SEND
                            if (stagedItems.isEmpty()) {
                                onPickAnyFiles()
                            }
                        },
                        onCanOpenOrShareHistoryItem = onCanOpenOrShareHistoryItem,
                        onOpenHistoryItem = onOpenRecentReceived,
                        onViewAllReceived = {
                            historyFilter = 1
                            activeTabState.intValue = GlideTab.HISTORY
                        },
                        onScanQr = onScanQr,
                        isActiveTabProvider = { activeTabState.intValue == GlideTab.RECEIVE }
                    )
                },
                tab3 = {
                    TransfersHistoryScreen(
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
                        onCopyReceivedItem = onCopyReceivedItem,
                        onRequestClearAll = { filterToClear -> pendingClearHistoryFilter = filterToClear }
                    )
                },
                tab4 = {
                    SettingsScreenTab(
                        running = running,
                        deviceName = deviceName,
                        platformSubtitle = platformSubtitle,
                        appVersion = appVersion,
                        saveLocationLabel = saveLocationLabel,
                        themeMode = themeMode,
                        glassIntensity = glassIntensity,
                        onGlassIntensityChange = onGlassIntensityChange,
                        glassStyle = glassStyle,
                        onSelectGlassStyle = onSelectGlassStyle,
                        backgroundStyle = backgroundStyle,
                        onSelectBackgroundStyle = onSelectBackgroundStyle,
                        autoAccept = autoAccept,
                        shareCellularInternet = shareCellularInternet,
                        proxyActualPort = proxyActualPort,
                        p2pStatus = p2pStatus,
                        endpoints = endpoints,
                        relayWorkerUrl = relayWorkerUrl,
                        windowClass = windowClass,
                        onSelectThemeMode = onSelectThemeMode,
                        onToggleRunning = onToggleRunning,
                        onRequestAutoAcceptChange = handleRequestAutoAccept,
                        onToggleShareCellularInternet = onToggleShareCellularInternet,
                        onRenameDevice = onOpenRenameDialog,
                        onOpenDownloads = onOpenDownloads,
                        onRequestResetTrustedDevices = { showResetTrustedConfirm = true },
                        onRescanP2p = onRescanFromSettings,
                        onOpenLogsDialog = { showLogsDialog = true },
                        onOpenRelayUrlDialog = { showRelayConfigDialog = true },
                        cacheSizeBytes = cacheSizeBytes,
                        onClearCache = onClearCache,
                        updateState = updateState,
                        onToggleAutoCheckUpdates = onToggleAutoCheckUpdates,
                        onCheckForUpdates = {
                            dismissedUpdateVersion = null
                            forceShowUpdateDialog = true
                            onCheckForUpdates()
                        },
                        onOpenUpdateDialog = {
                            dismissedUpdateVersion = null
                            forceShowUpdateDialog = true
                        },
                        localSendInteropEnabled = localSendInteropEnabled,
                        onToggleLocalSendInterop = onToggleLocalSendInterop,
                        quickShareInteropEnabled = quickShareInteropEnabled,
                        onToggleQuickShareInterop = onToggleQuickShareInterop,
                        incomingLocalSendPin = incomingLocalSendPin,
                        onUpdateIncomingLocalSendPin = onUpdateIncomingLocalSendPin,
                        autoRelayToPinnedEnabled = autoRelayToPinnedEnabled,
                        onToggleAutoRelayToPinned = onToggleAutoRelayToPinned
                    )
                }
            )
        }

        @Composable
        fun BannersAndProgressOverlay(horizontalPadding: Dp = DsSpacing.screenHorizontalCompact) {
            val showRadioBanner = (!btEnabled || !wifiEnabled || !permsGranted) &&
                (!permsGranted || !wifiEnabled || activeTabState.intValue == GlideTab.SEND || activeTabState.intValue == GlideTab.RECEIVE)
            AnimatedVisibility(
                visible = showRadioBanner,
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
            AnimatedVisibility(
                visible = activeBrowserShare != null && !browserShareSheetVisible,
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
                activeBrowserShare?.let { bShare ->
                    ActiveBrowserShareBanner(
                        state = bShare,
                        horizontalPadding = horizontalPadding,
                        onOpenSheet = { browserShareSheetVisible = true },
                        onCopyLink = onCopyText,
                        onStopSharing = {
                            browserShareSheetVisible = false
                            activeBrowserSharePin = null
                            onStopBrowserShare()
                        }
                    )
                }
            }
        }

        when (windowClass) {
            GlideWindowClass.EXPANDED -> {
                Row(modifier = Modifier.fillMaxSize()) {
                    DesktopSidebarSlot(
                        deviceName = deviceName,
                        platformSubtitle = platformSubtitle,
                        running = running,
                        isDark = isDark,
                        activeTabProvider = { activeTabState.intValue },
                        stagedCount = stagedItems.size,
                        peerCount = peers.size,
                        historyCount = receivedItems.size,
                        onSelectTab = { activeTabState.intValue = it },
                        onToggleTheme = onToggleTheme,
                        onRenameClick = onOpenRenameDialog,
                        onRescanClick = onRescanFromTopBar,
                        onScanQrClick = onScanQr
                    )
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight(),
                        contentAlignment = Alignment.TopCenter
                    ) {
                        CompositionLocalProvider(
                            LocalScrollBottomInset provides DsSpacing.space4
                        ) {
                            Column(
                                modifier = Modifier
                                    .widthIn(max = 1280.dp)
                                    .fillMaxSize()
                                    .statusBarsPadding()
                                    .navigationBarsPadding()
                                    .padding(top = 16.dp)
                            ) {
                                WideTitleSlot(
                                    activeTabProvider = { activeTabState.intValue },
                                    color = c.textPrimary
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
                    MediumRailSlot(
                        activeTabProvider = { activeTabState.intValue },
                        isDark = isDark,
                        stagedCount = stagedItems.size,
                        peerCount = peers.size,
                        historyCount = receivedItems.size,
                        onSelectTab = { activeTabState.intValue = it },
                        onToggleTheme = onToggleTheme,
                        onRescanClick = onRescanFromTopBar,
                        onScanQrClick = onScanQr
                    )
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight(),
                        contentAlignment = Alignment.TopCenter
                    ) {
                        CompositionLocalProvider(
                            LocalScrollBottomInset provides DsSpacing.space4
                        ) {
                            Column(
                                modifier = Modifier
                                    .widthIn(max = 760.dp)
                                    .fillMaxSize()
                                    .navigationBarsPadding()
                            ) {
                                TopBarSlot(
                                    activeTabProvider = { activeTabState.intValue },
                                    isDark = isDark,
                                    stagedCount = stagedItems.size,
                                    onToggleTheme = onToggleTheme,
                                    onRescanClick = onRescanFromTopBar,
                                    onScanQrClick = onScanQr,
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
                val useCrystalContentRefraction =
                    resolvedGlassStyle == LiquidGlassStyle.CRYSTAL && glassIntensity.coerceIn(0f, 1f) > 0.02f
                val contentBackdrop = rememberLayerBackdrop()
                val compactChromeBackdrop = rememberCombinedBackdrop(bgBackdrop, contentBackdrop)
                val statusBarTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
                val navBottomPad = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
                val compactTopInset = statusBarTop + 56.dp
                val compactBottomInset = 116.dp + navBottomPad
                val hasCompactBanner = (
                    (!btEnabled || !wifiEnabled || !permsGranted) &&
                        (!permsGranted || !wifiEnabled || activeTabState.intValue == GlideTab.SEND || activeTabState.intValue == GlideTab.RECEIVE)
                    ) ||
                    transferProgress != null ||
                    (activeBrowserShare != null && !browserShareSheetVisible)

                Box(modifier = Modifier.fillMaxSize()) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .then(
                                if (useCrystalContentRefraction) {
                                    Modifier.layerBackdrop(contentBackdrop)
                                } else {
                                    Modifier
                                }
                            )
                    ) {
                        CompositionLocalProvider(
                            LocalScrollBottomInset provides compactBottomInset,
                            LocalScrollTopInset provides if (hasCompactBanner) 0.dp else compactTopInset
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .then(if (hasCompactBanner) Modifier.padding(top = compactTopInset) else Modifier)
                            ) {
                                BannersAndProgressOverlay(horizontalPadding = DsSpacing.screenHorizontalCompact)
                                RenderActiveTabContent(contentWidthDp = availWidthDp)
                            }
                        }
                    }

                    CompositionLocalProvider(
                        LocalChromeBackdrop provides if (useCrystalContentRefraction) compactChromeBackdrop else bgBackdrop
                    ) {
                        Box(
                            modifier = Modifier
                                .align(Alignment.TopCenter)
                                .fillMaxWidth()
                        ) {
                            TopBarSlot(
                                activeTabProvider = { activeTabState.intValue },
                                isDark = isDark,
                                stagedCount = stagedItems.size,
                                onToggleTheme = onToggleTheme,
                                onRescanClick = onRescanFromTopBar,
                                onScanQrClick = onScanQr
                            )
                        }

                        Box(
                            modifier = Modifier
                                .align(Alignment.BottomCenter)
                                .fillMaxWidth()
                                .background(
                                    if (useCrystalContentRefraction) {
                                        androidx.compose.ui.graphics.Brush.verticalGradient(
                                            0f to androidx.compose.ui.graphics.Color.Transparent,
                                            0.72f to c.surfaceBase.copy(alpha = 0.12f),
                                            1f to c.surfaceBase.copy(alpha = 0.24f)
                                        )
                                    } else {
                                        androidx.compose.ui.graphics.Brush.verticalGradient(
                                            0f to androidx.compose.ui.graphics.Color.Transparent,
                                            0.26f to c.surfaceBase.copy(alpha = 0.78f),
                                            0.48f to c.surfaceBase,
                                            1f to c.surfaceBase
                                        )
                                    }
                                )
                                .padding(top = 24.dp)
                                .navigationBarsPadding()
                                .padding(horizontal = 16.dp, vertical = 10.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            BottomBarSlot(
                                activeTabProvider = { activeTabState.intValue },
                                stagedCount = stagedItems.size,
                                peerCount = peers.size,
                                historyCount = receivedItems.size,
                                onSelectTab = { activeTabState.intValue = it }
                            )
                        }
                    }
                }
            }
        }
        if (onSendToPeerWithProtocol != null) {
            val pickerPeer = remember(protocolPickerPeerId, peers) {
                protocolPickerPeerId?.let { pid -> peers.firstOrNull { it.id == pid } }
            }
            ProtocolPickerSheet(
                visible = pickerPeer != null && stagedItems.isNotEmpty(),
                peerName = pickerPeer?.name?.substringBefore(" (PSM") ?: "",
                payloadSummary = pickerPayloadSummary,
                availabilities = protocolAvailabilities,
                selectedProtocol = selectedProtocol,
                isProbing = isProbingProtocols,
                useBottomSheetLayout = windowClass == GlideWindowClass.COMPACT,
                animatorsEnabled = animatorsEnabled,
                onSelectProtocol = { selectedProtocol = it },
                onRefreshProbe = { protocolProbeNonce++ },
                onConfirmSend = { protocol ->
                    val targetId = pickerPeer?.id
                    protocolPickerPeerId = null
                    if (targetId != null) {
                        onSendToPeerWithProtocol(targetId, protocol)
                    }
                },
                onDismiss = { protocolPickerPeerId = null },
                peerBadgeLabel = pickerPeer?.let(::peerProtocolBadgeLabel)
            )
        }
        if (showBrowserShareCreateDialog) {
            BrowserShareCreateDialog(
                fileCount = totalStagedFiles,
                totalBytes = totalStagedBytes,
                onDismiss = { showBrowserShareCreateDialog = false },
                onStartBrowserShare = { pin ->
                    showBrowserShareCreateDialog = false
                    val cleanPin = pin.trim().ifEmpty { null }
                    activeBrowserSharePin = cleanPin
                    onStartBrowserShare(cleanPin)
                }
            )
        }
        if (activeBrowserShare != null && browserShareSheetVisible) {
            BrowserShareSheetModal(
                state = activeBrowserShare,
                relayWorkerUrl = relayWorkerUrl,
                onCopyLink = onCopyText,
                onShareLink = onShareText,
                onShareQr = onShareQr,
                onSaveQr = onSaveQr,
                onSaveRelayUrl = { newUrl ->
                    onSaveRelayWorkerUrl(newUrl)
                    onStartBrowserShare(activeBrowserSharePin)
                },
                onStartBrowserShare = { newPin ->
                    val cleanPin = newPin.trim().ifEmpty { null }
                    activeBrowserSharePin = cleanPin
                    onStartBrowserShare(cleanPin)
                },
                onMinimize = { browserShareSheetVisible = false },
                onStopSharing = {
                    browserShareSheetVisible = false
                    activeBrowserSharePin = null
                    onStopBrowserShare()
                }
            )
        }
        if (qrReceiveState != null && qrReceiveState.active) {
            InAppQrReceiveSheetModal(
                state = qrReceiveState,
                saveLocationLabel = saveLocationLabel,
                onConfirmCustomRelay = onConfirmQrCustomRelay,
                onSubmitPin = onSubmitQrReceivePin,
                onDownloadFile = onDownloadQrFile,
                onDownloadAll = onDownloadAllQrFiles,
                onCancelDownload = onCancelQrDownload,
                onOpenDownloads = onOpenDownloads,
                onClose = onCloseQrReceive
            )
        }
        if (showRelayConfigDialog) {
            RelayWorkerConfigDialog(
                initialUrl = relayWorkerUrl,
                onDismiss = { showRelayConfigDialog = false },
                onSave = { newUrl ->
                    showRelayConfigDialog = false
                    onSaveRelayWorkerUrl(newUrl)
                }
            )
        }
        val availableUpdate = updateState.availableUpdate
        val shouldShowUpdateDialog = availableUpdate != null && (
            forceShowUpdateDialog ||
                dismissedUpdateVersion != availableUpdate.latestVersion ||
                updateState.downloadPercent != null ||
                updateState.verifying ||
                updateState.readyToInstall
            )
        if (shouldShowUpdateDialog) {
            AppUpdatePopupDialog(
                update = availableUpdate,
                state = updateState,
                onDownloadAndInstall = onDownloadAndInstallUpdate,
                onLater = {
                    forceShowUpdateDialog = false
                    dismissedUpdateVersion = availableUpdate.latestVersion
                }
            )
        }
    }
    }
}

@Composable
fun AppUpdatePopupDialog(
    update: SharedAvailableUpdate,
    state: SharedAppUpdateUiState,
    onDownloadAndInstall: () -> Unit,
    onLater: () -> Unit
) {
    val c = LocalDsColors.current
    val isDark = ds.tokens.LocalIsDarkTheme.current
    val busy = state.verifying || (state.downloadPercent != null && !state.readyToInstall)
    Dialog(
        onDismissRequest = { if (!busy) onLater() },
        properties = DialogProperties(
            dismissOnBackPress = !busy,
            dismissOnClickOutside = !busy
        )
    ) {
        Box(
            modifier = Modifier
                .widthIn(max = 440.dp)
                .fillMaxWidth()
                .liquidGlassCard(
                    shape = DsShapes.feature,
                    tintColor = c.surfaceOverlay.copy(alpha = if (isDark) 0.92f else 0.95f),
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
                            text = "Update Available · v${update.latestVersion}",
                            style = DsType.titleMd,
                            color = c.textPrimary
                        )
                        val sizePart = if (update.assetSizeBytes > 0L) {
                            " · ${formatBytesShared(update.assetSizeBytes)}"
                        } else {
                            ""
                        }
                        Text(
                            text = "${update.assetName}$sizePart",
                            style = DsType.bodySm.tnum(),
                            color = c.textSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    StatusChip(
                        label = if (state.readyToInstall) "Verified" else "SHA-256",
                        tone = if (state.readyToInstall) StatusTone.SUCCESS else StatusTone.ACCENT,
                        showDot = false
                    )
                }

                Surface(
                    color = c.surfaceSunken,
                    shape = DsShapes.control,
                    border = BorderStroke(DsSpacing.borderHairline, c.borderSubtle),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 200.dp)
                            .verticalScroll(rememberScrollState())
                            .padding(12.dp)
                    ) {
                        Text(
                            text = update.releaseNotes.trim().ifEmpty {
                                "Includes the latest security hardening, performance improvements, and bug fixes."
                            },
                            style = DsType.bodySm,
                            color = c.textSecondary
                        )
                    }
                }

                if (state.verifying) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        LinearProgressIndicator(
                            color = c.bgActionPrimary,
                            trackColor = c.bgNeutralSubtle,
                            modifier = Modifier.fillMaxWidth().clip(androidx.compose.foundation.shape.CircleShape)
                        )
                        Text(
                            text = "Verifying SHA-256 checksum\u2026",
                            style = DsType.labelSm,
                            color = c.textSecondary
                        )
                    }
                } else if (state.downloadPercent != null) {
                    val pct = state.downloadPercent.coerceIn(0, 100)
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        LinearProgressIndicator(
                            progress = { pct / 100f },
                            color = c.bgActionPrimary,
                            trackColor = c.bgNeutralSubtle,
                            modifier = Modifier.fillMaxWidth().clip(androidx.compose.foundation.shape.CircleShape)
                        )
                        val progressText = if (state.totalBytes > 0L) {
                            "Downloading $pct% · ${formatBytesShared(state.downloadedBytes)} / ${formatBytesShared(state.totalBytes)}"
                        } else {
                            "Downloading $pct% · ${formatBytesShared(state.downloadedBytes)}"
                        }
                        Text(
                            text = progressText,
                            style = DsType.labelSm.tnum(),
                            color = c.textSecondary
                        )
                    }
                }

                if (!state.errorMessage.isNullOrBlank()) {
                    Text(
                        text = state.errorMessage,
                        style = DsType.bodySm,
                        color = c.textDanger,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    SecondaryButton(
                        text = "Later",
                        enabled = !busy,
                        onClick = onLater,
                        modifier = Modifier.weight(1f)
                    )
                    PrimaryButton(
                        text = if (state.readyToInstall) "Install Now" else "Update Now",
                        enabled = !busy,
                        onClick = onDownloadAndInstall,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }
    }
}

@Composable
private fun TopBarSlot(
    activeTabProvider: () -> Int,
    isDark: Boolean,
    stagedCount: Int,
    onToggleTheme: () -> Unit,
    onRescanClick: () -> Unit,
    onScanQrClick: (() -> Unit)? = null,
    showBrandMark: Boolean = true,
    showTrailingActions: Boolean = true
) {
    GlideTopBar(
        activeTab = activeTabProvider(),
        isDark = isDark,
        stagedCount = stagedCount,
        onToggleTheme = onToggleTheme,
        onRescanClick = onRescanClick,
        onScanQrClick = onScanQrClick,
        showBrandMark = showBrandMark,
        showTrailingActions = showTrailingActions
    )
}

@Composable
private fun BottomBarSlot(
    activeTabProvider: () -> Int,
    stagedCount: Int,
    peerCount: Int,
    historyCount: Int,
    onSelectTab: (Int) -> Unit
) {
    QuickShareBottomBar(
        activeTab = activeTabProvider(),
        stagedCount = stagedCount,
        peerCount = peerCount,
        historyCount = historyCount,
        onSelectTab = onSelectTab
    )
}

@Composable
private fun WideTitleSlot(
    activeTabProvider: () -> Int,
    color: androidx.compose.ui.graphics.Color
) {
    val wideTitle = when (activeTabProvider()) {
        GlideTab.FILES -> "Files"
        GlideTab.RECEIVE -> "Receive"
        GlideTab.HISTORY -> "History"
        GlideTab.SETTINGS -> "Settings"
        else -> "Send"
    }
    Text(
        text = wideTitle,
        style = DsType.headline,
        color = color,
        modifier = Modifier
            .padding(horizontal = DsSpacing.screenHorizontalWide, vertical = DsSpacing.space1)
            .semantics { heading() }
    )
}

@Composable
private fun DesktopSidebarSlot(
    deviceName: String,
    platformSubtitle: String,
    running: Boolean,
    isDark: Boolean,
    activeTabProvider: () -> Int,
    stagedCount: Int,
    peerCount: Int,
    historyCount: Int,
    onSelectTab: (Int) -> Unit,
    onToggleTheme: () -> Unit,
    onRenameClick: () -> Unit,
    onRescanClick: () -> Unit,
    onScanQrClick: (() -> Unit)? = null
) {
    DesktopNavigationSidebar(
        deviceName = deviceName,
        platformSubtitle = platformSubtitle,
        running = running,
        isDark = isDark,
        activeTab = activeTabProvider(),
        stagedCount = stagedCount,
        peerCount = peerCount,
        historyCount = historyCount,
        onSelectTab = onSelectTab,
        onToggleTheme = onToggleTheme,
        onRenameClick = onRenameClick,
        onRescanClick = onRescanClick,
        onScanQrClick = onScanQrClick
    )
}

@Composable
private fun MediumRailSlot(
    activeTabProvider: () -> Int,
    isDark: Boolean,
    stagedCount: Int,
    peerCount: Int,
    historyCount: Int,
    onSelectTab: (Int) -> Unit,
    onToggleTheme: () -> Unit,
    onRescanClick: () -> Unit,
    onScanQrClick: (() -> Unit)? = null
) {
    MediumNavigationRail(
        activeTab = activeTabProvider(),
        isDark = isDark,
        stagedCount = stagedCount,
        peerCount = peerCount,
        historyCount = historyCount,
        onSelectTab = onSelectTab,
        onToggleTheme = onToggleTheme,
        onRescanClick = onRescanClick,
        onScanQrClick = onScanQrClick
    )
}

@Composable
private fun KeepAliveTabHost(
    activeTabProvider: () -> Int,
    animatorsEnabled: Boolean,
    tab0: @Composable () -> Unit,
    tab1: @Composable () -> Unit,
    tab2: @Composable () -> Unit,
    tab3: @Composable () -> Unit,
    tab4: @Composable () -> Unit
) {
    val mountedTabs = remember {
        val start = activeTabProvider().coerceIn(0, GlideTab.COUNT - 1)
        mutableStateListOf(start == 0, start == 1, start == 2, start == 3, start == 4)
    }
    val lastTabIndexState = remember { mutableIntStateOf(activeTabProvider().coerceIn(0, GlideTab.COUNT - 1)) }
    val transitionAnim = remember { Animatable(1f) }
    val transitionSlidePx = with(LocalDensity.current) { 10.dp.toPx() }

    LaunchedEffect(animatorsEnabled) {
        var settled = activeTabProvider().coerceIn(0, GlideTab.COUNT - 1)
        if (!mountedTabs[settled]) {
            mountedTabs[settled] = true
        }
        snapshotFlow { activeTabProvider().coerceIn(0, GlideTab.COUNT - 1) }
            .collectLatest { target ->
                if (!mountedTabs[target]) {
                    mountedTabs[target] = true
                }
                if (target != settled) {
                    lastTabIndexState.intValue = settled
                    settled = target
                    if (animatorsEnabled) {
                        transitionAnim.snapTo(0f)
                        transitionAnim.animateTo(
                            targetValue = 1f,
                            animationSpec = tween(durationMillis = 130, easing = DsMotion.EaseOut)
                        )
                    } else {
                        transitionAnim.snapTo(1f)
                    }
                }
            }
    }

    val tabsContent: @Composable () -> Unit = {
        for (tabIndex in 0 until GlideTab.COUNT) {
            if (mountedTabs[tabIndex]) {
                key(tabIndex) {
                    Box(
                        modifier = Modifier
                            .layoutId(tabIndex)
                            .fillMaxSize()
                            .graphicsLayer {
                                val current = activeTabProvider().coerceIn(0, GlideTab.COUNT - 1)
                                if (tabIndex == current && animatorsEnabled) {
                                    val p = transitionAnim.value
                                    val dir = if (current >= lastTabIndexState.intValue) 1f else -1f
                                    alpha = lerp(0.35f, 1f, p)
                                    translationX = (1f - p) * transitionSlidePx * dir
                                } else {
                                    alpha = 1f
                                    translationX = 0f
                                }
                            }
                    ) {
                        when (tabIndex) {
                            GlideTab.SEND -> tab0()
                            GlideTab.FILES -> tab1()
                            GlideTab.RECEIVE -> tab2()
                            GlideTab.HISTORY -> tab3()
                            else -> tab4()
                        }
                    }
                }
            }
        }
    }

    Layout(
        content = tabsContent,
        modifier = Modifier.fillMaxSize()
    ) { measurables, constraints ->
        val childConstraints = constraints.copy(minWidth = 0, minHeight = 0)
        val placeablesByTab = measurables.map { it.layoutId to it.measure(childConstraints) }
        layout(constraints.maxWidth, constraints.maxHeight) {
            val active = activeTabProvider().coerceIn(0, GlideTab.COUNT - 1)
            val activePlaceable = placeablesByTab.firstOrNull { it.first == active }?.second
                ?: placeablesByTab.firstOrNull()?.second
            activePlaceable?.placeRelative(0, 0)
        }
    }
}
