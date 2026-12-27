package io.github.munkchunk.passportreader.utils

import android.graphics.Bitmap
import io.github.munkchunk.passportreader.mapping.toBiometricEncoding
import io.github.munkchunk.passportreader.model.BiometricEncoding
import io.github.munkchunk.passportreader.model.ChipImage

import org.jmrtd.lds.icao.DG2File
import org.jmrtd.lds.icao.DG3File
import org.jmrtd.lds.icao.DG5File
import org.jmrtd.lds.icao.DG7File
import org.jmrtd.lds.ImageInfo
import org.jmrtd.lds.iso19794.FaceInfo
import org.jmrtd.lds.iso19794.FingerInfo
import org.jmrtd.lds.iso39794.FaceImageDataBlock
import org.jmrtd.lds.iso39794.FingerImageDataBlock


internal object PassportNfcUtils {

    /**
     * The face images in DG2, in either biometric encoding.
     *
     * Not [DG2File.getFaceInfos]: that returns ISO/IEC 19794 records only and
     * silently drops ISO/IEC 39794 ones, which lost the face on every 39794
     * document while the read still reported success. The sub-records carry
     * both, and each encoding's image record implements [ImageInfo], so from
     * here on the two are decoded the same way.
     */
    internal fun faceImages(dg2File: DG2File): List<ImageInfo> =
        dg2File.subRecords.flatMap { record ->
            when (record) {
                is FaceInfo -> record.faceImageInfos
                is FaceImageDataBlock -> record.representationBlocks.filter { it.imageRepresentation2DBlock != null }
                else -> emptyList()
            }
        }

    /** Which encoding DG2's face records use; null if it holds none. */
    internal fun faceEncoding(dg2File: DG2File): BiometricEncoding? =
        dg2File.subRecords.firstNotNullOfOrNull { it.toBiometricEncoding() }

    /** Which encoding DG3's fingerprint records use; null if it holds none. */
    internal fun fingerEncoding(dg3File: DG3File): BiometricEncoding? =
        dg3File.subRecords.firstNotNullOfOrNull { it.toBiometricEncoding() }

    /** The fingerprint images in DG3, in either encoding; see [faceImages]. */
    internal fun fingerImages(dg3File: DG3File): List<ImageInfo> =
        dg3File.subRecords.flatMap { record ->
            when (record) {
                is FingerInfo -> record.fingerImageInfos
                is FingerImageDataBlock -> record.representationBlocks
                else -> emptyList()
            }
        }

    /**
     * Tag for how DG2's face and DG3's fingerprints were found, for the same
     * reason as the PACE probe's: both test documents are ISO/IEC 19794, so
     * the ISO/IEC 39794 path is known only from unit tests until someone reads
     * a 39794 document. `adb logcat -s BIOMETRIC_FORMAT` names the encoding,
     * MIME type and outcome of each, which is enough to tell an unfamiliar
     * encoding from an undecodable image.
     */
    internal const val BIOMETRIC_FORMAT = "BIOMETRIC_FORMAT"

    /**
     * The first face in DG2, in either biometric encoding, decoded through
     * [gate]; null when DG2 holds no face, or the gate did not decode it.
     */
    fun faceImage(dg2File: DG2File, gate: ImageGate): Bitmap? =
        faceImages(dg2File).firstOrNull()?.let { face ->
            gate.decode(ChipImage.FACE, "encoding=${faceEncoding(dg2File)}, labelled ${face.mimeType}") {
                ImageDecoder.decodeBySignature(ImageDecoder.bytes(face))
            }
        }

    /** The first displayed portrait in DG5, decoded through [gate]; null when there is none or it was not decoded. */
    fun portraitImage(dg5File: DG5File, gate: ImageGate): Bitmap? =
        dg5File.images.firstOrNull()?.let { portrait ->
            gate.decode(ChipImage.PORTRAIT, "${portrait.imageLength} bytes") {
                ImageDecoder.decodeBySignature(ImageDecoder.bytes(portrait))
            }
        }

    /**
     * The first displayed signature or usual mark in DG7, decoded through
     * [gate]; null when there is none or it was not decoded.
     */
    fun signatureImage(dg7File: DG7File, gate: ImageGate): Bitmap? =
        dg7File.images.firstOrNull()?.let { signature ->
            gate.decode(ChipImage.SIGNATURE, "${signature.imageLength} bytes") {
                ImageDecoder.decodeBySignature(ImageDecoder.bytes(signature))
            }
        }

    /**
     * Every fingerprint in DG3 that [gate] decodes. One that is not decoded -
     * ISO/IEC 39794 allows PGM, which nothing here decodes - is recorded by
     * the gate and costs none of the others.
     */
    fun fingerprintImages(dg3File: DG3File, gate: ImageGate): List<Bitmap> =
        fingerImages(dg3File).mapIndexedNotNull { index, finger ->
            val mimeType = finger.mimeType
            gate.decode(ChipImage.FINGERPRINT, "#$index encoding=${fingerEncoding(dg3File)} $mimeType") {
                ImageDecoder.decode(finger, mimeType)
            }
        }
}
