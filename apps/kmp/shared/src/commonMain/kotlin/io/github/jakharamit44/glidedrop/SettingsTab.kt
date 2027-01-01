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
import androidx.compose.foundation.layout.size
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
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kyant.backdrop.Backdrop
import com.kyant.backdrop.backdrops.emptyBackdrop
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberCombinedBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import com.kyant.shapes.Capsule
import ds.tokens.DsMotion
import ds.tokens.DsShapes
import ds.tokens.DsSpacing
import ds.tokens.DsType
import ds.tokens.tnum
import ds.tokens.LiquidGlassSlider
import ds.tokens.LiquidGlassSlidingTabs
import ds.tokens.LiquidGlassStyle
import ds.tokens.LiquidGlassToggle
import ds.tokens.LocalAnimatorsEnabled
import ds.tokens.LocalCardBackdrop
import ds.tokens.LocalDsColors
import ds.tokens.LocalIsDarkTheme
import ds.tokens.LocalLiquidGlassIntensity
import ds.tokens.LocalLiquidGlassStyle
import ds.tokens.LocalScrollBottomInset
import ds.tokens.LocalScrollTopInset
import ds.tokens.LocalSlidingTabAccentPass
import ds.tokens.LocalSlidingTabBadgeOverlayPass
import ds.tokens.LocalSlidingTabDeferBadgeToOverlay
import ds.tokens.normalizeLiquidGlassStyle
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
    glassStyle: String = "frosted",
    onSelectGlassStyle: (String) -> Unit = {},
    backgroundStyle: String = "minimal",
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
    val animatorsEnabled = LocalAnimatorsEnabled.current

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
                glassStyle = glassStyle,
                backgroundStyle = backgroundStyle,
                animatorsEnabled = animatorsEnabled,
                onRenameDevice = onRenameDevice,
                onSelectThemeMode = onSelectThemeMode,
                onGlassIntensityChange = onGlassIntensityChange,
                onSelectGlassStyle = onSelectGlassStyle,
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

    val isCrystal = LocalLiquidGlassStyle.current == LiquidGlassStyle.CRYSTAL
    val useCrystalContentRefraction = isCrystal && LocalLiquidGlassIntensity.current.coerceIn(0f, 1f) > 0.02f
    val settingsContentBackdrop = rememberLayerBackdrop()
    val cardBackdrop = LocalCardBackdrop.current ?: emptyBackdrop()
    val settingsChromeBackdrop = rememberCombinedBackdrop(cardBackdrop, settingsContentBackdrop)
    val topBarClearance = if (isWide) 58.dp else 68.dp

    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(top = LocalScrollTopInset.current)
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .then(
                    if (useCrystalContentRefraction) {
                        Modifier.layerBackdrop(settingsContentBackdrop)
                    } else {
                        Modifier
                    }
                ),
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
                            top = topBarClearance + DsSpacing.space2,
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
                        top = topBarClearance + DsSpacing.space2,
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

        SettingsSubTabBar(
            selectedTab = selectedTab,
            hasUpdateAvailable = updateState.availableUpdate != null,
            horizontalPadding = horizPad,
            isWide = isWide,
            recessed = !useCrystalContentRefraction,
            backdrop = if (useCrystalContentRefraction) settingsChromeBackdrop else cardBackdrop,
            onSelectTab = { selectedTabName = it.name },
            modifier = Modifier.align(Alignment.TopCenter)
        )
    }
}

@Composable
private fun SettingsSubTabBar(
    selectedTab: SettingsSubTab,
    hasUpdateAvailable: Boolean,
    horizontalPadding: Dp,
    isWide: Boolean,
    recessed: Boolean,
    backdrop: Backdrop,
    onSelectTab: (SettingsSubTab) -> Unit,
    modifier: Modifier = Modifier
) {
    val c = LocalDsColors.current
    val isDark = LocalIsDarkTheme.current
    val animatorsEnabled = LocalAnimatorsEnabled.current
    val tabs = SettingsSubTab.entries
    val selectedIdx = tabs.indexOf(selectedTab).coerceAtLeast(0)
    val accentColor = if (isDark) Color.White else c.textAccent
    val containerColor = c.glassChromeSurface.copy(alpha = if (isDark) 0.72f else 0.78f)

    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(
                start = horizontalPadding,
                end = horizontalPadding,
                top = DsSpacing.space3,
                bottom = DsSpacing.space2
            ),
        contentAlignment = Alignment.Center
    ) {
        LiquidGlassSlidingTabs(
            selectedIndex = selectedIdx,
            itemCount = tabs.size,
            onSelectIndex = { idx -> tabs.getOrNull(idx)?.let(onSelectTab) },
            barHeight = if (isWide) 46.dp else 56.dp,
            lensHeight = if (isWide) 38.dp else 48.dp,
            innerPadding = 4.dp,
            accentColor = accentColor,
            containerColor = containerColor,
            animatorsEnabled = animatorsEnabled,
            recessed = recessed,
            backdrop = backdrop,
            modifier = Modifier
                .fillMaxWidth()
                .then(if (isWide) Modifier.widthIn(max = 820.dp) else Modifier)
                .selectableGroup()
        ) {
            val isAccentPass = LocalSlidingTabAccentPass.current
            val deferBadgeToOverlay = LocalSlidingTabDeferBadgeToOverlay.current
            val isBadgeOverlayPass = LocalSlidingTabBadgeOverlayPass.current

            tabs.forEach { tab ->
                val isSelected = tab == selectedTab
                val contentAlpha = if (isBadgeOverlayPass) 0f else 1f
                val showUpdateBadge = tab == SettingsSubTab.ABOUT && hasUpdateAvailable &&
                    !isAccentPass && (!deferBadgeToOverlay || isBadgeOverlayPass)
                val showBadgeSemantics = tab == SettingsSubTab.ABOUT && hasUpdateAvailable && !isAccentPass && !isBadgeOverlayPass
                val contentColor = if (isSelected) accentColor else c.textSecondary
                val semMod = if (isAccentPass || isBadgeOverlayPass) Modifier else Modifier.semantics { this.selected = isSelected }
                val tapMod = if (isAccentPass || isBadgeOverlayPass) Modifier else Modifier.clickable(
                    interactionSource = null,
                    indication = null,
                    role = Role.Tab
                ) { onSelectTab(tab) }

                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = if (isWide) 38.dp else 48.dp)
                        .clip(Capsule())
                        .then(semMod)
                        .then(tapMod)
                        .padding(horizontal = if (isWide) 8.dp else 2.dp, vertical = 4.dp)
                ) {
                    if (isWide) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                modifier = Modifier.alpha(contentAlpha)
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
                            }
                            if (showUpdateBadge || showBadgeSemantics) {
                                Surface(
                                    color = c.bgActionPrimary,
                                    shape = CircleShape,
                                    border = androidx.compose.foundation.BorderStroke(1.5.dp, c.scrimBadgeRing),
                                    modifier = Modifier
                                        .alpha(if (showUpdateBadge) 1f else 0f)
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
                                                fontSize = 11.sp,
                                                lineHeight = 13.sp,
                                                fontWeight = FontWeight.Bold
                                            ),
                                            color = c.textOnAction,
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
                                Box(modifier = Modifier.alpha(contentAlpha)) {
                                    QuickVectorIcon(
                                        kind = tab.icon,
                                        tint = contentColor,
                                        size = 17.dp,
                                        filled = isSelected
                                    )
                                }
                                if (showUpdateBadge || showBadgeSemantics) {
                                    Surface(
                                        color = c.bgActionPrimary,
                                        shape = CircleShape,
                                        border = androidx.compose.foundation.BorderStroke(1.5.dp, c.scrimBadgeRing),
                                        modifier = Modifier
                                            .alpha(if (showUpdateBadge) 1f else 0f)
                                            .defaultMinSize(minWidth = 9.dp, minHeight = 9.dp)
                                            .semantics { contentDescription = "Update available" }
                                    ) {}
                                }
                            }
                            Text(
                                text = tab.label,
                                style = DsType.labelSm.copy(
                                    fontSize = 11.sp,
                                    lineHeight = 13.sp,
                                    fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium
                                ),
                                color = contentColor,
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.alpha(contentAlpha)
                            )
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
    glassStyle: String,
    backgroundStyle: String,
    animatorsEnabled: Boolean,
    onRenameDevice: () -> Unit,
    onSelectThemeMode: (String) -> Unit,
    onGlassIntensityChange: (Float) -> Unit,
    onSelectGlassStyle: (String) -> Unit,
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

                AnimatedSegmentedControl(
                    options = listOf(
                        SegmentOption(0f, "Off"),
                        SegmentOption(0.75f, "Balanced"),
                        SegmentOption(1f, "Max")
                    ),
                    selectedValue = when {
                        glassPct <= 2 -> 0f
                        glassPct >= 95 -> 1f
                        else -> 0.75f
                    },
                    onSelect = onGlassIntensityChange
                )

                Text(
                    text = "Glass Style",
                    style = DsType.titleSm,
                    color = c.textPrimary
                )

                AnimatedSegmentedControl(
                    options = listOf(
                        SegmentOption("frosted", "Frosted"),
                        SegmentOption("crystal", "Crystal")
                    ),
                    selectedValue = normalizeLiquidGlassStyle(glassStyle),
                    onSelect = { next ->
                        onSelectGlassStyle(next)
                        if (next == "crystal" && clampedGlass <= 0.02f) {
                            onGlassIntensityChange(0.75f)
                        }
                    }
                )

                Text(
                    text = "Frosted balances readability; Crystal uses clear droplet refraction with prismatic edges.",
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
                        "ribbons", "waves" -> "ribbons"
                        else -> "minimal"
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
    val proxyRuntimeLabel = when {
        !shareCellularInternet -> "Stopped"
        !running -> "Paused"
        proxyActualPort > 0 -> "Running · port $proxyActualPort"
        else -> "Starting"
    }

    Column(verticalArrangement = Arrangement.spacedBy(DsSpacing.cardGap)) {
        GroupedSectionCard {
            SettingRow(
                icon = QuickIconKind.RECEIVE,
                iconTint = c.iconAccent,
                iconContainer = c.bgAccentSubtle,
                title = "Background P2P Service",
                summary = if (endpoints.isNotEmpty()) "$p2pStatus\n${endpoints.joinToString(" · ")}" else p2pStatus,
                onClick = { onToggleRunning(!running) },
                trailing = {
                    LiquidGlassToggle(
                        checked = running,
                        onCheckedChange = onToggleRunning,
                        modifier = Modifier.semantics(mergeDescendants = true) {
                            contentDescription = "Background P2P service"
                        },
                        animatorsEnabled = animatorsEnabled
                    )
                }
            )

            if (onToggleLocalSendInterop != null) {
                HorizontalDivider(
                    color = c.borderSeparator,
                    thickness = DsSpacing.borderHairline,
                    modifier = Modifier.padding(horizontal = DsSpacing.cardPadding)
                )
                SettingRow(
                    icon = QuickIconKind.SHARE,
                    iconTint = c.iconAccent,
                    iconContainer = c.bgAccentSubtle,
                    title = "LocalSend compatibility",
                    summary = "Discover and share with LocalSend v2 devices on Wi-Fi",
                    onClick = { onToggleLocalSendInterop(!localSendInteropEnabled) },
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
                    thickness = DsSpacing.borderHairline,
                    modifier = Modifier.padding(horizontal = DsSpacing.cardPadding)
                )
                SettingRow(
                    icon = QuickIconKind.RECEIVE,
                    iconTint = c.iconSuccess,
                    iconContainer = c.bgSuccessSubtle,
                    title = "Quick Share compatibility",
                    summary = "Android & Windows Quick Share (set Everyone for 10 min)",
                    onClick = { onToggleQuickShareInterop(!quickShareInteropEnabled) },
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
                    thickness = DsSpacing.borderHairline,
                    modifier = Modifier.padding(horizontal = DsSpacing.cardPadding)
                )
                SettingRow(
                    icon = QuickIconKind.SEND,
                    iconTint = c.iconAccent,
                    iconContainer = c.bgAccentSubtle,
                    title = "Auto-relay to pinned default",
                    summary = "Forward incoming shares to your pinned device",
                    onClick = { onToggleAutoRelayToPinned(!autoRelayToPinnedEnabled) },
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
                    QuickVectorIcon(kind = QuickIconKind.CHEVRON_RIGHT, tint = c.iconSubtle, size = 16.dp)
                }
            )

            HorizontalDivider(
                color = c.borderSeparator,
                thickness = DsSpacing.borderHairline,
                modifier = Modifier.padding(horizontal = DsSpacing.cardPadding)
            )

            SettingRow(
                icon = QuickIconKind.WIFI_PROXY,
                iconTint = c.iconAccent,
                iconContainer = c.bgAccentSubtle,
                title = "Mac Internet Sharing Proxy",
                summary = if (shareCellularInternet && running && proxyActualPort > 0) {
                    "$proxyRuntimeLabel · SOCKS5 + HTTP CONNECT active over 5 GHz Wi-Fi Direct."
                } else {
                    "$proxyRuntimeLabel · SOCKS5 & HTTP CONNECT via OS-assigned port over Wi-Fi Direct."
                },
                onClick = { onToggleShareCellularInternet(!shareCellularInternet) },
                trailing = {
                    LiquidGlassToggle(
                        checked = shareCellularInternet,
                        onCheckedChange = onToggleShareCellularInternet,
                        modifier = Modifier.semantics(mergeDescendants = true) {
                            contentDescription = "Share cellular internet"
                        },
                        animatorsEnabled = animatorsEnabled
                    )
                }
            )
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
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(DsSpacing.space3)
            ) {
                Surface(
                    color = c.bgAccentSubtle,
                    shape = DsShapes.control,
                    border = androidx.compose.foundation.BorderStroke(DsSpacing.borderHairline, c.borderSubtle),
                    modifier = Modifier.size(36.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        QuickVectorIcon(kind = QuickIconKind.SHIELD, tint = c.iconAccent, size = 17.dp)
                    }
                }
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
                thickness = DsSpacing.borderHairline,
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
                summaryStyle = DsType.bodySm.tnum(),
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
            thickness = DsSpacing.borderHairline,
            modifier = Modifier.padding(horizontal = DsSpacing.cardPadding)
        )

        SettingRow(
            icon = QuickIconKind.SHIELD,
            iconTint = c.iconDanger,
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
                iconTint = c.iconSuccess,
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
                thickness = DsSpacing.borderHairline,
                modifier = Modifier.padding(horizontal = DsSpacing.cardPadding)
            )
            SettingRow(
                icon = QuickIconKind.TRASH,
                iconTint = c.iconDanger,
                iconContainer = c.bgErrorSubtle,
                title = "Clear cache",
                summary = "Temporary staging, resume & update files · ${formatBytesShared(cacheSizeBytes)}",
                onClick = if (cacheSizeBytes > 0L) onClearCache else null,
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
                        style = DsType.bodySm.tnum(),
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
            summary = platformSubtitle,
            trailing = {
                StatusChip(label = "v$appVersion", tone = StatusTone.NEUTRAL, showDot = false)
            }
        )
        HorizontalDivider(
            color = c.borderSeparator,
            thickness = DsSpacing.borderHairline,
            modifier = Modifier.padding(horizontal = DsSpacing.cardPadding)
        )
        SettingRow(
            icon = QuickIconKind.REFRESH,
            iconTint = c.iconAccent,
            iconContainer = c.bgAccentSubtle,
            title = "Auto-check for updates",
            summary = "Check GitHub Releases automatically on launch",
            onClick = { onToggleAutoCheckUpdates(!updateState.autoCheckEnabled) },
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
            thickness = DsSpacing.borderHairline,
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
