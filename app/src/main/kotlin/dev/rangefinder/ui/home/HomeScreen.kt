package dev.rangefinder.ui.home

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FloatingActionButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LargeFloatingActionButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.rangefinder.LocalAppGraph
import dev.rangefinder.R
import dev.rangefinder.link.LinkState
import dev.rangefinder.ui.common.rememberImportStarter
import dev.rangefinder.ui.common.sharePhotos
import dev.rangefinder.ui.nav.ViewerSource

/** The photo library. See `Viewer` in ui/nav for what `startHandle` holds. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun HomeScreen(
    onOpenRemote: () -> Unit,
    onOpenViewer: (source: ViewerSource, startHandle: Long) -> Unit,
    onOpenSettings: () -> Unit,
) {
    val graph = LocalAppGraph.current
    val context = LocalContext.current
    val media = graph.media
    val model = viewModel { HomeViewModel(graph) }
    LifecycleResumeEffect(media) {
        media.camera.onScreenResumed()
        media.imported.refresh()
        onPauseOrDispose { media.camera.onScreenPaused() }
    }

    var tab by rememberSaveable { mutableStateOf(ViewerSource.Camera) }
    val library by media.camera.state.collectAsStateWithLifecycle()
    val importedItems by media.imported.items.collectAsStateWithLifecycle()
    val importedIndex = media.imported.index.collectAsState()
    val status by model.status.collectAsStateWithLifecycle()
    val importable by model.importable.collectAsStateWithLifecycle()
    val paired by graph.link.paired.collectAsStateWithLifecycle()
    val cameraName = paired?.name.orEmpty()

    val savedColumns by model.savedColumns.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val columns = savedColumns?.let { saved ->
        // Only the first value counts: from then on this screen is the one that changes it.
        remember(model) { GridColumnsState(saved, scope, model::saveColumns) }
    }
    val cameraGrid = rememberLazyGridState()
    val importedGrid = rememberLazyGridState()
    val selection = remember(tab) { GridSelection() }
    val onStatusAction = rememberStatusActions(model)
    val startImport = rememberImportStarter()

    BackHandler(enabled = selection.isActive) { selection.clear() }

    val navigationBar = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    Scaffold(
        topBar = {
            if (selection.isActive) {
                SelectionBar(
                    count = selection.ids.size,
                    onClear = selection::clear,
                    onSelectAll = {
                        selection.selectAll(
                            if (tab == ViewerSource.Camera) library.items.map { it.id }
                            else importedItems.orEmpty().map { it.id },
                        )
                    },
                ) {
                    if (tab == ViewerSource.Camera) {
                        TextButton(
                            onClick = {
                                // Files whose info has not arrived yet have no name to save them under.
                                startImport(
                                    library.items.filter { it.id in selection.ids }.mapNotNull { it.file.value },
                                )
                                selection.clear()
                                if (graph.link.state.value is LinkState.Bluetooth) onStatusAction(StatusAction.Connect)
                            },
                        ) { Text(stringResource(R.string.library_import)) }
                    } else {
                        IconButton(
                            onClick = {
                                context.sharePhotos(importedItems.orEmpty().filter { it.id in selection.ids })
                                selection.clear()
                            },
                        ) {
                            Icon(painterResource(R.drawable.ic_library_share), stringResource(R.string.library_share))
                        }
                    }
                }
            } else {
                LibraryBar(
                    columns = columns,
                    onCycleColumns = {
                        columns?.cycle(if (tab == ViewerSource.Camera) cameraGrid else importedGrid)
                    },
                    onOpenSettings = onOpenSettings,
                )
            }
        },
        floatingActionButton = {
            LargeFloatingActionButton(
                onClick = {
                    onOpenRemote()
                    // After leaving, so that the library does not take the camera straight back.
                    media.camera.releaseCamera()
                },
            ) {
                Icon(
                    painterResource(R.drawable.ic_library_camera),
                    stringResource(R.string.library_open_remote),
                    Modifier.size(FloatingActionButtonDefaults.LargeIconSize),
                )
            }
        },
    ) { insets ->
        val direction = LocalLayoutDirection.current
        Column(
            Modifier.fillMaxSize().padding(
                start = insets.calculateStartPadding(direction),
                top = insets.calculateTopPadding(),
                end = insets.calculateEndPadding(direction),
            ),
        ) {
            val current = status
            val cameraPageHasAction = tab == ViewerSource.Camera && library.items.isEmpty()
            if (current != null) {
                StatusRows(current, cameraName, showAction = !cameraPageHasAction, onStatusAction, media.imports)
            }
            PrimaryTabRow(tab.ordinal) {
                Tab(
                    selected = tab == ViewerSource.Camera,
                    onClick = { tab = ViewerSource.Camera },
                    text = { Text(stringResource(R.string.library_tab_camera)) },
                )
                Tab(
                    selected = tab == ViewerSource.Imported,
                    onClick = { tab = ViewerSource.Imported },
                    text = { Text(stringResource(R.string.library_tab_imported)) },
                )
            }
            Box(Modifier.fillMaxSize()) {
                // Room to scroll the last row clear of the buttons.
                val gridPadding = PaddingValues(bottom = navigationBar + 128.dp)
                when (tab) {
                    ViewerSource.Camera -> when {
                        library.items.isNotEmpty() -> if (columns != null) {
                            PhotoGrid(
                                items = library.items,
                                id = { it.id },
                                aspectRatio = { aspectRatio(it.file.value?.info) },
                                grid = cameraGrid,
                                columns = columns,
                                selection = selection,
                                contentPadding = gridPadding,
                                onOpen = { onOpenViewer(ViewerSource.Camera, it.id) },
                            ) { item, square ->
                                CameraCell(item, square, media.camera, importedIndex, media.imageLoader)
                            }
                        }
                        library.indexed -> MessagePage(
                            R.drawable.ic_library_photos,
                            stringResource(R.string.library_camera_empty),
                            stringResource(R.string.library_camera_empty_hint),
                        )
                        current != null -> ConnectionPage(current, cameraName, onStatusAction)
                    }
                    ViewerSource.Imported -> {
                        val items = importedItems
                        when {
                            items == null || columns == null -> Unit // Read from disk within moments.
                            items.isEmpty() -> MessagePage(
                                R.drawable.ic_library_photos,
                                stringResource(R.string.library_imported_empty),
                                stringResource(R.string.library_imported_empty_hint),
                                stringResource(R.string.library_action_browse_camera),
                                { tab = ViewerSource.Camera },
                            )
                            else -> PhotoGrid(
                                items = items,
                                id = { it.id },
                                aspectRatio = { aspectRatio(it.widthPx, it.heightPx) },
                                grid = importedGrid,
                                columns = columns,
                                selection = selection,
                                contentPadding = gridPadding,
                                onOpen = { onOpenViewer(ViewerSource.Imported, it.id) },
                            ) { item, square -> ImportedCell(item, square, media.imageLoader) }
                        }
                    }
                }
                ImportNewButton(
                    count = importable.size,
                    visible = importable.isNotEmpty() && tab == ViewerSource.Camera && !selection.isActive,
                    onClick = { startImport(importable) },
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(start = 16.dp, bottom = navigationBar + 16.dp),
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LibraryBar(columns: GridColumnsState?, onCycleColumns: () -> Unit, onOpenSettings: () -> Unit) {
    TopAppBar(
        title = { Text(stringResource(R.string.library_title)) },
        actions = {
            if (columns != null) {
                val count = columns.columns
                IconButton(onCycleColumns) {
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
            IconButton(onOpenSettings) {
                Icon(painterResource(R.drawable.ic_library_settings), stringResource(R.string.library_open_settings))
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

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun ImportNewButton(count: Int, visible: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    // Keeps its last number while it leaves, instead of counting down to zero.
    val shown = remember { intArrayOf(count) }
    if (count > 0) shown[0] = count
    val motion = MaterialTheme.motionScheme
    AnimatedVisibility(
        visible,
        modifier,
        enter = fadeIn(motion.defaultEffectsSpec()) + scaleIn(motion.defaultSpatialSpec(), initialScale = 0.92f),
        exit = fadeOut(motion.fastEffectsSpec()) + scaleOut(motion.fastSpatialSpec(), targetScale = 0.92f),
    ) {
        Button(
            onClick,
            Modifier.heightIn(ButtonDefaults.MediumContainerHeight),
            elevation = ButtonDefaults.elevatedButtonElevation(),
            contentPadding = ButtonDefaults.MediumContentPadding,
        ) {
            Icon(
                painterResource(R.drawable.ic_library_download),
                contentDescription = null,
                Modifier.padding(end = ButtonDefaults.MediumIconSpacing).size(ButtonDefaults.MediumIconSize),
            )
            Text(
                pluralStringResource(R.plurals.library_import_new, shown[0], shown[0]),
                style = MaterialTheme.typography.titleMedium,
            )
        }
    }
}
