package io.github.munkchunk.passportreader.utils

import org.bouncycastle.asn1.ASN1Integer
import org.bouncycastle.asn1.ASN1ObjectIdentifier
import org.bouncycastle.asn1.DERSequence
import org.bouncycastle.asn1.DERSet
import org.jmrtd.lds.CardAccessFile
import org.jmrtd.lds.PACEInfo
import org.junit.Assert.assertEquals
import org.junit.Test
import java.math.BigInteger

/**
 * Which PACE variants are tried, and in what order. The object identifiers are
 * written out from ICAO 9303-11 §9.2.1 and the parameter IDs from Table 12.
 */
class PaceVariantsTest {

    private fun variant(protocol: String, parameterId: Int) = PACEInfo("$ID_PACE.$protocol", 2, parameterId)

    /** Every protocol, in the order expected, each with a group it can use. */
    private val everyProtocol = listOf(
        variant("6.4", P256), variant("6.3", P256), variant("6.2", P256),
        variant("4.4", P256), variant("4.3", P256), variant("4.2", P256), variant("4.1", P256),
        variant("3.4", MODP_2048), variant("3.3", MODP_2048), variant("3.2", MODP_2048), variant("3.1", MODP_2048),
        variant("2.4", P256), variant("2.3", P256), variant("2.2", P256), variant("2.1", P256),
        variant("1.4", MODP_2048), variant("1.3", MODP_2048), variant("1.2", MODP_2048), variant("1.1", MODP_2048),
    )

    @Test
    fun `mapping, then key agreement, then cipher decide the order, whatever order they come in`() {
        assertEquals(everyProtocol, paceVariantsToTry(everyProtocol))
        assertEquals(everyProtocol, paceVariantsToTry(everyProtocol.reversed()))
        assertEquals(everyProtocol, paceVariantsToTry(everyProtocol.sortedBy { it.hashCode() }))
    }

    /** JMRTD returns these two GM first, whichever is first in the file. */
    @Test
    fun `CAM is tried before GM when read from EF_CardAccess`() {
        for (protocols in listOf(listOf("6.2", "2.2"), listOf("2.2", "6.2"))) {
            val file = DERSet(
                protocols.map {
                    DERSequence(
                        arrayOf(ASN1ObjectIdentifier("$ID_PACE.$it"), ASN1Integer(2), ASN1Integer(P256.toLong()))
                    )
                }.toTypedArray()
            )
            val offered = CardAccessFile(file.encoded.inputStream()).securityInfos.filterIsInstance<PACEInfo>()
            assertEquals(
                listOf("$ID_PACE.6.2", "$ID_PACE.2.2"),
                paceVariantsToTry(offered).map { it.objectIdentifier }
            )
        }
    }

    @Test
    fun `variants that differ only in their group keep the order they come in`() {
        val offered = listOf(variant("2.4", BRAINPOOL_P256), variant("2.4", P256))
        assertEquals(offered, paceVariantsToTry(offered))
        assertEquals(offered.reversed(), paceVariantsToTry(offered.reversed()))
    }

    @Test
    fun `an unknown or absent parameter ID is left out`() {
        val usable = variant("2.2", P256)
        for (id in listOf(-1, 3, 7, 19, 31, 99)) {
            assertEquals("ID $id", listOf(usable), paceVariantsToTry(listOf(variant("2.4", id), usable)))
        }
        val absent = PACEInfo("$ID_PACE.2.4", 2, null as BigInteger?)
        assertEquals(listOf(usable), paceVariantsToTry(listOf(absent, usable)))
    }

    @Test
    fun `each protocol runs only in the groups of its key agreement`() {
        val dh = 0..2
        val ec = 8..18
        val expected = mapOf("1.4" to dh, "2.4" to ec, "3.4" to dh, "4.4" to ec - P224, "6.4" to ec)
        for ((protocol, ids) in expected) {
            val tried = paceVariantsToTry((0..31).map { variant(protocol, it) }).map { it.parameterId.toInt() }
            assertEquals(protocol, ids.toList(), tried)
        }
    }

    @Test
    fun `nothing is tried when no variant can run`() {
        assertEquals(emptyList<PACEInfo>(), paceVariantsToTry(listOf(variant("2.4", MODP_2048), variant("4.4", P224))))
        assertEquals(emptyList<PACEInfo>(), paceVariantsToTry(emptyList()))
    }

    private companion object {
        const val ID_PACE = "0.4.0.127.0.7.2.2.4"
        const val MODP_2048 = 2
        const val P224 = 10
        const val P256 = 12
        const val BRAINPOOL_P256 = 13
    }
}
