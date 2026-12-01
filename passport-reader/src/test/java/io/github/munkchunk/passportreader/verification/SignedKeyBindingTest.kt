package io.github.munkchunk.passportreader.verification

import io.github.munkchunk.passportreader.model.CheckResult
import io.github.munkchunk.passportreader.model.CheckVerdict
import io.github.munkchunk.passportreader.trust.CscaTrustStore
import io.github.munkchunk.passportreader.verification.TestDocuments.DATA_GROUPS
import io.github.munkchunk.passportreader.verification.TestDocuments.FakeChip
import io.github.munkchunk.passportreader.verification.TestDocuments.NOW
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Chip Authentication through DG14 is judged against the DG14 that EF.SOd
 * signs: the protocol completing proves only that the chip holds the private
 * key for whatever DG14 it showed.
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
    }

    @Test
    fun `a chip showing one DG14 to chip authentication and the signed one to the hash check fails`() {
        // Holds whether or not the chip reader re-reads the file: the bytes
        // chip authentication used are compared with the bytes that were hashed.
        val pki = TestDocuments.pki()
        val result = bind(cloneDg14, passive(pki.trustStore(), TestDocuments.securityObject(pki)))
        assertEquals(result?.reason, CheckVerdict.FAILED, result?.verdict)
    }

    @Test
    fun `a DG14 that EF_SOd does not list fails`() {
        val pki = TestDocuments.pki()
        val withoutDg14 = DATA_GROUPS - 14
        val sod = TestDocuments.securityObject(pki, groups = withoutDg14)
        val result = bind(cloneDg14, passive(pki.trustStore(), sod, withoutDg14))
        assertEquals(result?.reason, CheckVerdict.FAILED, result?.verdict)
    }

    @Test
    fun `an EF_SOd whose signature does not verify fails`() {
        val pki = TestDocuments.pki()
        val sod = TestDocuments.securityObject(pki, signWith = TestDocuments.ecKeys().private)
        val result = bind(signedDg14, passive(pki.trustStore(), sod))
        assertEquals(result?.reason, CheckVerdict.FAILED, result?.verdict)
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
}
