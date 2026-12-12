package com.recordcollection.app.ui.albums

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.SyncProblem
import androidx.compose.material.icons.filled.WifiOff
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.material.icons.filled.Search
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.clickable
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.recordcollection.app.data.repository.SyncState
import com.recordcollection.app.ui.common.AlbumCardItem
import com.recordcollection.app.ui.common.DarkBackground
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import timber.log.Timber

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AlbumGridScreen(
    viewModel: AlbumGridViewModel,
    onOpenSettings: () -> Unit,
    onAlbumClick: (albumId: String, albumTitle: String) -> Unit,
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val sortOrder by viewModel.sortOrder.collectAsStateWithLifecycle()
    val isApiClientReady by viewModel.isApiClientReady.collectAsStateWithLifecycle()
    val filters by viewModel.filters.collectAsStateWithLifecycle()
    val columns by viewModel.columns.collectAsStateWithLifecycle()
    var findOpen by remember { mutableStateOf(false) }
    val viewMode by viewModel.viewMode.collectAsStateWithLifecycle()
    var flipIndex by remember { mutableIntStateOf(0) }
    var flipJumpTo by remember { mutableIntStateOf(0) }
    var flipJumpId by remember { mutableIntStateOf(0) }
    var pendingGridItem by remember { mutableIntStateOf(-1) }
    val isActivelySyncing = state.syncState == SyncState.SYNCING
    val isSyncing = !isApiClientReady || isActivelySyncing || state.syncState == SyncState.IDLE
    val syncFailed = state.syncState == SyncState.ERROR && state.hasAlbums

    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    // Grid state hoisted here so SortBar can observe the visible item for "Jump to" label
    val gridState = rememberLazyGridState()

    // Restore the saved scroll position for this sort order.
    // When sort changes this scrolls to the top (saved position is 0,0 for a sort never visited).
    // When navigating back and the composable was recomposed, this restores where the user was.
    // The index is clamped to the current list size: Room may have emitted a shorter list since
    // the position was saved (e.g. a sync removed albums), which would make scrollToItem crash.
    LaunchedEffect(sortOrder) {
        val (index, offset) = viewModel.getScrollPosition(sortOrder)
        val itemCount = state.gridItems.size
        if (itemCount == 0) return@LaunchedEffect
        val safeIndex = index.coerceIn(0, itemCount - 1)
        try {
            gridState.scrollToItem(safeIndex, if (safeIndex == index) offset else 0)
        } catch (e: Exception) {
            Timber.tag("[UI]").e(e, "scrollToItem failed: index=%d itemCount=%d", safeIndex, itemCount)
        }
    }

    // Back from flip mode: put the grid where the flip left off.
    LaunchedEffect(viewMode, pendingGridItem) {
        if (viewMode == BrowseMode.GRID && pendingGridItem >= 0) {
            val target = pendingGridItem.coerceIn(0, (state.gridItems.size - 1).coerceAtLeast(0))
            pendingGridItem = -1
            try { gridState.scrollToItem(target) } catch (_: Exception) {}
        }
    }

    // A narrower crate starts from its first record.
    LaunchedEffect(filters) {
        if (state.gridItems.isNotEmpty()) {
            try { gridState.scrollToItem(0) } catch (_: Exception) {}
        }
    }

    // Persist scroll position into the ViewModel as the user scrolls.
    // drop(1) skips the snapshot emitted before the restoration above takes effect,
    // so we never accidentally overwrite a saved position with a stale pre-restore value.
    LaunchedEffect(gridState, sortOrder) {
        snapshotFlow { gridState.firstVisibleItemIndex to gridState.firstVisibleItemScrollOffset }
            .drop(1)
            .collect { (index, offset) ->
                viewModel.saveScrollPosition(sortOrder, index, offset)
            }
    }

    // Section header indices: label → flat item index in gridItems
    val sectionHeaderIndices by remember {
        derivedStateOf {
            state.gridItems.mapIndexedNotNull { index, item ->
                if (item is AlbumGridItem.SectionHeader) item.label to index else null
            }.toMap()
        }
    }

    // Current section label derived from the topmost visible item
    val showJumpTo = sortOrder == AlbumSortOrder.A_Z || sortOrder == AlbumSortOrder.BY_YEAR
    val currentSectionLabel by remember {
        derivedStateOf {
            val items = state.gridItems
            var label = ""
            if (viewMode == BrowseMode.FLIP) {
                // Flip view: the section of the record in the middle of the crate.
                var albumsSoFar = 0
                for (item in items) {
                    if (item is AlbumGridItem.SectionHeader) label = item.label
                    else if (item is AlbumGridItem.Album) { if (albumsSoFar >= flipIndex) break; albumsSoFar++ }
                }
            } else {
                val idx = gridState.firstVisibleItemIndex
                for (i in 0..idx.coerceAtMost(items.lastIndex.coerceAtLeast(0))) {
                    val item = items.getOrNull(i) ?: break
                    if (item is AlbumGridItem.SectionHeader) label = item.label
                }
            }
            label
        }
    }

    // Bottom sheet for jump-to navigation
    var showJumpSheet by remember { mutableStateOf(false) }
    val jumpSheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    LaunchedEffect(Unit) {
        viewModel.snackbarEvent.collect { message ->
            snackbarHostState.showSnackbar(message)
        }
    }

    if (showJumpSheet) {
        val labels = remember(sectionHeaderIndices, sortOrder) {
            when (sortOrder) {
                AlbumSortOrder.A_Z -> sectionHeaderIndices.keys
                    .sortedWith(compareBy { if (it == "#") "\uFFFF" else it })
                AlbumSortOrder.BY_YEAR -> sectionHeaderIndices.keys
                    .sortedBy { it.trimEnd('s').toIntOrNull() ?: Int.MAX_VALUE }
                else -> emptyList()
            }
        }
        ModalBottomSheet(
            onDismissRequest = { showJumpSheet = false },
            sheetState = jumpSheetState,
            containerColor = Color(0xFF1A1A1A),
        ) {
            Text(
                text = "Jump to",
                style = MaterialTheme.typography.titleMedium,
                color = Color.White,
                modifier = Modifier.padding(start = 20.dp, bottom = 8.dp),
            )
            LazyVerticalGrid(
                columns = GridCells.Adaptive(64.dp),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                modifier = Modifier.padding(bottom = 24.dp),
            ) {
                items(labels) { label ->
                    TextButton(
                        onClick = {
                            scope.launch {
                                jumpSheetState.hide()
                                showJumpSheet = false
                                // Re-read the index after hide() — the list may have changed
                                // during the suspension. Bounds-check before scrolling to avoid
                                // an IndexOutOfBoundsException if the list shrank.
                                val targetIndex = sectionHeaderIndices[label]
                                val itemCount = state.gridItems.size
                                if (viewMode == BrowseMode.FLIP && targetIndex != null) {
                                    // The flip view counts records only, not section headers.
                                    flipJumpTo = state.gridItems.take(targetIndex).count { it is AlbumGridItem.Album }
                                    flipJumpId++
                                } else if (targetIndex != null && targetIndex < itemCount) {
                                    try {
                                        gridState.animateScrollToItem(targetIndex)
                                    } catch (e: Exception) {
                                        Timber.tag("[UI]").e(
                                            e, "animateScrollToItem failed: index=%d itemCount=%d",
                                            targetIndex, itemCount,
                                        )
                                    }
                                } else if (targetIndex != null) {
                                    Timber.tag("[UI]").w(
                                        "Jump-to index %d out of range (size=%d) — skipping",
                                        targetIndex, itemCount,
                                    )
                                }
                            }
                        },
                    ) {
                        Text(
                            text = label,
                            color = Color.White,
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                }
            }
        }
    }

    Scaffold(
        containerColor = DarkBackground,
        snackbarHost = {
            SnackbarHost(snackbarHostState) { data ->
                Snackbar(
                    snackbarData = data,
                    containerColor = Color(0xFF1A1A1A),
                    contentColor = Color.White,
                )
            }
        },
        topBar = {
            TopAppBar(
                title = { Text("Record Collection", color = Color.White, maxLines = 1) },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color(0xFF0A0A0A)),
                actions = {
                    ModeSwitch(
                        mode = viewMode,
                        onChange = { target ->
                            val albumFlatIndexes = state.gridItems.mapIndexedNotNull { i, item -> if (item is AlbumGridItem.Album) i else null }
                            if (target == BrowseMode.FLIP) {
                                // Start flipping from the first record you can see in the grid.
                                val first = gridState.firstVisibleItemIndex
                                flipIndex = albumFlatIndexes.count { it < first }
                            } else {
                                pendingGridItem = albumFlatIndexes.getOrNull(flipIndex) ?: 0
                            }
                            viewModel.setViewMode(target)
                        },
                    )
                    IconButton(onClick = onOpenSettings) {
                        Icon(Icons.Filled.Settings, contentDescription = "Settings", tint = Color.White)
                    }
                },
            )
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        ) {
            if (!state.isOnline) {
                OnPhoneBanner(
                    onPhoneOnly = state.onPhoneOnly,
                    count = state.onPhoneCount,
                    onToggle = { viewModel.setOnPhoneOnly(!state.onPhoneOnly) },
                )
            }
            if (syncFailed) SyncFailedBanner(onRetry = { if (state.isOnline) viewModel.refresh() })

            when {
                // The crate is narrowed so far that nothing matches.
                !state.hasAlbums && filters.isActive && !isActivelySyncing && isApiClientReady -> {
                    Column {
                        SortBar(
                            sortOrder = sortOrder,
                            onSortOrderSelected = viewModel::setSortOrder,
                            jumpToLabel = null,
                            onJumpToClick = {},
                            filters = filters,
                            genres = state.genres,
                            decades = state.decades,
                            onGenre = viewModel::setGenre,
                            onDecade = viewModel::setDecade,
                            findOpen = findOpen,
                            onToggleFind = { findOpen = !findOpen },
                            onPhoneOnly = state.onPhoneOnly,
                            onToggleOnPhone = { viewModel.setOnPhoneOnly(!state.onPhoneOnly) },
                        )
                        if (findOpen) FindField(filters.query, viewModel::setQuery) { findOpen = false }
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text("No records match", color = Color.White.copy(alpha = 0.6f), style = MaterialTheme.typography.bodyLarge)
                                TextButton(onClick = { viewModel.clearFilters(); findOpen = false }) {
                                    Text("Clear filters", color = Color.White)
                                }
                            }
                        }
                    }
                }

                // Filter-specific empty states — shown immediately without spinner
                !state.hasAlbums && !isActivelySyncing && isApiClientReady &&
                    sortOrder == AlbumSortOrder.RECENTLY_PLAYED -> {
                    FilterEmptyState(
                        icon = { Icon(Icons.Filled.MusicNote, contentDescription = null, modifier = Modifier.size(48.dp), tint = Color.White.copy(alpha = 0.3f)) },
                        message = "No recently played records yet",
                        sortBar = {
                            SortBar(
                                sortOrder = sortOrder,
                                onSortOrderSelected = viewModel::setSortOrder,
                                jumpToLabel = null,
                                onJumpToClick = {},
                            )
                        },
                    )
                }
                !state.hasAlbums && !isActivelySyncing && isApiClientReady &&
                    sortOrder == AlbumSortOrder.STARRED -> {
                    FilterEmptyState(
                        icon = { Icon(Icons.Filled.Star, contentDescription = null, modifier = Modifier.size(48.dp), tint = Color.White.copy(alpha = 0.3f)) },
                        message = "No starred records yet",
                        sortBar = {
                            SortBar(
                                sortOrder = sortOrder,
                                onSortOrderSelected = viewModel::setSortOrder,
                                jumpToLabel = null,
                                onJumpToClick = {},
                            )
                        },
                    )
                }
                !state.hasAlbums && !isActivelySyncing && isApiClientReady &&
                    sortOrder == AlbumSortOrder.DOWNLOADED -> {
                    FilterEmptyState(
                        icon = { Icon(Icons.Filled.Download, contentDescription = null, modifier = Modifier.size(48.dp), tint = Color.White.copy(alpha = 0.3f)) },
                        message = "No downloaded records yet",
                        sortBar = {
                            SortBar(
                                sortOrder = sortOrder,
                                onSortOrderSelected = viewModel::setSortOrder,
                                jumpToLabel = null,
                                onJumpToClick = {},
                            )
                        },
                    )
                }

                !state.hasAlbums && state.onPhoneOnly && !filters.isActive && isApiClientReady && !isActivelySyncing -> {
                    Column {
                        SortBar(
                            sortOrder = sortOrder,
                            onSortOrderSelected = viewModel::setSortOrder,
                            jumpToLabel = null,
                            onJumpToClick = {},
                            onPhoneOnly = true,
                            onToggleOnPhone = { viewModel.setOnPhoneOnly(false) },
                        )
                        Box(Modifier.fillMaxSize().padding(horizontal = 32.dp), contentAlignment = Alignment.Center) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text("No records on this phone", color = Color.White, style = MaterialTheme.typography.titleMedium)
                                Text(
                                    "Download a record while you are online and it will be here without a signal. " +
                                        "Open a record and tap the download button.",
                                    color = Color.White.copy(alpha = 0.55f),
                                    style = MaterialTheme.typography.bodyMedium,
                                    textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                                )
                            }
                        }
                    }
                }

                !state.hasAlbums && isSyncing -> {
                    // SINGLE SPINNER — do not add additional loading indicators
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(color = Color.White)
                    }
                }

                !state.hasAlbums && state.syncState == SyncState.ERROR -> {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                text = "Sync failed. Check your connection.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.error,
                            )
                            TextButton(onClick = viewModel::refresh) {
                                Text("Retry", color = Color.White)
                            }
                        }
                    }
                }

                !state.hasAlbums -> {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text(
                            text = "No records found",
                            style = MaterialTheme.typography.bodyLarge,
                            color = Color.White.copy(alpha = 0.6f),
                        )
                    }
                }

                else -> {
                    SortBar(
                        sortOrder = sortOrder,
                        onSortOrderSelected = viewModel::setSortOrder,
                        jumpToLabel = if (showJumpTo && currentSectionLabel.isNotEmpty()) currentSectionLabel else null,
                        onJumpToClick = { showJumpSheet = true },
                        filters = filters,
                        genres = state.genres,
                        decades = state.decades,
                        onGenre = viewModel::setGenre,
                        onDecade = viewModel::setDecade,
                        findOpen = findOpen,
                        onToggleFind = { findOpen = !findOpen },
                        onPhoneOnly = state.onPhoneOnly,
                        onToggleOnPhone = { viewModel.setOnPhoneOnly(!state.onPhoneOnly) },
                    )
                    if (findOpen) FindField(filters.query, viewModel::setQuery) { findOpen = false }
                    if (viewMode == BrowseMode.FLIP) {
                        val flipAlbums = remember(state.gridItems) {
                            state.gridItems.filterIsInstance<AlbumGridItem.Album>().map { it.album }
                        }
                        val flipSections = remember(state.gridItems) {
                            val out = mutableListOf<Pair<String, Int>>()
                            var albumsSoFar = 0
                            state.gridItems.forEach { item ->
                                when (item) {
                                    is AlbumGridItem.SectionHeader -> out.add(item.label to albumsSoFar)
                                    is AlbumGridItem.Album -> albumsSoFar++
                                }
                            }
                            out.toList()
                        }
                        AlbumFlipView(
                            albums = flipAlbums,
                            sections = flipSections,
                            startIndex = flipIndex,
                            isOnline = state.isOnline,
                            coverUrl = { id -> viewModel.getCoverArtUrl(id, 600) },
                            onAlbumClick = onAlbumClick,
                            onPositionChanged = { flipIndex = it },
                            jumpTo = flipJumpTo,
                            jumpId = flipJumpId,
                        )
                    } else PullToRefreshBox(
                        isRefreshing = false,
                        onRefresh = { if (state.isOnline) viewModel.refresh() },
                        modifier = Modifier.fillMaxSize(),
                    ) {
                        val railLabels = remember(sectionHeaderIndices) {
                            sectionHeaderIndices.entries.sortedBy { it.value }.map { it.key }
                        }
                        val hasRail = showJumpTo && railLabels.size > 1
                        LazyVerticalGrid(
                            state = gridState,
                            columns = GridCells.Fixed(columns),
                            contentPadding = PaddingValues(start = 4.dp, top = 4.dp, bottom = 4.dp, end = if (hasRail) 30.dp else 4.dp),
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                            modifier = Modifier
                                .fillMaxSize()
                                .pinchToChangeDensity(
                                    onSpread = { viewModel.setColumns(columns - 1) },
                                    onPinch = { viewModel.setColumns(columns + 1) },
                                ),
                        ) {
                            // itemsIndexed: header keys combine the label with the flat list index
                            // so that two SectionHeader items with the same label (e.g. two "#"
                            // groups) can never produce duplicate keys → no ANR/crash.
                            itemsIndexed(
                                items = state.gridItems,
                                key = { index, item ->
                                    when (item) {
                                        is AlbumGridItem.SectionHeader -> "header_${item.label}_${index}"
                                        is AlbumGridItem.Album -> item.album.id
                                    }
                                },
                                span = { _, item ->
                                    when (item) {
                                        is AlbumGridItem.SectionHeader -> GridItemSpan(maxLineSpan)
                                        is AlbumGridItem.Album -> GridItemSpan(1)
                                    }
                                },
                            ) { _, item ->
                                when (item) {
                                    is AlbumGridItem.SectionHeader -> {
                                        Text(
                                            text = item.label,
                                            style = MaterialTheme.typography.labelMedium,
                                            color = Color.White.copy(alpha = 0.5f),
                                            modifier = Modifier.padding(start = 4.dp, top = 6.dp, bottom = 2.dp),
                                        )
                                    }
                                    is AlbumGridItem.Album -> {
                                        val album = item.album
                                        val subtitle = when (sortOrder) {
                                            AlbumSortOrder.BY_YEAR -> album.year?.toString() ?: "Unknown"
                                            else -> album.artistName
                                        }
                                        AlbumCardItem(
                                            album = album,
                                            coverArtUrl = album.coverArtId?.let {
                                                viewModel.getCoverArtUrl(it, 300)
                                            },
                                            isOnline = state.isOnline,
                                            onClick = onAlbumClick,
                                            onOfflineBlocked = {
                                                scope.launch {
                                                    snackbarHostState.showSnackbar(
                                                        "Not available offline. Connect to stream this record.",
                                                    )
                                                }
                                            },
                                            subtitle = subtitle,
                                        )
                                    }
                                }
                            }
                        }
                        if (hasRail) {
                            SectionRail(
                                labels = railLabels,
                                current = currentSectionLabel,
                                onSelect = { label ->
                                    val target = sectionHeaderIndices[label]
                                    if (target != null && target < state.gridItems.size) {
                                        scope.launch {
                                            try { gridState.scrollToItem(target) } catch (_: Exception) {}
                                        }
                                    }
                                },
                                modifier = Modifier.align(Alignment.CenterEnd).padding(vertical = 8.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

// ─── Sort bar ─────────────────────────────────────────────────────────────────

@Composable
private fun SortBar(
    sortOrder: AlbumSortOrder,
    onSortOrderSelected: (AlbumSortOrder) -> Unit,
    jumpToLabel: String?,
    onJumpToClick: () -> Unit,
    filters: BrowseFilters? = null,
    genres: List<String> = emptyList(),
    decades: List<Int> = emptyList(),
    onGenre: ((String?) -> Unit)? = null,
    onDecade: ((Int?) -> Unit)? = null,
    findOpen: Boolean = false,
    onToggleFind: (() -> Unit)? = null,
    onPhoneOnly: Boolean = false,
    onToggleOnPhone: (() -> Unit)? = null,
) {
    var expanded by remember { mutableStateOf(false) }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(start = 16.dp, end = 16.dp, top = 2.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box {
            BrowseChip(label = sortOrder.label, dropdown = true, onClick = { expanded = true })
            DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                AlbumSortOrder.entries.forEach { order ->
                    DropdownMenuItem(
                        text = { Text(order.label) },
                        onClick = { onSortOrderSelected(order); expanded = false },
                    )
                }
            }
        }

        if (onToggleOnPhone != null) {
            BrowseChip(label = "On this phone", active = onPhoneOnly, onClick = onToggleOnPhone)
        }

        if (jumpToLabel != null) {
            BrowseChip(label = "Jump to: $jumpToLabel", onClick = onJumpToClick)
        }

        if (filters != null && onGenre != null && genres.isNotEmpty()) {
            MenuChip(
                title = "Genre", selected = filters.genre, options = genres,
                optionLabel = { it }, allLabel = "All genres", onSelect = onGenre,
            )
        }
        if (filters != null && onDecade != null && decades.isNotEmpty()) {
            MenuChip(
                title = "Decade", selected = filters.decade, options = decades,
                optionLabel = { "${it}s" }, allLabel = "All decades", onSelect = onDecade,
            )
        }
        if (onToggleFind != null) {
            BrowseChip(
                label = if (filters?.query?.isNotBlank() == true) "\"${filters.query}\"" else "Find",
                active = findOpen || filters?.query?.isNotBlank() == true,
                onClick = onToggleFind,
                leadingIcon = {
                    Icon(Icons.Filled.Search, null, tint = if (findOpen || filters?.query?.isNotBlank() == true) Color.Black else Color.White, modifier = Modifier.size(12.dp))
                },
            )
        }
    }
}

// ─── Filter empty state ───────────────────────────────────────────────────────

@Composable
private fun FilterEmptyState(
    icon: @Composable () -> Unit,
    message: String,
    sortBar: @Composable () -> Unit,
) {
    Column(modifier = Modifier.fillMaxSize()) {
        sortBar()
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                icon()
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodyLarge,
                    color = Color.White.copy(alpha = 0.5f),
                )
            }
        }
    }
}

// ─── Banners ──────────────────────────────────────────────────────────────────

@Composable
private fun OnPhoneBanner(onPhoneOnly: Boolean, count: Int, onToggle: () -> Unit) {
    Surface(color = Color(0xFF1A1A1A), modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = Icons.Filled.WifiOff,
                contentDescription = null,
                modifier = Modifier.size(16.dp),
                tint = Color.White.copy(alpha = 0.8f),
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = if (onPhoneOnly) "Offline. Showing the $count ${if (count == 1) "record" else "records"} on this phone."
                else "Offline. Records without a tick need a connection.",
                style = MaterialTheme.typography.labelMedium,
                color = Color.White.copy(alpha = 0.8f),
                modifier = Modifier.weight(1f),
            )
            Text(
                text = if (onPhoneOnly) "Show all" else "On this phone",
                style = MaterialTheme.typography.labelMedium,
                color = Color.White,
                fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold,
                modifier = Modifier.clickable(onClick = onToggle).padding(start = 12.dp, top = 4.dp, bottom = 4.dp),
            )
        }
    }
}

@Composable
private fun SyncFailedBanner(onRetry: () -> Unit) {
    Surface(color = Color(0xFF3D2020), modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.padding(start = 16.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = Icons.Filled.SyncProblem,
                contentDescription = null,
                modifier = Modifier.size(16.dp),
                tint = Color(0xFFFF8A80),
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = "Last sync failed — pull to refresh",
                style = MaterialTheme.typography.labelMedium,
                color = Color(0xFFFF8A80),
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = onRetry) {
                Text("Retry", color = Color(0xFFFF8A80), style = MaterialTheme.typography.labelMedium)
            }
        }
    }
}

/** Grid | Flip switch in the top bar. */
@Composable
private fun ModeSwitch(mode: BrowseMode, onChange: (BrowseMode) -> Unit) {
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(10.dp))
            .background(Color.White.copy(alpha = 0.08f))
            .padding(2.dp),
    ) {
        listOf(BrowseMode.GRID to "Grid", BrowseMode.FLIP to "Flip").forEach { (m, label) ->
            val on = m == mode
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = if (on) Color.Black else Color.White.copy(alpha = 0.6f),
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(if (on) Color.White else Color.Transparent)
                    .clickable { onChange(m) }
                    .padding(horizontal = 10.dp, vertical = 5.dp),
            )
        }
    }
}
