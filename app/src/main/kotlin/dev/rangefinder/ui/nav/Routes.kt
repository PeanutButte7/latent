package dev.rangefinder.ui.nav

import androidx.annotation.Keep
import kotlinx.serialization.Serializable

@Serializable
data object Pairing

@Serializable
data object Home

@Serializable
data object Remote

/**
 * @param startHandle which item to open first: `MediaHandle.value` for [ViewerSource.Camera],
 * the MediaStore id for [ViewerSource.Imported].
 */
@Serializable
data class Viewer(val source: ViewerSource, val startHandle: Long)

@Serializable
data object Settings

/** The list the viewer pages through. Matches the two tabs on Home. */
@Keep
@Serializable
enum class ViewerSource { Camera, Imported }
