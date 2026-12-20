package io.github.jakharamit44.glidedrop

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import ds.tokens.DsShapes
import ds.tokens.DsSpacing
import ds.tokens.DsType
import ds.tokens.LocalDsColors
import ds.tokens.LocalScrollBottomInset
import ds.tokens.liquidGlassCard
import ds.tokens.liquidGlassChrome

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TransfersHistoryScreen(
    items: List<ReceivedItem>,
    filter: Int,
    query: String,
    windowClass: GlideWindowClass,
    maxContentWidthDp: Float,
    onQueryChange: (String) -> Unit,
    onFilterChange: (Int) -> Unit,
    onCanOpenOrShareHistoryItem: (ReceivedItem) -> Boolean,
    onOpenItem: (ReceivedItem) -> Unit,
    onShareItem: (ReceivedItem) -> Unit,
    onCopyText: (String) -> Unit,
    onCopyReceivedItem: ((ReceivedItem) -> Unit)? = null,
    onRequestClearAll: (Int) -> Unit
) {
    val c = LocalDsColors.current
    val animatorsEnabled = rememberPlatformAnimatorsEnabled()
    val isWide = windowClass == GlideWindowClass.EXPANDED
    val horizPad = if (isWide) DsSpacing.screenHorizontalWide else DsSpacing.screenHorizontalCompact

    val rxTotalCount = remember(items) { items.count { !it.isOutgoing } }
    val txTotalCount = remember(items) { items.count { it.isOutgoing } }

    val filtered = remember(items, filter, query) {
        val q = query.trim()
        items.filter { item ->
            val dirMatch = when (filter) {
                1 -> !item.isOutgoing
                2 -> item.isOutgoing
                else -> true
            }
            val qMatch = q.isEmpty() ||
                item.title.contains(q, ignoreCase = true) ||
                item.peerName.contains(q, ignoreCase = true) ||
                item.pathOrUrl.contains(q, ignoreCase = true) ||
                (item.textContent?.contains(q, ignoreCase = true) == true)
            dirMatch && qMatch
        }
    }

    val startOfTodayMs = remember(filtered) { startOfLocalDayMillis() }
    val groupedByDate = remember(filtered, startOfTodayMs) {
        // Assign stable keys counting identical items oldest-first so prepending transfers preserves existing item keys.
        val counts = HashMap<String, Int>(filtered.size)
        val keyedFromOldest = ArrayList<Pair<String, ReceivedItem>>(filtered.size)
        for (i in filtered.indices.reversed()) {
            val item = filtered[i]
            val baseKey = "${item.timestampMs}:${item.isOutgoing}:${item.title}:${item.pathOrUrl}"
            val seq = (counts[baseKey] ?: 0) + 1
            counts[baseKey] = seq
            keyedFromOldest.add("$baseKey#$seq" to item)
        }
        keyedFromOldest.reverse()
        val buckets = linkedMapOf<String, MutableList<Pair<String, ReceivedItem>>>()
        keyedFromOldest.forEach { keyedItem ->
            val label = historyDateBucketShared(keyedItem.second.timestampMs, startOfTodayMs)
            buckets.getOrPut(label) { mutableListOf() }.add(keyedItem)
        }
        buckets.entries.map { it.key to it.value.toList() }
    }

    @Composable
    fun HistoryItemRow(
        item: ReceivedItem,
        modifier: Modifier = Modifier,
        asCard: Boolean = false
    ) {
        var menuExpanded by remember(item) { mutableStateOf(false) }
        val canOpen = onCanOpenOrShareHistoryItem(item)
        val isTextOrUrl = item.isUrl || !item.textContent.isNullOrBlank() || !canOpen
        val copyItem = {
            val cb = onCopyReceivedItem
            if (cb != null) {
                cb(item)
            } else {
                onCopyText(receivedItemCopyPayload(item))
            }
        }
        val dirBadgeColor = if (item.isOutgoing) c.bgActionPrimary else c.bgSuccessBold

        @Composable
        fun RowContent() {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = DsSpacing.rowMinHeight)
                    .pressableScale(pressedScale = 0.985f, role = Role.Button) {
                        if (canOpen) onOpenItem(item) else copyItem()
                    }
                    .padding(start = DsSpacing.cardPadding, top = 10.dp, bottom = 10.dp, end = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(DsSpacing.space3)
            ) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(40.dp)
                        .clip(RoundedCornerShape(11.dp))
                        .background(
                            Brush.verticalGradient(
                                listOf(dirBadgeColor, dirBadgeColor.copy(alpha = 0.82f))
                            )
                        )
                ) {
                    QuickVectorIcon(
                        kind = if (item.isOutgoing) QuickIconKind.UPLOAD else QuickIconKind.DOWNLOAD,
                        tint = Color.White,
                        size = 18.dp,
                        filled = true
                    )
                }
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Text(
                        text = middleTruncateShared(item.title, 40),
                        style = DsType.titleSm.copy(fontWeight = FontWeight.SemiBold),
                        color = c.textPrimary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    val textPreview = item.textContent?.trim()?.takeIf { it.isNotEmpty() && it != item.title }
                    if (textPreview != null) {
                        Text(
                            text = textPreview,
                            style = DsType.bodySm,
                            color = c.textSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    val directionPrefix = if (item.isOutgoing) "To" else "From"
                    val stateLabel = if (item.isOutgoing) "Sent" else "Received"
                    val sizeText = if (item.sizeBytes > 0L) " · ${formatBytesShared(item.sizeBytes)}" else ""
                    Text(
                        text = "$directionPrefix ${item.peerName}$sizeText",
                        style = DsType.bodySm.copy(fontFeatureSettings = "tnum"),
                        color = c.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "${formatTransferTimestamp(item.timestampMs)} · $stateLabel",
                        style = DsType.labelSm.copy(fontFeatureSettings = "tnum"),
                        color = if (item.isOutgoing) c.textAccent else c.textSuccess,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                if (isTextOrUrl) {
                    Box(
                        modifier = Modifier
                            .size(DsSpacing.touchTarget)
                            .clip(CircleShape)
                            .pressableScale(
                                contentDesc = if (item.isUrl) "Copy link for ${item.title}" else "Copy text for ${item.title}",
                                onClick = copyItem
                            ),
                        contentAlignment = Alignment.Center
                    ) {
                        QuickVectorIcon(kind = QuickIconKind.COPY, tint = c.iconAccent, size = 18.dp)
                    }
                }

                Box {
                    Box(
                        modifier = Modifier
                            .size(DsSpacing.touchTarget)
                            .clip(CircleShape)
                            .pressableScale(
                                contentDesc = "Actions for ${item.title}",
                                onClick = { menuExpanded = true }
                            ),
                        contentAlignment = Alignment.Center
                    ) {
                        QuickVectorIcon(kind = QuickIconKind.MORE_VERT, tint = c.iconSubtle, size = 18.dp)
                    }
                    DropdownMenu(
                        expanded = menuExpanded,
                        onDismissRequest = { menuExpanded = false },
                        containerColor = c.surfaceOverlay
                    ) {
                        if (canOpen) {
                            DropdownMenuItem(
                                text = { Text("Open", color = c.textPrimary) },
                                onClick = {
                                    menuExpanded = false
                                    onOpenItem(item)
                                }
                            )
                            DropdownMenuItem(
                                text = { Text("Share", color = c.textPrimary) },
                                onClick = {
                                    menuExpanded = false
                                    onShareItem(item)
                                }
                            )
                        }
                        if (item.isUrl) {
                            DropdownMenuItem(
                                text = { Text("Copy link", color = c.textPrimary) },
                                onClick = {
                                    menuExpanded = false
                                    copyItem()
                                }
                            )
                        } else if (!item.textContent.isNullOrBlank()) {
                            DropdownMenuItem(
                                text = { Text("Copy text", color = c.textPrimary) },
                                onClick = {
                                    menuExpanded = false
                                    copyItem()
                                }
                            )
                        } else {
                            DropdownMenuItem(
                                text = { Text("Copy name", color = c.textPrimary) },
                                onClick = {
                                    menuExpanded = false
                                    copyItem()
                                }
                            )
                        }
                    }
                }
            }
        }

        if (asCard) {
            Box(
                modifier = modifier.liquidGlassCard(shape = DsShapes.card)
            ) {
                RowContent()
            }
        } else {
            Box(modifier = modifier) {
                RowContent()
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = horizPad, vertical = DsSpacing.space3),
        verticalArrangement = Arrangement.spacedBy(DsSpacing.space3)
    ) {
        if (isWide) {
            val rxItems = remember(items) { items.filter { !it.isOutgoing } }
            val txItems = remember(items) { items.filter { it.isOutgoing } }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(DsSpacing.space3)
            ) {
                GroupedSectionCard(modifier = Modifier.weight(1f)) {
                    Column(
                        modifier = Modifier.padding(DsSpacing.cardPadding),
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        Text("Received", style = DsType.labelMd, color = c.textSuccess)
                        Text(
                            text = formatBytesShared(rxItems.sumOf { it.sizeBytes }),
                            style = DsType.titleLg.copy(fontFeatureSettings = "tnum"),
                            color = c.textPrimary
                        )
                        Text(
                            text = "${rxItems.size} ${if (rxItems.size == 1) "item" else "items"}",
                            style = DsType.bodySm.copy(fontFeatureSettings = "tnum"),
                            color = c.textSecondary
                        )
                    }
                }
                GroupedSectionCard(modifier = Modifier.weight(1f)) {
                    Column(
                        modifier = Modifier.padding(DsSpacing.cardPadding),
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        Text("Sent", style = DsType.labelMd, color = c.textAccent)
                        Text(
                            text = formatBytesShared(txItems.sumOf { it.sizeBytes }),
                            style = DsType.titleLg.copy(fontFeatureSettings = "tnum"),
                            color = c.textPrimary
                        )
                        Text(
                            text = "${txItems.size} ${if (txItems.size == 1) "item" else "items"}",
                            style = DsType.bodySm.copy(fontFeatureSettings = "tnum"),
                            color = c.textSecondary
                        )
                    }
                }
            }
        }

        Box(
            contentAlignment = Alignment.CenterStart,
            modifier = Modifier
                .fillMaxWidth()
                .height(50.dp)
                .liquidGlassChrome(shape = CircleShape, shadowElevation = 8.dp)
                .padding(horizontal = 16.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                QuickVectorIcon(kind = QuickIconKind.SEARCH, tint = c.iconSubtle, size = 17.dp)
                Box(
                    modifier = Modifier.weight(1f),
                    contentAlignment = Alignment.CenterStart
                ) {
                    if (query.isEmpty()) {
                        Text(
                            text = "Search files or devices",
                            style = DsType.bodyMd,
                            color = c.textTertiary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    BasicTextField(
                        value = query,
                        onValueChange = onQueryChange,
                        singleLine = true,
                        textStyle = DsType.bodyMd.copy(color = c.textPrimary),
                        cursorBrush = SolidColor(c.bgActionPrimary),
                        modifier = Modifier
                            .fillMaxWidth()
                            .semantics { contentDescription = "Search files or devices" }
                    )
                }
                AnimatedVisibility(
                    visible = query.isNotEmpty(),
                    enter = if (animatorsEnabled) {
                        fadeIn(tween(130)) + scaleIn(initialScale = 0.85f, animationSpec = tween(130))
                    } else {
                        EnterTransition.None
                    },
                    exit = if (animatorsEnabled) {
                        fadeOut(tween(110)) + scaleOut(targetScale = 0.85f, animationSpec = tween(110))
                    } else {
                        ExitTransition.None
                    }
                ) {
                    Box(
                        modifier = Modifier
                            .defaultMinSize(minWidth = DsSpacing.touchTarget, minHeight = DsSpacing.touchTarget)
                            .clip(CircleShape)
                            .pressableScale(contentDesc = "Clear search") { onQueryChange("") },
                        contentAlignment = Alignment.Center
                    ) {
                        QuickVectorIcon(kind = QuickIconKind.CLOSE, tint = c.iconSubtle, size = 13.dp)
                    }
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            FlowRow(
                modifier = Modifier.weight(1f),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                FilterChipPill("All (${items.size})", filter == 0) { onFilterChange(0) }
                FilterChipPill("Received ($rxTotalCount)", filter == 1) { onFilterChange(1) }
                FilterChipPill("Sent ($txTotalCount)", filter == 2) { onFilterChange(2) }
            }
            if (items.isNotEmpty()) {
                Box(
                    modifier = Modifier
                        .defaultMinSize(minWidth = DsSpacing.touchTarget, minHeight = 36.dp)
                        .pressableScale(role = Role.Button) { onRequestClearAll(filter) }
                        .liquidGlassChrome(
                            shape = CircleShape,
                            tintColor = c.bgErrorSubtle,
                            shadowElevation = 4.dp
                        )
                        .padding(horizontal = 13.dp, vertical = 7.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "Clear",
                        style = DsType.labelMd.copy(fontWeight = FontWeight.SemiBold),
                        color = c.textDanger
                    )
                }
            }
        }

        if (filtered.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                contentAlignment = Alignment.Center
            ) {
                EmptyState(
                    icon = if (items.isEmpty()) QuickIconKind.HISTORY else QuickIconKind.SEARCH,
                    title = if (items.isEmpty()) "No transfer history yet" else "No matching transfers",
                    message = if (items.isEmpty()) {
                        "Completed incoming and outgoing transfers appear here."
                    } else {
                        "Try another filename, device name, or filter."
                    },
                    actionLabel = if (query.isNotEmpty() || filter != 0) "Reset filters" else null,
                    onActionClick = if (query.isNotEmpty() || filter != 0) {
                        {
                            onQueryChange("")
                            onFilterChange(0)
                        }
                    } else {
                        null
                    }
                )
            }
        } else if (isWide) {
            val colCount = if (maxContentWidthDp >= 1140f) 3 else 2
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                contentPadding = PaddingValues(bottom = DsSpacing.space4),
                verticalArrangement = Arrangement.spacedBy(DsSpacing.space3)
            ) {
                groupedByDate.forEach { (bucketLabel, bucketItems) ->
                    item(key = "header:$bucketLabel") {
                        Text(
                            text = bucketLabel,
                            style = DsType.titleSm,
                            color = c.textSecondary,
                            modifier = Modifier.padding(top = 6.dp, bottom = 2.dp)
                        )
                    }
                    val chunked = bucketItems.chunked(colCount)
                    items(
                        items = chunked,
                        key = { row ->
                            "grid:$bucketLabel:${row.first().first}"
                        }
                    ) { row ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .let { mod -> if (animatorsEnabled) mod.animateItem() else mod },
                            horizontalArrangement = Arrangement.spacedBy(DsSpacing.space3)
                        ) {
                            for (colIdx in 0 until colCount) {
                                if (colIdx < row.size) {
                                    HistoryItemRow(
                                        item = row[colIdx].second,
                                        asCard = true,
                                        modifier = Modifier.weight(1f)
                                    )
                                } else {
                                    Spacer(modifier = Modifier.weight(1f))
                                }
                            }
                        }
                    }
                }
            }
        } else {
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                contentPadding = PaddingValues(bottom = LocalScrollBottomInset.current)
            ) {
                groupedByDate.forEach { (bucketLabel, bucketItems) ->
                    item(key = "header:$bucketLabel") {
                        Text(
                            text = bucketLabel,
                            style = DsType.titleSm,
                            color = c.textSecondary,
                            modifier = Modifier.padding(start = 4.dp, top = 8.dp, bottom = 6.dp)
                        )
                    }
                    items(
                        items = bucketItems,
                        key = { (entryKey, _) ->
                            "item:$bucketLabel:$entryKey"
                        }
                    ) { (_, entry) ->
                        HistoryItemRow(
                            item = entry,
                            asCard = true,
                            modifier = Modifier
                                .fillMaxWidth()
                                .let { mod -> if (animatorsEnabled) mod.animateItem() else mod }
                                .padding(bottom = DsSpacing.space2)
                        )
                    }
                }
            }
        }
    }
}
