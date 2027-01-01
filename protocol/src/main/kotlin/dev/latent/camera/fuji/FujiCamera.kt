package dev.latent.camera.fuji

import dev.latent.camera.Camera
import dev.latent.camera.CameraException
import dev.latent.camera.CameraGallery
import dev.latent.camera.CameraInfo
import dev.latent.camera.CameraMode
import dev.latent.camera.CameraRemote
import dev.latent.camera.DisconnectReason
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.TimeSource

/** A connected camera. Create through [FujiCameraConnector]. */
internal class FujiCamera(
    override val info: CameraInfo,
    private val session: FujiSession,
    private val streams: FujiStreams,
    private val modes: FujiModes,
) : Camera {
    private val config = session.config
    private val catalog = FujiCatalog(session, modes.dialect)

    // Changed only with the session's lock held. [stay] counts mode switches.
    private var stay = 0
    private var gallery: FujiGallery? = null
    private var remote: FujiRemote? = null

    private val _mode = MutableStateFlow(CameraMode.Idle)
    override val mode: StateFlow<CameraMode> = _mode.asStateFlow()

    override val disconnected: StateFlow<DisconnectReason?> = session.disconnected

    /** Takes over the session after setup, which leaves the camera browsing. */
    suspend fun start() {
        session.exclusive {
            catalog.onEnter()
            openedGallery()
        }
        session.onChanges = { remote?.onChanges() }
        session.onEnd = { _mode.value = CameraMode.Closed }
        session.scope.launch { keepAlive() }
    }

    private suspend fun keepAlive() {
        while (true) {
            delay(if (mode.value == CameraMode.Remote) config.remotePoll else config.galleryPoll)
            try {
                session.exclusive {
                    session.pollEvents()
                    if (gallery != null) catalog.sync()
                    remote?.tick()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: CameraException) {
                if (disconnected.value != null) return
                session.log("polling: ${e.message}")
            }
        }
    }

    override suspend fun openGallery(): CameraGallery = session.exclusive {
        gallery ?: switch(CameraMode.Gallery) {
            modes.enterGallery()
            catalog.onEnter()
            openedGallery()
        }
    }

    override suspend fun openRemote(): CameraRemote = session.exclusive {
        if (!info.supportsRemote) throw CameraException.Unsupported("This camera has no remote control")
        remote ?: switch(CameraMode.Remote) {
            modes.enterRemote()
            FujiRemote(session, streams, catalog::nameNewFile, guard(), modes.descriptors).also {
                remote = it
                setMode(CameraMode.Remote)
            }
        }
    }

    private fun openedGallery() = FujiGallery(catalog, guard()).also {
        gallery = it
        setMode(CameraMode.Gallery)
    }

    /**
     * Leaves the current mode and runs [enter]. If that fails the camera is in neither mode and
     * either one can be tried again.
     */
    private suspend fun <T> switch(target: CameraMode, enter: suspend () -> T): T {
        session.log("mode: ${mode.value} -> $target")
        val from = mode.value
        val started = TimeSource.Monotonic.markNow()
        val previous = remote
        stay++
        gallery = null
        remote = null
        setMode(CameraMode.Idle)
        // Half a mode switch would confuse the camera, so cancelling waits for the end of it.
        return withContext(NonCancellable) {
            previous?.leave()
            modes.leaveRemote()
            val left = started.elapsedNow()
            enter().also {
                val total = started.elapsedNow()
                session.timing("mode $from -> $target: ${total.inWholeMilliseconds} ms, leaving ${left.inWholeMilliseconds} ms of it")
            }
        }
    }

    private fun setMode(value: CameraMode) {
        _mode.value = value
        // The session may have ended at the same moment.
        if (disconnected.value != null) _mode.value = CameraMode.Closed
    }

    /** Lets calls through for as long as the camera stays in the mode it is in now. */
    private fun guard(): ModeGuard = object : ModeGuard {
        private val mine = stay

        override suspend fun <T> run(block: suspend () -> T): T = session.exclusive {
            if (stay != mine) {
                throw CameraException.Rejected(Rc.OPERATION_NOT_SUPPORTED, "The camera has left this mode")
            }
            block()
        }
    }

    override suspend fun close() {
        if (disconnected.value != null) return
        session.log("closing")
        session.closing = true
        val goodbye = session.scope.launch {
            session.exclusiveToClose {
                try {
                    remote?.leave()
                    modes.leaveRemote()
                } catch (e: CameraException) {
                    // The camera has gone already. Nobody awaits this coroutine, so thrown on it would end the app.
                    session.log("closing: ${e.message}")
                }
                session.closePolitely()
            }
        }
        // An app being torn down must still get to say goodbye.
        withContext(NonCancellable) {
            withTimeoutOrNull(config.closeTimeout) { goodbye.join() }
            // Also what ends an operation that would not let go of the connection.
            session.end(DisconnectReason.ClosedByApp)
        }
    }
}
