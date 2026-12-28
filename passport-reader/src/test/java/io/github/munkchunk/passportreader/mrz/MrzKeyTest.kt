package io.github.munkchunk.passportreader.mrz

import io.github.munkchunk.passportreader.mapping.mrzKeyOrWrongMrz
import io.github.munkchunk.passportreader.mapping.toBacKey
import io.github.munkchunk.passportreader.model.error.PassportReadException
import io.github.munkchunk.passportreader.mrz.MrzKeyException.DateProblem
import io.github.munkchunk.passportreader.mrz.MrzKeyException.DocumentNumberProblem
import org.jmrtd.PACEKeySpec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.MessageDigest

/** Specification values are from ICAO 9303-11; check digits written here were computed by script. */
class MrzKeyTest {

    /** The two MRZ information strings of ICAO 9303-11 Appendix D.2, one with a twelve-character number. */
    @Test
    fun `Appendix D's documents give its MRZ information, for BAC and PACE`() {
        assertKeyedBy("L898902C<369080619406236", MrzKey("L898902C", "690806", "940623"))
        assertKeyedBy("D23145890734934071279507122", MrzKey("D23145890734", "340712", "950712"))
    }

    @Test
    fun `Appendix D's key seed and Appendix G's PACE password come out`() {
        assertEquals(
            "239ab9cb282daf66231dc5a4df6bfbae",
            MrzKey("L898902C", "690806", "940623").toBacKey().key.toHex()
        )
        val password = PACEKeySpec.createMRZKey(MrzKey("T22000129", "640812", "101031").toBacKey())
        assertEquals("7e2d2a41c74ea0b38cd36f863939bfa8e9032aad", password.key.toHex())
    }

    @Test
    fun `filler inside a number and unknown parts of a date of birth reach the key`() {
        assertKeyedBy("AB<12345<2" + "7408122" + "1204159", MrzKey("AB<12345", "740812", "120415"))
        assertKeyedBy("L898902C<3" + "7408<<7" + "1204159", MrzKey("L898902C", "7408<<", "120415"))
        assertKeyedBy("L898902C<3" + "<<<<<<0" + "1204159", MrzKey("L898902C", "<<<<<<", "120415"))
        assertKeyedBy("L898902C<3" + "7400001" + "1204159", MrzKey("L898902C", "740000", "120415"))
    }

    @Test
    fun `trailing filler is dropped from the number`() {
        val padded = MrzKey("L898902C<", "740812", "120415")
        assertEquals("L898902C", padded.documentNumber)
        assertEquals(MrzKey("L898902C", "740812", "120415"), padded)
        assertEquals(MrzKey("L898902C", "740812", "120415").hashCode(), padded.hashCode())
        assertNotEquals(MrzKey("L898902C", "740813", "120415"), padded)
        // Its length is judged without the filler.
        assertNull(MrzKey.documentNumberProblem(LONGEST_NUMBER + "<<<"))
    }

    @Test
    fun `a bad document number is refused with its reason`() {
        val refused = mapOf(
            "" to DocumentNumberProblem.EMPTY,
            "<<<" to DocumentNumberProblem.EMPTY,
            "l898902c" to DocumentNumberProblem.INVALID_CHARACTER,
            "L898 02C" to DocumentNumberProblem.INVALID_CHARACTER,
            "L89890２C" to DocumentNumberProblem.INVALID_CHARACTER,
            "<<<8902C" to DocumentNumberProblem.LEADING_FILLER,
            "<L898902C" to DocumentNumberProblem.LEADING_FILLER,
            LONGEST_NUMBER + "W" to DocumentNumberProblem.TOO_LONG,
        )
        for ((number, problem) in refused) {
            assertEquals(number, problem, MrzKey.documentNumberProblem(number))
            val thrown = assertThrows(number, MrzKeyException.DocumentNumber::class.java) {
                MrzKey(number, "740812", "120415")
            }
            assertEquals(number, problem, thrown.problem)
        }
        for (number in listOf("L898902C3", "AB<12345", "A", LONGEST_NUMBER)) {
            assertNull(number, MrzKey.documentNumberProblem(number))
        }
    }

    @Test
    fun `a bad date is refused with its reason, in either field`() {
        val refused = mapOf(
            "" to DateProblem.WRONG_LENGTH,
            "74081" to DateProblem.WRONG_LENGTH,
            "7408122" to DateProblem.WRONG_LENGTH,
            "74O812" to DateProblem.NOT_DIGITS,
            "74-812" to DateProblem.NOT_DIGITS,
            "7408１2" to DateProblem.NOT_DIGITS,
            "7408<2" to DateProblem.NOT_DIGITS,
            "740<<2" to DateProblem.NOT_DIGITS,
            "741312" to DateProblem.MONTH_OUT_OF_RANGE,
            "740832" to DateProblem.DAY_OUT_OF_RANGE,
        )
        for ((date, problem) in refused) {
            assertEquals(date, problem, MrzKey.dateOfBirthProblem(date))
            assertEquals(date, problem, MrzKey.dateOfExpiryProblem(date))
            val birth = assertThrows(date, MrzKeyException.DateOfBirth::class.java) {
                MrzKey("L898902C", date, "120415")
            }
            assertEquals(date, problem, birth.problem)
            val expiry = assertThrows(date, MrzKeyException.DateOfExpiry::class.java) {
                MrzKey("L898902C", "740812", date)
            }
            assertEquals(date, problem, expiry.problem)
        }
    }

    /** ICAO 9303-3 §4.8 writes an unknown year, month or day of birth as filler, and says so of no other date. */
    @Test
    fun `only a date of birth can have unknown parts`() {
        for (date in listOf("<<<<<<", "74<<<<", "7408<<", "<<0812", "74<<12")) {
            assertNull(date, MrzKey.dateOfBirthProblem(date))
            assertEquals(date, DateProblem.NOT_DIGITS, MrzKey.dateOfExpiryProblem(date))
        }
        assertEquals(DateProblem.MONTH_OUT_OF_RANGE, MrzKey.dateOfBirthProblem("<<13<<"))
        assertEquals(DateProblem.DAY_OUT_OF_RANGE, MrzKey.dateOfBirthProblem("<<<<32"))
    }

    @Test
    fun `a month or day of zeros is accepted in a date of birth and not in a date of expiry`() {
        val zeros = mapOf(
            "740000" to DateProblem.MONTH_OUT_OF_RANGE,
            "740012" to DateProblem.MONTH_OUT_OF_RANGE,
            "740800" to DateProblem.DAY_OUT_OF_RANGE,
        )
        for ((date, problem) in zeros) {
            assertNull(date, MrzKey.dateOfBirthProblem(date))
            assertEquals(date, problem, MrzKey.dateOfExpiryProblem(date))
        }
        assertEquals(DateProblem.DAY_OUT_OF_RANGE, MrzKey.dateOfBirthProblem("740032"))
        // A year of 00 is an ordinary year in both.
        assertNull(MrzKey.dateOfBirthProblem("000229"))
        assertNull(MrzKey.dateOfExpiryProblem("000229"))
    }

    @Test
    fun `a key never prints its fields`() {
        assertEquals("<MRZ key>", MrzKey("L898902C", "740812", "120415").toString())
    }

    @Test
    fun `three strings make a key, or a wrong MRZ that says which field but not its value`() {
        assertEquals(MrzKey("L898902C", "740812", "120415"), mrzKeyOrWrongMrz("L898902C<", "740812", "120415"))

        val refused = listOf(
            Triple("L898/02C3", "740812", "120415") to "Document number",
            Triple("L898902C3", "74/812", "120415") to "Date of birth",
            Triple("L898902C3", "740812", "129915") to "Date of expiry",
        )
        for ((fields, name) in refused) {
            val wrong = assertThrows(PassportReadException.WrongMrz::class.java) {
                mrzKeyOrWrongMrz(fields.first, fields.second, fields.third)
            }
            assertTrue(wrong.cause is MrzKeyException)
            val everything = generateSequence<Throwable>(wrong) { it.cause }.joinToString() +
                wrong.technicalDetails.orEmpty()
            assertTrue(everything, everything.contains(name))
            for (value in fields.toList()) assertFalse(everything, everything.contains(value))
        }
    }

    /** Holds [key] to ICAO 9303-11 §9.7.2 and §9.7.3: SHA-1 of [mrzInformation], cut to 16 bytes for BAC. */
    private fun assertKeyedBy(mrzInformation: String, key: MrzKey) {
        val hash = MessageDigest.getInstance("SHA-1").digest(mrzInformation.toByteArray()).toHex()
        val bacKey = key.toBacKey()
        assertEquals(hash.take(32), bacKey.key.toHex())
        assertEquals(hash, PACEKeySpec.createMRZKey(bacKey).key.toHex())
    }

    private fun ByteArray.toHex() = joinToString("") { "%02x".format(it) }

    private companion object {
        const val LONGEST_NUMBER = "ABCDEFGHIJKLMNOPQRSTUV"
    }
}
