package io.github.jakharamit44.glidedrop

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import ds.tokens.DsMotion
import ds.tokens.DsShapes
import ds.tokens.DsSpacing
import ds.tokens.DsType
import ds.tokens.LocalDsColors
import ds.tokens.LocalIsDarkTheme
import ds.tokens.LocalScrollBottomInset
import ds.tokens.LocalScrollTopInset
import ds.tokens.liquidGlassCard

@Composable
fun SendHomeTab(
    deviceName: String,
    running: Boolean,
    windowClass: GlideWindowClass,
    stagedItems: List<SharedStagedItem>,
    peers: List<GlideDropPeer>,
    selectedPeerId: String?,
    transferActive: Boolean,
    storageState: StorageState,
    recentSent: List<ReceivedItem>,
    onRenameDeviceClick: () -> Unit,
    onSelectPeer: (String) -> Unit,
    onRemoveStaged: (SharedStagedItem) -> Unit,
    onClearStaged: () -> Unit,
    onSendStaged: () -> Unit,
    onSendToPeer: (String) -> Unit,
    onOpenDestinationPicker: () -> Unit,
    onPickImages: () -> Unit,
    onPickVideos: () -> Unit,
    onPickDocs: () -> Unit,
    onPickAudio: () -> Unit,
    onStageLinkOrText: () -> Unit,
    onPickAnyFiles: () -> Unit,
    onPickFolder: () -> Unit = {},
    onShareViaBrowser: () -> Unit = {},
    onSwitchToHistory: () -> Unit,
    onCanOpenOrShareHistoryItem: (ReceivedItem) -> Boolean,
    onOpenRecentSent: (ReceivedItem) -> Unit,
    onRescan: () -> Unit,
    pinnedPeerId: String? = null,
    onTogglePinPeer: ((String) -> Unit)? = null,
    onStageClipboard: (() -> Unit)? = null,
    onOpenFilesExplorer: (() -> Unit)? = null
) {
    val c = LocalDsColors.current
    val isDark = LocalIsDarkTheme.current
    val animatorsEnabled = rememberPlatformAnimatorsEnabled()
    val activePeer = peers.firstOrNull { it.id == selectedPeerId }
        ?: pinnedPeerId?.let { pid -> peers.firstOrNull { it.id == pid } }
        ?: if (peers.size == 1) peers.firstOrNull() else null
    val isWide = windowClass == GlideWindowClass.EXPANDED
    val horizPad = if (isWide) DsSpacing.screenHorizontalWide else DsSpacing.screenHorizontalCompact

    @Composable
    fun SendCategoriesSection() {
        Column(verticalArrangement = Arrangement.spacedBy(DsSpacing.space2)) {
            SectionHeader(
                title = "Send something",
                actionLabel = if (onStageClipboard != null) "Paste" else null,
                onActionClick = onStageClipboard
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(DsSpacing.space2)
            ) {
                CategoryTile(
                    label = "Images",
                    badgeBg = c.catBlue,
                    badgeIconTint = c.iconOnCategory,
                    icon = QuickIconKind.IMAGE,
                    onClick = onPickImages,
                    modifier = Modifier.weight(1f)
                )
                CategoryTile(
                    label = "Videos",
                    badgeBg = c.catPink,
                    badgeIconTint = c.iconOnCategory,
                    icon = QuickIconKind.VIDEO,
                    onClick = onPickVideos,
                    modifier = Modifier.weight(1f)
                )
                CategoryTile(
                    label = "Documents",
                    badgeBg = c.catGreen,
                    badgeIconTint = c.iconOnCategory,
                    icon = QuickIconKind.DOC,
                    onClick = onPickDocs,
                    modifier = Modifier.weight(1f)
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(DsSpacing.space2)
            ) {
                CategoryTile(
                    label = "Music",
                    badgeBg = c.catAmber,
                    badgeIconTint = c.iconOnCategory,
                    icon = QuickIconKind.AUDIO,
                    onClick = onPickAudio,
                    modifier = Modifier.weight(1f)
                )
                CategoryTile(
                    label = "Link / Note",
                    badgeBg = c.catIndigo,
                    badgeIconTint = c.iconOnCategory,
                    icon = QuickIconKind.LINK,
                    onClick = onStageLinkOrText,
                    modifier = Modifier.weight(1f)
                )
                CategoryTile(
                    label = "Files",
                    badgeBg = c.catTeal,
                    badgeIconTint = c.iconOnCategory,
                    icon = QuickIconKind.FOLDER,
                    onClick = onPickAnyFiles,
                    modifier = Modifier.weight(1f)
                )
            }
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .pressableScale(
                        pressedScale = 0.985f,
                        contentDesc = "Send folder with subfolders",
                        onClick = onPickFolder
                    )
                    .liquidGlassCard(shape = DsShapes.card)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = DsSpacing.rowMinHeight)
                        .padding(horizontal = DsSpacing.cardPadding, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(DsSpacing.space3)
                ) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .size(36.dp)
                            .clip(DsShapes.control)
                            .background(c.catBlue)
                            .border(
                                width = DsSpacing.borderHairline,
                                color = Color.White.copy(alpha = 0.24f),
                                shape = DsShapes.control
                            )
                    ) {
                        QuickVectorIcon(
                            kind = QuickIconKind.FOLDER,
                            tint = c.iconOnCategory,
                            size = 18.dp,
                            filled = true
                        )
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Send Folder & Subfolders",
                            style = DsType.titleSm,
                            color = c.textPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "Preserves folder structure across devices",
                            style = DsType.labelSm,
                            color = c.textSecondary,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Surface(
                        color = c.bgAccentSubtle,
                        shape = DsShapes.pill
                    ) {
                        Text(
                            text = "1:1 Tree",
                            style = DsType.labelSm.copy(fontWeight = FontWeight.SemiBold),
                            color = c.textAccent,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                        )
                    }
                }
            }
            if (onOpenFilesExplorer != null) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .pressableScale(
                            pressedScale = 0.985f,
                            contentDesc = "Browse files in explorer",
                            onClick = onOpenFilesExplorer
                        )
                        .liquidGlassCard(shape = DsShapes.card)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = DsSpacing.rowMinHeight)
                            .padding(horizontal = DsSpacing.cardPadding, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(DsSpacing.space3)
                    ) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .size(36.dp)
                                .clip(DsShapes.control)
                                .background(c.bgAccentSubtle)
                        ) {
                            QuickVectorIcon(
                                kind = QuickIconKind.SEARCH,
                                tint = c.iconAccent,
                                size = 18.dp
                            )
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Browse & Search Files",
                                style = DsType.titleSm,
                                color = c.textPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = "Search files, then send or share link",
                                style = DsType.labelSm,
                                color = c.textSecondary,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        QuickVectorIcon(
                            kind = QuickIconKind.CHEVRON_RIGHT,
                            tint = c.iconSubtle,
                            size = 15.dp
                        )
                    }
                }
            }
        }
    }

    @Composable
    fun NearbyDevicesDestinationCard() {
        GroupedSectionCard(
            modifier = Modifier.let { mod ->
                if (animatorsEnabled) mod.animateContentSize(DsMotion.springLayout()) else mod
            }
        ) {
            Column(
                modifier = Modifier.padding(DsSpacing.cardPadding),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = if (peers.isEmpty()) "Nearby devices" else "Nearby devices (${peers.size})",
                        style = DsType.titleMd.copy(fontFeatureSettings = "tnum"),
                        color = c.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    Box(
                        modifier = Modifier
                            .defaultMinSize(minWidth = DsSpacing.touchTarget, minHeight = DsSpacing.touchTarget)
                            .clip(DsShapes.control)
                            .clickable(role = Role.Button, onClick = onRescan)
                            .padding(horizontal = 8.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "Rescan",
                            style = DsType.labelLg,
                            color = c.textAccent
                        )
                    }
                }
                if (peers.isEmpty()) {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            text = "No devices nearby. Keep this screen open while the other device is discoverable.",
                            style = DsType.bodySm,
                            color = c.textSecondary
                        )
                        Text(
                            text = "Tip: set phone to Everyone for 10 min for Android Quick Share.",
                            style = DsType.labelSm,
                            color = c.textTertiary
                        )
                    }
                } else {
                    peers.forEach { peer ->
                        key(peer.id) {
                        val cleanName = formatPeerDisplayName(peer.name)
                        val isSelected = activePeer?.id == peer.id
                        val isPinned = pinnedPeerId == peer.id
                        val hasStaged = stagedItems.isNotEmpty()
                        PeerDestinationRow(
                            peer = peer,
                            cleanName = cleanName,
                            isSelected = isSelected,
                            isPinned = isPinned,
                            nameStyle = DsType.titleSm,
                            showActionPill = true,
                            actionLabel = if (hasStaged) "Send" else "Select",
                            actionPrimary = hasStaged,
                            actionEnabled = !transferActive,
                            onSelect = { onSelectPeer(peer.id) },
                            onAction = {
                                if (hasStaged) {
                                    onSendToPeer(peer.id)
                                } else {
                                    onSelectPeer(peer.id)
                                    onPickAnyFiles()
                                }
                            },
                            onTogglePin = onTogglePinPeer?.let { cb -> { cb(peer.id) } }
                        )
                        }
                    }
                }
            }
        }
    }

    @Composable
    fun PrimarySelectOrSendButton() {
        val sendDisabled = transferActive && stagedItems.isNotEmpty()
        val fullPeerName = activePeer?.name?.let { formatPeerDisplayName(it) }
        val peerSuffix = fullPeerName?.let {
            " to ${middleTruncateShared(it, 22)}"
        }.orEmpty()
        val fullPeerSuffix = fullPeerName?.let { " to $it" }.orEmpty()
        val totalFilesCount = stagedItems.sumOf { if (it.isFolder) it.fileCount.coerceAtLeast(1) else 1 }
        val hasFolder = stagedItems.any { it.isFolder }
        val itemNoun = when {
            hasFolder && stagedItems.size == 1 && totalFilesCount > 1 -> "folder ($totalFilesCount files)"
            totalFilesCount == 1 -> "file"
            else -> "files"
        }
        val label = when {
            sendDisabled -> "Transfer in progress…"
            stagedItems.isEmpty() -> "Select files or folders"
            activePeer == null && peers.size > 1 -> "Choose device ($totalFilesCount)"
            else -> "Send $totalFilesCount $itemNoun$peerSuffix"
        }
        val fullLabel = when {
            sendDisabled || stagedItems.isEmpty() || (activePeer == null && peers.size > 1) -> label
            else -> "Send $totalFilesCount $itemNoun$fullPeerSuffix"
        }
        PrimaryButton(
            text = label,
            enabled = !sendDisabled,
            icon = QuickIconKind.SEND,
            onClick = { if (stagedItems.isEmpty()) onPickAnyFiles() else onSendStaged() },
            modifier = Modifier
                .fillMaxWidth()
                .semantics { if (fullLabel != label) contentDescription = fullLabel }
        )
    }

    @Composable
    fun RecentSentCard() {
        if (recentSent.isEmpty()) return
        GroupedSectionCard {
            Column(modifier = Modifier.padding(top = 12.dp, bottom = 6.dp)) {
                Box(modifier = Modifier.padding(horizontal = DsSpacing.cardPadding)) {
                    SectionHeader(
                        title = "Recently sent",
                        actionLabel = "View all",
                        onActionClick = onSwitchToHistory
                    )
                }
                recentSent.forEachIndexed { idx, sent ->
                    if (idx > 0) {
                        HorizontalDivider(
                            color = c.borderSeparator,
                            modifier = Modifier.padding(horizontal = DsSpacing.cardPadding)
                        )
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = DsSpacing.rowMinHeight)
                            .pressableScale(pressedScale = 0.985f, role = Role.Button) { onOpenRecentSent(sent) }
                            .padding(horizontal = DsSpacing.cardPadding, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(DsSpacing.space3)
                    ) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .size(36.dp)
                                .clip(DsShapes.control)
                                .background(c.bgActionPrimary)
                        ) {
                            QuickVectorIcon(kind = QuickIconKind.UPLOAD, tint = c.iconOnAction, size = 16.dp, filled = true)
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = middleTruncateShared(sent.title, 30),
                                style = DsType.bodyMd.copy(fontWeight = FontWeight.Medium),
                                color = c.textPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.semantics { contentDescription = sent.title }
                            )
                            Text(
                                text = "To ${sent.peerName} · ${formatBytesShared(sent.sizeBytes)}",
                                style = DsType.bodySm.copy(fontFeatureSettings = "tnum"),
                                color = c.textSecondary,
                                maxLines = 1
                            )
                        }
                        Text(
                            text = if (onCanOpenOrShareHistoryItem(sent)) "Open" else "Copy",
                            style = DsType.labelMd.copy(fontWeight = FontWeight.SemiBold),
                            color = c.textAccent
                        )
                    }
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
                    .weight(1.12f)
                    .fillMaxHeight()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(DsSpacing.cardGap)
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
                        onShareViaBrowser = onShareViaBrowser,
                        onRescan = onRescan,
                        pinnedPeerId = pinnedPeerId,
                        onTogglePinPeer = onTogglePinPeer
                    )
                }
                SendCategoriesSection()
                if (stagedItems.isEmpty()) {
                    PrimarySelectOrSendButton()
                }
            }

            Column(
                modifier = Modifier
                    .weight(0.88f)
                    .fillMaxHeight()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(DsSpacing.cardGap)
            ) {
                DeviceStatusCard(
                    deviceName = deviceName,
                    running = running,
                    onClick = onRenameDeviceClick
                )
                if (stagedItems.isEmpty()) {
                    NearbyDevicesDestinationCard()
                }
                StorageOverviewCard(storageState = storageState)
                RecentSentCard()
            }
        }
    } else {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                start = horizPad,
                end = horizPad,
                top = LocalScrollTopInset.current + DsSpacing.space3,
                bottom = LocalScrollBottomInset.current
            ),
            verticalArrangement = Arrangement.spacedBy(DsSpacing.cardGap)
        ) {
            item {
                DeviceStatusCard(
                    deviceName = deviceName,
                    running = running,
                    onClick = onRenameDeviceClick
                )
            }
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
                        onShareViaBrowser = onShareViaBrowser,
                        onRescan = onRescan,
                        pinnedPeerId = pinnedPeerId,
                        onTogglePinPeer = onTogglePinPeer
                    )
                }
            } else if (peers.isNotEmpty()) {
                item { NearbyDevicesDestinationCard() }
            }
            item { SendCategoriesSection() }
            if (stagedItems.isEmpty()) {
                item { PrimarySelectOrSendButton() }
            }
            item { StorageOverviewCard(storageState = storageState) }
            if (recentSent.isNotEmpty()) {
                item { RecentSentCard() }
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
    onShareViaBrowser: () -> Unit = {},
    onRescan: () -> Unit,
    pinnedPeerId: String? = null,
    onTogglePinPeer: ((String) -> Unit)? = null
) {
    val c = LocalDsColors.current
    val isDark = LocalIsDarkTheme.current
    val animatorsEnabled = rememberPlatformAnimatorsEnabled()
    val totalBytes = stagedItems.sumOf { it.sizeBytes }
    val totalFilesCount = stagedItems.sumOf { if (it.isFolder) it.fileCount.coerceAtLeast(1) else 1 }
    val folderCount = stagedItems.count { it.isFolder }
    val activePeer = peers.firstOrNull { it.id == selectedPeerId }
        ?: pinnedPeerId?.let { pid -> peers.firstOrNull { it.id == pid } }
        ?: if (peers.size == 1) peers.firstOrNull() else null

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .liquidGlassCard(
                shape = DsShapes.card,
                borderColor = c.borderAccent.copy(alpha = 0.65f),
                borderWidth = 1.dp
            )
            .let { mod ->
                if (animatorsEnabled) mod.animateContentSize(DsMotion.springLayout()) else mod
            }
    ) {
        Column(
            modifier = Modifier.padding(DsSpacing.cardPadding),
            verticalArrangement = Arrangement.spacedBy(DsSpacing.space3)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    val headerText = if (folderCount > 0) {
                        "$folderCount ${if (folderCount == 1) "folder" else "folders"} · $totalFilesCount ${if (totalFilesCount == 1) "file" else "files"} selected"
                    } else {
                        "${stagedItems.size} ${if (stagedItems.size == 1) "file" else "files"} selected"
                    }
                    Text(
                        text = headerText,
                        style = DsType.titleMd.copy(fontFeatureSettings = "tnum"),
                        color = c.textPrimary
                    )
                    Text(
                        text = "Total ${formatBytesShared(totalBytes)} · Ready to send",
                        style = DsType.bodySm.copy(fontFeatureSettings = "tnum"),
                        color = c.textSecondary
                    )
                }

                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    Box(
                        modifier = Modifier
                            .defaultMinSize(minWidth = DsSpacing.touchTarget, minHeight = DsSpacing.touchTarget)
                            .clip(DsShapes.pill)
                            .pressableScale(onClick = onAddMore),
                        contentAlignment = Alignment.Center
                    ) {
                        Surface(
                            color = c.bgAccentSubtle,
                            shape = DsShapes.pill,
                            border = BorderStroke(DsSpacing.borderHairline, c.borderAccent.copy(alpha = 0.35f))
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                QuickVectorIcon(kind = QuickIconKind.PLUS, tint = c.textAccent, size = 13.dp)
                                Text(
                                    text = "Add",
                                    style = DsType.labelMd.copy(fontWeight = FontWeight.SemiBold),
                                    color = c.textAccent
                                )
                            }
                        }
                    }
                    Box(
                        modifier = Modifier
                            .defaultMinSize(minWidth = DsSpacing.touchTarget, minHeight = DsSpacing.touchTarget)
                            .clip(DsShapes.pill)
                            .pressableScale(onClick = onClearAll),
                        contentAlignment = Alignment.Center
                    ) {
                        Surface(
                            color = c.bgNeutralSubtle,
                            shape = DsShapes.pill,
                            border = BorderStroke(DsSpacing.borderHairline, c.borderSubtle)
                        ) {
                            Text(
                                text = "Clear",
                                style = DsType.labelMd.copy(fontWeight = FontWeight.SemiBold),
                                color = c.textSecondary,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp)
                            )
                        }
                    }
                }
            }

            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 220.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(stagedItems, key = { it.id }) { item ->
                    Surface(
                        color = c.surfaceRaised.copy(alpha = if (isDark) 0.25f else 0.42f),
                        shape = DsShapes.control,
                        modifier = Modifier
                            .fillMaxWidth()
                            .let { mod -> if (animatorsEnabled) mod.animateItem() else mod }
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 12.dp, top = 6.dp, bottom = 6.dp, end = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            val badgeTint = when (item.category) {
                                "Image" -> c.catBlue
                                "Video" -> c.catPink
                                "Doc" -> c.catGreen
                                "Audio" -> c.catAmber
                                "Link" -> c.catIndigo
                                else -> c.catTeal
                            }
                            Surface(
                                color = badgeTint.copy(alpha = 0.16f),
                                shape = DsShapes.inner,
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
                                    text = middleTruncateShared(item.name, 34),
                                    style = DsType.bodyMd.copy(fontWeight = FontWeight.Medium),
                                    color = c.textPrimary,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.semantics { contentDescription = item.name }
                                )
                                val subtitleText = if (item.isFolder) {
                                    val subPart = if (item.subfolderCount > 0) {
                                        " · ${item.subfolderCount} ${if (item.subfolderCount == 1) "subfolder" else "subfolders"}"
                                    } else {
                                        ""
                                    }
                                    "${item.fileCount} ${if (item.fileCount == 1) "file" else "files"}$subPart · ${formatBytesShared(item.sizeBytes)}"
                                } else {
                                    "${item.category} · ${formatBytesShared(item.sizeBytes)}"
                                }
                                Text(
                                    text = subtitleText,
                                    style = DsType.bodySm.copy(fontFeatureSettings = "tnum"),
                                    color = c.textSecondary
                                )
                            }

                            Box(
                                modifier = Modifier
                                    .size(DsSpacing.touchTarget)
                                    .clip(CircleShape)
                                    .pressableScale(
                                        contentDesc = "Remove ${item.name}",
                                        onClick = { onRemoveItem(item) }
                                    ),
                                contentAlignment = Alignment.Center
                            ) {
                                QuickVectorIcon(kind = QuickIconKind.CLOSE, tint = c.iconSubtle, size = 14.dp)
                            }
                        }
                    }
                }
            }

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
                        text = if (peers.size > 1) "Destination (${peers.size} nearby)" else "Destination device",
                        style = DsType.labelMd.copy(
                            fontWeight = FontWeight.SemiBold,
                            fontFeatureSettings = "tnum"
                        ),
                        color = c.textSecondary
                    )
                    if (peers.isNotEmpty()) {
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            if (peers.size > 1) {
                                Box(
                                    modifier = Modifier
                                        .defaultMinSize(minWidth = DsSpacing.touchTarget, minHeight = DsSpacing.touchTarget)
                                        .clip(DsShapes.inner)
                                        .clickable(role = Role.Button, onClick = onOpenDestinationPicker)
                                        .padding(horizontal = 8.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        text = "Choose device…",
                                        style = DsType.labelMd.copy(fontWeight = FontWeight.SemiBold),
                                        color = c.textAccent
                                    )
                                }
                            }
                            Box(
                                modifier = Modifier
                                    .defaultMinSize(minWidth = DsSpacing.touchTarget, minHeight = DsSpacing.touchTarget)
                                    .clip(DsShapes.inner)
                                    .clickable(role = Role.Button, onClick = onRescan)
                                    .padding(horizontal = 8.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = "Rescan",
                                    style = DsType.labelMd.copy(fontWeight = FontWeight.SemiBold),
                                    color = c.textAccent
                                )
                            }
                        }
                    }
                }

                if (peers.isEmpty()) {
                    Surface(
                        color = c.surfaceRaised.copy(alpha = if (isDark) 0.25f else 0.42f),
                        shape = DsShapes.control,
                        border = BorderStroke(DsSpacing.borderHairline, c.borderSubtle),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(2.dp)
                            ) {
                                Text(
                                    text = "Keep this screen open while the other device is discoverable",
                                    style = DsType.bodySm,
                                    color = c.textSecondary
                                )
                                Text(
                                    text = "Tip: set phone to Everyone for 10 min for Android Quick Share.",
                                    style = DsType.labelSm,
                                    color = c.textTertiary
                                )
                            }
                            Box(
                                modifier = Modifier
                                    .defaultMinSize(minWidth = DsSpacing.touchTarget, minHeight = DsSpacing.touchTarget)
                                    .clip(DsShapes.inner)
                                    .clickable(role = Role.Button, onClick = onRescan)
                                    .padding(horizontal = 8.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = "Rescan",
                                    style = DsType.labelMd.copy(fontWeight = FontWeight.SemiBold),
                                    color = c.textAccent
                                )
                            }
                        }
                    }
                } else {
                    peers.forEach { peer ->
                        key(peer.id) {
                        val cleanName = formatPeerDisplayName(peer.name)
                        val isSelected = activePeer?.id == peer.id
                        val isPinned = pinnedPeerId == peer.id
                        PeerDestinationRow(
                            peer = peer,
                            cleanName = cleanName,
                            isSelected = isSelected,
                            isPinned = isPinned,
                            nameStyle = DsType.titleXs,
                            showActionPill = false,
                            actionLabel = "",
                            actionPrimary = false,
                            actionEnabled = !transferActive,
                            onSelect = { onSelectPeer(peer.id) },
                            onAction = {},
                            onTogglePin = onTogglePinPeer?.let { cb -> { cb(peer.id) } }
                        )
                        }
                    }
                }
            }

            if (folderCount > 0 && activePeer != null &&
                (activePeer.protocolFamily == PeerProtocolFamily.LOCALSEND_V2 ||
                    activePeer.protocolFamily == PeerProtocolFamily.QUICK_SHARE)
            ) {
                val protocolLabel = peerProtocolBadgeLabel(activePeer) ?: "This protocol"
                Surface(
                    color = c.bgWarningSubtle,
                    shape = DsShapes.control,
                    border = BorderStroke(DsSpacing.borderHairline, c.borderWarning.copy(alpha = 0.38f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        QuickVectorIcon(
                            kind = QuickIconKind.WARNING,
                            tint = c.textWarning,
                            size = 18.dp
                        )
                        Text(
                            text = "$protocolLabel sends individual files only — folders aren't supported over $protocolLabel. Switch to GlideDrop or Share via Browser Link to keep folder structure.",
                            style = DsType.bodySm,
                            color = c.textWarning,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }

            val peerNameLabel = activePeer?.name?.let {
                middleTruncateShared(formatPeerDisplayName(it), 20)
            }
            val ctaText = when {
                transferActive -> "Transfer in progress…"
                peerNameLabel != null ->
                    "Send $totalFilesCount ${if (totalFilesCount == 1) "file" else "files"} to $peerNameLabel (${formatBytesShared(totalBytes)})"
                peers.size > 1 ->
                    "Choose device & send ($totalFilesCount)"
                else ->
                    "Send $totalFilesCount ${if (totalFilesCount == 1) "file" else "files"} (${formatBytesShared(totalBytes)})"
            }
            PrimaryButton(
                text = ctaText,
                enabled = !transferActive,
                icon = QuickIconKind.SEND,
                onClick = onSendClick,
                modifier = Modifier.fillMaxWidth()
            )
            if (stagedItems.any { !it.isFolder || it.fileCount > 0 }) {
                SecondaryButton(
                    text = "Share via Browser Link",
                    icon = QuickIconKind.LINK,
                    onClick = onShareViaBrowser,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }
    }
}

@Composable
private fun PeerDestinationRow(
    peer: GlideDropPeer,
    cleanName: String,
    isSelected: Boolean,
    isPinned: Boolean,
    nameStyle: androidx.compose.ui.text.TextStyle,
    showActionPill: Boolean,
    actionLabel: String,
    actionPrimary: Boolean,
    actionEnabled: Boolean,
    onSelect: () -> Unit,
    onAction: () -> Unit,
    onTogglePin: (() -> Unit)?
) {
    val c = LocalDsColors.current
    val isDark = LocalIsDarkTheme.current
    val rowBg = when {
        isSelected -> if (isDark) Color(0xFF163056).copy(alpha = 0.82f) else Color(0xFFF3F8FF).copy(alpha = 0.88f)
        isPinned -> c.bgAccentSubtle.copy(alpha = if (isDark) 0.34f else 0.42f)
        else -> if (isDark) Color(0xFF1E2433).copy(alpha = 0.65f) else Color.White.copy(alpha = 0.62f)
    }
    val rowBorder = when {
        isSelected -> c.borderAccent.copy(alpha = 0.72f)
        isPinned -> c.borderAccent.copy(alpha = 0.60f)
        else -> c.borderSubtle
    }
    val pillBg = when {
        !actionEnabled -> c.bgDisabled
        actionPrimary -> c.bgActionPrimary
        isDark -> Color(0xFF1A3A66)
        else -> Color(0xFFDCEBFF)
    }
    val pillFg = when {
        !actionEnabled -> c.textDisabled
        actionPrimary -> c.textOnAction
        else -> c.textAccent
    }
    Surface(
        color = rowBg,
        shape = DsShapes.control,
        border = BorderStroke(
            width = if (isSelected) 1.5.dp else if (isPinned) 1.dp else DsSpacing.borderHairline,
            color = rowBorder
        ),
        modifier = Modifier
            .fillMaxWidth()
            .clip(DsShapes.control)
            .semantics { selected = isSelected }
            .pressableScale(pressedScale = 0.985f, role = Role.RadioButton, onClick = onSelect)
    ) {
        if (showActionPill) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 10.dp, top = 6.dp, bottom = 10.dp, end = 8.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .padding(end = 4.dp)
                            .size(16.dp)
                            .clip(CircleShape)
                            .then(
                                if (isSelected) {
                                    Modifier.background(c.bgActionPrimary)
                                } else {
                                    Modifier.border(1.5.dp, c.borderDefault, CircleShape)
                                }
                            ),
                        contentAlignment = Alignment.Center
                    ) {
                        if (isSelected) {
                            Box(
                                modifier = Modifier
                                    .size(6.dp)
                                    .clip(CircleShape)
                                    .background(c.textOnAction)
                            )
                        }
                    }
                    Text(
                        text = cleanName,
                        style = nameStyle,
                        color = c.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    if (onTogglePin != null) {
                        PinPeerButton(
                            pinned = isPinned,
                            peerName = cleanName,
                            onClick = onTogglePin
                        )
                    }
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .defaultMinSize(minHeight = DsSpacing.touchTarget)
                            .clip(DsShapes.pill)
                            .pressableScale(enabled = actionEnabled, onClick = onAction)
                    ) {
                        Surface(
                            color = pillBg,
                            shape = DsShapes.pill,
                            border = if (!actionEnabled || actionPrimary) {
                                null
                            } else {
                                BorderStroke(1.dp, c.borderAccent.copy(alpha = 0.35f))
                            }
                        ) {
                            Text(
                                text = actionLabel,
                                style = DsType.labelMd.copy(fontWeight = FontWeight.SemiBold),
                                color = pillFg,
                                maxLines = 1,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp)
                            )
                        }
                    }
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 24.dp, end = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = "${peer.transport} · ${peer.rssi} dBm",
                        style = DsType.labelSm.copy(fontFeatureSettings = "tnum"),
                        color = c.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    SignalStrengthBars(rssi = peer.rssi)
                }
                val hasProtocolBadge = peerProtocolBadgeLabel(peer) != null
                val showHttpWarning = isUnencryptedLocalSendPeer(peer)
                if (hasProtocolBadge || isPinned || showHttpWarning) {
                    Row(
                        modifier = Modifier.padding(start = 24.dp, top = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        PeerProtocolBadgeChip(peer = peer)
                        if (isPinned) {
                            StatusChip(label = "Default", tone = StatusTone.ACCENT, showDot = false)
                        }
                        if (showHttpWarning) {
                            StatusChip(label = "HTTP", tone = StatusTone.WARNING, showDot = false)
                        }
                    }
                }
            }
        } else {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = DsSpacing.rowMinHeight)
                    .padding(start = 12.dp, top = 8.dp, bottom = 8.dp, end = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(16.dp)
                        .clip(CircleShape)
                        .then(
                            if (isSelected) {
                                Modifier.background(c.bgActionPrimary)
                            } else {
                                Modifier.border(1.5.dp, c.borderDefault, CircleShape)
                            }
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    if (isSelected) {
                        Box(
                            modifier = Modifier
                                .size(6.dp)
                                .clip(CircleShape)
                                .background(c.textOnAction)
                        )
                    }
                }
                PeerRowIdentityColumn(
                    peer = peer,
                    cleanName = cleanName,
                    isPinned = isPinned,
                    nameStyle = nameStyle,
                    modifier = Modifier.weight(1f)
                )
                if (onTogglePin != null) {
                    PinPeerButton(
                        pinned = isPinned,
                        peerName = cleanName,
                        onClick = onTogglePin
                    )
                }
                SignalStrengthBars(rssi = peer.rssi)
            }
        }
    }
}
