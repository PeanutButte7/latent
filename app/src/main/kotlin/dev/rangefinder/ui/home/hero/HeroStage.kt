package dev.rangefinder.ui.home.hero

import dev.rangefinder.link.LinkState
import dev.rangefinder.link.WifiStep

/**
 * What the link means for the model. Changing from one to another moves it to a new pose: the more of a
 * connection there is, the closer it comes, the more it faces the viewer and the lower it is looked at.
 *
 * The same numbers are in tools/camera-model/preview_filament.py, which shows them without a phone.
 */
internal enum class HeroStage(
    val yaw: Float,
    val pitch: Float,
    /** How large it is, of what the space for it allows: smaller is further away. */
    val size: Float,
    /** For [HeroLight.at]. */
    val light: Float,
) {
    /** Off, out of range, or Bluetooth is not available. Seen from behind, as something put down. */
    Away(-142f, 24f, 0.62f, 0f),
    Nearby(-56f, 15f, 0.8f, HeroLight.NEARBY),

    /** On the way from the pose of [Nearby] to that of [Connected]; see [HeroMotion.connecting]. */
    Connecting(-56f, 15f, 0.8f, HeroLight.NEARBY),
    Connected(-30f, 4f, 1f, 1f),
    ;

    /** Whether the leaves in the lens are open. */
    val isOpen get() = this == Connected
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

/** The status lamps, at the back and at the front. */
internal enum class HeroLamp(val red: Float, val green: Float, val blue: Float) {
    Off(0f, 0f, 0f),
    Ready(0.08f, 1.5f, 0.28f),

    /** Files are on their way. */
    Busy(1.9f, 0.62f, 0.04f),
    LowBattery(1.9f, 0.05f, 0.02f),
}

/** @param blink whether a lamp that blinks is lit at the moment. */
internal fun heroLamp(stage: HeroStage, batteryPercent: Int?, transferring: Boolean, blink: Boolean): HeroLamp {
    val low = batteryPercent != null && batteryPercent <= LOW_BATTERY
    return when {
        stage == HeroStage.Away -> HeroLamp.Off
        transferring -> if (!blink) HeroLamp.Off else if (low) HeroLamp.LowBattery else HeroLamp.Busy
        low -> HeroLamp.LowBattery
        stage == HeroStage.Connected -> HeroLamp.Ready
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
