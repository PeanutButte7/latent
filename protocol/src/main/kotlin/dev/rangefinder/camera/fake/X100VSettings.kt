package dev.rangefinder.camera.fake

import dev.rangefinder.camera.RemoteSetting
import dev.rangefinder.camera.SettingId
import dev.rangefinder.camera.SettingOption
import java.util.Locale
import kotlin.math.abs

/**
 * The values an X100V offers. Labels are real; raw codes only need to be stable and unique
 * within a setting, and are not guaranteed to match the camera's.
 */
object X100VSettings {
    val shutterSpeeds: List<SettingOption> = listOf(
        4000, 3200, 2500, 2000, 1600, 1250, 1000, 800, 640, 500, 400, 320, 250, 200, 160, 125,
        100, 80, 60, 50, 40, 30, 25, 20, 15, 13, 10, 8, 6, 5, 4, 3,
    ).map { SettingOption(1_000_000L / it, "1/$it") } + listOf(
        "0.4", "0.5", "0.6", "0.8", "1", "1.3", "1.6", "2", "2.5", "3", "4", "5", "6", "8",
        "10", "13", "15", "20", "25", "30",
    ).map { SettingOption((it.toDouble() * 1_000_000).toLong(), "$it s") }

    val apertures: List<SettingOption> = listOf(
        "2", "2.2", "2.5", "2.8", "3.2", "3.6", "4", "4.5", "5", "5.6",
        "6.4", "7.1", "8", "9", "10", "11", "13", "14", "16",
    ).map { SettingOption((it.toDouble() * 100).toLong(), "f/$it") }

    /** [SettingOption.raw] is the sensitivity, or [AUTO_ISO]. */
    val isos: List<SettingOption> = listOf(SettingOption(AUTO_ISO, "Auto")) + listOf(
        160, 200, 250, 320, 400, 500, 640, 800, 1000, 1250,
        1600, 2000, 2500, 3200, 4000, 5000, 6400, 8000, 10000, 12800,
    ).map { SettingOption(it.toLong(), it.toString()) }

    /** [SettingOption.raw] is in thirds of a stop. */
    val exposureCompensations: List<SettingOption> = (-15..15).map { thirds ->
        val sign = if (thirds < 0) "-" else if (thirds > 0) "+" else ""
        val label = if (thirds == 0) "0" else sign + String.format(Locale.ROOT, "%.1f", abs(thirds) / 3.0)
        SettingOption(thirds.toLong(), label)
    }

    val filmSimulations: List<SettingOption> = options(
        1L to "Provia / Standard",
        2L to "Velvia / Vivid",
        3L to "Astia / Soft",
        11L to "Classic Chrome",
        6L to "Pro Neg. Hi",
        7L to "Pro Neg. Std",
        17L to "Classic Neg.",
        16L to "Eterna / Cinema",
        12L to "Acros",
        13L to "Acros + Ye filter",
        14L to "Acros + R filter",
        15L to "Acros + G filter",
        4L to "Monochrome",
        8L to "Monochrome + Ye filter",
        9L to "Monochrome + R filter",
        10L to "Monochrome + G filter",
        5L to "Sepia",
    )

    val whiteBalances: List<SettingOption> = options(
        0x0002L to "Auto",
        0x8008L to "Custom 1",
        0x8009L to "Custom 2",
        0x800AL to "Custom 3",
        0x8007L to "Colour temperature",
        0x0004L to "Daylight",
        0x8006L to "Shade",
        0x8001L to "Fluorescent 1",
        0x8002L to "Fluorescent 2",
        0x8003L to "Fluorescent 3",
        0x0006L to "Incandescent",
        0x0008L to "Underwater",
    )

    internal val initial: Map<SettingId, RemoteSetting> = listOf(
        setting(SettingId.ShutterSpeed, shutterSpeeds, "1/250"),
        // Lens ring and top-plate dial: the camera reports them but the app cannot change them.
        RemoteSetting(SettingId.Aperture, apertures.first { it.label == "f/2.8" }, emptyList()),
        RemoteSetting(SettingId.ExposureCompensation, exposureCompensations.first { it.raw == 0L }, emptyList()),
        setting(SettingId.Iso, isos, "Auto"),
        setting(SettingId.WhiteBalance, whiteBalances, "Auto"),
        setting(SettingId.FilmSimulation, filmSimulations, "Provia / Standard"),
        setting(
            SettingId.FlashMode,
            options(0L to "Off", 1L to "Auto", 2L to "On", 3L to "Slow sync", 4L to "Commander"),
            "Off",
        ),
        setting(SettingId.SelfTimer, options(0L to "Off", 2L to "2 s", 10L to "10 s"), "Off"),
        setting(
            SettingId.FocusMode,
            options(1L to "Manual", 0x8001L to "Single AF", 0x8002L to "Continuous AF"),
            "Single AF",
        ),
        setting(
            SettingId.ExposureMode,
            options(2L to "Program", 3L to "Aperture priority", 4L to "Shutter priority", 1L to "Manual"),
            "Aperture priority",
        ),
        setting(
            SettingId.ImageQuality,
            options(2L to "Fine", 3L to "Normal", 4L to "Fine + RAW", 5L to "Normal + RAW", 1L to "RAW"),
            "Fine",
        ),
        setting(
            SettingId.ImageSize,
            listOf("L", "M", "S").flatMap { size -> listOf("3:2", "16:9", "1:1").map { "$size $it" } }
                .mapIndexed { index, label -> SettingOption(index + 1L, label) },
            "L 3:2",
        ),
        setting(
            SettingId.DynamicRange,
            options(0xFFFFL to "Auto", 100L to "DR100", 200L to "DR200", 400L to "DR400"),
            "DR100",
        ),
        setting(
            SettingId.DriveMode,
            options(1L to "Single", 2L to "Continuous low", 3L to "Continuous high"),
            "Single",
        ),
    ).associateBy { it.id }

    const val AUTO_ISO = -1L

    private fun options(vararg entries: Pair<Long, String>) = entries.map { SettingOption(it.first, it.second) }

    private fun setting(id: SettingId, options: List<SettingOption>, current: String) =
        RemoteSetting(id, options.first { it.label == current }, options)
}
