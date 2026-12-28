package io.github.munkchunk.passportreader.mrz

/**
 * Why the fields given for an [MrzKey] were refused: which field, and what is
 * wrong with it. It never holds what was typed.
 */
sealed class MrzKeyException(message: String) : IllegalArgumentException(message) {

    class DocumentNumber internal constructor(val problem: DocumentNumberProblem) :
        MrzKeyException("Document number: $problem")

    class DateOfBirth internal constructor(val problem: DateProblem) :
        MrzKeyException("Date of birth: $problem")

    class DateOfExpiry internal constructor(val problem: DateProblem) :
        MrzKeyException("Date of expiry: $problem")

    enum class DocumentNumberProblem {
        /** Nothing but filler, or nothing at all. */
        EMPTY,

        /** A character other than A-Z, 0-9 and `<`. */
        INVALID_CHARACTER,

        /**
         * Filler in the first place. A number starts at the left of its field,
         * so filler can only stand inside it or after it.
         */
        LEADING_FILLER,

        /** More characters than any document carries. */
        TOO_LONG,
    }

    enum class DateProblem {
        /** Not six characters. */
        WRONG_LENGTH,

        /** A character that is not a digit, or in a date of birth not part of a `<<`. */
        NOT_DIGITS,

        /** A month outside 01 to 12. In a date of birth, 00 is accepted. */
        MONTH_OUT_OF_RANGE,

        /** A day outside 01 to 31. In a date of birth, 00 is accepted. */
        DAY_OUT_OF_RANGE,
    }
}
