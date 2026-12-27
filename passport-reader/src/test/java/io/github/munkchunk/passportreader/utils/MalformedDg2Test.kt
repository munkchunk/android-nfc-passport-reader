package io.github.munkchunk.passportreader.utils

import org.jmrtd.lds.icao.DG2File
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.DataInputStream
import java.io.IOException
import java.nio.ByteBuffer

/**
 * DG2 is parsed before Passive Authentication has said whose it is, so a
 * forged one must end in an error, never in a read that does not return.
 * JMRTD parses the file; each of these runs off the end of the data at a
 * place where a parser that skips bytes without checking for the end would
 * loop for ever.
 */
class MalformedDg2Test {

    private fun parse(dg2: ByteArray) = ChipFiles.parse(dg2, "EF.DG2") { DG2File(it) }

    private fun assertRefused(dg2: ByteArray) {
        assertThrows(IOException::class.java) { parse(dg2) }
    }

    /** The others differ from this one only in what they get wrong. */
    @Test(timeout = TIMEOUT_MS)
    fun `the well-formed file these are made from parses`() {
        val image = parse(dg2(HEADER + tlv(0x5F2E, faceRecord(points = 0)))).faceInfos.single().faceImageInfos.single()
        val bytes = ByteArray(image.imageLength).also { DataInputStream(image.imageInputStream).readFully(it) }

        assertArrayEquals(IMAGE, bytes)
        assertEquals(0, image.featurePoints.size)
    }

    @Test(timeout = TIMEOUT_MS)
    fun `a face declaring more feature points than it holds is refused`() {
        assertRefused(dg2(HEADER + tlv(0x5F2E, faceRecord(points = 3))))
        assertRefused(dg2(HEADER + tlv(0x5F2E, faceRecord(points = 0xFFFF))))
    }

    @Test(timeout = TIMEOUT_MS)
    fun `the same face in the constructed data block is refused`() {
        assertRefused(dg2(HEADER + tlv(0x7F2E, faceRecord(points = 3))))
    }

    /** A statically protected template, `7D`, with a checksum or signature longer than the file. */
    @Test(timeout = TIMEOUT_MS)
    fun `a protected template whose checksum or signature runs past the end is refused`() {
        for (tag in listOf(0x8E, 0x9E)) {
            assertRefused(dg2(tlv(0x7D, byteArrayOf(tag.toByte(), 100))))
        }
    }

    /** The plain values in a protected template, `81`, are parsed from a stream of JMRTD's own. */
    @Test(timeout = TIMEOUT_MS)
    fun `the same face inside a protected template is refused`() {
        val block = tlv(0x5F2E, faceRecord(points = 3))
        assertRefused(dg2(tlv(0x7D, tlv(0x81, HEADER) + tlv(0x81, block))))
    }

    /** One biometric information template holding [content]. */
    private fun dg2(content: ByteArray) =
        tlv(0x75, tlv(0x7F61, byteArrayOf(0x02, 0x01, 0x01) + tlv(0x7F60, content)))

    /** An ISO/IEC 19794-5 record of one face that says it has [points] feature points, and has none. */
    private fun faceRecord(points: Int): ByteArray {
        val length = FACE_HEADER_LENGTH + IMAGE.size
        val face = ByteBuffer.allocate(length).putInt(length).putShort(points.toShort())
        face.position(FACE_HEADER_LENGTH)
        face.put(IMAGE)
        return ByteBuffer.allocate(RECORD_HEADER_LENGTH + length)
            .put("FAC\u0000010\u0000".toByteArray())
            .putInt(RECORD_HEADER_LENGTH + length)
            .putShort(1)
            .put(face.array())
            .array()
    }

    private companion object {
        /** Parsing takes milliseconds; this only tells an answer from none. */
        const val TIMEOUT_MS = 10_000L

        const val RECORD_HEADER_LENGTH = 14

        /** The facial information block, 20 bytes, and the image information block, 12. */
        const val FACE_HEADER_LENGTH = 32

        /** Eleven bytes, so reading points from them ends part way through one. */
        val IMAGE = ByteArray(11) { it.toByte() }

        /** A biometric header template: a face, in ISO/IEC 19794-5. */
        val HEADER = tlv(
            0xA1,
            tlv(0x81, byteArrayOf(0x02)) + tlv(0x87, byteArrayOf(1, 1)) + tlv(0x88, byteArrayOf(0, 8)),
        )

        /** A BER-TLV element of up to 127 bytes. */
        fun tlv(tag: Int, value: ByteArray): ByteArray {
            require(value.size < 0x80)
            val firstByte = if (tag > 0xFF) byteArrayOf((tag shr 8).toByte()) else ByteArray(0)
            return firstByte + tag.toByte() + value.size.toByte() + value
        }
    }
}
