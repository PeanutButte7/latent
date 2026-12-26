package dev.rangefinder.ui.viewer

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.BottomAppBarDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.rangefinder.LocalAppGraph
import dev.rangefinder.R
import dev.rangefinder.media.ImportFailure
import dev.rangefinder.media.ImportStatus
import dev.rangefinder.media.LibraryPhase
import dev.rangefinder.ui.common.openInPhotos
import dev.rangefinder.ui.common.rememberImportStarter
import dev.rangefinder.ui.common.sharePhotos
import dev.rangefinder.ui.home.ConnectionStatus
import dev.rangefinder.ui.home.HomeViewModel
import dev.rangefinder.ui.home.StatusAction
import dev.rangefinder.ui.home.rememberStatusActions
import dev.rangefinder.ui.nav.ViewerSource
import kotlinx.coroutines.flow.collectLatest

/** One photo at a time, over black. See `Viewer` in ui/nav for what [startHandle] holds. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun ViewerScreen(
    source: ViewerSource,
    startHandle: Long,
    /** Whose [HomeViewModel] this shares, for its way to the camera. */
    home: ViewModelStoreOwner,
    onBack: () -> Unit,
) {
    val graph = LocalAppGraph.current
    val media = graph.media
    val model = viewModel(home) { HomeViewModel(graph) }
    val status by model.status.collectAsStateWithLifecycle()
    val onStatusAction = rememberStatusActions(model)
    val connection = remember(status, onStatusAction) { ViewerConnection(status, onStatusAction) }
    LifecycleResumeEffect(media) {
        media.camera.onScreenResumed()
        onPauseOrDispose { media.camera.onScreenPaused() }
    }

    val entries = viewerEntries(source)
    val phase = media.camera.state.collectAsStateWithLifecycle().value.phase
    // Stays true afterwards, so that deleting the first photo does not close the rest.
    var opened by rememberSaveable { mutableStateOf(false) }
    if (!opened && entries?.any { it.id == startHandle } == true) opened = true

    val scope = rememberCoroutineScope()
    val dismiss = remember { DismissState(scope) }
    val scrim = MaterialTheme.colorScheme.scrim
    // What the scrim uncovers while the photo is swiped away: the colour of the library behind.
    val behind = MaterialTheme.colorScheme.surface
    Box(
        Modifier
            .fillMaxSize()
            .onSizeChanged { dismiss.travel = it.height.coerceAtLeast(1).toFloat() }
            .drawBehind {
                drawRect(behind)
                drawRect(scrim, alpha = 1f - dismiss.progress)
            },
    ) {
        when {
            opened && entries != null -> {
                if (entries.isEmpty()) LaunchedEffect(Unit) { onBack() }
                else ViewerPager(entries, startHandle, dismiss, source, connection, onBack)
            }
            // A photo just taken in Remote shows up once the gallery has been read again.
            entries == null || (source == ViewerSource.Camera && phase == LibraryPhase.Opening) -> {
                LoadingIndicator(Modifier.align(Alignment.Center))
                BackBar(null, onBack)
            }
            else -> {
                val needsCamera = source == ViewerSource.Camera && phase != LibraryPhase.Live
                Column(Modifier.align(Alignment.Center).padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        stringResource(if (needsCamera) R.string.library_connect_hint else R.string.viewer_not_found),
                        color = MaterialTheme.colorScheme.onSurface,
                        textAlign = TextAlign.Center,
                    )
                    if (needsCamera && !connection.isThere) ConnectButton(connection, Modifier.padding(top = 16.dp))
                }
                BackBar(null, onBack)
            }
        }
    }
}

/** Null while loading. */
@Composable
private fun viewerEntries(source: ViewerSource): List<ViewerEntry>? {
    val media = LocalAppGraph.current.media
    return when (source) {
        ViewerSource.Camera -> {
            val state by media.camera.state.collectAsStateWithLifecycle()
            remember(state.items) { state.items.map(ViewerEntry::OnCamera) }
        }
        ViewerSource.Imported -> {
            val items by media.imported.items.collectAsStateWithLifecycle()
            remember(items) { items?.map(ViewerEntry::OnPhone) }
        }
    }
}

@Composable
private fun ViewerPager(
    entries: List<ViewerEntry>,
    startHandle: Long,
    dismiss: DismissState,
    source: ViewerSource,
    connection: ViewerConnection,
    onBack: () -> Unit,
) {
    val pager = rememberPagerState(
        initialPage = remember { entries.indexOfFirst { it.id == startHandle }.coerceAtLeast(0) },
    ) { entries.size }
    var barsWanted by rememberSaveable { mutableStateOf(true) }
    var zoomed by remember { mutableStateOf(false) }
    var showInfo by rememberSaveable { mutableStateOf(false) }
    val forward = rememberDirection(entries, pager)

    HorizontalPager(
        pager,
        Modifier.fillMaxSize(),
        key = { entries[it].id },
        beyondViewportPageCount = 1,
        pageSpacing = 16.dp,
        // The photo in view stays when the camera goes. The ones next to it may never have been fetched.
        userScrollEnabled = !zoomed && (source == ViewerSource.Imported || connection.isThere),
    ) { page ->
        entries.getOrNull(page)?.let { entry ->
            ViewerPage(
                photo = rememberPhoto(entry),
                isCurrent = page == pager.settledPage,
                isNext = if (forward) page > pager.settledPage else page < pager.settledPage,
                dismiss = dismiss,
                onZoomedChange = { zoomed = it },
                onTap = { barsWanted = !barsWanted },
                onDismiss = onBack,
            )
        }
    }

    val current = entries.getOrNull(pager.currentPage) ?: return
    val photo = rememberPhoto(current)
    val motion = MaterialTheme.motionScheme
    AnimatedVisibility(
        barsWanted && !zoomed,
        enter = fadeIn(motion.defaultEffectsSpec()),
        exit = fadeOut(motion.fastEffectsSpec()),
    ) {
        // Gone after a third of the way, so the photo travels alone.
        Box(Modifier.fillMaxSize().graphicsLayer { alpha = (1f - dismiss.progress * 3).coerceIn(0f, 1f) }) {
            BackBar(photo.fileName, onBack)
            ActionBar(photo, connection, onInfo = { showInfo = true }, Modifier.align(Alignment.BottomCenter))
        }
    }
    if (showInfo) InfoSheet(photo, onDismiss = { showInfo = false })
}

/**
 * Whether the user pages towards the end of the list. Gets the next previews in that direction from
 * the camera, one page further than the pager itself prepares.
 */
@Composable
private fun rememberDirection(entries: List<ViewerEntry>, pager: PagerState): Boolean {
    val media = LocalAppGraph.current.media
    val current by rememberUpdatedState(entries)
    var forward by remember { mutableStateOf(true) }
    LaunchedEffect(pager, media) {
        var last = pager.settledPage
        snapshotFlow { pager.settledPage }.collectLatest { page ->
            if (page != last) forward = page > last
            last = page
            for (distance in 1..PAGES_AHEAD) {
                val next = current.getOrNull(if (forward) page + distance else page - distance)
                if (next !is ViewerEntry.OnCamera) continue
                val onPhone = next.item.file.value?.let { media.imported.index.value?.find(it) } != null
                if (!onPhone) media.camera.loadNext(next.item)
            }
        }
    }
    return forward
}

private const val PAGES_AHEAD = 2

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun BackBar(title: String?, onBack: () -> Unit) {
    TopAppBar(
        title = { Text(title.orEmpty()) },
        navigationIcon = {
            IconButton(onBack) {
                Icon(painterResource(R.drawable.ic_library_back), stringResource(R.string.viewer_back))
            }
        },
    )
}

@Composable
private fun ActionBar(photo: Photo, connection: ViewerConnection, onInfo: () -> Unit, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    // Looks like a BottomAppBar, whose fixed height would cut off large or long text.
    Surface(modifier.fillMaxWidth(), color = BottomAppBarDefaults.containerColor) {
        Row(
            Modifier.navigationBarsPadding().heightIn(min = 80.dp).padding(BottomAppBarDefaults.ContentPadding),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                if (photo.copy != null) {
                    Action(R.drawable.ic_library_open, stringResource(R.string.viewer_open_photos)) {
                        context.openInPhotos(photo.copy)
                    }
                } else if (connection.isThere) {
                    ImportAction(photo)
                } else {
                    ConnectButton(connection)
                }
            }
            if (photo.copy != null) {
                Action(R.drawable.ic_library_share, stringResource(R.string.library_share)) {
                    context.sharePhotos(listOf(photo.copy))
                }
            }
            Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                Action(R.drawable.ic_library_info, stringResource(R.string.viewer_info), onClick = onInfo)
            }
        }
    }
}

/** The camera, as far as this screen needs it. */
private class ViewerConnection(private val status: ConnectionStatus?, private val onAction: (StatusAction) -> Unit) {
    val isThere get() = status?.canUseCamera == true
    val action get() = status?.pageAction
    fun act() {
        action?.let(onAction)
    }
}

/** The way to the camera, in the place of what needs it. */
@Composable
private fun ConnectButton(connection: ViewerConnection, modifier: Modifier = Modifier) {
    val action = connection.action ?: return
    if (action == StatusAction.CancelConnecting) {
        FilledTonalButton(connection::act, modifier) { Text(stringResource(action.label)) }
    } else {
        Button(connection::act, modifier) { Text(stringResource(action.label)) }
    }
}

@Composable
private fun ImportAction(photo: Photo) {
    val imports = LocalAppGraph.current.media.imports
    val startImport = rememberImportStarter()
    val file = photo.file
    val queue by imports.queue.collectAsState()
    val entry = file?.let { queue[it.key] }
    when (entry?.status) {
        ImportStatus.Running -> {
            val progress by imports.progress.collectAsState()
            val fraction = maxOf(entry.received, progress?.takeIf { it.key == entry.key }?.fraction ?: 0f)
            val percent = (fraction * 100).toInt()
            Note(stringResource(R.string.viewer_importing, percent))
        }
        ImportStatus.Queued -> Note(stringResource(R.string.viewer_import_waiting))
        ImportStatus.Refused -> Note(stringResource(R.string.viewer_refused))
        ImportStatus.Failed -> when (entry.failure) {
            ImportFailure.Missing -> Note(stringResource(R.string.viewer_import_missing))
            else -> TextButton({ startImport(listOf(entry.file)) }) {
                val reason =
                    if (entry.failure == ImportFailure.Storage) R.string.viewer_import_failed_storage
                    else R.string.viewer_import_failed_camera
                Text(stringResource(reason) + "\n" + stringResource(R.string.library_action_retry))
            }
        }
        // Done without a copy: it takes a moment until the phone lists the new photo.
        ImportStatus.Done, ImportStatus.Cancelled, null ->
            Action(R.drawable.ic_library_download, stringResource(R.string.library_import), enabled = file != null) {
                if (file != null) startImport(listOf(file))
            }
    }
}

@Composable
private fun Note(text: String) {
    Text(text, Modifier.padding(horizontal = 12.dp), style = MaterialTheme.typography.labelLarge)
}

@Composable
private fun Action(icon: Int, label: String, enabled: Boolean = true, onClick: () -> Unit) {
    TextButton(onClick, enabled = enabled) {
        Icon(
            painterResource(icon),
            contentDescription = null,
            Modifier.padding(end = ButtonDefaults.IconSpacing).size(ButtonDefaults.IconSize),
        )
        Text(label)
    }
}
