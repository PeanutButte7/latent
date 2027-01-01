package dev.latent.ui.home

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.latent.LocalAppGraph
import dev.latent.R
import dev.latent.media.CameraItem
import dev.latent.media.CameraLibrary
import dev.latent.media.LibraryPhase
import dev.latent.media.needsPreview
import dev.latent.ui.common.displayName
import dev.latent.ui.common.rememberImportStarter
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map

/**
 * The photos on the camera, with all of the screen.
 *
 * @param home whose [HomeViewModel] this shares: an attempt to connect that was started here goes on after Back.
 */
@Composable
fun LibraryScreen(
    home: ViewModelStoreOwner,
    onBack: () -> Unit,
    onOpenViewer: (startHandle: Long) -> Unit,
) {
    val graph = LocalAppGraph.current
    val media = graph.media
    val model = viewModel(home) { HomeViewModel(graph) }
    LifecycleResumeEffect(media) {
        media.camera.onScreenResumed()
        media.imported.refresh()
        onPauseOrDispose { media.camera.onScreenPaused() }
    }

    val library by media.camera.state.collectAsStateWithLifecycle()
    val importedIndex = media.imported.index.collectAsState()
    val status by model.status.collectAsStateWithLifecycle()
    val paired by graph.link.paired.collectAsStateWithLifecycle()

    val savedColumns by model.savedColumns.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val columns = savedColumns?.let { saved ->
        // Only the first value counts: from then on this screen is the one that changes it.
        remember(model) { GridColumnsState(saved, scope, model::saveColumns) }
    }
    val grid = rememberMasonryState()
    val gridTimer = rememberGridTimer(media.camera, grid, columns)
    if (columns != null) LoadAhead(media.camera, grid, columns)
    if (gridTimer.hasPictures) LaunchedEffect(graph) { graph.logStart("a picture in every cell") }
    val selection = rememberSaveable(saver = GridSelection.Saver) { GridSelection() }
    val onStatusAction = rememberStatusActions(model)
    val startImport = rememberImportStarter()
    // Without the camera no picture is on its way, and a cell may wait for hours.
    val sheen = rememberSheen(library.phase == LibraryPhase.Opening || library.phase == LibraryPhase.Live)
    // Null until known, which takes a moment. The photos of a camera that is not connected could only be looked
    // at halfway: some would never load and none could be imported.
    val canShow = status?.canUseCamera == true
    if (!canShow) SideEffect { selection.clear() }
    BackHandler(enabled = selection.isActive) { selection.clear() }

    Scaffold(
        topBar = {
            if (selection.isActive) {
                SelectionBar(
                    count = selection.ids.size,
                    onClear = selection::clear,
                    onSelectAll = { selection.selectAll(library.items.map { it.id }) },
                ) {
                    fun isImported(item: CameraItem) =
                        item.file.value?.let { importedIndex.value?.find(it) } != null
                    val selected = library.items.filter { it.id in selection.ids }
                    if (!selected.all(::isImported)) TextButton(
                        onClick = {
                            startImport(selected.filterNot(::isImported).mapNotNull { it.file.value })
                            // Files whose info has not arrived yet have no name to save them under. They stay
                            // selected, so that it shows that they are not being imported.
                            selection.retain(selected.filter { it.file.value == null }.map { it.id })
                        },
                    ) { Text(stringResource(R.string.library_import)) }
                }
            } else {
                LibraryBar(columns.takeIf { canShow }, onBack)
            }
        },
    ) { insets ->
        val direction = LocalLayoutDirection.current
        // The photos go on behind the system's navigation bar, and the last row can be scrolled clear of it.
        val bottom = insets.calculateBottomPadding() + 16.dp
        Column(
            Modifier.fillMaxSize().padding(
                start = insets.calculateStartPadding(direction),
                top = insets.calculateTopPadding(),
                end = insets.calculateEndPadding(direction),
            ),
        ) {
            val current = status
            val isEmpty = library.items.isEmpty() && !library.indexed && library.restored
            val needsCamera = !canShow || isEmpty
            if (current != null) {
                StatusRows(
                    current, paired?.displayName.orEmpty(),
                    showAction = !needsCamera || current.pageAction == null, onStatusAction,
                    media.imports.takeIf { canShow },
                )
            }
            when {
                // The list keeps its place meanwhile, and is back where it was with the connection.
                !canShow -> if (current != null) MessagePage(
                    R.drawable.ic_library_card,
                    stringResource(current.title),
                    current.hint?.let { stringResource(it) },
                    bottom,
                    current.pageAction?.let { stringResource(it.label) },
                ) { current.pageAction?.let(onStatusAction) }
                library.items.isNotEmpty() -> if (columns != null) {
                    PhotoGrid(
                        items = library.items,
                        id = { it.id },
                        aspectRatio = ::cameraAspectRatio,
                        layoutChanges = media.camera.layoutChanges,
                        grid = grid,
                        columns = columns,
                        selection = selection,
                        bottomPadding = bottom,
                        onOpen = { onOpenViewer(it.id) },
                    ) { item, square ->
                        CameraCell(item, media.camera, importedIndex, media.imageLoader, square, gridTimer, sheen)
                    }
                }
                library.indexed -> MessagePage(
                    R.drawable.ic_library_photos,
                    stringResource(R.string.library_camera_empty),
                    stringResource(R.string.library_camera_empty_hint),
                    bottom,
                )
                isEmpty && current != null -> MessagePage(
                    R.drawable.ic_library_card,
                    stringResource(current.title),
                    current.hint?.let { stringResource(it) },
                    bottom,
                    current.pageAction?.let { stringResource(it.label) },
                ) { current.pageAction?.let(onStatusAction) }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LibraryBar(columns: GridColumnsState?, onBack: () -> Unit) {
    TopAppBar(
        title = { Text(stringResource(R.string.library_on_camera)) },
        navigationIcon = {
            IconButton(onBack) { Icon(painterResource(R.drawable.ic_library_back), stringResource(R.string.library_back)) }
        },
        actions = {
            if (columns != null) {
                val count = columns.columns
                IconButton(columns::cycle) {
                    Icon(
                        painterResource(
                            when (count) {
                                1 -> R.drawable.ic_library_grid_1
                                2 -> R.drawable.ic_library_grid_2
                                else -> R.drawable.ic_library_grid_3
                            },
                        ),
                        pluralStringResource(R.plurals.library_grid_columns, count, count),
                    )
                }
            }
        },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SelectionBar(
    count: Int,
    onClear: () -> Unit,
    onSelectAll: () -> Unit,
    action: @Composable RowScope.() -> Unit,
) {
    TopAppBar(
        title = { Text(pluralStringResource(R.plurals.library_selected, count, count)) },
        navigationIcon = {
            IconButton(onClear) {
                Icon(painterResource(R.drawable.ic_library_close), stringResource(R.string.library_clear_selection))
            }
        },
        actions = {
            IconButton(onSelectAll) {
                Icon(painterResource(R.drawable.ic_library_select_all), stringResource(R.string.library_select_all))
            }
            action()
        },
        colors = TopAppBarDefaults.topAppBarColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        ),
    )
}

/**
 * Times how long the photos take to appear: when they are asked for, once the camera answers, and after
 * changing columns. [columns] is null until it is known.
 */
@Composable
private fun rememberGridTimer(library: CameraLibrary, grid: MasonryState, columns: GridColumnsState?): GridTimer {
    val timer = remember(library) { GridTimer({ library.requestCount }, library.timing) }
    LaunchedEffect(timer, grid) {
        snapshotFlow { if (grid.isScrollInProgress) null else grid.visibleIds() }.filterNotNull().collect(timer::onVisible)
    }
    LaunchedEffect(timer, columns) {
        if (columns == null) return@LaunchedEffect
        val phase = library.state.map { it.phase == LibraryPhase.Live }.distinctUntilChanged()
        combine(snapshotFlow { columns.columns }, phase, ::Pair).collectLatest { (count, live) ->
            timer.start("$count columns ${if (live) "with" else "without"} the camera")
            repeat(2) { withFrameNanos { } }
            timer.laidOut()
        }
    }
    return timer
}

/** Once the grid rests, gets the photos ready that come next in the direction of the last scroll. */
@Composable
private fun LoadAhead(library: CameraLibrary, grid: MasonryState, columns: GridColumnsState) {
    LaunchedEffect(library, grid, columns) {
        snapshotFlow { if (grid.isScrollInProgress) emptyList() else grid.ahead(VIEWPORTS_AHEAD) }.collectLatest { next ->
            if (next.isEmpty()) return@collectLatest
            val items = library.state.value.items.associateBy { it.id }
            val edges = next.toMap()
            val square = isSquareLayout(columns.columns)
            library.loadAhead(next.mapNotNull { items[it.first] }) { item ->
                needsPreview(edges.getValue(item.id), item.thumbnailEdge.value, item.shape.value, small = square)
            }
        }
    }
}

private const val VIEWPORTS_AHEAD = 2
