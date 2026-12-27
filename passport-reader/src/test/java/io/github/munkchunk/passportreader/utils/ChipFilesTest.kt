package io.github.munkchunk.passportreader.utils

import net.sf.scuba.data.Gender
import net.sf.scuba.smartcards.CardService
import net.sf.scuba.smartcards.CommandAPDU
import net.sf.scuba.smartcards.ResponseAPDU
import org.jmrtd.PassportService
import org.jmrtd.lds.icao.DG2File
import org.jmrtd.lds.iso19794.FaceImageInfo
import org.jmrtd.lds.iso19794.FaceInfo
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.IOException

/**
 * A chip declares each file's length in its first bytes, and JMRTD allocates
 * a buffer of that length before any of the file arrives. A length over the
 * library's limit must fail the read as an IOException before that, and one
 * no heap can hold must never crash the host app with an OutOfMemoryError.
 */
class ChipFilesTest {

    /**
     * Answers SELECT with success and every READ BINARY from [file],
     * unauthenticated. With [laterHeader], every read of the first bytes after
     * the first is answered from it instead: a chip telling the length check
     * one thing and the reader another. With [appletFile], every read after
     * the passport application is selected is answered from it: the master
     * file and the application reuse file numbers.
     */
    private class FakeChip(
        private val file: ByteArray,
        private val laterHeader: ByteArray? = null,
        private val appletFile: ByteArray? = null,
    ) : CardService() {
        private var inApplet = false

        /** The READ BINARY commands answered, as (offset, length asked for). */
        val reads = mutableListOf<Pair<Int, Int>>()

        override fun open() = Unit
        override fun isOpen() = true
        override fun getATR() = ByteArray(0)
        override fun close() = Unit
        override fun isConnectionLost(e: Exception?) = false

        override fun transmit(command: CommandAPDU): ResponseAPDU = when (command.ins) {
            INS_SELECT -> {
                if (command.p1 == SELECT_BY_NAME) inApplet = true
                ResponseAPDU(OK)
            }
            INS_READ_BINARY -> {
                val file = if (inApplet && appletFile != null) appletFile else file
                val offset = (command.p1 and 0x7F shl 8) or command.p2
                reads += offset to command.ne
                val headerReads = reads.count { it.first == 0 }
                if (offset == 0 && laterHeader != null && headerReads > 1) {
                    ResponseAPDU(laterHeader + OK)
                } else if (offset >= file.size) {
                    ResponseAPDU(WRONG_OFFSET)
                } else {
                    val length = command.ne.coerceAtMost(file.size - offset)
                    ResponseAPDU(file.copyOfRange(offset, offset + length) + OK)
                }
            }
            else -> ResponseAPDU(byteArrayOf(0x6D, 0x00))
        }
    }

    private fun service(file: ByteArray) = PassportService(FakeChip(file), 256, 223, 223, false, false)

    @Test
    fun `JMRTD alone opens a file over the limit`() {
        // The canary for why ChipFiles exists: JMRTD refuses only what its
        // READ BINARY cannot reach, 16 MiB, and allocates anything less up
        // front. If its limit falls to ours, the sender can be reconsidered.
        val file = DG2_TAG + lengthOf(ChipFiles.MAX_FILE_BYTES + 1) + ByteArray(64)
        val input = service(file).getInputStream(PassportService.EF_DG2, 223)
        assertTrue(input.length > ChipFiles.MAX_FILE_BYTES)
    }

    @Test
    fun `a declared length of two gigabytes is an IOException`() {
        assertThrows(IOException::class.java) {
            ChipFiles.read(service(HUGE_DG2), PassportService.EF_DG2, 223, "EF.DG2") { it.read() }
        }
    }

    /**
     * The same, one level down: a DG2 of ordinary length whose face record
     * claims about two gigabytes. JMRTD reads the record's image while
     * parsing DG2, inside the read.
     */
    @Test
    fun `a face record claiming two gigabytes is an IOException`() {
        assertThrows(IOException::class.java) {
            ChipFiles.read(service(dg2WithHugeFaceRecord()), PassportService.EF_DG2, 223, "EF.DG2") { DG2File(it) }
        }
    }

    @Test
    fun `a DG2 of ordinary size still parses`() {
        val dg2 = ChipFiles.read(service(dg2()), PassportService.EF_DG2, 223, "EF.DG2") { DG2File(it) }
        assertEquals(IMAGE.size, dg2.faceInfos.single().faceImageInfos.single().imageLength)
    }

    /** An ISO/IEC 19794-5 DG2 holding one face whose image is [IMAGE]. */
    private fun dg2(): ByteArray {
        val face = FaceImageInfo(
            Gender.UNSPECIFIED, FaceImageInfo.EyeColor.UNSPECIFIED, 0, FaceImageInfo.HAIR_COLOR_UNSPECIFIED, 0,
            intArrayOf(0, 0, 0), intArrayOf(0, 0, 0), FaceImageInfo.FACE_IMAGE_TYPE_FULL_FRONTAL,
            FaceImageInfo.IMAGE_COLOR_SPACE_UNSPECIFIED, FaceImageInfo.SOURCE_TYPE_STATIC_PHOTO_DIGITAL_CAM,
            0, 0, emptyArray(), 1, 1, ByteArrayInputStream(IMAGE), IMAGE.size, FaceImageInfo.IMAGE_DATA_TYPE_JPEG,
        )
        return DG2File.createISO19794DG2File(listOf(FaceInfo(listOf(face)))).encoded
    }

    /**
     * [dg2] with the face record's length set to 0x7FFFFFF0. The facial record
     * header is "FAC\0", "010\0", a 4-byte length and a 2-byte count (ISO/IEC
     * 19794-5 5.4); the face record's own 4-byte length follows it.
     */
    private fun dg2WithHugeFaceRecord(): ByteArray {
        val bytes = dg2()
        val fac = "FAC".toByteArray() + 0 + "010".toByteArray() + 0
        val at = (0..bytes.size - fac.size).first { i -> fac.indices.all { bytes[i + it] == fac[it] } } + 14
        byteArrayOf(0x7F, 0xFF.toByte(), 0xFF.toByte(), 0xF0.toByte()).copyInto(bytes, at)
        return bytes
    }

    @Test
    fun `a file declaring more than the cap is refused from its first bytes`() {
        val chip = FakeChip(DG2_TAG + lengthOf(ChipFiles.MAX_FILE_BYTES + 1) + ByteArray(64))
        val service = PassportService(chip, 256, 223, 223, false, false)
        val error = assertThrows(IOException::class.java) {
            ChipFiles.read(service, PassportService.EF_DG2, 223, "EF.DG2") { it.readBytes() }
        }
        assertEquals("EF.DG2 declares 1048577 bytes, over the 1048576-byte limit", error.message)
        // Only the header was asked for: nothing of the declared length was fetched.
        assertEquals(listOf(0 to 8), chip.reads)
    }

    @Test
    fun `a file declaring exactly the cap passes the limit`() {
        // The fake chip cannot serve a whole MiB (offsets past 32 KB need
        // READ BINARY's odd instruction), so the read fails further in; what
        // matters is that the limit let it past the header.
        val chip = FakeChip(DG2_TAG + lengthOf(ChipFiles.MAX_FILE_BYTES) + ByteArray(64))
        val service = PassportService(chip, 256, 223, 223, false, false)
        val error = assertThrows(Exception::class.java) {
            ChipFiles.bytes(service, PassportService.EF_DG2, 223, "EF.DG2")
        }
        assertFalse(error.message.orEmpty().contains("limit"))
        assertTrue(chip.reads.any { it.first > 0 })
    }

    @Test
    fun `a file over the cap in the passport application is refused`() {
        // EF.SOd and the data groups are read in the application, through
        // the session's other file system.
        val chip = FakeChip(DG1, appletFile = DG2_TAG + lengthOf(ChipFiles.MAX_FILE_BYTES + 1) + ByteArray(64))
        val service = PassportService(chip, 256, 223, 223, false, false)
        service.sendSelectApplet(false)
        val error = assertThrows(IOException::class.java) {
            ChipFiles.bytes(service, PassportService.EF_DG2, 223, "EF.DG2")
        }
        assertEquals("EF.DG2 declares 1048577 bytes, over the 1048576-byte limit", error.message)
        assertEquals(listOf(0 to 8), chip.reads)
    }

    @Test
    fun `a refused file is refused again, not served from the session's files`() {
        val chip = FakeChip(DG2_TAG + lengthOf(ChipFiles.MAX_FILE_BYTES + 1) + ByteArray(64))
        val service = PassportService(chip, 256, 223, 223, false, false)
        repeat(2) {
            assertThrows(IOException::class.java) { ChipFiles.bytes(service, PassportService.EF_DG2, 223, "EF.DG2") }
        }
        assertEquals(listOf(0 to 8, 0 to 8), chip.reads)
    }

    /**
     * The canary for the reflection: if a JMRTD upgrade renames or moves the
     * file systems or their sender, this fails rather than every read.
     */
    @Test
    fun `both of a session's file systems check lengths`() {
        val service = service(DG1)
        ChipFiles.checkLengths(service)
        assertTrue(ChipFiles.checksLengths(service))
    }

    @Test
    fun `the master file and the application keep their files apart`() {
        // EF.CardAccess and EF.CVCA share file number 011C, one in each.
        val cardAccess = byteArrayOf(0x31, 0x07, 0x30, 0x05, 0x06, 0x01, 0x01, 0x02, 0x01)
        // EF.CVCA is 36 bytes, a CAR padded with zeros (BSI TR-03110-3 A.1.1.3).
        val cvca = byteArrayOf(0x42, 0x07, 0x41, 0x42, 0x43, 0x44, 0x45, 0x46, 0x47) + ByteArray(27)
        val service = PassportService(FakeChip(cardAccess, appletFile = cvca), 256, 223, 223, false, false)
        val fromMasterFile = ChipFiles.bytes(service, PassportService.EF_CARD_ACCESS, 223, "EF.CardAccess")
        service.sendSelectApplet(false)
        val fromApplication = ChipFiles.bytes(service, PassportService.EF_CVCA, 223, "EF.CVCA")
        assertArrayEquals(cardAccess, fromMasterFile)
        assertArrayEquals(cvca, fromApplication)
    }

    /**
     * The image gate compares an image's bytes with the bytes Passive
     * Authentication hashed, so it does not rely on this; but the session's
     * reads do, for speed and for reading the same document twice. A file of
     * several blocks, read twice: the second read sends no READ BINARY at all.
     */
    @Test
    fun `a file is read from the chip once per session`() {
        val file = DG2_TAG + lengthOf(600) + ByteArray(600) { it.toByte() }
        val chip = FakeChip(file)
        val service = PassportService(chip, 256, 223, 223, false, false)
        assertArrayEquals(file, ChipFiles.bytes(service, PassportService.EF_DG2, 223, "EF.DG2"))
        val firstRead = chip.reads.toList()
        assertTrue("several blocks", firstRead.size > 2)

        assertArrayEquals(file, ChipFiles.bytes(service, PassportService.EF_DG2, 223, "EF.DG2"))
        assertEquals(firstRead, chip.reads)
    }

    @Test
    fun `an ordinary file reads as it is`() {
        val read = ChipFiles.read(service(DG1), PassportService.EF_DG1, 223, "EF.DG1") { it.readBytes() }
        assertArrayEquals(DG1, read)
    }

    private companion object {
        const val INS_SELECT = 0xA4
        const val INS_READ_BINARY = 0xB0
        const val SELECT_BY_NAME = 0x04
        val OK = byteArrayOf(0x90.toByte(), 0x00)

        /** ISO 7816-4: wrong parameters P1-P2, as a chip answers a read past the end of a file. */
        val WRONG_OFFSET = byteArrayOf(0x6B, 0x00)
        val IMAGE = byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8)
        val DG2_TAG = byteArrayOf(0x75)

        /** A DG1 of nine bytes, long enough that its first eight are only its header and part of its value. */
        val DG1 = byteArrayOf(0x61, 0x07, 0x5F, 0x1F, 0x04, 0x41, 0x42, 0x43, 0x44)

        /** A BER length of [n] in its three-byte long form. */
        fun lengthOf(n: Int) = byteArrayOf(0x83.toByte(), (n shr 16).toByte(), (n shr 8).toByte(), n.toByte())

        /** DG2's tag, then a four-byte length of 0x7FFFFFF0, then a little content. */
        val HUGE_DG2 = byteArrayOf(0x75, 0x84.toByte(), 0x7F, 0xFF.toByte(), 0xFF.toByte(), 0xF0.toByte()) +
            ByteArray(16)
    }
}
