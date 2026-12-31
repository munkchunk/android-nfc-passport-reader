package io.github.munkchunk.passportreader.utils

import net.sf.scuba.data.Gender
import org.jmrtd.lds.icao.DG2File
import org.jmrtd.lds.iso19794.FaceImageInfo
import org.jmrtd.lds.iso19794.FaceInfo
import java.io.ByteArrayInputStream

/** Invented face files, for tests that need a DG2 JMRTD can parse. */
internal object TestFaces {

    /** Stands for the picture; no decoder could read it. */
    val IMAGE = byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8)

    /** An ISO/IEC 19794-5 DG2 holding one face whose image is [IMAGE]. */
    fun dg2(): ByteArray {
        val face = FaceImageInfo(
            Gender.UNSPECIFIED, FaceImageInfo.EyeColor.UNSPECIFIED, 0, FaceImageInfo.HAIR_COLOR_UNSPECIFIED, 0,
            intArrayOf(0, 0, 0), intArrayOf(0, 0, 0), FaceImageInfo.FACE_IMAGE_TYPE_FULL_FRONTAL,
            FaceImageInfo.IMAGE_COLOR_SPACE_UNSPECIFIED, FaceImageInfo.SOURCE_TYPE_STATIC_PHOTO_DIGITAL_CAM,
            0, 0, emptyArray(), 1, 1, ByteArrayInputStream(IMAGE), IMAGE.size, FaceImageInfo.IMAGE_DATA_TYPE_JPEG,
        )
        return DG2File.createISO19794DG2File(listOf(FaceInfo(listOf(face)))).encoded
    }
}
