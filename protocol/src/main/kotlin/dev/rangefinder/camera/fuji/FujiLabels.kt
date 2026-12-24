// Value tables from hkr/fuji-cam-wifi-tool (capabilities.hpp, settings.cpp), cross-checked with
// gphoto/libgphoto2 (camlibs/ptp2/config.c), which describes the same properties over USB.
package dev.rangefinder.camera.fuji

import dev.rangefinder.camera.SettingId
import java.util.Locale
import kotlin.math.abs
import kotlin.math.log2
import kotlin.math.roundToInt

/** Turns the camera's raw values into text. Pure lookup, no protocol knowledge. */
internal object FujiLabels {
    /**
     * Label for [raw], the unsigned value as sent by the camera. [siblings] are the other values the
     * camera offers for the setting; they settle which of two known numbering schemes is in use.
     * Null means the camera is saying "not known right now".
     */
    fun label(id: SettingId, raw: Long, siblings: List<Long> = emptyList()): String? = when (id) {
        SettingId.Iso -> iso(raw)
        SettingId.ShutterSpeed -> shutterSpeed(raw)
        SettingId.Aperture -> aperture(raw)
        SettingId.ExposureCompensation -> exposureCompensation(raw)
        SettingId.WhiteBalance -> named(raw, whiteBalanceTable(siblings))
        SettingId.FilmSimulation -> named(raw, filmTable(siblings))
        SettingId.FlashMode -> named(raw, flashModes)
        SettingId.SelfTimer -> named(raw, selfTimers)
        SettingId.FocusMode -> named(raw, focusModes)
        SettingId.ExposureMode -> named(raw, exposureModes)
        SettingId.ImageQuality -> named(raw, imageQualities)
        SettingId.ImageSize -> named(raw, imageSizes)
        SettingId.DynamicRange -> named(raw, dynamicRanges)
        SettingId.DriveMode -> named(raw, driveModes)
    }

    private fun named(raw: Long, table: Map<Long, String>) = table[raw] ?: "Unknown (0x${hex(raw)})"

    // ---- Exposure -------------------------------------------------------------------------------

    private const val AUTO_FLAG = 0x8000_0000L
    private const val EXTENDED_FLAG = 0x4000_0000L

    // UNVERIFIED: 0xFFFFFFFF is "auto" for movies per fuji-cam-wifi-tool. That the next two values
    // down mean AUTO2 and AUTO3 is a guess from how Fuji numbers them elsewhere. Compare with the
    // descriptor of D02A in the trace while switching the camera between AUTO1, 2 and 3.
    fun iso(raw: Long): String = when (raw) {
        0xFFFF_FFFFL -> "Auto"
        0xFFFF_FFFEL -> "Auto 2"
        0xFFFF_FFFDL -> "Auto 3"
        else -> {
            val value = raw and 0xFF_FFFFL
            when {
                raw and AUTO_FLAG != 0L -> "Auto (max $value)"
                raw and EXTENDED_FLAG != 0L -> if (value < 200) "L $value" else "H $value"
                else -> value.toString()
            }
        }
    }

    /**
     * Milliseconds, or with the top bit set the denominator of 1/x in thousandths.
     * All ones means the camera is choosing and has not metered yet.
     */
    fun shutterSpeed(raw: Long): String? {
        if (raw == 0xFFFF_FFFFL || raw and 0x0FFF_FFFFL == 0L) return null
        val value = (raw and 0x0FFF_FFFFL) / 1000.0
        val isFraction = raw and AUTO_FLAG != 0L
        return when {
            isFraction && value >= 3 -> "1/${trim(value)}"
            isFraction -> "${trim(1 / value)} s"
            else -> "${trim(value)} s"
        }
    }

    /** Exposure time in seconds, or null when unknown. */
    fun shutterSeconds(raw: Long): Double? {
        val value = (raw and 0x0FFF_FFFFL) / 1000.0
        return if (raw == 0xFFFF_FFFFL || value == 0.0) null else if (raw and AUTO_FLAG != 0L) 1 / value else value
    }

    /** Microseconds, rounded: the times double exactly from step to step, unlike their names. */
    fun exposureTime(raw: Long): String? = when (raw) {
        0L -> null
        0xFFFF_FFFFL -> "Bulb"
        else -> thirds((3 * log2(raw / 1e6)).roundToInt())
    }

    /** Sixths of a stop from one second, signed, in 16 bits; more is shorter. */
    fun shutterSteps(raw: Long): String? = raw.toShort().let { if (it <= -31) "Bulb" else thirds((-it / 2.0).roundToInt()) }

    /** The usual name of the exposure time this many thirds of a stop from one second. */
    private fun thirds(steps: Int): String? = when (steps) {
        in 0..18 -> "${longTimes[steps]} s"
        in -4..-1 -> "${listOf("0.8", "0.6", "0.5", "0.4")[-steps - 1]} s"
        in -45..-5 -> "1/${shortTimes[-steps - 5]}"
        else -> null
    }

    private val longTimes =
        listOf("1", "1.3", "1.6", "2", "2.5", "3", "4", "5", "6", "8", "10", "13", "15", "20", "25", "30", "40", "50", "60")
    private val shortTimes = listOf(
        3, 4, 5, 6, 8, 10, 13, 15, 20, 25, 30, 40, 50, 60, 80, 100, 125, 160, 200, 250, 320, 400, 500, 640, 800, 1000, 1250,
        1600, 2000, 2500, 3200, 4000, 5000, 6400, 8000, 10000, 13000, 16000, 20000, 25000, 32000,
    )

    /** Sixths of a stop from f/1, as libgphoto2 has it: 12 is f/2, 24 is f/4. */
    fun apertureSteps(raw: Long): String? = apertureNames.getOrNull((raw / 2 - 5).toInt())?.let { "f/$it" }

    private val apertureNames = listOf(
        "1.8", "2", "2.2", "2.5", "2.8", "3.2", "3.5", "4", "4.5", "5", "5.6", "6.3", "7.1", "8", "9", "10", "11", "13", "14",
        "16", "18", "20", "22",
    )

    /** Hundredths of an f-stop. */
    fun aperture(raw: Long): String? = when (raw) {
        0xFFFFL -> null
        0L -> "Auto"
        else -> "f/${trim(raw / 100.0)}"
    }

    /** Signed thousandths of a stop in 16 bits; the camera rounds thirds to 333, 667, 1000. */
    fun exposureCompensation(raw: Long): String {
        val thirds = (raw.toShort() * 3 / 1000.0).roundToInt()
        val sign = if (thirds < 0) "-" else if (thirds > 0) "+" else return "0"
        return sign + String.format(Locale.ROOT, "%.1f", abs(thirds) / 3.0)
    }

    private fun trim(value: Double) = String.format(Locale.ROOT, "%.1f", value).removeSuffix(".0")

    // ---- Film simulation ------------------------------------------------------------------------

    private val sharedFilms = mapOf(
        1L to "Provia / Standard",
        2L to "Velvia / Vivid",
        3L to "Astia / Soft",
        11L to "Classic Chrome",
        12L to "Acros",
        13L to "Acros + Ye filter",
        14L to "Acros + R filter",
        15L to "Acros + G filter",
        16L to "Eterna / Cinema",
        17L to "Classic Neg.",
        18L to "Eterna Bleach Bypass",
        19L to "Nostalgic Neg.",
        20L to "Reala Ace",
    )

    private val wifiFilms = sharedFilms + mapOf(
        4L to "Monochrome",
        5L to "Sepia",
        6L to "Pro Neg. Hi",
        7L to "Pro Neg. Std",
        8L to "Monochrome + Ye filter",
        9L to "Monochrome + R filter",
        10L to "Monochrome + G filter",
    )

    private val usbFilms = sharedFilms + mapOf(
        4L to "Pro Neg. Hi",
        5L to "Pro Neg. Std",
        6L to "Monochrome",
        7L to "Monochrome + Ye filter",
        8L to "Monochrome + R filter",
        9L to "Monochrome + G filter",
        10L to "Sepia",
    )

    // UNVERIFIED: values 4..10 are numbered differently by fuji-cam-wifi-tool (Wi-Fi) and libgphoto2
    // (USB). The Wi-Fi table is the default. When the camera lists its films in menu order, what
    // follows Classic Chrome is Pro Neg. Hi, which gives the scheme away. To check: pick Sepia on
    // the camera and see whether the trace shows D001=5 (Wi-Fi table) or D001=A (USB table).
    private fun filmTable(siblings: List<Long>): Map<Long, String> {
        val afterClassicChrome = siblings.getOrNull(siblings.indexOf(11L) + 1).takeIf { 11L in siblings }
        return if (afterClassicChrome == 4L) usbFilms else wifiFilms
    }

    // ---- White balance --------------------------------------------------------------------------

    private val sharedWhiteBalances = mapOf(
        0x0002L to "Auto",
        0x0004L to "Daylight",
        0x0006L to "Incandescent",
        0x0008L to "Underwater",
        0x8001L to "Fluorescent 1",
        0x8002L to "Fluorescent 2",
        0x8003L to "Fluorescent 3",
        0x8006L to "Shade",
    )

    private val olderWhiteBalances = sharedWhiteBalances + mapOf(
        0x800AL to "Underwater",
        0x800BL to "Colour temperature",
        0x800CL to "Custom",
    )

    private val newerWhiteBalances = sharedWhiteBalances + mapOf(
        0x8007L to "Colour temperature",
        0x8008L to "Custom 1",
        0x8009L to "Custom 2",
        0x800AL to "Custom 3",
        0x800BL to "Custom 4",
        0x800CL to "Custom 5",
        0x8020L to "Auto (white priority)",
        0x8021L to "Auto (ambience priority)",
    )

    // UNVERIFIED: 800A..800C differ between fuji-cam-wifi-tool and libgphoto2. An X30 lists 800A,
    // 800B, 800C without 8007..8009, matching the first; X-T3 and later list 8007..800A over USB.
    // The X100V should be in the second group. Check the labels against the camera's own menu.
    private fun whiteBalanceTable(siblings: List<Long>): Map<Long, String> {
        val older = 0x800CL in siblings && siblings.none { it in 0x8007L..0x8009L }
        return if (older) olderWhiteBalances else newerWhiteBalances
    }

    // ---- Plain tables ---------------------------------------------------------------------------

    // UNVERIFIED: fuji-cam-wifi-tool and libgphoto2 disagree on 8001..8006, and neither tested a
    // body with a built-in flash like the X100V's. The names here are fuji-cam-wifi-tool's. Step
    // through the flash modes on the camera and compare with the values of 500C in the trace.
    private val flashModes = mapOf(
        0x0001L to "Auto",
        0x0002L to "Off",
        0x0003L to "Fill",
        0x0004L to "Red-eye auto",
        0x0005L to "Red-eye fill",
        0x0006L to "External sync",
        0x8001L to "On",
        0x8002L to "Red-eye",
        0x8003L to "Red-eye on",
        0x8004L to "Red-eye sync",
        0x8005L to "Red-eye rear sync",
        0x8006L to "Slow sync",
        0x8007L to "Rear sync",
        0x8008L to "Commander",
        0x8009L to "Disabled",
        0x800AL to "Enabled",
    )

    private val selfTimers = mapOf(0L to "Off", 1L to "1 s", 2L to "2 s", 3L to "5 s", 4L to "10 s")

    /** Seconds the shutter waits for a self-timer value; the longest one if it is unknown. */
    fun selfTimerSeconds(raw: Long): Int = when (raw) {
        0L -> 0
        1L -> 1
        2L -> 2
        3L -> 5
        else -> 10
    }

    private val focusModes = mapOf(0x0001L to "Manual", 0x8001L to "Single AF", 0x8002L to "Continuous AF")

    private val exposureModes = mapOf(
        1L to "Manual",
        2L to "Program",
        3L to "Aperture priority",
        4L to "Shutter priority",
        6L to "Auto",
    )

    private val imageQualities = mapOf(
        1L to "RAW",
        2L to "Fine",
        3L to "Normal",
        4L to "Fine + RAW",
        5L to "Normal + RAW",
    )

    private val imageSizes = mapOf(
        2L to "S 3:2",
        3L to "S 16:9",
        4L to "S 1:1",
        6L to "M 3:2",
        7L to "M 16:9",
        8L to "M 1:1",
        10L to "L 3:2",
        11L to "L 16:9",
        12L to "L 1:1",
    )

    private val dynamicRanges =
        mapOf(0xFFFFL to "Auto", 100L to "DR100", 200L to "DR200", 400L to "DR400", 800L to "DR800")

    private val driveModes = mapOf(1L to "Single", 2L to "Continuous low", 3L to "Continuous high", 4L to "Self-timer")

    /**
     * Battery bars as a rough percentage. Values 1..4 are the older three-bar scale, 6..11 the
     * five-bar scale of bodies that take the NP-W126S, which includes the X100V.
     */
    fun batteryPercent(raw: Long): Int? = when (raw) {
        1L, 6L -> 5
        2L -> 33
        3L -> 66
        in 7L..11L -> ((raw - 6) * 20).toInt()
        4L -> 100
        else -> null
    }
}
