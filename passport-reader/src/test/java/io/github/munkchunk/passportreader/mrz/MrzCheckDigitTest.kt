package io.github.munkchunk.passportreader.mrz

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Test

class MrzCheckDigitTest {

    /** ICAO 9303-3 Appendix A, Examples 1 to 3. */
    @Test
    fun `the specification's examples give the check digits it prints`() {
        assertEquals(3, mrzCheckDigit("520727"))
        assertEquals(5, mrzCheckDigit("AB2134<<<"))
        assertEquals(8, mrzCheckDigit("HA672242<658022549601086<<<<<<<<<<<<<<0"))
    }

    @Test
    fun `letters count from ten and filler counts zero`() {
        assertEquals(0, mrzCheckDigit("A")) // 10 x 7 = 70
        assertEquals(7, mrzCheckDigit("B")) // 11 x 7 = 77
        assertEquals(mrzCheckDigit("AB2134"), mrzCheckDigit("AB2134<<<"))
        assertEquals(0, mrzCheckDigit(""))
    }

    @Test
    fun `a character outside the MRZ is refused without being named`() {
        for (field in listOf("ab2134", "AB 2134", "AB-2134", "ÄB2134", "AB2134\n")) {
            val refused = assertThrows(IllegalArgumentException::class.java) { mrzCheckDigit(field) }
            assertFalse(refused.message.orEmpty().contains("'"))
        }
    }
}
