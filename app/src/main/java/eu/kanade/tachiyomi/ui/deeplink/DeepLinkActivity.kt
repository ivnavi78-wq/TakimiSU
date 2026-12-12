package eu.kanade.tachiyomi.ui.deeplink

import android.app.Activity
import android.app.SearchManager
import android.content.Context
import android.content.Intent
import android.os.BadParcelableException
import android.os.Bundle
import eu.kanade.tachiyomi.ui.main.MainActivity

class DeepLinkActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // KMK -->
        searchRequest(this, intent)?.let { startActivity(it) }
        // KMK <--
        finish()
    }
}

// KMK -->
/** Only the search actions declared by this activity reach MainActivity. */
internal fun searchRequest(context: Context, incoming: Intent): Intent? {
    val action = incoming.action ?: return null
    if (action !in searchActions) return null
    return try {
        val custom = action == MainActivity.INTENT_SEARCH
        val query = if (custom) {
            incoming.getStringExtra(MainActivity.INTENT_SEARCH_QUERY)
        } else {
            incoming.getStringExtra(SearchManager.QUERY) ?: incoming.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()
        }
        if (query.isNullOrBlank()) return null
        Intent(context, MainActivity::class.java).apply {
            this.action = action
            flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_NEW_TASK
            putExtra(if (custom) MainActivity.INTENT_SEARCH_QUERY else SearchManager.QUERY, query)
            if (custom) {
                incoming.getStringExtra(MainActivity.INTENT_SEARCH_FILTER)?.let { putExtra(MainActivity.INTENT_SEARCH_FILTER, it) }
            }
        }
    } catch (_: BadParcelableException) {
        null
    }
}

private val searchActions = setOf(
    Intent.ACTION_SEARCH,
    Intent.ACTION_SEND,
    "com.google.android.gms.actions.SEARCH_ACTION",
    MainActivity.INTENT_SEARCH,
)
// KMK <--
