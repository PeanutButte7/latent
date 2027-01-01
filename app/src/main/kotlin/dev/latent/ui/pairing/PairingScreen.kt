package dev.latent.ui.pairing

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.dropUnlessResumed
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavBackStackEntry
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import dev.latent.LocalAppGraph
import dev.latent.link.PairedCamera
import dev.latent.ui.common.RosterMatch
import dev.latent.ui.common.rosterMatch
import dev.latent.ui.nav.rememberSharedAxis
import dev.latent.ui.settings.restartApp
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable

@Serializable
private data object Welcome

@Serializable
private data object Access

@Serializable
private data object Prepare

@Serializable
private data object Find

/**
 * Guided pairing: welcome, access, camera steps, then search and pair. [onPaired] is called once
 * the user leaves the success page.
 *
 * The steps are a nested nav graph, so back and its predictive animation work as everywhere else. Behind
 * them is one model of the camera, which stays while they come and go: see [SetupHero].
 */
@Composable
fun PairingScreen(
    onPaired: () -> Unit,
) {
    val hero = rememberSetupHero()
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
        Box {
            if (hero != null) SetupHeroView(hero)
            CompositionLocalProvider(LocalSetupHero provides hero) {
                Steps(
                    onPaired = {
                        hero?.handOver()
                        onPaired()
                    },
                )
            }
        }
    }
}

/** The camera that is paired, or that the user wants to pair. A failed attempt does not change which one it is. */
internal fun pickedCamera(state: PairingState, paired: PairedCamera?): RosterMatch? = when (state) {
    is PairingState.Searching -> null
    is PairingState.Pairing -> rosterMatch(state.camera.name)
    is PairingState.Failed -> state.camera?.let { rosterMatch(it.name) }
    is PairingState.Paired -> paired?.rosterMatch() ?: rosterMatch(state.cameraName)
}

@Composable
private fun Steps(onPaired: () -> Unit) {
    val steps = rememberNavController()
    val current by steps.currentBackStackEntryAsState()

    /** A step that leaves is still composed for a while, and must not have a say in how the camera stands. */
    @Composable
    fun Step(entry: NavBackStackEntry, content: @Composable () -> Unit) =
        CompositionLocalProvider(LocalIsCurrentStep provides (entry.id == current?.id), content)

    val motion = rememberSharedAxis()
    NavHost(
        steps, startDestination = Welcome,
        enterTransition = { motion.enter(1) }, exitTransition = { motion.exit(-1) },
        popEnterTransition = { motion.enter(-1) }, popExitTransition = { motion.exit(1) },
    ) {
        composable<Welcome> { entry ->
            val access = rememberSetupAccess()
            val graph = LocalAppGraph.current
            val context = LocalContext.current
            // As this process began. It is the demo camera that was forgotten if this is true here.
            val inDemo = remember(graph) { graph.settings.demoMode.value }
            Step(entry) {
                WelcomeStep(
                    onStart = dropUnlessResumed { steps.navigate(if (access.isReady) Prepare else Access) },
                    inDemo = inDemo,
                    onSwitchDemo = dropUnlessResumed {
                        graph.scope.launch {
                            graph.settings.setDemoMode(!inDemo)
                            // Not stored if the phone is full: then a restart would change nothing.
                            if (graph.settings.demoMode.value != inDemo) restartApp(context.applicationContext, graph.link)
                        }
                    },
                )
            }
        }
        composable<Access> { entry ->
            val access = rememberSetupAccess()
            // Nothing left to do here, so this step also leaves the back stack.
            LaunchedEffect(access.isReady) {
                if (access.isReady) {
                    steps.navigate(Prepare) {
                        popUpTo<Access> { inclusive = true }
                        launchSingleTop = true
                    }
                }
            }
            Step(entry) { AccessStep(access, onBack = dropUnlessResumed { steps.popBackStack() }) }
        }
        composable<Prepare> { entry ->
            Step(entry) {
                PrepareStep(
                    onBack = dropUnlessResumed { steps.popBackStack() },
                    onNext = dropUnlessResumed { steps.navigate(Find) },
                )
            }
        }
        composable<Find> { entry ->
            val access = rememberSetupAccess()
            val onBack = dropUnlessResumed { steps.popBackStack() }
            val graph = LocalAppGraph.current
            val viewModel = viewModel { PairingViewModel(graph.link, graph.diagnostics) }
            Step(entry) {
                if (access.isReady) {
                    val state by viewModel.state.collectAsStateWithLifecycle()
                    val paired by graph.link.paired.collectAsStateWithLifecycle()
                    val hero = LocalSetupHero.current
                    pickedCamera(state, paired)?.let { LaunchedEffect(hero, it) { hero?.pick(it) } }
                    FindStep(
                        state = state,
                        onPair = viewModel::pair,
                        onSearchAgain = viewModel::searchAgain,
                        onBack = onBack,
                        onPaired = onPaired,
                    )
                } else {
                    // Bluetooth was switched off, or a permission revoked, half-way through.
                    AccessStep(access, onBack = onBack)
                }
            }
        }
    }
}
