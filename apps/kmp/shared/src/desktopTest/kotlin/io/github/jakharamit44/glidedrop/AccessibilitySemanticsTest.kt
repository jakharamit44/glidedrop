package io.github.jakharamit44.glidedrop

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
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
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.sp
import ds.tokens.DampedDragAnimation
import ds.tokens.DsDarkColors
import ds.tokens.DsLightColors
import ds.tokens.DsType
import ds.tokens.LocalAnimatorsEnabled
import ds.tokens.LocalDsColors
import ds.tokens.LocalIsDarkTheme
import ds.tokens.tnum
import kotlin.math.pow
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

    private fun relativeLuminance(color: Color): Double {
        fun channel(v: Float): Double {
            val d = v.toDouble()
            return if (d <= 0.03928) d / 12.92 else ((d + 0.055) / 1.055).pow(2.4)
        }
        return 0.2126 * channel(color.red) + 0.7152 * channel(color.green) + 0.0722 * channel(color.blue)
    }

    private fun contrastRatio(a: Color, b: Color): Double {
        val la = relativeLuminance(a)
        val lb = relativeLuminance(b)
        val lighter = maxOf(la, lb)
        val darker = minOf(la, lb)
        return (lighter + 0.05) / (darker + 0.05)
    }

    private fun blendOver(fg: Color, bg: Color, alpha: Float): Color {
        val inv = 1f - alpha
        return Color(
            red = fg.red * alpha + bg.red * inv,
            green = fg.green * alpha + bg.green * inv,
            blue = fg.blue * alpha + bg.blue * inv,
            alpha = 1f
        )
    }

    @Test
    fun lightModeTokensAndPrimaryGlassButtonMeetWcagContrastFloors() {
        val c = DsLightColors
        assertTrue(
            contrastRatio(Color.White, c.catGreen) >= 3.0,
            "catGreen contrast=${contrastRatio(Color.White, c.catGreen)}"
        )
        assertTrue(
            contrastRatio(Color.White, c.catAmber) >= 3.0,
            "catAmber contrast=${contrastRatio(Color.White, c.catAmber)}"
        )
        assertTrue(
            contrastRatio(Color.White, c.catTeal) >= 3.0,
            "catTeal contrast=${contrastRatio(Color.White, c.catTeal)}"
        )
        assertTrue(
            contrastRatio(c.textOnSuccess, c.bgSuccessBold) >= 4.5,
            "bgSuccessBold contrast=${contrastRatio(c.textOnSuccess, c.bgSuccessBold)}"
        )
        val primaryAtMaxGlass = blendOver(c.bgActionPrimary, Color.White, 0.95f)
        assertTrue(
            contrastRatio(c.textOnAction, primaryAtMaxGlass) >= 4.5,
            "primaryAt95 contrast=${contrastRatio(c.textOnAction, primaryAtMaxGlass)}"
        )
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun truncatedHistoryTitleExposesFullFilenameContentDescription() = runComposeUiTest {
        val fullTitle = "Very-Long-Quarterly-Financial-Report-2026-Final-Approved-Version.pdf"
        setContent {
            TransfersHistoryScreen(
                items = listOf(
                    ReceivedItem(
                        title = fullTitle,
                        pathOrUrl = "/tmp/$fullTitle",
                        isUrl = false,
                        sizeBytes = 4096L,
                        peerName = "Pixel 9",
                        timestampMs = 1_700_000_000_000L,
                        isOutgoing = false
                    )
                ),
                filter = 0,
                query = "",
                windowClass = GlideWindowClass.COMPACT,
                maxContentWidthDp = 390f,
                onQueryChange = {},
                onFilterChange = {},
                onCanOpenOrShareHistoryItem = { true },
                onOpenItem = {},
                onShareItem = {},
                onCopyText = {},
                onRequestClearAll = {}
            )
        }

        onNodeWithContentDescription(fullTitle).assertExists()
    }

    @Test
    fun focusRingAndToggleThumbBordersMeetNonTextContrastInLightAndDark() {
        val light = DsLightColors
        val dark = DsDarkColors
        assertTrue(contrastRatio(light.borderAccent, light.surfaceBase) >= 3.0)
        assertTrue(contrastRatio(light.borderAccent, light.surfaceOverlay) >= 3.0)
        assertTrue(contrastRatio(dark.borderAccent, dark.surfaceBase) >= 3.0)
        assertTrue(contrastRatio(dark.borderAccent, dark.surfaceOverlay) >= 3.0)
        assertTrue(contrastRatio(light.borderDefault, Color.White) >= 3.0)
        assertTrue(contrastRatio(dark.borderDefault, Color.White) >= 3.0)
    }

    @Test
    fun selectedExplorerCategoryIconsMeetWcagNonTextContrast() {
        val lightRowBg = blendOver(DsLightColors.bgAccentSubtle, Color.White, 0.88f)
        val darkRowBg = blendOver(DsDarkColors.bgAccentSubtle, DsDarkColors.surfaceBase, 0.78f)
        ExplorerCategory.entries.forEach { category ->
            val isDir = category == ExplorerCategory.FOLDERS
            val (lightFg, lightBadgeRaw) = explorerCategoryIconColors(category, isDir, selected = true, colors = DsLightColors, isDark = false)
            val lightBg = if (lightBadgeRaw.alpha < 1f) blendOver(lightBadgeRaw.copy(alpha = 1f), lightRowBg, lightBadgeRaw.alpha) else lightBadgeRaw
            assertTrue(
                contrastRatio(lightFg, lightBg) >= 3.0,
                "Light selected $category contrast=${contrastRatio(lightFg, lightBg)}"
            )
            val (darkFg, darkBadgeRaw) = explorerCategoryIconColors(category, isDir, selected = true, colors = DsDarkColors, isDark = true)
            val darkBg = if (darkBadgeRaw.alpha < 1f) blendOver(darkBadgeRaw.copy(alpha = 1f), darkRowBg, darkBadgeRaw.alpha) else darkBadgeRaw
            assertTrue(
                contrastRatio(darkFg, darkBg) >= 3.0,
                "Dark selected $category contrast=${contrastRatio(darkFg, darkBg)}"
            )
        }
    }

    @Test
    fun receiveRadarSwitchesToCompactFlowBelow360dp() {
        assertTrue(shouldUseCompactPeerFlow(320f))
        assertTrue(shouldUseCompactPeerFlow(359.9f))
        assertTrue(!shouldUseCompactPeerFlow(360f))
        assertTrue(!shouldUseCompactPeerFlow(412f))
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun dampedDragAnimationSkipsDeformationWhenReducedMotionEnabled() = runComposeUiTest {
        lateinit var anim: DampedDragAnimation
        setContent {
            val scope = rememberCoroutineScope()
            anim = DampedDragAnimation(
                animationScope = scope,
                initialValue = 0f,
                valueRange = 0f..1f,
                visibilityThreshold = 0.001f,
                initialScale = 1f,
                pressedScale = 1.45f,
                onDragStarted = {},
                onDragStopped = {},
                onDrag = { _: IntSize, _: Offset -> },
                animatorsEnabledProvider = { false }
            )
        }

        runOnIdle { anim.press() }
        waitForIdle()
        assertEquals(1f, anim.scaleX)
        assertEquals(1f, anim.scaleY)
        assertEquals(0f, anim.pressProgress)

        runOnIdle { anim.animateToValue(1f) }
        waitForIdle()
        assertEquals(1f, anim.value)
        assertEquals(1f, anim.scaleX)
        assertEquals(1f, anim.scaleY)
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun sectionHeaderAndProtocolCardExposeHeadingAndFullSemantics() = runComposeUiTest {
        setContent {
            CompositionLocalProvider(
                LocalDsColors provides DsLightColors,
                LocalIsDarkTheme provides false,
                LocalAnimatorsEnabled provides false
            ) {
                SectionHeader(title = "Nearby devices")
                ProtocolPickerSheet(
                    visible = true,
                    peerName = "Pixel 9",
                    payloadSummary = "1 file · 1.2 MB",
                    availabilities = listOf(
                        ProtocolAvailability(
                            protocol = TransferProtocol.SAME_WIFI_LAN,
                            status = ProtocolStatus.AVAILABLE,
                            recommended = true,
                            speedBadge = "Fast",
                            detail = "Direct LAN TLS"
                        )
                    ),
                    selectedProtocol = TransferProtocol.SAME_WIFI_LAN,
                    isProbing = false,
                    useBottomSheetLayout = false,
                    animatorsEnabled = false,
                    onSelectProtocol = {},
                    onRefreshProbe = {},
                    onConfirmSend = {},
                    onDismiss = {}
                )
            }
        }

        onNodeWithText("Nearby devices").assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
        onNodeWithText("Recommended").assertIsDisplayed()
        onNodeWithText("Direct LAN TLS").assertIsDisplayed()
    }

    @Test
    fun typographyFloorAndTnumHelper() {
        assertTrue(DsType.labelSm.fontSize >= 12.sp)
        assertEquals("tnum", DsType.bodySm.tnum().fontFeatureSettings)
    }
}
