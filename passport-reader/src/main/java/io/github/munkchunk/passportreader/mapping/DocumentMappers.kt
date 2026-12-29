package io.github.munkchunk.passportreader.mapping

import io.github.munkchunk.passportreader.data.AdditionalDocumentDetails
import io.github.munkchunk.passportreader.data.AdditionalPersonDetails
import io.github.munkchunk.passportreader.data.MrzData
import io.github.munkchunk.passportreader.data.PersonDetails
import io.github.munkchunk.passportreader.model.BiometricEncoding
import io.github.munkchunk.passportreader.model.ChipImage
import io.github.munkchunk.passportreader.model.Sex
import io.github.munkchunk.passportreader.model.error.PassportReadException
import io.github.munkchunk.passportreader.mrz.MrzKey
import io.github.munkchunk.passportreader.mrz.MrzKeyException
import io.github.munkchunk.passportreader.utils.ImageDecoder
import io.github.munkchunk.passportreader.utils.ImageGate
import net.sf.scuba.data.Gender
import org.jmrtd.BACKey
import org.jmrtd.cbeff.BiometricDataBlock
import org.jmrtd.lds.icao.DG11File
import org.jmrtd.lds.icao.DG12File
import org.jmrtd.lds.icao.MRZInfo
import org.jmrtd.lds.iso19794.FaceInfo
import org.jmrtd.lds.iso19794.FingerInfo
import org.jmrtd.lds.iso39794.FaceImageDataBlock
import org.jmrtd.lds.iso39794.FingerImageDataBlock

/**
 * Conversions from the chip libraries' types into this library's own.
 *
 * Everything JMRTD and SCUBA expose stops here. Keeping the conversions in one
 * place is what lets those two be `implementation` dependencies rather than
 * `api`, so consumers do not compile against LGPL libraries. Adding a
 * third-party type to a public data class undoes that; add a mapping instead.
 */

internal fun Gender.toSex(): Sex = when (this) {
    Gender.MALE -> Sex.MALE
    Gender.FEMALE -> Sex.FEMALE
    Gender.UNSPECIFIED -> Sex.UNSPECIFIED
    Gender.UNKNOWN -> Sex.UNKNOWN
}

internal fun MRZInfo.toMrzData(): MrzData {
    // JMRTD renders TD3 as "line1\nline2\n" and TD1 as "l1\nl2\nl3\n".
    val full = toString().trimEnd()
    val parts = full.split('\n')
    return MrzData(
        full = full,
        line1 = parts.getOrNull(0).orEmpty(),
        line2 = parts.getOrNull(1).orEmpty(),
    )
}

/** The holder and document as DG1's MRZ records them. */
internal fun MRZInfo.toPersonDetails() = PersonDetails(
    documentCode = documentCode,
    issuingState = issuingState,
    primaryIdentifier = primaryIdentifier,
    secondaryIdentifier = secondaryIdentifier,
    nationality = nationality,
    documentNumber = documentNumber,
    dateOfBirth = dateOfBirth,
    dateOfExpiry = dateOfExpiry,
    optionalData1 = optionalData1,
    optionalData2 = optionalData2,
    sex = genderCode.toSex(),
)

/** JMRTD's key for BAC, and for PACE through PACEKeySpec. It pads a short document number itself. */
internal fun MrzKey.toBacKey() = BACKey(documentNumber, dateOfBirth, dateOfExpiry)

/**
 * The key for a read given as three strings.
 *
 * @throws PassportReadException.WrongMrz if a field is refused. Its cause is the
 *   [MrzKeyException], which names the field and the reason but not the value.
 */
internal fun mrzKeyOrWrongMrz(documentNumber: String, dateOfBirth: String, dateOfExpiry: String): MrzKey = try {
    MrzKey(documentNumber, dateOfBirth, dateOfExpiry)
} catch (e: MrzKeyException) {
    throw PassportReadException.WrongMrz(message = "MRZ refused before reading. ${e.message}", cause = e)
}

internal fun DG11File.toAdditionalPersonDetails(gate: ImageGate) = AdditionalPersonDetails(
    custodyInformation = custodyInformation,
    fullDateOfBirth = fullDateOfBirth,
    nameOfHolder = nameOfHolder,
    otherNames = otherNames,
    otherValidTDNumbers = otherValidTDNumbers,
    permanentAddress = permanentAddress,
    personalNumber = personalNumber,
    personalSummary = personalSummary,
    placeOfBirth = placeOfBirth,
    profession = profession,
    proofOfCitizenship = proofOfCitizenship,
    tag = tag,
    tagPresenceList = tagPresenceList,
    telephone = telephone,
    title = title,
    proofOfCitizenshipImage = proofOfCitizenship?.let { gate.decodeBareBytes(ChipImage.PROOF_OF_CITIZENSHIP, it) },
)

internal fun DG12File.toAdditionalDocumentDetails(gate: ImageGate) = AdditionalDocumentDetails(
    endorsementsAndObservations = endorsementsAndObservations,
    dateAndTimeOfPersonalization = dateAndTimeOfPersonalization,
    dateOfIssue = dateOfIssue,
    imageOfFront = imageOfFront?.let { gate.decodeBareBytes(ChipImage.DOCUMENT_FRONT, it) },
    imageOfRear = imageOfRear?.let { gate.decodeBareBytes(ChipImage.DOCUMENT_REAR, it) },
    issuingAuthority = issuingAuthority,
    namesOfOtherPersons = namesOfOtherPersons,
    personalizationSystemSerialNumber = personalizationSystemSerialNumber,
    taxOrExitRequirements = taxOrExitRequirements,
    tag = tag,
    tagPresenceList = tagPresenceList,
)

/** Which encoding a decoded DG2 or DG3 record is in; null for anything else. */
internal fun BiometricDataBlock.toBiometricEncoding(): BiometricEncoding? = when (this) {
    is FaceInfo, is FingerInfo -> BiometricEncoding.ISO_19794
    is FaceImageDataBlock, is FingerImageDataBlock -> BiometricEncoding.ISO_39794
    else -> null
}

/**
 * DG11's proof of citizenship or one of DG12's document images, which ICAO
 * 9303-10 stores as bare bytes. The log names its size and format, since a
 * panel that shows nothing gives no other sign the chip held one.
 */
private fun ImageGate.decodeBareBytes(image: ChipImage, bytes: ByteArray) =
    decode(image, "${bytes.size} bytes, ${ImageDecoder.sniffedMimeType(bytes) ?: "unknown format"}") {
        ImageDecoder.decodeBySignature(bytes)
    }
