package eu.kanade.tachiyomi.ui.manga

import android.content.Context
import app.cash.sqldelight.db.SqlDriver
import eu.kanade.tachiyomi.util.system.toast
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.domain.manga.interactor.SetCustomMangaInfo
import tachiyomi.domain.manga.model.CustomMangaInfo
import tachiyomi.i18n.kmk.KMR
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

// KMK -->
private val editWriter = Dispatchers.IO.limitedParallelism(1)

/** Submit in UI order. A confirmed save must survive disposal of its editor. */
internal fun CoroutineScope.saveCustomEdits(
    context: Context,
    writer: SetCustomMangaInfo,
    changes: List<CustomMangaInfo>,
    onSaved: () -> Unit = {},
) {
    if (changes.isEmpty()) return
    launch(start = CoroutineStart.UNDISPATCHED) {
        try {
            withContext(NonCancellable + editWriter) {
                writer.awaitReady()
                var saved = false
                try {
                    for (change in changes) {
                        writer.set(change)
                        saved = true
                    }
                } finally {
                    // Even a partially applied batch must refresh the successful owners once.
                    if (saved) Injekt.get<SqlDriver>().notifyListeners("mangas")
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            context.toast(context.stringResource(KMR.strings.takimi_edit_write_failed))
            return@launch
        }
        onSaved()
    }
}
// KMK <--
