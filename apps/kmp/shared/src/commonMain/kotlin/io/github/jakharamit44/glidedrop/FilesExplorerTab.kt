package io.github.jakharamit44.glidedrop

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items as gridItems
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kyant.backdrop.backdrops.emptyBackdrop
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberCombinedBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import androidx.compose.runtime.CompositionLocalProvider
import ds.tokens.DsColors
import ds.tokens.DsMotion
import ds.tokens.DsShapes
import ds.tokens.DsSpacing
import ds.tokens.DsType
import ds.tokens.tnum
import ds.tokens.LiquidGlassButton
import ds.tokens.LiquidGlassStyle
import ds.tokens.LocalAnimatorsEnabled
import ds.tokens.LocalCardBackdrop
import ds.tokens.LocalChromeBackdrop
import ds.tokens.LocalDsColors
import ds.tokens.LocalIsDarkTheme
import ds.tokens.LocalLiquidGlassIntensity
import ds.tokens.LocalLiquidGlassStyle
import ds.tokens.LocalScrollBottomInset
import ds.tokens.LocalScrollTopInset
import ds.tokens.liquidGlassCard
import ds.tokens.liquidGlassChrome

@Composable
fun FilesExplorerTab(
    state: ExplorerUiState,
    actions: ExplorerActions,
    windowClass: GlideWindowClass,
    modifier: Modifier = Modifier
) {
    val animatorsEnabled = LocalAnimatorsEnabled.current
    val isWide = windowClass == GlideWindowClass.EXPANDED
    val horizPad = if (isWide) DsSpacing.screenHorizontalWide else DsSpacing.screenHorizontalCompact
    val bottomInset = LocalScrollBottomInset.current
    val useCrystalContentRefraction =
        LocalLiquidGlassStyle.current == LiquidGlassStyle.CRYSTAL &&
            LocalLiquidGlassIntensity.current.coerceIn(0f, 1f) > 0.02f
    val explorerContentBackdrop = rememberLayerBackdrop()
    val cardBackdrop = LocalCardBackdrop.current ?: emptyBackdrop()
    val explorerChromeBackdrop = rememberCombinedBackdrop(cardBackdrop, explorerContentBackdrop)
    val searchFocusRequester = remember { FocusRequester() }
    var showCompactHome by remember { mutableStateOf(true) }
    val breadcrumbs = remember(state.currentPath, state.roots) {
        buildExplorerBreadcrumbs(state.currentPath, state.roots)
    }
    val selectedEntries = remember(state.selectedPaths, state.entries, state.searchHits) {
        state.selectedEntries
    }
    val compactActions = remember(actions) {
        actions.copy(
            onOpenDirectory = { path ->
                showCompactHome = false
                actions.onOpenDirectory(path)
            }
        )
    }

    LaunchedEffect(state.searchFocusRequestNonce) {
        if (state.searchFocusRequestNonce > 0) {
            runCatching { searchFocusRequester.requestFocus() }
        }
    }

    val matchIndicesByPath = remember(state.isSearchActive, state.searchHits) {
        if (!state.isSearchActive) {
            emptyMap()
        } else {
            state.searchHits.associate { it.entry.path to it.matchIndices }
        }
    }

    Box(modifier = modifier.fillMaxSize().padding(top = LocalScrollTopInset.current)) {
        if (isWide) {
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .then(if (useCrystalContentRefraction) Modifier.layerBackdrop(explorerContentBackdrop) else Modifier)
                    .padding(horizontal = horizPad, vertical = DsSpacing.space3),
                horizontalArrangement = Arrangement.spacedBy(DsSpacing.space4)
            ) {
                ExplorerSidebar(
                    roots = state.roots,
                    activeRootId = state.activeRootId,
                    category = state.category,
                    onSelectRoot = actions.onSelectRoot,
                    onSelectCategory = actions.onSelectCategory,
                    modifier = Modifier
                        .width(220.dp)
                        .fillMaxHeight()
                )
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight(),
                    verticalArrangement = Arrangement.spacedBy(DsSpacing.space2)
                ) {
                    if (!state.permissionBannerMessage.isNullOrBlank()) {
                        ExplorerPermissionBanner(
                            message = state.permissionBannerMessage,
                            onRequestAllFilesAccess = actions.onRequestAllFilesAccess,
                            onOpenSystemPicker = actions.onOpenSystemPicker,
                            onPickFolderSaf = actions.onPickFolderSaf
                        )
                    }
                    ExplorerToolbar(
                        state = state,
                        breadcrumbs = breadcrumbs,
                        actions = actions,
                        isWide = true
                    )
                    ExplorerSearchBar(
                        state = state,
                        focusRequester = searchFocusRequester,
                        onQueryChange = actions.onSearchQueryChange,
                        onClear = actions.onClearSearch,
                        onToggleSearchAll = actions.onToggleSearchAllRoots
                    )
                    Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                        ExplorerContentArea(
                            state = state,
                            matchIndicesByPath = matchIndicesByPath,
                            actions = actions,
                            bottomPadding = if (selectedEntries.isNotEmpty()) 96.dp else DsSpacing.space4
                        )
                    }
                }
            }
        } else {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .then(if (useCrystalContentRefraction) Modifier.layerBackdrop(explorerContentBackdrop) else Modifier)
                    .padding(horizontal = horizPad, vertical = DsSpacing.space2),
                verticalArrangement = Arrangement.spacedBy(DsSpacing.space2)
            ) {
                if (!showCompactHome) {
                    ExplorerCompactBrowseHeader(
                        state = state,
                        breadcrumbs = breadcrumbs,
                        actions = actions,
                        onBackOrHome = {
                            when {
                                state.isSearchActive -> actions.onClearSearch()
                                state.canNavigateBack -> actions.onNavigateBack()
                                else -> {
                                    actions.onSelectCategory(ExplorerCategory.ALL)
                                    showCompactHome = true
                                }
                            }
                        },
                        onGoHome = {
                            actions.onClearSearch()
                            actions.onSelectCategory(ExplorerCategory.ALL)
                            showCompactHome = true
                        }
                    )
                }
                key("compact-explorer-search-bar") {
                    ExplorerSearchBar(
                        state = state,
                        focusRequester = searchFocusRequester,
                        onQueryChange = actions.onSearchQueryChange,
                        onClear = actions.onClearSearch,
                        onToggleSearchAll = actions.onToggleSearchAllRoots,
                        placeholderText = if (showCompactHome && !state.searchAllRoots) "Search files…" else null
                    )
                }
                if (showCompactHome && !state.isSearchActive) {
                    ExplorerCompactHome(
                        state = state,
                        bottomPadding = bottomInset + if (selectedEntries.isNotEmpty()) 92.dp else 20.dp,
                        actions = actions,
                        onSelectRoot = { root ->
                            actions.onSelectCategory(ExplorerCategory.ALL)
                            actions.onSelectRoot(root)
                            showCompactHome = false
                        },
                        onSelectCategory = { cat ->
                            actions.onSelectCategory(cat)
                            showCompactHome = false
                        },
                        modifier = Modifier.weight(1f).fillMaxWidth()
                    )
                } else {
                    if (state.category != ExplorerCategory.ALL) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            FilterChipPill(
                                label = "${state.category.label}  ×",
                                selected = true,
                                onClick = { actions.onSelectCategory(ExplorerCategory.ALL) }
                            )
                        }
                    }
                    Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                        ExplorerContentArea(
                            state = state,
                            matchIndicesByPath = matchIndicesByPath,
                            actions = compactActions,
                            bottomPadding = bottomInset + if (selectedEntries.isNotEmpty()) 92.dp else 20.dp
                        )
                    }
                }
            }
        }

        CompositionLocalProvider(
            LocalChromeBackdrop provides if (useCrystalContentRefraction) explorerChromeBackdrop else cardBackdrop
        ) {
            AnimatedVisibility(
                visible = selectedEntries.isNotEmpty(),
                enter = if (animatorsEnabled) {
                    fadeIn(tween(DsMotion.DurationFastMs)) +
                        slideInVertically(tween(DsMotion.DurationDefaultMs, easing = DsMotion.EaseOut)) { it / 2 }
                } else {
                    fadeIn(tween(0))
                },
                exit = if (animatorsEnabled) {
                    fadeOut(tween(DsMotion.DurationExitMs)) +
                        slideOutVertically(tween(DsMotion.DurationExitMs)) { it / 2 }
                } else {
                    fadeOut(tween(0))
                },
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(
                        start = horizPad,
                        end = horizPad,
                        bottom = if (isWide) DsSpacing.space4 else bottomInset
                    )
            ) {
                ExplorerSelectionActionBar(
                    selectedEntries = selectedEntries,
                    canUseTrash = state.canUseTrash,
                    onSendToNearby = { actions.onSendToNearby(selectedEntries) },
                    onAddToQueue = { actions.onAddToQueue(selectedEntries) },
                    onShareViaLink = { actions.onShareViaLink(selectedEntries) },
                    onOpenOrReveal = {
                        selectedEntries.firstOrNull()?.let(actions.onRevealInFileManager)
                    },
                    onRename = {
                        selectedEntries.singleOrNull()?.let(actions.onOpenRenameDialog)
                    },
                    onDetails = {
                        selectedEntries.singleOrNull()?.let(actions.onOpenDetails)
                    },
                    onDelete = { actions.onOpenDeleteDialog(selectedEntries) },
                    onClearSelection = actions.onClearSelection,
                    isWide = isWide
                )
            }
        }
    }

    if (state.showNewFolderDialog) {
        ExplorerNewFolderDialog(
            parentPath = state.currentPath,
            inProgress = state.mutationInProgress,
            errorText = state.mutationError,
            onDismiss = actions.onDismissNewFolderDialog,
            onCreate = actions.onCreateFolder
        )
    }

    state.renameTarget?.let { target ->
        ExplorerRenameDialog(
            entry = target,
            inProgress = state.mutationInProgress,
            errorText = state.mutationError,
            onDismiss = actions.onDismissRenameDialog,
            onRename = { newName -> actions.onRenameEntry(target, newName) }
        )
    }

    if (state.deleteTargets.isNotEmpty()) {
        ExplorerDeleteConfirmDialog(
            targets = state.deleteTargets,
            canUseTrash = state.canUseTrash,
            inProgress = state.mutationInProgress,
            errorText = state.mutationError,
            onDismiss = actions.onDismissDeleteDialog,
            onConfirm = actions.onConfirmDelete
        )
    }

    state.details?.let { details ->
        ExplorerDetailsDialog(
            details = details,
            loading = state.detailsLoading,
            errorText = state.detailsError,
            folderSizeProgress = state.folderSizeProgress,
            onSend = {
                actions.onCloseDetails()
                actions.onSendToNearby(listOf(details.entry))
            },
            onShareLink = {
                actions.onCloseDetails()
                actions.onShareViaLink(listOf(details.entry))
            },
            onReveal = { actions.onRevealInFileManager(details.entry) },
            onDismiss = actions.onCloseDetails
        )
    }
}

@Composable
private fun ExplorerPermissionBanner(
    message: String,
    onRequestAllFilesAccess: (() -> Unit)?,
    onOpenSystemPicker: (() -> Unit)?,
    onPickFolderSaf: (() -> Unit)?
) {
    val c = LocalDsColors.current
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .liquidGlassCard(
                shape = DsShapes.card,
                tintColor = c.bgWarningSubtle.copy(alpha = 0.96f),
                borderColor = c.borderWarning.copy(alpha = 0.45f),
                preserveAlpha = true
            )
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(DsSpacing.cardPadding),
            verticalArrangement = Arrangement.spacedBy(DsSpacing.space2)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                QuickVectorIcon(kind = QuickIconKind.WARNING, tint = c.textWarning, size = 18.dp)
                Text(
                    text = message,
                    style = DsType.bodySm.copy(fontWeight = FontWeight.Medium),
                    color = c.textWarning,
                    modifier = Modifier.weight(1f)
                )
            }
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (onRequestAllFilesAccess != null) {
                    PrimaryButton(
                        text = "Grant Access",
                        onClick = onRequestAllFilesAccess,
                        icon = QuickIconKind.SHIELD,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                if (onPickFolderSaf != null || onOpenSystemPicker != null) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        if (onPickFolderSaf != null) {
                            SecondaryButton(
                                text = "Pick Folder",
                                onClick = onPickFolderSaf,
                                icon = QuickIconKind.FOLDER,
                                modifier = Modifier.weight(1f)
                            )
                        }
                        if (onOpenSystemPicker != null) {
                            SecondaryButton(
                                text = "System Picker",
                                onClick = onOpenSystemPicker,
                                icon = QuickIconKind.UPLOAD,
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ExplorerSidebar(
    roots: List<ExplorerRoot>,
    activeRootId: String?,
    category: ExplorerCategory,
    onSelectRoot: (ExplorerRoot) -> Unit,
    onSelectCategory: (ExplorerCategory) -> Unit,
    modifier: Modifier = Modifier
) {
    val c = LocalDsColors.current
    val drives = remember(roots) {
        roots.filter { it.kind == "drive" || it.kind == "volume" }
    }
    val quickAccess = remember(roots) {
        roots.filter { it.kind != "drive" && it.kind != "volume" }
    }

    Box(
        modifier = modifier.liquidGlassCard(shape = DsShapes.card)
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            if (quickAccess.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = "Quick Access",
                        style = DsType.labelSm.copy(fontWeight = FontWeight.SemiBold),
                        color = c.textTertiary,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                    )
                    quickAccess.forEach { root ->
                        ExplorerSidebarItem(
                            label = root.label,
                            icon = rootIconFor(root),
                            selected = root.id == activeRootId,
                            subtitle = null,
                            onClick = { onSelectRoot(root) }
                        )
                    }
                }
            }

            if (drives.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = "Drives & Volumes",
                        style = DsType.labelSm.copy(fontWeight = FontWeight.SemiBold),
                        color = c.textTertiary,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                    )
                    drives.forEach { root ->
                        val freeLabel = root.freeBytes?.takeIf { it > 0L }?.let { free ->
                            "${formatBytesShared(free)} free"
                        }
                        ExplorerSidebarItem(
                            label = root.label,
                            icon = QuickIconKind.DRIVE,
                            selected = root.id == activeRootId,
                            subtitle = freeLabel,
                            onClick = { onSelectRoot(root) }
                        )
                    }
                }
            }

            HorizontalDivider(color = c.borderSeparator, thickness = DsSpacing.borderHairline)

            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = "Categories",
                    style = DsType.labelSm.copy(fontWeight = FontWeight.SemiBold),
                    color = c.textTertiary,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                )
                ExplorerCategory.entries.forEach { cat ->
                    ExplorerSidebarItem(
                        label = cat.label,
                        icon = categoryIconFor(cat),
                        selected = cat == category,
                        subtitle = null,
                        onClick = { onSelectCategory(cat) }
                    )
                }
            }
        }
    }
}

@Composable
private fun ExplorerSidebarItem(
    label: String,
    icon: QuickIconKind,
    selected: Boolean,
    subtitle: String?,
    onClick: () -> Unit
) {
    val c = LocalDsColors.current
    val base = Modifier
        .fillMaxWidth()
        .defaultMinSize(minHeight = DsSpacing.touchTarget)
        .semantics { this.selected = selected }
        .clip(DsShapes.control)
        .clickable(role = Role.Tab, onClick = onClick)
    Box(
        modifier = if (selected) {
            base
                .background(c.bgAccentSubtle)
                .border(
                    width = DsSpacing.borderHairline,
                    color = c.borderAccent.copy(alpha = 0.35f),
                    shape = DsShapes.control
                )
        } else {
            base
        }
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(9.dp)
        ) {
            QuickVectorIcon(
                kind = icon,
                tint = if (selected) c.iconAccent else c.iconSubtle,
                size = 16.dp,
                filled = selected
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = label,
                    style = DsType.labelMd.copy(
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium
                    ),
                    color = if (selected) c.textAccent else c.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (!subtitle.isNullOrBlank()) {
                    Text(
                        text = subtitle,
                        style = DsType.labelSm.tnum(),
                        color = c.textTertiary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

@Composable
private fun ExplorerCompactHome(
    state: ExplorerUiState,
    bottomPadding: androidx.compose.ui.unit.Dp,
    actions: ExplorerActions,
    onSelectRoot: (ExplorerRoot) -> Unit,
    onSelectCategory: (ExplorerCategory) -> Unit,
    modifier: Modifier = Modifier
) {
    val c = LocalDsColors.current
    val browseCategories = remember(c) {
        listOf(
            Triple(ExplorerCategory.IMAGES, "Images", c.catBlue),
            Triple(ExplorerCategory.VIDEOS, "Videos", c.catPink),
            Triple(ExplorerCategory.DOCUMENTS, "Docs", c.catGreen),
            Triple(ExplorerCategory.AUDIO, "Audio", c.catAmber),
            Triple(ExplorerCategory.ARCHIVES, "Archives", c.catIndigo),
            Triple(ExplorerCategory.FOLDERS, "Folders", c.catTeal)
        )
    }

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            top = DsSpacing.space2,
            bottom = bottomPadding
        ),
        verticalArrangement = Arrangement.spacedBy(DsSpacing.space4)
    ) {
        if (!state.permissionBannerMessage.isNullOrBlank()) {
            item(key = "home-perm") {
                ExplorerPermissionBanner(
                    message = state.permissionBannerMessage,
                    onRequestAllFilesAccess = actions.onRequestAllFilesAccess,
                    onOpenSystemPicker = actions.onOpenSystemPicker,
                    onPickFolderSaf = actions.onPickFolderSaf
                )
            }
        }

        item(key = "home-categories") {
            Column(verticalArrangement = Arrangement.spacedBy(DsSpacing.space2)) {
                Text(
                    text = "Categories",
                    style = DsType.titleSm,
                    color = c.textPrimary,
                    modifier = Modifier.padding(horizontal = 4.dp)
                )
                Column(verticalArrangement = Arrangement.spacedBy(DsSpacing.space2)) {
                    browseCategories.chunked(3).forEach { rowCats ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(DsSpacing.space2)
                        ) {
                            rowCats.forEach { (cat, label, tint) ->
                                ExplorerCategoryTile(
                                    label = label,
                                    icon = categoryIconFor(cat),
                                    badgeBg = tint,
                                    onClick = { onSelectCategory(cat) },
                                    modifier = Modifier.weight(1f)
                                )
                            }
                        }
                    }
                }
            }
        }

        if (state.roots.isNotEmpty()) {
            item(key = "home-locations") {
                Column(verticalArrangement = Arrangement.spacedBy(DsSpacing.space2)) {
                    Text(
                        text = "Locations",
                        style = DsType.titleSm,
                        color = c.textPrimary,
                        modifier = Modifier.padding(horizontal = 4.dp)
                    )
                    val seenFreeBytes = mutableSetOf<Long>()
                    GroupedSectionCard {
                        state.roots.forEachIndexed { idx, root ->
                            if (idx > 0) {
                                HorizontalDivider(
                                    color = c.borderSeparator,
                                    thickness = DsSpacing.borderHairline,
                                    modifier = Modifier.padding(horizontal = DsSpacing.cardPadding)
                                )
                            }
                            val rawFree = root.freeBytes?.takeIf { it > 0L }
                            val isDrive = root.kind == "drive" || root.kind == "volume"
                            val freeLabel = if (rawFree != null && (isDrive || idx == 0 || seenFreeBytes.add(rawFree))) {
                                seenFreeBytes.add(rawFree)
                                "${formatBytesShared(rawFree)} free"
                            } else {
                                null
                            }
                            SettingRow(
                                icon = rootIconFor(root),
                                iconTint = if (isDrive) c.iconAccent else c.textPrimary,
                                iconContainer = if (isDrive) c.bgAccentSubtle else c.bgNeutralSubtle,
                                title = root.label,
                                summary = freeLabel ?: if (root.permissionRequired) "Permission needed" else null,
                                onClick = { onSelectRoot(root) },
                                trailing = {
                                    QuickVectorIcon(
                                        kind = QuickIconKind.CHEVRON_RIGHT,
                                        tint = c.iconSubtle,
                                        size = 16.dp
                                    )
                                }
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ExplorerCategoryTile(
    label: String,
    icon: QuickIconKind,
    badgeBg: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val c = LocalDsColors.current
    Box(
        modifier = modifier
            .pressableScale(
                pressedScale = 0.96f,
                contentDesc = label,
                onClick = onClick
            )
            .liquidGlassCard(shape = DsShapes.card)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 14.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(40.dp)
                    .clip(DsShapes.control)
                    .background(badgeBg)
                    .border(
                        width = DsSpacing.borderHairline,
                        color = Color.White.copy(alpha = 0.24f),
                        shape = DsShapes.control
                    )
            ) {
                QuickVectorIcon(
                    kind = icon,
                    tint = c.iconOnCategory,
                    size = 20.dp,
                    filled = true
                )
            }
            Text(
                text = label,
                style = DsType.labelMd.copy(fontWeight = FontWeight.Medium),
                color = c.textPrimary,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center
            )
        }
    }
}

@Composable
private fun ExplorerCompactBrowseHeader(
    state: ExplorerUiState,
    breadcrumbs: List<ExplorerBreadcrumbSegment>,
    actions: ExplorerActions,
    onBackOrHome: () -> Unit,
    onGoHome: () -> Unit
) {
    val c = LocalDsColors.current
    var sortMenuOpen by remember { mutableStateOf(false) }
    var moreMenuOpen by remember { mutableStateOf(false) }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .liquidGlassCard(shape = DsShapes.card)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 6.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            ExplorerIconButton(
                icon = QuickIconKind.CHEVRON_LEFT,
                contentDesc = "Back",
                onClick = onBackOrHome
            )
            Row(
                modifier = Modifier
                    .weight(1f)
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                breadcrumbs.forEachIndexed { idx, seg ->
                    if (idx > 0) {
                        QuickVectorIcon(
                            kind = QuickIconKind.CHEVRON_RIGHT,
                            tint = c.iconSubtle,
                            size = 12.dp
                        )
                    }
                    val isLast = idx == breadcrumbs.lastIndex
                    Box(
                        modifier = Modifier
                            .defaultMinSize(minHeight = DsSpacing.touchTarget)
                            .clip(DsShapes.inner)
                            .clickable(role = Role.Button) {
                                if (!isLast || state.isSearchActive) {
                                    actions.onOpenDirectory(seg.path)
                                }
                            }
                            .padding(horizontal = 6.dp, vertical = 6.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = seg.label,
                            style = DsType.labelMd.copy(
                                fontWeight = if (isLast) FontWeight.SemiBold else FontWeight.Medium
                            ),
                            color = if (isLast) c.textPrimary else c.textSecondary,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                }
            }
            ExplorerIconButton(
                icon = if (state.viewMode == ExplorerViewMode.LIST) QuickIconKind.GRID else QuickIconKind.LIST,
                contentDesc = if (state.viewMode == ExplorerViewMode.LIST) "Switch to grid view" else "Switch to list view",
                onClick = {
                    val next = if (state.viewMode == ExplorerViewMode.LIST) {
                        ExplorerViewMode.GRID
                    } else {
                        ExplorerViewMode.LIST
                    }
                    actions.onSetViewMode(next)
                }
            )
            Box {
                ExplorerIconButton(
                    icon = QuickIconKind.SORT,
                    contentDesc = "Sort files",
                    onClick = { sortMenuOpen = true }
                )
                DropdownMenu(
                    expanded = sortMenuOpen,
                    onDismissRequest = { sortMenuOpen = false },
                    containerColor = c.surfaceOverlay
                ) {
                    ExplorerSortField.entries.forEach { field ->
                        val active = state.sortBy == field
                        val suffix = if (active) {
                            if (state.sortOrder == ExplorerSortOrder.ASC) " ↑" else " ↓"
                        } else ""
                        DropdownMenuItem(
                            text = {
                                Text(
                                    text = "${field.label}$suffix",
                                    color = if (active) c.textAccent else c.textPrimary,
                                    fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal
                                )
                            },
                            onClick = {
                                sortMenuOpen = false
                                actions.onSelectSort(field, null)
                            }
                        )
                    }
                }
            }
            Box {
                ExplorerIconButton(
                    icon = QuickIconKind.MORE_VERT,
                    contentDesc = "More actions",
                    onClick = { moreMenuOpen = true }
                )
                DropdownMenu(
                    expanded = moreMenuOpen,
                    onDismissRequest = { moreMenuOpen = false },
                    containerColor = c.surfaceOverlay
                ) {
                    DropdownMenuItem(
                        text = { Text("New folder", color = c.textPrimary) },
                        onClick = {
                            moreMenuOpen = false
                            actions.onOpenNewFolderDialog()
                        }
                    )
                    DropdownMenuItem(
                        text = {
                            Text(
                                text = if (state.showHidden) "Hide hidden files" else "Show hidden files",
                                color = c.textPrimary
                            )
                        },
                        onClick = {
                            moreMenuOpen = false
                            actions.onToggleShowHidden()
                        }
                    )
                    DropdownMenuItem(
                        text = { Text("Select all", color = c.textPrimary) },
                        onClick = {
                            moreMenuOpen = false
                            actions.onSelectAll()
                        }
                    )
                    DropdownMenuItem(
                        text = { Text("Refresh", color = c.textPrimary) },
                        onClick = {
                            moreMenuOpen = false
                            actions.onRefresh()
                        }
                    )
                    DropdownMenuItem(
                        text = { Text("All locations", color = c.textAccent) },
                        onClick = {
                            moreMenuOpen = false
                            onGoHome()
                        }
                    )
                }
            }
        }
    }
}

@Composable
private fun ExplorerToolbar(
    state: ExplorerUiState,
    breadcrumbs: List<ExplorerBreadcrumbSegment>,
    actions: ExplorerActions,
    isWide: Boolean
) {
    val c = LocalDsColors.current
    var sortMenuOpen by remember { mutableStateOf(false) }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .liquidGlassCard(shape = DsShapes.card)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            ExplorerIconButton(
                icon = QuickIconKind.CHEVRON_LEFT,
                contentDesc = "Back",
                enabled = state.canNavigateBack,
                onClick = actions.onNavigateBack
            )
            if (isWide) {
                ExplorerIconButton(
                    icon = QuickIconKind.CHEVRON_RIGHT,
                    contentDesc = "Forward",
                    enabled = state.canNavigateForward,
                    onClick = actions.onNavigateForward
                )
            }
            ExplorerIconButton(
                icon = QuickIconKind.ARROW_UP,
                contentDesc = "Parent folder",
                enabled = state.canNavigateUp,
                onClick = actions.onNavigateUp
            )

            Row(
                modifier = Modifier
                    .weight(1f)
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                breadcrumbs.forEachIndexed { idx, seg ->
                    if (idx > 0) {
                        QuickVectorIcon(
                            kind = QuickIconKind.CHEVRON_RIGHT,
                            tint = c.iconSubtle,
                            size = 12.dp
                        )
                    }
                    val isLast = idx == breadcrumbs.lastIndex
                    Box(
                        modifier = Modifier
                            .defaultMinSize(minHeight = DsSpacing.touchTarget)
                            .clip(DsShapes.inner)
                            .clickable(role = Role.Button) {
                                if (!isLast || state.isSearchActive) {
                                    actions.onOpenDirectory(seg.path)
                                }
                            }
                            .padding(horizontal = 7.dp, vertical = 6.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = seg.label,
                            style = DsType.labelMd.copy(
                                fontWeight = if (isLast) FontWeight.SemiBold else FontWeight.Medium
                            ),
                            color = if (isLast) c.textPrimary else c.textSecondary,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                }
            }

            ExplorerIconButton(
                icon = QuickIconKind.FOLDER_PLUS,
                contentDesc = "New folder",
                onClick = actions.onOpenNewFolderDialog
            )
            Box {
                ExplorerIconButton(
                    icon = QuickIconKind.SORT,
                    contentDesc = "Sort files",
                    onClick = { sortMenuOpen = true }
                )
                DropdownMenu(
                    expanded = sortMenuOpen,
                    onDismissRequest = { sortMenuOpen = false },
                    containerColor = c.surfaceOverlay
                ) {
                    ExplorerSortField.entries.forEach { field ->
                        val active = state.sortBy == field
                        val suffix = if (active) {
                            if (state.sortOrder == ExplorerSortOrder.ASC) " ↑" else " ↓"
                        } else ""
                        DropdownMenuItem(
                            text = {
                                Text(
                                    text = "${field.label}$suffix",
                                    color = if (active) c.textAccent else c.textPrimary,
                                    fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal
                                )
                            },
                            onClick = {
                                sortMenuOpen = false
                                actions.onSelectSort(field, null)
                            }
                        )
                    }
                }
            }
            ExplorerIconButton(
                icon = if (state.showHidden) QuickIconKind.EYE else QuickIconKind.EYE_OFF,
                contentDesc = if (state.showHidden) "Hide hidden files" else "Show hidden files",
                active = state.showHidden,
                onClick = actions.onToggleShowHidden
            )
            ExplorerIconButton(
                icon = if (state.viewMode == ExplorerViewMode.LIST) QuickIconKind.GRID else QuickIconKind.LIST,
                contentDesc = if (state.viewMode == ExplorerViewMode.LIST) "Switch to grid view" else "Switch to list view",
                onClick = {
                    val next = if (state.viewMode == ExplorerViewMode.LIST) {
                        ExplorerViewMode.GRID
                    } else {
                        ExplorerViewMode.LIST
                    }
                    actions.onSetViewMode(next)
                }
            )
            ExplorerIconButton(
                icon = QuickIconKind.REFRESH,
                contentDesc = "Refresh folder",
                onClick = actions.onRefresh
            )
        }
    }
}

@Composable
private fun ExplorerIconButton(
    icon: QuickIconKind,
    contentDesc: String,
    enabled: Boolean = true,
    active: Boolean = false,
    onClick: () -> Unit
) {
    val c = LocalDsColors.current
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(DsSpacing.touchTarget)
            .defaultMinSize(minWidth = DsSpacing.touchTarget, minHeight = DsSpacing.touchTarget)
            .clip(CircleShape)
            .background(if (active) c.bgAccentSubtle else Color.Transparent)
            .clickable(
                enabled = enabled,
                role = Role.Button,
                onClick = onClick
            )
            .semantics { contentDescription = contentDesc }
    ) {
        QuickVectorIcon(
            kind = icon,
            tint = when {
                !enabled -> c.textDisabled
                active -> c.iconAccent
                else -> c.iconDefault
            },
            size = 17.dp
        )
    }
}

@Composable
private fun ExplorerSearchBar(
    state: ExplorerUiState,
    focusRequester: FocusRequester,
    onQueryChange: (String) -> Unit,
    onClear: () -> Unit,
    onToggleSearchAll: (Boolean) -> Unit,
    placeholderText: String? = null
) {
    val c = LocalDsColors.current
    val focusManager = LocalFocusManager.current
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .liquidGlassCard(shape = DsShapes.pill)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = DsSpacing.touchTarget)
                .padding(horizontal = 14.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            QuickVectorIcon(
                kind = QuickIconKind.SEARCH,
                tint = if (state.isSearching) c.iconAccent else c.iconSubtle,
                size = 17.dp
            )
            Box(modifier = Modifier.weight(1f)) {
                if (state.searchQuery.isEmpty()) {
                    Text(
                        text = placeholderText ?: if (state.searchAllRoots) "Search all drives & folders…" else "Search current folder…",
                        style = DsType.bodyMd,
                        color = c.textTertiary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                BasicTextField(
                    value = state.searchQuery,
                    onValueChange = onQueryChange,
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { focusManager.clearFocus() }),
                    textStyle = DsType.bodyMd.copy(color = c.textPrimary),
                    cursorBrush = SolidColor(c.bgActionPrimary),
                    modifier = Modifier
                        .fillMaxWidth()
                        .focusRequester(focusRequester)
                        .semantics { contentDescription = "Search files" }
                )
            }
            if (state.isSearchActive) {
                val statusLabel = when {
                    state.isSearching -> "${state.searchHits.size} · ${state.searchScanned} scanned"
                    else -> "${state.searchHits.size} ${if (state.searchHits.size == 1) "hit" else "hits"}"
                }
                Text(
                    text = statusLabel,
                    style = DsType.labelSm.tnum(),
                    color = c.textSecondary,
                    maxLines = 1,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
                )
            }
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .defaultMinSize(minWidth = DsSpacing.touchTarget, minHeight = DsSpacing.touchTarget)
                    .clip(DsShapes.pill)
                    .semantics { toggleableState = ToggleableState(state.searchAllRoots) }
                    .clickable(role = Role.Switch) { onToggleSearchAll(!state.searchAllRoots) }
            ) {
                Surface(
                    color = if (state.searchAllRoots) c.bgAccentSubtle else c.surfaceSunken,
                    shape = DsShapes.pill,
                    border = BorderStroke(
                        DsSpacing.borderHairline,
                        if (state.searchAllRoots) c.borderAccent.copy(alpha = 0.55f) else c.borderSubtle
                    )
                ) {
                    Text(
                        text = if (state.searchAllRoots) "All roots" else "This folder",
                        style = DsType.labelSm.copy(fontWeight = FontWeight.SemiBold),
                        color = if (state.searchAllRoots) c.textAccent else c.textSecondary,
                        maxLines = 1,
                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 6.dp)
                    )
                }
            }
            if (state.searchQuery.isNotEmpty()) {
                ExplorerIconButton(
                    icon = QuickIconKind.CLOSE,
                    contentDesc = "Clear search",
                    onClick = onClear
                )
            }
        }
    }
}

@Composable
private fun ExplorerContentArea(
    state: ExplorerUiState,
    matchIndicesByPath: Map<String, List<Int>>,
    actions: ExplorerActions,
    bottomPadding: androidx.compose.ui.unit.Dp
) {
    val c = LocalDsColors.current
    val items = remember(state.isSearchActive, state.entries, state.searchHits) {
        state.displayEntries.distinctBy { it.path }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        if (state.isLoading || state.isSearching) {
            LinearProgressIndicator(
                color = c.bgActionPrimary,
                trackColor = c.bgNeutralSubtle,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 6.dp)
                    .height(2.5.dp)
                    .clip(CircleShape)
            )
        }

        when {
            !state.errorMessage.isNullOrBlank() && items.isEmpty() -> {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .padding(top = 12.dp, bottom = bottomPadding)
                ) {
                    EmptyState(
                        icon = QuickIconKind.WARNING,
                        title = "Cannot open folder",
                        message = state.errorMessage,
                        actionLabel = "Retry",
                        onActionClick = actions.onRefresh
                    )
                }
            }
            items.isEmpty() && !state.isLoading && !state.isSearching -> {
                val needsPerm = !state.permissionBannerMessage.isNullOrBlank() && !state.isSearchActive
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .padding(top = 12.dp, bottom = bottomPadding)
                ) {
                    EmptyState(
                        icon = when {
                            state.isSearchActive -> QuickIconKind.SEARCH
                            needsPerm -> QuickIconKind.SHIELD
                            else -> QuickIconKind.FOLDER
                        },
                        title = when {
                            state.isSearchActive -> "No matching files"
                            needsPerm -> "Storage access needed"
                            else -> "Folder is empty"
                        },
                        message = when {
                            state.isSearchActive -> "Try a shorter query or switch to All roots."
                            needsPerm -> state.permissionBannerMessage.orEmpty()
                            else -> "Create a new folder or navigate to another location."
                        },
                        actionLabel = when {
                            state.isSearchActive -> "Clear search"
                            needsPerm && actions.onRequestAllFilesAccess != null -> "Grant Access"
                            else -> "New folder"
                        },
                        onActionClick = when {
                            state.isSearchActive -> actions.onClearSearch
                            needsPerm && actions.onRequestAllFilesAccess != null -> actions.onRequestAllFilesAccess
                            else -> actions.onOpenNewFolderDialog
                        }
                    )
                }
            }
            state.viewMode == ExplorerViewMode.GRID -> {
                LazyVerticalGrid(
                    columns = GridCells.Adaptive(minSize = 148.dp),
                    contentPadding = PaddingValues(top = 2.dp, bottom = bottomPadding),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxSize()
                ) {
                    gridItems(items, key = { it.path }, contentType = { if (it.isDir) "folder" else "file" }) { entry ->
                        val isSelected = entry.path in state.selectedPaths
                        ExplorerGridCard(
                            entry = entry,
                            selected = isSelected,
                            matchIndices = matchIndicesByPath[entry.path].orEmpty(),
                            showParentPath = state.isSearchActive,
                            canUseTrash = state.canUseTrash,
                            onSelect = { actions.onToggleSelection(entry.path, false, true) },
                            onActivate = {
                                if (entry.isDir) {
                                    actions.onOpenDirectory(entry.path)
                                } else {
                                    actions.onToggleSelection(entry.path, false, true)
                                }
                            },
                            actions = actions
                        )
                    }
                }
            }
            else -> {
                LazyColumn(
                    contentPadding = PaddingValues(top = 2.dp, bottom = bottomPadding),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.fillMaxSize()
                ) {
                    items(items, key = { it.path }, contentType = { if (it.isDir) "folder" else "file" }) { entry ->
                        val isSelected = entry.path in state.selectedPaths
                        ExplorerListRow(
                            entry = entry,
                            selected = isSelected,
                            matchIndices = matchIndicesByPath[entry.path].orEmpty(),
                            showParentPath = state.isSearchActive,
                            canUseTrash = state.canUseTrash,
                            onToggleSelect = { actions.onToggleSelection(entry.path, false, true) },
                            onActivate = {
                                if (entry.isDir) {
                                    actions.onOpenDirectory(entry.path)
                                } else {
                                    actions.onToggleSelection(entry.path, false, true)
                                }
                            },
                            actions = actions
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ExplorerListRow(
    entry: ExplorerEntry,
    selected: Boolean,
    matchIndices: List<Int>,
    showParentPath: Boolean,
    canUseTrash: Boolean,
    onToggleSelect: () -> Unit,
    onActivate: () -> Unit,
    actions: ExplorerActions
) {
    val c = LocalDsColors.current
    val isDark = LocalIsDarkTheme.current
    var menuOpen by remember(entry.path) { mutableStateOf(false) }
    val catColor = entryCategoryColor(entry)

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(DsShapes.control)
            .background(
                when {
                    selected -> c.bgAccentSubtle.copy(alpha = if (isDark) 0.78f else 0.88f)
                    else -> c.surfaceRaised.copy(alpha = if (isDark) 0.78f else 0.88f)
                }
            )
            .border(
                width = if (selected) 1.dp else DsSpacing.borderHairline,
                color = if (selected) c.borderAccent.copy(alpha = 0.75f) else c.borderSubtle,
                shape = DsShapes.control
            )
            .semantics { this.selected = selected }
            .combinedClickable(
                role = Role.Button,
                onClick = onActivate,
                onLongClick = onToggleSelect
            )
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = DsSpacing.rowMinHeight)
                .padding(start = 4.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(DsSpacing.touchTarget)
                    .clip(CircleShape)
                    .semantics {
                        contentDescription = "Select ${entry.name}"
                        toggleableState = ToggleableState(selected)
                    }
                    .clickable(role = Role.Checkbox, onClick = onToggleSelect)
            ) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(22.dp)
                        .clip(CircleShape)
                        .background(if (selected) c.bgActionPrimary else c.surfaceSunken)
                        .border(
                            width = if (selected) 1.dp else 1.5.dp,
                            color = if (selected) c.bgActionPrimary else c.borderDefault,
                            shape = CircleShape
                        )
                ) {
                    if (selected) {
                        QuickVectorIcon(kind = QuickIconKind.CHECK, tint = c.iconOnAction, size = 13.dp)
                    }
                }
            }
            val (iconTint, iconBadgeBg) = explorerCategoryIconColors(
                category = entry.category,
                isDir = entry.isDir,
                selected = selected,
                colors = c,
                isDark = isDark
            )
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(36.dp)
                    .clip(DsShapes.inner)
                    .background(iconBadgeBg)
            ) {
                QuickVectorIcon(
                    kind = entryIconFor(entry),
                    tint = iconTint,
                    size = 18.dp,
                    filled = entry.isDir
                )
            }
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                val displayName = remember(entry.name, matchIndices, c.bgAccentSubtle, c.textAccent) {
                    highlightSearchMatches(
                        text = entry.name,
                        matchIndices = matchIndices,
                        highlightBg = c.bgAccentSubtle,
                        highlightFg = c.textAccent
                    )
                }
                Text(
                    text = displayName,
                    style = DsType.titleSm.copy(fontSize = 13.5.sp, fontWeight = FontWeight.Medium),
                    color = c.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                val metaParts = buildList {
                    if (entry.isDir) add("Folder") else add(formatBytesShared(entry.sizeBytes))
                    if (entry.isSymlink) add("Link")
                    entry.modifiedMs?.takeIf { it > 0L }?.let { add(formatTransferTimestamp(it)) }
                }
                Text(
                    text = if (showParentPath) {
                        val parent = entry.path.replace('\\', '/').substringBeforeLast('/', "")
                        if (parent.isNotEmpty()) "${metaParts.joinToString(" · ")} · $parent" else metaParts.joinToString(" · ")
                    } else {
                        metaParts.joinToString(" · ")
                    },
                    style = DsType.bodySm.tnum(),
                    color = c.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Box {
                ExplorerIconButton(
                    icon = QuickIconKind.MORE_VERT,
                    contentDesc = "Actions for ${entry.name}",
                    onClick = { menuOpen = true }
                )
                ExplorerEntryMenu(
                    expanded = menuOpen,
                    entry = entry,
                    canUseTrash = canUseTrash,
                    onDismiss = { menuOpen = false },
                    actions = actions
                )
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ExplorerGridCard(
    entry: ExplorerEntry,
    selected: Boolean,
    matchIndices: List<Int>,
    showParentPath: Boolean,
    canUseTrash: Boolean,
    onSelect: () -> Unit,
    onActivate: () -> Unit,
    actions: ExplorerActions
) {
    val c = LocalDsColors.current
    val isDark = LocalIsDarkTheme.current
    var menuOpen by remember(entry.path) { mutableStateOf(false) }
    val catColor = entryCategoryColor(entry)

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(DsShapes.card)
            .background(
                when {
                    selected -> c.bgAccentSubtle.copy(alpha = if (isDark) 0.78f else 0.88f)
                    else -> c.surfaceRaised.copy(alpha = if (isDark) 0.78f else 0.88f)
                }
            )
            .border(
                width = if (selected) 1.dp else DsSpacing.borderHairline,
                color = if (selected) c.borderAccent.copy(alpha = 0.75f) else c.borderSubtle,
                shape = DsShapes.card
            )
            .semantics { this.selected = selected }
            .combinedClickable(
                role = Role.Button,
                onClick = onActivate,
                onLongClick = onSelect
            )
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 8.dp, end = 8.dp, top = 8.dp, bottom = 12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(DsSpacing.touchTarget)
                        .clip(CircleShape)
                        .semantics {
                            contentDescription = "Select ${entry.name}"
                            toggleableState = ToggleableState(selected)
                        }
                        .clickable(role = Role.Checkbox, onClick = onSelect)
                ) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .size(22.dp)
                            .clip(CircleShape)
                            .background(if (selected) c.bgActionPrimary else c.surfaceSunken)
                            .border(
                                width = if (selected) 1.dp else 1.5.dp,
                                color = if (selected) c.bgActionPrimary else c.borderDefault,
                                shape = CircleShape
                            )
                    ) {
                        if (selected) {
                            QuickVectorIcon(kind = QuickIconKind.CHECK, tint = c.iconOnAction, size = 13.dp)
                        }
                    }
                }
                Box {
                    ExplorerIconButton(
                        icon = QuickIconKind.MORE_VERT,
                        contentDesc = "Actions for ${entry.name}",
                        onClick = { menuOpen = true }
                    )
                    ExplorerEntryMenu(
                        expanded = menuOpen,
                        entry = entry,
                        canUseTrash = canUseTrash,
                        onDismiss = { menuOpen = false },
                        actions = actions
                    )
                }
            }
            val (iconTint, iconBadgeBg) = explorerCategoryIconColors(
                category = entry.category,
                isDir = entry.isDir,
                selected = selected,
                colors = c,
                isDark = isDark
            )
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(48.dp)
                    .clip(DsShapes.tile)
                    .background(iconBadgeBg)
            ) {
                QuickVectorIcon(
                    kind = entryIconFor(entry),
                    tint = iconTint,
                    size = 24.dp,
                    filled = entry.isDir
                )
            }
            val displayName = remember(entry.name, matchIndices, c.bgAccentSubtle, c.textAccent) {
                highlightSearchMatches(
                    text = entry.name,
                    matchIndices = matchIndices,
                    highlightBg = c.bgAccentSubtle,
                    highlightFg = c.textAccent
                )
            }
            Text(
                text = displayName,
                style = DsType.labelMd.copy(fontWeight = FontWeight.SemiBold),
                color = c.textPrimary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center
            )
            Text(
                text = when {
                    showParentPath -> entry.extension.uppercase().ifEmpty { if (entry.isDir) "Folder" else "File" }
                    entry.isDir -> "Folder"
                    else -> formatBytesShared(entry.sizeBytes)
                },
                style = DsType.labelSm.tnum(),
                color = c.textSecondary,
                maxLines = 1
            )
        }
    }
}

@Composable
private fun ExplorerEntryMenu(
    expanded: Boolean,
    entry: ExplorerEntry,
    canUseTrash: Boolean,
    onDismiss: () -> Unit,
    actions: ExplorerActions
) {
    val c = LocalDsColors.current
    DropdownMenu(
        expanded = expanded,
        onDismissRequest = onDismiss,
        containerColor = c.surfaceOverlay
    ) {
        DropdownMenuItem(
            text = { Text("Send to Nearby", color = c.textPrimary) },
            onClick = { onDismiss(); actions.onSendToNearby(listOf(entry)) }
        )
        DropdownMenuItem(
            text = { Text("Add to Queue", color = c.textPrimary) },
            onClick = { onDismiss(); actions.onAddToQueue(listOf(entry)) }
        )
        DropdownMenuItem(
            text = { Text("Share via Link / QR", color = c.textPrimary) },
            onClick = { onDismiss(); actions.onShareViaLink(listOf(entry)) }
        )
        DropdownMenuItem(
            text = { Text(if (entry.isDir) "Open Folder" else "Open", color = c.textPrimary) },
            onClick = {
                onDismiss()
                if (entry.isDir) actions.onOpenDirectory(entry.path) else actions.onOpenExternal(entry)
            }
        )
        DropdownMenuItem(
            text = { Text("Reveal in File Manager", color = c.textPrimary) },
            onClick = { onDismiss(); actions.onRevealInFileManager(entry) }
        )
        DropdownMenuItem(
            text = { Text("Rename", color = c.textPrimary) },
            onClick = { onDismiss(); actions.onOpenRenameDialog(entry) }
        )
        DropdownMenuItem(
            text = { Text("Details & Size", color = c.textPrimary) },
            onClick = { onDismiss(); actions.onOpenDetails(entry) }
        )
        HorizontalDivider(color = c.borderSeparator)
        DropdownMenuItem(
            text = {
                Text(
                    if (canUseTrash) "Move to Trash" else "Delete",
                    color = c.textDanger
                )
            },
            onClick = { onDismiss(); actions.onOpenDeleteDialog(listOf(entry)) }
        )
    }
}

@Composable
private fun ExplorerSelectionActionBar(
    selectedEntries: List<ExplorerEntry>,
    canUseTrash: Boolean,
    isWide: Boolean,
    onSendToNearby: () -> Unit,
    onAddToQueue: () -> Unit,
    onShareViaLink: () -> Unit,
    onOpenOrReveal: () -> Unit,
    onRename: () -> Unit,
    onDetails: () -> Unit,
    onDelete: () -> Unit,
    onClearSelection: () -> Unit
) {
    val c = LocalDsColors.current
    val animatorsEnabled = LocalAnimatorsEnabled.current
    val single = selectedEntries.size == 1
    val totalBytes = remember(selectedEntries) { selectedEntries.sumOf { if (it.isDir) 0L else it.sizeBytes } }
    val summary = if (selectedEntries.size == 1) {
        selectedEntries.first().name
    } else {
        "${selectedEntries.size} selected" + if (totalBytes > 0L) " · ${formatBytesShared(totalBytes)}" else ""
    }
    var overflowOpen by remember { mutableStateOf(false) }

    Box(
        modifier = Modifier
            .widthIn(max = if (isWide) 920.dp else 560.dp)
            .fillMaxWidth()
            .liquidGlassChrome(shape = DsShapes.feature, shadowElevation = 14.dp)
    ) {
        if (isWide) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = summary,
                    style = DsType.labelMd.copy(
                        fontWeight = FontWeight.SemiBold).tnum(),
                    color = c.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.widthIn(max = 180.dp)
                )
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    PrimaryButton(
                        text = "Send",
                        icon = QuickIconKind.SEND,
                        onClick = onSendToNearby
                    )
                    SecondaryButton(
                        text = "Queue",
                        icon = QuickIconKind.PLUS,
                        onClick = onAddToQueue
                    )
                    SecondaryButton(
                        text = "Link / QR",
                        icon = QuickIconKind.QR_CODE,
                        onClick = onShareViaLink
                    )
                    if (single) {
                        ExplorerIconButton(
                            icon = QuickIconKind.EXTERNAL_OPEN,
                            contentDesc = "Reveal in file manager",
                            onClick = onOpenOrReveal
                        )
                        ExplorerIconButton(
                            icon = QuickIconKind.EDIT,
                            contentDesc = "Rename",
                            onClick = onRename
                        )
                        ExplorerIconButton(
                            icon = QuickIconKind.INFO,
                            contentDesc = "Details and folder size",
                            onClick = onDetails
                        )
                    }
                    ExplorerIconButton(
                        icon = QuickIconKind.TRASH,
                        contentDesc = if (canUseTrash) "Move to Trash" else "Delete",
                        onClick = onDelete
                    )
                }
                ExplorerIconButton(
                    icon = QuickIconKind.CLOSE,
                    contentDesc = "Clear selection",
                    onClick = onClearSelection
                )
            }
        } else {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Surface(
                    color = c.bgAccentSubtle,
                    shape = DsShapes.pill,
                    modifier = Modifier.weight(1f, fill = false)
                ) {
                    Text(
                        text = "${selectedEntries.size}",
                        style = DsType.labelSm.copy(
                            fontWeight = FontWeight.SemiBold).tnum(),
                        color = c.textAccent,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .padding(horizontal = 6.dp, vertical = 5.dp)
                            .semantics { contentDescription = "${selectedEntries.size} selected" }
                    )
                }
                LiquidGlassButton(
                    onClick = onSendToNearby,
                    animatorsEnabled = animatorsEnabled,
                    shape = DsShapes.pill,
                    tint = c.bgActionPrimary,
                    shadowElevation = 6.dp,
                    horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                    modifier = Modifier.defaultMinSize(minHeight = DsSpacing.touchTarget)
                ) {
                    QuickVectorIcon(
                        kind = QuickIconKind.SEND,
                        tint = c.iconOnAction,
                        size = 15.dp,
                        filled = true
                    )
                    Text(
                        text = "Send",
                        style = DsType.labelMd.copy(fontWeight = FontWeight.SemiBold),
                        color = c.textOnAction,
                        maxLines = 1
                    )
                }
                ExplorerIconButton(
                    icon = QuickIconKind.PLUS,
                    contentDesc = "Add to Queue",
                    onClick = onAddToQueue
                )
                ExplorerIconButton(
                    icon = QuickIconKind.QR_CODE,
                    contentDesc = "Share via Link / QR",
                    onClick = onShareViaLink
                )
                Box {
                    ExplorerIconButton(
                        icon = QuickIconKind.MORE_VERT,
                        contentDesc = "More selection actions",
                        onClick = { overflowOpen = true }
                    )
                    DropdownMenu(
                        expanded = overflowOpen,
                        onDismissRequest = { overflowOpen = false },
                        containerColor = c.surfaceOverlay
                    ) {
                        if (single) {
                            DropdownMenuItem(
                                text = { Text("Reveal in File Manager", color = c.textPrimary) },
                                onClick = { overflowOpen = false; onOpenOrReveal() }
                            )
                            DropdownMenuItem(
                                text = { Text("Rename", color = c.textPrimary) },
                                onClick = { overflowOpen = false; onRename() }
                            )
                            DropdownMenuItem(
                                text = { Text("Details & Size", color = c.textPrimary) },
                                onClick = { overflowOpen = false; onDetails() }
                            )
                            HorizontalDivider(color = c.borderSeparator)
                        }
                        DropdownMenuItem(
                            text = {
                                Text(
                                    if (canUseTrash) "Move to Trash" else "Delete",
                                    color = c.textDanger
                                )
                            },
                            onClick = { overflowOpen = false; onDelete() }
                        )
                    }
                }
                ExplorerIconButton(
                    icon = QuickIconKind.CLOSE,
                    contentDesc = "Clear selection",
                    onClick = onClearSelection
                )
            }
        }
    }
}

@Composable
private fun ExplorerNewFolderDialog(
    parentPath: String,
    inProgress: Boolean,
    errorText: String?,
    onDismiss: () -> Unit,
    onCreate: (String) -> Unit
) {
    val c = LocalDsColors.current
    var name by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = { if (!inProgress) onDismiss() },
        containerColor = c.surfaceOverlay,
        shape = DsShapes.feature,
        title = { Text("New folder", color = c.textPrimary, style = DsType.titleMd) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = parentPath,
                    style = DsType.labelSm,
                    color = c.textSecondary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    singleLine = true,
                    label = { Text("Folder name") },
                    colors = glideTextFieldColors(),
                    shape = DsShapes.control,
                    modifier = Modifier.fillMaxWidth()
                )
                if (!errorText.isNullOrBlank()) {
                    Text(
                        text = errorText,
                        style = DsType.bodySm,
                        color = c.textDanger,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
                    )
                }
            }
        },
        confirmButton = {
            Button(
                enabled = !inProgress && name.trim().isNotEmpty(),
                onClick = { onCreate(name.trim()) },
                colors = ButtonDefaults.buttonColors(
                    containerColor = c.bgActionPrimary,
                    contentColor = c.textOnAction
                ),
                shape = CircleShape,
                modifier = Modifier.defaultMinSize(minHeight = DsSpacing.touchTarget)
            ) {
                Text("Create", fontWeight = FontWeight.SemiBold)
            }
        },
        dismissButton = {
            TextButton(
                enabled = !inProgress,
                onClick = onDismiss,
                modifier = Modifier.defaultMinSize(minHeight = DsSpacing.touchTarget)
            ) {
                Text("Cancel", color = c.textSecondary)
            }
        }
    )
}

@Composable
private fun ExplorerRenameDialog(
    entry: ExplorerEntry,
    inProgress: Boolean,
    errorText: String?,
    onDismiss: () -> Unit,
    onRename: (String) -> Unit
) {
    val c = LocalDsColors.current
    var name by remember(entry.path) { mutableStateOf(entry.name) }
    AlertDialog(
        onDismissRequest = { if (!inProgress) onDismiss() },
        containerColor = c.surfaceOverlay,
        shape = DsShapes.feature,
        title = { Text("Rename", color = c.textPrimary, style = DsType.titleMd) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    singleLine = true,
                    label = { Text("New name") },
                    colors = glideTextFieldColors(),
                    shape = DsShapes.control,
                    modifier = Modifier.fillMaxWidth()
                )
                if (!errorText.isNullOrBlank()) {
                    Text(
                        text = errorText,
                        style = DsType.bodySm,
                        color = c.textDanger,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
                    )
                }
            }
        },
        confirmButton = {
            Button(
                enabled = !inProgress && name.trim().isNotEmpty(),
                onClick = { onRename(name.trim()) },
                colors = ButtonDefaults.buttonColors(
                    containerColor = c.bgActionPrimary,
                    contentColor = c.textOnAction
                ),
                shape = CircleShape,
                modifier = Modifier.defaultMinSize(minHeight = DsSpacing.touchTarget)
            ) {
                Text("Rename", fontWeight = FontWeight.SemiBold)
            }
        },
        dismissButton = {
            TextButton(
                enabled = !inProgress,
                onClick = onDismiss,
                modifier = Modifier.defaultMinSize(minHeight = DsSpacing.touchTarget)
            ) {
                Text("Cancel", color = c.textSecondary)
            }
        }
    )
}

@Composable
private fun ExplorerDeleteConfirmDialog(
    targets: List<ExplorerEntry>,
    canUseTrash: Boolean,
    inProgress: Boolean,
    errorText: String?,
    onDismiss: () -> Unit,
    onConfirm: (useTrash: Boolean) -> Unit
) {
    val c = LocalDsColors.current
    val count = targets.size
    val label = if (count == 1) "\"${targets.first().name}\"" else "$count items"
    AlertDialog(
        onDismissRequest = { if (!inProgress) onDismiss() },
        containerColor = c.surfaceOverlay,
        shape = DsShapes.feature,
        title = {
            Text(
                text = if (canUseTrash) "Move to Trash?" else "Delete permanently?",
                color = c.textPrimary,
                style = DsType.titleMd
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = if (canUseTrash) {
                        "$label will be moved to Trash."
                    } else {
                        "$label will be permanently deleted. This cannot be undone."
                    },
                    color = c.textSecondary,
                    style = DsType.bodyMd
                )
                if (!errorText.isNullOrBlank()) {
                    Text(
                        text = errorText,
                        style = DsType.bodySm,
                        color = c.textDanger,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
                    )
                }
            }
        },
        confirmButton = {
            Button(
                enabled = !inProgress,
                onClick = { onConfirm(canUseTrash) },
                colors = ButtonDefaults.buttonColors(
                    containerColor = c.textDanger,
                    contentColor = c.textOnDanger
                ),
                shape = CircleShape,
                modifier = Modifier.defaultMinSize(minHeight = DsSpacing.touchTarget)
            ) {
                Text(if (canUseTrash) "Move to Trash" else "Delete", fontWeight = FontWeight.SemiBold)
            }
        },
        dismissButton = {
            TextButton(
                enabled = !inProgress,
                onClick = onDismiss,
                modifier = Modifier.defaultMinSize(minHeight = DsSpacing.touchTarget)
            ) {
                Text("Cancel", color = c.textSecondary)
            }
        }
    )
}

@Composable
private fun ExplorerDetailsDialog(
    details: ExplorerDetails,
    loading: Boolean,
    errorText: String?,
    folderSizeProgress: ExplorerDirSizeProgress?,
    onSend: () -> Unit,
    onShareLink: () -> Unit,
    onReveal: () -> Unit,
    onDismiss: () -> Unit
) {
    val c = LocalDsColors.current
    val entry = details.entry
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = c.surfaceOverlay,
        shape = DsShapes.feature,
        title = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                QuickVectorIcon(
                    kind = entryIconFor(entry),
                    tint = entryCategoryColor(entry),
                    size = 20.dp,
                    filled = entry.isDir
                )
                Text(
                    text = entry.name,
                    style = DsType.titleMd,
                    color = c.textPrimary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 360.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (loading) {
                    LinearProgressIndicator(
                        color = c.bgActionPrimary,
                        trackColor = c.bgNeutralSubtle,
                        modifier = Modifier.fillMaxWidth().height(2.5.dp)
                    )
                }
                if (!errorText.isNullOrBlank()) {
                    Text(
                        text = errorText,
                        style = DsType.bodySm,
                        color = c.textDanger,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
                    )
                }
                DetailKeyValue("Type", if (entry.isDir) "Folder" else details.mimeHint)
                DetailKeyValue("Path", entry.path, monospace = true)
                details.canonicalPath?.takeIf { it != entry.path }?.let {
                    DetailKeyValue("Real path", it, monospace = true)
                }
                details.symlinkTarget?.let {
                    DetailKeyValue("Target", it, monospace = true)
                }
                if (entry.isDir && folderSizeProgress != null) {
                    val sizeText = buildString {
                        append(formatBytesShared(folderSizeProgress.bytes))
                        append(" · ${folderSizeProgress.files} files, ${folderSizeProgress.dirs} folders")
                        if (!folderSizeProgress.done) append(" (calculating…)")
                    }
                    DetailKeyValue("Size", sizeText)
                    if (!folderSizeProgress.done) {
                        LinearProgressIndicator(
                            color = c.bgActionPrimary,
                            trackColor = c.bgNeutralSubtle,
                            modifier = Modifier.fillMaxWidth().height(2.dp)
                        )
                    }
                } else {
                    DetailKeyValue("Size", formatBytesShared(entry.sizeBytes))
                }
                details.itemCount?.let { DetailKeyValue("Direct items", it.toString()) }
                entry.modifiedMs?.takeIf { it > 0L }?.let {
                    DetailKeyValue("Modified", formatTransferTimestamp(it))
                }
                details.createdMs?.takeIf { it > 0L }?.let {
                    DetailKeyValue("Created", formatTransferTimestamp(it))
                }
                details.permissionsMode?.let { mode ->
                    DetailKeyValue("Permissions", mode.toString(8).padStart(4, '0'), monospace = true)
                }
                Row(
                    modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    SecondaryButton(
                        text = "Reveal",
                        icon = QuickIconKind.EXTERNAL_OPEN,
                        onClick = onReveal,
                        modifier = Modifier.weight(1f)
                    )
                    SecondaryButton(
                        text = "Link / QR",
                        icon = QuickIconKind.QR_CODE,
                        onClick = onShareLink,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = onSend,
                colors = ButtonDefaults.buttonColors(
                    containerColor = c.bgActionPrimary,
                    contentColor = c.textOnAction
                ),
                shape = CircleShape,
                modifier = Modifier.defaultMinSize(minHeight = DsSpacing.touchTarget)
            ) {
                Text("Send", fontWeight = FontWeight.SemiBold)
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.defaultMinSize(minHeight = DsSpacing.touchTarget)
            ) {
                Text("Close", color = c.textSecondary)
            }
        }
    )
}

@Composable
private fun DetailKeyValue(label: String, value: String, monospace: Boolean = false) {
    val c = LocalDsColors.current
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(label, style = DsType.labelSm.copy(fontWeight = FontWeight.SemiBold), color = c.textTertiary)
        Text(
            text = value,
            style = if (monospace) {
                DsType.bodySm.copy(fontFamily = FontFamily.Monospace)
            } else {
                DsType.bodySm.tnum()
            },
            color = c.textPrimary
        )
    }
}

private fun highlightSearchMatches(
    text: String,
    matchIndices: List<Int>,
    highlightBg: Color,
    highlightFg: Color
): AnnotatedString {
    if (matchIndices.isEmpty() || text.isEmpty()) return AnnotatedString(text)
    val style = SpanStyle(
        color = highlightFg,
        background = highlightBg,
        fontWeight = FontWeight.Bold
    )
    return buildAnnotatedString {
        append(text)
        for (rawIdx in matchIndices) {
            if (rawIdx in text.indices) {
                addStyle(style, rawIdx, rawIdx + 1)
            }
        }
    }
}

private fun rootIconFor(root: ExplorerRoot): QuickIconKind = when {
    root.kind == "drive" || root.kind == "volume" -> QuickIconKind.DRIVE
    root.id == "pictures" -> QuickIconKind.IMAGE
    root.id == "movies" || root.id == "videos" -> QuickIconKind.VIDEO
    root.id == "music" -> QuickIconKind.AUDIO
    root.id == "documents" -> QuickIconKind.DOC
    root.id == "downloads" -> QuickIconKind.DOWNLOAD
    else -> QuickIconKind.FOLDER
}

private fun categoryIconFor(category: ExplorerCategory): QuickIconKind = when (category) {
    ExplorerCategory.ALL -> QuickIconKind.GRID
    ExplorerCategory.IMAGES -> QuickIconKind.IMAGE
    ExplorerCategory.VIDEOS -> QuickIconKind.VIDEO
    ExplorerCategory.DOCUMENTS -> QuickIconKind.DOC
    ExplorerCategory.AUDIO -> QuickIconKind.AUDIO
    ExplorerCategory.ARCHIVES -> QuickIconKind.ARCHIVE
    ExplorerCategory.FOLDERS -> QuickIconKind.FOLDER
}

private fun entryIconFor(entry: ExplorerEntry): QuickIconKind = when {
    entry.isDir -> QuickIconKind.FOLDER
    entry.category == ExplorerCategory.IMAGES -> QuickIconKind.IMAGE
    entry.category == ExplorerCategory.VIDEOS -> QuickIconKind.VIDEO
    entry.category == ExplorerCategory.DOCUMENTS -> QuickIconKind.DOC
    entry.category == ExplorerCategory.AUDIO -> QuickIconKind.AUDIO
    entry.category == ExplorerCategory.ARCHIVES -> QuickIconKind.ARCHIVE
    else -> QuickIconKind.DOC
}

internal fun explorerCategoryIconColors(
    category: ExplorerCategory,
    isDir: Boolean,
    selected: Boolean,
    colors: DsColors,
    isDark: Boolean
): Pair<Color, Color> {
    val catColor = when {
        isDir -> colors.catBlue
        category == ExplorerCategory.IMAGES -> colors.catBlue
        category == ExplorerCategory.VIDEOS -> colors.catPink
        category == ExplorerCategory.DOCUMENTS -> colors.catGreen
        category == ExplorerCategory.AUDIO -> colors.catAmber
        category == ExplorerCategory.ARCHIVES -> colors.catIndigo
        else -> colors.catTeal
    }
    if (selected && isDark && !isDir && category == ExplorerCategory.ARCHIVES) {
        return colors.iconOnCategory to catColor
    }
    val tint = when {
        (isDir || category == ExplorerCategory.IMAGES) && isDark -> colors.iconAccent
        category == ExplorerCategory.DOCUMENTS && !isDark -> colors.textSuccess
        category == ExplorerCategory.AUDIO && !isDark -> colors.textWarning
        else -> catColor
    }
    return tint to catColor.copy(alpha = 0.14f)
}

@Composable
private fun entryCategoryColor(entry: ExplorerEntry): Color {
    val c = LocalDsColors.current
    return when {
        entry.isDir -> c.catBlue
        entry.category == ExplorerCategory.IMAGES -> c.catBlue
        entry.category == ExplorerCategory.VIDEOS -> c.catPink
        entry.category == ExplorerCategory.DOCUMENTS -> c.catGreen
        entry.category == ExplorerCategory.AUDIO -> c.catAmber
        entry.category == ExplorerCategory.ARCHIVES -> c.catIndigo
        else -> c.catTeal
    }
}
