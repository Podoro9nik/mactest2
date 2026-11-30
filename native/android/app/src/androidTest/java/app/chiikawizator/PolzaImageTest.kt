package app.chiikawizator

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream

@RunWith(AndroidJUnit4::class)
class PolzaImageTest {
    private fun encoded(bitmap: Bitmap, format: Bitmap.CompressFormat): ByteArray = ByteArrayOutputStream().also { assertTrue(bitmap.compress(format, 100, it)) }.toByteArray()
    @Test fun noisyPhotoBecomesBoundedInlineReference() {
        var seed = 81
        fun channel(): Int { seed = seed xor (seed shl 13); seed = seed xor (seed ushr 17); seed = seed xor (seed shl 5); return seed and 255 }
        val pixels = IntArray(2048 * 2048) { Color.rgb(channel(), channel(), channel()) }
        val source = Bitmap.createBitmap(pixels, 2048, 2048, Bitmap.Config.ARGB_8888)
        val bytes = try { encoded(source, Bitmap.CompressFormat.PNG) } finally { source.recycle() }
        assertTrue(bytes.size > MAX_REFERENCE_IMAGE_BYTES)
        val jpeg = PolzaImages.fromBytes(bytes)
        assertTrue(jpeg.size <= MAX_REFERENCE_IMAGE_BYTES)
        assertEquals(0xff, jpeg[0].toInt() and 255); assertEquals(0xd8, jpeg[1].toInt() and 255)
        val result = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size)
        try { assertTrue(result.width <= 2048); assertEquals(result.width, result.height) } finally { result.recycle() }
    }
    @Test fun transparencyIsWhiteAndExifOrientationIsApplied() {
        val transparent = Bitmap.createBitmap(256, 256, Bitmap.Config.ARGB_8888)
        val jpeg = try { PolzaImages.fromBytes(encoded(transparent, Bitmap.CompressFormat.PNG)) } finally { transparent.recycle() }
        val white = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size)
        try { val pixel = white.getPixel(128, 128); assertTrue(Color.red(pixel) >= 250 && Color.green(pixel) >= 250 && Color.blue(pixel) >= 250) } finally { white.recycle() }
        val landscape = Bitmap.createBitmap(512, 256, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.RED) }
        val original = try { encoded(landscape, Bitmap.CompressFormat.JPEG) } finally { landscape.recycle() }
        val exif = byteArrayOf(69,120,105,102,0,0,73,73,42,0,8,0,0,0,1,0,18,1,3,0,1,0,0,0,6,0,0,0,0,0,0,0)
        val rotated = PolzaImages.fromBytes(byteArrayOf(0xff.toByte(),0xd8.toByte(),0xff.toByte(),0xe1.toByte(),0,34) + exif + original.copyOfRange(2, original.size))
        val portrait = BitmapFactory.decodeByteArray(rotated, 0, rotated.size)
        try { assertEquals(256, portrait.width); assertEquals(512, portrait.height) } finally { portrait.recycle() }
    }
}
