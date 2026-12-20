package io.github.jakharamit44.glidedrop

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOn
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

        onNodeWithContentDescription("Quick Share compatibility").assertIsOn()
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
