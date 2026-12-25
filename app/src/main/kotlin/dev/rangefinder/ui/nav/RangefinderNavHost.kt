package dev.rangefinder.ui.nav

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
import dev.rangefinder.ui.pairing.PairingScreen
import dev.rangefinder.ui.remote.RemoteScreen
import dev.rangefinder.ui.settings.SettingsScreen
import dev.rangefinder.ui.theme.RangefinderTheme
import dev.rangefinder.ui.viewer.ViewerScreen

@Composable
fun RangefinderNavHost(navController: NavHostController = rememberNavController()) {
    val link = LocalAppGraph.current.link
    val library = LocalAppGraph.current.media.camera
    val startDestination: Any = remember { if (link.paired.value == null) Pairing else Home }

    NavHost(navController, startDestination) {
        composable<Pairing> {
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
        composable<Home> {
            HomeScreen(
                onOpenRemote = dropUnlessResumed { navController.navigate(Remote) },
                onOpenViewer = { source, startHandle ->
                    navController.navigate(Viewer(source, startHandle)) { launchSingleTop = true }
                },
                onOpenSettings = dropUnlessResumed { navController.navigate(Settings) },
            )
        }
        composable<Remote> {
            RangefinderTheme(forceDark = true) {
                RemoteScreen(
                    onBack = dropUnlessResumed { navController.popBackStack() },
                    onOpenViewer = { source, startHandle ->
                        navController.navigate(Viewer(source, startHandle)) { launchSingleTop = true }
                    },
                )
            }
        }
        composable<Viewer> { entry ->
            val route = entry.toRoute<Viewer>()
            ViewerScreen(
                source = route.source,
                startHandle = route.startHandle,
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
