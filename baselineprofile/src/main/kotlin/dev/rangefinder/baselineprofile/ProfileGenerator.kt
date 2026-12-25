package dev.rangefinder.baselineprofile

import androidx.benchmark.macro.junit4.BaselineProfileRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Records what Android should compile when the app is installed, instead of after days of use.
 * `./gradlew :app:generateReleaseBaselineProfile` runs this and stores the result with the app.
 */
@RunWith(AndroidJUnit4::class)
class ProfileGenerator {
    @get:Rule
    val camera = DemoCamera()

    @get:Rule
    val profile = BaselineProfileRule()

    /** Also decides which classes go next to each other in the APK, so only what every start needs. */
    @Test
    fun start() {
        var visited = false
        profile.collect(APP, includeInStartupProfile = true) {
            if (!visited) visitLibrary()
            visited = true
            killProcess()
            start()
            awaitPhotos()
        }
    }

    /** With the link to a real camera, which without Bluetooth gets no further than pairing. */
    @Test
    fun startUnpaired() {
        camera.switch(demo = false, paired = false)
        profile.collect(APP, maxIterations = 5, stableIterations = 2) {
            start()
            awaitPairing()
        }
    }

    @Test
    fun use() = profile.collect(APP, maxIterations = 3, stableIterations = 2) {
        start()
        awaitConnected()
        awaitPhotos()
        scrollGrid()
        cycleColumns()
        openAndCloseViewer()
        useRemote()
        openAndCloseSettings()
    }
}
