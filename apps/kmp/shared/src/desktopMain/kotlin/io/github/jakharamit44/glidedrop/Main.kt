package io.github.jakharamit44.glidedrop

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Notification
import androidx.compose.ui.window.Tray
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberTrayState
import androidx.compose.ui.window.rememberWindowState
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import com.kyant.shapes.Capsule
import ds.tokens.LocalChromeBackdrop
import ds.tokens.LocalDsColors
import ds.tokens.LocalLiquidGlassIntensity
import ds.tokens.liquidGlassChrome
import io.github.jakharamit44.glidedrop.theme.GlideDropTheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.awt.Desktop
import java.awt.Dimension
import java.awt.FileDialog
import java.awt.Frame
import java.awt.Toolkit
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.StringSelection
import java.awt.dnd.DnDConstants
import java.awt.dnd.DropTarget
import java.awt.dnd.DropTargetAdapter
import java.awt.dnd.DropTargetDropEvent
import java.io.File
import java.io.FilenameFilter
import java.net.URI
import java.util.Locale
import javax.swing.JFileChooser
import javax.swing.SwingUtilities
import javax.swing.UIManager

private class GlideDropLogoPainter : Painter() {
    override val intrinsicSize: Size = Size(128f, 128f)

    override fun DrawScope.onDraw() {
        val w = size.width
        val h = size.height
        drawRoundRect(
            brush = Brush.linearGradient(
                colors = listOf(Color(0xFF0A84FF), Color(0xFF007AFF)),
                start = Offset.Zero,
                end = Offset(w, h)
            ),
            size = size,
            cornerRadius = CornerRadius(w * 0.24f, h * 0.24f)
        )
        val stroke = Stroke(width = w * 0.085f, cap = StrokeCap.Round, join = StrokeJoin.Round)
        val plane = Path().apply {
            moveTo(w * 0.22f, h * 0.50f)
            lineTo(w * 0.78f, h * 0.24f)
            lineTo(w * 0.56f, h * 0.78f)
            lineTo(w * 0.45f, h * 0.56f)
            close()
        }
        drawPath(plane, color = Color.White, style = stroke)
    }
}

private fun pickDesktopFiles(
    parentFrame: Frame?,
    title: String,
    allowedExtensions: Set<String> = emptySet()
): List<File> {
    val dialog = FileDialog(parentFrame, title, FileDialog.LOAD).apply {
        isMultipleMode = true
        if (allowedExtensions.isNotEmpty()) {
            filenameFilter = FilenameFilter { _, name ->
                val ext = name.substringAfterLast('.', "").lowercase(Locale.US)
                ext in allowedExtensions
            }
        }
    }
    dialog.isVisible = true
    return dialog.files?.toList().orEmpty()
}

private var desktopLafInitialized = false

private fun pickDesktopFolders(
    parentFrame: Frame?,
    title: String
): List<File> {
    var result: List<File> = emptyList()
    val pickBlock = {
        runCatching {
            if (!desktopLafInitialized) {
                desktopLafInitialized = true
                runCatching { UIManager.setLookAndFeel(UIManager.getSystemLookAndFeelClassName()) }
            }
            val chooser = JFileChooser().apply {
                dialogTitle = title
                fileSelectionMode = JFileChooser.DIRECTORIES_ONLY
                isMultiSelectionEnabled = true
                isAcceptAllFileFilterUsed = false
            }
            if (chooser.showOpenDialog(parentFrame) == JFileChooser.APPROVE_OPTION) {
                result = chooser.selectedFiles?.filter { it.isDirectory }.orEmpty()
                    .ifEmpty { chooser.selectedFile?.takeIf { it.isDirectory }?.let { listOf(it) }.orEmpty() }
            }
        }
    }
    if (SwingUtilities.isEventDispatchThread()) {
        pickBlock()
    } else {
        runCatching { SwingUtilities.invokeAndWait { pickBlock() } }
    }
    return result
}

private fun readSystemClipboardText(): String {
    return runCatching {
        val cb = Toolkit.getDefaultToolkit().systemClipboard
        if (cb.isDataFlavorAvailable(DataFlavor.stringFlavor)) {
            (cb.getData(DataFlavor.stringFlavor) as? String).orEmpty()
        } else {
            ""
        }
    }.getOrDefault("")
}

private fun writeSystemClipboardText(text: String) {
    runCatching {
        val cb = Toolkit.getDefaultToolkit().systemClipboard
        cb.setContents(StringSelection(text), null)
    }
}

private fun openDesktopFileOrFolder(file: File): Boolean {
    return runCatching {
        if (!file.exists()) return false
        val target = file.canonicalFile
        if (target.isDirectory) {
            if (Desktop.isDesktopSupported()) {
                Desktop.getDesktop().open(target)
                return true
            }
            return false
        }
        // Reveal received/regular files in the OS file manager instead of executing untrusted binaries.
        val os = System.getProperty("os.name").orEmpty().lowercase(Locale.US)
        when {
            os.contains("mac") || os.contains("darwin") -> {
                ProcessBuilder("open", "-R", target.absolutePath).start()
                true
            }
            os.contains("win") -> {
                ProcessBuilder("explorer.exe", "/select,${target.absolutePath}").start()
                true
            }
            Desktop.isDesktopSupported() -> {
                Desktop.getDesktop().open(target.parentFile ?: target)
                true
            }
            else -> false
        }
    }.getOrDefault(false)
}

private fun openDesktopWebUrl(rawUrl: String): Boolean {
    if (!GlideDropProtocolCore.isSafeWebUrl(rawUrl)) return false
    return runCatching {
        if (Desktop.isDesktopSupported()) {
            Desktop.getDesktop().browse(URI(rawUrl.trim()))
            true
        } else {
            false
        }
    }.getOrDefault(false)
}

fun main(args: Array<String>) {
    val launchFiles = DesktopLaunchHandoff.resolveLaunchStageFiles(args)
    if (DesktopLaunchHandoff.tryForwardToRunningInstance(launchFiles)) {
        return
    }
    application {
        val node = remember { DesktopGlideDropNode().apply { start() } }
        val iconPainter = remember { GlideDropLogoPainter() }
        val windowState = rememberWindowState(size = DpSize(1020.dp, 720.dp))
        val trayState = rememberTrayState()
        var isWindowVisible by remember { mutableStateOf(true) }
        var externalTabRequest by remember { mutableStateOf<Int?>(null) }
        var bringToFrontNonce by remember { mutableStateOf(0) }
        val activeIncomingAsk by node.incomingAsk.collectAsState()

        LaunchedEffect(Unit) {
            if (launchFiles.isNotEmpty()) {
                node.stageFiles(launchFiles)
                externalTabRequest = 0
            }
        }

        LaunchedEffect(activeIncomingAsk) {
            activeIncomingAsk?.let { ask ->
                isWindowVisible = true
                trayState.sendNotification(
                    Notification(
                        "Incoming GlideDrop from ${ask.senderName}",
                        ask.summary,
                        Notification.Type.Info
                    )
                )
            }
        }

        DisposableEffect(Unit) {
            val ipcServer = DesktopLaunchHandoff.startServer { incomingFiles ->
                if (incomingFiles.isNotEmpty()) {
                    node.stageFiles(incomingFiles)
                    externalTabRequest = 0
                }
                isWindowVisible = true
                bringToFrontNonce++
            }
            onDispose {
                runCatching { ipcServer?.close() }
                node.close()
            }
        }

    Tray(
        icon = iconPainter,
        state = trayState,
        tooltip = "GlideDrop (${DesktopGlideDropNode.detectPlatformName()})",
        onAction = { isWindowVisible = true },
        menu = {
            Item("Open GlideDrop") {
                isWindowVisible = true
            }
            Item("Send Files\u2026") {
                isWindowVisible = true
                externalTabRequest = 0
                val picked = pickDesktopFiles(null, "Select Files to Send")
                if (picked.isNotEmpty()) {
                    node.stageFiles(picked)
                }
            }
            Item("Send Folder\u2026") {
                isWindowVisible = true
                externalTabRequest = 0
                val picked = pickDesktopFolders(null, "Select Folders to Send")
                if (picked.isNotEmpty()) {
                    node.stageFiles(picked)
                }
            }
            Item("Rescan Nearby Devices") {
                node.refreshP2p()
            }
            Separator()
            Item("Quit GlideDrop") {
                node.close()
                exitApplication()
            }
        }
    )

    if (isWindowVisible) {
        Window(
            onCloseRequest = {
                node.close()
                exitApplication()
            },
            state = windowState,
            title = "GlideDrop",
            icon = iconPainter
        ) {
            LaunchedEffect(window) {
                window.minimumSize = Dimension(380, 660)
                window.dropTarget = object : DropTarget() {
                    init {
                        runCatching {
                            addDropTargetListener(object : DropTargetAdapter() {
                                override fun drop(dtde: DropTargetDropEvent) {
                                    runCatching {
                                        dtde.acceptDrop(DnDConstants.ACTION_COPY)
                                        val transferable = dtde.transferable
                                        if (transferable.isDataFlavorSupported(DataFlavor.javaFileListFlavor)) {
                                            @Suppress("UNCHECKED_CAST")
                                            val dropped = transferable.getTransferData(DataFlavor.javaFileListFlavor) as? List<File>
                                            if (!dropped.isNullOrEmpty()) {
                                                node.stageFiles(dropped)
                                                externalTabRequest = 0
                                            }
                                        }
                                        dtde.dropComplete(true)
                                    }.onFailure {
                                        runCatching { dtde.dropComplete(false) }
                                    }
                                }
                            })
                        }
                    }
                }
            }

            LaunchedEffect(window, activeIncomingAsk, bringToFrontNonce) {
                if (activeIncomingAsk != null || bringToFrontNonce > 0) {
                    runCatching {
                        window.isVisible = true
                        window.toFront()
                        window.requestFocus()
                    }
                }
            }

            GlideDropDesktopApp(
                node = node,
                hostFrame = window,
                externalTabRequest = externalTabRequest,
                onConsumeExternalTabRequest = { externalTabRequest = null },
                onRequestExit = {
                    node.close()
                    exitApplication()
                }
            )
        }
    }
    }
}

@Composable
fun GlideDropDesktopApp(
    node: DesktopGlideDropNode,
    hostFrame: Frame? = null,
    externalTabRequest: Int? = null,
    onConsumeExternalTabRequest: () -> Unit = {},
    onRequestExit: () -> Unit = {}
) {
    val rawThemeMode by node.themeModeFlow.collectAsState()
    val themeMode = when (rawThemeMode.lowercase(Locale.US)) {
        "light", "day" -> "light"
        "dark", "night" -> "dark"
        else -> "system"
    }
    val systemDark = isSystemInDarkTheme()
    val isDark = when (themeMode) {
        "light" -> false
        "dark" -> true
        else -> systemDark
    }

    val running by node.running.collectAsState()
    val endpoints by node.localEndpoints.collectAsState()
    val peers by node.peers.collectAsState()
    val incomingAsk by node.incomingAsk.collectAsState()
    val receivedItems by node.receivedItems.collectAsState()
    val transferProgress by node.transferProgress.collectAsState()
    val p2pStatus by node.p2pStatus.collectAsState()
    val deviceName by node.deviceNameFlow.collectAsState()
    val glassIntensity by node.glassIntensityFlow.collectAsState()
    val backgroundStyle by node.backgroundStyleFlow.collectAsState()
    val autoAccept by node.autoAcceptFlow.collectAsState()
    val shareCellularInternet by node.shareCellularInternetFlow.collectAsState()
    val proxyActualPort by node.proxyActualPortFlow.collectAsState()
    val logs by node.logs.collectAsState()
    val stagedItems by node.stagedItems.collectAsState()
    val showTextModal by node.showTextModal.collectAsState()
    val textSnippetDraft by node.textSnippetDraft.collectAsState()
    val showRenameDialog by node.showRenameDialog.collectAsState()
    val renameText by node.renameText.collectAsState()
    val storageState by node.storageState.collectAsState()
    val browserShareState by node.browserShareStateFlow.collectAsState()
    val relayWorkerUrl by node.relayWorkerUrlFlow.collectAsState()
    val cacheSizeBytes by node.cacheSizeBytesFlow.collectAsState()
    val updateState by node.appUpdateStateFlow.collectAsState()

    val appScope = rememberCoroutineScope()
    var toastMessage by remember { mutableStateOf<String?>(null) }
    var tabOverride by remember { mutableStateOf<Int?>(null) }

    LaunchedEffect(Unit) {
        node.refreshCacheSizeAsync()
    }

    LaunchedEffect(externalTabRequest) {
        if (externalTabRequest != null) {
            tabOverride = externalTabRequest
            onConsumeExternalTabRequest()
        }
    }

    LaunchedEffect(receivedItems) {
        node.warmHistoryOpenableCache(receivedItems)
    }

    LaunchedEffect(toastMessage) {
        if (toastMessage != null) {
            delay(2_800L)
            toastMessage = null
        }
    }

    fun showToast(msg: String) {
        toastMessage = msg
    }

    fun pickAndStage(title: String, exts: Set<String> = emptySet()) {
        val files = pickDesktopFiles(hostFrame, title, exts)
        if (files.isNotEmpty()) {
            node.stageFiles(files)
            tabOverride = 0
            showToast("${files.size} file(s) staged — click Send when ready")
        }
    }

    val platformName = remember { DesktopGlideDropNode.detectPlatformName() }
    val resolvedAppVersion = remember { node.resolveAppVersion() }

    GlideDropTheme(darkTheme = isDark) {
        val c = LocalDsColors.current
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = c.surfaceBase
        ) {
            val desktopOverlayBackdrop = rememberLayerBackdrop()
            Box(modifier = Modifier.fillMaxSize()) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .layerBackdrop(desktopOverlayBackdrop)
                ) {
                    GlideDropSharedScreen(
                    running = running,
                    isDark = isDark,
                    themeMode = themeMode,
                    glassIntensity = glassIntensity,
                    onGlassIntensityChange = { node.glassIntensity = it },
                    backgroundStyle = backgroundStyle,
                    onSelectBackgroundStyle = { node.backgroundStyle = it },
                    deviceName = deviceName,
                    platformSubtitle = "GlideDrop for $platformName",
                    appVersion = resolvedAppVersion,
                    saveLocationLabel = "Downloads/GlideDrop",
                    autoAccept = autoAccept,
                    shareCellularInternet = shareCellularInternet,
                    proxyActualPort = proxyActualPort,
                    p2pStatus = p2pStatus,
                    endpoints = endpoints,
                    peers = peers,
                    stagedItems = stagedItems,
                    receivedItems = receivedItems,
                    transferProgress = transferProgress,
                    incomingAsk = incomingAsk,
                    storageState = storageState,
                    logs = logs,
                    btEnabled = true,
                    wifiEnabled = true,
                    permsGranted = true,
                    showTextModal = showTextModal,
                    textSnippetDraft = textSnippetDraft,
                    showRenameDialog = showRenameDialog,
                    renameText = renameText,
                    externalTabRequest = tabOverride,
                    onConsumeExternalTabRequest = { tabOverride = null },
                    onToggleTheme = {
                        node.themeMode = if (isDark) "light" else "dark"
                    },
                    onSelectThemeMode = { node.themeMode = it },
                    onToggleRunning = { enabled ->
                        if (enabled) node.start() else node.stop()
                    },
                    onSelectAutoAccept = { node.autoAccept = it },
                    onToggleShareCellularInternet = { node.shareCellularInternet = it },
                    onOpenRenameDialog = { node.openRenameDialog() },
                    onDismissRenameDialog = { node.dismissRenameDialog() },
                    onUpdateRenameText = { node.updateRenameText(it) },
                    onConfirmRenameDevice = { node.deviceName = it },
                    onOpenTextModal = { node.openTextModal() },
                    onDismissTextModal = { node.dismissTextModal() },
                    onUpdateTextSnippetDraft = { node.updateTextSnippetDraft(it) },
                    onPasteClipboardToDraft = {
                        val pasted = readSystemClipboardText()
                        if (pasted.isNotBlank()) node.updateTextSnippetDraft(pasted)
                    },
                    onStageTextOrUrl = { raw ->
                        node.stageTextOrUrl(raw)
                        tabOverride = 0
                    },
                    onPickImages = {
                        pickAndStage(
                            "Select Images",
                            setOf("jpg", "jpeg", "png", "webp", "heic", "heif", "gif", "bmp", "svg")
                        )
                    },
                    onPickVideos = {
                        pickAndStage(
                            "Select Videos",
                            setOf("mp4", "mkv", "mov", "avi", "webm", "m4v", "ts")
                        )
                    },
                    onPickDocs = {
                        pickAndStage(
                            "Select Documents",
                            setOf("pdf", "doc", "docx", "txt", "md", "rtf", "xls", "xlsx", "ppt", "pptx", "csv", "json")
                        )
                    },
                    onPickAudio = {
                        pickAndStage(
                            "Select Music & Audio",
                            setOf("mp3", "m4a", "flac", "wav", "aac", "ogg", "opus")
                        )
                    },
                    onPickAnyFiles = {
                        pickAndStage("Select Files to Send")
                    },
                    onPickFolder = {
                        val picked = pickDesktopFolders(hostFrame, "Select Folders to Send")
                        if (picked.isNotEmpty()) {
                            node.stageFiles(picked)
                            tabOverride = 0
                        }
                    },
                    onRemoveStagedItem = { node.removeStagedItem(it) },
                    onClearStagedItems = { node.clearStagedItems() },
                    onSendStaged = { selectedPeerId ->
                        node.sendStagedAsync(selectedPeerId) { _, msg ->
                            showToast(msg)
                        }
                    },
                    onCancelActiveTransfer = { node.cancelActiveTransfer() },
                    onRescan = { node.refreshP2p() },
                    onRescanFromTopBar = {
                        node.refreshP2p()
                        showToast(GlideDropStrings.SCANNING_NEARBY_TOAST)
                    },
                    onRescanFromSettings = {
                        node.refreshP2p()
                        showToast("Refreshed BLE + 5GHz P2P radio")
                    },
                    onCanOpenOrShareHistoryItem = { item -> node.canOpenOrShareHistoryItem(item) },
                    onOpenRecentSent = { sent ->
                        if (sent.isUrl) {
                            if (!openDesktopWebUrl(sent.pathOrUrl)) {
                                showToast(GlideDropStrings.INVALID_URL_TOAST)
                            }
                        } else if (node.canOpenOrShareHistoryItem(sent)) {
                            if (!openDesktopFileOrFolder(File(sent.pathOrUrl))) {
                                showToast("Source file no longer accessible")
                            }
                        } else {
                            writeSystemClipboardText(sent.title)
                            showToast("Copied filename: ${sent.title}")
                        }
                    },
                    onOpenRecentReceived = { item ->
                        if (item.isUrl && node.canOpenOrShareHistoryItem(item)) {
                            openDesktopWebUrl(item.pathOrUrl)
                        } else if (node.canOpenOrShareHistoryItem(item)) {
                            if (!openDesktopFileOrFolder(File(item.pathOrUrl))) {
                                openDesktopFileOrFolder(node.downloadsDir)
                            }
                        } else {
                            writeSystemClipboardText(item.title)
                            showToast("Copied: ${item.title}")
                        }
                    },
                    onOpenHistoryItem = { item ->
                        if (item.isUrl) {
                            if (!openDesktopWebUrl(item.pathOrUrl)) {
                                showToast(GlideDropStrings.INVALID_URL_TOAST)
                            }
                        } else if (!openDesktopFileOrFolder(File(item.pathOrUrl))) {
                            if (item.isOutgoing) {
                                showToast("Source file no longer accessible")
                            } else {
                                openDesktopFileOrFolder(node.downloadsDir)
                            }
                        }
                    },
                    onShareHistoryItem = { item ->
                        if (item.isUrl) {
                            writeSystemClipboardText(item.pathOrUrl)
                            showToast("Copied link to clipboard")
                        } else {
                            val file = File(item.pathOrUrl)
                            if (file.exists()) {
                                openDesktopFileOrFolder(file.parentFile ?: node.downloadsDir)
                            } else {
                                showToast("Unable to share file")
                            }
                        }
                    },
                    onCopyText = { txt ->
                        writeSystemClipboardText(txt)
                        showToast("Copied to clipboard")
                    },
                    onClearHistory = { f ->
                        node.clearReceivedItems(f)
                        showToast("History cleared. Your files were not deleted.")
                    },
                    onOpenDownloads = {
                        node.downloadsDir.mkdirs()
                        openDesktopFileOrFolder(node.downloadsDir)
                    },
                    onResetTrustedDevices = {
                        node.forgetTrustedPeers()
                        showToast("Trusted devices reset")
                    },
                    onClearLogs = { node.clearLogs() },
                    onRefreshStorage = { node.refreshStorage() },
                    probeProtocolsForPeer = { peerId, payloadBytes ->
                        node.probeProtocols(peerId, payloadBytes, forceRefresh = true)
                    },
                    onSendToPeerWithProtocol = { peerId, protocol ->
                        node.sendStagedAsync(peerId, protocol) { _, msg ->
                            showToast(msg)
                        }
                    },
                    browserShareState = browserShareState,
                    relayWorkerUrl = relayWorkerUrl,
                    onStartBrowserShare = { pin ->
                        node.startBrowserShareAsync(pin) { err -> showToast(err) }
                    },
                    onStopBrowserShare = { node.stopBrowserShare() },
                    onSaveRelayWorkerUrl = { newUrl ->
                        node.relayWorkerUrl = newUrl
                        showToast(if (newUrl.isBlank()) "Cleared Cloudflare Relay URL" else "Saved Cloudflare Relay URL")
                    },
                    cacheSizeBytes = cacheSizeBytes,
                    onClearCache = {
                        node.clearCacheAsync { freed ->
                            showToast(
                                if (freed > 0L) "Cleared ${formatBytesShared(freed)} cache" else "Cache is already empty"
                            )
                        }
                    },
                    updateState = updateState,
                    onToggleAutoCheckUpdates = { enabled ->
                        node.autoCheckUpdates = enabled
                    },
                    onCheckForUpdates = {
                        node.checkForUpdatesAsync(manual = true)
                    },
                    onDownloadAndInstallUpdate = {
                        node.downloadAndInstallUpdateAsync {
                            val isWin = System.getProperty("os.name").orEmpty().lowercase(Locale.US).contains("win")
                            if (isWin) {
                                appScope.launch {
                                    delay(350L)
                                    onRequestExit()
                                }
                            }
                        }
                    }
                )
                }

                val animatorsEnabled = rememberPlatformAnimatorsEnabled()
                AnimatedVisibility(
                    visible = toastMessage != null,
                    enter = fadeIn(tween(if (!animatorsEnabled) 80 else 160)),
                    exit = fadeOut(tween(if (!animatorsEnabled) 80 else 120)),
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = 96.dp, start = 20.dp, end = 20.dp)
                ) {
                    toastMessage?.let { msg ->
                        CompositionLocalProvider(
                            LocalChromeBackdrop provides desktopOverlayBackdrop,
                            LocalLiquidGlassIntensity provides glassIntensity
                        ) {
                            Box(
                                modifier = Modifier.liquidGlassChrome(
                                    shape = Capsule(),
                                    shadowElevation = 12.dp
                                )
                            ) {
                                Text(
                                    text = msg,
                                    color = c.textPrimary,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp)
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
