package dev.rangefinder.camera.fuji

import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/** Ports, timeouts and pauses. Tests shorten them; the app uses the defaults. */
internal data class FujiConfig(
    val commandPort: Int = 55740,
    val eventPort: Int = 55741,
    val liveViewPort: Int = 55742,

    /** One attempt at opening a socket. Also the longest that cancelling a connect can take. */
    val socketConnectTimeout: Duration = 2.seconds,

    /** Keep retrying the command port this long; the camera opens it a while after its Wi-Fi. */
    val socketConnectWindow: Duration = 12.seconds,

    /** How long the camera may stay silent before an operation counts as ignored. */
    val replyTimeout: Duration = 10.seconds,

    /** For operations that newer bodies may ignore outright. */
    val optionalReplyTimeout: Duration = 3.seconds,

    /** How long the photographer has to press OK on the camera. */
    val confirmationTimeout: Duration = 120.seconds,

    /** Silence after which we assume the camera is showing its OK prompt. */
    val confirmationHint: Duration = 1.seconds,

    /** Fuji bodies need at least 50 ms between the handshake and OpenSession. */
    val openSessionPause: Duration = 250.milliseconds,
    val accessPoll: Duration = 200.milliseconds,
    val galleryPoll: Duration = 1.seconds,
    val remotePoll: Duration = 250.milliseconds,
    val focusPoll: Duration = 100.milliseconds,
    val focusTimeout: Duration = 4.seconds,

    /** How long to wait for a sign that a capture finished, on top of exposure and self-timer. */
    val captureTimeout: Duration = 8.seconds,
    /** How long to keep trying the event and live-view ports, which open a moment after remote mode. */
    val streamConnectWindow: Duration = 3.seconds,
    val streamRetryPause: Duration = 100.milliseconds,
    val closeTimeout: Duration = 3.seconds,
)
