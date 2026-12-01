package io.github.munkchunk.passportreader.verification

import io.github.munkchunk.passportreader.model.CheckResult
import io.github.munkchunk.passportreader.model.CheckVerdict
import io.github.munkchunk.passportreader.utils.NfcLog

/**
 * Holds a chip's proof of its key to the key the issuer signed.
 *
 * Chip Authentication and Active Authentication show only that the chip holds
 * the private key for the public key it presented. That says the chip is
 * genuine only when the public key is the issuer's: in a data group whose
 * exact bytes Passive Authentication hashed and matched, under an EF.SOd whose
 * signature and certificate chain both held. A clone can present a key of its
 * own and prove it perfectly well.
 *
 * The comparison is with the bytes that were hashed, never with a second read
 * of the file, so a chip that answers one read differently from another gains
 * nothing.
 */
internal object SignedKeyBinding {

    private const val TAG = "CHIP_AUTH"
    private const val AA_TAG = "ActiveAuthentication"
    private const val DG14 = 14
    private const val DG15 = 15

    /**
     * The chip authentication verdict once Passive Authentication is known:
     * DG14's Chip Authentication held to the signed DG14, then combined with
     * PACE-CAM's verdict when the session used it. The order matters: PACE-CAM
     * is judged against EF.CardSecurity, not DG14, so its success must not be
     * judged again against DG14.
     *
     * @param provisional what the read path recorded when DG14's protocol ran;
     *   anything but SUCCEEDED, and null, is taken as it is
     * @param usedDg14 DG14 exactly as read for Chip Authentication
     * @param chipAuthenticationMapping PACE-CAM's verdict; null when PACE-CAM
     *   was not used
     * @return for DG14, SUCCEEDED when [usedDg14] is the signed DG14 and
     *   EF.SOd's signature and chain held; FAILED when it is not, or the
     *   signature failed; NOT_CHECKED when the signature held but the chain
     *   could not be built, which says nothing about the chip. Then
     *   [ChipAuthenticationMapping.combine] with PACE-CAM's verdict.
     */
    fun chipAuthentication(
        provisional: CheckResult?,
        usedDg14: ByteArray?,
        passive: PassiveAuthResult,
        chipAuthenticationMapping: CheckResult? = null,
    ): CheckResult? {
        val dg14 = boundDg14(provisional, usedDg14, passive)
        return chipAuthenticationMapping?.let { ChipAuthenticationMapping.combine(it, dg14) } ?: dg14
    }

    private fun boundDg14(provisional: CheckResult?, usedDg14: ByteArray?, passive: PassiveAuthResult): CheckResult? {
        if (provisional?.verdict != CheckVerdict.SUCCEEDED) return provisional
        val signed = passive.hashes[DG14]?.verifiedContent
        return when {
            passive.ds.verdict != CheckVerdict.SUCCEEDED ->
                failed("CA: ${passive.ds.reason}, so DG14's key is not the issuer's")
            signed == null -> failed("CA: DG14 is not as EF.SOd signs it")
            usedDg14 == null || !usedDg14.contentEquals(signed) ->
                failed("CA: the chip proved a key that is not in the signed DG14")
            passive.cs.verdict != CheckVerdict.SUCCEEDED ->
                notChecked("CA: the chip proved DG14's key, but DG14's issuer is not verified")
            else -> CheckResult(CheckVerdict.SUCCEEDED, "Chip authenticated with the key DG14 signs")
        }
    }

    /**
     * Active Authentication against the key in the DG15 Passive Authentication
     * hashed, and only when that key is the issuer's: no challenge is sent
     * otherwise, since the answer could prove nothing. An EC key takes its
     * signature algorithm from the signed DG14.
     *
     * @return FAILED when DG15 is not as EF.SOd signs it or EF.SOd's signature
     *   did not verify; NOT_CHECKED when the signature held but the chain could
     *   not be built; otherwise the outcome of the challenge
     */
    fun activeAuthentication(
        passive: PassiveAuthResult,
        source: DocumentSource,
        verifier: ActiveAuthentication = ActiveAuthentication(),
    ): CheckResult {
        val signed = passive.hashes[DG15]?.verifiedContent
        return when {
            passive.ds.verdict != CheckVerdict.SUCCEEDED ->
                failed("AA: ${passive.ds.reason}, so DG15's key is not the issuer's", AA_TAG)
            signed == null -> failed("AA: DG15 is not as EF.SOd signs it", AA_TAG)
            passive.cs.verdict != CheckVerdict.SUCCEEDED ->
                notChecked("AA: DG15's issuer is not verified, so its key was not tried", AA_TAG)
            else -> verifier.verify(signed, passive.hashes[DG14]?.verifiedContent, source)
        }
    }

    private fun failed(reason: String, tag: String = TAG): CheckResult {
        NfcLog.w(tag, reason)
        return CheckResult(CheckVerdict.FAILED, reason)
    }

    private fun notChecked(reason: String, tag: String = TAG): CheckResult {
        NfcLog.w(tag, reason)
        return CheckResult(CheckVerdict.NOT_CHECKED, reason)
    }
}
