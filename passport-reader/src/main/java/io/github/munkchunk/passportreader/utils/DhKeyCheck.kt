package io.github.munkchunk.passportreader.utils

import org.bouncycastle.crypto.params.DHParameters
import org.jmrtd.Util
import java.math.BigInteger
import java.security.PublicKey
import javax.crypto.interfaces.DHPublicKey
import javax.crypto.spec.DHParameterSpec

/**
 * Whether a Chip Authentication key from DG14 is safe to agree a key with.
 * It has to be asked before anything is sent: JMRTD sends the reader's key
 * first and refuses a bad one only when it computes the secret, by which time
 * the chip has changed its session keys and the rest of the read fails.
 *
 * A DH value must lie in 2 to p-2 and, in one of the groups of ICAO 9303-11
 * Table 12, in the subgroup of order q (RFC 2631 §2.1.5). Another group is
 * accepted, as §9.5.1 only recommends the standard ones, but its q is not
 * known, so only the range is checked. The size limit bounds the time one key
 * can take, as DG14 has not been verified yet. It does not bound how many keys
 * DG14 lists.
 *
 * An elliptic curve key is always accepted here, because one that is not on
 * its curve does not decode.
 */
internal fun isSafeForKeyAgreement(key: PublicKey): Boolean =
    key !is DHPublicKey || key.params?.let { isValidDhValue(key.y, it) } == true

private fun isValidDhValue(y: BigInteger, group: DHParameterSpec): Boolean {
    val p = group.p
    val inRange = p.bitLength() <= MAX_DH_BITS && y >= TWO && y <= p - TWO
    val standard = STANDARD_DH_GROUPS.find { it.p == p && it.g == group.g }
    return inRange && (standard == null || y.modPow(standard.q, p) == BigInteger.ONE)
}

/** The largest of the usual MODP groups (RFC 3526). */
private const val MAX_DH_BITS = 8192

/** BigInteger.TWO needs API level 33. */
private val TWO = BigInteger.valueOf(2)

/** Table 12's groups 0, 1 and 2, from RFC 5114. */
private val STANDARD_DH_GROUPS: List<DHParameters> =
    listOf(Util.RFC5114_1024_160, Util.RFC5114_2048_224, Util.RFC5114_2048_256)
