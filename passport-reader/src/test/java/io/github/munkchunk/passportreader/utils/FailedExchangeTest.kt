package io.github.munkchunk.passportreader.utils

import android.nfc.TagLostException
import io.github.munkchunk.passportreader.model.CheckVerdict
import io.github.munkchunk.passportreader.model.error.PassportReadException
import io.github.munkchunk.passportreader.model.error.toPassportReadException
import io.github.munkchunk.passportreader.mrz.MrzKey
import io.github.munkchunk.passportreader.utils.SimulatedChip.Command
import io.github.munkchunk.passportreader.utils.SimulatedChip.Fault
import io.github.munkchunk.passportreader.verification.TestDocuments
import io.github.munkchunk.passportreader.verification.TestDocuments.tlv
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Whole reads of a genuine document over BAC, with one thing going wrong.
 *
 * An exchange that does not complete says nothing about the document, and the
 * chip refuses whatever is sent after it, so it must end the read as an error.
 * Carrying on would report a genuine passport that moved as one whose checks
 * failed. What the chip itself refuses, or a file that does not parse, is
 * different: an optional file is then left out and the read goes on.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class FailedExchangeTest {

    private val key = MrzKey("L898902C3", "740812", "120415")
    private val chipKeys = TestDocuments.ecKeys()
    private val pki = TestDocuments.pki()

    private val groups = mapOf(
        1 to TestDocuments.DATA_GROUPS.getValue(1),
        2 to TestFaces.dg2(),
        // Not parsed by the read, so only Passive Authentication asks for it.
        8 to tlv(0x68, ByteArray(300) { it.toByte() }),
        11 to tlv(0x6B, tlv(0x5C, byteArrayOf(0x5F, 0x0E)) + tlv(0x5F0E, "ERIKSSON<<ANNA".toByteArray())),
        13 to tlv(0x6D, ByteArray(300) { it.toByte() }),
        14 to TestDocuments.dg14WithEcdsaSha256(),
        15 to TestDocuments.dg15(chipKeys),
    )

    private fun chip(groups: Map<Int, ByteArray> = this.groups, fault: (Command) -> Fault? = { null }) = SimulatedChip(
        files = groups.mapKeys { FIRST_GROUP - 1 + it.key } + (EF_SOD to TestDocuments.securityObject(pki, groups)),
        key = key,
        activeAuthenticate = TestDocuments.ecChip(chipKeys),
        fault = fault,
    )

    private fun read(chip: SimulatedChip): PassportNFC {
        val session = ChipSession(
            chip, PassportNFC.MAX_TRANSCEIVE_LENGTH_FOR_SECURE_MESSAGING, PassportNFC.MAX_BLOCK_SIZE
        )
        return ChipReader(decodeUnverifiedImages = false).readAndVerify(session, pki.trustStore(), key)
    }

    @Test
    fun `a read with nothing wrong passes every check`() {
        val passport = read(chip())
        with(passport.verificationState) {
            for ((name, check) in mapOf("ds" to ds, "cs" to cs, "ht" to ht, "aa" to aa, "bac" to bac)) {
                assertEquals("$name: ${check?.reason}", CheckVerdict.SUCCEEDED, check?.verdict)
            }
        }
        assertNotNull(passport.dg11File)
        assertNotNull(passport.dg13Bytes)
        // As DG1 holds them, each parsed from the same file.
        assertEquals(listOf(44, 44), passport.mrzLines.map { it.length })
        assertEquals(passport.dg1File.mrzInfo.documentNumber, passport.mrzLines[1].take(9).trimEnd('<'))
    }

    /** Every file and command after the session opens, and each way into one. */
    @Test
    fun `a failed exchange ends the read wherever it happens`() {
        for ((name, isHit) in EXCHANGES) {
            val chip = chip { command -> Fault.LinkFails().takeIf { isHit(command) } }
            val error = assertThrows(name, Exception::class.java) { read(chip) }
            assertTrue("$name: $error", error.toPassportReadException() is PassportReadException.NfcIo)
            assertTrue("$name: nothing may follow it", isHit(chip.commands.last()))
            assertEquals("$name: sent once", 1, chip.commands.count(isHit))
        }
    }

    /** JMRTD drops the cause of a failure while it reads a file's first bytes. */
    @Test
    fun `a passport lifted at any point is a lost tag`() {
        for ((name, isHit) in EXCHANGES) {
            val chip = chip { command -> Fault.LinkFails(TagLostException("Tag was lost.")).takeIf { isHit(command) } }
            val error = assertThrows(name, Exception::class.java) { read(chip) }
            assertTrue("$name: $error", error.toPassportReadException() is PassportReadException.TagLost)
        }
    }

    @Test
    fun `an optional file the chip refuses is left out`() {
        val passport = read(chip { command -> Fault.Refuses(0x6982).takeIf { command.file == group(11) } })
        assertNull(passport.dg11File)
        assertNotNull(passport.dg13Bytes)
        assertEquals(CheckVerdict.SUCCEEDED, passport.verificationState.ht?.verdict)
        assertEquals(CheckVerdict.SUCCEEDED, passport.verificationState.aa?.verdict)
    }

    /** JMRTD reports an empty answer much as it does a failed exchange. */
    @Test
    fun `an optional file that is empty is left out`() {
        val passport = read(chip { command -> Fault.Answers(ByteArray(0)).takeIf { reads(command, 11) } })
        assertNull(passport.dg11File)
        assertNotNull(passport.dg13Bytes)
        assertEquals(CheckVerdict.SUCCEEDED, passport.verificationState.aa?.verdict)
    }

    @Test
    fun `an optional file that does not parse is left out and still hashed`() {
        val passport = read(chip(groups + (11 to tlv(0x6B, ByteArray(20) { -1 }))))
        assertNull(passport.dg11File)
        assertEquals(CheckVerdict.SUCCEEDED, passport.verificationState.ht?.verdict)
    }

    /** An answer did arrive, and JMRTD keeps the counters in step, so this is not a failed exchange. */
    @Test
    fun `an optional file whose answer has a wrong MAC is left out`() {
        val passport = read(chip { command -> Fault.WrongMac.takeIf { reads(command, 11) } })
        assertNull(passport.dg11File)
        assertNotNull(passport.dg13Bytes)
        assertEquals(CheckVerdict.SUCCEEDED, passport.verificationState.aa?.verdict)
    }

    private companion object {
        const val FIRST_GROUP = 0x0101
        const val EF_SOD = 0x011D
        const val EF_CVCA = 0x011C

        fun group(number: Int) = FIRST_GROUP - 1 + number

        fun selects(command: Command, file: Int) = command.ins == SimulatedChip.SELECT && command.file == file

        fun reads(command: Command, number: Int, start: Boolean = true) =
            command.ins == SimulatedChip.READ_BINARY && command.file == group(number) && (command.offset == 0) == start

        val EXCHANGES: Map<String, (Command) -> Boolean> = mapOf(
            "EF.SOd" to { selects(it, EF_SOD) },
            "DG1" to { selects(it, group(1)) },
            "DG14" to { selects(it, group(14)) },
            "EF.CVCA" to { selects(it, EF_CVCA) },
            "DG15" to { selects(it, group(15)) },
            "DG2" to { selects(it, group(2)) },
            "DG11" to { selects(it, group(11)) },
            "DG11's first bytes" to { reads(it, 11) },
            "part way through DG13" to { reads(it, 13, start = false) },
            "DG8, which only the verifier reads" to { selects(it, group(8)) },
            "Active Authentication" to { it.ins == SimulatedChip.INTERNAL_AUTHENTICATE },
        )
    }
}
