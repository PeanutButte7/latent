package dev.rangefinder.ui.pairing

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Alignment
import androidx.compose.material3.Text
import androidx.compose.foundation.layout.Box
import androidx.compose.animation.Crossfade
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.rangefinder.LocalAppGraph
import dev.rangefinder.ui.common.RosterCamera
import dev.rangefinder.ui.common.RosterMatch
import dev.rangefinder.ui.common.rememberReduceMotion
import dev.rangefinder.ui.home.ABOVE_HERO
import dev.rangefinder.ui.home.AIR_ABOVE
import dev.rangefinder.ui.home.AIR_BELOW
import dev.rangefinder.ui.home.BELOW_HERO
import dev.rangefinder.ui.home.hero.HeroChanges
import dev.rangefinder.ui.home.hero.HeroHandover
import dev.rangefinder.ui.home.hero.HeroMotion
import dev.rangefinder.ui.home.hero.HeroPicture
import dev.rangefinder.ui.home.hero.HeroRenderer
import dev.rangefinder.ui.home.hero.HeroRow
import dev.rangefinder.ui.home.hero.HeroSpecs
import dev.rangefinder.ui.home.hero.HeroStage
import dev.rangefinder.ui.home.hero.HeroView
import dev.rangefinder.ui.home.hero.HeroViewState
import dev.rangefinder.ui.home.hero.MovingValue
import dev.rangefinder.ui.home.hero.RowLayout
import dev.rangefinder.ui.home.hero.SetupStage
import dev.rangefinder.ui.home.hero.isoPicture
import dev.rangefinder.ui.home.hero.rememberHeroViewState
import dev.rangefinder.ui.home.hero.rememberMayStartHero
import dev.rangefinder.ui.home.heroHeight
import kotlinx.coroutines.CoroutineScope
import kotlin.math.roundToInt

/** How the model stands while looking for a camera and pairing it. */
internal fun setupStage(state: PairingState): SetupStage = when (state) {
    is PairingState.Searching -> if (state.cameras.any { it.inPairingMode }) SetupStage.Found else SetupStage.Searching
    is PairingState.Pairing -> SetupStage.Found
    is PairingState.Failed -> SetupStage.Blocked
    is PairingState.Paired -> SetupStage.Paired
}

/** Where a page leaves room for the model: [top] pixels from the upper end of the screen, before [scroll] moves it. */
internal data class SetupPlace(val top: Int, val scroll: ScrollState)

/**
 * The one model behind all steps of pairing. The pages lie on top of it and only leave room; the one in front says
 * with [show] what it wants to see and where.
 */
@Stable
internal class SetupHero(val motion: HeroMotion, val view: HeroViewState, val room: Dp) {
    private lateinit var scope: CoroutineScope
    lateinit var specs: HeroSpecs
        private set
    private var reduceMotion = false
    private var place by mutableStateOf<SetupPlace?>(null)
    val changes = HeroChanges(motion, view)

    /** All cameras there are, for the first page. Null if there is only one, which then simply stands there. */
    val row: HeroRow? get() = view.row

    /** On the first page. */
    var isIntro by mutableStateOf(false)
        private set

    /** The camera the user has picked, for the rest of the way. Null until then. */
    var picked by mutableStateOf<RosterMatch?>(null)
        private set

    /** What there is to be shown of it. */
    var wanted: RosterCamera? = null

    fun pick(camera: RosterMatch) {
        picked = camera
    }

    /** What is left of the way from where the page before had it. */
    private val rest = MovingValue(0f)

    /** The upper end of the model's space on screen. It follows a page that scrolls. */
    val top get() = (place?.let { it.top - it.scroll.value } ?: 0) + rest.value.roundToInt()

    fun attach(scope: CoroutineScope, specs: HeroSpecs, reduceMotion: Boolean) {
        this.scope = scope
        this.specs = specs
        this.reduceMotion = reduceMotion
        motion.attach(scope, specs, reduceMotion)
    }

    fun show(stage: SetupStage, new: SetupPlace) {
        if (new != place) {
            val before = top.takeIf { place != null }
            place = new
            rest.set(0f)
            if (before != null && before != top && !reduceMotion) {
                rest.set((before - top).toFloat())
                rest.animateTo(scope, 0f, specs.travel)
            }
        }
        isIntro = stage == SetupStage.Intro
        if (isIntro) picked = null
        motion.enter(stage)
        motion.drift(stage.drifts && row == null)
        motion.pulse(stage.pulses)
        motion.lamp = stage.lamp
    }

    /** For Home to carry on from the last step. One that is still on its way there, was turned by hand or is another camera would jump. */
    fun handOver() {
        if (motion.stage == SetupStage.Paired && motion.isSettled && view.shown == wanted) view.picture(HeroStage.Connected)?.let(HeroHandover::leave)
    }
}

/** Null where there is no model: then the pages look as if there never was one. */
internal val LocalSetupHero = compositionLocalOf<SetupHero?> { null }

/** Whether what is composed here belongs to the step in front, and not to one that is on its way out. */
internal val LocalIsCurrentStep = compositionLocalOf { false }

/** Null if it is switched off, if the engine does not start, or if the window is too low for it. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun rememberSetupHero(): SetupHero? {
    val density = LocalDensity.current
    val room = heroHeight(with(density) { LocalWindowInfo.current.containerSize.height.toDp() })
    if (!LocalAppGraph.current.showsHero || HeroRenderer.isUnavailable || room <= 0.dp) return null

    val scheme = MaterialTheme.motionScheme
    val specs = remember(scheme) { HeroSpecs.from(scheme.slowSpatialSpec(), scheme.slowEffectsSpec(), scheme.fastEffectsSpec()) }
    val motion = rememberSaveable(saver = HeroMotion.Saver) { HeroMotion(SetupStage.Intro) }
    val view = rememberHeroViewState(
        top = with(density) { (ABOVE_HERO + AIR_ABOVE).roundToPx() },
        bottom = with(density) { (BELOW_HERO + AIR_BELOW).roundToPx() },
    )
    return remember(motion, view, room) { SetupHero(motion, view, room) }
        .also { it.attach(rememberCoroutineScope(), specs, rememberReduceMotion()) }
}

/** Behind the pages, which take the touches: see [SetupPage]. For TalkBack it is not there, as it says nothing the page does not. */
@Composable
internal fun SetupHeroView(hero: SetupHero) {
    val density = LocalDensity.current
    val above = with(density) { ABOVE_HERO.roundToPx() }
    val end = with(density) { (hero.room + BELOW_HERO).roundToPx() }
    val view = hero.view
    val renderer = view.renderer
    // As on Home before Remote has seen the camera. The rear screen stays dark.
    if (renderer != null) LaunchedEffect(renderer) { renderer.show(HeroPicture.Iso, isoPicture(null)) }

    val models = LocalAppGraph.current.heroCameras.collectAsStateWithLifecycle().value.orEmpty()
    val picked = hero.picked
    val wanted = picked?.camera?.orNearest(models)
    SideEffect {
        view.match = picked
        hero.wanted = wanted
    }
    // For when the phone is turned: the same camera again, and not the first one.
    var last by rememberSaveable { mutableStateOf<RosterCamera?>(null) }
    (view.row?.middle ?: view.shown)?.let { SideEffect { last = it } }

    val row = remember(view, models) { if (models.size > 1) HeroRow(models, view) else null }
    val reduceMotion = rememberReduceMotion()
    val specs = hero.specs
    val scope = rememberCoroutineScope()
    val haptics = LocalHapticFeedback.current
    val framing = view.framing
    SideEffect {
        view.row = row
        row?.attach(scope, specs, reduceMotion)
        row?.onTick = { haptics.performHapticFeedback(HapticFeedbackType.SegmentTick) }
        framing?.let {
            row?.halfWidth = it.halfOfRow
            row?.pixelsPerCamera = RowLayout.STEP * it.pixelsPerUnitOfRow
        }
    }
    val isIntro = hero.isIntro
    val isInSight = { hero.top + end > 0 }
    if (view.isShown) {
        LaunchedEffect(hero, wanted, isIntro, row) {
            if (isIntro && row != null) {
                hero.changes.finish()
                hero.motion.drift(false)
                row.play(isInSight)
            } else {
                // Whichever is in the middle stays for the steps in between.
                row?.leave()
                val next = wanted ?: models.firstOrNull().takeIf { isIntro }
                if (next != null) hero.changes.to(next)
            }
        }
    }
    HeroView(
        view = view,
        motion = hero.motion,
        cameras = models.size,
        camera = wanted ?: last?.takeIf { it in models } ?: models.firstOrNull(),
        mayStart = rememberMayStartHero(LocalAppGraph.current),
        standIn = null,
        isInSight = isInSight,
        modifier = Modifier.offset { IntOffset(0, hero.top - above) }
            .fillMaxWidth().height(ABOVE_HERO + hero.room + BELOW_HERO).clearAndSetSemantics {},
    )
    // Which camera is in front, small and quiet above it. Not for TalkBack: the row is decoration, and this would interrupt the page.
    if (isIntro && row != null) {
        Box(
            Modifier.offset { IntOffset(0, hero.top + (hero.room * NAME_AT).roundToPx()) }.fillMaxWidth().clearAndSetSemantics {},
            contentAlignment = Alignment.Center,
        ) {
            Crossfade(row.middle?.displayName.orEmpty(), animationSpec = MaterialTheme.motionScheme.slowEffectsSpec(), label = "name") {
                Text(it, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelLarge)
            }
        }
    }
}

/** How far down the space for the model the name of the camera in front stands: just above that camera. */
private const val NAME_AT = 0.06f
