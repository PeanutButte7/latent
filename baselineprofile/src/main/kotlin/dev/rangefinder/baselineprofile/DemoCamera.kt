package dev.rangefinder.baselineprofile

import androidx.benchmark.macro.MacrobenchmarkScope
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until
import java.util.regex.Pattern
import org.junit.rules.ExternalResource

internal const val APP = "dev.rangefinder"

/** Has the app start with the demo camera, already paired unless told otherwise. See `DevSwitches` in the app. */
class DemoCamera : ExternalResource() {
    override fun before() {
        switch(demo = true, paired = true)
        // Without them the app neither connects by itself nor gets past the first step of pairing.
        for (permission in listOf("BLUETOOTH_SCAN", "BLUETOOTH_CONNECT", "NEARBY_WIFI_DEVICES")) {
            shell("pm grant $APP android.permission.$permission")
        }
    }

    override fun after() = switch(demo = false, paired = false)

    /** Takes effect the next time the app's process starts. */
    fun switch(demo: Boolean, paired: Boolean) {
        shell("setprop debug.rangefinder.demo ${if (demo) 1 else 0}")
        // Paired by its name, below.
        shell("setprop debug.rangefinder.demo-model 0")
        shell("setprop debug.rangefinder.demo-paired ${if (paired) 1 else 0}")
    }

    private fun shell(command: String) {
        UiDevice.getInstance(InstrumentationRegistry.getInstrumentation()).executeShellCommand(command)
    }
}

/** The camera takes about 16 s to connect, and then 140 ms for each of its 240 photos. */
private const val CONNECTED_WITHIN = 40_000L
private const val READ_WITHIN = 120_000L
private const val SOON = 10_000L

private val photo: BySelector = By.desc(Pattern.compile("DSCF.*"))
private val columnsButton: BySelector = By.descStartsWith("Grid size:")
private val settingsButton: BySelector = By.desc("Settings")

/** Without a limit this waits 10 s for a progress indicator to stand still. */
private fun MacrobenchmarkScope.settle() = device.waitForIdle(1_000)

internal fun MacrobenchmarkScope.start() {
    pressHome()
    startActivityAndWait()
}

internal fun MacrobenchmarkScope.await(selector: BySelector, within: Long = SOON): UiObject2 =
    checkNotNull(device.wait(Until.findObject(selector), within)) { "Not on screen: $selector" }

/** Waits until all files are read, which is when the app stores the list for its next start. */
internal fun MacrobenchmarkScope.visitLibrary() {
    start()
    awaitConnected()
    // Below the status from the moment it says "Connected".
    check(device.wait(Until.gone(By.text("Reading the memory card")), READ_WITHIN)) { "The card is still being read" }
    settle()
}

/** From Home to the photos on the camera, once it is connected. Does nothing if they are on screen already. */
internal fun MacrobenchmarkScope.browseCamera() {
    if (!device.hasObject(columnsButton)) await(By.text("On camera"), CONNECTED_WITHIN).click()
    await(columnsButton)
}

private fun MacrobenchmarkScope.returnHome() {
    if (device.hasObject(columnsButton)) device.pressBack()
    awaitHome()
}

/** Its button for the settings is on no other screen. */
internal fun MacrobenchmarkScope.awaitHome() {
    await(settingsButton)
    settle()
}

internal fun MacrobenchmarkScope.awaitPhotos() {
    browseCamera()
    await(photo)
    settle()
}

internal fun MacrobenchmarkScope.awaitPairing() {
    await(By.text("Connect your camera"))
    settle()
}

/** From the first page to Home. */
internal fun MacrobenchmarkScope.pairDemoCamera() {
    for (step in listOf("Get started", "Find camera", "X100V", "Open library")) {
        // A page that still slides in takes no tap, so until the tap has done something.
        for (attempt in 1..3) {
            await(By.text(step)).click()
            if (device.wait(Until.gone(By.text(step)), 2_000)) break
        }
        settle()
    }
    awaitHome()
}

internal fun MacrobenchmarkScope.awaitConnected() {
    await(By.text("Connected"), CONNECTED_WITHIN)
}

internal fun MacrobenchmarkScope.scrollGrid() {
    repeat(3) { swipe(from = 0.8f, to = 0.35f) }
    repeat(3) { swipe(from = 0.4f, to = 0.8f) }
}

internal fun MacrobenchmarkScope.cycleColumns() {
    browseCamera()
    // Three times, to end up where it began.
    repeat(3) {
        await(columnsButton).click()
        settle()
        scrollGrid()
    }
}

internal fun MacrobenchmarkScope.openAndCloseViewer() {
    browseCamera()
    // A tap on a grid that still moves only stops it.
    Thread.sleep(1_500)
    // Clear of the status at the top, and of the navigation bar at the bottom.
    val middle = device.displayHeight / 2
    device.click(device.displayWidth / 2, middle)
    await(By.text("Info"))
    repeat(2) {
        device.swipe(device.displayWidth * 4 / 5, middle, device.displayWidth / 5, middle, 12)
        settle()
    }
    device.pressBack()
    await(columnsButton)
    settle()
}

internal fun MacrobenchmarkScope.useRemote() {
    returnHome()
    await(By.text("Remote")).click()
    await(By.desc("Live view"))
    Thread.sleep(LIVE_VIEW)
    await(By.desc("Take photo")).click()
    Thread.sleep(LIVE_VIEW)
    device.pressBack()
    awaitHome()
}

internal fun MacrobenchmarkScope.openAndCloseSettings() {
    returnHome()
    await(settingsButton).click()
    await(By.text("Geotagging"))
    settle()
    device.pressBack()
    awaitHome()
}

/** Long enough for live view to start and show a good number of frames. */
private const val LIVE_VIEW = 5_000L

private fun MacrobenchmarkScope.swipe(from: Float, to: Float) {
    val height = device.displayHeight
    device.swipe(device.displayWidth / 2, (height * from).toInt(), device.displayWidth / 2, (height * to).toInt(), 8)
    settle()
}
