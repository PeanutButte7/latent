// Remote shooting from hkr/fuji-cam-wifi-tool (commands.cpp, settings.cpp) and gphoto/libgphoto2
// (camlibs/ptp2: Fuji capture, AF status and movie handling).
package dev.latent.camera.fuji

import dev.latent.camera.CameraException
import dev.latent.camera.CameraOrientation
import dev.latent.camera.CameraRemote
import dev.latent.camera.CaptureResult
import dev.latent.camera.FocusState
import dev.latent.camera.LiveFrame
import dev.latent.camera.MediaHandle
import dev.latent.camera.RemoteSetting
import dev.latent.camera.RemoteStatus
import dev.latent.camera.SettingId
import dev.latent.camera.SettingOption
import dev.latent.camera.cameraOrientation
import dev.latent.camera.exifOrientation
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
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

/**
 * Other places where bodies keep the shutter speed and aperture, in formats of their own, tried in
 * this order. They are only shown: setting goes by [settingCodes].
 */
private val alternatives = mapOf(
    SettingId.ShutterSpeed to listOf(Prop.EXPOSURE_TIME to FujiLabels::exposureTime, Prop.SHUTTER_STEPS to FujiLabels::shutterSteps),
    SettingId.Aperture to listOf(Prop.APERTURE_STEPS to FujiLabels::apertureSteps),
)

/**
 * What might make the live view larger, faster or tighter, with the names libgphoto2 (ptp.h) has for it.
 *
 * UNVERIFIED: whether an X100V has any of these over Wi-Fi. libgphoto2 reads D174 over USB as 1 XGA, 2 VGA,
 * 3 QVGA; an X-T1 asked over Wi-Fi (malc0mn/ptp-ip) answers with text such as "640x480". The `live view
 * offer` lines in the trace show what comes back. Nothing is set until that is known.
 *
 * The last two are the nearest any reference comes to the digital teleconverter, which none names outside
 * raw conversion. Compare their lines between a connection with the teleconverter off and one with it on,
 * and see whether `orientation candidate live-view size` changes or the picture is already cropped.
 */
private val liveViewOffers = listOf(
    Prop.LIVE_VIEW_SIZE to "size",
    Prop.LIVE_VIEW_QUALITY to "quality",
    Prop.CROP_MODE to "crop mode",
    Prop.LIVE_VIEW_ZOOM to "zoom",
)

/** One stay in remote mode. Functions without [guard] are for [FujiCamera], which holds the lock. */
internal class FujiRemote(
    private val session: FujiSession,
    private val streams: FujiStreams,
    /** The gallery's handle for the file a camera event is about. */
    nameFile: (CameraEvent) -> MediaHandle?,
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

    private val shots = ShotTracker(nameFile)
    private val shotEvents = session.scope.launch(start = CoroutineStart.UNDISPATCHED) {
        streams.events.collect(shots::onEvent)
    }

    /** The shot whose preview has yet to be fetched. Changed only with the lock held. */
    @Volatile
    private var owedPreview: Shot? = null
    private var lastPreview: ByteArray? = null
    private var previewsIgnored = 0
    private var previewsAnnounced = false

    private val _settings = MutableStateFlow<Map<SettingId, RemoteSetting>>(emptyMap())
    override val settings: StateFlow<Map<SettingId, RemoteSetting>> = _settings.asStateFlow()

    private val _status = MutableStateFlow(RemoteStatus())
    override val status: StateFlow<RemoteStatus> = _status.asStateFlow()

    // Runs at once on another thread, so it has to come after what it uses.
    private val orientation = session.scope.launch {
        streams.orientation.orientation.collect { turned -> _status.update { it.copy(orientation = turned) } }
    }

    override val liveView: Flow<LiveFrame> = streams.frames

    /** How many calls wait for the connection to focus or shoot. Nothing optional may start meanwhile. */
    private val urgent = AtomicInteger()

    /** [guard], ahead of everything that can wait. */
    private suspend fun <T> urgently(block: suspend () -> T): T {
        urgent.incrementAndGet()
        try {
            return guard.run(block)
        } finally {
            urgent.decrementAndGet()
        }
    }

    init {
        initialDescriptors?.let { payload ->
            readDescriptors(payload)
            // The events polled since then are newer than the values in here.
            descriptors.values.forEach { session.props.putIfAbsent(it.code, it.current) }
        }
        exposureMode = session.props[Prop.EXPOSURE_MODE]
        refresh()
    }

    /**
     * Values missing from everything the camera has listed so far, that it may still tell if asked.
     * Each entry has the codes to try, one after the other until one is answered.
     */
    private val unlisted: MutableList<List<Int>> = buildList {
        for ((id, others) in alternatives) add(listOf(settingCodes.getValue(id)) + others.map { it.first })
        OrientationWatch.POLLED.forEach { add(listOf(it)) }
    }.filterTo(mutableListOf()) { codes -> codes.none { it in session.props || it in descriptors } }
        .mapNotNullTo(mutableListOf()) { codes -> codes.filter { it !in session.askedInVain }.ifEmpty { null } }

    /** Those of [unlisted] still to be read in this round. */
    private val unread = ArrayDeque<List<Int>>()

    /** Not at once: live view and the first photo come first. */
    private var unlistedDue = TimeSource.Monotonic.markNow() + config.unlistedPoll

    /** Those of [liveViewOffers] to ask for, once per connection. */
    private val offers = ArrayDeque(liveViewOffers.filter { (code, _) -> code !in session.askedInVain })
    private val offersDue = TimeSource.Monotonic.markNow() + config.unlistedPoll * 2

    // ---- State ----------------------------------------------------------------------------------

    /** Call when the camera has reported changes. */
    fun onChanges() {
        val mode = session.props[Prop.EXPOSURE_MODE]
        if (mode != exposureMode) {
            exposureMode = mode
            descriptorsStale = true
        }
        streams.orientation.onProperties(session.props)
        refresh()
    }

    /** Call regularly between other operations. */
    suspend fun tick() {
        if (urgent.get() > 0) return
        if (!readUnlisted()) askForOffer()
        if (urgent.get() > 0) return
        updateDescriptors()
    }

    private suspend fun askForOffer() {
        if (offers.isEmpty() || offersDue.hasNotPassedNow() || focusHeld || owedPreview != null) return
        val (code, name) = offers.removeFirst()
        session.askedInVain += code
        val what = "live view offer: $name ${hex(code)}"
        descriptors[code]?.let {
            val choice = it.values.joinToString(",", transform = ::hex).ifEmpty { it.range?.toString() ?: "no choice" }
            session.timing("$what is ${hex(it.current)}, ${if (it.writable) "writable" else "read-only"}, of $choice")
            return
        }
        val value = session.attempt { session.getProp(code, idle = config.unlistedTimeout, patient = false) }
        if (value == null || value.isEmpty()) return session.timing("$what is not known to the camera")
        // Only of a property it has, since an operation it ignores would keep the connection for a second.
        val described = session.attempt {
            session.request(Op.GET_PROP_DESCRIPTOR, code, idle = config.unlistedTimeout, patient = false).data
        }
        session.timing("$what is ${hexDump(value)}, described as ${described?.let(::hexDump) ?: "nothing"}")
    }

    /**
     * UNVERIFIED: the X100V leaves shutter speed and aperture out of both its descriptors and its
     * events. Other bodies list them there and no known client reads them one by one, so ask once
     * and, if there is an answer, keep asking now and then. The first GetProp of 5007 and D240 shows it.
     *
     * One value at a time and never while focus is held or a photo is on its way: a camera that ignores
     * the question keeps the connection for a second. It is asked nothing twice that it did not answer.
     * Returns whether it asked.
     */
    private suspend fun readUnlisted(): Boolean {
        if (unlisted.isEmpty() || focusHeld || owedPreview != null) return false
        if (unread.isEmpty()) {
            if (unlistedDue.hasNotPassedNow()) return false
            unlistedDue = TimeSource.Monotonic.markNow() + config.unlistedPoll
            unread += unlisted
        }
        val codes = unread.removeFirst()
        val code = codes.first()
        session.polled += code
        val value = session.getInt(code, idle = config.unlistedTimeout, patient = false)
        // Zero is no exposure, but may well be a rotation.
        if (value == null || value == 0L && code !in OrientationWatch.POLLED) {
            val at = unlisted.indexOf(codes)
            if (codes.size > 1) unlisted[at] = codes.drop(1) else unlisted.removeAt(at)
            // Zero may only mean that nothing has been metered yet.
            if (value == null) session.askedInVain += code
            return true
        }
        session.props[code] = value
        streams.orientation.onProperties(mapOf(code to value))
        refresh()
        return true
    }

    private suspend fun updateDescriptors() {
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
        _settings.value = settingCodes.mapNotNull { (id, code) ->
            (describe(id, code) ?: describeAlternative(id))?.let { id to it }
        }.toMap()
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

    private fun describeAlternative(id: SettingId): RemoteSetting? {
        for ((code, label) in alternatives[id].orEmpty()) {
            val raw = session.props[code] ?: continue
            return RemoteSetting(id, label(raw)?.let { SettingOption(raw, it) }, options = emptyList())
        }
        return null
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

    override suspend fun focusAt(x: Float, y: Float) = urgently {
        require(x in 0f..1f && y in 0f..1f) { "Focus point ($x, $y) is outside the frame" }
        val point = FocusGrid(descriptors[Prop.FOCUS_POINT]?.range?.max, session.props[Prop.FOCUS_POINT]).point(x, y)
        if (!focus(point)) {
            // Let go, but leave the result on the screen.
            releaseFocus()
            _status.update { it.copy(focus = FocusState.Failed) }
        }
    }

    override suspend fun halfPress(): Boolean = urgently {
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

    override suspend fun capture(): CaptureResult {
        val asked = TimeSource.Monotonic.markNow()
        owedPreview?.let { awaitPreview(it, config.nextCaptureWait) }
        val ready = asked.elapsedNow()
        val shot = try {
            urgently { takePhoto(asked, ready) }
        } finally {
            // Whatever became of our caller, the camera wants to be rid of the preview.
            if (owedPreview != null) session.scope.launch { fetchPreview() }
        }
        return CaptureResult(shot.handle.takeIf { it.isCompleted }?.await())
    }

    /** [asked] is when the photo was asked for, [ready] how long the last one's preview then took to be ready. */
    private suspend fun takePhoto(asked: TimeSource.Monotonic.ValueTimeMark, ready: Duration): Shot {
        rejectWhileRecording()
        _status.update { it.copy(busy = true) }
        val started = TimeSource.Monotonic.markNow()
        try {
            // UNVERIFIED: that a waiting preview keeps the camera from taking the next photo. No known
            // client tries, and the one time we did the X100V took none and reported device error 4.
            owedPreview?.let { settlePreview(it) }
            lastPreview = null
            session.timing(
                "capture: sent ${asked.elapsedNow().inWholeMilliseconds} ms after asking: ${ready.inWholeMilliseconds} ms until " +
                    "the last preview was ready, ${(asked.elapsedNow() - ready - started.elapsedNow()).inWholeMilliseconds} ms for " +
                    "the connection, ${started.elapsedNow().inWholeMilliseconds} ms to fetch the preview",
            )
            val shot = shots.begin(session.props[Prop.SHOTS_REMAINING], shootingTime())
            // Before the request, since it may be cancelled after the camera has acted on it.
            owedPreview = shot
            var accepted = Duration.ZERO
            val sign: String?
            try {
                // UNVERIFIED: that the X100V counts down for a photo asked for by phone, from the moment it is
                // asked. "capture: done after" is then at least as long as the timer.
                val timer = session.props[Prop.SELF_TIMER]?.takeIf { it in 1..4 }?.let(FujiLabels::selfTimerSeconds)
                _status.update { it.copy(selfTimer = timer?.seconds) }
                sign = pressAgainIfTooSoon(shot) {
                    val errorBefore = session.props[Prop.DEVICE_ERROR]
                    release(started)
                    accepted = started.elapsedNow()
                    awaitPhoto(shot, errorBefore)
                }
            } catch (e: CameraException) {
                owedPreview = null
                shots.discard(shot)
                throw e
            }
            shots.finish(shot)
            session.timing(
                "capture: accepted after ${accepted.inWholeMilliseconds} ms, " +
                    "done after ${started.elapsedNow().inWholeMilliseconds} ms (${sign ?: "no sign of it"})",
            )
            return shot
        } finally {
            withContext(NonCancellable) { releaseFocus() }
            _status.update { it.copy(busy = false, selfTimer = null) }
        }
    }

    /**
     * A photo right after another may be refused only because of that one, so it gets a second try.
     *
     * UNVERIFIED: that this is what the X100V's device error 4 after a quick second shot means, and that
     * trying again helps. The "capture: refused" line has the code and the time since the last photo, and
     * the lines after it show how the second try went.
     */
    private suspend fun pressAgainIfTooSoon(shot: Shot, press: suspend () -> String?): String? {
        try {
            return press()
        } catch (e: CameraException.Rejected) {
            val since = shots.sincePrevious
            session.timing(
                "capture: refused, ${e.message}, " +
                    (since?.let { "${it.inWholeMilliseconds} ms after the last photo, trying again" } ?: "not trying again"),
            )
            if (since == null || e.responseCode == Rc.DEVICE_BUSY) throw e
        }
        // The error has to be gone to tell a new one. A late sign means the photo was taken after all.
        repeat(ERROR_POLLS) {
            delay(config.focusPoll)
            session.pollEvents()
            shots.onCounter(session.props[Prop.SHOTS_REMAINING])
            if (shot.taken.isCompleted) return shot.taken.await()
            if ((session.props[Prop.DEVICE_ERROR] ?: 0L) == 0L) return press()
        }
        return press()
    }

    /** The full press. A camera still busy with the previous photo is asked again until it is not. */
    private suspend fun release(started: TimeSource.Monotonic.ValueTimeMark) {
        while (true) {
            try {
                // UNVERIFIED: InitiateCapture alone focuses first when nothing is held, as in fudge and
                // fuji-cam-wifi-tool. If photos taken from the app are out of focus, this is why.
                session.request(Op.INITIATE_CAPTURE, 0, 0, idle = config.replyTimeout + shootingTime())
                return
            } catch (e: CameraException.Rejected) {
                val worthWaiting = e.responseCode == Rc.DEVICE_BUSY && shots.isBurst
                if (!worthWaiting || started.elapsedNow() > config.captureBusyWindow) throw e
            }
            delay(config.focusPoll)
            session.pollEvents()
        }
    }

    private fun shootingTime(): Duration {
        val timer = session.props[Prop.SELF_TIMER]?.let(FujiLabels::selfTimerSeconds) ?: 0
        val exposure = session.props[Prop.SHUTTER_SPEED]?.let(FujiLabels::shutterSeconds)
            ?: session.props[Prop.EXPOSURE_TIME]?.let { it / 1e6 } ?: 0.0
        // Twice the exposure, since long ones may be followed by a noise-reduction frame.
        return timer.seconds + (exposure * 2).coerceIn(0.0, 1800.0).seconds
    }

    /**
     * Returns as soon as there is a sign that the photo was taken, and which it was; null if none came.
     * What the camera still has to say about the photo is picked up later.
     */
    private suspend fun awaitPhoto(shot: Shot, errorBefore: Long?): String? {
        val started = TimeSource.Monotonic.markNow()
        val patience = config.captureTimeout + shot.exposure
        while (true) {
            session.pollEvents(idle = config.replyTimeout + shot.exposure)
            shots.onCounter(session.props[Prop.SHOTS_REMAINING])
            if (shot.taken.isCompleted) return shot.taken.await()
            // The camera accepts the capture and only then finds that it cannot take it, for example for
            // want of focus. The error is gone again a moment later.
            val error = session.props[Prop.DEVICE_ERROR] ?: 0
            if (error != 0L && (errorBefore ?: 0L) == 0L) {
                session.timing("capture: not taken, device error ${hex(error)}")
                throw CameraException.Rejected(Rc.GENERAL_ERROR, "The camera did not take the photo (device error ${hex(error)})")
            }
            if (started.elapsedNow() > patience) return null
            withTimeoutOrNull(config.focusPoll) { shot.taken.await() }?.let { return it }
        }
    }

    /** Waits until the camera has announced the preview, for at most [limit] after the photo. Needs no lock. */
    private suspend fun awaitPreview(shot: Shot, limit: Duration) {
        withTimeoutOrNull(limit + shot.exposure - shot.latest.elapsedNow()) { shot.previewSize.await() }
    }

    /** Fetches the preview still owed, if any, once it is there. */
    private suspend fun fetchPreview() {
        val shot = owedPreview ?: return
        // Without the lock, so that settings, focus and the next photo can go first.
        awaitPreview(shot, config.captureDetailsTimeout)
        try {
            guard.run { settlePreview(shot) }
        } catch (e: CameraException) {
            log("capture preview: ${e.message}")
        }
    }

    /** Has to follow every capture: the camera holds on to the preview until it is fetched. */
    private suspend fun settlePreview(shot: Shot) {
        if (owedPreview !== shot) return
        owedPreview = null
        if (previewsIgnored >= MAX_IGNORED_PREVIEWS) return
        val started = TimeSource.Monotonic.markNow()
        // Not lost if whoever asked has gone: it cannot be fetched twice.
        withContext(NonCancellable) {
            try {
                val data = session.request(Op.GET_CAPTURE_PREVIEW, idle = config.optionalReplyTimeout).data
                previewsIgnored = 0
                val announced = if (shot.previewSize.isCompleted) shot.previewSize.await() else null
                session.timing(
                    "capture preview: ${started.elapsedNow().inWholeMilliseconds} ms, ${data.size} bytes, " +
                        (announced?.let { "announced as $it" } ?: "not announced"),
                )
                // One that a camera sends without the announcement it usually makes is of an older photo.
                if (announced != null) previewsAnnounced = true
                if (announced != null || !previewsAnnounced) lastPreview = jpegFrom(data)
                streams.orientation.onPhoto("preview EXIF", "${jpegFrom(data)?.let(::exifOrientation)}")
            } catch (e: CameraException.Rejected) {
                log("  going on without: ${e.message}")
            } catch (e: CameraException.Unsupported) {
                previewsIgnored++
                log("  going on without: ${e.message}")
            }
        }
    }

    override suspend fun lastCapturePreview(): ByteArray? {
        fetchPreview()
        return guard.run { lastPreview }
    }

    override suspend fun lastCaptureHandle(): MediaHandle? {
        val shot = shots.last ?: return null
        return withTimeoutOrNull(config.captureDetailsTimeout + shot.exposure) { shot.handle.await() }
    }

    private var canReadNewFile = true

    /**
     * UNVERIFIED: that files can be read in remote mode, which no known client does, and that the id in
     * the event is one the camera knows here. It may be a position in its list, where it would stand for
     * some old photo, so the file must have been made just now. The clock is set over Bluetooth.
     */
    override suspend fun lastCaptureOrientation(): CameraOrientation? {
        val shot = shots.last ?: return null
        lastCaptureHandle()
        val id = shot.objectId ?: return null
        return guard.run {
            // Not worth keeping the next photo waiting.
            if (!canReadNewFile || shots.last !== shot || focusHeld || owedPreview != null) return@run null
            val exif = session.attempt { readOrientation(id) ?: UNKNOWN_ORIENTATION }
            canReadNewFile = exif != null && exif != UNKNOWN_ORIENTATION
            cameraOrientation(exif)
        }
    }

    private suspend fun readOrientation(id: Int): Int? {
        val payload = session.request(Op.GET_OBJECT_INFO, id, idle = config.unlistedTimeout, patient = false).data
        val info = try {
            parseObjectInfo(payload)
        } catch (e: MalformedPacket) {
            log("unreadable object info: ${hexDump(payload)}")
            return null
        }
        val age = parseCameraDate(info.dateCreated)?.let { abs(System.currentTimeMillis() - it).milliseconds }
        streams.orientation.onPhoto("keywords", "${info.keywords}, ${info.fileName}, $age away")
        if (age == null || age > MAX_CLOCK_ERROR) return null
        orientationKeyword(info.keywords)?.let { return it }
        val start = session.request(Op.GET_PARTIAL_OBJECT, id, 0, FILE_START, idle = config.unlistedTimeout, patient = false).data
        return exifOrientation(start).also { streams.orientation.onPhoto("file EXIF", "$it") }
    }

    // UNVERIFIED: movie operations are known from libgphoto2's names and one trace. The X100V may
    // want its drive dial on movie first, in which case StartMovie is rejected.
    override suspend fun startMovie() = guard.run {
        rejectWhileRecording()
        // Cancelled in between, nobody would know that there is a recording to stop.
        withContext(NonCancellable) {
            session.request(Op.START_MOVIE, 0, 0)
            movieTransaction = session.lastTransaction
            _status.update { it.copy(recordingMovie = true) }
        }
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
        owedPreview?.let { settlePreview(it) }
        shotEvents.cancel()
        orientation.cancel()
        shots.last?.handle?.complete(null)
        if (movieTransaction != null) session.attempt { finishMovie() }
        if (focusHeld) releaseFocus()
    }

    private companion object {
        const val MAX_STEPS = 60
        const val AMBIGUOUS_POLLS = 5
        const val ERROR_POLLS = 5
        const val MAX_IGNORED_PREVIEWS = 2
        const val UNKNOWN_ORIENTATION = 0

        /** Enough for the EXIF data at the start of a photo. */
        const val FILE_START = 0x10000
        val MAX_CLOCK_ERROR = 2.minutes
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
