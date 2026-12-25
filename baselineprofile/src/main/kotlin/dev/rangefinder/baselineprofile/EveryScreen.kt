package dev.rangefinder.baselineprofile

import androidx.benchmark.macro.CompilationMode
import androidx.benchmark.macro.FrameTimingMetric
import androidx.benchmark.macro.junit4.MacrobenchmarkRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Goes through every screen of the minified build. What R8 took away by mistake is only missed at run
 * time: this fails when the app crashes or a screen does not come up. The frame times are a bonus.
 */
@RunWith(AndroidJUnit4::class)
class EveryScreen {
    @get:Rule
    val camera = DemoCamera()

    @get:Rule
    val benchmark = MacrobenchmarkRule()

    @Test
    fun opens() {
        camera.switch(demo = true, paired = false)
        benchmark.measureRepeated(
            packageName = APP,
            metrics = listOf(FrameTimingMetric()),
            compilationMode = CompilationMode.Partial(),
            iterations = 1,
            setupBlock = { killProcess() },
        ) {
            start()
            pairDemoCamera()
            awaitConnected()
            awaitPhotos()
            cycleColumns()
            openAndCloseViewer()
            useRemote()
            openAndCloseSettings()
        }
    }
}
