package io.github.munkchunk.passportreader.utils

import android.graphics.Bitmap
import io.github.munkchunk.passportreader.model.CheckResult
import io.github.munkchunk.passportreader.model.CheckVerdict
import io.github.munkchunk.passportreader.model.ChipImage
import io.github.munkchunk.passportreader.model.UndecodedImage
import io.github.munkchunk.passportreader.model.UndecodedImage.Reason
import io.github.munkchunk.passportreader.verification.HashMatchResult
import io.github.munkchunk.passportreader.verification.PassiveAuthResult
import io.github.munkchunk.passportreader.verification.PassiveAuthentication
import io.github.munkchunk.passportreader.verification.TestDocuments
import io.github.munkchunk.passportreader.verification.TestDocuments.FakeChip
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.IOException

/**
 * A chip's images reach a decoder only when they are the issuer's: the bytes
 * the image was parsed from are the bytes Passive Authentication hashed and
 * matched, and EF.SOd's signature and chain held. A forger brings both the
 * chip and the printed MRZ, so access control is no obstacle, and an image
 * under a document signer of their own must not reach a native decoder
 * unless the app asked for that.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ImageGateTest {

    private val succeeded = CheckResult(CheckVerdict.SUCCEEDED)

    private val dg2 = byteArrayOf(0x75, 1, 2, 3)
    private val dg5 = byteArrayOf(0x65, 4, 5, 6)

    /** A group whose hash matched over [content]. */
    private fun matched(content: ByteArray) = HashMatchResult(byteArrayOf(9), byteArrayOf(9), content)

    private fun passive(
        signature: CheckResult = succeeded,
        chain: CheckResult = succeeded,
        hashes: Map<Int, HashMatchResult> = mapOf(2 to matched(dg2), 5 to matched(dg5)),
    ) = PassiveAuthResult(signature, chain, emptyList(), succeeded, hashes)

    private fun bitmap() = Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888)

    // ------------------------------------------------- which groups are verified

    @Test
    fun `a group is verified when the bytes read are the bytes hashed and matched`() {
        assertEquals(setOf(2, 5), ImageGate.verifiedGroups(passive(), mapOf(2 to dg2, 5 to dg5)))
    }

    @Test
    fun `a group whose image came from other bytes than those hashed is not verified`() {
        // The chip answered the image read with one DG2 and the hash read with
        // the genuine one: the hash matches, but not over what would be decoded.
        val served = byteArrayOf(0x75, 6, 6, 6)
        assertEquals(setOf(5), ImageGate.verifiedGroups(passive(), mapOf(2 to served, 5 to dg5)))
    }

    @Test
    fun `a group whose hash did not match, or was not compared, is not verified`() {
        val hashes = mapOf(
            2 to HashMatchResult(byteArrayOf(9), byteArrayOf(8), dg2),
            5 to HashMatchResult(byteArrayOf(9), null),
        )
        assertEquals(emptySet<Int>(), ImageGate.verifiedGroups(passive(hashes = hashes), mapOf(2 to dg2, 5 to dg5)))
    }

    @Test
    fun `nothing is verified when the chain did not hold`() {
        for (verdict in CheckVerdict.entries - CheckVerdict.SUCCEEDED) {
            val groups = ImageGate.verifiedGroups(passive(chain = CheckResult(verdict)), mapOf(2 to dg2))
            assertEquals("chain $verdict", emptySet<Int>(), groups)
        }
    }

    @Test
    fun `nothing is verified when the signature did not hold`() {
        for (verdict in CheckVerdict.entries - CheckVerdict.SUCCEEDED) {
            val groups = ImageGate.verifiedGroups(passive(signature = CheckResult(verdict)), mapOf(2 to dg2))
            assertEquals("signature $verdict", emptySet<Int>(), groups)
        }
    }

    @Test
    fun `nothing is verified when passive authentication never ran`() {
        assertEquals(emptySet<Int>(), ImageGate.verifiedGroups(null, mapOf(2 to dg2)))
    }

    // ------------------------------------------------------------------ decoding

    @Test
    fun `an unverified image is not decoded, and is reported`() {
        val gate = ImageGate(verifiedGroups = emptySet(), decodeUnverified = false)
        var decoderCalled = false
        val face = gate.decode(ChipImage.FACE) { decoderCalled = true; bitmap() }
        assertNull(face)
        assertFalse("the decoder must not see an unverified image", decoderCalled)
        assertEquals(listOf(UndecodedImage(ChipImage.FACE, Reason.UNVERIFIED)), gate.undecodedImages)
    }

    @Test
    fun `a verified image is decoded`() {
        val gate = ImageGate(setOf(2), decodeUnverified = false)
        assertNotNull(gate.decode(ChipImage.FACE) { bitmap() })
        assertEquals(emptyList<UndecodedImage>(), gate.undecodedImages)
    }

    @Test
    fun `an app that asks for unverified images gets them`() {
        val gate = ImageGate(emptySet(), decodeUnverified = true)
        assertNotNull(gate.decode(ChipImage.FACE) { bitmap() })
        assertEquals(emptyList<UndecodedImage>(), gate.undecodedImages)
    }

    @Test
    fun `each image is judged by its own data group`() {
        val gate = ImageGate(setOf(2), decodeUnverified = false)
        assertNotNull(gate.decode(ChipImage.FACE) { bitmap() })
        assertNull(gate.decode(ChipImage.PORTRAIT) { bitmap() })
        assertEquals(listOf(UndecodedImage(ChipImage.PORTRAIT, Reason.UNVERIFIED)), gate.undecodedImages)
    }

    @Test
    fun `an image over the pixel limit is reported as too large`() {
        val gate = ImageGate(setOf(2), decodeUnverified = false)
        assertNull(gate.decode(ChipImage.FACE) { ImageDecoder.decodeUnlabelled(pngClaiming(20_000, 20_000)) })
        assertEquals(listOf(UndecodedImage(ChipImage.FACE, Reason.TOO_LARGE)), gate.undecodedImages)
    }

    @Test
    fun `an image that will not decode is reported as such`() {
        val gate = ImageGate(setOf(5, 7), decodeUnverified = false)
        assertNull(gate.decode(ChipImage.SIGNATURE) { throw IOException("PGM") })
        assertNull(gate.decode(ChipImage.PORTRAIT) { throw IllegalStateException("decoder fault") })
        assertEquals(
            listOf(
                UndecodedImage(ChipImage.SIGNATURE, Reason.DOES_NOT_DECODE),
                UndecodedImage(ChipImage.PORTRAIT, Reason.DOES_NOT_DECODE),
            ),
            gate.undecodedImages,
        )
    }

    @Test
    fun `each image has its data group`() {
        assertEquals(12, UndecodedImage(ChipImage.DOCUMENT_REAR, Reason.UNVERIFIED).dataGroup)
        assertEquals(
            mapOf(2 to 1, 3 to 1, 5 to 1, 7 to 1, 11 to 1, 12 to 2),
            ChipImage.entries.groupingBy { it.dataGroup }.eachCount(),
        )
    }

    // ------------------------------------------------ from a document, as a read does

    private fun passiveFor(issuer: TestDocuments.Pki, trusted: TestDocuments.Pki): PassiveAuthResult =
        PassiveAuthentication(trusted.trustStore(), now = { TestDocuments.NOW })
            .verify(TestDocuments.securityObject(issuer), FakeChip.holding(TestDocuments.DATA_GROUPS), false)

    private val readDg2 = mapOf(2 to TestDocuments.DATA_GROUPS.getValue(2))

    @Test
    fun `a forger's face, under a document signer of their own, is not decoded`() {
        val forger = TestDocuments.pki(country = "UT")
        val passive = passiveFor(issuer = forger, trusted = TestDocuments.pki(country = "ZZ"))
        // The forger's signature verifies and every hash matches; only the chain fails.
        assertEquals(CheckVerdict.SUCCEEDED, passive.ds.verdict)
        assertEquals(CheckVerdict.SUCCEEDED, passive.ht.verdict)

        val gate = ImageGate(ImageGate.verifiedGroups(passive, readDg2), decodeUnverified = false)
        var decoderCalled = false
        assertNull(gate.decode(ChipImage.FACE) { decoderCalled = true; bitmap() })
        assertFalse(decoderCalled)
        assertEquals(listOf(UndecodedImage(ChipImage.FACE, Reason.UNVERIFIED)), gate.undecodedImages)
    }

    @Test
    fun `the issuer's face is decoded`() {
        val issuer = TestDocuments.pki()
        val gate = ImageGate(ImageGate.verifiedGroups(passiveFor(issuer, issuer), readDg2), decodeUnverified = false)
        assertNotNull(gate.decode(ChipImage.FACE) { bitmap() })
        assertEquals(emptyList<UndecodedImage>(), gate.undecodedImages)
    }

    /** A document with DG11, its bytes as a read keeps them for the gate. */
    private val withDg11 = TestDocuments.DATA_GROUPS + (11 to TestDocuments.tlv(0x6B, byteArrayOf(0x5F, 0x2E, 1, 9)))

    private fun gateFor(issuer: TestDocuments.Pki, trusted: TestDocuments.Pki, read: Map<Int, ByteArray>): ImageGate {
        val passive = PassiveAuthentication(trusted.trustStore(), now = { TestDocuments.NOW })
            .verify(TestDocuments.securityObject(issuer, withDg11), FakeChip.holding(withDg11), false)
        return ImageGate(ImageGate.verifiedGroups(passive, read), decodeUnverified = false)
    }

    @Test
    fun `a forger's proof of citizenship, under a document signer of their own, is not decoded`() {
        val gate = gateFor(
            issuer = TestDocuments.pki(country = "UT"),
            trusted = TestDocuments.pki(country = "ZZ"),
            read = mapOf(11 to withDg11.getValue(11)),
        )
        var decoderCalled = false
        assertNull(gate.decode(ChipImage.PROOF_OF_CITIZENSHIP) { decoderCalled = true; bitmap() })
        assertFalse(decoderCalled)
        assertEquals(listOf(UndecodedImage(ChipImage.PROOF_OF_CITIZENSHIP, Reason.UNVERIFIED)), gate.undecodedImages)
    }

    @Test
    fun `the issuer's proof of citizenship is decoded`() {
        val issuer = TestDocuments.pki()
        val gate = gateFor(issuer, issuer, read = mapOf(11 to withDg11.getValue(11)))
        assertNotNull(gate.decode(ChipImage.PROOF_OF_CITIZENSHIP) { bitmap() })
        assertEquals(emptyList<UndecodedImage>(), gate.undecodedImages)
    }

    @Test
    fun `a proof of citizenship whose bytes were not kept for the gate is not decoded`() {
        // What a read would do if DG11 were parsed without keeping its bytes:
        // the issuer's own DG11 is then withheld as unverified.
        val issuer = TestDocuments.pki()
        val gate = gateFor(issuer, issuer, read = mapOf(2 to withDg11.getValue(2)))
        assertNull(gate.decode(ChipImage.PROOF_OF_CITIZENSHIP) { bitmap() })
        assertEquals(listOf(UndecodedImage(ChipImage.PROOF_OF_CITIZENSHIP, Reason.UNVERIFIED)), gate.undecodedImages)
    }

    /** A PNG whose header claims [width] x [height]; see ImageDecoderSizeTest. */
    private fun pngClaiming(width: Int, height: Int): ByteArray = ImageDecoderSizeTest.pngHeader(width, height)
}
