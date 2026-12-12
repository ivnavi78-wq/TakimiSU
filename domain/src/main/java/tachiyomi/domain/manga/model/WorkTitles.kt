package tachiyomi.domain.manga.model

import tachiyomi.core.common.util.TakimiTitleEngine

// KMK -->
fun Manga.declaredAliases(): List<String> = TakimiTitleEngine.aliases(description, ogDescription)

/** The primary source title comes first for edition checks. Search overrides are discovery-only. */
fun Manga.workTitles(): List<String> =
    (listOf(ogTitle, title) + declaredAliases()).map { it.trim() }.filter { it.isNotEmpty() }.distinct()
// KMK <--
