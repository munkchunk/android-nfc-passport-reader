package io.github.munkchunk.passportreader.mapping

import java.security.PublicKey
import java.security.cert.X509Certificate
import java.security.interfaces.ECPublicKey
import java.security.interfaces.RSAPublicKey
import org.bouncycastle.asn1.ASN1Integer
import org.bouncycastle.asn1.ASN1ObjectIdentifier
import org.bouncycastle.asn1.ASN1Sequence
import org.bouncycastle.asn1.edec.EdECObjectIdentifiers
import org.bouncycastle.asn1.pkcs.PKCSObjectIdentifiers
import org.bouncycastle.asn1.x509.Certificate
import org.bouncycastle.asn1.x509.SubjectPublicKeyInfo
import org.bouncycastle.asn1.x9.ECNamedCurveTable
import org.bouncycastle.asn1.x9.X9ECParameters
import org.bouncycastle.asn1.x9.X9ObjectIdentifiers

/** What a certificate's key is, whether or not it can be used. */
internal class KeyDescription(val algorithm: String, val bits: Int?, val curve: String?)

/**
 * The certificate's key, described. BouncyCastle throws, or gives no key, for
 * one it cannot use: an EC key without a curve it knows, an RSA modulus it
 * refuses, an algorithm it has no code for. That fails the signature check, but
 * must not cost the report, so such a key is described from its encoding.
 */
internal fun X509Certificate.describeKey(): KeyDescription {
    val key = try {
        publicKey
    } catch (@Suppress("TooGenericExceptionCaught", "SwallowedException") e: Exception) {
        // Deliberately broad: whatever is wrong with the key, its encoding is described instead.
        null
    }
    return if (key != null) {
        KeyDescription(key.algorithm, keySizeBitsOrNull(key), ecCurveNameOrNull(key.encoded))
    } else {
        describe(Certificate.getInstance(encoded).subjectPublicKeyInfo)
    }
}

private fun keySizeBitsOrNull(key: PublicKey): Int? = try {
    when (key) {
        is RSAPublicKey -> key.modulus.bitLength()
        is ECPublicKey  -> key.params.curve.field.fieldSize
        else            -> null
    }
} catch (_: Throwable) { null }

private fun describe(key: SubjectPublicKeyInfo): KeyDescription {
    val oid = key.algorithm.algorithm
    val curve = ecCurveNameOrNull(key.encoded)
    val bits = when (oid) {
        X9ObjectIdentifiers.id_ecPublicKey -> curve?.let { ECNamedCurveTable.getByName(it)?.curve?.fieldSize }
        PKCSObjectIdentifiers.rsaEncryption, PKCSObjectIdentifiers.id_RSASSA_PSS -> modulusBitsOrNull(key)
        else -> null
    }
    return KeyDescription(KEY_ALGORITHM_NAMES[oid] ?: oid.id, bits, curve)
}

private fun modulusBitsOrNull(key: SubjectPublicKeyInfo): Int? = try {
    // An RSAPublicKey (RFC 8017 §A.1.1), whose first INTEGER is the modulus.
    ASN1Integer.getInstance(ASN1Sequence.getInstance(key.parsePublicKey()).getObjectAt(0)).positiveValue.bitLength()
} catch (_: Exception) { null }

/** The names BouncyCastle's keys give their algorithms, for a key it would not build. */
private val KEY_ALGORITHM_NAMES = mapOf(
    X9ObjectIdentifiers.id_ecPublicKey to "EC",
    PKCSObjectIdentifiers.rsaEncryption to "RSA",
    PKCSObjectIdentifiers.id_RSASSA_PSS to "RSASSA-PSS",
    X9ObjectIdentifiers.id_dsa to "DSA",
    EdECObjectIdentifiers.id_X25519 to "X25519",
    EdECObjectIdentifiers.id_X448 to "X448",
    EdECObjectIdentifiers.id_Ed25519 to "Ed25519",
    EdECObjectIdentifiers.id_Ed448 to "Ed448",
)

/**
 * The standard name of an EC key's curve, such as "brainpoolP256r1", from its
 * DER SubjectPublicKeyInfo; null for a non-EC key or an unrecognised curve.
 *
 * Read from the encoding because ECParameterSpec has no name to give: its
 * toString is an object identity on Android.
 * ICAO certificates often carry the domain parameters explicitly rather than
 * by OID, so explicit parameters are matched against every curve BouncyCastle
 * knows, and the match reported under its canonical name.
 */
internal fun ecCurveNameOrNull(subjectPublicKeyInfo: ByteArray): String? = try {
    val algorithm = SubjectPublicKeyInfo.getInstance(subjectPublicKeyInfo).algorithm
    if (algorithm.algorithm != X9ObjectIdentifiers.id_ecPublicKey) {
        null
    } else {
        when (val parameters = algorithm.parameters?.toASN1Primitive()) {
            is ASN1ObjectIdentifier -> ECNamedCurveTable.getName(parameters)
            is ASN1Sequence -> namedCurveMatching(X9ECParameters.getInstance(parameters))
            else -> null // implicitlyCA: the curve is not in the key at all
        }
    }
} catch (_: Exception) { null }

private fun namedCurveMatching(explicit: X9ECParameters): String? =
    ECNamedCurveTable.getNames().asSequence()
        .map { it as String }
        .firstOrNull { name ->
            val named = ECNamedCurveTable.getByName(name)
            named != null && named.curve == explicit.curve && named.g == explicit.g && named.n == explicit.n
        }
        // Aliases share an OID; report the name that OID is registered under.
        ?.let { name -> ECNamedCurveTable.getOID(name)?.let(ECNamedCurveTable::getName) ?: name }
