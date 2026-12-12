package eu.kanade.tachiyomi.ui.reader.viewer

import okio.Buffer
import okio.source
import java.io.IOException
import java.io.InputStream

// KMK -->
/** Own the stream until EOF. A detached holder must not keep draining a long page. */
internal fun InputStream.readPageBuffer(checkActive: () -> Unit): Buffer = source().use { input ->
    val result = Buffer()
    do {
        checkActive()
        val n = input.read(result, 8192L)
        if (n == 0L) throw IOException("Page read stalled")
    } while (n != -1L)
    checkActive()
    result
}
// KMK <--
