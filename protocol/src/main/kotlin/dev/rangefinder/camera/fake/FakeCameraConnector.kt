package dev.rangefinder.camera.fake

import dev.rangefinder.camera.CameraConnector
import dev.rangefinder.camera.ConnectParams
import dev.rangefinder.camera.ConnectStatus
import dev.rangefinder.camera.SocketProvider
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

/** How original photos are sent. */
data class FakeOriginals(
    /** Null sends as fast as the phone takes them, which shows what the app itself costs. */
    val bytesPerSecond: Int? = 2_000_000,
    /**
     * Gives every JPEG this size. They then all hold the same small picture, so that rendering
     * takes no time that would look like the transfer's. Null for a plausible mix of real pictures.
     */
    val sizeBytes: Long? = null,
)

/**
 * An X100V that lives in memory. It never opens a socket. The card belongs to the connector, so
 * photos taken in one session are still there after reconnecting. Connecting takes the 1.5 s it took
 * a real X100V after a Bluetooth handover; without one the camera also has somebody press OK.
 *
 * @param dispatcher runs rendering, encoding and callbacks. Tests pass a test dispatcher.
 * @param timeSource measures work already done, so that it counts towards the simulated latency.
 * @param focusFailureRate 0..1, how often autofocus gives up.
 * @param turnEvery how often the imaginary photographer turns the camera while live view runs; null for never.
 * @param reportsTurns whether the camera says so while it happens, or only in the photos taken.
 * @param liveView how often and how large live-view frames come.
 * @param originals how large original photos are and how fast they come.
 * @param infoTellsOrientation whether a file's info says which way up the photo belongs, or only its preview.
 * @param pictures real photos to show in place of the drawn scenes; null draws the scenes.
 */
class FakeCameraConnector(
    private val encoder: JpegEncoder,
    private val dispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val timeSource: TimeSource = TimeSource.Monotonic,
    private val focusFailureRate: Float = 0.08f,
    itemCount: Int = 240,
    clock: () -> Long = System::currentTimeMillis,
    private val turnEvery: Duration? = null,
    private val reportsTurns: Boolean = true,
    private val liveView: FakeLiveView = FakeLiveView(),
    private val infoTellsOrientation: Boolean = false,
    private val originals: FakeOriginals = FakeOriginals(),
    private val pictures: ScenePictures? = null,
) : CameraConnector {
    private val card by lazy { FakeCard(itemCount, clock, originals.sizeBytes) }

    override suspend fun connect(
        sockets: SocketProvider,
        params: ConnectParams,
        onStatus: (ConnectStatus) -> Unit,
    ): FakeCamera {
        onStatus(ConnectStatus.OpeningSocket)
        delay(150.milliseconds)
        onStatus(ConnectStatus.Handshake)
        delay(350.milliseconds)
        if (!params.viaBluetoothHandover) {
            onStatus(ConnectStatus.WaitingForCameraConfirmation)
            delay(700.milliseconds)
        }
        onStatus(ConnectStatus.ConfiguringSession)
        delay(1.seconds)
        val camera = FakeCamera(
            card, encoder, dispatcher, timeSource, focusFailureRate, turnEvery, reportsTurns,
            liveView = liveView,
            infoTellsOrientation = infoTellsOrientation,
            originals = originals,
            pictures = pictures,
        )
        onStatus(ConnectStatus.Ready)
        return camera
    }
}
