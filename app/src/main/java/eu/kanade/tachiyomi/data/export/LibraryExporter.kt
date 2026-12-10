package eu.kanade.tachiyomi.data.export

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import tachiyomi.domain.manga.model.Manga
import java.io.IOException

object LibraryExporter {

    data class ExportOptions(
        val includeTitle: Boolean,
        val includeAuthor: Boolean,
        val includeArtist: Boolean,
    )

    suspend fun exportToCsv(
        context: Context,
        uri: Uri,
        favorites: List<Manga>,
        options: ExportOptions,
        onExportComplete: () -> Unit,
    ) {
        withContext(Dispatchers.IO) {
            // KMK -->
            val output = context.contentResolver.openOutputStream(uri)
                ?: throw IOException("Unable to open CSV output stream")
            output.bufferedWriter(Charsets.UTF_8).use { writer ->
                favorites.forEachIndexed { index, manga ->
                    ensureActive()
                    if (index > 0) writer.write("\r\n")
                    val columns = buildList {
                        if (options.includeTitle) add(manga.title)
                        if (options.includeAuthor) add(manga.author)
                        if (options.includeArtist) add(manga.artist)
                    }
                    columns.joinTo(writer, separator = ",") { value ->
                        if (value.isNullOrBlank()) {
                            ""
                        } else if (escapeRequired.any { value.contains(it) }) {
                            "\"" + value.replace("\"", "\"\"") + "\""
                        } else {
                            value
                        }
                    }
                }
            }
            onExportComplete()
        }
    }

    private val escapeRequired = listOf("\r", "\n", "\"", ",")
}
