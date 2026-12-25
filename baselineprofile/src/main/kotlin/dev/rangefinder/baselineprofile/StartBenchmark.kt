package dev.rangefinder.baselineprofile

import androidx.benchmark.macro.BaselineProfileMode
import androidx.benchmark.macro.CompilationMode
import androidx.benchmark.macro.StartupMode
import androidx.benchmark.macro.StartupTimingMetric
import androidx.benchmark.macro.junit4.MacrobenchmarkRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Cold start with a library that was visited before: time to the first frame, and until Home is
 * there, without its 3D model. How long the photos take once asked for is in the log, under `grid:`.
 * `./gradlew :baselineprofile:connectedBenchmarkReleaseAndroidTest`
 */
@RunWith(AndroidJUnit4::class)
class StartBenchmark {
    @get:Rule
    val camera = DemoCamera()

    @get:Rule
    val benchmark = MacrobenchmarkRule()

    @Test
    fun withoutProfile() = measure(CompilationMode.None())

    @Test
    fun withProfile() = measure(CompilationMode.Partial(BaselineProfileMode.Require))

    private fun measure(compilation: CompilationMode) {
        var visited = false
        benchmark.measureRepeated(
            packageName = APP,
            metrics = listOf(StartupTimingMetric()),
            compilationMode = compilation,
            startupMode = StartupMode.COLD,
            iterations = 15,
            setupBlock = {
                if (!visited) visitLibrary()
                visited = true
                pressHome()
            },
        ) {
            startActivityAndWait()
            awaitPhotos()
            // Time to log that every photo is there, before the app is stopped.
            Thread.sleep(1_000)
        }
    }
}
