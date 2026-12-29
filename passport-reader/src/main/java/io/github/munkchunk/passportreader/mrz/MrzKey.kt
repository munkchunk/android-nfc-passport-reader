package io.github.munkchunk.passportreader.mrz

import io.github.munkchunk.passportreader.mrz.MrzKeyException.DateProblem
import io.github.munkchunk.passportreader.mrz.MrzKeyException.DocumentNumberProblem

/**
 * The three fields of the machine readable zone that the chip's access key
 * comes from, for both BAC and PACE.
 *
 * The fields are checked when the key is made, so a mistyped one is reported
 * with its reason before anything is sent to the chip. They must be in the
 * MRZ's own form: upper case letters, digits and `<`, and dates as YYMMDD.
 *
 * - The **document number** may end in `<` filler, which is dropped. It may hold
 *   filler inside it, where the printed number has a space or other special
 *   character (ICAO 9303-4 §4.2.2.2), but may not start with one. Numbers
 *   longer than nine characters, as identity cards have, are given whole.
 * - The **date of birth** has `<<` for a year, month or day that is unknown
 *   (ICAO 9303-3 §4.8), as in `7408<<`. A month or day of `00` is accepted too,
 *   for a document that has zeros there instead: the key must match what is
 *   printed.
 * - The **date of expiry** is a whole date, in digits.
 *
 * A key prints as `<MRZ key>`, so that the holder's details do not reach a log
 * by way of a string.
 *
 * @throws MrzKeyException if a field cannot be one from an MRZ.
 */
class MrzKey(documentNumber: String, dateOfBirth: String, dateOfExpiry: String) {

    /** The document number, without trailing filler. */
    val documentNumber: String = documentNumber.trimEnd(FILLER)

    /** The date of birth, YYMMDD, with `<<` or `00` where a part is unknown. */
    val dateOfBirth: String = dateOfBirth

    /** The date of expiry, YYMMDD. */
    val dateOfExpiry: String = dateOfExpiry

    init {
        documentNumberProblem(documentNumber)?.let { throw MrzKeyException.DocumentNumber(it) }
        dateOfBirthProblem(dateOfBirth)?.let { throw MrzKeyException.DateOfBirth(it) }
        dateOfExpiryProblem(dateOfExpiry)?.let { throw MrzKeyException.DateOfExpiry(it) }
    }

    override fun equals(other: Any?): Boolean =
        other is MrzKey && documentNumber == other.documentNumber &&
            dateOfBirth == other.dateOfBirth && dateOfExpiry == other.dateOfExpiry

    override fun hashCode(): Int = listOf(documentNumber, dateOfBirth, dateOfExpiry).hashCode()

    override fun toString(): String = "<MRZ key>"

    /** Each field's check on its own, for a form that is still being filled in. */
    companion object {
        /**
         * The most characters a document number can have: nine in its own field
         * and thirteen more in a TD1 card's optional data (ICAO 9303-5).
         */
        const val MAX_DOCUMENT_NUMBER_LENGTH: Int = 22

        private const val FILLER = '<'
        private const val UNKNOWN = "<<"
        private const val ZEROS = "00"
        private const val DATE_LENGTH = 6
        private const val PART_LENGTH = 2
        private const val LAST_MONTH = 12
        private const val LAST_DAY = 31

        /** Why [text] cannot be a document number, or null when it can. */
        fun documentNumberProblem(text: String): DocumentNumberProblem? {
            val number = text.trimEnd(FILLER)
            return when {
                !text.all(::isMrzCharacter) -> DocumentNumberProblem.INVALID_CHARACTER
                number.isEmpty() -> DocumentNumberProblem.EMPTY
                number.first() == FILLER -> DocumentNumberProblem.LEADING_FILLER
                number.length > MAX_DOCUMENT_NUMBER_LENGTH -> DocumentNumberProblem.TOO_LONG
                else -> null
            }
        }

        /** Why [text] cannot be a date of birth, or null when it can. */
        fun dateOfBirthProblem(text: String): DateProblem? = dateProblem(text, partsMayBeUnknown = true)

        /** Why [text] cannot be a date of expiry, or null when it can. */
        fun dateOfExpiryProblem(text: String): DateProblem? = dateProblem(text, partsMayBeUnknown = false)

        private fun isMrzCharacter(char: Char) = char in '0'..'9' || char in 'A'..'Z' || char == FILLER

        private fun dateProblem(text: String, partsMayBeUnknown: Boolean): DateProblem? {
            if (text.length != DATE_LENGTH) return DateProblem.WRONG_LENGTH
            val parts = text.chunked(PART_LENGTH)
            val known = { part: String -> !(partsMayBeUnknown && part == UNKNOWN) }
            val inRange = { part: String, last: Int ->
                !known(part) || part.toInt() in 1..last || (partsMayBeUnknown && part == ZEROS)
            }
            val (_, month, day) = parts
            return when {
                !parts.filter(known).all { part -> part.all { it in '0'..'9' } } -> DateProblem.NOT_DIGITS
                !inRange(month, LAST_MONTH) -> DateProblem.MONTH_OUT_OF_RANGE
                !inRange(day, LAST_DAY) -> DateProblem.DAY_OUT_OF_RANGE
                else -> null
            }
        }
    }
}
