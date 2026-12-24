package dev.rangefinder.ui.remote

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.rangefinder.AppGraph
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** Ties [RemoteController] to the screen's lifetime and the stored preferences. */
internal class RemoteViewModel(private val graph: AppGraph) : ViewModel() {
    val controller = RemoteController(graph.link, scope = viewModelScope, commandScope = graph.scope)

    val gridOverlay = graph.settings.gridOverlay.stateIn(viewModelScope, SharingStarted.Eagerly, false)
    val volumeKeyShutter = graph.settings.volumeKeyShutter.stateIn(viewModelScope, SharingStarted.Eagerly, true)

    fun setGridOverlay(shown: Boolean) {
        graph.scope.launch { graph.settings.setGridOverlay(shown) }
    }

    override fun onCleared() = controller.onStop()
}
