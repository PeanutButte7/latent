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
 * as many photos as the real card has, and `demo-away` leaves it switched off. `demo-geotag-fails` makes
 * geotagging stop 20 s after it began: `1` or `fix` for no location, or one of `off`, `permission`,
 * `background`, `service` and `refused`. `no-hero` takes the 3D
 * model off Home and off the steps of pairing. `demo-model` is the Bluetooth name of the demo camera, such as `X-T5` or
 * `4C4FX100VI-4C4F`, to see which model of the roster Home shows for it, and which stands in if it has none:
 * `adb shell setprop debug.rangefinder.demo-model "'X-T30 II'"`; 0 is the X100V again. See [AppGraph] for the others.
 */
internal class DevSwitches(private val directory: File) {
    fun isOn(name: String): Boolean =
        BuildConfig.DEV_SWITCHES && (File(directory, name).exists() || property(name) == "1")

    /** For a switch that carries a value: what is in its file, or its property. Null while it is off. */
    fun text(name: String): String? {
        if (!BuildConfig.DEV_SWITCHES) return null
        val file = File(directory, name)
        return (if (file.exists()) file.readText() else property(name))?.trim()?.takeIf { it.isNotEmpty() }
    }

    /** There is no public way to read a system property, and none of this is in a release build. */
    private fun property(name: String): String? = try {
        Class.forName("android.os.SystemProperties").getMethod("get", String::class.java)
            .invoke(null, "debug.rangefinder.$name") as? String
    } catch (_: ReflectiveOperationException) {
        null
    }
}
