package io.github.munkchunk.passportreader.mrz

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Check digits written here were computed by a script. */
class MrzParserTest {

    /** A TD3 second line: `L898902C<` checks to 3, 740812 to 2 and 120415 to 9. */
    private val line = "L898902C<3UTO7408122F1204159ZE184226B<<<<<1"
    private val key = MrzKey("L898902C", "740812", "120415")

    /** ICAO 9303-3 Appendix A Example 3, and the ICAO 9303-4 specimen. */
    @Test
    fun `reads the specification's lines`() {
        assertEquals(
            MrzKey("HA672242", "580225", "960108"),
            MrzParser.key("HA672242<6YTO5802254M9601086<<<<<<<<<<<<<<08")
        )
        assertEquals(
            MrzKey("L898902C3", "740812", "340415"),
            MrzParser.key("L898902C36UTO7408122F3404159ZE184226B<<<<<16")
        )
    }

    @Test
    fun `finds the MRZ among other text on the page`() {
        val page = """
            PASSPORT  UNITED KINGDOM
            Surname  ERIKSSON
            P<UTOERIKSSON<<ANNA<MARIA<<<<<<<<<<<<<<<<<<<
            $line
        """.trimIndent()
        assertEquals(key, MrzParser.key(page))
    }

    @Test
    fun `ignores spaces, line breaks and case`() {
        assertEquals(key, MrzParser.key("l898 902c<3 UTO\n7408122F\t1204159ZE184226B<<<<<1"))
    }

    @Test
    fun `needs no more of the line than its first 28 characters`() {
        assertEquals(key, MrzParser.key(line.take(28)))
        assertNull(MrzParser.key(line.take(27)))
    }

    /**
     * The text before the MRZ has the MRZ's shape and ends inside it, so a scan
     * that went on after each candidate would never try the real one.
     */
    @Test
    fun `finds the MRZ after a near miss that overlaps it`() {
        assertEquals(key, MrzParser.key("7JBJ<UAQGT7RYMZ8GO9ID<$line"))
    }

    @Test
    fun `the check digit resolves a zero misread as the letter O`() {
        assertEquals(key, MrzParser.key(line.replaceFirst("L898902C", "L8989O2C")))
    }

    @Test
    fun `lookalikes in the dates are read as digits`() {
        // 740812 read as 74O8I2.
        assertEquals(key, MrzParser.key(line.replaceFirst("7408122", "74O8I22")))
    }

    /**
     * `L898902C<` and `<<<8902C<` both check to 3, so only the number's shape
     * stops the wrong key reaching the chip.
     */
    @Test
    fun `refuses a document number clipped into leading filler`() {
        assertEquals(mrzCheckDigit("L898902C<"), mrzCheckDigit("<<<8902C<"))
        assertNull(MrzParser.key(line.replaceFirst("L898902C<3", "<<<8902C<3")))
    }

    /** ICAO 9303-4 writes a space in the printed number as filler. */
    @Test
    fun `reads filler inside a document number`() {
        assertEquals(
            MrzKey("AB<12345", "740812", "120415"),
            MrzParser.key(line.replaceFirst("L898902C<3", "AB<12345<2"))
        )
    }

    @Test
    fun `reads a short document number padded on the right`() {
        assertEquals("AB2134", MrzParser.key(line.replaceFirst("L898902C<3", "AB2134<<<5"))?.documentNumber)
    }

    @Test
    fun `refuses a line that does not check`() {
        val changes = listOf(
            "L898902C<3" to "L898902C<4", // document check digit
            "7408122" to "7408123", // birth check digit
            "1204159" to "1204158", // expiry check digit
            "7408122" to "7419120", // month 19, check digit 0 to match
            "7408122" to "7408328", // day 32, check digit 8 to match
            "1204159" to "1204001", // expiry day 00, check digit 1 to match
            "2F1204" to "2X1204", // a sex code TD3 does not have
            "UTO" to "U1O", // a digit in the nationality
        )
        for ((from, to) in changes) assertNull("$from to $to", MrzParser.key(line.replaceFirst(from, to)))
    }

    /** `<` and `0` both count 0, so the check digit cannot tell these apart. */
    @Test
    fun `refuses a date of birth with an unknown part`() {
        assertEquals(mrzCheckDigit("740800"), mrzCheckDigit("7408<<"))
        for (birth in listOf("7408<<", "74<<12", "<<0812", "740800", "740012", "740000")) {
            assertNull(birth, MrzParser.key(lineWithBirth(birth)))
        }
    }

    @Test
    fun `reads a birth year of 00`() {
        assertEquals("000812", MrzParser.key(lineWithBirth("000812"))?.dateOfBirth)
    }

    private fun lineWithBirth(birth: String): String =
        line.replaceFirst("7408122", birth + mrzCheckDigit(birth))

    /**
     * With six `O`s and check digit 4 the first reading that fits is
     * `0OOOOOC`. With seven and check digit 6 `O00OOOOC` would fit, but seven
     * is past the limit.
     */
    @Test
    fun `resolves six ambiguous characters but not seven`() {
        assertEquals("0OOOOOC", MrzParser.key(line.replaceFirst("L898902C<3", "OOOOOOC<<4"))?.documentNumber)
        assertNull(MrzParser.key(line.replaceFirst("L898902C<3", "OOOOOOOC<6")))
    }

    @Test
    fun `finds nothing in text with no MRZ`() {
        assertNull(MrzParser.key("PASSPORT UNITED KINGDOM ERIKSSON ANNA MARIA"))
        assertNull(MrzParser.key(""))
        assertNull(MrzParser.key("<".repeat(200)))
    }
}
