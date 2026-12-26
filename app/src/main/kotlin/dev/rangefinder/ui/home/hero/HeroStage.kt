package dev.rangefinder.ui.home.hero

import dev.rangefinder.link.LinkState
import dev.rangefinder.link.WifiStep

/** How the model stands by itself: on Home as the link has it ([HeroStage]), while pairing as the step has it ([SetupStage]). */
internal sealed interface HeroStand {
    /** No two of all stands have the same. */
    val name: String
    val yaw: Float
    val pitch: Float

    /** How large it is, of what the space for it allows: smaller is further away. */
    val size: Float

    /** For [HeroLight.at]. */
    val light: Float

    /** Whether the leaves in the lens are open. */
    val isOpen: Boolean

    /** Whether a large camera stands there larger than a small one, instead of each filling its space alike. */
    val isLifeSize: Boolean get() = false

    companion object {
        val all: List<HeroStand> get() = HeroStage.entries + SetupStage.entries
    }
}

/**
 * What the link means for the model. Changing from one to another moves it to a new pose: the more of a
 * connection there is, the closer it comes, the more it faces the viewer and the lower it is looked at.
 *
 * The same numbers are in tools/camera-model/preview_filament.py, which shows them without a phone.
 */
internal enum class HeroStage(
    override val yaw: Float,
    override val pitch: Float,
    override val size: Float,
    override val light: Float,
) : HeroStand {
    /** Off, out of range, or Bluetooth is not available. Seen from behind, as something put down. */
    Away(-142f, 24f, 0.62f, 0f),
    Nearby(-58f, 17f, 0.78f, HeroLight.NEARBY),

    /**
     * Where it starts from towards the pose of [Connected]; see [HeroMotion.connecting]. From here on the lamp
     * at the front is lit, so it has to be in sight: above the lens and any hood, and not edge-on.
     */
    Connecting(-46f, 12f, 0.86f, HeroLight.NEARBY),
    Connected(-28f, 7f, 1f, 1f),
    ;

    override val isOpen get() = this == Connected
}

/**
 * How the model stands in each step of pairing: from the side, and as close, as what the step talks about needs.
 * Where a step means the same as a state of the link, it stands as on Home.
 *
 * @param lamp what the lamp shows, and [pulses] whether it swells and fades, as it does while connecting.
 */
internal enum class SetupStage(
    override val yaw: Float,
    override val pitch: Float,
    override val size: Float,
    override val light: Float,
    val lamp: HeroLamp = HeroLamp.Off,
    val pulses: Boolean = false,
    override val isOpen: Boolean = false,
) : HeroStand {
    /** The first look at it: whole, three-quarters from the front, with room left to come closer. It drifts a little. */
    Intro(-36f, 9f, 0.76f, 0.7f),

    /** Bluetooth is off, a permission is missing, or something went wrong: out of reach, as on Home. */
    Blocked(HeroStage.Away),

    /** What to do in the camera's menu: its screen and the buttons next to it, almost straight on and close enough to find them. */
    Prepare(-164f, 10f, 0.94f, 0.7f),

    /** Looks for the camera: as on Home while connecting, with the lamp at the front in sight. */
    Searching(HeroStage.Connecting, HeroLamp.Ready, pulses = true),

    /** There it is, and pairing goes on: face to face, and almost as close as it gets. */
    Found(-18f, 7f, 0.95f, 0.7f, HeroLamp.Ready, pulses = true),

    /** Exactly what Home shows once connected, so that Home can take over from here. */
    Paired(HeroStage.Connected, HeroLamp.Ready),
    ;

    constructor(home: HeroStage, lamp: HeroLamp = HeroLamp.Off, pulses: Boolean = false) :
        this(home.yaw, home.pitch, home.size, home.light, lamp, pulses, home.isOpen)

    val drifts get() = this == Intro

    /** There they come one after the other. */
    override val isLifeSize get() = this == Intro
}

internal fun heroStage(link: LinkState): HeroStage = when (link) {
    LinkState.Unpaired, is LinkState.Blocked, LinkState.Searching -> HeroStage.Away
    is LinkState.Bluetooth -> HeroStage.Nearby
    // Where it falls back to is not known yet; from there it goes either way.
    is LinkState.Failed -> HeroStage.Nearby
    is LinkState.WifiStarting -> HeroStage.Connecting
    is LinkState.Wifi -> HeroStage.Connected
}

/** How far along connecting is while there is no estimate to go by: only which step it is. */
internal fun stepProgress(step: WifiStep): Float = when (step) {
    WifiStep.AskingCamera -> 0.1f
    WifiStep.JoiningNetwork -> 0.45f
    WifiStep.WaitingForCameraConfirmation -> 0.7f
    WifiStep.Configuring -> 0.85f
}

/** Red, green and blue of a light. More than 1 is brighter than white paper, and washes out as a real one does. */
internal data class LampColor(val red: Float, val green: Float, val blue: Float)

/**
 * The status lamps, at the back and at the front.
 *
 * @param core of the lamp itself, and [glow] of the light around it.
 */
internal enum class HeroLamp(val core: LampColor, val glow: LampColor) {
    Off(LampColor(0f, 0f, 0f), LampColor(0f, 0f, 0f)),
    Ready(LampColor(0.05f, 2f, 0.42f), LampColor(0.05f, 1f, 0.3f)),

    /** Files are on their way. */
    Busy(LampColor(2.4f, 0.8f, 0.06f), LampColor(1f, 0.45f, 0.04f)),
    LowBattery(LampColor(2.4f, 0.12f, 0.06f), LampColor(1f, 0.08f, 0.04f)),
}

/** @param blink whether a lamp that blinks is lit at the moment. */
internal fun heroLamp(stage: HeroStage, batteryPercent: Int?, transferring: Boolean, blink: Boolean): HeroLamp {
    val low = batteryPercent != null && batteryPercent <= LOW_BATTERY
    return when {
        stage == HeroStage.Away -> HeroLamp.Off
        transferring -> if (!blink) HeroLamp.Off else if (low) HeroLamp.LowBattery else HeroLamp.Busy
        low -> HeroLamp.LowBattery
        // While connecting it pulses: see [HeroMotion.pulse].
        stage == HeroStage.Connected || stage == HeroStage.Connecting -> HeroLamp.Ready
        else -> HeroLamp.Off
    }
}

/** The same as in Remote. */
internal const val LOW_BATTERY = 15

/**
 * Notices new photos. Handles count up from the oldest file, but only mean the same as long as the
 * connection lasts, so the first list of each [connection] says nothing.
 */
internal class NewPhotoWatch {
    private var connection: Any? = null
    private var newest: Long? = null

    /** True if [newestId] was taken since the last call. */
    fun onList(connection: Any, newestId: Long?): Boolean {
        val before = newest
        val same = this.connection === connection
        this.connection = connection
        newest = newestId
        return same && newestId != null && newestId > (before ?: -1L)
    }
}
