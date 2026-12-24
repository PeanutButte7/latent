package dev.rangefinder.camera.fake

/** Platform hook: the JVM and Android have no JPEG encoder in common. */
fun interface JpegEncoder {
    /** [argb] is row-major, `width * height` long. [quality] is 0..100. */
    fun encode(width: Int, height: Int, argb: IntArray, quality: Int): ByteArray
}
