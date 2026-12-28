package io.github.munkchunk.passportreader.utils

import org.bouncycastle.asn1.ASN1Integer
import org.bouncycastle.asn1.ASN1ObjectIdentifier
import org.bouncycastle.asn1.DERSequence
import org.bouncycastle.asn1.DERSet
import org.bouncycastle.asn1.pkcs.DHParameter
import org.bouncycastle.asn1.pkcs.PKCSObjectIdentifiers
import org.bouncycastle.asn1.x509.AlgorithmIdentifier
import org.bouncycastle.asn1.x509.SubjectPublicKeyInfo
import org.bouncycastle.crypto.agreement.DHStandardGroups
import org.bouncycastle.crypto.params.DHParameters
import org.jmrtd.Util
import org.jmrtd.lds.SecurityInfo
import org.jmrtd.lds.icao.DG14File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigInteger
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.PublicKey
import java.security.spec.ECGenParameterSpec
import javax.crypto.interfaces.DHPublicKey
import javax.crypto.spec.DHParameterSpec
import javax.crypto.spec.DHPublicKeySpec

/**
 * Which of DG14's DH keys are safe to agree a key with (RFC 2631 §2.1.5).
 * The groups are the standard ones and the keys are made here; no document data.
 */
class DhKeyCheckTest {

    private val standardGroups = mapOf(
        "1024/160" to Util.RFC5114_1024_160,
        "2048/224" to Util.RFC5114_2048_224,
        "2048/256" to Util.RFC5114_2048_256,
    )

    /** RFC 3526's 2048-bit group, which is not among ICAO 9303-11's Table 12. */
    private val otherGroup = DHStandardGroups.rfc3526_2048

    private fun key(group: DHParameters, y: BigInteger): PublicKey =
        KeyFactory.getInstance("DH").generatePublic(DHPublicKeySpec(y, group.p, group.g))

    private fun DHParameters.publicValue(): BigInteger = g.modPow(BigInteger.valueOf(PRIVATE_VALUE), p)

    @Test
    fun `a key in each standard group is safe`() {
        for ((name, group) in standardGroups) {
            assertTrue(name, isSafeForKeyAgreement(key(group, group.publicValue())))
        }
    }

    @Test
    fun `a value outside 2 to p-2 is not safe in any group`() {
        for ((name, group) in standardGroups + ("RFC 3526" to otherGroup)) {
            val p = group.p
            val values = mapOf(
                "0" to BigInteger.ZERO, "1" to BigInteger.ONE,
                "p-1" to p - BigInteger.ONE, "p" to p, "p+1" to p + BigInteger.ONE,
            )
            for ((label, y) in values) assertFalse("$name, y = $label", isSafeForKeyAgreement(key(group, y)))
        }
    }

    @Test
    fun `a value outside a standard group's subgroup is not safe`() {
        for ((name, group) in standardGroups) {
            assertFalse("$name, y = 2", isSafeForKeyAgreement(key(group, BigInteger.TWO)))
            val pMinus2 = group.p - BigInteger.TWO
            assertFalse("$name, y = p-2", isSafeForKeyAgreement(key(group, pMinus2)))
        }
    }

    @Test
    fun `a key in a group that is not a standard one is safe`() {
        assertTrue(isSafeForKeyAgreement(key(otherGroup, otherGroup.publicValue())))
    }

    @Test
    fun `a group too large to compute in is not safe`() {
        val atLimit = BigInteger.ONE.shiftLeft(MAX_BITS - 1) + BigInteger.ONE
        val overLimit = BigInteger.ONE.shiftLeft(MAX_BITS) + BigInteger.ONE
        for ((p, safe) in listOf(atLimit to true, overLimit to false)) {
            val key = handMadeKey(DHParameterSpec(p, BigInteger.TWO))
            assertEquals("${p.bitLength()} bits", safe, isSafeForKeyAgreement(key))
        }
    }

    @Test
    fun `a DH key without parameters is not safe`() {
        assertFalse(isSafeForKeyAgreement(handMadeKey(null)))
    }

    /** A key no provider need accept, so it is not made by one. */
    private fun handMadeKey(group: DHParameterSpec?) = object : DHPublicKey {
        override fun getY(): BigInteger = BigInteger.TEN
        override fun getParams(): DHParameterSpec? = group
        override fun getAlgorithm() = "DH"
        override fun getFormat(): String? = null
        override fun getEncoded(): ByteArray? = null
    }

    @Test
    fun `an elliptic curve key is left to its decoder`() {
        val key = KeyPairGenerator.getInstance("EC")
            .apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair().public
        assertTrue(isSafeForKeyAgreement(key))
    }

    @Test
    fun `keys are judged the same as DG14File parses them`() {
        val group = Util.RFC5114_1024_160
        assertTrue(isSafeForKeyAgreement(checkNotNull(parsedFromDg14(group, group.publicValue()))))
        for (y in listOf(BigInteger.ONE, BigInteger.TWO, group.p - BigInteger.ONE)) {
            // Refused when it is parsed or by the check: either way it is not used.
            val key = parsedFromDg14(group, y)
            assertFalse("y = ${y.toString(HEX).take(8)}", key != null && isSafeForKeyAgreement(key))
        }
    }

    private fun parsedFromDg14(group: DHParameters, y: BigInteger): PublicKey? {
        val algorithm = AlgorithmIdentifier(PKCSObjectIdentifiers.dhKeyAgreement, DHParameter(group.p, group.g, 0))
        val info = DERSequence(
            arrayOf(ASN1ObjectIdentifier(SecurityInfo.ID_PK_DH), SubjectPublicKeyInfo(algorithm, ASN1Integer(y)))
        )
        val content = DERSet(info).encoded
        val length = byteArrayOf(0x82.toByte(), (content.size shr Byte.SIZE_BITS).toByte(), content.size.toByte())
        val dg14 = DG14File((byteArrayOf(DG14_TAG) + length + content).inputStream())
        return chipAuthenticationPlan(dg14.securityInfos).single().publicKey
    }

    private companion object {
        const val PRIVATE_VALUE = 0x1234_5678_9ABCL
        const val DG14_TAG: Byte = 0x6E
        const val HEX = 16
        const val MAX_BITS = 8192
    }
}
