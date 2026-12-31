package io.github.munkchunk.passportreader.utils

import io.github.munkchunk.passportreader.crypto.BouncyCastleSupport
import io.github.munkchunk.passportreader.mapping.toBacKey
import io.github.munkchunk.passportreader.mrz.MrzKey
import net.sf.scuba.smartcards.CardService
import net.sf.scuba.smartcards.CardServiceException
import net.sf.scuba.smartcards.CommandAPDU
import net.sf.scuba.smartcards.ResponseAPDU
import java.io.IOException
import java.nio.ByteBuffer
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * A passport chip that does BAC and 3DES secure messaging (ICAO 9303-11 §4.3
 * and §9.8), written from the specification so that a whole read can run
 * through JMRTD in a unit test. It has no EF.CardAccess, so no PACE.
 *
 * [fault] is asked about each protected command once it is known what the
 * command is for, and says what goes wrong with it, if anything. As
 * §9.8.5 has it, a chip that sees a secure messaging error ends the session:
 * it then refuses everything, which is what follows an exchange the two sides
 * counted differently.
 */
internal class SimulatedChip(
    private val files: Map<Int, ByteArray>,
    key: MrzKey,
    private val activeAuthenticate: (ByteArray) -> ByteArray = { error("no Active Authentication") },
    private val fault: (Command) -> Fault? = { null },
) : CardService() {

    /** A protected command: its instruction, and the file it selects or reads. */
    data class Command(val ins: Int, val file: Int?, val offset: Int)

    sealed interface Fault {
        /** The exchange does not complete, as SCUBA reports [cause]. */
        class LinkFails(val cause: IOException = IOException("Transceive failed")) : Fault

        /** The answer's MAC is wrong. */
        object WrongMac : Fault

        /** A protected refusal: the session goes on. */
        class Refuses(val statusWord: Int) : Fault

        /** The answer to a READ BINARY holds these bytes instead. */
        class Answers(val data: ByteArray) : Fault
    }

    /** Every protected command that arrived, in order. */
    val commands = mutableListOf<Command>()

    private val seed = key.toBacKey().key
    private val bacEncryption = deriveKey(seed, 1)
    private val bacMac = deriveKey(seed, 2)
    private var session: Session? = null
    private var ended = false
    private var selected: Int? = null

    private class Session(val encryption: ByteArray, val mac: ByteArray, var counter: Long)

    override fun open() = Unit
    override fun isOpen() = true
    override fun getATR() = ByteArray(0)
    override fun close() = Unit
    override fun isConnectionLost(e: Exception?) = false

    override fun transmit(command: CommandAPDU): ResponseAPDU {
        val session = session
        return when {
            command.cla and PROTECTED == 0 -> plain(command)
            session == null || ended -> ResponseAPDU(word(SM_OBJECTS_INCORRECT))
            else -> protected(command, session)
        }
    }

    private fun plain(command: CommandAPDU): ResponseAPDU = ResponseAPDU(
        when {
            command.ins == GET_CHALLENGE -> CHALLENGE + word(OK)
            command.ins == EXTERNAL_AUTHENTICATE -> openSession(command.data) + word(OK)
            command.ins == SELECT && command.p1 == BY_FILE_ID -> word(NOT_FOUND)
            command.ins == SELECT -> word(OK)
            else -> word(SECURITY_NOT_SATISFIED)
        }
    )

    /** ICAO 9303-11 §4.3.4.2, trusting the reader: its own checks are not what is tested. */
    private fun openSession(data: ByteArray): ByteArray {
        val received = des(Cipher.DECRYPT_MODE, bacEncryption, data.copyOf(32))
        val readerNonce = received.copyOf(8)
        val chipKey = ByteArray(16) { 7 }
        val shared = ByteArray(16) { (received[16 + it].toInt() xor chipKey[it].toInt()).toByte() }
        val counter = ByteBuffer.wrap(CHALLENGE.copyOfRange(4, 8) + readerNonce.copyOfRange(4, 8)).long
        session = Session(deriveKey(shared, 1), deriveKey(shared, 2), counter)
        val answer = des(Cipher.ENCRYPT_MODE, bacEncryption, CHALLENGE + readerNonce + chipKey)
        return answer + mac(bacMac, answer)
    }

    private fun protected(apdu: CommandAPDU, session: Session): ResponseAPDU {
        val objects = dataObjects(apdu.data)
        val data = objects[0x87]?.let { unpad(des(Cipher.DECRYPT_MODE, session.encryption, it.drop(1).toByteArray())) }
            ?: ByteArray(0)
        val command = describe(apdu, data).also { commands += it }
        val fault = fault(command)
        if (fault is Fault.LinkFails) throw CardServiceException("Could not tranceive APDU", fault.cause)

        session.counter++
        val header = pad(byteArrayOf(apdu.cla.toByte(), apdu.ins.toByte(), apdu.p1.toByte(), apdu.p2.toByte()))
        val covered = apdu.data.copyOf(apdu.data.size - MAC_OBJECT_LENGTH)
        if (!objects.getValue(0x8E).contentEquals(mac(session.mac, counterBytes(session) + header + covered))) {
            ended = true
            return ResponseAPDU(word(SM_OBJECTS_INCORRECT))
        }

        val expected = objects[0x97]?.fold(0) { n, byte -> (n shl 8) or (byte.toInt() and 0xFF) } ?: 0
        val (answer, statusWord) = when (fault) {
            is Fault.Refuses -> ByteArray(0) to fault.statusWord
            is Fault.Answers -> fault.data to OK
            else -> execute(command, data, if (expected == 0) 256 else expected)
        }
        session.counter++
        var body = ByteArray(0)
        if (answer.isNotEmpty()) {
            val encrypted = des(Cipher.ENCRYPT_MODE, session.encryption, pad(answer))
            body += byteArrayOf(0x87.toByte()) + berLength(encrypted.size + 1) + byteArrayOf(1) + encrypted
        }
        body += byteArrayOf(0x99.toByte(), 2) + word(statusWord)
        val mac = mac(session.mac, counterBytes(session) + body)
        if (fault == Fault.WrongMac) mac[0] = (mac[0].toInt() xor 1).toByte()
        return ResponseAPDU(body + byteArrayOf(0x8E.toByte(), 8) + mac + word(statusWord))
    }

    private fun describe(apdu: CommandAPDU, data: ByteArray): Command = when {
        apdu.ins == SELECT && apdu.p1 == BY_FILE_ID ->
            Command(SELECT, ByteBuffer.wrap(data).short.toInt() and 0xFFFF, 0)
        apdu.ins == READ_BINARY -> Command(READ_BINARY, selected, (apdu.p1 and 0x7F shl 8) or apdu.p2)
        else -> Command(apdu.ins, null, 0)
    }

    private fun execute(command: Command, data: ByteArray, expected: Int): Pair<ByteArray, Int> = when (command.ins) {
        SELECT -> when {
            command.file == null -> ByteArray(0) to OK
            command.file !in files -> ByteArray(0) to NOT_FOUND
            else -> ByteArray(0).also { selected = command.file } to OK
        }
        READ_BINARY -> {
            val file = files.getValue(checkNotNull(selected))
            if (command.offset > file.size) {
                ByteArray(0) to WRONG_OFFSET
            } else {
                file.copyOfRange(command.offset, minOf(file.size, command.offset + expected)) to OK
            }
        }
        INTERNAL_AUTHENTICATE -> activeAuthenticate(data) to OK
        else -> ByteArray(0) to INSTRUCTION_NOT_SUPPORTED
    }

    companion object {
        const val SELECT = 0xA4
        const val READ_BINARY = 0xB0
        const val INTERNAL_AUTHENTICATE = 0x88
        private const val GET_CHALLENGE = 0x84
        private const val EXTERNAL_AUTHENTICATE = 0x82
        private const val BY_FILE_ID = 0x02
        private const val PROTECTED = 0x0C
        private const val MAC_OBJECT_LENGTH = 10

        private const val OK = 0x9000
        private const val NOT_FOUND = 0x6A82
        private const val SECURITY_NOT_SATISFIED = 0x6982
        private const val SM_OBJECTS_INCORRECT = 0x6988
        private const val WRONG_OFFSET = 0x6B00
        private const val INSTRUCTION_NOT_SUPPORTED = 0x6D00

        private val CHALLENGE = byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8)
        private val provider = BouncyCastleSupport.provider

        private fun word(statusWord: Int) = byteArrayOf((statusWord shr 8).toByte(), statusWord.toByte())

        private fun counterBytes(session: Session) = ByteBuffer.allocate(8).putLong(session.counter).array()

        private fun berLength(length: Int) =
            if (length < 0x80) byteArrayOf(length.toByte()) else byteArrayOf(0x81.toByte(), length.toByte())

        /** The secure messaging objects in a command, by tag; each has a one-byte tag. */
        private fun dataObjects(data: ByteArray): Map<Int, ByteArray> {
            val buffer = ByteBuffer.wrap(data)
            return buildMap {
                while (buffer.hasRemaining()) {
                    val tag = buffer.get().toInt() and 0xFF
                    val first = buffer.get().toInt() and 0xFF
                    val length = if (first == 0x81) buffer.get().toInt() and 0xFF else first
                    put(tag, ByteArray(length).also(buffer::get))
                }
            }
        }

        /** ISO/IEC 9797-1 padding method 2. */
        private fun pad(data: ByteArray) = (data + 0x80.toByte()).let { it.copyOf((it.size + 7) / 8 * 8) }
        private fun unpad(data: ByteArray) = data.copyOf(data.indexOfLast { it != 0.toByte() })

        /** ICAO 9303-11 §9.7.1.1, without the parity bits, which DES ignores. */
        private fun deriveKey(seed: ByteArray, counter: Int): ByteArray =
            MessageDigest.getInstance("SHA-1").digest(seed + byteArrayOf(0, 0, 0, counter.toByte())).copyOf(16)

        private fun des(mode: Int, key: ByteArray, data: ByteArray): ByteArray =
            Cipher.getInstance("DESede/CBC/NoPadding", provider).run {
                init(mode, SecretKeySpec(key + key.copyOf(8), "DESede"), IvParameterSpec(ByteArray(8)))
                doFinal(data)
            }

        /** ISO/IEC 9797-1 MAC algorithm 3 over [data], padded here. */
        private fun mac(key: ByteArray, data: ByteArray): ByteArray =
            Mac.getInstance("ISO9797ALG3MAC", provider).run {
                init(SecretKeySpec(key, "DESede"))
                doFinal(pad(data))
            }
    }
}
