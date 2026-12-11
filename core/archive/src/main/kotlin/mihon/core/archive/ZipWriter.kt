package mihon.core.archive

import android.content.Context
import android.system.Os
import android.system.StructStat
import com.hippo.unifile.UniFile
import me.zhanghai.android.libarchive.Archive
import me.zhanghai.android.libarchive.ArchiveEntry
import me.zhanghai.android.libarchive.ArchiveEntry.AE_IFREG
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.channels.Channels

class ZipWriter(
    val context: Context,
    file: UniFile,
    // SY -->
    encrypt: Boolean = false,
    // SY <--
) : Closeable {
    private val pfd = file.openFileDescriptor(context, "wt")
    private val archive = Archive.writeNew()
    private val entry = ArchiveEntry.new2(archive)
    private val buffer = ByteBuffer.allocateDirect(
        // SY -->
        BUFFER_SIZE,
        // SY <--
    )

    private var opened = false
    private var closed = false

    init {
        try {
            Archive.setCharset(archive, Charsets.UTF_8.name().toByteArray())
            Archive.writeSetFormatZip(archive)
            Archive.writeZipSetCompressionStore(archive)
            // SY -->
            if (encrypt) {
                Archive.writeSetOptions(archive, CbzCrypto.getPreferredEncryptionAlgo())
                Archive.writeSetPassphrase(archive, CbzCrypto.getDecryptedPasswordCbz())
            }
            // SY <--
            Archive.writeOpenFd(archive, pfd.fd)
            opened = true
        } catch (e: Throwable) {
            runCatching { close() }.exceptionOrNull()?.let(e::addSuppressed)
            throw e
        }
    }

    fun write(file: UniFile) {
        file.openFileDescriptor(context, "r").use {
            val fd = it.fileDescriptor
            ArchiveEntry.clear(entry)
            ArchiveEntry.setPathnameUtf8(entry, file.name)
            val stat = Os.fstat(fd)
            ArchiveEntry.setStat(entry, stat.toArchiveStat())
            Archive.writeHeader(archive, entry)
            var remaining = stat.st_size
            while (true) {
                buffer.clear()
                val read = Os.read(fd, buffer)
                if (read == 0) break
                if (read > remaining) throw IOException("Archive entry exceeds its declared size")
                remaining -= read
                buffer.flip()
                writeBuffer()
            }
            if (remaining != 0L) throw IOException("Archive entry ended before its declared size")
            Archive.writeFinishEntry(archive)
        }
    }

    // KMK -->
    fun write(input: InputStream, fileName: String) {
        ArchiveEntry.clear(entry)
        ArchiveEntry.setPathnameUtf8(entry, fileName)
        ArchiveEntry.setFiletype(entry, AE_IFREG)
        Archive.writeHeader(archive, entry)
        val channel = Channels.newChannel(input)
        var hasData = false
        while (true) {
            buffer.clear()
            val count = channel.read(buffer)
            if (count < 0) break
            if (count == 0) throw IOException("Archive input made no progress")
            hasData = true
            buffer.flip()
            writeBuffer()
        }
        if (!hasData) throw IOException("Empty local archive entry")
        Archive.writeFinishEntry(archive)
    }

    private fun writeBuffer() {
        while (buffer.hasRemaining()) {
            val before = buffer.position()
            Archive.writeData(archive, buffer)
            if (buffer.position() <= before) throw IOException("Archive writer accepted no data")
        }
    }

    override fun close() {
        if (closed) return
        closed = true
        pfd.use {
            try {
                if (opened) Archive.writeClose(archive)
            } finally {
                ArchiveEntry.free(entry)
                Archive.writeFree(archive)
            }
        }
    }
    // KMK <--

    // SY -->
    companion object {
        private const val BUFFER_SIZE = 8192
    }
    // SY <--
}

private fun StructStat.toArchiveStat() = ArchiveEntry.StructStat().apply {
    stDev = st_dev
    stMode = st_mode
    stNlink = st_nlink.toInt()
    stUid = st_uid
    stGid = st_gid
    stRdev = st_rdev
    stSize = st_size
    stBlksize = st_blksize
    stBlocks = st_blocks
    stAtim = st_atime.toTimespec()
    stMtim = st_mtime.toTimespec()
    stCtim = st_ctime.toTimespec()
    stIno = st_ino
}

private fun Long.toTimespec() = ArchiveEntry.StructTimespec().also { it.tvSec = this }
