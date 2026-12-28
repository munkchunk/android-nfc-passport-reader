package io.github.munkchunk.passportreader.utils

import org.jmrtd.lds.PACEInfo
import org.jmrtd.lds.SecurityInfo
import java.math.BigInteger

/**
 * The PACE variants to try, in order, out of those EF.CardAccess offers.
 *
 * The order is this library's, because CardAccessFile returns a set and keeps
 * no order of its own: the Chip Authentication Mapping first, as it also proves
 * the chip genuine, then the Integrated Mapping, then the Generic Mapping; ECDH
 * before DH; then the strongest cipher.
 *
 * A variant that cannot run is left out, so that no time is spent retrying it.
 * That is one whose parameter ID is absent or not in ICAO 9303-11 Table 12,
 * whose group is of the other kind than its protocol's key agreement, or that
 * has the Integrated Mapping on NIST P-224, which the table rules out.
 */
internal fun paceVariantsToTry(offered: Collection<PACEInfo>): List<PACEInfo> =
    PACE_FAMILIES.flatMap { family ->
        family.protocolOids.flatMap { oid ->
            offered.filter { it.objectIdentifier == oid && it.parameterId in family.parameterIds }
        }
    }

/** The protocols of one mapping and key agreement, strongest cipher first, and the groups they can use. */
private class PaceFamily(val parameterIds: Set<BigInteger>, val protocolOids: List<String>)

private val DH_GROUPS: Set<BigInteger> =
    (PACEInfo.PARAM_ID_GFP_1024_160..PACEInfo.PARAM_ID_GFP_2048_256).toParameterIds()
private val EC_GROUPS: Set<BigInteger> =
    (PACEInfo.PARAM_ID_ECP_NIST_P192_R1..PACEInfo.PARAM_ID_ECP_NIST_P521_R1).toParameterIds()
private val NIST_P224: BigInteger = BigInteger.valueOf(PACEInfo.PARAM_ID_ECP_NIST_P224_R1.toLong())

private fun IntRange.toParameterIds(): Set<BigInteger> = map { BigInteger.valueOf(it.toLong()) }.toSet()

/** ICAO 9303-11 §9.2.1's protocols, in the order to try them. */
private val PACE_FAMILIES = listOf(
    PaceFamily(
        EC_GROUPS,
        listOf(
            SecurityInfo.ID_PACE_ECDH_CAM_AES_CBC_CMAC_256,
            SecurityInfo.ID_PACE_ECDH_CAM_AES_CBC_CMAC_192,
            SecurityInfo.ID_PACE_ECDH_CAM_AES_CBC_CMAC_128,
        )
    ),
    PaceFamily(
        EC_GROUPS - NIST_P224,
        listOf(
            SecurityInfo.ID_PACE_ECDH_IM_AES_CBC_CMAC_256,
            SecurityInfo.ID_PACE_ECDH_IM_AES_CBC_CMAC_192,
            SecurityInfo.ID_PACE_ECDH_IM_AES_CBC_CMAC_128,
            SecurityInfo.ID_PACE_ECDH_IM_3DES_CBC_CBC,
        )
    ),
    PaceFamily(
        DH_GROUPS,
        listOf(
            SecurityInfo.ID_PACE_DH_IM_AES_CBC_CMAC_256,
            SecurityInfo.ID_PACE_DH_IM_AES_CBC_CMAC_192,
            SecurityInfo.ID_PACE_DH_IM_AES_CBC_CMAC_128,
            SecurityInfo.ID_PACE_DH_IM_3DES_CBC_CBC,
        )
    ),
    PaceFamily(
        EC_GROUPS,
        listOf(
            SecurityInfo.ID_PACE_ECDH_GM_AES_CBC_CMAC_256,
            SecurityInfo.ID_PACE_ECDH_GM_AES_CBC_CMAC_192,
            SecurityInfo.ID_PACE_ECDH_GM_AES_CBC_CMAC_128,
            SecurityInfo.ID_PACE_ECDH_GM_3DES_CBC_CBC,
        )
    ),
    PaceFamily(
        DH_GROUPS,
        listOf(
            SecurityInfo.ID_PACE_DH_GM_AES_CBC_CMAC_256,
            SecurityInfo.ID_PACE_DH_GM_AES_CBC_CMAC_192,
            SecurityInfo.ID_PACE_DH_GM_AES_CBC_CMAC_128,
            SecurityInfo.ID_PACE_DH_GM_3DES_CBC_CBC,
        )
    ),
)
