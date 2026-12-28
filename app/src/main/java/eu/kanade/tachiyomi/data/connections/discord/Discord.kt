// AM (DISCORD) -->

// Taken from Animiru. Thank you Quickdev for permission!

package eu.kanade.tachiyomi.data.connections.discord

import android.graphics.Color
import eu.kanade.tachiyomi.R
import eu.kanade.tachiyomi.data.connections.ConnectionsService
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.json.Json
import tachiyomi.i18n.kmk.KMR
import timber.log.Timber
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

class Discord(id: Long) : ConnectionsService(id) {

    override fun nameStrRes() = KMR.strings.connections_discord

    override fun getLogo() = R.drawable.ic_discord_24dp

    @Suppress("MagicNumber")
    override fun getLogoColor() = Color.rgb(88, 101, 242)

    override fun logout() {
        super.logout()
        connectionsPreferences.connectionsToken(this).delete()
    }

    override suspend fun login(username: String, password: String) {
        // Not Needed
    }

    override val isLogged: Boolean
        get() = getToken().isNotBlank()

    // KMK -->
    override val isLoggedInFlow: Flow<Boolean> by lazy {
        connectionsPreferences.connectionsToken(this).changes().map { it.isNotBlank() }
    }
    // KMK <--

    override fun getToken(): String {
        return connectionsPreferences.connectionsToken(this).get()
    }

    private val json = Injekt.get<Json>()

    fun getAccounts(): List<DiscordAccount> {
        val accountsJson = connectionsPreferences.discordAccounts().get()
        return try {
            if (accountsJson.isNotBlank()) {
                json.decodeFromString<List<DiscordAccount>>(accountsJson)
            } else {
                emptyList()
            }
        } catch (e: Exception) {
            // KMK -->
            Timber.e("Failed to parse Discord accounts")
            // KMK <--
            emptyList()
        }
    }

    fun addAccount(account: DiscordAccount) {
        val accounts = getAccounts().toMutableList()

        if (account.isActive) {
            accounts.replaceAll { it.copy(isActive = false) }
        }

        val index = accounts.indexOfFirst { it.id == account.id }
        if (index >= 0) {
            accounts[index] = account
        } else {
            accounts.add(account)
        }

        saveAccounts(accounts)
        // KMK -->
        if (account.isActive) {
            connectionsPreferences.connectionsToken(this).set(account.token)
        }
        // KMK <--
    }

    // KMK -->
    /** Returns true when the removed account owned the current RPC connection. */
    fun removeAccount(accountId: String): Boolean {
        val accounts = getAccounts()
        val removed = accounts.filter { it.id == accountId }
        if (removed.isEmpty()) return false
        val remaining = accounts.filterNot { it.id == accountId }
        saveAccounts(remaining)

        val currentToken = getToken()
        val ownsCurrentToken = currentToken.isNotBlank() &&
            removed.any { it.token == currentToken } &&
            remaining.none { it.token == currentToken }
        if (ownsCurrentToken) {
            logout()
            connectionsPreferences.enableDiscordRPC().set(false)
        }
        return ownsCurrentToken
    }
    // KMK <--

    fun setActiveAccount(accountId: String) {
        val accounts = getAccounts().toMutableList()
        // KMK -->
        val selectedAccount = accounts.firstOrNull { it.id == accountId } ?: return
        // KMK <--
        accounts.replaceAll { it.copy(isActive = it.id == accountId) }
        saveAccounts(accounts)
        // KMK -->
        connectionsPreferences.connectionsToken(this).set(selectedAccount.token)
        // KMK <--
    }

    fun restartRichPresence(context: android.content.Context) {
        // Direct restart via service intent
        DiscordRPCService.restart(context)
    }

    private fun saveAccounts(accounts: List<DiscordAccount>) {
        // KMK -->
        // Let the caller report failure before changing the separate active credentials.
        val accountsJson = json.encodeToString(accounts)
        connectionsPreferences.discordAccounts().set(accountsJson)
        // KMK <--
    }
}
// <-- AM (DISCORD)
