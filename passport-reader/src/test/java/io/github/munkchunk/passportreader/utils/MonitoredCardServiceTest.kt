package io.github.munkchunk.passportreader.utils

import net.sf.scuba.smartcards.APDUListener
import net.sf.scuba.smartcards.CardService
import net.sf.scuba.smartcards.CardServiceException
import net.sf.scuba.smartcards.CommandAPDU
import net.sf.scuba.smartcards.ResponseAPDU
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.IOException

class MonitoredCardServiceTest {

    private val lost = CardServiceException("Could not tranceive APDU", IOException("Transceive failed"))

    /** Fails the first command and answers the rest. */
    private inner class FailsOnce : CardService() {
        var received = 0
        override fun open() = Unit
        override fun isOpen() = true
        override fun getATR() = ByteArray(0)
        override fun close() = Unit
        override fun isConnectionLost(e: Exception?) = false
        override fun transmit(command: CommandAPDU): ResponseAPDU {
            if (received++ == 0) throw lost
            return ResponseAPDU(byteArrayOf(0x90.toByte(), 0x00))
        }
    }

    private val card = FailsOnce()
    private val link = MonitoredCardService(card)

    /** PACE retries after such a failure, and the probe judges it for itself. */
    @Test
    fun `a failure in the clear does not end the read`() {
        val result = link.endingWithTheLink {
            assertThrows(CardServiceException::class.java) { link.transmit(IN_THE_CLEAR) }
            link.transmit(IN_THE_CLEAR).sw
        }
        assertEquals(0x9000, result)
    }

    /** A long PACE command is chained, which is not secure messaging. */
    @Test
    fun `a chained command in the clear does not end the read`() {
        link.endingWithTheLink {
            assertThrows(CardServiceException::class.java) { link.transmit(CommandAPDU(0x10, 0x86, 0x00, 0x00)) }
        }
        assertEquals(0x9000, link.transmit(PROTECTED).sw)
    }

    /** Chained too, as a long Chip or Terminal Authentication command is. */
    @Test
    fun `nothing is sent after a failure under secure messaging`() {
        for (classByte in listOf(0x0C, 0x1C)) {
            val card = FailsOnce()
            val link = MonitoredCardService(card)
            repeat(2) {
                val command = CommandAPDU(classByte, 0x86, 0x00, 0x00)
                assertSame(lost, assertThrows(CardServiceException::class.java) { link.transmit(command) })
            }
            assertEquals(1, card.received)
        }
    }

    @Test
    fun `a cancelled read stays cancelled`() {
        val cancelled = InterruptedException()
        val thrown = assertThrows(InterruptedException::class.java) {
            link.endingWithTheLink {
                runCatching { link.transmit(PROTECTED) }
                throw cancelled
            }
        }
        assertSame(cancelled, thrown)
    }

    /** JMRTD's own senders listen to the card service beneath them. */
    @Test
    fun `listeners reach the card service`() {
        val listener = APDUListener { }
        link.addAPDUListener(listener)
        assertEquals(listOf(listener), card.apduListeners.toList())
        link.removeAPDUListener(listener)
        assertEquals(0, link.apduListeners.size)
    }

    @Test
    fun `the failure is thrown when the read carried on without it`() {
        val thrown = assertThrows(CardServiceException::class.java) {
            link.endingWithTheLink { runCatching { link.transmit(PROTECTED) } }
        }
        assertSame(lost, thrown)
    }

    @Test
    fun `the failure is thrown in place of what it led to`() {
        val thrown = assertThrows(CardServiceException::class.java) {
            link.endingWithTheLink {
                runCatching { link.transmit(PROTECTED) }
                error("Could not select file")
            }
        }
        assertSame(lost, thrown)
    }

    @Test
    fun `an error of the read's own is passed on`() {
        val own = IOException("EF.DG2 does not parse")
        assertSame(own, assertThrows(IOException::class.java) { link.endingWithTheLink { throw own } })
    }

    private companion object {
        val IN_THE_CLEAR = CommandAPDU(0x00, 0xA4, 0x00, 0x00)
        val PROTECTED = CommandAPDU(0x0C, 0xA4, 0x02, 0x0C)
    }
}
