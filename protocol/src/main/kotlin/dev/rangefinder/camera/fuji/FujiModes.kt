// Sequences ported from petabyt/fudge (libfuji/lib/fuji.c), which derived them from captures of
// Fujifilm's Camera Remote and XApp talking to real cameras.
package dev.rangefinder.camera.fuji

import dev.rangefinder.camera.CameraException
import kotlinx.coroutines.delay
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

/** Which of Fujifilm's apps we imitate. The camera's operations differ between them. */
internal enum class Dialect {
    /** "Camera Remote", the older app: objects are numbered 1..n. */
    Legacy,

    /** "XApp", after a Bluetooth handover on newer firmware: objects have real handles. */
    XApp,

    /** Bodies without remote control: browsing only. */
    ViewOnly,
}

/**
 * Moves the camera between browsing and remote mode. All functions need the session's lock.
 *
 * Only [ClientState] changes and opening the capture stream are mandatory. The version properties
 * in between are negotiated on a best-effort basis, because firmware differs in which it accepts.
 */
internal class FujiModes(private val session: FujiSession, private val streams: FujiStreams) {
    private val log = session.log

    var dialect = Dialect.Legacy
        private set

    /** Transaction that opened remote mode, which closing it must name; null outside remote mode. */
    private var openCapture: Int? = null

    /** Raw property descriptors as read on the way into remote mode. */
    var descriptors: ByteArray? = null
        private set

    /** Set after connecting: from then on, cancelling a mode switch must not cost the session. */
    var established = false

    // ---- Connecting -----------------------------------------------------------------------------

    /** Polls until the photographer has allowed access. */
    suspend fun awaitAccess(onWaiting: () -> Unit) {
        val started = TimeSource.Monotonic.markNow()
        session.pollEvents()
        while (true) {
            var state = session.props[Prop.CAMERA_STATE]
            if (state == null && started.elapsedNow() > 3.seconds) {
                // UNVERIFIED: every known body lists DF00 in its first events. If the trace shows this
                // line on the X100V, check what the property itself says while the OK prompt is up.
                state = session.getInt(Prop.CAMERA_STATE)
                log("camera state never announced, read as $state")
                if (state == null) return
                session.props[Prop.CAMERA_STATE] = state
            }
            if (state != null && state != CameraState.WAIT_FOR_ACCESS.toLong()) return
            if (state != null) onWaiting()
            if (started.elapsedNow() > session.config.confirmationTimeout) {
                throw CameraException.Refused("Nobody confirmed the connection on the camera")
            }
            delay(session.config.accessPoll)
            session.pollEvents()
        }
    }

    /** Leaves the camera browsing. [awaitingAnswer] runs the one step that may show a prompt. */
    suspend fun setUp(viaBluetoothHandover: Boolean, awaitingAnswer: suspend (suspend () -> Unit) -> Unit) {
        val state = session.props[Prop.CAMERA_STATE]?.toInt() ?: CameraState.REMOTE_ACCESS
        if (state == CameraState.MULTIPLE_TRANSFER || state == CameraState.PC_AUTO_SAVE) {
            throw CameraException.Unsupported(
                "The camera is in ${if (state == CameraState.PC_AUTO_SAVE) "PC auto save" else "image transfer"} mode",
            )
        }
        val objectVersion = session.getInt(Prop.REMOTE_GET_OBJECT_VERSION)
        val remoteVersion = session.getInt(Prop.REMOTE_VERSION)
        log("state $state, remote version ${remoteVersion?.let(::hex)}, object version ${objectVersion?.let(::hex)}")

        if (state == CameraState.FULL_ACCESS && remoteVersion == null) {
            dialect = Dialect.ViewOnly
            awaitingAnswer { setClientState(ClientState.VIEW_ALL) }
            session.pollEvents()
            echo(Prop.GET_OBJECT_VERSION)
            return
        }

        // UNVERIFIED: whether the X100V speaks XApp after a handover. Its generation (X-T4) reports
        // remote version 2000A, above the 20007 where fudge switches. If browsing fails after a
        // Bluetooth connection but works from the camera's Wi-Fi menu, this choice is the suspect;
        // "dialect" lines in the trace show what was tried.
        val xapp = viaBluetoothHandover && (remoteVersion == null || remoteVersion >= FIRST_XAPP_VERSION)
        val candidates = if (xapp) listOf(Dialect.XApp, Dialect.Legacy) else listOf(Dialect.Legacy, Dialect.XApp)
        for (candidate in candidates) {
            log("dialect: trying $candidate")
            val state01 = if (candidate == Dialect.XApp) ClientState.XAPP_GALLERY else ClientState.REMOTE
            val asked = TimeSource.Monotonic.markNow()
            if (session.attempt { awaitingAnswer { setClientState(state01) } } == null) continue
            val accepted = TimeSource.Monotonic.markNow()
            dialect = candidate
            session.pollEvents()
            if (candidate == Dialect.XApp) prepareXAppGallery() else setUpLegacy(state)
            log("dialect: $candidate")
            session.timing(
                "set up: client state ${(accepted - asked).inWholeMilliseconds} ms, " +
                    "preparing the gallery ${accepted.elapsedNow().inWholeMilliseconds} ms",
            )
            return
        }
        throw CameraException.Refused("The camera refused the connection")
    }

    private suspend fun setUpLegacy(state: Int) {
        if (state == CameraState.REMOTE_ACCESS) session.getInt(Prop.STORAGE_ID)
        negotiateRemoteVersion()
        // Without a round trip through remote mode, cameras stop responding while browsing.
        startRemote()
        leaveRemote()
        enterGallery()
    }

    // ---- Switching ------------------------------------------------------------------------------

    suspend fun enterGallery() {
        if (dialect == Dialect.ViewOnly) return
        session.pollEvents()
        session.trySetProp(Prop.CAMERA_STATE, CameraState.REMOTE_ACCESS.toLong(), 2)
        // The camera confirms the state in its events and refreshes the object count.
        session.pollEvents()
        session.pollEvents()
        if (dialect == Dialect.XApp) {
            setClientState(ClientState.XAPP_GALLERY)
            prepareXAppGallery()
        } else {
            setClientState(ClientState.REMOTE_GALLERY)
            session.pollEvents()
            val current = session.getInt(Prop.REMOTE_GET_OBJECT_VERSION)
            // UNVERIFIED: fudge always sets 5 here, though X-S10 and X-H1 are said to want 4. If this
            // is rejected in the trace, the camera's own value is sent back instead.
            if (!session.trySetProp(Prop.REMOTE_GET_OBJECT_VERSION, 5, 4) && current != null) {
                session.trySetProp(Prop.REMOTE_GET_OBJECT_VERSION, current, 4)
            }
        }
        session.pollEvents()
    }

    /** From browsing (or nothing) into remote mode. */
    suspend fun enterRemote() {
        if (dialect == Dialect.ViewOnly) throw CameraException.Unsupported("This camera has no remote control")
        session.trySetProp(Prop.CAMERA_STATE, CameraState.REMOTE_ACCESS.toLong(), 2)
        session.pollEvents()
        if (dialect == Dialect.XApp) {
            setClientState(ClientState.XAPP_LIVE_VIEW)
            echo(Prop.REMOTE_EX_VERSION)
        } else {
            enterLegacyRemoteState()
        }
        try {
            startRemote()
        } catch (e: CameraException.Rejected) {
            if (dialect != Dialect.XApp) throw e
            // UNVERIFIED: on re-entry fudge also runs the legacy steps in XApp sessions, by accident or
            // not. They are kept as a fallback; the trace shows whether the X100V ever needs them.
            log("remote mode refused, trying the older sequence")
            enterLegacyRemoteState()
            startRemote()
        }
    }

    private suspend fun enterLegacyRemoteState() {
        setClientState(ClientState.REMOTE)
        negotiateRemoteVersion()
        session.pollEvents()
    }

    private suspend fun startRemote() {
        descriptors = session.attempt { session.request(Op.GET_PROPERTY_DESCRIPTORS).data }
        session.request(Op.INITIATE_OPEN_CAPTURE, 0, 0)
        openCapture = session.lastTransaction
        streams.onRemoteStarted()
        session.pollEvents()
        // Only a camera that has yet to open its ports needs the pause.
        if (!streams.areOpen) delay(50.milliseconds)
        streams.ensureOpen()
    }

    suspend fun leaveRemote() {
        val transaction = openCapture ?: return
        openCapture = null
        streams.onRemoteEnding()
        session.pollEvents()
        session.attempt { session.request(Op.TERMINATE_OPEN_CAPTURE, transaction) }
    }

    // ---- Steps ----------------------------------------------------------------------------------

    /** The camera may put a prompt on its screen and answer only once that is dismissed. */
    private suspend fun setClientState(state: Int) {
        log("client state -> $state")
        val value = session.encodeValue(state.toLong(), 2)
        val reply = session.transact(
            Op.SET_PROP, Prop.CLIENT_STATE,
            data = value,
            idle = if (established) session.config.replyTimeout else session.config.confirmationTimeout,
            abortable = !established,
        )
        if (reply.code != Rc.OK) throw session.rejected(Op.SET_PROP, reply.code)
    }

    private suspend fun negotiateRemoteVersion() {
        val current = session.getInt(Prop.REMOTE_VERSION)
        if (!session.trySetProp(Prop.REMOTE_VERSION, CLIENT_REMOTE_VERSION, 4) && current != null) {
            session.trySetProp(Prop.REMOTE_VERSION, current, 4)
        }
    }

    /** Reads a version property and sends the same bytes back, which is how the apps agree to it. */
    private suspend fun echo(code: Int) {
        session.attempt {
            val value = session.getProp(code)
            if (value.isNotEmpty()) session.request(Op.SET_PROP, code, data = value)
        }
    }

    /**
     * What XApp reads before it lists files. The answers are not needed, but the camera is only
     * known to serve files after these.
     */
    private suspend fun prepareXAppGallery() {
        echo(Prop.PHOTO_VIEW_EX_VERSION)
        session.trySetProp(Prop.COMPRESS_SMALL, 0, 2)
        session.trySetProp(Prop.CORRECT_FILE_SIZE, 0, 2)
        session.getInt(Prop.STORAGE_ID)
        val firstInfo = session.attempt { session.transact(Op.GET_PREVIEW_OBJECT_INFO, FIRST_XAPP_OBJECT) }
        if (firstInfo?.code == Rc.OK) {
            session.attempt { session.transact(Op.GET_PREVIEW_THUMB, FIRST_XAPP_OBJECT) }
        }
        session.attempt { session.transact(Op.GET_FILTER_PROPS) }
        session.getInt(Prop.UNKNOWN_D22B)
        session.attempt { session.transact(Op.GET_IMPORT_DATES, 0, 30_000) }
    }

    private companion object {
        /** The version Camera Remote claims to support. */
        const val CLIENT_REMOTE_VERSION = 0x2000CL
        const val FIRST_XAPP_VERSION = 0x20007L
        const val FIRST_XAPP_OBJECT = 0x10000001
    }
}
