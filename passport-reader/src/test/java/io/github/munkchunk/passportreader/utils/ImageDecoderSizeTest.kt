package io.github.munkchunk.passportreader.utils

import android.graphics.Bitmap
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream
import java.io.IOException

/**
 * An image's header states its size, and a decoder allocates the bitmap from
 * it. A header claiming a huge picture must be refused from the header alone,
 * before any decoder allocates. JPEG 2000 is covered on a device by
 * Jpeg2000DecoderTest, since OpenJPEG is native.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ImageDecoderSizeTest {

    @Test
    fun `a JPEG whose header claims too many pixels is refused`() {
        val error = assertThrows(ImageTooLargeException::class.java) {
            ImageDecoder.decodeBySignature(jpegClaiming(20_000, 20_000))
        }
        assertEquals("Image is 20000x20000, over the decoding limit", error.message)
    }

    @Test
    fun `an ordinary JPEG still decodes`() {
        val decoded = ImageDecoder.decodeBySignature(encoded(4, 3, Bitmap.CompressFormat.JPEG))
        assertEquals(4, decoded.width)
        assertEquals(3, decoded.height)
    }

    /** Android could decode it, but no passport field holds one. */
    @Test
    fun `an ordinary PNG is refused`() {
        assertThrows(IOException::class.java) {
            ImageDecoder.decodeBySignature(encoded(4, 3, Bitmap.CompressFormat.PNG))
        }
    }

    companion object {
        fun encoded(width: Int, height: Int, format: Bitmap.CompressFormat): ByteArray {
            val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            return ByteArrayOutputStream().also { bitmap.compress(format, 90, it) }.toByteArray()
        }

        /**
         * A small JPEG whose frame header (SOF0, ISO/IEC 10918-1 B.2.2) is
         * changed to claim [width] x [height]. Only the header is needed to
         * refuse it.
         */
        fun jpegClaiming(width: Int, height: Int): ByteArray {
            val jpeg = encoded(4, 3, Bitmap.CompressFormat.JPEG)
            val frame = (0 until jpeg.size - 1).first { jpeg[it] == 0xFF.toByte() && jpeg[it + 1] == 0xC0.toByte() }
            // The marker (2 bytes), Lf (2), P (1), then Y and X, 16 bits each.
            for ((at, value) in listOf(frame + 5 to height, frame + 7 to width)) {
                jpeg[at] = (value shr 8).toByte()
                jpeg[at + 1] = value.toByte()
            }
            return jpeg
        }
    }
}
