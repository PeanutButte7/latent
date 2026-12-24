package dev.rangefinder.camera.fake

import kotlin.math.PI
import kotlin.math.floor
import kotlin.math.sin
import kotlin.random.Random

/** Colour treatment applied on top of a scene, driven by the remote settings. */
internal data class Grade(
    /** Linear multiplier; 1 is unchanged. */
    val brightness: Float = 1f,
    /** 0 is monochrome, 1 is unchanged. */
    val saturation: Float = 1f,
    /** Red/blue shift; positive is warmer. */
    val warmth: Float = 0f,
)

/** Everything that decides how a picture looks, independent of the size it is rendered at. */
internal data class Scene(val seed: Int, val phase: Float = 0f, val grade: Grade = Grade())

/**
 * Draws a landscape or skyline: sky gradient, sun, three ridges. Coordinates are normalised, so
 * the thumbnail, preview and full image of one scene are the same picture.
 */
internal fun renderScene(scene: Scene, width: Int, height: Int, grain: Int): IntArray {
    val random = Random(scene.seed)
    // Golden-ratio steps keep neighbouring seeds far apart in hue.
    val hue = (scene.seed * 0.618034f) % 1f
    val skyTop = hsv(hue, 0.65f, 0.55f)
    val skyBottom = hsv(hue + 0.08f, 0.35f, 0.95f)
    val sun = hsv(hue + 0.5f, 0.25f, 1f)
    val ridgeColors = List(RIDGES) { hsv(hue + 0.3f + it * 0.06f, 0.5f, 0.6f - it * 0.17f) }

    val steps = if (random.nextBoolean()) random.nextInt(9, 18) else 0
    val sunRadius = 0.07f + random.nextFloat() * 0.1f
    val sunX = 0.2f + random.nextFloat() * 0.6f + 0.15f * sin(scene.phase)
    val sunY = 0.18f + random.nextFloat() * 0.25f + 0.05f * sin(scene.phase * 1.7f)

    val ridges = List(RIDGES) { layer ->
        val base = 0.5f + layer * 0.16f
        val slow = 0.6f + random.nextFloat() * 1.2f
        val fast = 2f + random.nextFloat() * 3f
        val offset = random.nextFloat() * 10f + scene.phase * 0.05f * (layer + 1)
        FloatArray(width) { column ->
            var x = column.toFloat() / width
            if (steps > 0) x = floor(x * steps) / steps
            base + 0.09f * wave(x * slow + offset) + 0.05f * wave(x * fast + offset * 1.3f)
        }
    }

    val grade = scene.grade
    val gain = (grade.brightness * 256).toInt()
    val saturation = (grade.saturation * 256).toInt()
    val warmth = (grade.warmth * 255).toInt()
    val aspect = width.toFloat() / height
    val pixels = IntArray(width * height)
    var noise = scene.seed * 0x9E3779B9.toInt() or 1
    var index = 0
    for (row in 0 until height) {
        val y = row.toFloat() / height
        val sky = mix(skyTop, skyBottom, y)
        val dy = y - sunY
        val sunSpan = sunRadius * sunRadius - dy * dy
        for (column in 0 until width) {
            var color = sky
            if (sunSpan > 0f) {
                val dx = (column.toFloat() / width - sunX) * aspect
                if (dx * dx < sunSpan) color = sun
            }
            for (layer in 0 until RIDGES) if (y > ridges[layer][column]) color = ridgeColors[layer]

            noise = noise xor (noise shl 13)
            noise = noise xor (noise ushr 17)
            noise = noise xor (noise shl 5)
            val speck = if (grain == 0) 0 else (noise ushr 8) % (2 * grain + 1) - grain

            var r = color shr 16 and 0xFF
            var g = color shr 8 and 0xFF
            var b = color and 0xFF
            val luma = (r * 77 + g * 150 + b * 29) shr 8
            r = ((luma + ((r - luma) * saturation shr 8) + warmth) * gain shr 8) + speck
            g = ((luma + ((g - luma) * saturation shr 8)) * gain shr 8) + speck
            b = ((luma + ((b - luma) * saturation shr 8) - warmth) * gain shr 8) + speck
            pixels[index++] = pack(r, g, b)
        }
    }
    return pixels
}

/** Stores an upright picture the way a camera held on its side does, for EXIF [orientation] 6 or 8. */
internal fun layOnSide(pixels: IntArray, width: Int, height: Int, orientation: Int): IntArray {
    val stored = IntArray(pixels.size)
    for (y in 0 until height) for (x in 0 until width) {
        // Stored rows are [height] long. 6 is undone by a clockwise quarter turn, 8 by the opposite.
        val at = if (orientation == 6) (width - 1 - x) * height + y else x * height + (height - 1 - y)
        stored[at] = pixels[y * width + x]
    }
    return stored
}

private const val RIDGES = 3

private fun wave(turns: Float) = sin(turns * 2f * PI.toFloat())

private fun pack(r: Int, g: Int, b: Int): Int =
    (0xFF shl 24) or (r.coerceIn(0, 255) shl 16) or (g.coerceIn(0, 255) shl 8) or b.coerceIn(0, 255)

private fun mix(from: Int, to: Int, amount: Float): Int {
    fun channel(shift: Int): Int {
        val a = from shr shift and 0xFF
        val b = to shr shift and 0xFF
        return (a + (b - a) * amount).toInt()
    }
    return pack(channel(16), channel(8), channel(0))
}

private fun hsv(hue: Float, saturation: Float, value: Float): Int {
    fun channel(n: Int): Int {
        val k = (n + (hue - floor(hue)) * 6f) % 6f
        val ramp = minOf(k, 4f - k).coerceIn(0f, 1f)
        return ((value - value * saturation * ramp) * 255).toInt()
    }
    return pack(channel(5), channel(3), channel(1))
}
