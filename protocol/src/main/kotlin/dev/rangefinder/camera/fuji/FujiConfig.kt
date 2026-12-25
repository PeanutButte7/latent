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

    /** Pause between attempts at the command port, which refuses at once until it is open. */
    val socketRetryPause: Duration = 250.milliseconds,

    /** Fuji bodies need at least 50 ms between the handshake and OpenSession. This is twice that. */
    val openSessionPause: Duration = 100.milliseconds,
    val accessPoll: Duration = 100.milliseconds,
    val galleryPoll: Duration = 1.seconds,
    val remotePoll: Duration = 250.milliseconds,
    /** For values the camera does not list among its changes. */
    val unlistedPoll: Duration = 1.seconds,
    val unlistedTimeout: Duration = 1.seconds,
    val focusPoll: Duration = 100.milliseconds,
    val focusTimeout: Duration = 4.seconds,

    /**
     * How long to look for a sign that a photo was taken, on top of exposure and self-timer. The X100V
     * lowers its shots remaining within 100 ms of accepting the capture.
     */
    val captureTimeout: Duration = 1.seconds,

    /** How long the next photo waits for the preview of the last, on top of its exposure. An X100V takes 850 ms. */
    val nextCaptureWait: Duration = 1500.milliseconds,

    /** How long to keep asking for a photo while the camera is busy with the one before. */
    val captureBusyWindow: Duration = 3.seconds,

    /** How long the camera gets to announce a preview or name a file after a photo. */
    val captureDetailsTimeout: Duration = 3.seconds,

    /** How long to keep trying the event and live-view ports, which open a moment after remote mode. */
    val streamConnectWindow: Duration = 3.seconds,
    val streamRetryPause: Duration = 100.milliseconds,
    val closeTimeout: Duration = 3.seconds,

    /**
     * How much of a file to ask for at once. While one piece is under way the camera does nothing else,
     * so this is also how long browsing and Remote may have to wait for an import.
     *
     * UNVERIFIED: whether larger pieces are accepted and faster. Change it, import the same photo and
     * compare "camera" in the `download` timing lines.
     */
    val partialReadBytes: Int = 0x100000,

    /** Anything slower than this gets a timing line of its own. */
    val slow: Duration = 500.milliseconds,
)
