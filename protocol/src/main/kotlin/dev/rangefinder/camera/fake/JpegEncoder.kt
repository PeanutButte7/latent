package dev.rangefinder.camera.fake

/** Platform hook: the JVM and Android have no JPEG encoder in common. */
fun interface JpegEncoder {
    /** [argb] is row-major, `width * height` long. [quality] is 0..100. */
    fun encode(width: Int, height: Int, argb: IntArray, quality: Int): ByteArray
}

/** Platform hook: real photos for the demo camera, which cannot decode a JPEG without one. */
fun interface ScenePictures {
    /**
     * The picture that stands for scene [seed], upright, row-major ARGB and `width * height` long. A
     * tall size asks for a portrait photo. [phase] grows with time, for a live view that is not held
     * perfectly still. Null draws the scene instead.
     */
    fun pixels(seed: Int, phase: Float, width: Int, height: Int): IntArray?
}
