package io.github.jakharamit44.glidedrop

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.window.ComposeUIViewController
import ds.tokens.LocalDsColors
import io.github.jakharamit44.glidedrop.theme.GlideDropTheme
import platform.Foundation.NSURL
import platform.UIKit.UIApplication
import platform.UIKit.UIPasteboard

/**
 * iOS Compose Multiplatform entrypoint for GlideDrop.
 * Embed inside a SwiftUI UIViewControllerRepresentable or UIKit rootViewController.
 */
fun MainViewController() = ComposeUIViewController {
    val node = remember { IosGlideDropNode() }
    GlideDropIosApp(node)
}

@Composable
fun GlideDropIosApp(node: IosGlideDropNode = remember { IosGlideDropNode() }) {
    val running by node.running.collectAsState()
    val themeMode by node.themeModeFlow.collectAsState()
    val glassIntensity by node.glassIntensityFlow.collectAsState()
    val glassStyle by node.glassStyleFlow.collectAsState()
    val backgroundStyle by node.backgroundStyleFlow.collectAsState()
    val deviceName by node.deviceNameFlow.collectAsState()
    val autoAccept by node.autoAcceptFlow.collectAsState()
    val shareCellularInternet by node.shareCellularInternetFlow.collectAsState()
    val p2pStatus by node.p2pStatus.collectAsState()
    val peers by node.peers.collectAsState()
    val stagedItems by node.stagedItems.collectAsState()
    val receivedItems by node.receivedItems.collectAsState()
    val storageState by node.storageState.collectAsState()
    val logs by node.logs.collectAsState()
    val showTextModal by node.showTextModal.collectAsState()
    val textSnippetDraft by node.textSnippetDraft.collectAsState()
    val showRenameDialog by node.showRenameDialog.collectAsState()
    val renameText by node.renameText.collectAsState()

    val systemDark = isSystemInDarkTheme()
    val isDark = when (themeMode) {
        "light" -> false
        "dark" -> true
        else -> systemDark
    }

    GlideDropTheme(darkTheme = isDark) {
        val c = LocalDsColors.current
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = c.surfaceBase
        ) {
            GlideDropSharedScreen(
                running = running,
                isDark = isDark,
                themeMode = themeMode,
                glassIntensity = glassIntensity,
                onGlassIntensityChange = { node.glassIntensity = it },
                glassStyle = glassStyle,
                onSelectGlassStyle = { node.glassStyle = it },
                backgroundStyle = backgroundStyle,
                onSelectBackgroundStyle = { node.backgroundStyle = it },
                deviceName = deviceName,
                platformSubtitle = "GlideDrop for iOS",
                appVersion = "1.2.1",
                saveLocationLabel = "Files/GlideDrop",
                autoAccept = autoAccept,
                shareCellularInternet = shareCellularInternet,
                proxyActualPort = 0,
                p2pStatus = p2pStatus,
                endpoints = emptyList(),
                peers = peers,
                stagedItems = stagedItems,
                receivedItems = receivedItems,
                transferProgress = null,
                incomingAsk = null,
                storageState = storageState,
                logs = logs,
                showTextModal = showTextModal,
                textSnippetDraft = textSnippetDraft,
                showRenameDialog = showRenameDialog,
                renameText = renameText,
                onToggleTheme = { node.themeMode = if (isDark) "light" else "dark" },
                onSelectThemeMode = { node.themeMode = it },
                onToggleRunning = { node.setRunning(it) },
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
                    val clip = UIPasteboard.generalPasteboard.string.orEmpty()
                    if (clip.isNotBlank()) node.updateTextSnippetDraft(clip)
                },
                onStageTextOrUrl = { raw -> node.stageTextOrUrl(raw) },
                onPickImages = { node.log("Opening iOS Photos picker") },
                onPickVideos = { node.log("Opening iOS Videos picker") },
                onPickDocs = { node.log("Opening iOS Files document picker") },
                onPickAudio = { node.log("Opening iOS Audio picker") },
                onPickAnyFiles = { node.log("Opening iOS Files picker") },
                onPickFolder = { node.log("Opening iOS Folder picker") },
                onRemoveStagedItem = { item -> node.removeStagedItem(item) },
                onClearStagedItems = { node.clearStagedItems() },
                onSendStaged = { node.refreshP2p() },
                onCancelActiveTransfer = {},
                onRescan = { node.refreshP2p() },
                onRescanFromTopBar = { node.refreshP2p() },
                onRescanFromSettings = { node.refreshP2p() },
                onCanOpenOrShareHistoryItem = { item ->
                    item.isUrl && IosGlideDropNode.isSafeIosWebUrl(item.pathOrUrl)
                },
                onOpenRecentSent = { item ->
                    if (item.isUrl && IosGlideDropNode.isSafeIosWebUrl(item.pathOrUrl)) {
                        NSURL.URLWithString(item.pathOrUrl)?.let { url ->
                            UIApplication.sharedApplication.openURL(url)
                        }
                    } else {
                        UIPasteboard.generalPasteboard.string = item.title
                    }
                },
                onOpenRecentReceived = { item ->
                    if (item.isUrl && IosGlideDropNode.isSafeIosWebUrl(item.pathOrUrl)) {
                        NSURL.URLWithString(item.pathOrUrl)?.let { url ->
                            UIApplication.sharedApplication.openURL(url)
                        }
                    } else {
                        UIPasteboard.generalPasteboard.string = item.title
                    }
                },
                onOpenHistoryItem = { item ->
                    if (item.isUrl && IosGlideDropNode.isSafeIosWebUrl(item.pathOrUrl)) {
                        NSURL.URLWithString(item.pathOrUrl)?.let { url ->
                            UIApplication.sharedApplication.openURL(url)
                        }
                    }
                },
                onShareHistoryItem = { item ->
                    UIPasteboard.generalPasteboard.string = item.pathOrUrl
                },
                onCopyText = { txt -> UIPasteboard.generalPasteboard.string = txt },
                onClearHistory = { filter -> node.clearReceivedItems(filter) },
                onOpenDownloads = { node.log("Opening Files/GlideDrop") },
                onResetTrustedDevices = { node.forgetTrustedPeers() },
                onClearLogs = { node.clearLogs() },
                onRefreshStorage = { node.refreshStorage() }
            )
        }
    }
}
