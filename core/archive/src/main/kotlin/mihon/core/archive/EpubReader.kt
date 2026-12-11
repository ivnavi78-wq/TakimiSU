package mihon.core.archive

import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.parser.Parser
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.net.URI

/**
 * Wrapper over ArchiveReader to load files in epub format.
 */
class EpubReader(private val reader: ArchiveReader) : Closeable by reader {

    /**
     * Path separator used by this epub.
     */
    private val pathSeparator = getPathSeparator()

    // KMK -->
    val encrypted: Boolean get() = reader.encrypted
    // KMK <--

    /**
     * Returns an input stream for reading the contents of the specified zip file entry.
     */
    fun getInputStream(entryName: String): InputStream? {
        return reader.getInputStream(entryName)
    }

    /**
     * Returns the path of all the images found in the epub file.
     */
    // KMK -->
    fun getImagesFromPages(checkActive: () -> Unit = {}): List<String> = imagesInReadingOrder(checkActive).toList()

    fun getFirstImageFromPages(): String? = imagesInReadingOrder {}.firstOrNull()

    private fun imagesInReadingOrder(checkActive: () -> Unit): Sequence<String> = sequence {
        checkActive()
        val ref = getPackageHref()
        val doc = getPackageDocument(ref)
        val manifest = doc.select("manifest > item").associateBy { it.attr("id") }
        val basePath = ref.substringBeforeLast(pathSeparator, "")
        for (itemRef in doc.select("spine > itemref")) {
            checkActive()
            val item = manifest[itemRef.attr("idref")] ?: continue
            val entry = resolveZipPath(basePath, item.attr("href")) ?: continue
            val type = item.attr("media-type")
            if (type.startsWith("image/") && type != "image/svg+xml") {
                yield(entry)
                continue
            }
            if (type !in PAGE_TYPES) continue
            val parser = if (type == "text/html") Parser.htmlParser() else Parser.xmlParser()
            val page = getInputStream(entry)?.use { Jsoup.parse(it, null, "", parser) }
                ?: throw IOException("Missing EPUB spine document: $entry")
            val parent = entry.substringBeforeLast(pathSeparator, "")
            for (element in page.allElements) {
                val href = when (element.tagName().substringAfter(':')) {
                    "img" -> element.attr("src")
                    "image" -> element.attr("href").ifBlank { element.attr("xlink:href") }
                    else -> continue
                }
                resolveZipPath(parent, href)?.let { yield(it) }
            }
        }
    }

    fun getPackageHref(): String {
        val meta = getInputStream("META-INF${pathSeparator}container.xml")
        val roots = meta?.use { Jsoup.parse(it, null, "", Parser.xmlParser()).getElementsByTag("rootfile") }
        val root = roots?.firstOrNull { it.attr("media-type") == "application/oebps-package+xml" }
            ?: roots?.firstOrNull()
        return resolveZipPath("", root?.attr("full-path").orEmpty()) ?: "OEBPS${pathSeparator}content.opf"
    }

    fun getPackageDocument(ref: String): Document {
        return getInputStream(ref)?.use { Jsoup.parse(it, null, "", Parser.xmlParser()) }
            ?: throw IOException("Missing EPUB package: $ref")
    }

    /**
     * Returns the path separator used by the epub file.
     */
    private fun getPathSeparator(): String {
        val meta = getInputStream("META-INF\\container.xml")
        return if (meta != null) {
            meta.close()
            "\\"
        } else {
            "/"
        }
    }

    /**
     * Resolves a zip path from base and relative components and a path separator.
     */
    private fun resolveZipPath(base: String, relative: String): String? {
        if (relative.isBlank()) return null
        val value = relative.replace('\\', '/')
        val uri = try {
            URI(value.replace(" ", "%20"))
        } catch (_: java.net.URISyntaxException) {
            return null
        }
        if (uri.isAbsolute || uri.rawAuthority != null) return null
        val path = uri.path?.takeIf { it.isNotEmpty() } ?: return null
        val parts = ArrayDeque<String>()
        if (!path.startsWith('/')) parts.addAll(base.split(pathSeparator).filter { it.isNotEmpty() })
        for (part in path.split('/')) {
            when (part) {
                "", "." -> Unit
                ".." -> if (parts.removeLastOrNull() == null) return null
                else -> parts.addLast(part)
            }
        }
        return parts.takeUnless { it.isEmpty() }?.joinToString(pathSeparator)
    }

    private companion object {
        val PAGE_TYPES = setOf("application/xhtml+xml", "text/html", "image/svg+xml")
    }
    // KMK <--
}
