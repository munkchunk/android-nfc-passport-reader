package io.github.munkchunk.passportreader.mapping

import io.github.munkchunk.passportreader.model.Sex
import org.jmrtd.lds.icao.DG1File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.IOException

/** DG1's lines and sex, from files built here around the ICAO 9303 specimens. */
class MrzLinesTest {

    private val td3 = listOf(
        "P<UTOERIKSSON<<ANNA<MARIA<<<<<<<<<<<<<<<<<<<",
        "L898902C36UTO7408122F1204159ZE184226B<<<<<10",
    )
    private val td2 = listOf("I<UTOERIKSSON<<ANNA<MARIA<<<<<<<<<<<", "D231458907UTO7408122F1204159<<<<<<<6")
    private val td1 = listOf(
        "I<UTOD231458907<<<<<<<<<<<<<<<",
        "7408122F1204159UTO<<<<<<<<<<<6",
        "ERIKSSON<<ANNA<MARIA<<<<<<<<<<",
    )

    private fun tlv(tag: Int, value: ByteArray): ByteArray {
        val tagBytes = if (tag > 0xFF) byteArrayOf((tag shr 8).toByte(), tag.toByte()) else byteArrayOf(tag.toByte())
        return tagBytes + byteArrayOf(0x81.toByte(), value.size.toByte()) + value
    }

    private fun dg1(mrz: ByteArray, before: ByteArray = byteArrayOf()) = tlv(0x61, before + tlv(0x5F1F, mrz))
    private fun dg1(lines: List<String>) = dg1(lines.joinToString("").toByteArray(Charsets.ISO_8859_1))

    /** [lines] with the character at [index] of line [line] replaced. */
    private fun List<String>.with(line: Int, index: Int, character: Char) =
        mapIndexed { i, text -> if (i == line) text.replaceRange(index, index + 1, character.toString()) else text }

    @Test
    fun `every format gives its own lines`() {
        for (lines in listOf(td3, td2, td1)) assertEquals(lines, mrzLines(dg1(lines)))
    }

    @Test
    fun `the lines are the chip's bytes, not JMRTD's rebuilding of them`() {
        // A space, a lower-case letter and a byte outside ASCII, each of which JMRTD rewrites.
        val lines = td3.with(0, 13, ' ').with(0, 6, 'r').with(0, 8, '\u00D6')
        val file = dg1(lines)

        assertEquals(lines, mrzLines(file))
        assertEquals(44, mrzLines(file)[0].length)
        val rebuilt = DG1File(ByteArrayInputStream(file)).mrzInfo.toString().split("\n")[0]
        assertNotEquals("JMRTD now keeps the bytes; is mrzLines still needed?", lines[0], rebuilt)
    }

    @Test
    fun `the MRZ is found after other elements, as JMRTD finds it`() {
        val file = dg1(td3.joinToString("").toByteArray(), before = tlv(0x04, byteArrayOf(1, 2, 3)))
        assertEquals("L898902C3", DG1File(ByteArrayInputStream(file)).mrzInfo.documentNumber)
        assertEquals(td3, mrzLines(file))
    }

    @Test
    fun `a file without a whole MRZ is refused`() {
        val mrz = td3.joinToString("").toByteArray()
        val files = mapOf(
            "no bytes" to byteArrayOf(),
            "another group's tag" to tlv(0x75, tlv(0x5F1F, mrz)),
            "no MRZ" to tlv(0x61, tlv(0x04, mrz)),
            "one character short" to dg1(mrz.copyOf(87)),
            "one too many" to dg1(mrz + '<'.code.toByte()),
            "an MRZ of two gigabytes" to
                byteArrayOf(0x61, 0x07, 0x5F, 0x1F, 0x84.toByte(), 0x7F, -1, -1, 0xF0.toByte()),
            "cut off" to dg1(mrz).copyOf(60),
        )
        for ((label, file) in files) assertThrows(label, IOException::class.java) { mrzLines(file) }
    }

    @Test
    fun `the sex is the MRZ's own character, in every format`() {
        val sexes = mapOf(
            'M' to Sex.MALE, 'F' to Sex.FEMALE, '<' to Sex.UNSPECIFIED, 'X' to Sex.UNSPECIFIED, '1' to Sex.UNKNOWN,
        )
        for ((character, sex) in sexes) {
            assertEquals("TD3 $character", sex, mrzSex(td3.with(1, 20, character)))
            assertEquals("TD2 $character", sex, mrzSex(td2.with(1, 20, character)))
            assertEquals("TD1 $character", sex, mrzSex(td1.with(1, 7, character)))
        }
    }
}
