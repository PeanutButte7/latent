package dev.rangefinder

import java.io.File

/**
 * Switches for driving the app on an emulator that has no camera, no Bluetooth and nobody to tap.
 * Read when the process starts, so restart the app after changing one. Always off in release builds.
 *
 * - Debug builds: `adb shell run-as dev.rangefinder touch files/demo`
 * - Debug and benchmark builds: `adb shell setprop debug.rangefinder.demo 1`, until the next reboot.
 *   Benchmark builds are not debuggable, so `run-as` does not work for them.
 *
 * `demo` forces the demo camera, `demo-paired` starts with it already paired, `demo-full` gives it
 * as many photos as the real card has. See [AppGraph] for the others.
 */
internal class DevSwitches(private val directory: File) {
    fun isOn(name: String): Boolean =
        BuildConfig.DEV_SWITCHES && (File(directory, name).exists() || property("debug.rangefinder.$name") == "1")

    /** There is no public way to read a system property, and none of this is in a release build. */
    private fun property(name: String): String? = try {
        Class.forName("android.os.SystemProperties").getMethod("get", String::class.java).invoke(null, name) as? String
    } catch (_: ReflectiveOperationException) {
        null
    }
}
