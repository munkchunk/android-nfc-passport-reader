package io.github.munkchunk.passportreader.mapping

import io.github.munkchunk.passportreader.model.CertificateDetails
import io.github.munkchunk.passportreader.model.CertificateRole
import io.github.munkchunk.passportreader.model.DataGroupHash
import io.github.munkchunk.passportreader.model.VerificationReport
import io.github.munkchunk.passportreader.verification.VerificationState
import java.security.MessageDigest
import java.security.cert.X509Certificate
import javax.security.auth.x500.X500Principal

/* --- Certificate helpers --- */

private fun ByteArray.toHex(): String = joinToString("") { "%02X".format(it) }

private fun fingerprint(bytes: ByteArray, alg: String) =
    MessageDigest.getInstance(alg).digest(bytes).toHex()

/**
 * The C attribute of a distinguished name.
 *
 * Matched against the RFC 2253 rendering with an escape-aware pattern, not a
 * split on commas: that format escapes commas inside values as `\,`, so a
 * naive split mis-parses any DN containing one. javax.naming.ldap.LdapName
 * would parse this properly but is not available on Android.
 */
private fun X500Principal.countryOrNull(): String? =
    getName(X500Principal.RFC2253)
        .let { dn -> Regex("""(?:^|,)\s*C=((?:\\.|[^,\\])*)""").find(dn)?.groupValues?.get(1) }
        ?.replace("\\", "")
        ?.trim()
        ?.takeIf { it.isNotEmpty() }
        ?.uppercase()

internal fun X509Certificate.toDetails(role: CertificateRole): CertificateDetails {
    val key = describeKey()
    return CertificateDetails(
        role               = role,
        subjectDn          = subjectX500Principal.getName(X500Principal.RFC2253),
        issuerDn           = issuerX500Principal.getName(X500Principal.RFC2253),
        subjectCountry     = subjectX500Principal.countryOrNull(),
        serialNumberHex    = serialNumber.toString(16).uppercase(),
        validFromEpochMs   = notBefore.time,
        validUntilEpochMs  = notAfter.time,
        publicKeyAlgorithm = key.algorithm,
        keySizeBits        = key.bits,
        ecCurve            = key.curve,
        signatureAlgorithm = sigAlgName,
        sha256Fingerprint  = fingerprint(encoded, "SHA-256"),
        sha1Fingerprint    = fingerprint(encoded, "SHA-1"),
    )
}

/**
 * The role of the certificate at [index] in a chain of [size], document signer
 * first. A chain that reached a trust anchor ends with it, and any between are
 * link certificates. One that did not holds the document signer alone, so the
 * first certificate is always the document signer, never the anchor.
 */
internal fun chainRole(index: Int, size: Int): CertificateRole = when {
    index == 0        -> CertificateRole.DOCUMENT_SIGNER
    index == size - 1 -> CertificateRole.CSCA
    else              -> CertificateRole.LINK
}

/* --- VerificationState -> VerificationReport --- */

internal fun VerificationState.toReport(): VerificationReport {
    val chain = certificateChain?.let { certs ->
        certs.mapIndexed { i, c -> (c as X509Certificate).toDetails(chainRole(i, certs.size)) }
    }

    val hashes = hashResults?.map { (dg, r) ->
        DataGroupHash(
            dataGroup   = dg,
            expectedHex = r.storedHash?.toHex().orEmpty(),
            actualHex   = r.computedHash?.toHex(),
            matches     = r.isMatch,
        )
    }

    return VerificationReport(
        basicAccessControl     = bac,
        pace                   = sac,
        documentSignature      = ds,
        certificateChain       = cs,
        dataGroupHashes        = ht,
        chipAuthentication     = ca,
        activeAuthentication   = aa,
        terminalAuthentication = eac,
        hashes                 = hashes,
        chainCertificates      = chain,
    )
}
