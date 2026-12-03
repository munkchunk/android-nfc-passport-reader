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
import java.io.DataOutputStream
import java.util.zip.CRC32
import java.util.zip.DeflaterOutputStream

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
    fun `a PNG whose header claims too many pixels is refused`() {
        val error = assertThrows(ImageTooLargeException::class.java) {
            ImageDecoder.decodeUnlabelled(pngHeader(20_000, 20_000))
        }
        assertEquals("Image is 20000x20000, over the decoding limit", error.message)
    }

    @Test
    fun `an ordinary PNG still decodes`() {
        val bitmap = Bitmap.createBitmap(4, 3, Bitmap.Config.ARGB_8888)
        val png = ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        val decoded = ImageDecoder.decodeUnlabelled(png)
        assertEquals(4, decoded.width)
        assertEquals(3, decoded.height)
    }

    companion object {
        /**
         * A PNG claiming [width] x [height] whose image data is a few bytes: the
         * signature, IHDR (PNG specification 11.2.2), a short IDAT and IEND. Only
         * the header is needed to refuse it.
         */
        fun pngHeader(width: Int, height: Int): ByteArray {
            val ihdr = ByteArrayOutputStream().also { out ->
                DataOutputStream(out).apply {
                    writeInt(width)
                    writeInt(height)
                    writeByte(8) // bit depth
                    writeByte(6) // colour type: RGBA
                    writeByte(0) // compression
                    writeByte(0) // filter
                    writeByte(0) // interlace
                }
            }.toByteArray()
            val idat = ByteArrayOutputStream().also { DeflaterOutputStream(it).use { z -> z.write(ByteArray(16)) } }
            return ByteArrayOutputStream().also { out ->
                DataOutputStream(out).apply {
                    write(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A))
                    chunk("IHDR", ihdr)
                    chunk("IDAT", idat.toByteArray())
                    chunk("IEND", ByteArray(0))
                }
            }.toByteArray()
        }

        private fun DataOutputStream.chunk(type: String, data: ByteArray) {
            val typeAndData = type.toByteArray(Charsets.US_ASCII) + data
            writeInt(data.size)
            write(typeAndData)
            writeInt(CRC32().apply { update(typeAndData) }.value.toInt())
        }
    }
}
