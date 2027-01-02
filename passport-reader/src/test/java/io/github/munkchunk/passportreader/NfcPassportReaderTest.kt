package io.github.munkchunk.passportreader

import android.content.Context
import android.content.ContextWrapper
import android.content.res.AssetManager
import android.nfc.Tag
import io.github.munkchunk.passportreader.model.error.PassportReadException
import io.github.munkchunk.passportreader.mrz.MrzKey
import io.github.munkchunk.passportreader.reader.ReadStage
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadow.api.Shadow

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class NfcPassportReaderTest {

    private class WithoutAssets(base: Context) : ContextWrapper(base) {
        override fun getAssets(): AssetManager = error("no assets")
        override fun getApplicationContext(): Context = this
    }

    /**
     * Without the bundled certificates every genuine passport would be
     * reported as untrusted, so the read ends before the chip is touched.
     */
    @Test
    fun `a read without the bundled certificates ends before the chip is touched`() {
        val reader = NfcPassportReader(WithoutAssets(RuntimeEnvironment.getApplication()))
        val stages = mutableListOf<ReadStage>()

        repeat(2) {
            val result = runBlocking {
                reader.readPassport(
                    Shadow.newInstanceOf(Tag::class.java), MrzKey("L898902C3", "740812", "120415"), stages::add
                )
            }
            val error = result.exceptionOrNull()
            assertTrue("$error", error is PassportReadException.TrustOrPassiveAuthFailed)
            assertEquals("The bundled CSCA certificates could not be loaded", error?.message)
        }
        assertEquals(emptyList<ReadStage>(), stages)
    }
}
