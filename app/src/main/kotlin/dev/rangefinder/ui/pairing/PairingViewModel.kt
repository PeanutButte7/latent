package dev.rangefinder.ui.pairing

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.rangefinder.diag.DiagnosticsLog
import dev.rangefinder.link.CameraLink
import dev.rangefinder.link.DiscoveredCamera
import dev.rangefinder.link.LinkError
import dev.rangefinder.link.LinkException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlin.time.Duration.Companion.seconds

sealed interface PairingState {
    /** @param slow true once searching has gone on for a while without a camera to pair. */
    data class Searching(
        val cameras: List<DiscoveredCamera> = emptyList(),
        val slow: Boolean = false,
    ) : PairingState

    data class Pairing(val camera: DiscoveredCamera) : PairingState

    /** @param camera null when the search itself failed. */
    data class Failed(val camera: DiscoveredCamera?, val error: LinkError) : PairingState

    data class Paired(val cameraName: String) : PairingState
}

/**
 * Finds and pairs a camera. The link scans only while [state] is collected and searching.
 * Clearing the view model cancels a pairing in progress.
 */
class PairingViewModel(
    private val link: CameraLink,
    private val diagnostics: DiagnosticsLog,
) : ViewModel() {
    private sealed interface Phase {
        /** Not a data object: every new search must restart the scan. */
        class Search : Phase

        data class Fixed(val state: PairingState) : Phase
    }

    private val phase = MutableStateFlow<Phase>(Phase.Search())
    private var attempt: Job? = null

    @OptIn(ExperimentalCoroutinesApi::class)
    val state: StateFlow<PairingState> = phase
        .flatMapLatest { phase ->
            when (phase) {
                is Phase.Search -> searchUnlessPaired()
                is Phase.Fixed -> flowOf(phase.state)
            }
        }
        // The grace period spans a rotation, so that it does not restart the scan.
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(1_000), PairingState.Searching())

    fun pair(camera: DiscoveredCamera) {
        if (attempt?.isActive == true) return
        phase.value = Phase.Fixed(PairingState.Pairing(camera))
        attempt = viewModelScope.launch {
            phase.value = Phase.Fixed(
                try {
                    link.pair(camera)
                    PairingState.Paired(link.paired.value?.name ?: camera.name)
                } catch (e: Exception) {
                    PairingState.Failed(camera, e.toLinkError("pairing"))
                },
            )
        }
    }

    /** Cancels a pairing in progress, if any, and looks for cameras again. */
    fun searchAgain() {
        attempt?.cancel()
        attempt = null
        phase.value = Phase.Search()
    }

    /** An attempt can still go through in the instant the user cancels it or steps back. */
    @OptIn(ExperimentalCoroutinesApi::class)
    private fun searchUnlessPaired(): Flow<PairingState> = link.paired.flatMapLatest { paired ->
        if (paired != null) flowOf(PairingState.Paired(paired.name)) else search()
    }

    private fun search(): Flow<PairingState> {
        val slow = flow {
            emit(false)
            delay(SLOW_SEARCH)
            emit(true)
        }
        return combine(link.discover().onStart { emit(emptyList()) }, slow) { cameras, isSlow ->
            PairingState.Searching(
                // Not by signal strength: it jitters, and rows must not move under a finger.
                cameras = cameras.sortedWith(
                    compareByDescending(DiscoveredCamera::inPairingMode).thenBy { it.name }.thenBy { it.address },
                ),
                slow = isSlow && cameras.none { it.inPairingMode },
            ) as PairingState
        }.catch { emit(PairingState.Failed(camera = null, it.toLinkError("search"))) }
    }

    private suspend fun Throwable.toLinkError(during: String): LinkError {
        // Rethrows when this coroutine was cancelled. A stray timeout from the link is a failure.
        currentCoroutineContext().ensureActive()
        diagnostics.log("setup", "$during failed: $this")
        return when (this) {
            is LinkException -> error
            is CancellationException -> LinkError.Timeout
            else -> LinkError.Unknown
        }
    }

    companion object {
        val SLOW_SEARCH = 15.seconds
    }
}
