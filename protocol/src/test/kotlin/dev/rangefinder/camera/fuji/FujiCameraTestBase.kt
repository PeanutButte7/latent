package dev.rangefinder.camera.fuji

import dev.rangefinder.camera.Camera
import dev.rangefinder.camera.ConnectParams
import dev.rangefinder.camera.ConnectStatus
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.fail
import org.junit.Test

/** The whole protocol layer against [FakeFujiServer], over real sockets and in real time. */
abstract class FujiCameraTestBase {
    protected val server = FakeFujiServer()
    protected val trace = CopyOnWriteArrayList<String>()
    protected val timings = CopyOnWriteArrayList<String>()
    protected val statuses = CopyOnWriteArrayList<ConnectStatus>()
    protected val guid = ByteArray(16) { (it + 1).toByte() }

    private val config = FujiConfig(
        commandPort = server.commandPort,
        eventPort = server.eventPort,
        liveViewPort = server.liveViewPort,
        socketConnectWindow = 300.milliseconds,
        replyTimeout = 1.seconds,
        optionalReplyTimeout = 300.milliseconds,
        confirmationTimeout = 3.seconds,
        confirmationHint = 100.milliseconds,
        openSessionPause = 50.milliseconds,
        accessPoll = 20.milliseconds,
        galleryPoll = 50.milliseconds,
        remotePoll = 50.milliseconds,
        focusPoll = 20.milliseconds,
        focusTimeout = 500.milliseconds,
        captureTimeout = 1.seconds,
        nextCaptureWait = 500.milliseconds,
        unlistedPoll = 100.milliseconds,
        captureBusyWindow = 1.seconds,
        captureDetailsTimeout = 600.milliseconds,
        closeTimeout = 1.seconds,
    )

    @After
    fun tearDown() = server.close()

    protected fun test(block: suspend CoroutineScope.() -> Unit) = runBlocking(Dispatchers.Default) {
        try {
            withTimeout(20.seconds, block)
        } catch (e: Throwable) {
            trace.takeLast(60).forEach(::println)
            throw e
        }
    }

    protected suspend fun connect(bluetooth: Boolean = false, port: Int = server.commandPort): Camera =
        FujiCameraConnector(config.copy(commandPort = port), trace::add, timings::add).connect(
            sockets = { Socket() },
            params = ConnectParams("127.0.0.1", "Test phone", guid, bluetooth),
            onStatus = statuses::add,
        )

    protected suspend inline fun <reified T : Throwable> assertThrows(crossinline block: suspend () -> Unit): T {
        try {
            block()
        } catch (e: Throwable) {
            if (e is T) return e
            throw e
        }
        fail("Expected ${T::class.simpleName}")
        error("unreachable")
    }

    protected fun addPhotos(count: Int, size: Int = 30_000) = repeat(count) { server.addFile("DSCF%04d.JPG".format(it + 1), size) }
}
