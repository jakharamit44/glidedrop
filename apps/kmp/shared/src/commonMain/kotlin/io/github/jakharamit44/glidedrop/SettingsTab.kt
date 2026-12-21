package io.github.jakharamit44.glidedrop

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kyant.shapes.Capsule
import ds.tokens.DsMotion
import ds.tokens.DsShapes
import ds.tokens.DsSpacing
import ds.tokens.DsType
import ds.tokens.LiquidGlassSlider
import ds.tokens.LiquidGlassToggle
import ds.tokens.LocalDsColors
import ds.tokens.LocalScrollBottomInset
import kotlin.math.roundToInt

enum class SettingsSubTab(val label: String, val icon: QuickIconKind) {
    GENERAL("General", QuickIconKind.SETTINGS),
    SHARING("Sharing", QuickIconKind.SHARE),
    SECURITY("Security", QuickIconKind.SHIELD),
    STORAGE("Storage", QuickIconKind.FOLDER),
    ABOUT("About", QuickIconKind.INFO)
}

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
    onToggleAutoRelayToPinned: ((Boolean) -> Unit)? = null,
    initialSubTab: SettingsSubTab = SettingsSubTab.GENERAL
) {
    val c = LocalDsColors.current
    val isWide = windowClass == GlideWindowClass.EXPANDED
    val horizPad = if (isWide) DsSpacing.screenHorizontalWide else DsSpacing.screenHorizontalCompact
    val animatorsEnabled = rememberPlatformAnimatorsEnabled()

    var selectedTabName by rememberSaveable(initialSubTab) { mutableStateOf(initialSubTab.name) }
    val selectedTab = remember(selectedTabName) {
        SettingsSubTab.entries.firstOrNull { it.name == selectedTabName } ?: initialSubTab
    }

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
    fun RenderSettingsPanel(tab: SettingsSubTab) {
        when (tab) {
            SettingsSubTab.GENERAL -> GeneralSettingsPanel(
                deviceName = deviceName,
                themeMode = themeMode,
                glassIntensity = glassIntensity,
                backgroundStyle = backgroundStyle,
                animatorsEnabled = animatorsEnabled,
                onRenameDevice = onRenameDevice,
                onSelectThemeMode = onSelectThemeMode,
                onGlassIntensityChange = onGlassIntensityChange,
                onSelectBackgroundStyle = onSelectBackgroundStyle
            )
            SettingsSubTab.SHARING -> SharingSettingsPanel(
                running = running,
                shareCellularInternet = shareCellularInternet,
                proxyActualPort = proxyActualPort,
                p2pStatus = p2pStatus,
                endpoints = endpoints,
                relayWorkerUrl = relayWorkerUrl,
                localSendInteropEnabled = localSendInteropEnabled,
                quickShareInteropEnabled = quickShareInteropEnabled,
                autoRelayToPinnedEnabled = autoRelayToPinnedEnabled,
                animatorsEnabled = animatorsEnabled,
                onToggleRunning = onToggleRunning,
                onToggleShareCellularInternet = onToggleShareCellularInternet,
                onOpenRelayUrlDialog = onOpenRelayUrlDialog,
                onToggleLocalSendInterop = onToggleLocalSendInterop,
                onToggleQuickShareInterop = onToggleQuickShareInterop,
                onToggleAutoRelayToPinned = onToggleAutoRelayToPinned
            )
            SettingsSubTab.SECURITY -> SecuritySettingsPanel(
                autoAccept = autoAccept,
                saveLocationLabel = saveLocationLabel,
                incomingLocalSendPin = incomingLocalSendPin,
                onRequestAutoAcceptChange = onRequestAutoAcceptChange,
                onOpenLocalSendPinDialog = if (onUpdateIncomingLocalSendPin != null) {
                    {
                        localSendPinDraft = incomingLocalSendPin
                        showLocalSendPinDialog = true
                    }
                } else {
                    null
                },
                onRequestResetTrustedDevices = onRequestResetTrustedDevices
            )
            SettingsSubTab.STORAGE -> StorageSettingsPanel(
                saveLocationLabel = saveLocationLabel,
                cacheSizeBytes = cacheSizeBytes,
                p2pStatus = p2pStatus,
                onOpenDownloads = onOpenDownloads,
                onClearCache = onClearCache,
                onRescanP2p = onRescanP2p,
                onOpenLogsDialog = onOpenLogsDialog
            )
            SettingsSubTab.ABOUT -> AboutSettingsPanel(
                platformSubtitle = platformSubtitle,
                appVersion = appVersion,
                updateState = updateState,
                animatorsEnabled = animatorsEnabled,
                onToggleAutoCheckUpdates = onToggleAutoCheckUpdates,
                onCheckForUpdates = onCheckForUpdates,
                onOpenUpdateDialog = onOpenUpdateDialog
            )
        }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        SettingsSubTabBar(
            selectedTab = selectedTab,
            hasUpdateAvailable = updateState.availableUpdate != null,
            horizontalPadding = horizPad,
            isWide = isWide,
            onSelectTab = { selectedTabName = it.name }
        )

        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            contentAlignment = Alignment.TopCenter
        ) {
            val contentModifier = if (isWide) {
                Modifier.fillMaxSize().widthIn(max = 820.dp)
            } else {
                Modifier.fillMaxSize()
            }

            if (animatorsEnabled) {
                AnimatedContent(
                    targetState = selectedTab,
                    transitionSpec = {
                        (fadeIn(tween(DsMotion.DurationDefaultMs, easing = DsMotion.EaseOut)) +
                            slideInVertically(tween(DsMotion.DurationDefaultMs, easing = DsMotion.EaseOut)) { it / 24 })
                            .togetherWith(fadeOut(tween(DsMotion.DurationExitMs, easing = DsMotion.EaseExit)))
                    },
                    modifier = contentModifier,
                    label = "settingsSubTabContent"
                ) { tab ->
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(
                            start = horizPad,
                            end = horizPad,
                            top = DsSpacing.space2,
                            bottom = LocalScrollBottomInset.current
                        ),
                        verticalArrangement = Arrangement.spacedBy(DsSpacing.cardGap)
                    ) {
                        item(key = tab.name) {
                            RenderSettingsPanel(tab)
                        }
                    }
                }
            } else {
                LazyColumn(
                    modifier = contentModifier,
                    contentPadding = PaddingValues(
                        start = horizPad,
                        end = horizPad,
                        top = DsSpacing.space2,
                        bottom = LocalScrollBottomInset.current
                    ),
                    verticalArrangement = Arrangement.spacedBy(DsSpacing.cardGap)
                ) {
                    item(key = selectedTab.name) {
                        RenderSettingsPanel(selectedTab)
                    }
                }
            }
        }
    }
}

@Composable
private fun SettingsSubTabBar(
    selectedTab: SettingsSubTab,
    hasUpdateAvailable: Boolean,
    horizontalPadding: Dp,
    isWide: Boolean,
    onSelectTab: (SettingsSubTab) -> Unit
) {
    val c = LocalDsColors.current
    val tabs = SettingsSubTab.entries
    val isLtr = LocalLayoutDirection.current == LayoutDirection.Ltr
    val focusRequesters = remember { List(tabs.size) { FocusRequester() } }
    val barShape = if (isWide) Capsule() else DsShapes.card
    val itemShape = if (isWide) Capsule() else DsShapes.control

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(
                start = horizontalPadding,
                end = horizontalPadding,
                top = DsSpacing.space3,
                bottom = DsSpacing.space2
            ),
        contentAlignment = Alignment.Center
    ) {
        Surface(
            color = c.surfaceNav.copy(alpha = 0.86f),
            shape = barShape,
            border = androidx.compose.foundation.BorderStroke(
                width = DsSpacing.borderHairline,
                color = c.borderSubtle
            ),
            modifier = Modifier
                .fillMaxWidth()
                .then(if (isWide) Modifier.widthIn(max = 820.dp) else Modifier)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(4.dp)
                    .selectableGroup(),
                horizontalArrangement = Arrangement.spacedBy(2.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                tabs.forEachIndexed { index, tab ->
                    val isSelected = tab == selectedTab
                    var isFocused by remember(tab) { mutableStateOf(false) }
                    val showUpdateBadge = tab == SettingsSubTab.ABOUT && hasUpdateAvailable
                    val contentColor = if (isSelected) c.textOnAction else c.textSecondary

                    val tabClickModifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = if (isWide) 42.dp else 52.dp)
                        .border(
                            width = 2.dp,
                            color = if (isFocused) c.borderAccent else Color.Transparent,
                            shape = itemShape
                        )
                        .padding(if (isFocused) 2.dp else 0.dp)
                        .focusRequester(focusRequesters[index])
                        .onFocusChanged { isFocused = it.isFocused }
                        .onKeyEvent { event ->
                            if (event.type != KeyEventType.KeyDown) return@onKeyEvent false
                            val step = if (isLtr) 1 else -1
                            val count = tabs.size
                            val targetIdx = when (event.key) {
                                Key.DirectionRight -> (index + step + count) % count
                                Key.DirectionLeft -> (index - step + count) % count
                                Key.MoveHome -> 0
                                Key.MoveEnd -> count - 1
                                else -> return@onKeyEvent false
                            }
                            onSelectTab(tabs[targetIdx])
                            runCatching { focusRequesters[targetIdx].requestFocus() }
                            true
                        }
                        .semantics { this.selected = isSelected }

                    Surface(
                        color = if (isSelected) c.bgActionPrimary else Color.Transparent,
                        shape = itemShape,
                        shadowElevation = if (isSelected) 2.dp else 0.dp,
                        modifier = tabClickModifier
                            .clip(itemShape)
                            .clickable(role = Role.Tab) { onSelectTab(tab) }
                    ) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier.padding(
                                if (isWide) {
                                    PaddingValues(horizontal = 10.dp, vertical = 9.dp)
                                } else {
                                    PaddingValues(horizontal = 2.dp, vertical = 6.dp)
                                }
                            )
                        ) {
                        if (isWide) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                QuickVectorIcon(
                                    kind = tab.icon,
                                    tint = contentColor,
                                    size = 16.dp,
                                    filled = isSelected
                                )
                                Text(
                                    text = tab.label,
                                    style = DsType.labelLg.copy(
                                        fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium
                                    ),
                                    color = contentColor,
                                    maxLines = 1,
                                    softWrap = false,
                                    overflow = TextOverflow.Ellipsis
                                )
                                if (showUpdateBadge) {
                                    Surface(
                                        color = if (isSelected) c.textOnAction else c.bgActionPrimary,
                                        shape = CircleShape,
                                        modifier = Modifier
                                            .defaultMinSize(minWidth = 18.dp, minHeight = 18.dp)
                                            .semantics { contentDescription = "Update available" }
                                    ) {
                                        Box(
                                            contentAlignment = Alignment.Center,
                                            modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp)
                                        ) {
                                            Text(
                                                text = "New",
                                                style = DsType.labelSm.copy(
                                                    fontSize = 10.sp,
                                                    lineHeight = 12.sp,
                                                    fontWeight = FontWeight.Bold
                                                ),
                                                color = if (isSelected) c.bgActionPrimary else c.textOnAction,
                                                maxLines = 1
                                            )
                                        }
                                    }
                                }
                            }
                        } else {
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(3.dp)
                            ) {
                                Box(contentAlignment = Alignment.TopEnd) {
                                    QuickVectorIcon(
                                        kind = tab.icon,
                                        tint = if (isSelected) c.textOnAction else c.iconSubtle,
                                        size = 17.dp,
                                        filled = isSelected
                                    )
                                    if (showUpdateBadge) {
                                        Surface(
                                            color = if (isSelected) c.textOnAction else c.bgActionPrimary,
                                            shape = CircleShape,
                                            modifier = Modifier
                                                .defaultMinSize(minWidth = 7.dp, minHeight = 7.dp)
                                                .semantics { contentDescription = "Update available" }
                                        ) {}
                                    }
                                }
                                Text(
                                    text = tab.label,
                                    style = DsType.labelSm.copy(
                                        fontSize = 10.5.sp,
                                        lineHeight = 12.sp,
                                        fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium
                                    ),
                                    color = contentColor,
                                    maxLines = 1,
                                    softWrap = false,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun GeneralSettingsPanel(
    deviceName: String,
    themeMode: String,
    glassIntensity: Float,
    backgroundStyle: String,
    animatorsEnabled: Boolean,
    onRenameDevice: () -> Unit,
    onSelectThemeMode: (String) -> Unit,
    onGlassIntensityChange: (Float) -> Unit,
    onSelectBackgroundStyle: (String) -> Unit
) {
    val c = LocalDsColors.current
    val clampedGlass = glassIntensity.coerceIn(0f, 1f)
    val glassPct = (clampedGlass * 100f).roundToInt().coerceIn(0, 100)
    val glassLabel = when {
        glassPct <= 2 -> "Off"
        glassPct < 45 -> "Subtle · $glassPct%"
        glassPct < 85 -> "Balanced · $glassPct%"
        else -> "Maximum · $glassPct%"
    }

    Column(verticalArrangement = Arrangement.spacedBy(DsSpacing.cardGap)) {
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
        }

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
                    contentDescription = "Liquid Glass intensity",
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
}

@Composable
private fun SharingSettingsPanel(
    running: Boolean,
    shareCellularInternet: Boolean,
    proxyActualPort: Int,
    p2pStatus: String,
    endpoints: List<String>,
    relayWorkerUrl: String,
    localSendInteropEnabled: Boolean,
    quickShareInteropEnabled: Boolean,
    autoRelayToPinnedEnabled: Boolean,
    animatorsEnabled: Boolean,
    onToggleRunning: (Boolean) -> Unit,
    onToggleShareCellularInternet: (Boolean) -> Unit,
    onOpenRelayUrlDialog: () -> Unit,
    onToggleLocalSendInterop: ((Boolean) -> Unit)?,
    onToggleQuickShareInterop: ((Boolean) -> Unit)?,
    onToggleAutoRelayToPinned: ((Boolean) -> Unit)?
) {
    val c = LocalDsColors.current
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

    Column(verticalArrangement = Arrangement.spacedBy(DsSpacing.cardGap)) {
        GroupedSectionCard {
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
                        animatorsEnabled = animatorsEnabled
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
            }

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
                            animatorsEnabled = animatorsEnabled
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
                    summary = "Android & Windows Quick Share (set Everyone for 10 min)",
                    trailing = {
                        LiquidGlassToggle(
                            checked = quickShareInteropEnabled,
                            onCheckedChange = onToggleQuickShareInterop,
                            modifier = Modifier.semantics(mergeDescendants = true) {
                                contentDescription = "Quick Share compatibility"
                            },
                            animatorsEnabled = animatorsEnabled
                        )
                    }
                )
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
                    summary = "Forward incoming shares to your pinned device",
                    trailing = {
                        LiquidGlassToggle(
                            checked = autoRelayToPinnedEnabled,
                            onCheckedChange = onToggleAutoRelayToPinned,
                            modifier = Modifier.semantics(mergeDescendants = true) {
                                contentDescription = "Auto-relay to pinned default"
                            },
                            animatorsEnabled = animatorsEnabled
                        )
                    }
                )
            }
        }

        GroupedSectionCard {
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

            HorizontalDivider(
                color = c.borderSeparator,
                thickness = DsSpacing.borderHairline,
                modifier = Modifier.padding(horizontal = DsSpacing.cardPadding)
            )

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
                        animatorsEnabled = animatorsEnabled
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
        }
    }
}

@Composable
private fun SecuritySettingsPanel(
    autoAccept: Boolean,
    saveLocationLabel: String,
    incomingLocalSendPin: String,
    onRequestAutoAcceptChange: (Boolean) -> Unit,
    onOpenLocalSendPinDialog: (() -> Unit)?,
    onRequestResetTrustedDevices: () -> Unit
) {
    val c = LocalDsColors.current

    GroupedSectionCard {
        Column(
            modifier = Modifier.padding(DsSpacing.cardPadding),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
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
            AnimatedSegmentedControl(
                options = listOf(
                    SegmentOption(false, "Ask First"),
                    SegmentOption(true, "Auto-Accept")
                ),
                selectedValue = autoAccept,
                onSelect = onRequestAutoAcceptChange
            )
        }

        if (onOpenLocalSendPinDialog != null) {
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
                onClick = onOpenLocalSendPinDialog,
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

        HorizontalDivider(
            color = c.borderSeparator,
            modifier = Modifier.padding(horizontal = DsSpacing.cardPadding)
        )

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

@Composable
private fun StorageSettingsPanel(
    saveLocationLabel: String,
    cacheSizeBytes: Long,
    p2pStatus: String,
    onOpenDownloads: () -> Unit,
    onClearCache: () -> Unit,
    onRescanP2p: () -> Unit,
    onOpenLogsDialog: () -> Unit
) {
    val c = LocalDsColors.current

    Column(verticalArrangement = Arrangement.spacedBy(DsSpacing.cardGap)) {
        GroupedSectionCard {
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

        GroupedSectionCard {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(DsSpacing.cardPadding),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = "Diagnostics",
                        style = DsType.titleSm,
                        color = c.textPrimary
                    )
                    Text(
                        text = p2pStatus,
                        style = DsType.bodySm.copy(fontFeatureSettings = "tnum"),
                        color = c.textSecondary
                    )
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
        }
    }
}

@Composable
private fun AboutSettingsPanel(
    platformSubtitle: String,
    appVersion: String,
    updateState: SharedAppUpdateUiState,
    animatorsEnabled: Boolean,
    onToggleAutoCheckUpdates: (Boolean) -> Unit,
    onCheckForUpdates: () -> Unit,
    onOpenUpdateDialog: () -> Unit
) {
    val c = LocalDsColors.current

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
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
                )
            }
        }
    }
}
