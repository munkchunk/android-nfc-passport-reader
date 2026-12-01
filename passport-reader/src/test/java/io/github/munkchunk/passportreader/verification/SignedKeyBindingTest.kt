package io.github.munkchunk.passportreader.verification

import io.github.munkchunk.passportreader.model.CheckResult
import io.github.munkchunk.passportreader.model.CheckVerdict
import io.github.munkchunk.passportreader.trust.CscaTrustStore
import io.github.munkchunk.passportreader.verification.TestDocuments.DATA_GROUPS
import io.github.munkchunk.passportreader.verification.TestDocuments.FakeChip
import io.github.munkchunk.passportreader.verification.TestDocuments.NOW
import org.junit.Assert.assertEquals
import java.security.KeyPair
import java.security.PublicKey
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Chip Authentication and Active Authentication are judged against the key
 * EF.SOd signs: either protocol succeeding proves only that the chip holds
 * the private key for whatever DG14 or DG15 it showed.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class SignedKeyBindingTest {

    private val completed = CheckResult(CheckVerdict.SUCCEEDED, "CA completed; awaiting Passive Authentication")
    private val signedDg14 = DATA_GROUPS.getValue(14)

    /** A DG14 the issuer never signed: a clone's, carrying a key of its own. */
    private val cloneDg14 = TestDocuments.dg14WithEcdsaSha256()

    private fun passive(
        trust: CscaTrustStore,
        sod: ByteArray,
        chipGroups: Map<Int, ByteArray> = DATA_GROUPS,
    ) = PassiveAuthentication(trust, now = { NOW }).verify(sod, FakeChip.holding(chipGroups), false)

    private fun bind(usedDg14: ByteArray?, passive: PassiveAuthResult, provisional: CheckResult? = completed) =
        SignedKeyBinding.chipAuthentication(provisional, usedDg14, passive)

    @Test
    fun `a chip proving the key in the signed DG14 is authenticated`() {
        val pki = TestDocuments.pki()
        val result = bind(signedDg14, passive(pki.trustStore(), TestDocuments.securityObject(pki)))
        assertEquals(result?.reason, CheckVerdict.SUCCEEDED, result?.verdict)
    }

    @Test
    fun `a clone whose DG14 carries its own key fails, though the protocol completed`() {
        val pki = TestDocuments.pki()
        val clone = DATA_GROUPS + (14 to cloneDg14)
        val result = bind(cloneDg14, passive(pki.trustStore(), TestDocuments.securityObject(pki), clone))
        assertEquals(result?.reason, CheckVerdict.FAILED, result?.verdict)
        assertEquals("CA: DG14 is not as EF.SOd signs it", result?.reason)
    }

    @Test
    fun `a chip showing one DG14 to chip authentication and the signed one to the hash check fails`() {
        // Holds whether or not the chip reader re-reads the file: the bytes
        // chip authentication used are compared with the bytes that were hashed.
        val pki = TestDocuments.pki()
        val result = bind(cloneDg14, passive(pki.trustStore(), TestDocuments.securityObject(pki)))
        assertEquals(result?.reason, CheckVerdict.FAILED, result?.verdict)
        assertEquals("CA: the chip proved a key that is not in the signed DG14", result?.reason)
    }

    @Test
    fun `a DG14 that EF_SOd does not list fails`() {
        val pki = TestDocuments.pki()
        val withoutDg14 = DATA_GROUPS - 14
        val sod = TestDocuments.securityObject(pki, groups = withoutDg14)
        // The DG14 used is the one a genuine document signs, so only the missing hash can fail it.
        val result = bind(signedDg14, passive(pki.trustStore(), sod, withoutDg14))
        assertEquals(result?.reason, CheckVerdict.FAILED, result?.verdict)
        assertEquals("CA: DG14 is not as EF.SOd signs it", result?.reason)
    }

    @Test
    fun `an EF_SOd whose signature does not verify fails`() {
        val pki = TestDocuments.pki()
        val sod = TestDocuments.securityObject(pki, signWith = TestDocuments.ecKeys().private)
        val result = bind(signedDg14, passive(pki.trustStore(), sod))
        assertEquals(result?.reason, CheckVerdict.FAILED, result?.verdict)
        assertTrue(result?.reason, result!!.reason!!.startsWith("CA: EF.SOd signature does not verify"))
    }

    @Test
    fun `an issuer with no trust anchor leaves the chip not checked`() {
        val issuer = TestDocuments.pki(country = "UT")
        val trusted = TestDocuments.pki(country = "ZZ")
        val result = bind(signedDg14, passive(trusted.trustStore(), TestDocuments.securityObject(issuer)))
        assertEquals(result?.reason, CheckVerdict.NOT_CHECKED, result?.verdict)
    }

    @Test
    fun `a verdict other than success is left as it was`() {
        val pki = TestDocuments.pki()
        val passive = passive(pki.trustStore(), TestDocuments.securityObject(pki))
        val failed = CheckResult(CheckVerdict.FAILED, "CA could not be completed")
        val absent = CheckResult(CheckVerdict.NOT_PRESENT, "Not offered by this chip")
        assertSame(failed, bind(signedDg14, passive, failed))
        assertSame(absent, bind(null, passive, absent))
        assertNull(bind(null, passive, null))
    }

    // ------------------------------------------------------------- PACE-CAM

    private val camPassed = CheckResult(CheckVerdict.SUCCEEDED, "Chip authenticated by PACE-CAM")
    private val camFailed = CheckResult(CheckVerdict.FAILED, "PACE-CAM: chip did not prove its signed key")
    private val camUnchecked = CheckResult(CheckVerdict.NOT_CHECKED, "PACE-CAM: EF.CardSecurity could not be read")

    @Test
    fun `PACE-CAM is combined with DG14 as held to the signed DG14, not as the protocol left it`() {
        val pki = TestDocuments.pki()
        val passive = passive(pki.trustStore(), TestDocuments.securityObject(pki))
        val clone = { cam: CheckResult -> SignedKeyBinding.chipAuthentication(completed, cloneDg14, passive, cam) }

        // PACE-CAM proved a key from a signed EF.CardSecurity; DG14's failure is reported beside it.
        val proven = clone(camPassed)
        assertEquals(CheckVerdict.SUCCEEDED, proven?.verdict)
        assertEquals("Chip authenticated by PACE-CAM; DG14 chip authentication failed", proven?.reason)
        // PACE-CAM unchecked leaves DG14's verdict, which is the bound one, not the provisional success.
        assertEquals(CheckVerdict.FAILED, clone(camUnchecked)?.verdict)
        assertEquals(CheckVerdict.FAILED, clone(camFailed)?.verdict)

        val genuine = SignedKeyBinding.chipAuthentication(completed, signedDg14, passive, camPassed)
        assertEquals("Chip authenticated by PACE-CAM and DG14", genuine?.reason)
    }

    // ------------------------------------------------- Active Authentication

    /**
     * A chip that signs challenges with [answer] and counts them. A group in
     * [afterFirstRead] is served from there on every read after the first.
     */
    private class AaChip(
        groups: Map<Int, ByteArray>,
        answer: (ByteArray) -> ByteArray,
        private val afterFirstRead: Map<Int, ByteArray> = emptyMap(),
    ) : DocumentSource {
        private val first = groups.mapValues { DataGroupRead.Bytes(it.value) }
        private val read = mutableSetOf<Int>()
        private val sign = answer
        var challenges = 0

        override fun readDataGroup(number: Int): DataGroupRead {
            val later = afterFirstRead[number]?.takeIf { number in read }
            read += number
            return later?.let { DataGroupRead.Bytes(it) } ?: first[number] ?: DataGroupRead.Refused(0x6A82)
        }

        override fun activeAuthenticate(key: PublicKey, challenge: ByteArray): ByteArray {
            challenges++
            return sign(challenge)
        }
    }

    private val genuineAa: KeyPair = TestDocuments.rsaKeys(1024)
    private val cloneAa: KeyPair = TestDocuments.rsaKeys(1024)
    private val withDg15 = DATA_GROUPS + (15 to TestDocuments.dg15(genuineAa))

    private fun activeAuthentication(trust: CscaTrustStore, sod: ByteArray, chip: AaChip) =
        SignedKeyBinding.activeAuthentication(
            PassiveAuthentication(trust, now = { NOW }).verify(sod, chip, false),
            chip,
        )

    @Test
    fun `a chip signing with the key in the signed DG15 is authenticated`() {
        val pki = TestDocuments.pki()
        val chip = AaChip(withDg15, TestDocuments.rsaChip(genuineAa))
        val result = activeAuthentication(pki.trustStore(), TestDocuments.securityObject(pki, withDg15), chip)
        assertEquals(result.reason, CheckVerdict.SUCCEEDED, result.verdict)
    }

    @Test
    fun `an EC key takes its signature algorithm from the signed DG14`() {
        val pki = TestDocuments.pki()
        val ec = TestDocuments.ecKeys()
        val groups = DATA_GROUPS + (14 to TestDocuments.dg14WithEcdsaSha256()) + (15 to TestDocuments.dg15(ec))
        val chip = AaChip(groups, TestDocuments.ecChip(ec))
        val result = activeAuthentication(pki.trustStore(), TestDocuments.securityObject(pki, groups), chip)
        assertEquals(result.reason, CheckVerdict.SUCCEEDED, result.verdict)
    }

    @Test
    fun `an EC key with a DG14 that is not as signed fails`() {
        val pki = TestDocuments.pki()
        val ec = TestDocuments.ecKeys()
        // The signed DG14 names no algorithm; the chip serves one that does, which must not be used.
        val signed = DATA_GROUPS + (15 to TestDocuments.dg15(ec))
        val served = signed + (14 to TestDocuments.dg14WithEcdsaSha256())
        val chip = AaChip(served, TestDocuments.ecChip(ec))
        val result = activeAuthentication(pki.trustStore(), TestDocuments.securityObject(pki, signed), chip)
        assertEquals(result.reason, CheckVerdict.FAILED, result.verdict)
        assertEquals("No Active Authentication info in the signed EF.DG14", result.reason)
        assertEquals(0, chip.challenges)
    }

    @Test
    fun `a clone whose DG15 carries its own key fails without being challenged`() {
        val pki = TestDocuments.pki()
        val clone = DATA_GROUPS + (15 to TestDocuments.dg15(cloneAa))
        val chip = AaChip(clone, TestDocuments.rsaChip(cloneAa))
        val result = activeAuthentication(pki.trustStore(), TestDocuments.securityObject(pki, withDg15), chip)
        assertEquals(result.reason, CheckVerdict.FAILED, result.verdict)
        assertEquals("AA: DG15 is not as EF.SOd signs it", result.reason)
        assertEquals(0, chip.challenges)
    }

    @Test
    fun `a chip showing the signed DG15 to the hash check and its own key afterwards fails`() {
        val pki = TestDocuments.pki()
        val chip = AaChip(
            withDg15,
            TestDocuments.rsaChip(cloneAa),
            afterFirstRead = mapOf(15 to TestDocuments.dg15(cloneAa)),
        )
        val result = activeAuthentication(pki.trustStore(), TestDocuments.securityObject(pki, withDg15), chip)
        assertEquals(result.reason, CheckVerdict.FAILED, result.verdict)
    }

    @Test
    fun `an EF_SOd whose signature does not verify fails AA without a challenge`() {
        val pki = TestDocuments.pki()
        val sod = TestDocuments.securityObject(pki, withDg15, signWith = TestDocuments.ecKeys().private)
        val chip = AaChip(withDg15, TestDocuments.rsaChip(genuineAa))
        val result = activeAuthentication(pki.trustStore(), sod, chip)
        assertEquals(result.reason, CheckVerdict.FAILED, result.verdict)
        assertEquals(0, chip.challenges)
    }

    @Test
    fun `an issuer with no trust anchor leaves AA not checked, without a challenge`() {
        val issuer = TestDocuments.pki(country = "UT")
        val trusted = TestDocuments.pki(country = "ZZ")
        val chip = AaChip(withDg15, TestDocuments.rsaChip(genuineAa))
        val result = activeAuthentication(trusted.trustStore(), TestDocuments.securityObject(issuer, withDg15), chip)
        assertEquals(result.reason, CheckVerdict.NOT_CHECKED, result.verdict)
        assertEquals(0, chip.challenges)
    }
}
