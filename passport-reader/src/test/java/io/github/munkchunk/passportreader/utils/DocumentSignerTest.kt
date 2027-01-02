package io.github.munkchunk.passportreader.utils

import io.github.munkchunk.passportreader.data.Passport
import io.github.munkchunk.passportreader.mapping.toDetails
import io.github.munkchunk.passportreader.model.CertificateRole
import io.github.munkchunk.passportreader.model.CheckVerdict
import io.github.munkchunk.passportreader.mrz.MrzKey
import io.github.munkchunk.passportreader.trust.CscaTrustStore
import io.github.munkchunk.passportreader.verification.TestDocuments
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * [Passport.documentSigner] is the certificate the checks were made with, so
 * it and [Passport.chainCertificates] cannot disagree.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class DocumentSignerTest {

    private val key = MrzKey("L898902C3", "740812", "120415")
    private val pki = TestDocuments.pki()
    private val groups = mapOf(1 to TestDocuments.DATA_GROUPS.getValue(1), 2 to TestFaces.dg2())
    private val sod = TestDocuments.securityObject(pki, groups)

    private fun read(sod: ByteArray, trustStore: CscaTrustStore = pki.trustStore()): Passport {
        val chip = SimulatedChip(
            files = mapOf(0x0101 to groups.getValue(1), 0x0102 to groups.getValue(2), 0x011D to sod),
            key = key,
            activeAuthenticate = { error("no DG15") },
            fault = { null },
        )
        val session = ChipSession(
            chip, PassportNFC.MAX_TRANSCEIVE_LENGTH_FOR_SECURE_MESSAGING, PassportNFC.MAX_BLOCK_SIZE
        )
        val reader = ChipReader(decodeUnverifiedImages = false)
        return reader.passportFrom(reader.readAndVerify(session, trustStore, key))
    }

    @Test
    fun `the document signer is the first certificate of the chain, trusted or not`() {
        val expected = pki.signer.toDetails(CertificateRole.DOCUMENT_SIGNER)
        for (trustStore in listOf(pki.trustStore(), TestDocuments.pki(country = "ZZ").trustStore())) {
            val passport = read(sod, trustStore)
            assertEquals(expected, passport.documentSigner)
            assertEquals(expected, passport.chainCertificates?.first())
        }
    }

    /**
     * EF.SOd names a signer it does not carry. It holds other certificates in
     * one case, and none that can be read in the other. No check was made with
     * any of them, so none is given as the document signer.
     */
    @Test
    fun `an EF_SOd without its signer's certificate gives no document signer`() {
        val cases = mapOf(
            "others" to TestDocuments.withMalformedKeyIdentifier(sod, pki),
            "unreadable" to TestDocuments.withUnreadableCertificate(sod, keepSigner = false),
        )
        for ((name, spoiled) in cases) {
            val passport = read(spoiled)
            assertEquals(name, CheckVerdict.FAILED, passport.verificationReport?.documentSignature?.verdict)
            assertNull(name, passport.documentSigner)
            assertEquals(name, emptyList<Any>(), passport.chainCertificates)
        }
    }
}
