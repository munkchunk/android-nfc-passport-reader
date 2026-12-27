package io.github.munkchunk.passportreader.verification

import io.github.munkchunk.passportreader.crypto.BouncyCastleSupport
import io.github.munkchunk.passportreader.model.CheckResult
import io.github.munkchunk.passportreader.model.CheckVerdict
import io.github.munkchunk.passportreader.trust.CscaTrustStore
import io.github.munkchunk.passportreader.utils.NfcLog
import java.security.cert.CertPathBuilder
import java.security.cert.CertPathBuilderException
import java.security.cert.CertStore
import java.security.cert.CollectionCertStoreParameters
import java.security.cert.PKIXBuilderParameters
import java.security.cert.PKIXCertPathBuilderResult
import java.security.cert.X509CertSelector
import java.security.cert.X509Certificate
import java.util.Date
import org.bouncycastle.asn1.cms.CMSAttributes
import org.bouncycastle.asn1.cms.SignedData
import org.bouncycastle.asn1.cms.Time
import org.bouncycastle.asn1.x509.Certificate
import org.bouncycastle.cert.X509CertificateHolder
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter
import org.bouncycastle.cms.CMSSignedData
import org.bouncycastle.cms.SignerInformation
import org.bouncycastle.cms.jcajce.JcaSimpleSignerInfoVerifierBuilder

/**
 * The issuer's signature on a file the chip holds, and the certificate chain
 * behind it (ICAO 9303-11 §5.1):
 *
 * - **Document signer (DS)**: the file is a CMS SignedData (RFC 5652) whose
 *   one signature verifies under the document signer certificate it carries.
 *   That includes the `messageDigest` signed attribute matching the content,
 *   so the content itself is covered by the signature.
 * - **Certificate chain (CS)**: the document signer certificate chains to a
 *   CSCA certificate in [trustStore].
 *
 * EF.SOd is checked this way, and so is EF.CardSecurity when PACE-CAM needs
 * the chip's public key from it.
 *
 * @param now the current time. The chain is judged at the signing time,
 *   never later than this; see [validationTime].
 */
internal class DocumentSignature(
    private val trustStore: CscaTrustStore,
    private val now: () -> Date = { Date() },
) {
    private val provider = BouncyCastleSupport.provider

    /** The two verdicts, and the chain - document signer first, trust anchor last - they rest on. */
    class Result(val ds: CheckResult, val cs: CheckResult, val chain: List<X509Certificate>)

    /** Checks [signed], read from the chip as [file], which names it in every reason. */
    fun verify(signed: CMSSignedData, file: String): Result {
        val signer = checkDocumentSigner(signed, file)
        val chain = checkChain(signer.certificate, signer.signingTime)
        return Result(signer.result, chain.result, chain.certificates)
    }

    /** [signingTime] is set only when the signature verified, as only then is it the issuer's. */
    private class SignerCheck(
        val result: CheckResult,
        val certificate: X509Certificate?,
        val signingTime: Date? = null,
    )

    private fun checkDocumentSigner(signed: CMSSignedData, file: String): SignerCheck {
        // ICAO 9303-10 allows exactly one SignerInfo in EF.SOd, and BSI
        // TR-03110-3 one in EF.CardSecurity.
        val signer = signed.signerInfos.signers.singleOrNull()
        val holder = signer?.let { signerCertificate(signed, it) }
        return when {
            signer == null -> signerFailed("$file must have exactly one signer")
            holder == null -> signerFailed("No document signer certificate in $file")
            else -> verifySignature(signer, holder, file)
        }
    }

    private fun signerFailed(reason: String) = SignerCheck(CheckResult(CheckVerdict.FAILED, reason), null)

    /**
     * The certificate [signer] names, among those [signed] carries; null when
     * none is. One that cannot be read is passed over, where
     * `CMSSignedData.certificates` would refuse them all.
     */
    private fun signerCertificate(signed: CMSSignedData, signer: SignerInformation): X509CertificateHolder? =
        SignedData.getInstance(signed.toASN1Structure().content).certificates?.firstNotNullOfOrNull { entry ->
            try {
                X509CertificateHolder(Certificate.getInstance(entry)).takeIf { signer.sid.match(it) }
            } catch (@Suppress("TooGenericExceptionCaught") e: Exception) {
                // Deliberately broad: whatever is wrong with it, it cannot be shown to be the signer's.
                NfcLog.w(TAG, "Passed over a certificate that could not be read", e)
                null
            }
        }

    /**
     * The certificate is kept when the signature fails, however it fails: the
     * chain is judged on its own, so its verdict does not depend on which part
     * of the signature was wrong.
     */
    private fun verifySignature(signer: SignerInformation, holder: X509CertificateHolder, file: String): SignerCheck {
        var certificate: X509Certificate? = null
        return try {
            certificate = JcaX509CertificateConverter().setProvider(provider).getCertificate(holder)
            // Built from the public key rather than the certificate so this is
            // purely a signature check: whether the certificate was valid is
            // the chain's question, answered once, against the trust store.
            val verifier = JcaSimpleSignerInfoVerifierBuilder().setProvider(provider).build(certificate.publicKey)
            if (signer.verify(verifier)) {
                val valid = CheckResult(CheckVerdict.SUCCEEDED, "$file signature valid")
                SignerCheck(valid, certificate, signingTime(signer))
            } else {
                SignerCheck(CheckResult(CheckVerdict.FAILED, "$file signature does not verify"), certificate)
            }
        } catch (@Suppress("TooGenericExceptionCaught") e: Exception) {
            // Deliberately broad: BouncyCastle reports a messageDigest mismatch,
            // an unknown algorithm and a malformed signature as different
            // exceptions, and all mean the signature does not hold.
            NfcLog.w(TAG, "Document signer check failed for $file", e)
            SignerCheck(CheckResult(CheckVerdict.FAILED, "$file signature does not verify"), certificate)
        }
    }

    /** [cause] is why no path was built, for the log only. */
    private class ChainCheck(
        val result: CheckResult,
        val certificates: List<X509Certificate>,
        val cause: String? = null,
    )

    /**
     * Builds a path from [documentSigner] to a CSCA trust anchor with the
     * standard PKIX algorithm. The chain returned runs document signer first,
     * trust anchor last.
     *
     * Revocation is not checked: the trust store holds CSCA certificates from
     * a master list, not CRLs. Certificates must be valid at the time
     * [validationTime] gives, so a document signed while its signer
     * certificate was valid still chains after that certificate expires. A
     * chain that fails then is tried again at [now]: a signing time outside
     * the signer's validity - pre-dated, or a two-digit year read in the
     * wrong century - would otherwise fail a document that chains today.
     */
    private fun checkChain(documentSigner: X509Certificate?, signingTime: Date?): ChainCheck = when {
        documentSigner == null ->
            ChainCheck(CheckResult(CheckVerdict.FAILED, "No document signer certificate"), emptyList())
        trustStore.anchors.isEmpty() ->
            ChainCheck(CheckResult(CheckVerdict.FAILED, "No CSCA certificates loaded"), listOf(documentSigner))
        else -> {
            val current = now()
            val at = validationTime(signingTime, documentSigner, current)
            val chain = buildChain(documentSigner, at)
            val decided = if (chain.result.verdict == CheckVerdict.SUCCEEDED || at.date == current) {
                chain
            } else {
                // When neither holds, the first judgement is the one reported.
                buildChain(documentSigner, ValidationTime(current, "now"))
                    .takeIf { it.result.verdict == CheckVerdict.SUCCEEDED } ?: chain
            }
            if (decided.result.verdict == CheckVerdict.FAILED) {
                NfcLog.w(TAG, "${decided.result.reason}: ${decided.cause}")
            }
            decided
        }
    }

    /** When the chain is judged, and how the report says so. */
    private class ValidationTime(val date: Date, val described: String)

    /**
     * The signing time if the signed file carries one, otherwise the document signer
     * certificate's start date: the issuer cannot have signed before that.
     * Either way never later than [current], so a document claiming a future
     * signing time is judged as it stands today.
     */
    private fun validationTime(signingTime: Date?, documentSigner: X509Certificate, current: Date): ValidationTime {
        val chosen = signingTime?.let { ValidationTime(it, "at signing time") }
            ?: ValidationTime(documentSigner.notBefore, "when the document signer was issued")
        return if (chosen.date.after(current)) ValidationTime(current, "now") else chosen
    }

    /**
     * The signing-time attribute (RFC 5652 §11.3), which ICAO 9303-10 allows
     * but does not require; null when absent. Only called once the signature
     * has verified, so the value is already known to be a Time: BouncyCastle
     * 1.87 rejects a UTCTime whose digits do not parse when it decodes the
     * file, and `verify` throws on a value of any other type, failing the
     * signature.
     */
    private fun signingTime(signer: SignerInformation): Date? =
        signer.signedAttributes?.get(CMSAttributes.signingTime)
            ?.attrValues?.getObjectAt(0)
            ?.let { Time.getInstance(it).date }

    private fun buildChain(documentSigner: X509Certificate, at: ValidationTime): ChainCheck {
        NfcLog.d(TAG, "Judging the chain ${at.described}")
        NfcLog.personal(TAG) { "Chain judged at ${at.date}" }
        val alone = listOf(documentSigner)
        val parameters = PKIXBuilderParameters(
            trustStore.anchors,
            X509CertSelector().apply { certificate = documentSigner },
        ).apply {
            isRevocationEnabled = false
            date = at.date
            addCertStore(CertStore.getInstance("Collection", CollectionCertStoreParameters(alone), provider))
            trustStore.certStores.forEach(::addCertStore)
        }
        return try {
            val built = CertPathBuilder.getInstance("PKIX", provider).build(parameters) as PKIXCertPathBuilderResult
            // A PKIX path starts at the target and stops short of the anchor.
            val chain = built.certPath.certificates.filterIsInstance<X509Certificate>() +
                listOfNotNull(built.trustAnchor.trustedCert)
            ChainCheck(CheckResult(CheckVerdict.SUCCEEDED, "Chains to a trusted CSCA ${at.described}"), chain)
        } catch (e: CertPathBuilderException) {
            // Debug only: a retry at now may yet succeed; checkChain warns if nothing did.
            NfcLog.d(TAG, "No path from the document signer to a trust anchor ${at.described}: ${e.message}")
            ChainCheck(CheckResult(CheckVerdict.FAILED, "No chain to a trusted CSCA ${at.described}"), alone, e.message)
        }
    }

    private companion object {
        const val TAG = "PassiveAuthentication"
    }
}
