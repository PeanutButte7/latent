// Remote shooting from hkr/fuji-cam-wifi-tool (commands.cpp, settings.cpp) and gphoto/libgphoto2
// (camlibs/ptp2: Fuji capture, AF status and movie handling).
package dev.rangefinder.camera.fuji

import dev.rangefinder.camera.CameraException
import dev.rangefinder.camera.CameraRemote
import dev.rangefinder.camera.CaptureResult
import dev.rangefinder.camera.FocusState
import dev.rangefinder.camera.LiveFrame
import dev.rangefinder.camera.MediaHandle
import dev.rangefinder.camera.RemoteSetting
import dev.rangefinder.camera.RemoteStatus
import dev.rangefinder.camera.SettingId
import dev.rangefinder.camera.SettingOption
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

private val settingCodes = mapOf(
    SettingId.Iso to Prop.ISO,
    SettingId.ShutterSpeed to Prop.SHUTTER_SPEED,
    SettingId.Aperture to Prop.F_NUMBER,
    SettingId.ExposureCompensation to Prop.EXPOSURE_BIAS,
    SettingId.WhiteBalance to Prop.WHITE_BALANCE,
    SettingId.FilmSimulation to Prop.FILM_SIMULATION,
    SettingId.FlashMode to Prop.FLASH_MODE,
    SettingId.SelfTimer to Prop.SELF_TIMER,
    SettingId.FocusMode to Prop.FOCUS_MODE,
    SettingId.ExposureMode to Prop.EXPOSURE_MODE,
    SettingId.ImageQuality to Prop.IMAGE_QUALITY,
    SettingId.ImageSize to Prop.IMAGE_SIZE,
    SettingId.DynamicRange to Prop.DYNAMIC_RANGE,
    SettingId.DriveMode to Prop.RELEASE_MODE,
)

/** One stay in remote mode. Functions without [guard] are for [FujiCamera], which holds the lock. */
internal class FujiRemote(
    private val session: FujiSession,
    private val streams: FujiStreams,
    private val dialect: Dialect,
    private val guard: ModeGuard,
    initialDescriptors: ByteArray?,
) : CameraRemote {
    private val log = session.log
    private val config = session.config

    private var descriptors: Map<Int, PropDescriptor> = emptyMap()
    private var loggedDescriptors: ByteArray? = null
    private var canReadDescriptorsAgain = true
    private var descriptorsStale = false
    private var exposureMode: Long? = null

    /** The camera is holding focus for us and has to be told to let go. */
    private var focusHeld = false

    /** This body tells "locked" and "failed" apart from "working on it". */
    private var hasClearAfStatus = false
    private var movieTransaction: Int? = null
    private var lastPreview: ByteArray? = null

    private val _settings = MutableStateFlow<Map<SettingId, RemoteSetting>>(emptyMap())
    override val settings: StateFlow<Map<SettingId, RemoteSetting>> = _settings.asStateFlow()

    private val _status = MutableStateFlow(RemoteStatus())
    override val status: StateFlow<RemoteStatus> = _status.asStateFlow()

    override val liveView: Flow<LiveFrame> = streams.frames

    init {
        initialDescriptors?.let { payload ->
            readDescriptors(payload)
            // The events polled since then are newer than the values in here.
            descriptors.values.forEach { session.props.putIfAbsent(it.code, it.current) }
        }
        exposureMode = session.props[Prop.EXPOSURE_MODE]
        refresh()
    }

    // ---- State ----------------------------------------------------------------------------------

    /** Call when the camera has reported changes. */
    fun onChanges() {
        val mode = session.props[Prop.EXPOSURE_MODE]
        if (mode != exposureMode) {
            exposureMode = mode
            descriptorsStale = true
        }
        refresh()
    }

    /** Call regularly between other operations. */
    suspend fun tick() {
        if (!descriptorsStale || !canReadDescriptorsAgain) return
        descriptorsStale = false
        // UNVERIFIED: reading descriptors while remote mode is running. The apps only seem to do so on
        // the way in. What can be set depends on the exposure mode, so it is worth trying; a camera
        // that will not answer is not asked again. Look for this operation failing after a mode change.
        val payload = session.attempt {
            session.request(Op.GET_PROPERTY_DESCRIPTORS, idle = config.optionalReplyTimeout).data
        }
        if (payload == null) {
            canReadDescriptorsAgain = false
            return
        }
        readDescriptors(payload)
        descriptors.values.forEach { session.props[it.code] = it.current }
        refresh()
    }

    private fun readDescriptors(payload: ByteArray) {
        if (loggedDescriptors?.contentEquals(payload) != true) log("descriptors: ${hexDump(payload, 2048)}")
        loggedDescriptors = payload
        descriptors = parsePropDescriptors(payload) { entry, why -> log("descriptor skipped, $why: ${hexDump(entry, 64)}") }
            .associateBy { it.code }
    }

    private fun refresh() {
        _settings.value = settingCodes.mapNotNull { (id, code) -> describe(id, code)?.let { id to it } }.toMap()
        _status.update {
            it.copy(
                batteryPercent = session.props[Prop.BATTERY]?.let(FujiLabels::batteryPercent),
                shotsRemaining = session.props[Prop.SHOTS_REMAINING]?.takeIf { shots -> shots < 1_000_000 }?.toInt(),
            )
        }
    }

    private fun describe(id: SettingId, code: Int): RemoteSetting? {
        val descriptor = descriptors[code]
        val value = session.props[code] ?: return null
        // Event values are always 32 bits wide, those in descriptors as wide as the property.
        val current = if (descriptor != null) value and mask(ptpTypeSize(descriptor.type) ?: 4) else value
        val values = descriptor?.values.orEmpty()
        fun option(raw: Long) = FujiLabels.label(id, raw, values)?.let { SettingOption(raw, it) }
        val selectable = descriptor != null && descriptor.writable && values.size > 1
        return RemoteSetting(
            id = id,
            current = option(current),
            options = if (selectable) values.distinct().mapNotNull(::option) else emptyList(),
        )
    }

    private fun mask(size: Int) = if (size >= 8) -1L else (1L shl (8 * size)) - 1

    // ---- Settings -------------------------------------------------------------------------------

    override suspend fun set(id: SettingId, option: SettingOption) = guard.run {
        val code = settingCodes.getValue(id)
        val setting = settings.value[id]
        val descriptor = descriptors[code]
        if (setting == null || descriptor == null || setting.options.isEmpty()) {
            throw CameraException.Rejected(Rc.ACCESS_DENIED, "$id cannot be changed right now")
        }
        if (setting.options.none { it.raw == option.raw }) {
            throw CameraException.Rejected(Rc.INVALID_PROP_VALUE, "$id does not accept ${option.label}")
        }
        // Bodies refuse changes while focus is held.
        if (focusHeld) releaseFocus()
        try {
            write(code, option.raw, ptpTypeSize(descriptor.type) ?: 4)
        } catch (e: CameraException.Rejected) {
            stepTo(code, option.raw, e)
        }
        session.props[code] = option.raw
        if (id == SettingId.ExposureMode) {
            exposureMode = option.raw
            descriptorsStale = true
        }
        refresh()
        tick()
    }

    private suspend fun write(code: Int, raw: Long, size: Int) {
        try {
            session.setProp(code, raw, size)
        } catch (e: CameraException.Rejected) {
            // UNVERIFIED: the width of a value. The property's own width is what PTP prescribes, but
            // fuji-cam-wifi-tool always sends four bytes. The trace shows which one is accepted.
            if (e.responseCode != Rc.INVALID_PROP_FORMAT || size == 4) throw e
            session.setProp(code, raw, 4)
        }
    }

    /**
     * Some bodies only let exposure values be nudged up or down. Walks to [target], checking after
     * every step what the camera made of it, and throws [refusal] if that does not work either.
     */
    private suspend fun stepTo(code: Int, target: Long, refusal: CameraException.Rejected) {
        val op = when (code) {
            Prop.F_NUMBER -> Op.STEP_F_NUMBER
            Prop.SHUTTER_SPEED -> Op.STEP_SHUTTER_SPEED
            Prop.EXPOSURE_BIAS -> Op.STEP_EXPOSURE_BIAS
            else -> throw refusal
        }
        // UNVERIFIED: 1 steps towards faster shutter speeds, higher f-numbers and more exposure.
        fun position(raw: Long): Double = when (code) {
            Prop.SHUTTER_SPEED -> 1 / (FujiLabels.shutterSeconds(raw) ?: throw refusal)
            Prop.EXPOSURE_BIAS -> raw.toShort().toDouble()
            else -> raw.toDouble()
        }

        val width = mask(ptpTypeSize(descriptors.getValue(code).type) ?: 4)
        fun current() = session.props[code]?.and(width) ?: throw refusal
        val up = position(target) > position(current())
        repeat(MAX_STEPS) {
            val before = current()
            if (before == target) return
            if (position(target) > position(before) != up) throw refusal // stepped past it
            try {
                session.request(op, if (up) 1 else 0)
            } catch (_: CameraException.Rejected) {
                throw refusal
            }
            var polls = 0
            while (current() == before) {
                if (polls++ == 10) throw refusal
                delay(config.focusPoll)
                session.pollEvents()
            }
        }
        if (current() != target) throw refusal
    }

    // ---- Focus ----------------------------------------------------------------------------------

    override suspend fun focusAt(x: Float, y: Float) = guard.run {
        require(x in 0f..1f && y in 0f..1f) { "Focus point ($x, $y) is outside the frame" }
        val point = FocusGrid(descriptors[Prop.FOCUS_POINT]?.range?.max, session.props[Prop.FOCUS_POINT]).point(x, y)
        if (!focus(point)) {
            // Let go, but leave the result on the screen.
            releaseFocus()
            _status.update { it.copy(focus = FocusState.Failed) }
        }
    }

    override suspend fun halfPress(): Boolean = guard.run {
        val grid = FocusGrid(descriptors[Prop.FOCUS_POINT]?.range?.max, session.props[Prop.FOCUS_POINT])
        try {
            focus(grid.current())
        } catch (e: CameraException.Rejected) {
            log("half-press refused: ${e.message}")
            _status.update { it.copy(focus = FocusState.Failed) }
            false
        }
    }

    override suspend fun releaseHalfPress() = guard.run { releaseFocus() }

    /** Focuses at [point] and keeps the lock. Returns whether the camera found focus. */
    private suspend fun focus(point: Int): Boolean {
        if (focusHeld) releaseFocus()
        _status.update { it.copy(focus = FocusState.Focusing) }
        var finished = false
        try {
            session.props.remove(Prop.AF_STATUS)
            // Before the request, since it may be cancelled after the camera has acted on it.
            focusHeld = true
            try {
                session.request(Op.LOCK_S1, point)
            } catch (e: CameraException.Rejected) {
                focusHeld = false
                throw e
            }
            val locked = awaitFocus()
            _status.update { it.copy(focus = if (locked) FocusState.Locked else FocusState.Failed) }
            finished = true
            return locked
        } finally {
            if (!finished) withContext(NonCancellable) { releaseFocus() }
        }
    }

    private suspend fun awaitFocus(): Boolean {
        val started = TimeSource.Monotonic.markNow()
        var ambiguous = 0
        while (true) {
            session.pollEvents()
            when (session.props[Prop.AF_STATUS]) {
                2L -> return true.also { hasClearAfStatus = true }
                3L -> return false.also { hasClearAfStatus = true }
                // UNVERIFIED: libgphoto2 reads 1 as "still focusing", fuji-cam-wifi-tool as "locked".
                // Until this camera has shown a 2 or 3, a 1 that lasts is taken as locked. Watch
                // D209 in the trace for a tap that focuses and one on a blank wall.
                1L -> if (++ambiguous >= AMBIGUOUS_POLLS && !hasClearAfStatus) return true
                // Not reported at all: the camera accepted the lock and that is all we will know.
                null -> if (++ambiguous >= AMBIGUOUS_POLLS) return true
                else -> ambiguous = 0
            }
            if (started.elapsedNow() > config.focusTimeout) return false
            delay(config.focusPoll)
        }
    }

    private suspend fun releaseFocus() {
        val held = focusHeld
        focusHeld = false
        if (held) {
            try {
                session.attempt { session.request(Op.UNLOCK_S1) }
            } catch (e: CameraException) {
                log("releasing focus: ${e.message}")
            }
        }
        _status.update { it.copy(focus = FocusState.Idle) }
    }

    // ---- Shooting -------------------------------------------------------------------------------

    override suspend fun capture(): CaptureResult = guard.run {
        rejectWhileRecording()
        _status.update { it.copy(busy = true) }
        val events = Channel<CameraEvent>(Channel.UNLIMITED)
        val collector = session.scope.launch(start = CoroutineStart.UNDISPATCHED) {
            streams.events.collect { events.trySend(it) }
        }
        try {
            lastPreview = null
            val patience = config.captureTimeout + shootingTime()
            val shotsBefore = session.props[Prop.SHOTS_REMAINING]
            // UNVERIFIED: InitiateCapture alone focuses first when nothing is held, as in fudge and
            // fuji-cam-wifi-tool. If photos taken from the app are out of focus, this is why.
            session.request(Op.INITIATE_CAPTURE, 0, 0, idle = config.replyTimeout + shootingTime())
            val added = awaitCapture(events, shotsBefore, patience)
            lastPreview = readPreview()
            CaptureResult(added ?: laterHandle(events))
        } finally {
            collector.cancel()
            withContext(NonCancellable) { releaseFocus() }
            _status.update { it.copy(busy = false) }
        }
    }

    private fun shootingTime(): Duration {
        val timer = session.props[Prop.SELF_TIMER]?.let(FujiLabels::selfTimerSeconds) ?: 0
        val exposure = session.props[Prop.SHUTTER_SPEED]?.let(FujiLabels::shutterSeconds) ?: 0.0
        // Twice the exposure, since long ones may be followed by a noise-reduction frame.
        return timer.seconds + (exposure * 2).coerceIn(0.0, 1800.0).seconds
    }

    /** Waits for any sign that the photo was taken; returns the new file if the sign names it. */
    private suspend fun awaitCapture(events: Channel<CameraEvent>, shotsBefore: Long?, patience: Duration): MediaHandle? {
        val started = TimeSource.Monotonic.markNow()
        while (started.elapsedNow() < patience) {
            while (true) {
                val event = events.tryReceive().getOrNull() ?: break
                when (event.code) {
                    Ev.OBJECT_ADDED, Ev.FUJI_OBJECT_ADDED -> return handleOf(event)
                    Ev.FUJI_PREVIEW_AVAILABLE, Ev.CAPTURE_COMPLETE -> return null
                }
            }
            session.pollEvents(idle = config.replyTimeout + shootingTime())
            val shots = session.props[Prop.SHOTS_REMAINING]
            if (shots != null && shotsBefore != null && shots < shotsBefore) return null
            delay(config.focusPoll)
        }
        log("capture: no sign of a photo after $patience")
        return null
    }

    /** The preview often comes before the file is written; give the file's event a moment. */
    private suspend fun laterHandle(events: Channel<CameraEvent>): MediaHandle? {
        // Legacy events do not say which file it is, so there is nothing to wait for.
        if (dialect != Dialect.XApp) return null
        return withTimeoutOrNull(1000.milliseconds) {
            var event = events.receive()
            while (event.code != Ev.OBJECT_ADDED && event.code != Ev.FUJI_OBJECT_ADDED) event = events.receive()
            handleOf(event)
        }
    }

    // UNVERIFIED: that the event's parameter is the handle the gallery lists later. Compare the
    // ObjectAdded event after a capture with the first entry of D621 in the trace.
    private fun handleOf(event: CameraEvent): MediaHandle? =
        event.params.firstOrNull()?.takeIf { it != 0 && dialect == Dialect.XApp }?.let(::MediaHandle)

    /** Has to follow every capture: the camera holds on to the preview until it is fetched. */
    private suspend fun readPreview(): ByteArray? =
        session.attempt { session.request(Op.GET_CAPTURE_PREVIEW).data }?.let(::jpegFrom)

    override suspend fun lastCapturePreview(): ByteArray? = guard.run { lastPreview }

    // UNVERIFIED: movie operations are known from libgphoto2's names and one trace. The X100V may
    // want its drive dial on movie first, in which case StartMovie is rejected.
    override suspend fun startMovie() = guard.run {
        rejectWhileRecording()
        session.request(Op.START_MOVIE, 0, 0)
        movieTransaction = session.lastTransaction
        _status.update { it.copy(recordingMovie = true) }
    }

    override suspend fun stopMovie() = guard.run { finishMovie() }

    private suspend fun finishMovie() {
        val transaction = movieTransaction ?: return
        try {
            session.request(Op.STOP_MOVIE, transaction)
        } catch (e: CameraException.Rejected) {
            // Any other refusal means there is no recording to stop, e.g. because the card is full.
            if (e.responseCode == Rc.DEVICE_BUSY) throw e
            log("stopping the movie: ${e.message}")
        }
        movieTransaction = null
        _status.update { it.copy(recordingMovie = false) }
    }

    private fun rejectWhileRecording() {
        if (movieTransaction != null) throw CameraException.Rejected(Rc.DEVICE_BUSY, "Recording a movie")
    }

    /** Leaves nothing running or held, before the camera changes mode. */
    suspend fun leave() {
        if (movieTransaction != null) session.attempt { finishMovie() }
        if (focusHeld) releaseFocus()
    }

    private companion object {
        const val MAX_STEPS = 60
        const val AMBIGUOUS_POLLS = 5
    }
}

/**
 * Focus points are packed as aspect ratio (16 bits, 0302 for 3:2), column and row, both from 1.
 * [max] is the largest value from the descriptor, [value] the current point.
 *
 * UNVERIFIED: that the grid covers the whole live-view image. fuji-cam-wifi-tool leaves a margin of
 * one cell. Tap near a corner and compare the box on the camera's screen with where the tap was.
 */
internal class FocusGrid(max: Long?, private val value: Long?) {
    val columns = max?.let { (it shr 8 and 0xFF).toInt() }?.takeIf { it > 1 } ?: 13
    val rows = max?.let { (it and 0xFF).toInt() }?.takeIf { it > 1 } ?: 9
    private val aspect = value?.let { (it shr 16).toInt() and 0xFFFF }?.takeIf { it != 0 } ?: 0x0302

    fun point(x: Float, y: Float): Int = pack(cell(x, columns), cell(y, rows))

    fun current(): Int {
        val column = value?.let { (it shr 8 and 0xFF).toInt() } ?: 0
        val row = value?.let { (it and 0xFF).toInt() } ?: 0
        return if (column in 1..columns && row in 1..rows) pack(column, row) else point(0.5f, 0.5f)
    }

    private fun cell(position: Float, cells: Int) = (position * cells).toInt().coerceIn(0, cells - 1) + 1

    private fun pack(column: Int, row: Int) = (aspect shl 16) or (column shl 8) or row
}
