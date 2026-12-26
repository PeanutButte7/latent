package dev.rangefinder.ui.home.hero

import androidx.compose.ui.util.lerp

/**
 * The light in the studio around the model. The more of a connection there is, the brighter and the
 * warmer. Even the dimmest leaves an edge of light around the black body, which would sink into the page
 * otherwise; that comes from two tall lights behind the model, in the studio itself. [at] 0 there is none, at [NEARBY] the camera answers over Bluetooth, at 1 it is connected.
 *
 * The same numbers are in tools/camera-model/preview_filament.py, which shows them without a phone.
 */
internal data class HeroLight(
    /** From all around, in lux. */
    val studio: Float,
    /** The one lamp that casts shadows, in lux. */
    val key: Float,
    val keyRed: Float,
    val keyGreen: Float,
    val keyBlue: Float,
    /** Over the finished picture: how much of the red and green stays. Metal only mirrors the studio, which is white. */
    val warmth: Float,
) {
    companion object {
        const val NEARBY = 0.5f
        private val away = HeroLight(5800f, 11000f, 0.76f, 0.86f, 1f, 0.86f)
        private val nearby = HeroLight(8000f, 19000f, 0.93f, 0.96f, 1f, 0.95f)
        private val connected = HeroLight(13500f, 38000f, 1f, 0.96f, 0.90f, 1f)

        fun at(level: Float): HeroLight =
            if (level < NEARBY) between(away, nearby, (level / NEARBY).coerceAtLeast(0f))
            else between(nearby, connected, ((level - NEARBY) / (1 - NEARBY)).coerceAtMost(1f))

        private fun between(a: HeroLight, b: HeroLight, t: Float) = HeroLight(
            lerp(a.studio, b.studio, t), lerp(a.key, b.key, t),
            lerp(a.keyRed, b.keyRed, t), lerp(a.keyGreen, b.keyGreen, t), lerp(a.keyBlue, b.keyBlue, t),
            lerp(a.warmth, b.warmth, t),
        )
    }
}
