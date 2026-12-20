package io.github.jakharamit44.glidedrop

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import ds.tokens.DsShapes
import ds.tokens.DsSpacing
import ds.tokens.DsType
import ds.tokens.LiquidGlassSlider
import ds.tokens.LiquidGlassToggle
import ds.tokens.LocalDsColors
import ds.tokens.LocalScrollBottomInset
import kotlin.math.roundToInt

@Composable
fun SettingsScreenTab(
    running: Boolean,
    deviceName: String,
    platformSubtitle: String,
    appVersion: String,
    saveLocationLabel: String,
    themeMode: String,
    glassIntensity: Float = 0.75f,
    onGlassIntensityChange: (Float) -> Unit = {},
    backgroundStyle: String = "ribbons",
    onSelectBackgroundStyle: (String) -> Unit = {},
    autoAccept: Boolean,
    shareCellularInternet: Boolean,
    proxyActualPort: Int,
    p2pStatus: String,
    endpoints: List<String>,
    relayWorkerUrl: String = "",
    windowClass: GlideWindowClass,
    onSelectThemeMode: (String) -> Unit,
    onToggleRunning: (Boolean) -> Unit,
    onRequestAutoAcceptChange: (Boolean) -> Unit,
    onToggleShareCellularInternet: (Boolean) -> Unit,
    onRenameDevice: () -> Unit,
    onOpenDownloads: () -> Unit,
    onRequestResetTrustedDevices: () -> Unit,
    onRescanP2p: () -> Unit,
    onOpenLogsDialog: () -> Unit,
    onOpenRelayUrlDialog: () -> Unit = {},
    cacheSizeBytes: Long = 0L,
    onClearCache: () -> Unit = {},
    updateState: SharedAppUpdateUiState = SharedAppUpdateUiState(),
    onToggleAutoCheckUpdates: (Boolean) -> Unit = {},
    onCheckForUpdates: () -> Unit = {},
    onOpenUpdateDialog: () -> Unit = {},
    localSendInteropEnabled: Boolean = true,
    onToggleLocalSendInterop: ((Boolean) -> Unit)? = null,
    quickShareInteropEnabled: Boolean = true,
    onToggleQuickShareInterop: ((Boolean) -> Unit)? = null,
    incomingLocalSendPin: String = "",
    onUpdateIncomingLocalSendPin: ((String) -> Unit)? = null,
    autoRelayToPinnedEnabled: Boolean = false,
    onToggleAutoRelayToPinned: ((Boolean) -> Unit)? = null
) {
    val c = LocalDsColors.current
    val isWide = windowClass == GlideWindowClass.EXPANDED
    val horizPad = if (isWide) DsSpacing.screenHorizontalWide else DsSpacing.screenHorizontalCompact
    var showLocalSendPinDialog by rememberSaveable { mutableStateOf(false) }
    var localSendPinDraft by rememberSaveable { mutableStateOf(incomingLocalSendPin) }

    if (showLocalSendPinDialog && onUpdateIncomingLocalSendPin != null) {
        AlertDialog(
            onDismissRequest = { showLocalSendPinDialog = false },
            containerColor = c.surfaceOverlay,
            shape = DsShapes.feature,
            title = {
                Text("LocalSend incoming PIN", color = c.textPrimary, style = DsType.titleMd)
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = "Require senders using LocalSend to enter this PIN before files are accepted. Leave blank to disable.",
                        color = c.textSecondary,
                        style = DsType.bodySm
                    )
                    OutlinedTextField(
                        value = localSendPinDraft,
                        onValueChange = { localSendPinDraft = it },
                        singleLine = true,
                        label = { Text("PIN (optional)") },
                        placeholder = { Text("Enter PIN (optional)", color = c.textTertiary) },
                        colors = glideTextFieldColors(),
                        shape = DsShapes.control,
                        modifier = Modifier.fillMaxWidth()
                    )
                    if (incomingLocalSendPin.isNotBlank()) {
                        TextButton(
                            onClick = {
                                onUpdateIncomingLocalSendPin("")
                                showLocalSendPinDialog = false
                            },
                            modifier = Modifier.defaultMinSize(minHeight = DsSpacing.touchTarget)
                        ) {
                            Text("Clear current PIN", color = c.textDanger)
                        }
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        onUpdateIncomingLocalSendPin(localSendPinDraft.trim())
                        showLocalSendPinDialog = false
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = c.bgActionPrimary,
                        contentColor = c.textOnAction
                    ),
                    shape = CircleShape,
                    modifier = Modifier.defaultMinSize(minHeight = DsSpacing.touchTarget)
                ) {
                    Text("Save", fontWeight = FontWeight.SemiBold)
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { showLocalSendPinDialog = false },
                    modifier = Modifier.defaultMinSize(minHeight = DsSpacing.touchTarget)
                ) {
                    Text("Cancel", color = c.textSecondary)
                }
            }
        )
    }

    @Composable
    fun AppearanceSection() {
        val clampedGlass = glassIntensity.coerceIn(0f, 1f)
        val glassPct = (clampedGlass * 100f).roundToInt().coerceIn(0, 100)
        val glassLabel = when {
            glassPct <= 2 -> "Off"
            glassPct < 45 -> "Subtle · $glassPct%"
            glassPct < 85 -> "Balanced · $glassPct%"
            else -> "Maximum · $glassPct%"
        }
        val animatorsEnabled = rememberPlatformAnimatorsEnabled()

        GroupedSectionCard {
            Column(
                modifier = Modifier.padding(DsSpacing.cardPadding),
                verticalArrangement = Arrangement.spacedBy(DsSpacing.space3)
            ) {
                Text(
                    text = "Appearance",
                    style = DsType.titleSm,
                    color = c.textPrimary
                )
                AnimatedSegmentedControl(
                    options = listOf(
                        SegmentOption("light", "Light", QuickIconKind.SUN),
                        SegmentOption("dark", "Dark", QuickIconKind.MOON),
                        SegmentOption("system", "System", QuickIconKind.SYSTEM_THEME)
                    ),
                    selectedValue = when (themeMode.lowercase()) {
                        "light" -> "light"
                        "dark" -> "dark"
                        else -> "system"
                    },
                    onSelect = onSelectThemeMode
                )

                HorizontalDivider(
                    color = c.borderSeparator,
                    thickness = DsSpacing.borderHairline
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "Liquid Glass",
                        style = DsType.titleSm,
                        color = c.textPrimary
                    )
                    StatusChip(
                        label = glassLabel,
                        tone = if (glassPct <= 2) StatusTone.NEUTRAL else StatusTone.ACCENT,
                        showDot = false
                    )
                }

                LiquidGlassSlider(
                    value = clampedGlass,
                    onValueChange = onGlassIntensityChange,
                    animatorsEnabled = animatorsEnabled
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    FilterChipPill(
                        label = "Off",
                        selected = glassPct <= 2,
                        onClick = { onGlassIntensityChange(0f) },
                        modifier = Modifier.weight(1f)
                    )
                    FilterChipPill(
                        label = "Balanced",
                        selected = glassPct in 65..84,
                        onClick = { onGlassIntensityChange(0.75f) },
                        modifier = Modifier.weight(1f)
                    )
                    FilterChipPill(
                        label = "Max",
                        selected = glassPct >= 95,
                        onClick = { onGlassIntensityChange(1f) },
                        modifier = Modifier.weight(1f)
                    )
                }

                Text(
                    text = "Adjusts optical refraction, glass clarity, and highlights across all cards and controls.",
                    style = DsType.bodySm,
                    color = c.textSecondary
                )

                HorizontalDivider(
                    color = c.borderSeparator,
                    thickness = DsSpacing.borderHairline
                )

                Text(
                    text = "Background",
                    style = DsType.titleSm,
                    color = c.textPrimary
                )

                AnimatedSegmentedControl(
                    options = listOf(
                        SegmentOption("ribbons", "Waves"),
                        SegmentOption("aurora", "Classic"),
                        SegmentOption("minimal", "Clean")
                    ),
                    selectedValue = when (backgroundStyle.trim().lowercase()) {
                        "aurora", "classic" -> "aurora"
                        "minimal", "clean" -> "minimal"
                        else -> "ribbons"
                    },
                    onSelect = onSelectBackgroundStyle
                )
            }
        }
    }

    @Composable
    fun TransfersAndNetworkingSection() {
        val proxyRuntimeTone: StatusTone
        val proxyRuntimeLabel: String
        when {
            !shareCellularInternet -> {
                proxyRuntimeTone = StatusTone.NEUTRAL
                proxyRuntimeLabel = "Stopped"
            }
            !running -> {
                proxyRuntimeTone = StatusTone.WARNING
                proxyRuntimeLabel = "Paused"
            }
            proxyActualPort > 0 -> {
                proxyRuntimeTone = StatusTone.SUCCESS
                proxyRuntimeLabel = "Running · port $proxyActualPort"
            }
            else -> {
                proxyRuntimeTone = StatusTone.ACCENT
                proxyRuntimeLabel = "Starting"
            }
        }

        GroupedSectionCard {
            Column(modifier = Modifier.fillMaxWidth()) {
                // Incoming file approval policy
                Column(
                    modifier = Modifier.padding(DsSpacing.cardPadding),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            Text(
                                text = "Incoming file approval",
                                style = DsType.titleSm,
                                color = c.textPrimary
                            )
                            Text(
                                text = if (autoAccept) {
                                    "Save incoming files automatically to $saveLocationLabel"
                                } else {
                                    "Ask before saving incoming files"
                                },
                                style = DsType.bodySm,
                                color = c.textSecondary
                            )
                        }
                    }
                    AnimatedSegmentedControl(
                        options = listOf(
                            SegmentOption(false, "Ask First"),
                            SegmentOption(true, "Auto-Accept")
                        ),
                        selectedValue = autoAccept,
                        onSelect = onRequestAutoAcceptChange
                    )
                }

                HorizontalDivider(
                    color = c.borderSeparator,
                    modifier = Modifier.padding(horizontal = DsSpacing.cardPadding)
                )

                // Mac Internet Sharing Proxy + explicit runtime status chip
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(DsSpacing.cardPadding),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Text(
                                text = "Mac Internet Sharing Proxy",
                                style = DsType.titleSm,
                                color = c.textPrimary
                            )
                            StatusChip(label = proxyRuntimeLabel, tone = proxyRuntimeTone)
                        }
                        LiquidGlassToggle(
                            checked = shareCellularInternet,
                            onCheckedChange = onToggleShareCellularInternet,
                            modifier = Modifier.semantics(mergeDescendants = true) {
                                contentDescription = "Share cellular internet"
                            },
                            animatorsEnabled = rememberPlatformAnimatorsEnabled()
                        )
                    }
                    Text(
                        text = if (shareCellularInternet && running && proxyActualPort > 0) {
                            "Embedded SOCKS5 + HTTP CONNECT proxy active on port $proxyActualPort for the connected 5 GHz Wi-Fi Direct Mac."
                        } else {
                            "Provides SOCKS5 and HTTP CONNECT using an OS-assigned port when the Mac connects over 5 GHz Wi-Fi Direct."
                        },
                        style = DsType.bodySm.copy(fontFeatureSettings = "tnum"),
                        color = c.textSecondary
                    )
                }

                HorizontalDivider(
                    color = c.borderSeparator,
                    thickness = DsSpacing.borderHairline,
                    modifier = Modifier.padding(horizontal = DsSpacing.cardPadding)
                )

                // Background P2P Service + Refresh / Logs actions
                Column(
                    modifier = Modifier.padding(DsSpacing.cardPadding),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Text(
                                text = "Background P2P Service",
                                style = DsType.titleSm,
                                color = c.textPrimary
                            )
                            Text(
                                text = p2pStatus,
                                style = DsType.bodySm.copy(fontFeatureSettings = "tnum"),
                                color = c.textSecondary
                            )
                        }
                        LiquidGlassToggle(
                            checked = running,
                            onCheckedChange = onToggleRunning,
                            modifier = Modifier.semantics(mergeDescendants = true) {
                                contentDescription = "Background P2P service"
                            },
                            animatorsEnabled = rememberPlatformAnimatorsEnabled()
                        )
                    }
                    if (endpoints.isNotEmpty()) {
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            endpoints.forEach { ep ->
                                Text(
                                    text = ep,
                                    style = DsType.bodySm.copy(fontFamily = FontFamily.Monospace),
                                    color = c.textTertiary
                                )
                            }
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        SecondaryButton(
                            text = "Refresh radio",
                            icon = QuickIconKind.REFRESH,
                            onClick = onRescanP2p,
                            modifier = Modifier.weight(1f)
                        )
                        SecondaryButton(
                            text = "Show logs",
                            icon = QuickIconKind.LOGS,
                            onClick = onOpenLogsDialog,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }

                HorizontalDivider(
                    color = c.borderSeparator,
                    modifier = Modifier.padding(horizontal = DsSpacing.cardPadding)
                )

                // Cloudflare Relay URL for WAN browser sharing
                SettingRow(
                    icon = QuickIconKind.LINK,
                    iconTint = c.iconAccent,
                    iconContainer = c.bgAccentSubtle,
                    title = "Cloudflare Relay (WAN Browser)",
                    summary = if (relayWorkerUrl.isBlank()) {
                        "Not configured (Same Wi-Fi browser links still work offline)"
                    } else {
                        relayWorkerUrl
                    },
                    onClick = onOpenRelayUrlDialog,
                    trailing = {
                        QuickVectorIcon(kind = QuickIconKind.CHEVRON_RIGHT, tint = c.textTertiary, size = 18.dp)
                    }
                )

                if (onToggleLocalSendInterop != null || onToggleQuickShareInterop != null) {
                    val interopAnimatorsEnabled = rememberPlatformAnimatorsEnabled()
                    if (onToggleLocalSendInterop != null) {
                        HorizontalDivider(
                            color = c.borderSeparator,
                            modifier = Modifier.padding(horizontal = DsSpacing.cardPadding)
                        )
                        SettingRow(
                            icon = QuickIconKind.SHARE,
                            iconTint = c.iconAccent,
                            iconContainer = c.bgAccentSubtle,
                            title = "LocalSend compatibility",
                            summary = "Discover and share with LocalSend v2 devices on Wi-Fi",
                            trailing = {
                                LiquidGlassToggle(
                                    checked = localSendInteropEnabled,
                                    onCheckedChange = onToggleLocalSendInterop,
                                    modifier = Modifier.semantics(mergeDescendants = true) {
                                        contentDescription = "LocalSend compatibility"
                                    },
                                    animatorsEnabled = interopAnimatorsEnabled
                                )
                            }
                        )
                    }
                    if (onUpdateIncomingLocalSendPin != null) {
                        HorizontalDivider(
                            color = c.borderSeparator,
                            modifier = Modifier.padding(horizontal = DsSpacing.cardPadding)
                        )
                        SettingRow(
                            icon = QuickIconKind.SHIELD,
                            iconTint = c.iconAccent,
                            iconContainer = c.bgAccentSubtle,
                            title = "LocalSend incoming PIN",
                            summary = if (incomingLocalSendPin.isBlank()) {
                                "Off · Anyone on Wi-Fi can request to send"
                            } else {
                                "PIN required (${incomingLocalSendPin.length} chars)"
                            },
                            onClick = {
                                localSendPinDraft = incomingLocalSendPin
                                showLocalSendPinDialog = true
                            },
                            trailing = {
                                Text(
                                    text = if (incomingLocalSendPin.isBlank()) "Set" else "Edit",
                                    style = DsType.labelMd.copy(fontWeight = FontWeight.SemiBold),
                                    color = c.textAccent,
                                    modifier = Modifier.padding(horizontal = 4.dp)
                                )
                            }
                        )
                    }
                    if (onToggleQuickShareInterop != null) {
                        HorizontalDivider(
                            color = c.borderSeparator,
                            modifier = Modifier.padding(horizontal = DsSpacing.cardPadding)
                        )
                        SettingRow(
                            icon = QuickIconKind.RECEIVE,
                            iconTint = c.textSuccess,
                            iconContainer = c.bgSuccessSubtle,
                            title = "Quick Share compatibility",
                            summary = "Discover and share with Android and Windows Quick Share. Tip: set phone to Everyone for 10 min.",
                            trailing = {
                                LiquidGlassToggle(
                                    checked = quickShareInteropEnabled,
                                    onCheckedChange = onToggleQuickShareInterop,
                                    modifier = Modifier.semantics(mergeDescendants = true) {
                                        contentDescription = "Quick Share compatibility"
                                    },
                                    animatorsEnabled = interopAnimatorsEnabled
                                )
                            }
                        )
                    }
                }

                if (onToggleAutoRelayToPinned != null) {
                    HorizontalDivider(
                        color = c.borderSeparator,
                        modifier = Modifier.padding(horizontal = DsSpacing.cardPadding)
                    )
                    SettingRow(
                        icon = QuickIconKind.SEND,
                        iconTint = c.iconAccent,
                        iconContainer = c.bgAccentSubtle,
                        title = "Auto-relay to pinned default",
                        summary = "Automatically forward incoming shares to your pinned default device when reachable",
                        trailing = {
                            LiquidGlassToggle(
                                checked = autoRelayToPinnedEnabled,
                                onCheckedChange = onToggleAutoRelayToPinned,
                                modifier = Modifier.semantics(mergeDescendants = true) {
                                    contentDescription = "Auto-relay to pinned default"
                                },
                                animatorsEnabled = rememberPlatformAnimatorsEnabled()
                            )
                        }
                    )
                }

                HorizontalDivider(
                    color = c.borderSeparator,
                    modifier = Modifier.padding(horizontal = DsSpacing.cardPadding)
                )

                // Paired Security (destructive reset gated by confirmation)
                SettingRow(
                    icon = QuickIconKind.SHIELD,
                    iconTint = c.textDanger,
                    iconContainer = c.bgErrorSubtle,
                    title = "Paired security",
                    summary = "Require verification code again for previously trusted peers",
                    onClick = onRequestResetTrustedDevices,
                    trailing = {
                        Text(
                            text = "Reset",
                            style = DsType.labelMd.copy(fontWeight = FontWeight.SemiBold),
                            color = c.textDanger,
                            modifier = Modifier.padding(horizontal = 4.dp)
                        )
                    }
                )
            }
        }
    }

    @Composable
    fun DeviceAndStorageSection() {
        GroupedSectionCard {
            SettingRow(
                icon = QuickIconKind.DEVICE_PHONE,
                iconTint = c.iconAccent,
                iconContainer = c.bgAccentSubtle,
                title = "Device name",
                summary = deviceName,
                onClick = onRenameDevice,
                trailing = {
                    QuickVectorIcon(kind = QuickIconKind.CHEVRON_RIGHT, tint = c.iconSubtle, size = 16.dp)
                }
            )
            HorizontalDivider(
                color = c.borderSeparator,
                modifier = Modifier.padding(horizontal = DsSpacing.cardPadding)
            )
            SettingRow(
                icon = QuickIconKind.FOLDER,
                iconTint = c.textSuccess,
                iconContainer = c.bgSuccessSubtle,
                title = "Save location",
                summary = saveLocationLabel,
                onClick = onOpenDownloads,
                trailing = {
                    Text(
                        text = "Open folder",
                        style = DsType.labelMd.copy(fontWeight = FontWeight.SemiBold),
                        color = c.textAccent
                    )
                }
            )
            HorizontalDivider(
                color = c.borderSeparator,
                modifier = Modifier.padding(horizontal = DsSpacing.cardPadding)
            )
            SettingRow(
                icon = QuickIconKind.TRASH,
                iconTint = c.textDanger,
                iconContainer = c.bgErrorSubtle,
                title = "Clear cache",
                summary = "Temporary staging, resume & update files · ${formatBytesShared(cacheSizeBytes)}",
                onClick = onClearCache,
                trailing = {
                    Text(
                        text = if (cacheSizeBytes > 0L) "Clear" else "Empty",
                        style = DsType.labelMd.copy(fontWeight = FontWeight.SemiBold),
                        color = if (cacheSizeBytes > 0L) c.textAccent else c.textTertiary
                    )
                }
            )
        }
    }

    @Composable
    fun AboutSection() {
        val animatorsEnabled = rememberPlatformAnimatorsEnabled()
        GroupedSectionCard {
            SettingRow(
                icon = QuickIconKind.SEND,
                iconTint = c.iconAccent,
                iconContainer = c.bgAccentSubtle,
                title = "GlideDrop",
                summary = "$platformSubtitle · v$appVersion",
                trailing = {
                    StatusChip(label = "v$appVersion", tone = StatusTone.NEUTRAL, showDot = false)
                }
            )
            HorizontalDivider(
                color = c.borderSeparator,
                modifier = Modifier.padding(horizontal = DsSpacing.cardPadding)
            )
            SettingRow(
                icon = QuickIconKind.REFRESH,
                iconTint = c.iconAccent,
                iconContainer = c.bgAccentSubtle,
                title = "Auto-check for updates",
                summary = "Check GitHub Releases automatically on launch",
                trailing = {
                    LiquidGlassToggle(
                        checked = updateState.autoCheckEnabled,
                        onCheckedChange = onToggleAutoCheckUpdates,
                        modifier = Modifier.semantics(mergeDescendants = true) {
                            contentDescription = "Auto-check for updates"
                        },
                        animatorsEnabled = animatorsEnabled
                    )
                }
            )
            HorizontalDivider(
                color = c.borderSeparator,
                modifier = Modifier.padding(horizontal = DsSpacing.cardPadding)
            )
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(DsSpacing.cardPadding),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    SecondaryButton(
                        text = if (updateState.checking) "Checking\u2026" else "Check updates",
                        icon = QuickIconKind.REFRESH,
                        enabled = !updateState.checking && updateState.downloadPercent == null && !updateState.verifying,
                        onClick = onCheckForUpdates,
                        modifier = Modifier.weight(1f)
                    )
                    if (updateState.availableUpdate != null) {
                        PrimaryButton(
                            text = if (updateState.readyToInstall) "Install Now" else "Update",
                            onClick = onOpenUpdateDialog
                        )
                    }
                }
                val noteText = updateState.errorMessage ?: updateState.statusMessage
                if (!noteText.isNullOrBlank()) {
                    Text(
                        text = noteText,
                        style = DsType.bodySm,
                        color = if (updateState.errorMessage != null) c.textDanger else c.textSecondary,
                        modifier = if (updateState.errorMessage != null) {
                            Modifier.semantics { liveRegion = LiveRegionMode.Polite }
                        } else {
                            Modifier
                        }
                    )
                }
            }
        }
    }

    if (isWide) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = horizPad, vertical = DsSpacing.space4),
            horizontalArrangement = Arrangement.spacedBy(DsSpacing.space6)
        ) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(DsSpacing.cardGap)
            ) {
                AppearanceSection()
                TransfersAndNetworkingSection()
            }
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(DsSpacing.cardGap)
            ) {
                DeviceAndStorageSection()
                AboutSection()
            }
        }
    } else {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                start = horizPad,
                end = horizPad,
                top = DsSpacing.space4,
                bottom = LocalScrollBottomInset.current
            ),
            verticalArrangement = Arrangement.spacedBy(DsSpacing.cardGap)
        ) {
            item { AppearanceSection() }
            item { TransfersAndNetworkingSection() }
            item { DeviceAndStorageSection() }
            item { AboutSection() }
        }
    }
}
