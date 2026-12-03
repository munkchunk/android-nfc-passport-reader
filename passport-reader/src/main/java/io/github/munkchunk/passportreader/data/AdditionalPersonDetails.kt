package io.github.munkchunk.passportreader.data

import android.graphics.Bitmap
import android.os.Parcelable
import kotlinx.parcelize.Parcelize

/**
 * DG11, the optional additional personal details.
 *
 * Every field is optional in ICAO 9303 and most issuers populate only a few,
 * so null is the normal case rather than a sign that something went wrong.
 *
 * A plain class rather than a data class: [proofOfCitizenship] is an array
 * and [proofOfCitizenshipImage] a [Bitmap], which a generated `equals` would
 * compare by reference.
 */
@Suppress("LongParameterList") // one property per field DG11 can carry
@Parcelize
class AdditionalPersonDetails(
    var custodyInformation: String? = null,
    /** Date of birth in full, nominally YYYYMMDD, where DG1 has room only for YYMMDD. */
    var fullDateOfBirth: String? = null,
    /** Name as the issuer records it, not truncated to the MRZ's 39 characters. */
    var nameOfHolder: String? = null,
    var otherNames: List<String>? = emptyList(),
    var otherValidTDNumbers: List<String>? = emptyList(),
    var permanentAddress: List<String>? = emptyList(),
    var personalNumber: String? = null,
    var personalSummary: String? = null,
    var placeOfBirth: List<String>? = emptyList(),
    var profession: String? = null,
    /**
     * An encoded image of a citizenship document, exactly as the chip sent
     * it, whether or not DG11 verified. To show it, use
     * [proofOfCitizenshipImage], which is decoded only under the same rule
     * as the chip's other images; decoding these bytes yourself skips that
     * rule.
     */
    var proofOfCitizenship: ByteArray? = null,
    /** The DG11 file tag. */
    var tag: Int = 0,
    /** Tags of the fields this document actually carries. */
    var tagPresenceList: List<Int>? = emptyList(),
    var telephone: String? = null,
    var title: String? = null,
    /**
     * [proofOfCitizenship], decoded. Null when there is none, or when it was
     * not decoded, in which case `Passport.undecodedImages` says why.
     */
    var proofOfCitizenshipImage: Bitmap? = null,
) : Parcelable {

    /** 0.1.5's constructor, kept so code compiled against it still links. */
    @Deprecated("Kept for binary compatibility", level = DeprecationLevel.HIDDEN)
    constructor(
        custodyInformation: String? = null,
        fullDateOfBirth: String? = null,
        nameOfHolder: String? = null,
        otherNames: List<String>? = emptyList(),
        otherValidTDNumbers: List<String>? = emptyList(),
        permanentAddress: List<String>? = emptyList(),
        personalNumber: String? = null,
        personalSummary: String? = null,
        placeOfBirth: List<String>? = emptyList(),
        profession: String? = null,
        proofOfCitizenship: ByteArray? = null,
        tag: Int = 0,
        tagPresenceList: List<Int>? = emptyList(),
        telephone: String? = null,
        title: String? = null,
    ) : this(
        custodyInformation, fullDateOfBirth, nameOfHolder, otherNames, otherValidTDNumbers, permanentAddress,
        personalNumber, personalSummary, placeOfBirth, profession, proofOfCitizenship, tag, tagPresenceList,
        telephone, title, proofOfCitizenshipImage = null,
    )
}
