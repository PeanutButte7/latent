package dev.rangefinder.ui.remote

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.rangefinder.AppGraph
import dev.rangefinder.settings.LiveViewTurn
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlin.time.Duration.Companion.seconds

/** Ties [RemoteController] to the screen's lifetime and the stored preferences. */
internal class RemoteViewModel(private val graph: AppGraph) : ViewModel() {
    val timing: (String) -> Unit = { graph.diagnostics.log("timing", it) }
    val controller = RemoteController(
        graph.link,
        scope = viewModelScope,
        commandScope = graph.scope,
        onHeld = { graph.scope.launch { graph.settings.setCameraHeld(it) } },
        timing = timing,
    )

    val gridOverlay = graph.settings.gridOverlay.stateIn(viewModelScope, SharingStarted.Eagerly, false)
    val fill = graph.settings.liveViewFill.stateIn(viewModelScope, SharingStarted.Eagerly, true)
    val volumeKeyShutter = graph.settings.volumeKeyShutter.stateIn(viewModelScope, SharingStarted.Eagerly, true)

    @OptIn(FlowPreview::class)
    private suspend fun rememberSettings() {
        controller.startFrom(decodeSettings(graph.settings.remoteSettings.first()))
        // Not each step of a dial being turned.
        controller.state.filter { it.live && it.settings.isNotEmpty() }.map { it.settings }.distinctUntilChanged().debounce(1.seconds)
            .collect { graph.settings.setRemoteSettings(encodeSettings(it)) }
    }

    init {
        viewModelScope.launch { rememberSettings() }
        viewModelScope.launch {
            controller.state.mapNotNull { it.status.shotsRemaining.takeIf { _ -> it.live } }.collect(graph::setShotsRemaining)
        }
        viewModelScope.launch { graph.settings.cameraHeld.first()?.let(controller::startFrom) }
        viewModelScope.launch { graph.settings.liveViewTurn.collect(controller::showTurned) }
    }

    fun setTurn(turn: LiveViewTurn) {
        graph.scope.launch { graph.settings.setLiveViewTurn(turn) }
    }

    fun setGridOverlay(shown: Boolean) {
        graph.scope.launch { graph.settings.setGridOverlay(shown) }
    }

    fun setFill(fill: Boolean) {
        graph.scope.launch { graph.settings.setLiveViewFill(fill) }
    }

    override fun onCleared() = controller.onStop()
}
