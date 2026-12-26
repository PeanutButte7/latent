package dev.rangefinder.ui.common

import dev.rangefinder.link.PairedCamera

/** What a person would call this camera. Its Bluetooth name wraps the model in parts of its id. */
val PairedCamera.displayName get() = cameraDisplayName(name)

internal fun cameraDisplayName(name: String): String =
    MODEL.find(name)?.groupValues?.get(1)
        ?: name.replace(LEADING_ID, "").replace(TRAILING_ID, "").trim().takeUnless { it.matches(ONLY_ID) } ?: name

/** X100V, X-T5, X-T30 III, X-Pro3, X70, XF10, GFX100S and the like, also right behind an id: 4C4FX100V. */
private val MODEL = Regex(
    "(?:^|[^A-Za-z0-9]|^[0-9A-F]{4})" +
        "((?:X100[A-Z]{0,2}|X-(?:P[Rr][Oo]|[A-Z])[0-9]{1,3}[A-Z]?|X[FQ]?[0-9]{1,2}|GFX ?[0-9]{2,3}[A-Z]{0,2})(?:[ -]?I{2,3})?)" +
        "(?![A-Za-z0-9])",
)

/** Directly against the name only if the same id also ends it; otherwise it may be part of a word. */
private val LEADING_ID = Regex("^(?:[0-9A-F]{4,}[-_ ]+|([0-9A-F]{4})(?=.*[-_ ]\\1$))")
private val ONLY_ID = Regex("[0-9A-F]*")
private val TRAILING_ID = Regex("[-_ ]+[0-9A-F]{4,}$")
