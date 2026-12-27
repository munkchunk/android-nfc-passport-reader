package io.github.munkchunk.passportreader.utils

import org.jmrtd.lds.ImageInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream

/**
 * The ways an image from the chip can fail to decode, each an IOException the
 * read path already catches: a lost face or signature must not fail the read.
 * Decoding itself is covered by BiometricImagesTest (JPEG) and the
 * instrumented Jpeg2000DecoderTest, which decodes through ImageDecoder. WSQ
 * has no test vector here: neither the tests nor either test passport carry
 * a real WSQ fingerprint.
 */
class ImageDecoderTest {

    private class Image(private val bytes: ByteArray, private val claimedLength: Int = bytes.size) : ImageInfo {
        override fun getType() = ImageInfo.TYPE_PORTRAIT
        override fun getMimeType() = "image/jpeg"
        override fun getWidth() = 1
        override fun getHeight() = 1
        override fun getRecordLength() = claimedLength.toLong()
        override fun getImageLength() = claimedLength
        override fun getImageInputStream(): InputStream = ByteArrayInputStream(bytes)
        override fun getEncoded() = bytes
    }

    @Test
    fun `an image without a MIME type is refused`() {
        assertThrows(IOException::class.java) { ImageDecoder.decode(Image(byteArrayOf(1, 2, 3)), null) }
    }

    @Test
    fun `an image shorter than its record claims is refused`() {
        // The record says how many bytes to read; a short stream must not
        // decode a truncated picture as if it were whole.
        assertThrows(IOException::class.java) {
            ImageDecoder.decode(Image(byteArrayOf(1, 2, 3), claimedLength = 10), "image/jpeg")
        }
    }

    @Test
    fun `images up to the pixel limit are allowed`() {
        ImageDecoder.requireDecodableSize(1, 1)
        ImageDecoder.requireDecodableSize(2953, 2079) // a 600 dpi scan of a TD3 data page
        ImageDecoder.requireDecodableSize(ImageDecoder.MAX_PIXELS, 1)
    }

    @Test
    fun `images over the pixel limit, or with no size, are refused`() {
        assertThrows(IOException::class.java) { ImageDecoder.requireDecodableSize(ImageDecoder.MAX_PIXELS + 1, 1) }
        assertThrows(IOException::class.java) { ImageDecoder.requireDecodableSize(20_000, 20_000) }
        // Width x height overflows an Int; the check must not wrap round to small.
        assertThrows(IOException::class.java) { ImageDecoder.requireDecodableSize(65_536, 65_536) }
        assertThrows(IOException::class.java) { ImageDecoder.requireDecodableSize(0, 100) }
        assertThrows(IOException::class.java) { ImageDecoder.requireDecodableSize(100, -1) }
    }

    /**
     * A picture's format is told by its first bytes, whatever label its record
     * has. Missing JPEG 2000 sends it to BitmapFactory, which returns null for
     * it. The decode itself is in Jpeg2000DecoderTest.
     */
    @Test
    fun `a JP2 container is recognised as JPEG 2000`() {
        val jp2 = bytes(0x00, 0x00, 0x00, 0x0C, 0x6A, 0x50, 0x20, 0x20, 0x0D, 0x0A, 0x87, 0x0A, 0x00)
        assertEquals("image/jp2", ImageDecoder.sniffedMimeType(jp2))
    }

    @Test
    fun `a bare JPEG 2000 codestream is recognised as JPEG 2000`() {
        assertEquals("image/jp2", ImageDecoder.sniffedMimeType(bytes(0xFF, 0x4F, 0xFF, 0x51, 0x00)))
    }

    @Test
    fun `JPEG is recognised by its first marker`() {
        assertEquals("image/jpeg", ImageDecoder.sniffedMimeType(bytes(0xFF, 0xD8, 0xFF, 0xE0)))
    }

    /** ICAO 9303-10 stores pictures as JPEG or JPEG 2000 only; no decoder sees anything else. */
    @Test
    fun `any other format, or too few bytes to tell, is refused`() {
        val others = mapOf(
            "PNG" to bytes(0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A),
            "GIF" to "GIF89a".toByteArray(),
            "BMP" to "BM".toByteArray(),
            "WebP" to "RIFF\u0000\u0000\u0000\u0000WEBP".toByteArray(),
            "HEIF" to bytes(0, 0, 0, 0x18) + "ftypheic".toByteArray(),
            "WSQ" to bytes(0xFF, 0xA0, 0xFF, 0xA4),
            "part of a JPEG marker" to bytes(0xFF, 0xD8),
            "part of a codestream marker" to bytes(0xFF, 0x4F),
            "nothing" to ByteArray(0),
        )
        for ((name, image) in others) {
            assertNull(name, ImageDecoder.sniffedMimeType(image))
            assertThrows(name, IOException::class.java) { ImageDecoder.decodeBySignature(image) }
        }
    }

    private fun bytes(vararg values: Int) = ByteArray(values.size) { values[it].toByte() }
}
