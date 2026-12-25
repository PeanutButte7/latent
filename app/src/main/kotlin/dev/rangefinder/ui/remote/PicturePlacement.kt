package dev.rangefinder.ui.remote

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size

/**
 * The size at which a picture of [ratio], width over height, covers [window] with nothing left empty.
 * In a window of the picture's own shape, which is how the whole frame is shown, that is the window's size.
 */
internal fun coverSize(window: Size, ratio: Float): Size {
    val width = maxOf(window.width, window.height * ratio)
    return Size(width, width / ratio)
}

/**
 * Where the picture is in the [window] it is seen through: [picture] is its size before it is magnified by
 * [scale] around the middle and moved by [offset]. Drawing and touch both go through here, so that they
 * cannot disagree. Points of the picture are 0..1, the way it is shown on screen.
 */
internal class PicturePlacement(
    private val window: Size,
    private val picture: Size,
    private val scale: Float = 1f,
    private val offset: Offset = Offset.Zero,
) {
    fun toWindow(point: Offset) = Offset(
        window.width / 2f + (point.x - 0.5f) * picture.width * scale + offset.x,
        window.height / 2f + (point.y - 0.5f) * picture.height * scale + offset.y,
    )

    /** The point of the picture under [at]; its nearest edge if there is none. */
    fun toPicture(at: Offset) = Offset(
        ((at.x - window.width / 2f - offset.x) / (picture.width * scale) + 0.5f).coerceIn(0f, 1f),
        ((at.y - window.height / 2f - offset.y) / (picture.height * scale) + 0.5f).coerceIn(0f, 1f),
    )
}
