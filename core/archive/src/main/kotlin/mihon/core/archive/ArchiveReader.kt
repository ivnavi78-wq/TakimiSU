package mihon.core.archive

import android.os.ParcelFileDescriptor
import android.system.Os
import android.system.OsConstants
import me.zhanghai.android.libarchive.ArchiveException
import java.io.Closeable
import java.io.FilterInputStream
import java.io.InputStream

class ArchiveReader(pfd: ParcelFileDescriptor) : Closeable {
    val size = pfd.statSize
    val address = Os.mmap(0, size, OsConstants.PROT_READ, OsConstants.MAP_PRIVATE, pfd.fileDescriptor, 0)

    private val mappingLock = Any()
    private var activeStreams = 0
    private var closed = false

    // SY -->
    var encrypted: Boolean = false
        private set
    var wrongPassword: Boolean? = null
        private set

    init {
        try {
            checkEncryptionStatus()
        } catch (e: Throwable) {
            close()
            throw e
        }
    }
    // SY <--

    @PublishedApi
    internal fun openArchive(encrypted: Boolean): ArchiveInputStream = synchronized(mappingLock) {
        check(!closed) { "Archive reader is closed" }
        val stream = ArchiveInputStream(address, size, encrypted)
        activeStreams++
        stream
    }

    @PublishedApi
    internal fun releaseArchive(stream: ArchiveInputStream) {
        try {
            stream.close()
        } finally {
            synchronized(mappingLock) {
                activeStreams--
                if (closed && activeStreams == 0) Os.munmap(address, size)
            }
        }
    }

    inline fun <T> useEntries(block: (Sequence<ArchiveEntry>) -> T): T {
        val stream = openArchive(encrypted)
        try {
            return block(generateSequence { stream.getNextEntry() })
        } finally {
            releaseArchive(stream)
        }
    }

    // KMK -->
    /** The current entry stream is borrowed until the callback returns. */
    fun forEachEntry(block: (ArchiveEntry, InputStream) -> Unit) {
        val stream = openArchive(encrypted)
        try {
            while (true) {
                val entry = stream.getNextEntry() ?: break
                block(entry, stream)
            }
        } finally {
            releaseArchive(stream)
        }
    }
    // KMK <--

    // KMK -->
    /** EPUB references are paths. Page loaders already have the exact directory entry. */
    fun getInputStream(entryName: String): InputStream? = openEntry(entryName, -1)

    fun getInputStream(entry: ArchiveEntry): InputStream? = openEntry(entry.name, entry.ordinal)

    private fun openEntry(entryName: String, ordinal: Int): InputStream? {
        val archive = openArchive(encrypted)
        var handedOff = false
        try {
            while (true) {
                val entry = archive.getNextEntry() ?: break
                if (ordinal >= 0 && entry.ordinal > ordinal) break
                if ((ordinal < 0 || entry.ordinal == ordinal) && entry.name == entryName) {
                    val stream = object : FilterInputStream(archive) {
                        private var released = false

                        @Synchronized
                        override fun close() {
                            if (released) return
                            released = true
                            releaseArchive(archive)
                        }
                    }
                    handedOff = true
                    return stream
                }
            }
            return null
        } finally {
            if (!handedOff) releaseArchive(archive)
        }
    }

    // KMK <--

    // SY -->
    private fun checkEncryptionStatus() {
        val archive = openArchive(false)
        try {
            while (true) {
                val entry = archive.getNextEntry() ?: break
                if (entry.isEncrypted) {
                    encrypted = true
                    isPasswordIncorrect(entry)
                    break
                }
            }
        } finally {
            releaseArchive(archive)
        }
    }

    private fun isPasswordIncorrect(entry: ArchiveEntry) {
        try {
            getInputStream(entry).use { stream ->
                stream!!.read()
            }
        } catch (e: ArchiveException) {
            if (e.message == "Incorrect passphrase") {
                wrongPassword = true
                return
            }
            throw e
        }
        wrongPassword = false
    }
    // SY <--

    override fun close() {
        synchronized(mappingLock) {
            if (closed) return
            closed = true
            if (activeStreams == 0) Os.munmap(address, size)
        }
    }
}
