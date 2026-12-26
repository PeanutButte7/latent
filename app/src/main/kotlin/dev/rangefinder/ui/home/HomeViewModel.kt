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
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration.Companion.seconds

internal class HomeViewModel(private val graph: AppGraph) : ViewModel() {
    private val link = graph.link
    private val media = graph.media
    private var connecting: Job? = null

    private val connectError = MutableStateFlow<LinkError?>(null)
    private val wifiPermissionDenied = MutableStateFlow(false)

    /** An attempt the user asked for here is under way. */
    private val trying = MutableStateFlow(false)

    val status: StateFlow<ConnectionStatus?> = combine(
        link.state, media.camera.state, connectError, wifiPermissionDenied, trying,
    ) { link, library, error, denied, trying ->
        connectionStatus(link, library.phase, library.indexed, error, denied, trying)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /** New photos that are not already on their way to the phone. */
    val importable: StateFlow<List<CameraFile>> = combine(media.imports.newSoFar, media.imports.queue) { soFar, queue ->
        val new = soFar.files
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

    /** Looks for the camera first if it is not in reach. */
    fun connect() = attempt {
        val inReach = link.state.value !is LinkState.Searching
        if (!inReach) link.search()
        try {
            link.openWifi()
        } catch (e: LinkException) {
            // Not found is no failure to hold against a camera that turns up later.
            if (inReach || e.error != LinkError.BluetoothLost) connectError.value = e.error
        } catch (_: CameraException) {
            connectError.value = LinkError.Unknown
        }
    }

    /** Only looks for the camera: connecting needs a permission that is for when it is there. */
    fun search() = attempt {
        link.search()
        withTimeoutOrNull(SEARCH) { link.state.first { it !is LinkState.Searching } }
    }

    private fun attempt(block: suspend () -> Unit) {
        if (connecting?.isActive == true) return
        connectError.value = null
        wifiPermissionDenied.value = false
        trying.value = true
        connecting = viewModelScope.launch {
            try {
                block()
            } finally {
                // One that was cancelled may still be unwinding when the next has begun.
                if (connecting == null || connecting === coroutineContext.job) trying.value = false
            }
        }
    }

    fun onWifiPermissionDenied() {
        wifiPermissionDenied.value = true
    }

    /** Stops an attempt started here, and any the app or another screen started. */
    fun cancelConnecting() {
        connecting?.cancel()
        connecting = null
        trying.value = false
        disconnect()
    }

    fun disconnect() {
        viewModelScope.launch { link.closeWifi() }
    }

    private companion object {
        /** A camera that is there answers within eight. */
        val SEARCH = 10.seconds
    }
}
