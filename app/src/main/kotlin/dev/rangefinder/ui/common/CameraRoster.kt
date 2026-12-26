package dev.rangefinder.ui.common

import dev.rangefinder.link.PairedCamera
import kotlin.math.abs

/** How a body looks from afar, which is what a model of another one can stand in for. */
enum class BodyFamily {
    /** Flat, with the viewfinder in the corner and a lens that stays on. */
    FixedLens,

    /** The same with a lens that comes off. */
    Rangefinder,

    /** A hump with the viewfinder above the lens. */
    CentreViewfinder,

    /** The large ones, also with a hump. */
    Gfx,
}

/**
 * The cameras the app has a model of, or is to have one: in the order in which the intro shows them, and in which
 * those of one family are alike. The model is `assets/hero/<id>.glb`; a camera without one is not shown, and
 * [orNearest] stands in for it. To add a camera, add it here and its file there: see tools/camera-model.
 *
 * @param takesHoods whether the lens hoods in Settings fit it.
 */
enum class RosterCamera(val id: String, val displayName: String, val family: BodyFamily, val takesHoods: Boolean = false) {
    X100V("x100v", "X100V", BodyFamily.FixedLens, takesHoods = true),
    X100VI("x100vi", "X100VI", BodyFamily.FixedLens, takesHoods = true),
    XT5("xt5", "X-T5", BodyFamily.CentreViewfinder),
    XT4("xt4", "X-T4", BodyFamily.CentreViewfinder),
    XT3("xt3", "X-T3", BodyFamily.CentreViewfinder),
    XT30("xt30", "X-T30", BodyFamily.CentreViewfinder),
    XS10("xs10", "X-S10", BodyFamily.CentreViewfinder),
    XE4("xe4", "X-E4", BodyFamily.Rangefinder),
    GFX100S("gfx100s", "GFX100S", BodyFamily.Gfx),
    GFX50S2("gfx50s2", "GFX50S II", BodyFamily.Gfx),
    ;

    /** In the app's assets. */
    val file get() = "$HERO_ASSETS/$id.glb"

    /** Itself, or what looks most like it among those that are [available]. Null only if there are none. */
    fun orNearest(available: List<RosterCamera>): RosterCamera? = when {
        this in available -> this
        else -> available.filter { it.family == family }.minByOrNull { abs(it.ordinal - ordinal) }
            ?: X100V.takeIf { it in available }
            ?: available.firstOrNull()
    }

    companion object {
        /** Those that have a model, by the names of the [files] in [HERO_ASSETS]. */
        fun among(files: Collection<String>): List<RosterCamera> = entries.filter { "${it.id}.glb" in files }
    }
}

/**
 * What a camera is to the roster.
 *
 * @param camera the one it is, or the one that looks most like it.
 * @param takesHoods whether the lens hoods in Settings fit the camera itself, whatever stands in for it.
 */
data class RosterMatch(val camera: RosterCamera, val takesHoods: Boolean)

fun PairedCamera.rosterMatch(): RosterMatch = rosterMatch(name, model)

/**
 * By the Bluetooth [name], or else by the [model] number the camera gives. A camera that is not in the roster is matched
 * by the series its name shows, and one that shows nothing is taken for an X100V in every way: that is what the app was
 * made for, and its owner may have renamed it.
 */
internal fun rosterMatch(name: String, model: String? = null): RosterMatch {
    val keys = listOfNotNull(name, model).map(::rosterKey)
    val exact = keys.firstNotNullOfOrNull { key -> RosterCamera.entries.find { rosterKey(it.displayName) == key } }
    if (exact != null) return RosterMatch(exact, exact.takesHoods)
    val alike = keys.firstNotNullOfOrNull { key -> SERIES.find { (series) -> series.matches(key) }?.second }
    if (alike != null) return RosterMatch(alike, takesHoods = false)
    return RosterMatch(RosterCamera.X100V, RosterCamera.X100V.takesHoods)
}

/** "4C4FGFX 50S ii-4C4F" is a "GFX50SII". */
private fun rosterKey(name: String): String =
    cameraDisplayName(name.trim().uppercase()).removePrefix("FUJIFILM").filter { it.isLetterOrDigit() }

/** What the bodies that are not in the roster look like. The first that fits counts. */
private val SERIES = listOf(
    "X100.*" to RosterCamera.X100V,
    // Large, but flat with the viewfinder in the corner: closer to these than to a GFX with a hump.
    "GFX100RF" to RosterCamera.X100VI,
    "GFX50R" to RosterCamera.XE4,
    "GFX50.*" to RosterCamera.GFX50S2,
    "GFX[0-9].*" to RosterCamera.GFX100S,
    // The small ones have two or three digits: X-T30 II, X-T50, X-T200.
    "XT[0-9]0.*" to RosterCamera.XT30,
    "XT[12]" to RosterCamera.XT3,
    "XT[0-9].*" to RosterCamera.XT5,
    "X[SH][0-9].*" to RosterCamera.XS10,
    "X(PRO|[EMA])[0-9].*" to RosterCamera.XE4,
).map { (series, camera) -> Regex(series) to camera }

/** The directory of the models, in the app's assets. */
const val HERO_ASSETS = "hero"
