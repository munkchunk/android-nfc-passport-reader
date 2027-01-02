package io.github.munkchunk.passportreader.mapping

import io.github.munkchunk.passportreader.model.Sex
import net.sf.scuba.tlv.TLVInputStream
import java.io.ByteArrayInputStream
import java.io.IOException

/*
 * EF.DG1's MRZ as the chip stores it, for what JMRTD's MRZInfo does not keep:
 * its toString() builds the lines again from the parsed fields, and its gender
 * code does not tell a declared "unspecified" from an unreadable character.
 */

private const val DG1_TAG = 0x61
private const val MRZ_TAG = 0x5F1F

/** Characters in a line. TD1 has three lines; TD2, TD3 and the visas, which share their widths, have two. */
private const val TD1_WIDTH = 30
private const val TD2_WIDTH = 36
private const val TD3_WIDTH = 44
private const val TD1_LINES = 3

/** A line's width, by the whole MRZ's length. */
private val LINE_WIDTHS =
    mapOf(TD1_LINES * TD1_WIDTH to TD1_WIDTH, 2 * TD2_WIDTH to TD2_WIDTH, 2 * TD3_WIDTH to TD3_WIDTH)

/** Where the sex is in the second line: TD1's place, and every other format's. */
private const val TD1_SEX = 7
private const val SEX = 20

/**
 * The MRZ's lines, exactly as [dg1] holds them.
 *
 * The MRZ is found as JMRTD's DG1File finds it, so these are the lines its
 * fields come from, and decoded as JMRTD decodes them: one character to a
 * byte, since the MRZ is laid out by position.
 *
 * @throws IOException when [dg1] is not a DG1 or holds no MRZ of a known length.
 */
internal fun mrzLines(dg1: ByteArray): List<String> {
    val tlv = TLVInputStream(ByteArrayInputStream(dg1))
    val tag = tlv.readTag()
    if (tag != DG1_TAG) throw IOException("Not DG1: tag %X".format(tag))
    tlv.readLength()
    tlv.skipToTag(MRZ_TAG)
    val length = tlv.readLength()
    // Before the value is read: SCUBA allocates whatever length it is given.
    val width = LINE_WIDTHS[length] ?: throw IOException("No MRZ is $length characters long")
    return tlv.readValue().toString(Charsets.ISO_8859_1).chunked(width)
}

/** The sex the MRZ with these [lines] declares. */
internal fun mrzSex(lines: List<String>): Sex =
    Sex.fromMrzCharacter(lines.getOrNull(1)?.getOrNull(if (lines.size == TD1_LINES) TD1_SEX else SEX))
