package io.github.munkchunk.passportreader.utils

import net.sf.scuba.smartcards.APDUWrapper
import net.sf.scuba.smartcards.CardServiceException
import net.sf.scuba.tlv.TLVInputStream
import org.jmrtd.APDULevelReadBinaryCapable
import org.jmrtd.DefaultFileSystem
import org.jmrtd.PassportService
import java.io.ByteArrayInputStream
import java.io.DataInputStream
import java.io.IOException
import java.io.InputStream
import java.lang.reflect.Field

/**
 * Every file the library reads from the chip is read here, so that no chip
 * can make the library allocate more than about [MAX_FILE_BYTES] for a file.
 *
 * A chip states each file's length in its first bytes, and JMRTD's
 * `DefaultFileSystem` allocates a buffer of that length before any more of
 * the file arrives. The length is checked in the very answer the file system
 * sizes its buffer by: [LengthCheckingSender] is put between each of the
 * session's two file systems (`PassportService` keeps one for the master file
 * and one for the passport application, since the two reuse file numbers)
 * and the READ BINARY sender beneath it. A file declaring more than the limit
 * is refused before anything is allocated for it. Checking a separate read of
 * the first bytes would not do, since a chip can answer the two differently.
 *
 * The file systems are JMRTD's own, so everything else about them holds:
 * each keeps every file it has read for the session, so a second read costs
 * the chip nothing and returns the same bytes, and each falls back to short
 * reads, with its secure-messaging state, when a chip refuses long ones.
 * They are private to `PassportService`, so the sender is put in by
 * reflection on JMRTD 0.8.8's field names; `ChipFilesTest` fails if a JMRTD
 * upgrade moves them, and the library's consumer R8 rules keep them.
 *
 * A file is read whole, then parsed from memory. Within it, JMRTD allocates
 * each image record by the length the record claims, which can be far more
 * than the file holds. Parsing from memory ends that allocation as soon as
 * the record runs out, rather than leaving it in place while the chip sends
 * the rest of the file as slowly as it likes; and a claim no heap can hold
 * raises [OutOfMemoryError], caught here as the one allocation that failed,
 * which never happened, so the heap is no fuller than before.
 */
internal object ChipFiles {

    /**
     * The largest file the library reads, by the length its header declares:
     * 1 MiB, about fifty times the face images (DG2, ~19 KB) of the passports
     * tested.
     */
    const val MAX_FILE_BYTES = 1024 * 1024

    /** EF.CVCA's first tag, and the fixed length JMRTD gives the file. */
    private const val CVCA_TAG = 0x42
    private const val CVCA_LENGTH = 36

    /** JMRTD 0.8.8's private fields: the session's two file systems, and each one's READ BINARY sender. */
    private val fileSystemFieldNames = listOf("rootFileSystem", "appletFileSystem")
    private const val SENDER_FIELD_NAME = "service"

    /**
     * Reads file [fid] whole and gives it to [parse].
     *
     * @throws IOException when the file declares more than [MAX_FILE_BYTES],
     *   or something within it claims more than memory can hold.
     */
    @Throws(CardServiceException::class, IOException::class)
    fun <T> read(
        ps: PassportService,
        fid: Short,
        maxBlockSize: Int,
        name: String,
        parse: (InputStream) -> T,
    ): T = parse(bytes(ps, fid, maxBlockSize, name), name, parse)

    /** File [fid]'s bytes exactly as the chip stores them; see [read]. */
    @Throws(CardServiceException::class, IOException::class)
    fun bytes(ps: PassportService, fid: Short, maxBlockSize: Int, name: String): ByteArray {
        checkLengths(ps)
        try {
            val input = ps.getInputStream(fid, maxBlockSize)
            return ByteArray(input.length).also { DataInputStream(input).readFully(it) }
        } catch (@Suppress("TooGenericExceptionCaught") e: Exception) {
            // Deliberately broad: JMRTD wraps what the sender throws, so the
            // refusal is looked for anywhere in the chain.
            val refusal = generateSequence<Throwable>(e) { it.cause }.filterIsInstance<FileTooLarge>().firstOrNull()
            // A new exception, without JMRTD's chain: a status word in that
            // chain would make the refusal read as the chip's.
            if (refusal != null) throw IOException("$name ${refusal.message}")
            throw e
        }
    }

    /** [parse] over [bytes]; see the class comment for the OutOfMemoryError. */
    @Throws(IOException::class)
    fun <T> parse(bytes: ByteArray, name: String, parse: (InputStream) -> T): T = try {
        parse(ByteArrayInputStream(bytes))
    } catch (e: OutOfMemoryError) {
        // Deliberately caught: see the class comment.
        throw IOException("$name declares more bytes than memory can hold", e)
    }

    /**
     * Puts [LengthCheckingSender] under both of [ps]'s file systems, once.
     *
     * @throws IOException when the JMRTD in use does not have the fields this
     *   needs: the read then fails rather than going ahead unchecked.
     */
    @Synchronized
    @Throws(IOException::class)
    fun checkLengths(ps: PassportService) = withJmrtdFields("check file lengths") {
        for (fs in fileSystems(ps)) {
            val sender = senderField().get(fs) as APDULevelReadBinaryCapable
            if (sender !is LengthCheckingSender) senderField().set(fs, LengthCheckingSender(sender))
        }
    }

    /** Whether [ps]'s file systems both check lengths; for tests. */
    fun checksLengths(ps: PassportService): Boolean = withJmrtdFields("inspect file systems") {
        fileSystems(ps).all { senderField().get(it) is LengthCheckingSender }
    }

    private fun fileSystems(ps: PassportService): List<DefaultFileSystem> = fileSystemFieldNames.map { name ->
        PassportService::class.java.getDeclaredField(name).apply { isAccessible = true }.get(ps) as DefaultFileSystem
    }

    private fun senderField(): Field =
        DefaultFileSystem::class.java.getDeclaredField(SENDER_FIELD_NAME).apply { isAccessible = true }

    private inline fun <T> withJmrtdFields(what: String, block: () -> T): T = try {
        block()
    } catch (e: ReflectiveOperationException) {
        throw IOException("Cannot $what: this JMRTD does not have the fields the library expects", e)
    } catch (e: ClassCastException) {
        throw IOException("Cannot $what: this JMRTD's file systems are not the types the library expects", e)
    }

    /**
     * A READ BINARY sender that checks the length in every answer starting
     * at the beginning of a file. That answer is the one `DefaultFileSystem`
     * sizes its buffer by, read the same way as JMRTD 0.8.8's
     * `getFileLength` (checked with javap): an answer shorter than asked for
     * is the whole file, EF.CVCA is 36 bytes whatever it says, and otherwise
     * the BER-TLV length counts. A header that does not parse is passed on,
     * and the file system fails the file itself.
     */
    private class LengthCheckingSender(private val sender: APDULevelReadBinaryCapable) : APDULevelReadBinaryCapable {
        override fun sendSelectApplet(wrapper: APDUWrapper?, aid: ByteArray?) = sender.sendSelectApplet(wrapper, aid)
        override fun sendSelectMF() = sender.sendSelectMF()
        override fun sendSelectFile(wrapper: APDUWrapper?, fid: Short) = sender.sendSelectFile(wrapper, fid)

        override fun sendReadBinary(
            wrapper: APDUWrapper?,
            sfi: Int,
            offset: Int,
            le: Int,
            isSFIEnabled: Boolean,
            isTLVEncodedOffsetNeeded: Boolean,
        ): ByteArray? {
            val answer = sender.sendReadBinary(wrapper, sfi, offset, le, isSFIEnabled, isTLVEncodedOffsetNeeded)
            if (offset == 0 && answer != null && answer.size >= le) {
                val declared = declaredLength(answer)
                if (declared != null && declared !in 0..MAX_FILE_BYTES) throw FileTooLarge(declared)
            }
            return answer
        }

        private fun declaredLength(header: ByteArray): Int? = try {
            TLVInputStream(ByteArrayInputStream(header)).use { tlv ->
                if (tlv.readTag() == CVCA_TAG) CVCA_LENGTH else tlv.readLength()
            }
        } catch (@Suppress("SwallowedException") e: IOException) {
            // Deliberately swallowed: the file system parses the same header next and fails the file.
            null
        }
    }

    /** A file declaring more than the limit; turned into an IOException naming the file. */
    private class FileTooLarge(declared: Int) : RuntimeException(
        "declares ${Integer.toUnsignedString(declared)} bytes, over the $MAX_FILE_BYTES-byte limit"
    )
}
