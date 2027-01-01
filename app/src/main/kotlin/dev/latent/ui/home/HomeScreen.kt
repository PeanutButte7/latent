package dev.latent.ui.home

import androidx.activity.compose.ReportDrawnWhen
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredHeight
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.boundsInParent
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.traversalIndex
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.coerceIn
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.latent.LocalAppGraph
import dev.latent.R
import dev.latent.ui.common.displayName
import dev.latent.ui.common.groupedListColors
import dev.latent.ui.home.hero.CameraHero
import dev.latent.ui.home.hero.HeroPart
import dev.latent.ui.home.hero.rememberHeroMemory
import dev.latent.ui.home.hero.rememberMayStartHero

/**
 * The camera: how it is, what it looks like, and what can be done with it. One page, on which everything
 * else is one tap away. See `Viewer` in ui/nav for what `startHandle` holds.
 */
@Composable
fun HomeScreen(
    onOpenRemote: () -> Unit,
    onOpenLibrary: () -> Unit,
    onOpenViewer: (startHandle: Long) -> Unit,
    onOpenSettings: () -> Unit,
) {
    val graph = LocalAppGraph.current
    val media = graph.media
    val model = viewModel { HomeViewModel(graph) }
    LifecycleResumeEffect(media) {
        media.camera.onScreenResumed()
        onPauseOrDispose { media.camera.onScreenPaused() }
    }

    val library by media.camera.state.collectAsStateWithLifecycle()
    val status by model.status.collectAsStateWithLifecycle()
    val paired by graph.link.paired.collectAsStateWithLifecycle()
    val shotsRemaining by graph.shotsRemaining.collectAsStateWithLifecycle()
    val cameraName = paired?.displayName.orEmpty()
    val onStatusAction = rememberStatusActions(model)
    val memory = rememberHeroMemory(graph)
    val mayStartHero = rememberMayStartHero(graph)
    // For benchmarks, and for Android to learn what a start needs.
    ReportDrawnWhen { status != null }

    val scroll = rememberScrollState()
    // Laid out like the pages of pairing: the model first, its name and state under it, then what can be done.
    Scaffold(topBar = { HomeBar(onOpenSettings) }) { insets ->
        val direction = LocalLayoutDirection.current
        BoxWithConstraints(
            Modifier.fillMaxSize().padding(
                start = insets.calculateStartPadding(direction),
                top = insets.calculateTopPadding(),
                end = insets.calculateEndPadding(direction),
            ),
        ) {
        Column(
            // The end of the page scrolls behind the system's navigation bar, and clear of it.
            Modifier.fillMaxWidth().verticalScroll(scroll).heightIn(min = maxHeight)
                .padding(bottom = insets.calculateBottomPadding() + 16.dp)
                .semantics { isTraversalGroup = true },
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            val current = status
            val canUseCamera = current?.canUseCamera == true
            val canOpenRemote = current?.canOpenRemote == true

            val room = heroHeight(with(LocalDensity.current) { LocalWindowInfo.current.containerSize.height.toDp() })
            if (room > 0.dp) {
                val newest = library.items.firstOrNull()
                // Not what a tap that was meant to turn the model should end: neither the link nor the way to it.
                val bodyAction = current?.pageAction.takeIf { it != StatusAction.CancelConnecting }
                var end by remember { mutableIntStateOf(Int.MAX_VALUE) }
                val density = LocalDensity.current
                // Read out after the buttons, which matter more.
                val afterButtons = Modifier.semantics { isTraversalGroup = true; traversalIndex = 1f }
                Box(afterButtons.zIndex(-1f).fillMaxWidth().height(room).onPlaced { end = it.boundsInParent().bottom.toInt() }) {
                    CameraHero(
                        name = cameraName,
                        memory = memory,
                        mayStart = mayStartHero,
                        top = with(density) { (ABOVE_HERO + AIR_ABOVE).roundToPx() },
                        bottom = with(density) { (BELOW_HERO + AIR_BELOW).roundToPx() },
                        bodyAction = bodyAction?.let { stringResource(it.label) }
                            ?: stringResource(R.string.library_open_remote).takeIf { canOpenRemote },
                        canUseCamera = canUseCamera,
                        canOpenRemote = canOpenRemote,
                        onPart = { part ->
                            when {
                                // Without a connection all of it is one button, for the way there.
                                !canUseCamera || part == HeroPart.Body ->
                                    if (bodyAction != null) onStatusAction(bodyAction) else if (canOpenRemote) onOpenRemote()
                                part == HeroPart.RearScreen ->
                                    if (newest != null) onOpenViewer(newest.id) else onOpenLibrary()
                                else -> if (canOpenRemote) onOpenRemote()
                            }
                        },
                        isInSight = { scroll.value < end + with(density) { BELOW_HERO.roundToPx() } },
                        // Goes on behind what is above and below it, for a shadow or a model brought closer to end nowhere.
                        modifier = Modifier.fillMaxWidth()
                            .wrapContentHeight(Alignment.Top, unbounded = true)
                            .offset(y = -ABOVE_HERO)
                            .requiredHeight(ABOVE_HERO + room + BELOW_HERO),
                    )
                }
            }

            Section(traversal = -1f) {
                Text(
                    cameraName.ifEmpty { stringResource(R.string.app_name) },
                    Modifier.padding(top = 8.dp, bottom = 8.dp).semantics { heading() },
                    style = MaterialTheme.typography.headlineLarge, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                HomeStatus(current, cameraName, memory.battery, shotsRemaining)
            }
            Spacer(Modifier.height(8.dp))
            Section { QuickActions(current, onOpenRemote, onStatusAction) }
            Section(traversal = 2f) { HomeCard(current, media.imports, onStatusAction) }
            Section(traversal = 2f) {
                val motion = MaterialTheme.motionScheme
                AnimatedVisibility(
                    canUseCamera,
                    enter = expandVertically(motion.defaultSpatialSpec()) + fadeIn(motion.defaultEffectsSpec()),
                    exit = shrinkVertically(motion.defaultSpatialSpec()) + fadeOut(motion.fastEffectsSpec()),
                ) {
                    CameraPhotosRow(count = library.items.size, isRead = library.indexed, Modifier.padding(top = 16.dp), onOpenLibrary)
                }
            }
        }
        }
    }
}

/** As wide as the page on a phone, and in the middle of it on anything wider. [traversal] is its turn in being read out. */
@Composable
private fun Section(traversal: Float = 0f, content: @Composable ColumnScope.() -> Unit) =
    Column(
        Modifier.semantics { isTraversalGroup = true; traversalIndex = traversal }
            .widthIn(max = 600.dp).fillMaxWidth().padding(horizontal = 16.dp),
        content = content,
    )

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun HomeBar(onOpenSettings: () -> Unit) {
    TopAppBar(
        title = {},
        actions = {
            IconButton(onOpenSettings) {
                Icon(painterResource(R.drawable.ic_library_settings), stringResource(R.string.library_open_settings))
            }
        },
    )
}

/** How far the space for the model is below the system's status bar, for the last step of pairing to show it in the same place. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun homeHeroTop(): Dp = TopAppBarDefaults.TopAppBarExpandedHeight

/** The way to the photos on the camera. [isRead] once the whole card is: until then no photos may just mean none yet. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun CameraPhotosRow(count: Int, isRead: Boolean, modifier: Modifier, onClick: () -> Unit) {
    SegmentedListItem(
        onClick = onClick,
        shapes = ListItemDefaults.segmentedShapes(index = 0, count = 1),
        modifier = modifier,
        colors = groupedListColors(),
        leadingContent = { Icon(painterResource(R.drawable.ic_library_card), contentDescription = null) },
        supportingContent = {
            Text(
                when {
                    count > 0 -> pluralStringResource(R.plurals.home_photos, count, count)
                    isRead -> stringResource(R.string.home_no_photos)
                    else -> stringResource(R.string.library_status_reading)
                },
            )
        },
        trailingContent = { Icon(painterResource(R.drawable.ic_library_chevron), contentDescription = null) },
    ) { Text(stringResource(R.string.library_on_camera)) }
}

/** The space for the model on a page in a [window] of this height. None if it is so low that the rest would be out of sight. */
internal fun heroHeight(window: Dp): Dp =
    if (window < LOWEST_WINDOW) 0.dp else (window * HERO_SHARE).coerceIn(SMALLEST_HERO, LARGEST_HERO)

private const val HERO_SHARE = 0.34f

/** A phone held sideways is lower. */
private val LOWEST_WINDOW = 480.dp
private val SMALLEST_HERO = 200.dp
private val LARGEST_HERO = 420.dp

/** How far the view of the model goes on behind the status and the buttons, which are on top of it. */
internal val ABOVE_HERO = 40.dp
internal val BELOW_HERO = 64.dp

/** Between the model and what is above and below it. */
internal val AIR_ABOVE = 16.dp
internal val AIR_BELOW = 8.dp
