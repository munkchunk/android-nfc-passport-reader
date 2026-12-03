package io.github.munkchunk.passportreader.model

import android.os.Parcelable
import kotlinx.parcelize.Parcelize

/**
 * An image the chip holds that the read did not decode, and why, so an app
 * can tell a chip with no photograph from one whose photograph is not shown.
 */
@Parcelize
data class UndecodedImage(
    val image: ChipImage,
    val reason: Reason,
) : Parcelable {

    /** The data group holding the image. */
    val dataGroup: Int get() = image.dataGroup

    /** Why an image was not decoded. */
    enum class Reason {
        /**
         * Not decoded because it could not be shown to be the issuer's: its
         * data group's bytes did not match the hash in EF.SOd, or EF.SOd's
         * signature or certificate chain did not hold. Images like this are
         * decoded only when the app asks for them with
         * `decodeUnverifiedImages`.
         */
        UNVERIFIED,

        /** Its header states more pixels than the library decodes. */
        TOO_LARGE,

        /** It did not decode: a format nothing here reads, or damaged data. */
        DOES_NOT_DECODE,
    }
}

/** The images a chip can hold, and the data group each is in. */
@Suppress("MagicNumber") // data group numbers, as ICAO 9303-10 assigns them
enum class ChipImage(val dataGroup: Int) {
    /** The face, DG2. */
    FACE(2),

    /** A fingerprint, DG3; one entry for each that was not decoded. */
    FINGERPRINT(3),

    /** The displayed portrait, DG5. */
    PORTRAIT(5),

    /** The displayed signature or usual mark, DG7. */
    SIGNATURE(7),

    /** The proof of citizenship, DG11. */
    PROOF_OF_CITIZENSHIP(11),

    /** The image of the document's front, DG12. */
    DOCUMENT_FRONT(12),

    /** The image of the document's rear, DG12. */
    DOCUMENT_REAR(12),
}
