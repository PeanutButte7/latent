package dev.rangefinder.settings

/**
 * What the user's own camera looks like, for the model of it on Home. It changes nothing else.
 *
 * To add something, such as the colour of the body, a thumb grip or a soft release button: a field here
 * with a default, its key in [AppSettings], a row in Settings, and what the model does with it in
 * HeroRenderer. Everything in between passes the whole look on.
 */
data class CameraLook(val hood: LensHood = LensHood.None)

/** They fit the cameras that say so in `RosterCamera`. Stored by name: do not rename. */
enum class LensHood {
    None,

    /** Short and round, with a flattened opening in its front, as the LH-X100. */
    Round,

    /** A rectangular frame with slots in its walls. */
    Slotted,
}
