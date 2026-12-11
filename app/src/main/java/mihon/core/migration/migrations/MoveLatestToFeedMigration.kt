package mihon.core.migration.migrations

import android.app.Application
import androidx.preference.PreferenceManager
import exh.util.nullIfBlank
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import mihon.core.migration.Migration
import mihon.core.migration.MigrationContext
import tachiyomi.core.common.util.lang.withIOContext
import tachiyomi.domain.source.interactor.InsertFeedSavedSearch
import tachiyomi.domain.source.interactor.InsertSavedSearch
import tachiyomi.domain.source.model.FeedSavedSearch
import tachiyomi.domain.source.model.SavedSearch

class MoveLatestToFeedMigration : Migration {
    override val version: Float = 31f

    override suspend fun invoke(migrationContext: MigrationContext): Boolean = withIOContext {
        val context = migrationContext.get<Application>() ?: return@withIOContext false
        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        val insertSavedSearch = migrationContext.get<InsertSavedSearch>() ?: return@withIOContext false
        val insertFeedSavedSearch = migrationContext.get<InsertFeedSavedSearch>() ?: return@withIOContext false
        val oldSearches = prefs.getStringSet("eh_saved_searches", emptySet()).orEmpty()
        val savedSearch = oldSearches.mapNotNull {
            runCatching {
                val content = Json.decodeFromString<JsonObject>(it.substringAfter(':'))
                SavedSearch(
                    id = -1,
                    source = it.substringBefore(':').toLongOrNull()
                        ?: return@runCatching null,
                    name = content["name"]!!.jsonPrimitive.content,
                    query = content["query"]!!.jsonPrimitive.contentOrNull?.nullIfBlank(),
                    filtersJson = Json.encodeToString(content["filters"]!!.jsonArray),
                )
            }.getOrNull()
        }
        if (savedSearch.isNotEmpty()) {
            insertSavedSearch.awaitAll(savedSearch)
        }
        val oldFeeds = prefs.getStringSet("latest_tab_sources", emptySet()).orEmpty()
        val feedSavedSearch = oldFeeds.mapNotNull {
            FeedSavedSearch(
                id = -1,
                source = it.toLongOrNull() ?: return@mapNotNull null,
                savedSearch = null,
                global = true,
                feedOrder = 0,
            )
        }
        if (feedSavedSearch.isNotEmpty()) {
            insertFeedSavedSearch.awaitAll(feedSavedSearch)
        }
        val editor = prefs.edit()
        if (savedSearch.size == oldSearches.size) editor.remove("eh_saved_searches")
        if (feedSavedSearch.size == oldFeeds.size) editor.remove("latest_tab_sources")
        check(editor.commit()) { "Cannot finalize feed migration" }
        return@withIOContext true
    }
}
