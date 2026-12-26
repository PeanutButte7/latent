package dev.rangefinder.ui.nav

import androidx.annotation.Keep
import kotlinx.serialization.Serializable

@Serializable
data object Pairing

@Serializable
data object Home

/** The photos of [source], with all of the screen. */
@Serializable
data class Library(val source: ViewerSource)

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

/** The two lists of photos: those on the camera, and those imported to the phone. */
@Keep
@Serializable
enum class ViewerSource { Camera, Imported }
