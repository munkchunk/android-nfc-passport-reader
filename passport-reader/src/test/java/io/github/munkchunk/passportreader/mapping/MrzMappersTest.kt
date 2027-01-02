package io.github.munkchunk.passportreader.mapping

import io.github.munkchunk.passportreader.model.Sex
import org.jmrtd.lds.icao.MRZInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** DG1's MRZ as the library's own PersonDetails, on the ICAO 9303 specimen. */
class MrzMappersTest {

    private val specimen = MRZInfo(
        "P<UTOERIKSSON<<ANNA<MARIA<<<<<<<<<<<<<<<<<<<" +
            "L898902C36UTO7408122F1204159ZE184226B<<<<<10"
    )

    @Test
    fun `every person detail comes from the MRZ`() {
        val details = specimen.toPersonDetails(Sex.FEMALE)
        assertEquals("P", details.documentCode?.trim('<'))
        assertEquals("UTO", details.issuingState)
        assertEquals("UTO", details.nationality)
        assertEquals("L898902C3", details.documentNumber)
        assertEquals("740812", details.dateOfBirth)
        assertEquals("120415", details.dateOfExpiry)
        assertEquals("ERIKSSON", details.primaryIdentifier)
        assertTrue(details.secondaryIdentifier.orEmpty().startsWith("ANNA"))
        assertEquals(Sex.FEMALE, details.sex)
        assertEquals(specimen.optionalData1, details.optionalData1)
    }
}
