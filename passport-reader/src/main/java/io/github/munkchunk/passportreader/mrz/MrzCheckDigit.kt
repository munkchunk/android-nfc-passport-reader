package io.github.munkchunk.passportreader.mrz

private val WEIGHTS = "731".map { it.digitToInt() }
private const val VALUE_OF_A = 10
private const val MODULUS = 10

/** The filler character, which stands for a space or an unused position. */
internal const val FILLER = '<'

/** Whether [char] is one the MRZ uses: A-Z, 0-9 or filler. */
internal fun isMrzCharacter(char: Char): Boolean = char in '0'..'9' || char in 'A'..'Z' || char == FILLER

/**
 * The check digit of [field] (ICAO 9303-3 §4.9): each character's value
 * weighted 7, 3, 1 repeating from the left, summed modulo 10. Digits count
 * their value, A to Z count 10 to 35, and filler counts 0.
 *
 * [field] must hold MRZ characters only.
 */
internal fun mrzCheckDigit(field: String): Int =
    field.withIndex().sumOf { (index, char) -> valueOf(char) * WEIGHTS[index % WEIGHTS.size] } % MODULUS

private fun valueOf(char: Char): Int = when (char) {
    in '0'..'9' -> char - '0'
    in 'A'..'Z' -> char - 'A' + VALUE_OF_A
    FILLER -> 0
    // Without the character: it may come from a holder's document.
    else -> throw IllegalArgumentException("Not an MRZ character")
}
