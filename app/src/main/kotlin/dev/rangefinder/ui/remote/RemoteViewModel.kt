package dev.rangefinder.ui.remote

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.rangefinder.AppGraph
import dev.rangefinder.settings.LiveViewTurn
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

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
    val volumeKeyShutter = graph.settings.volumeKeyShutter.stateIn(viewModelScope, SharingStarted.Eagerly, true)

    init {
        viewModelScope.launch { graph.settings.cameraHeld.first()?.let(controller::startFrom) }
        viewModelScope.launch { graph.settings.liveViewTurn.collect(controller::showTurned) }
    }

    fun setTurn(turn: LiveViewTurn) {
        graph.scope.launch { graph.settings.setLiveViewTurn(turn) }
    }

    fun setGridOverlay(shown: Boolean) {
        graph.scope.launch { graph.settings.setGridOverlay(shown) }
    }

    override fun onCleared() = controller.onStop()
}
