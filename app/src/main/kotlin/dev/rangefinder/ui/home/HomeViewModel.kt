package dev.rangefinder.ui.home

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.rangefinder.AppGraph
import dev.rangefinder.camera.CameraException
import dev.rangefinder.link.LinkError
import dev.rangefinder.link.LinkException
import dev.rangefinder.link.LinkState
import dev.rangefinder.media.CameraFile
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

internal class HomeViewModel(private val graph: AppGraph) : ViewModel() {
    private val link = graph.link
    private val media = graph.media
    private var connecting: Job? = null

    private val connectError = MutableStateFlow<LinkError?>(null)
    private val wifiPermissionDenied = MutableStateFlow(false)

    val status: StateFlow<ConnectionStatus?> = combine(
        link.state, media.camera.state, connectError, wifiPermissionDenied,
    ) { link, library, error, denied ->
        connectionStatus(link, library.phase, library.indexed, error, denied)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /** New photos that are not already on their way to the phone. */
    val importable: StateFlow<List<CameraFile>> = combine(media.imports.newFiles, media.imports.queue) { new, queue ->
        val queued = queue.entries.filter { it.status.isActive }.mapTo(HashSet()) { it.key }
        new.filter { it.key !in queued }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** Null until read from disk, so the grid does not start out with the wrong size. */
    private val _savedColumns = MutableStateFlow<Int?>(null)
    val savedColumns: StateFlow<Int?> = _savedColumns.asStateFlow()

    init {
        viewModelScope.launch { graph.settings.gridColumns.collect { _savedColumns.value = it } }
        viewModelScope.launch {
            // Connected some other way, for example from Remote: the old error is history.
            link.state.collect { if (it is LinkState.Wifi) connectError.value = null }
        }
    }

    fun saveColumns(columns: Int) {
        graph.scope.launch { graph.settings.setGridColumns(columns) }
    }

    fun connect() {
        if (connecting?.isActive == true) return
        connectError.value = null
        wifiPermissionDenied.value = false
        connecting = viewModelScope.launch {
            try {
                link.openWifi()
            } catch (e: LinkException) {
                connectError.value = e.error
            } catch (_: CameraException) {
                connectError.value = LinkError.Unknown
            }
        }
    }

    fun onWifiPermissionDenied() {
        wifiPermissionDenied.value = true
    }

    /** Stops an attempt started here, or one another screen started. */
    fun cancelConnecting() {
        val own = connecting?.takeIf { it.isActive }
        if (own != null) own.cancel() else disconnect()
    }

    fun disconnect() {
        viewModelScope.launch { link.closeWifi() }
    }
}
