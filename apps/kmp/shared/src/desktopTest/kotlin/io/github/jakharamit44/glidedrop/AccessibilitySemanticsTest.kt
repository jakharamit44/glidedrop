package io.github.jakharamit44.glidedrop

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class AccessibilitySemanticsTest {
    @OptIn(ExperimentalTestApi::class)
    @Test
    fun browserSharePinHasPersistentLabelAndNamedVisibilityAction() = runComposeUiTest {
        setContent {
            BrowserShareCreateDialog(
                fileCount = 1,
                totalBytes = 1L,
                onDismiss = {},
                onStartBrowserShare = {}
            )
        }

        onNodeWithText("PIN (optional)").assertIsDisplayed()
        onNodeWithContentDescription("Show PIN").performClick()
        onNodeWithContentDescription("Hide PIN").assertIsDisplayed()
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun quickShareSettingToggleHasNameAndCheckedState() = runComposeUiTest {
        setContent {
            SettingsScreenTab(
                running = true,
                deviceName = "This Mac",
                platformSubtitle = "macOS",
                appVersion = "1.0",
                saveLocationLabel = "Downloads",
                themeMode = "system",
                autoAccept = false,
                shareCellularInternet = false,
                proxyActualPort = 0,
                p2pStatus = "Ready",
                endpoints = emptyList(),
                windowClass = GlideWindowClass.EXPANDED,
                onSelectThemeMode = {},
                onToggleRunning = {},
                onRequestAutoAcceptChange = {},
                onToggleShareCellularInternet = {},
                onRenameDevice = {},
                onOpenDownloads = {},
                onRequestResetTrustedDevices = {},
                onRescanP2p = {},
                onOpenLogsDialog = {},
                quickShareInteropEnabled = true,
                onToggleQuickShareInterop = {}
            )
        }

        onNodeWithText("Sharing").performClick()
        onNodeWithContentDescription("Quick Share compatibility").assertIsOn()
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun settingsSubTabsExposeTabRoleSelectionAndSwitchPanels() = runComposeUiTest {
        setContent {
            SettingsScreenTab(
                running = true,
                deviceName = "This Mac",
                platformSubtitle = "macOS",
                appVersion = "1.1.8",
                saveLocationLabel = "Downloads/GlideDrop",
                themeMode = "system",
                autoAccept = false,
                shareCellularInternet = false,
                proxyActualPort = 0,
                p2pStatus = "Ready",
                endpoints = emptyList(),
                windowClass = GlideWindowClass.EXPANDED,
                onSelectThemeMode = {},
                onToggleRunning = {},
                onRequestAutoAcceptChange = {},
                onToggleShareCellularInternet = {},
                onRenameDevice = {},
                onOpenDownloads = {},
                onRequestResetTrustedDevices = {},
                onRescanP2p = {},
                onOpenLogsDialog = {},
                localSendInteropEnabled = true,
                onToggleLocalSendInterop = {},
                quickShareInteropEnabled = true,
                onToggleQuickShareInterop = {},
                incomingLocalSendPin = "",
                onUpdateIncomingLocalSendPin = {},
                autoRelayToPinnedEnabled = false,
                onToggleAutoRelayToPinned = {}
            )
        }

        val isTabRole = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)
        SettingsSubTab.entries.forEach { tab ->
            onNodeWithText(tab.label).assert(isTabRole)
        }

        onNodeWithText("General").assertIsSelected()
        onNodeWithText("Sharing").assertIsNotSelected()
        onNodeWithText("Security").assertIsNotSelected()
        onNodeWithText("Storage").assertIsNotSelected()
        onNodeWithText("About").assertIsNotSelected()
        onNodeWithText("Device name").assertIsDisplayed()
        onNodeWithContentDescription("Liquid Glass intensity").assertExists()

        onNodeWithText("Sharing").performClick()
        onNodeWithText("Sharing").assertIsSelected()
        onNodeWithText("General").assertIsNotSelected()
        onNodeWithContentDescription("Background P2P service").assertIsOn()

        onNodeWithText("Security").performClick()
        onNodeWithText("Security").assertIsSelected()
        onNodeWithText("Incoming file approval").assertIsDisplayed()

        onNodeWithText("Storage").performClick()
        onNodeWithText("Storage").assertIsSelected()
        onNodeWithText("Save location").assertIsDisplayed()

        onNodeWithText("About").performClick()
        onNodeWithText("About").assertIsSelected()
        onNodeWithContentDescription("Auto-check for updates").assertIsOn()
        onNodeWithText("New").assertDoesNotExist()
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun settingsAboutTabShowsUpdateBadgeWhenUpdateAvailable() = runComposeUiTest {
        setContent {
            SettingsScreenTab(
                running = true,
                deviceName = "This Mac",
                platformSubtitle = "macOS",
                appVersion = "1.1.8",
                saveLocationLabel = "Downloads/GlideDrop",
                themeMode = "system",
                autoAccept = false,
                shareCellularInternet = false,
                proxyActualPort = 0,
                p2pStatus = "Ready",
                endpoints = emptyList(),
                windowClass = GlideWindowClass.EXPANDED,
                onSelectThemeMode = {},
                onToggleRunning = {},
                onRequestAutoAcceptChange = {},
                onToggleShareCellularInternet = {},
                onRenameDevice = {},
                onOpenDownloads = {},
                onRequestResetTrustedDevices = {},
                onRescanP2p = {},
                onOpenLogsDialog = {},
                updateState = SharedAppUpdateUiState(
                    availableUpdate = SharedAvailableUpdate(
                        latestVersion = "1.2.0",
                        releaseNotes = "Bug fixes",
                        htmlUrl = "https://example.com/release",
                        assetName = "GlideDrop.dmg",
                        assetSizeBytes = 1024L
                    )
                )
            )
        }

        onNodeWithText("New").assertIsDisplayed()
        onNode(hasContentDescription("Update available", substring = true)).assertExists()
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun transferProgressFilenameAndDisclosureExposeTheirSemantics() = runComposeUiTest {
        val fullName = "Quarterly-report-日本語-2026-final-version.pdf"
        var expanded by mutableStateOf(true)
        setContent {
            LiveConnectionBridgeCard(
                localDeviceName = "This Mac",
                progress = TransferProgress(
                    label = fullName,
                    percent = 42,
                    doneBytes = 42L,
                    totalBytes = 100L,
                    peerName = "Nearby peer"
                ),
                onCancel = {},
                expanded = expanded,
                onToggleExpanded = { expanded = !expanded }
            )
        }

        onNodeWithContentDescription(fullName).assertExists()
        onNode(
            SemanticsMatcher.expectValue(
                SemanticsProperties.ProgressBarRangeInfo,
                ProgressBarRangeInfo(0.42f, 0f..1f, 0)
            )
        ).assertIsDisplayed()

        val collapseButton = onNodeWithContentDescription("Collapse transfer details")
        assertEquals("Expanded", collapseButton.fetchSemanticsNode().config[SemanticsProperties.StateDescription])
        collapseButton.performClick()
        val expandButton = onNodeWithContentDescription("Expand transfer details")
        assertEquals("Collapsed", expandButton.fetchSemanticsNode().config[SemanticsProperties.StateDescription])
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun recoverableQrDownloadFailureOffersRetry() = runComposeUiTest {
        var retryRequested = false
        setContent {
            InAppQrReceiveSheetModal(
                state = SharedQrReceiveState(
                    phase = SharedQrReceivePhase.READY,
                    files = listOf(SharedQrReceiveFile(index = 0, name = "report.pdf", sizeBytes = 12L)),
                    errorText = "Download failed: temporary timeout"
                ),
                saveLocationLabel = "Downloads",
                onConfirmCustomRelay = {},
                onSubmitPin = {},
                onDownloadFile = {},
                onDownloadAll = { retryRequested = true },
                onCancelDownload = {},
                onOpenDownloads = {},
                onClose = {}
            )
        }

        onNodeWithText("Your files are still available. Retry the download or close this dialog.").assertIsDisplayed()
        onNodeWithText("Retry Download").assertIsDisplayed().performClick()
        assertTrue(retryRequested)
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun terminalQrErrorWithFilesDisablesRetryAndExplainsRescan() = runComposeUiTest {
        setContent {
            InAppQrReceiveSheetModal(
                state = SharedQrReceiveState(
                    phase = SharedQrReceivePhase.ERROR,
                    files = listOf(SharedQrReceiveFile(index = 0, name = "report.pdf", sizeBytes = 12L)),
                    errorText = "Relay WebSocket disconnected"
                ),
                saveLocationLabel = "Downloads",
                onConfirmCustomRelay = {},
                onSubmitPin = {},
                onDownloadFile = {},
                onDownloadAll = {},
                onCancelDownload = {},
                onOpenDownloads = {},
                onClose = {}
            )
        }

        onNodeWithText("Connection ended. Close this dialog and scan the QR code again.").assertIsDisplayed()
        onNodeWithText("Retry Download").assertDoesNotExist()
        onNodeWithText("Close").assertIsDisplayed()
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun stagedFileNameRemainsAvailableWhenVisuallyTruncated() = runComposeUiTest {
        val fullName = "Quarterly-report-日本語-2026-final-version.pdf"
        setContent {
            SelectedFilesStagingCard(
                stagedItems = listOf(
                    SharedStagedItem(
                        id = "file-1",
                        name = fullName,
                        sizeBytes = 12L,
                        category = "Doc"
                    )
                ),
                peers = emptyList(),
                selectedPeerId = null,
                transferActive = false,
                onSelectPeer = {},
                onAddMore = {},
                onRemoveItem = {},
                onClearAll = {},
                onSendClick = {},
                onRescan = {}
            )
        }

        onNodeWithContentDescription(fullName).assertExists()
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun browserReceiveFilenameRemainsAvailableWhenVisuallyTruncated() = runComposeUiTest {
        val fullName = "Quarterly-report-日本語-2026-final-version.pdf"
        setContent {
            InAppQrReceiveSheetModal(
                state = SharedQrReceiveState(
                    phase = SharedQrReceivePhase.READY,
                    files = listOf(SharedQrReceiveFile(index = 0, name = fullName, sizeBytes = 12L))
                ),
                saveLocationLabel = "Downloads",
                onConfirmCustomRelay = {},
                onSubmitPin = {},
                onDownloadFile = {},
                onDownloadAll = {},
                onCancelDownload = {},
                onOpenDownloads = {},
                onClose = {}
            )
        }

        onNodeWithContentDescription(fullName).assertExists()
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun terminalQrConnectionFailureExplainsHowToRecover() = runComposeUiTest {
        setContent {
            InAppQrReceiveSheetModal(
                state = SharedQrReceiveState(
                    phase = SharedQrReceivePhase.ERROR,
                    errorText = "Could not connect to share link"
                ),
                saveLocationLabel = "Downloads",
                onConfirmCustomRelay = {},
                onSubmitPin = {},
                onDownloadFile = {},
                onDownloadAll = {},
                onCancelDownload = {},
                onOpenDownloads = {},
                onClose = {}
            )
        }

        onNodeWithText("Close this dialog and scan the QR code again to retry.").assertIsDisplayed()
    }
}
