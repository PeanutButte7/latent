package dev.rangefinder.ui.nav

import androidx.compose.animation.ExitTransition
import androidx.compose.animation.fadeIn
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.dropUnlessResumed
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import dev.rangefinder.LocalAppGraph
import dev.rangefinder.ui.home.HomeScreen
import dev.rangefinder.ui.home.LibraryScreen
import dev.rangefinder.ui.pairing.PairingScreen
import dev.rangefinder.ui.remote.RemoteScreen
import dev.rangefinder.ui.settings.SettingsScreen
import dev.rangefinder.ui.viewer.ViewerScreen
import kotlinx.coroutines.channels.ReceiveChannel

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun RangefinderNavHost(
    /** Something outside the app, such as a notification, leads to the settings. */
    settingsRequests: ReceiveChannel<Unit>,
    navController: NavHostController = rememberNavController(),
) {
    val link = LocalAppGraph.current.link
    val library = LocalAppGraph.current.media.camera
    val startDestination: Any = remember { if (link.paired.value == null) Pairing else Home }

    val motion = rememberSharedAxis()
    val fade = MaterialTheme.motionScheme.defaultEffectsSpec<Float>()

    NavHost(navController, startDestination) {
        composable<Pairing>(
            // It stays as it is while Home fades in over it: both show the same camera in the same place, which would
            // dim for a moment if one faded out.
            exitTransition = { if (targetState.destination.hasRoute<Home>()) ExitTransition.KeepUntilTransitionsFinished else null },
        ) {
            PairingScreen(
                // Not dropUnlessResumed: a system bonding dialog may have paused the activity.
                onPaired = {
                    navController.navigate(Home) {
                        popUpTo<Pairing> { inclusive = true }
                        launchSingleTop = true
                    }
                },
            )
        }
        composable<Home>(
            enterTransition = { if (initialState.destination.hasRoute<Pairing>()) fadeIn(fade) else null },
            exitTransition = { if (targetState.destination.hasRoute<Library>()) motion.exit(-1) else null },
            popEnterTransition = { if (initialState.destination.hasRoute<Library>()) motion.enter(-1) else null },
        ) {
            HomeScreen(
                onOpenRemote = dropUnlessResumed { navController.navigate(Remote) },
                onOpenLibrary = { source -> navController.navigate(Library(source)) { launchSingleTop = true } },
                onOpenViewer = { source, startHandle ->
                    navController.navigate(Viewer(source, startHandle)) { launchSingleTop = true }
                },
                onOpenSettings = dropUnlessResumed { navController.navigate(Settings) },
            )
        }
        // One step deeper into the same thing: it slides a little way over Home, and back.
        composable<Library>(
            enterTransition = { if (initialState.destination.hasRoute<Home>()) motion.enter(1) else null },
            popExitTransition = { if (targetState.destination.hasRoute<Home>()) motion.exit(1) else null },
        ) { entry ->
            val home = remember(entry) { navController.getBackStackEntry<Home>() }
            LibraryScreen(
                source = entry.toRoute<Library>().source,
                home = home,
                onBack = dropUnlessResumed { navController.popBackStack() },
                onBrowseCamera = dropUnlessResumed {
                    navController.navigate(Library(ViewerSource.Camera)) { popUpTo<Home>() }
                },
                onOpenViewer = { source, startHandle ->
                    navController.navigate(Viewer(source, startHandle)) { launchSingleTop = true }
                },
            )
        }
        composable<Remote> {
            RemoteScreen(
                onBack = dropUnlessResumed { navController.popBackStack() },
                onOpenViewer = { source, startHandle ->
                    navController.navigate(Viewer(source, startHandle)) { launchSingleTop = true }
                },
            )
        }
        composable<Viewer> { entry ->
            val route = entry.toRoute<Viewer>()
            ViewerScreen(
                source = route.source,
                startHandle = route.startHandle,
                home = remember(entry) { navController.getBackStackEntry<Home>() },
                onBack = dropUnlessResumed { navController.popBackStack() },
            )
        }
        composable<Settings> {
            SettingsScreen(onBack = dropUnlessResumed { navController.popBackStack() })
        }
    }

    // The entry changes as soon as a back gesture is certain, well before the screens have moved. Until
    // then Remote keeps the camera, also while the gesture shows what is behind it.
    LaunchedEffect(library, navController) {
        navController.currentBackStackEntryFlow.collect { library.setRemoteOpen(it.destination.hasRoute<Remote>()) }
    }

    LaunchedEffect(link, navController) {
        for (request in settingsRequests) {
            if (link.paired.value != null) navController.navigate(Settings) { launchSingleTop = true }
        }
    }

    // Forgetting the camera, from any screen, leads back to pairing.
    LaunchedEffect(link, navController) {
        link.paired.collect { paired ->
            val onPairing = navController.currentDestination?.hasRoute<Pairing>() == true
            if (paired == null && !onPairing) {
                navController.navigate(Pairing) { popUpTo(navController.graph.id) { inclusive = true } }
            }
        }
    }
}
