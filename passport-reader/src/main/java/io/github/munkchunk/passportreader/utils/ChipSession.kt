package io.github.munkchunk.passportreader.utils

import net.sf.scuba.smartcards.CardService
import org.jmrtd.PassportService

/**
 * JMRTD's [service] for one read over a card, by way of the [link] that notices
 * a failed exchange.
 *
 * @param secureMessagingLength the longest command or answer under secure messaging
 * @property blockSize how many bytes of a file to ask for at a time
 */
internal class ChipSession(card: CardService, secureMessagingLength: Int, val blockSize: Int) {

    val link = MonitoredCardService(card)

    val service = PassportService(
        link,
        PassportNFC.MAX_TRANSCEIVE_LENGTH_FOR_PACE,
        secureMessagingLength,
        blockSize,
        /* isSFIEnabled = */ false,
        /* shouldCheckMAC = */ true,
    )
}
