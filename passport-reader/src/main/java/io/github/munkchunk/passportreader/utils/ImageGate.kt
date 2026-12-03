package io.github.munkchunk.passportreader.utils

import android.graphics.Bitmap
import io.github.munkchunk.passportreader.model.CheckVerdict
import io.github.munkchunk.passportreader.model.ChipImage
import io.github.munkchunk.passportreader.model.UndecodedImage
import io.github.munkchunk.passportreader.model.UndecodedImage.Reason
import io.github.munkchunk.passportreader.verification.PassiveAuthResult

/**
 * Decides which of a chip's images reach a decoder, and records those that
 * do not and why.
 *
 * An image is decoded when it is the issuer's: the bytes it is parsed from
 * are the bytes Passive Authentication hashed and matched against EF.SOd,
 * and EF.SOd's signature and certificate chain both held ([verifiedGroups]).
 * Comparing the bytes themselves means a chip that answers a second read of
 * a file differently cannot get an image decoded under a hash that matched
 * other bytes.
 *
 * A forger brings the printed MRZ along with the chip, so access control
 * does not keep their images out; and a forger can sign EF.SOd with a
 * document signer of their own, so a good signature is not enough without
 * the chain. Everything else is withheld as [Reason.UNVERIFIED] unless the
 * app asked for unverified images too ([decodeUnverified]).
 *
 * One gate serves one read, built once verification is done.
 *
 * @param verifiedGroups the data groups whose images may be decoded.
 */
internal class ImageGate(private val verifiedGroups: Set<Int>, private val decodeUnverified: Boolean) {

    private val undecoded = mutableListOf<UndecodedImage>()

    /** Every image not decoded so far, in the order they were met. */
    val undecodedImages: List<UndecodedImage> get() = undecoded.toList()

    /**
     * [decode]s [image] if it may be decoded; null, recorded and logged when it
     * is withheld or fails. [detail] goes into the log line only.
     */
    fun decode(image: ChipImage, detail: String = "", decode: () -> Bitmap): Bitmap? {
        if (!decodeUnverified && image.dataGroup !in verifiedGroups) {
            return notDecoded(image, Reason.UNVERIFIED, detail, null)
        }
        return try {
            decode()
        } catch (e: ImageTooLargeException) {
            notDecoded(image, Reason.TOO_LARGE, detail, e)
        } catch (@Suppress("TooGenericExceptionCaught") e: Exception) {
            // Deliberately broad: a decoder given damaged data can throw anything,
            // and an image that will not decode must not cost the read.
            notDecoded(image, Reason.DOES_NOT_DECODE, detail, e)
        }
    }

    private fun notDecoded(image: ChipImage, reason: Reason, detail: String, cause: Exception?): Bitmap? {
        undecoded += UndecodedImage(image, reason)
        val tag = if (image.dataGroup in BIOMETRIC_GROUPS) PassportNfcUtils.BIOMETRIC_FORMAT else NfcLog.DATA_GROUPS
        val suffix = if (detail.isEmpty()) "" else " ($detail)"
        NfcLog.w(tag, "image-not-decoded: $image DG${image.dataGroup} $reason$suffix", cause)
        return null
    }

    companion object {
        /** The groups whose images are logged under BIOMETRIC_FORMAT; the rest go under DATA_GROUPS. */
        private val BIOMETRIC_GROUPS = setOf(2, 3, 5, 7)

        /**
         * The data groups whose images may be decoded: those [decodedFrom]
         * holds exactly the bytes [passive] hashed and matched, under an
         * EF.SOd whose signature and chain both held. Empty when either did
         * not hold, or Passive Authentication never ran.
         *
         * @param decodedFrom each image group's bytes as the images are parsed
         *   from them, by data group number.
         */
        fun verifiedGroups(passive: PassiveAuthResult?, decodedFrom: Map<Int, ByteArray>): Set<Int> {
            val signed = passive?.ds?.verdict == CheckVerdict.SUCCEEDED &&
                passive.cs.verdict == CheckVerdict.SUCCEEDED
            if (!signed) return emptySet()
            return decodedFrom.filter { (group, bytes) ->
                passive?.hashes?.get(group)?.verifiedContent?.contentEquals(bytes) == true
            }.keys
        }
    }
}
