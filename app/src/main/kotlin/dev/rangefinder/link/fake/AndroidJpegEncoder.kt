package dev.rangefinder.link.fake

import android.graphics.Bitmap
import dev.rangefinder.camera.fake.JpegEncoder
import java.io.ByteArrayOutputStream

object AndroidJpegEncoder : JpegEncoder {
    override fun encode(width: Int, height: Int, argb: IntArray, quality: Int): ByteArray {
        val bitmap = Bitmap.createBitmap(argb, width, height, Bitmap.Config.ARGB_8888)
        try {
            val bytes = ByteArrayOutputStream()
            check(bitmap.compress(Bitmap.CompressFormat.JPEG, quality, bytes)) { "JPEG encoding failed" }
            return bytes.toByteArray()
        } finally {
            bitmap.recycle()
        }
    }
}
