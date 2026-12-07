package eu.kanade.presentation.library.components

import eu.kanade.tachiyomi.ui.manga.MangaNotesStore
import eu.kanade.tachiyomi.ui.manga.TakimiMetadataStore

import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.LocalLibrary
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import eu.kanade.tachiyomi.ui.manga.SourceRadar
import tachiyomi.core.common.preference.PreferenceStore
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.tooling.preview.PreviewLightDark
import androidx.compose.ui.unit.dp
import eu.kanade.domain.extension.interactor.GetExtensionLanguages.Companion.getLanguageIconID
import eu.kanade.domain.source.model.icon
import eu.kanade.presentation.theme.TachiyomiPreviewTheme
import eu.kanade.tachiyomi.R
import tachiyomi.domain.source.model.Source
import tachiyomi.presentation.core.components.Badge
import tachiyomi.presentation.core.components.BadgeGroup
import tachiyomi.source.local.isLocal

@Composable
internal fun DownloadsBadge(count: Long) {
    if (count > 0) {
        Badge(
            text = "$count",
            color = MaterialTheme.colorScheme.tertiary,
            textColor = MaterialTheme.colorScheme.onTertiary,
        )
    }
}

@Composable
internal fun UnreadBadge(count: Long) {
    if (count > 0) {
        Badge(text = "$count")
    }
}

// TakimiSU -->
internal data class TakimiLibraryUiState(
    val showRadarBadge: Boolean,
    val aheadMap: Map<Long, Int>,
    val pinnedIds: Set<Long>,
    val ratingsMap: Map<Long, Int>,
    val noteIds: Set<Long>,
    val showProgressBar: Boolean,
    val showRatingBadge: Boolean,
    val showPinBadge: Boolean = true,
    val showNoteBadge: Boolean = true,
    val compactMetaBadges: Boolean = true,
    val metaBadgesOnEnd: Boolean = true,
)

@Composable
internal fun rememberTakimiLibraryUiState(): TakimiLibraryUiState {
    val prefStore = remember { Injekt.get<PreferenceStore>() }
    val showRadarPref = remember { prefStore.getBoolean(SourceRadar.SHOW_BADGE_PREF_KEY, true) }
    val showProgressPref = remember { prefStore.getBoolean(TakimiMetadataStore.SHOW_PROGRESS_BAR_PREF_KEY, true) }
    val showRatingPref = remember { prefStore.getBoolean(TakimiMetadataStore.SHOW_RATING_BADGE_PREF_KEY, true) }
    val showPinPref = remember { prefStore.getBoolean(TakimiMetadataStore.SHOW_PIN_BADGE_PREF_KEY, true) }
    val showNotePref = remember { prefStore.getBoolean(TakimiMetadataStore.SHOW_NOTE_BADGE_PREF_KEY, true) }
    val compactMetaPref = remember { prefStore.getBoolean(TakimiMetadataStore.META_BADGES_COMPACT_PREF_KEY, true) }
    val metaEndPref = remember { prefStore.getBoolean(TakimiMetadataStore.META_BADGES_END_PREF_KEY, true) }

    val showRadar by showRadarPref.changes().collectAsState(initial = showRadarPref.get())
    val showProgress by showProgressPref.changes().collectAsState(initial = showProgressPref.get())
    val showRating by showRatingPref.changes().collectAsState(initial = showRatingPref.get())
    val showPin by showPinPref.changes().collectAsState(initial = showPinPref.get())
    val showNote by showNotePref.changes().collectAsState(initial = showNotePref.get())
    val compactMeta by compactMetaPref.changes().collectAsState(initial = compactMetaPref.get())
    val metaEnd by metaEndPref.changes().collectAsState(initial = metaEndPref.get())

    remember {
        SourceRadar.ensureAheadMapLoaded(prefStore)
        TakimiMetadataStore.ensureLoaded(prefStore)
        MangaNotesStore.ensureLoaded(prefStore)
        true
    }

    val aheadMap by SourceRadar.aheadMap.collectAsState()
    val pinnedIds by TakimiMetadataStore.pinnedIds.collectAsState()
    val ratingsMap by TakimiMetadataStore.ratingsMap.collectAsState()
    val notesMap by MangaNotesStore.notesMap.collectAsState()
    val noteIds = remember(notesMap) { notesMap.keys }

    return remember(
        showRadar, aheadMap, pinnedIds, ratingsMap, noteIds,
        showProgress, showRating, showPin, showNote, compactMeta, metaEnd,
    ) {
        TakimiLibraryUiState(
            showRadarBadge = showRadar,
            aheadMap = aheadMap,
            pinnedIds = pinnedIds,
            ratingsMap = ratingsMap,
            noteIds = noteIds,
            showProgressBar = showProgress,
            showRatingBadge = showRating,
            showPinBadge = showPin,
            showNoteBadge = showNote,
            compactMetaBadges = compactMeta,
            metaBadgesOnEnd = metaEnd,
        )
    }
}

@Composable
internal fun RadarAheadBadge(aheadBy: Int) {
    if (aheadBy > 0) {
        Badge(
            text = "⚡+$aheadBy",
            color = MaterialTheme.colorScheme.secondary,
            textColor = MaterialTheme.colorScheme.onSecondary,
        )
    }
}

@Composable
internal fun RadarAheadBadge(mangaId: Long) {
    val uiState = rememberTakimiLibraryUiState()
    if (!uiState.showRadarBadge) return
    RadarAheadBadge(aheadBy = uiState.aheadMap[mangaId] ?: 0)
}

@Composable
internal fun TakimiCoverMetaBadges(
    mangaId: Long,
    uiState: TakimiLibraryUiState,
    inEndSlot: Boolean = false,
    singleSlot: Boolean = false,
) {
    if ((singleSlot || !inEndSlot) && uiState.showRadarBadge) {
        val aheadBy = uiState.aheadMap[mangaId] ?: 0
        if (aheadBy > 0) {
            RadarAheadBadge(aheadBy = aheadBy)
        }
    }
    val renderMetaHere = singleSlot || (if (uiState.metaBadgesOnEnd) inEndSlot else !inEndSlot)
    if (!renderMetaHere) return

    val showPin = uiState.showPinBadge && mangaId in uiState.pinnedIds
    val rating = if (uiState.showRatingBadge) uiState.ratingsMap[mangaId] ?: 0 else 0
    val showNote = uiState.showNoteBadge && mangaId in uiState.noteIds

    if (uiState.compactMetaBadges) {
        val parts = buildList {
            if (showPin) add("📌")
            if (rating > 0) add("★$rating")
            if (showNote) add("✎")
        }
        if (parts.isNotEmpty()) {
            Badge(
                text = parts.joinToString(" "),
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.92f),
                textColor = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    } else {
        if (showPin) {
            Badge(
                text = "📌",
                color = MaterialTheme.colorScheme.primaryContainer,
                textColor = MaterialTheme.colorScheme.onPrimaryContainer,
            )
        }
        if (rating > 0) {
            Badge(
                text = "★$rating",
                color = MaterialTheme.colorScheme.tertiaryContainer,
                textColor = MaterialTheme.colorScheme.onTertiaryContainer,
            )
        }
        if (showNote) {
            Badge(
                text = "✎",
                color = MaterialTheme.colorScheme.surfaceVariant,
                textColor = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
// TakimiSU <--

@Composable
internal fun LanguageBadge(
    isLocal: Boolean,
    sourceLanguage: String,
    // KMK -->
    useLangIcon: Boolean = true,
    // KMK <--
) {
    // KMK -->
    if (!isLocal && sourceLanguage.isNotEmpty()) {
        if (useLangIcon) {
            val iconResId = getLanguageIconID(sourceLanguage) ?: R.drawable.globe
            Badge(
                painter = painterResource(id = iconResId),
                color = Color.Transparent,
                modifier = Modifier
                    .width(25.dp)
                    .height(18.dp),
            )
        } else {
            // KMK <--
            Badge(
                text = sourceLanguage.uppercase(),
                color = MaterialTheme.colorScheme.tertiary,
                textColor = MaterialTheme.colorScheme.onTertiary,
            )
        }
    }
}

// KMK -->
@Composable
fun SourceIconBadge(
    source: Source?,
) {
    if (source == null) return
    val icon = source.icon

    when {
        source.isStub && icon == null -> {
            Badge(
                imageVector = Icons.Filled.Warning,
                iconColor = MaterialTheme.colorScheme.error,
                color = MaterialTheme.colorScheme.errorContainer,
            )
        }
        icon != null -> {
            Badge(
                imageBitmap = icon,
                modifier = Modifier
                    .scale(1.3f)
                    .height(18.dp),
            )
        }
        source.isLocal() -> {
            Badge(
                imageVector = Icons.Outlined.Folder,
                color = MaterialTheme.colorScheme.tertiary,
                iconColor = MaterialTheme.colorScheme.onTertiary,
            )
        }
        else -> {
            // Default source icon (if source doesn't have an icon)
            Badge(
                imageVector = Icons.Outlined.LocalLibrary,
                color = MaterialTheme.colorScheme.tertiary,
                iconColor = MaterialTheme.colorScheme.onTertiary,
            )
        }
    }
}
// KMK <--

@PreviewLightDark
@Composable
private fun BadgePreview() {
    TachiyomiPreviewTheme {
        BadgeGroup {
            DownloadsBadge(count = 10)
            UnreadBadge(count = 10)
            LanguageBadge(isLocal = true, sourceLanguage = "en")
            LanguageBadge(isLocal = false, sourceLanguage = "en", useLangIcon = false)
            LanguageBadge(isLocal = false, sourceLanguage = "vi")
        }
    }
}
