package eu.kanade.presentation.more.settings.screen

import androidx.compose.foundation.layout.RowScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.remember
import cafe.adriel.voyager.core.screen.Screen
import dev.icerock.moko.resources.StringResource
import eu.kanade.presentation.more.settings.Preference
import eu.kanade.presentation.more.settings.PreferenceScaffold
import eu.kanade.presentation.util.LocalBackPress

interface SearchableSettings : Screen {

    @Composable
    @ReadOnlyComposable
    fun getTitleRes(): StringResource

    @Composable
    fun getPreferences(): List<Preference>

    @Composable
    fun RowScope.AppBarAction() {
    }

    @Composable
    override fun Content() {
        val handleBack = LocalBackPress.current
        PreferenceScaffold(
            searchTarget = remember { pendingSearchTarget?.takeIf { it.routeKey == key } },
            titleRes = getTitleRes(),
            onBackPressed = if (handleBack != null) handleBack::invoke else null,
            actions = { AppBarAction() },
            itemsProvider = { getPreferences() },
        )
    }

    // SY -->
    fun isEnabled(): Boolean = true
    // SY <--

    companion object {
        // KMK -->
        internal var pendingSearchTarget: SettingsSearchTarget? = null
        // KMK <--
    }
}

// KMK -->
internal data class SettingsSearchTarget(
    val routeKey: String,
    val title: String,
    val group: String? = null,
    val isHeader: Boolean = false,
)
// KMK <--
