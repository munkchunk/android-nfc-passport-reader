package io.github.munkchunk.passportreader.mapping

import android.graphics.Bitmap
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import org.jmrtd.lds.LDSFile
import org.jmrtd.lds.icao.DG11File
import org.jmrtd.lds.icao.DG12File
import io.github.munkchunk.passportreader.model.ChipImage
import io.github.munkchunk.passportreader.model.UndecodedImage
import io.github.munkchunk.passportreader.utils.ImageGate
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * DG11 and DG12 mapping, without a passport that carries them.
 *
 * Neither test document has either group, so no device read has ever
 * exercised this code. Each file is built with JMRTD, encoded, and parsed back
 * from the bytes - the same parse a chip read goes through - before mapping.
 */
@RunWith(RobolectricTestRunner::class)
// Real decoders, so an image that will not decode fails as it would on a phone.
@Config(sdk = [33])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DataGroupMappersTest {

    private fun reparse(file: DG11File) = DG11File(ByteArrayInputStream(file.encoded))
    private fun reparse(file: DG12File) = DG12File(ByteArrayInputStream(file.encoded))

    private fun jpeg(): ByteArray {
        val out = ByteArrayOutputStream()
        Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.JPEG, 100, out)
        return out.toByteArray()
    }

    @Test
    fun dg11_everyFieldIsMapped() {
        val dg11 = reparse(
            DG11File(
                "ERIKSSON<<ANNA<MARIA",      // nameOfHolder
                listOf("ANNA ERIKSSON"),     // otherNames
                "ZE184226B",                 // personalNumber
                "19740812",                  // fullDateOfBirth
                listOf("ANYTOWN", "UTOPIA"), // placeOfBirth
                listOf("1 HIGH STREET"),     // permanentAddress
                "+44 1234 567890",           // telephone
                "ENGINEER",                  // profession
                "DR",                        // title
                "summary",                   // personalSummary
                byteArrayOf(1, 2, 3),        // proofOfCitizenship
                listOf("X1234567"),          // otherValidTDNumbers
                "custody",                   // custodyInformation
            )
        )

        val mapped = dg11.toAdditionalPersonDetails(ImageGate(emptySet(), decodeUnverified = true))

        assertEquals("ERIKSSON<<ANNA<MARIA", mapped.nameOfHolder)
        assertEquals(listOf("ANNA ERIKSSON"), mapped.otherNames)
        assertEquals("ZE184226B", mapped.personalNumber)
        assertEquals("19740812", mapped.fullDateOfBirth)
        assertEquals(listOf("ANYTOWN", "UTOPIA"), mapped.placeOfBirth)
        assertEquals(listOf("1 HIGH STREET"), mapped.permanentAddress)
        assertEquals("+44 1234 567890", mapped.telephone)
        assertEquals("ENGINEER", mapped.profession)
        assertEquals("DR", mapped.title)
        assertEquals("summary", mapped.personalSummary)
        assertArrayEquals(byteArrayOf(1, 2, 3), mapped.proofOfCitizenship)
        assertEquals(listOf("X1234567"), mapped.otherValidTDNumbers)
        assertEquals("custody", mapped.custodyInformation)
        assertEquals(LDSFile.EF_DG11_TAG, mapped.tag)
        assertEquals(dg11.tagPresenceList, mapped.tagPresenceList)
        assertTrue(mapped.tagPresenceList!!.isNotEmpty())
    }

    @Test
    fun dg12_everyFieldIsMapped() {
        val dg12 = reparse(
            DG12File(
                "UTOPIA PASSPORT OFFICE",    // issuingAuthority
                "20120415",                  // dateOfIssue
                listOf("CHILD ONE"),         // namesOfOtherPersons
                "none",                      // endorsementsAndObservations
                "exempt",                    // taxOrExitRequirements
                jpeg(),                       // imageOfFront
                jpeg(),                       // imageOfRear
                "20120415103000",            // dateAndTimeOfPersonalization
                "SN-0001",                   // personalizationSystemSerialNumber
            )
        )

        val mapped = dg12.toAdditionalDocumentDetails(ImageGate(emptySet(), decodeUnverified = true))

        assertEquals("UTOPIA PASSPORT OFFICE", mapped.issuingAuthority)
        assertEquals("20120415", mapped.dateOfIssue)
        assertEquals(listOf("CHILD ONE"), mapped.namesOfOtherPersons)
        assertEquals("none", mapped.endorsementsAndObservations)
        assertEquals("exempt", mapped.taxOrExitRequirements)
        assertNotNull(mapped.imageOfFront)
        assertNotNull(mapped.imageOfRear)
        assertEquals("20120415103000", mapped.dateAndTimeOfPersonalization)
        assertEquals("SN-0001", mapped.personalizationSystemSerialNumber)
        // Easy to miss: left uncopied, every DG12 read reports tag 0 and an
        // empty presence list.
        assertEquals(LDSFile.EF_DG12_TAG, mapped.tag)
        assertEquals(dg12.tagPresenceList, mapped.tagPresenceList)
        assertTrue(mapped.tagPresenceList!!.isNotEmpty())
    }

    /** A verified proof of citizenship is decoded; the bytes are kept as the chip sent them. */
    @Test
    fun dg11_verifiedProofOfCitizenshipIsDecoded() {
        val proof = jpeg()
        val dg11 = reparse(dg11With(proof))
        val gate = ImageGate(setOf(11), decodeUnverified = false)

        val mapped = dg11.toAdditionalPersonDetails(gate)

        val image = mapped.proofOfCitizenshipImage
        assertNotNull(image)
        assertEquals(2, image!!.width)
        assertArrayEquals(proof, mapped.proofOfCitizenship)
        assertEquals(emptyList<UndecodedImage>(), gate.undecodedImages)
    }

    /** An unverified one is withheld and reported, but its bytes still reach the app. */
    @Test
    fun dg11_unverifiedProofOfCitizenshipIsWithheldAndReported() {
        val proof = jpeg()
        val dg11 = reparse(dg11With(proof))
        val gate = ImageGate(emptySet(), decodeUnverified = false)

        val mapped = dg11.toAdditionalPersonDetails(gate)

        assertNull(mapped.proofOfCitizenshipImage)
        assertArrayEquals(proof, mapped.proofOfCitizenship)
        assertEquals("ERIKSSON<<ANNA", mapped.nameOfHolder)
        assertEquals(
            listOf(UndecodedImage(ChipImage.PROOF_OF_CITIZENSHIP, UndecodedImage.Reason.UNVERIFIED)),
            gate.undecodedImages,
        )
    }

    @Test
    fun dg11_proofOfCitizenshipThatWillNotDecodeIsReported() {
        val dg11 = reparse(dg11With(byteArrayOf(1, 2, 3)))
        val gate = ImageGate(setOf(11), decodeUnverified = false)

        val mapped = dg11.toAdditionalPersonDetails(gate)

        assertNull(mapped.proofOfCitizenshipImage)
        assertEquals(
            listOf(UndecodedImage(ChipImage.PROOF_OF_CITIZENSHIP, UndecodedImage.Reason.DOES_NOT_DECODE)),
            gate.undecodedImages,
        )
    }

    @Test
    fun dg11_withoutProofOfCitizenshipReportsNothing() {
        val dg11 = reparse(dg11With(null))
        val gate = ImageGate(setOf(11), decodeUnverified = false)

        val mapped = dg11.toAdditionalPersonDetails(gate)

        assertNull(mapped.proofOfCitizenshipImage)
        assertNull(mapped.proofOfCitizenship)
        assertEquals(emptyList<UndecodedImage>(), gate.undecodedImages)
    }

    private fun dg11With(proof: ByteArray?) = DG11File(
        "ERIKSSON<<ANNA", null, null, null as String?, null, null, null, null, null, null, proof, null, null,
    )

    /** Unverified scans are withheld, each reported; the text of DG12 is still mapped. */
    @Test
    fun dg12_unverifiedImagesAreWithheldAndReported() {
        val dg12 = reparse(
            DG12File("UTOPIA PASSPORT OFFICE", null as String?, null, null, null, jpeg(), jpeg(), null as String?, null)
        )
        val gate = ImageGate(emptySet(), decodeUnverified = false)

        val mapped = dg12.toAdditionalDocumentDetails(gate)

        assertEquals("UTOPIA PASSPORT OFFICE", mapped.issuingAuthority)
        assertNull(mapped.imageOfFront)
        assertNull(mapped.imageOfRear)
        assertEquals(
            listOf(
                UndecodedImage(ChipImage.DOCUMENT_FRONT, UndecodedImage.Reason.UNVERIFIED),
                UndecodedImage(ChipImage.DOCUMENT_REAR, UndecodedImage.Reason.UNVERIFIED),
            ),
            gate.undecodedImages,
        )
    }

    /** The usual shape: an issuer that fills in one or two fields. */
    @Test
    fun dg12_sparseFileMapsToNulls() {
        val dg12 = reparse(
            DG12File("UTOPIA PASSPORT OFFICE", null as String?, null, null, null, null, null, null as String?, null)
        )

        val mapped = dg12.toAdditionalDocumentDetails(ImageGate(emptySet(), decodeUnverified = true))

        assertEquals("UTOPIA PASSPORT OFFICE", mapped.issuingAuthority)
        assertNull(mapped.dateOfIssue)
        assertNull(mapped.imageOfFront)
        assertNull(mapped.imageOfRear)
        assertEquals(dg12.tagPresenceList, mapped.tagPresenceList)
    }
}
