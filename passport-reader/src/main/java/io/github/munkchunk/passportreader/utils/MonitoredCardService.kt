package io.github.munkchunk.passportreader.utils

import net.sf.scuba.smartcards.APDUListener
import net.sf.scuba.smartcards.CardService
import net.sf.scuba.smartcards.CommandAPDU
import net.sf.scuba.smartcards.ResponseAPDU

/**
 * [link], remembering the first exchange under secure messaging that did not
 * complete, so that [endingWithTheLink] can end the read with it.
 *
 * Nothing can follow such an exchange: the two sides no longer agree on the
 * send sequence counter (ICAO 9303-11 §9.8.6), so the chip refuses every later
 * command, and those refusals would be reported as the document's own. So
 * nothing more is sent either.
 *
 * It is noticed here, beneath JMRTD, because what JMRTD throws does not say:
 * while it reads a file's first bytes it drops the cause, and a lost tag looks
 * the same as an empty file. Commands sent in the clear are passed on as they
 * are, since the PACE probe and PACE itself decide what a failure there means.
 */
@Suppress("TooManyFunctions") // CardService's own, passed on
internal class MonitoredCardService(private val link: CardService) : CardService() {

    private var failure: Exception? = null

    override fun transmit(command: CommandAPDU): ResponseAPDU {
        failure?.let { throw it }
        try {
            return link.transmit(command)
        } catch (@Suppress("TooGenericExceptionCaught") e: Exception) {
            // Deliberately broad: whatever is thrown here, no answer came back.
            if (command.cla and SECURE_MESSAGING != 0) failure = e
            throw e
        }
    }

    /**
     * What [read] returns or throws, unless an exchange under secure messaging
     * failed: then that failure is thrown, whether [read] ended with an
     * exception of its own or carried on. A cancelled read stays cancelled.
     */
    fun <T> endingWithTheLink(read: () -> T): T {
        val result = runCatching(read)
        if (result.exceptionOrNull() !is InterruptedException) failure?.let { throw it }
        return result.getOrThrow()
    }

    override fun open() = link.open()
    override fun isOpen(): Boolean = link.isOpen
    override fun getATR(): ByteArray? = link.atr
    override fun close() = link.close()
    override fun isConnectionLost(e: Exception?): Boolean = link.isConnectionLost(e)
    override fun isExtendedAPDULengthSupported(): Boolean = link.isExtendedAPDULengthSupported

    // JMRTD listens to the card service it is given, and only [link] has exchanges to tell of.
    override fun addAPDUListener(listener: APDUListener?) = link.addAPDUListener(listener)
    override fun removeAPDUListener(listener: APDUListener?) = link.removeAPDUListener(listener)
    override fun getAPDUListeners(): Collection<APDUListener> = link.apduListeners

    private companion object {
        /** The class byte's secure messaging bits (ISO/IEC 7816-4 §5.4.1); chaining's is 0x10. */
        const val SECURE_MESSAGING = 0x0C
    }
}
