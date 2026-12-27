package io.github.munkchunk.passportreader.utils

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import com.gemalto.jp2.JP2Decoder
import org.jmrtd.lds.ImageInfo
import org.jnbis.internal.WsqDecoder
import java.io.DataInputStream
import java.io.IOException

/**
 * Turns the images a chip holds into bitmaps.
 *
 * A picture - face, portrait, signature, document scan - is JPEG or JPEG 2000,
 * the only formats ICAO 9303-10 stores one in, and its first bytes say which
 * ([decodeBySignature]). A record's label is not used: DG5, DG7, DG11 and DG12
 * have none, and one in DG2 that is wrong should not cost the face. Anything
 * else is refused before a decoder sees it, so a hostile chip has two formats
 * to aim at rather than every one Android reads.
 *
 * A fingerprint (DG3) may also be WSQ or PNG, and is decoded by the MIME type
 * its record gives ([decode]). A type nothing here decodes, such as PGM, fails
 * as an IOException.
 *
 * A picture's dimensions come from the chip, so they are read from its header
 * and held to [MAX_PIXELS] before a decoder allocates the bitmap. Anything
 * over the limit fails as an [ImageTooLargeException], an IOException. An
 * image's bytes are already in memory by the time they reach here: JMRTD
 * reads each record's image while parsing its data group, inside
 * [ChipFiles.read].
 */
internal object ImageDecoder {

    /** Exactly [ImageInfo.getImageLength] bytes of [image]; an IOException when it holds fewer. */
    fun bytes(image: ImageInfo): ByteArray =
        ByteArray(image.imageLength).also { DataInputStream(image.imageInputStream).readFully(it) }

    /**
     * Decodes the bytes of [image] as [mimeType]; for fingerprints only.
     *
     * @throws IOException when there is no MIME type, the image is short or
     *   too large, or it does not decode.
     */
    fun decode(image: ImageInfo, mimeType: String?): Bitmap {
        if (mimeType == null) throw IOException("Image has no MIME type")
        return decode(bytes(image), mimeType)
    }

    /** Decodes [bytes] as [mimeType]; see [decode]. */
    fun decode(bytes: ByteArray, mimeType: String): Bitmap = when (mimeType.lowercase()) {
        // OpenJPEG via jp2-android. Measured against JMRTD's JJ2000 decoder:
        // same dimensions, materially more accurate, and an order of
        // magnitude faster. See Jpeg2000DecoderTest.
        JPEG_2000, JPEG_2000_ALTERNATIVE -> jpeg2000(bytes)
        WSQ -> wsq(bytes)
        else -> platform(bytes, mimeType)
    }

    /**
     * Refuses a picture of more than [MAX_PIXELS], or with no size, before
     * anything allocates its bitmap.
     */
    fun requireDecodableSize(width: Int, height: Int) {
        if (width <= 0 || height <= 0 || width.toLong() * height > MAX_PIXELS) {
            throw ImageTooLargeException("Image is ${width}x$height, over the decoding limit")
        }
    }

    private fun jpeg2000(bytes: ByteArray): Bitmap {
        val decoder = JP2Decoder(bytes)
        val header = decoder.readHeader() ?: throw IOException("JPEG 2000 header did not decode")
        requireDecodableSize(header.width, header.height)
        return decoder.decode() ?: throw IOException("JPEG 2000 image did not decode")
    }

    private fun platform(bytes: ByteArray, mimeType: String): Bitmap {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) throw IOException("$mimeType image did not decode")
        requireDecodableSize(bounds.outWidth, bounds.outHeight)
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
            ?: throw IOException("$mimeType image did not decode")
    }

    /**
     * Decodes a picture by its signature: JPEG 2000, as a JP2 container or a
     * bare codestream, goes to OpenJPEG, which [BitmapFactory] cannot decode,
     * and JPEG to the platform.
     *
     * @throws IOException when it is neither, is too large, or does not decode.
     */
    fun decodeBySignature(bytes: ByteArray): Bitmap = when (sniffedMimeType(bytes)) {
        JPEG_2000 -> jpeg2000(bytes)
        JPEG -> platform(bytes, JPEG)
        else -> throw IOException("Image is neither JPEG nor JPEG 2000")
    }

    /** [JPEG_2000] or [JPEG], as the first of [bytes] show; null when they show neither. */
    internal fun sniffedMimeType(bytes: ByteArray): String? = when {
        bytes.startsWith(JP2_SIGNATURE) || bytes.startsWith(J2K_SIGNATURE) -> JPEG_2000
        bytes.startsWith(JPEG_SIGNATURE) -> JPEG
        else -> null
    }

    private fun ByteArray.startsWith(prefix: ByteArray): Boolean =
        size >= prefix.size && prefix.indices.all { this[it] == prefix[it] }

    /**
     * WSQ decodes to 8-bit grey, one byte a pixel; Android wants colour, four.
     * JNBIS reads the dimensions privately and allocates its working arrays
     * before anything here can check them, so a large WSQ header costs memory
     * before it is refused, and only a size no heap can hold is caught, as
     * OutOfMemoryError. The colour bitmap is held to the limit before it is
     * made. WSQ appears only in DG3, which is read only after Terminal
     * Authentication.
     */
    private fun wsq(bytes: ByteArray): Bitmap {
        val grey = try {
            WsqDecoder().decode(bytes)
        } catch (e: OutOfMemoryError) {
            throw ImageTooLargeException("WSQ image is too large to decode", e)
        }
        requireDecodableSize(grey.width, grey.height)
        val colours = IntArray(grey.pixels.size) { i ->
            val level = grey.pixels[i].toUByte().toInt()
            Color.rgb(level, level, level)
        }
        return Bitmap.createBitmap(colours, grey.width, grey.height, Bitmap.Config.ARGB_8888)
    }

    /**
     * The most pixels an image may have: 8 Mi, 32 MiB as an ARGB bitmap. The
     * largest image a passport plausibly holds is a document scan in DG12; a
     * 600 dpi scan of a 125 x 88 mm TD3 data page is about 6.1 million.
     */
    const val MAX_PIXELS = 8 * 1024 * 1024

    private const val JPEG_2000 = "image/jp2"
    private const val JPEG_2000_ALTERNATIVE = "image/jpeg2000"
    private const val WSQ = "image/x-wsq"

    private const val JPEG = "image/jpeg"

    /** A JPEG's SOI marker and the start of the next, ISO/IEC 10918-1 Annex B. */
    @Suppress("MagicNumber") // the marker bytes are the spec
    private val JPEG_SIGNATURE = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte())

    /** The JP2 signature box, ISO/IEC 15444-1 Annex I.5.1. */
    @Suppress("MagicNumber") // the signature bytes are the spec
    private val JP2_SIGNATURE = byteArrayOf(
        0x00, 0x00, 0x00, 0x0C, 0x6A, 0x50, 0x20, 0x20, 0x0D, 0x0A, 0x87.toByte(), 0x0A
    )

    /** A bare JPEG 2000 codestream: SOC then SIZ, ISO/IEC 15444-1 Annex A. */
    @Suppress("MagicNumber") // the marker bytes are the spec
    private val J2K_SIGNATURE = byteArrayOf(0xFF.toByte(), 0x4F, 0xFF.toByte(), 0x51)
}

/** An image whose header states more pixels than [ImageDecoder.MAX_PIXELS]. */
internal class ImageTooLargeException(message: String, cause: Throwable? = null) : IOException(message, cause)
