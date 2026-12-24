package dev.rangefinder.ui.pairing

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.dropUnlessResumed
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import dev.rangefinder.LocalAppGraph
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
 * The steps are a nested nav graph, so back and its predictive animation work as everywhere else.
 */
@Composable
fun PairingScreen(
    onPaired: () -> Unit,
) {
    val steps = rememberNavController()
    NavHost(steps, startDestination = Welcome) {
        composable<Welcome> {
            val access = rememberSetupAccess()
            WelcomeStep(
                onStart = dropUnlessResumed { steps.navigate(if (access.isReady) Prepare else Access) },
            )
        }
        composable<Access> {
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
            AccessStep(access, onBack = dropUnlessResumed { steps.popBackStack() })
        }
        composable<Prepare> {
            PrepareStep(
                onBack = dropUnlessResumed { steps.popBackStack() },
                onNext = dropUnlessResumed { steps.navigate(Find) },
            )
        }
        composable<Find> {
            val access = rememberSetupAccess()
            val onBack = dropUnlessResumed { steps.popBackStack() }
            val graph = LocalAppGraph.current
            val viewModel = viewModel { PairingViewModel(graph.link, graph.diagnostics) }
            if (access.isReady) {
                val state by viewModel.state.collectAsStateWithLifecycle()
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
