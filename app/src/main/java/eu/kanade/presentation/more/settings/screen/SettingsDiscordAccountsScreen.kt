package eu.kanade.presentation.more.settings.screen

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import cafe.adriel.voyager.core.model.StateScreenModel
import cafe.adriel.voyager.core.model.rememberScreenModel
import cafe.adriel.voyager.core.model.screenModelScope
import cafe.adriel.voyager.core.screen.Screen
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.currentOrThrow
import coil3.compose.AsyncImage
import eu.kanade.domain.connections.service.ConnectionsPreferences
import eu.kanade.presentation.components.AppBar
import eu.kanade.tachiyomi.data.connections.ConnectionsManager
import eu.kanade.tachiyomi.data.connections.discord.DiscordAccount
import eu.kanade.tachiyomi.data.connections.discord.DiscordRPCService
import eu.kanade.tachiyomi.ui.setting.connections.DiscordLoginScreen
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import tachiyomi.i18n.MR
import tachiyomi.i18n.kmk.KMR
import tachiyomi.presentation.core.components.material.Scaffold
import tachiyomi.presentation.core.i18n.stringResource
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

object DiscordAccountsScreen : Screen {
    @Suppress("unused")
    private fun readResolve(): Any = DiscordAccountsScreen

    @Composable
    override fun Content() {
        // KMK -->
        val screenModel = rememberScreenModel { DiscordAccountsScreenModel() }
        DiscordAccountsScreenContent(screenModel)
        // KMK <--
    }
}

data class DiscordAccountsScreenState(
    val accounts: List<DiscordAccount> = emptyList(),
    val isLoading: Boolean = false,
    val error: String? = null,
)

@Composable
private fun DiscordAccountsScreenContent(screenModel: DiscordAccountsScreenModel) {
    val navigator = LocalNavigator.currentOrThrow
    val state by screenModel.state.collectAsState()
    // KMK -->
    val context = LocalContext.current
    var removeAccountId by rememberSaveable { mutableStateOf<String?>(null) }
    state.accounts.firstOrNull { it.id == removeAccountId }?.let { account ->
        AlertDialog(
            onDismissRequest = { removeAccountId = null },
            title = { Text(stringResource(KMR.strings.discord_remove_account_title, account.username)) },
            text = { Text(stringResource(KMR.strings.discord_remove_account_message)) },
            dismissButton = {
                TextButton(onClick = { removeAccountId = null }) {
                    Text(stringResource(MR.strings.action_cancel))
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        removeAccountId = null
                        screenModel.removeAccount(account.id, context)
                    },
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                ) {
                    Text(stringResource(MR.strings.action_delete))
                }
            },
        )
    }
    // KMK <--

    Scaffold(
        topBar = {
            AppBar(
                title = stringResource(KMR.strings.discord_accounts),
                navigateUp = navigator::pop,
                actions = {
                    IconButton(
                        onClick = {
                            navigator.push(DiscordLoginScreen())
                        },
                    ) {
                        Icon(
                            imageVector = Icons.Default.Add,
                            contentDescription = stringResource(MR.strings.action_add),
                        )
                    }
                },
            )
        },
    ) { paddingValues ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues),
        ) {
            val (isLoading, error, accounts) = state.let { Triple(it.isLoading, it.error, it.accounts) }
            when {
                isLoading -> {
                    CircularProgressIndicator(
                        modifier = Modifier.align(Alignment.Center),
                    )
                }
                error != null -> {
                    // KMK -->
                    Column(
                        modifier = Modifier
                            .align(Alignment.Center)
                            .padding(16.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(text = error, color = MaterialTheme.colorScheme.error)
                        TextButton(onClick = screenModel::refreshAccounts) {
                            Text(stringResource(MR.strings.action_retry))
                        }
                    }
                    // KMK <--
                }
                // KMK -->
                accounts.isEmpty() -> {
                    Column(
                        modifier = Modifier.align(Alignment.Center).padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Text(
                            text = stringResource(KMR.strings.no_accounts_found),
                            style = MaterialTheme.typography.bodyLarge,
                        )
                        TextButton(onClick = { navigator.push(DiscordLoginScreen()) }) {
                            Text(stringResource(MR.strings.action_add))
                        }
                    }
                }
                // KMK <--
                else -> {
                    LazyColumn(
                        // KMK -->
                        modifier = Modifier.fillMaxSize().selectableGroup(),
                        // KMK <--
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        contentPadding = PaddingValues(16.dp),
                    ) {
                        item {
                            // KMK -->
                            Text(
                                text = stringResource(KMR.strings.discord_accounts_summary, accounts.size),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            // KMK <--
                        }
                        items(accounts.sortedByDescending { it.isActive }, key = { it.id }) { account ->
                            DiscordAccountItem(
                                account = account,
                                // KMK -->
                                onRemove = { removeAccountId = account.id },
                                onSetActive = {
                                    if (!account.isActive) screenModel.setActiveAccount(account.id, context)
                                },
                                // KMK <--
                            )
                        }
                    }
                }
            }
        }
    }
}

class DiscordAccountsScreenModel : StateScreenModel<DiscordAccountsScreenState>(DiscordAccountsScreenState()) {
    private val discord = Injekt.get<ConnectionsManager>().discord
    private val connectionsPreferences = Injekt.get<ConnectionsPreferences>()

    init {
        screenModelScope.launch {
            // KMK -->
            combine(
                connectionsPreferences.discordAccounts().changes(),
                connectionsPreferences.connectionsToken(discord).changes(),
            ) { _, _ -> Unit }.collect { loadAccounts() }
            // KMK <--
        }
        loadAccounts()
    }

    private fun loadAccounts() {
        // KMK -->
        runCatching {
            val accounts = discord.getAccounts()
            val token = connectionsPreferences.connectionsToken(discord).get().takeIf { it.isNotBlank() }
            val current = accounts.firstOrNull { it.token == token && it.isActive }
                ?: accounts.firstOrNull { it.token == token }
            val displayedAccounts = accounts.map { it.copy(isActive = it.id == current?.id) }
            mutableState.update { it.copy(accounts = displayedAccounts, isLoading = false, error = null) }
        }.onFailure { e ->
            mutableState.update {
                it.copy(
                    isLoading = false,
                    error = e.message ?: "Unknown error",
                )
            }
        }
        // KMK <--
    }

    // KMK -->
    fun removeAccount(accountId: String, context: Context) {
        screenModelScope.launch {
            mutableState.update { it.copy(isLoading = true, error = null) }
            runCatching {
                if (discord.removeAccount(accountId)) {
                    // Stop the existing service directly: restarting with an empty token does not close its socket.
                    context.stopService(Intent(context, DiscordRPCService::class.java))
                }
                loadAccounts()
            }.onFailure { e ->
                mutableState.update {
                    it.copy(
                        isLoading = false,
                        error = e.message ?: "Unknown error",
                    )
                }
            }
        }
    }

    // KMK <--

    fun setActiveAccount(accountId: String, context: Context) {
        screenModelScope.launch {
            mutableState.update { it.copy(isLoading = true, error = null) }
            runCatching {
                discord.setActiveAccount(accountId)
                discord.restartRichPresence(context)
                loadAccounts()
            }.onFailure { e ->
                mutableState.update { it.copy(isLoading = false, error = e.message ?: "Unknown error") }
            }
        }
    }

    fun refreshAccounts() {
        loadAccounts()
    }
}

@Composable
private fun DiscordAccountItem(
    account: DiscordAccount,
    onRemove: () -> Unit,
    onSetActive: () -> Unit,
) {
    // KMK -->
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        color = if (account.isActive) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .selectable(selected = account.isActive, role = Role.RadioButton, onClick = onSetActive)
                .padding(horizontal = 12.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            AsyncImage(
                model = account.avatarUrl,
                contentDescription = null,
                modifier = Modifier.size(40.dp).clip(CircleShape),
            )

            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = 12.dp),
            ) {
                Text(
                    text = account.username,
                    style = MaterialTheme.typography.titleMedium,
                )
                if (account.isActive) {
                    Text(
                        text = stringResource(KMR.strings.active_account),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                    )
                }
            }

            RadioButton(selected = account.isActive, onClick = null)

            IconButton(onClick = onRemove) {
                Icon(
                    imageVector = Icons.Default.Delete,
                    contentDescription = stringResource(MR.strings.action_delete),
                    tint = MaterialTheme.colorScheme.error,
                )
            }
        }
    }
    // KMK <--
}
