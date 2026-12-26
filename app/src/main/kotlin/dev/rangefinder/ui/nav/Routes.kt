package dev.rangefinder.ui.nav

import kotlinx.serialization.Serializable

@Serializable
data object Pairing

@Serializable
data object Home

/** The photos on the camera, with all of the screen. */
@Serializable
data object Library

@Serializable
data object Remote

/** @param startHandle `MediaHandle.value` of the photo on the camera to open first. */
@Serializable
data class Viewer(val startHandle: Long)

@Serializable
data object Settings
