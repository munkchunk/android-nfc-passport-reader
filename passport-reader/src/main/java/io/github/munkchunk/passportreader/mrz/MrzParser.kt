package io.github.munkchunk.passportreader.mrz

/**
 * Finds an [MrzKey] in text read from a passport's data page by text
 * recognition (OCR).
 *
 * It reads the start of the second MRZ line of a passport (TD3): document
 * number, nationality, date of birth, sex and date of expiry, with three check
 * digits. Text recognition confuses some letters with digits (`O` and `0`, `I`
 * and `1`), so where a digit belongs those letters are read as the digit they
 * resemble, and in the document number the check digit decides which reading
 * is right.
 *
 * A check digit cannot show every mistake, so a camera scan should wait until
 * several frames give the same key. A date of birth with an unknown part (`<<`,
 * or a month or day of `00`) is not read: `<` and `0` both count 0, so a year 00
 * misread as `<<` would pass its check digit. Such a key has to be typed.
 */
object MrzParser {

    /**
     * The first key in [text] whose three check digits verify, or null when
     * there is none.
     *
     * Case, spaces, line breaks and characters the MRZ does not use are
     * ignored.
     */
    fun key(text: String): MrzKey? {
        val characters = text.uppercase().filter(::isMrzCharacter)
        // Every offset, not each match after the last: text before the MRZ can
        // have its shape by chance and end inside it, which would hide it.
        return characters.indices.firstNotNullOfOrNull { start ->
            LAYOUT.matchAt(characters, start)?.let(::keyIn)
        }
    }

    /** Letters text recognition mistakes for a digit, and that digit. */
    private val DIGIT_LOOKALIKES = mapOf(
        'O' to '0', 'Q' to '0', 'D' to '0',
        'I' to '1', 'L' to '1',
        'Z' to '2',
        'S' to '5',
        'G' to '6',
        'T' to '7',
        'B' to '8',
    )

    /**
     * The most lookalikes in a document number that are resolved. Past that
     * the readings multiply faster than the confidence in any one of them.
     */
    private const val MAX_AMBIGUOUS = 6

    /** A digit, or a letter that may be a misread one: the check digits decide. */
    private const val DIGIT = "[0-9OQDILZSGTB]"

    /**
     * Characters 1 to 28 of the line, which is all the key needs.
     *
     * A document number starts at the left of its field, so it cannot begin
     * with filler: that is a number whose start was out of shot. The check
     * digit does not catch it, because filler counts 0 and a lost start whose
     * weighted sum is a multiple of ten leaves it unchanged. Filler inside the
     * number is a space or other special character in the printed one (ICAO
     * 9303-4 §4.2.2.2).
     */
    private val LAYOUT = Regex(
        "([A-Z0-9][A-Z0-9<]{8}$DIGIT)" + // document number and its check digit
            "[A-Z<]{3}" + // nationality
            "($DIGIT{7})" + // date of birth and its check digit
            "[MF<]" + // sex
            "($DIGIT{7})" // date of expiry and its check digit
    )

    private fun keyIn(match: MatchResult): MrzKey? {
        val (number, birth, expiry) = match.destructured
        val dateOfBirth = verifiedDate(birth)
        val dateOfExpiry = verifiedDate(expiry)
        if (dateOfBirth == null || dateOfExpiry == null) return null
        val numberCheck = digits(number.takeLast(1))
        return readings(number.dropLast(1))
            .firstOrNull { verifies(it + numberCheck) }
            ?.let { MrzKey(it, dateOfBirth, dateOfExpiry) }
    }

    /**
     * The date in [field], or null if its check digit or its month and day are
     * wrong: a check digit cannot tell month 19 from a real one. A date of birth
     * is held to the expiry's rule too, which wants a whole date.
     */
    private fun verifiedDate(field: String): String? =
        digits(field).takeIf(::verifies)?.dropLast(1)?.takeIf { MrzKey.dateOfExpiryProblem(it) == null }

    /** Whether the last character of [field] is the check digit of the rest. */
    private fun verifies(field: String): Boolean =
        mrzCheckDigit(field.dropLast(1)) == field.last().digitToInt()

    /** [field] with each lookalike read as the digit it resembles. */
    private fun digits(field: String): String =
        field.map { DIGIT_LOOKALIKES[it] ?: it }.joinToString("")

    /**
     * The readings of a document number to try: as read, then with each
     * combination of its lookalikes turned into digits, since a letter there
     * may be genuine.
     */
    private fun readings(number: String): Sequence<String> {
        val ambiguous = number.indices.filter { number[it] in DIGIT_LOOKALIKES }
        if (ambiguous.size > MAX_AMBIGUOUS) return sequenceOf(number)
        // Each bit of the mask says whether one lookalike becomes its digit.
        return (0 until (1 shl ambiguous.size)).asSequence().map { mask ->
            val reading = StringBuilder(number)
            ambiguous.forEachIndexed { bit, index ->
                if (mask and (1 shl bit) != 0) reading[index] = DIGIT_LOOKALIKES.getValue(number[index])
            }
            reading.toString()
        }
    }
}
