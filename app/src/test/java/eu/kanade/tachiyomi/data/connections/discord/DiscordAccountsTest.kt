package eu.kanade.tachiyomi.data.connections.discord

import eu.kanade.domain.connections.service.ConnectionsPreferences
import eu.kanade.tachiyomi.data.connections.ConnectionsManager
import io.mockk.every
import io.mockk.spyk
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import tachiyomi.core.common.preference.InMemoryPreferenceStore
import tachiyomi.core.common.preference.InMemoryPreferenceStore.InMemoryPreference
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.InjektScope
import uy.kohesive.injekt.api.addSingleton
import uy.kohesive.injekt.registry.default.DefaultRegistrar

// KMK -->
class DiscordAccountsTest {
    private val json: Json = Json
    private val accountsPreference = spyk(InMemoryPreference("fixture_accounts", null, ""))
    private val tokenPreference = spyk(InMemoryPreference("fixture_token", null, ""))
    private val usernamePreference = InMemoryPreference("fixture_username", null, "")
    private val passwordPreference = InMemoryPreference("fixture_password", null, "")
    private val enabledPreference = InMemoryPreference("fixture_rpc", null, false)
    private val preferences = spyk(ConnectionsPreferences(InMemoryPreferenceStore())) {
        every { discordAccounts() } returns accountsPreference
        every { connectionsToken(any()) } returns tokenPreference
        every { connectionsUsername(any()) } returns usernamePreference
        every { connectionsPassword(any()) } returns passwordPreference
        every { enableDiscordRPC() } returns enabledPreference
    }
    private val active = DiscordAccount(id = "a", username = "Fixture A", token = "fixture-a", isActive = true)
    private val inactive = DiscordAccount(id = "b", username = "Fixture B", token = "fixture-b")
    private lateinit var previousInjekt: InjektScope
    private lateinit var discord: Discord

    @BeforeEach
    fun setUp() {
        previousInjekt = Injekt
        Injekt = InjektScope(DefaultRegistrar()).apply {
            addSingleton(preferences)
            addSingleton(json)
        }
        discord = Discord(ConnectionsManager.DISCORD)
        accountsPreference.set(json.encodeToString(listOf(active, inactive)))
        tokenPreference.set(active.token)
        usernamePreference.set("Fixture login")
        passwordPreference.set("Fixture credential")
        enabledPreference.set(true)
        every { tokenPreference.changes() } answers { flow { emit(tokenPreference.get()) } }
    }

    @AfterEach
    fun tearDown() {
        Injekt = previousInjekt
    }

    @Test
    fun `removing the connection owner clears credentials and RPC without promoting another account`() {
        assertTrue(discord.removeAccount(active.id))

        assertEquals(listOf(inactive), discord.getAccounts())
        assertFalse(discord.isLogged)
        assertEquals("", tokenPreference.get())
        assertEquals("", usernamePreference.get())
        assertEquals("", passwordPreference.get())
        assertFalse(enabledPreference.get())
    }

    @Test
    fun `removing another saved account preserves the active credentials and RPC`() {
        assertFalse(discord.removeAccount(inactive.id))

        assertEquals(listOf(active), discord.getAccounts())
        assertEquals(active.token, tokenPreference.get())
        assertTrue(discord.isLogged)
        assertTrue(enabledPreference.get())
    }

    @Test
    fun `stale active flags never clear a different current token`() {
        accountsPreference.set(json.encodeToString(listOf(active.copy(isActive = false), inactive.copy(isActive = true))))

        assertFalse(discord.removeAccount(inactive.id))
        assertEquals(active.token, tokenPreference.get())
        assertTrue(enabledPreference.get())
    }

    @Test
    fun `the actual token owner is disconnected even when its saved flag is stale`() {
        tokenPreference.set(inactive.token)

        assertTrue(discord.removeAccount(inactive.id))
        assertEquals(listOf(active), discord.getAccounts())
        assertFalse(discord.isLogged)
        assertFalse(enabledPreference.get())
    }

    @Test
    fun `removing one duplicate saved credential does not disconnect its remaining owner`() {
        val duplicate = inactive.copy(token = active.token)
        accountsPreference.set(json.encodeToString(listOf(active, duplicate)))

        assertFalse(discord.removeAccount(active.id))
        assertEquals(listOf(duplicate), discord.getAccounts())
        assertEquals(active.token, tokenPreference.get())
        assertTrue(enabledPreference.get())
    }

    @Test
    fun `missing remove and selection keep all current account state`() {
        val originalAccounts = accountsPreference.get()

        assertFalse(discord.removeAccount("absent"))
        discord.setActiveAccount("absent")

        assertEquals(originalAccounts, accountsPreference.get())
        assertEquals(active.token, tokenPreference.get())
        assertTrue(enabledPreference.get())
    }

    @Test
    fun `failed account persistence leaves current credentials untouched for every mutation`() {
        val originalAccounts = accountsPreference.get()
        every { accountsPreference.set(any()) } throws IllegalStateException("Fixture write failed")

        assertThrows(IllegalStateException::class.java) { discord.removeAccount(active.id) }
        assertThrows(IllegalStateException::class.java) { discord.setActiveAccount(inactive.id) }
        assertThrows(IllegalStateException::class.java) { discord.addAccount(inactive.copy(isActive = true)) }

        assertEquals(originalAccounts, accountsPreference.get())
        assertEquals(active.token, tokenPreference.get())
        assertTrue(enabledPreference.get())
    }

    @Test
    fun `connection status follows the active token after a saved account is selected`() = runTest {
        discord.removeAccount(active.id)
        assertFalse(discord.isLoggedInFlow.first())

        discord.setActiveAccount(inactive.id)
        assertTrue(discord.isLoggedInFlow.first())
        assertEquals(inactive.token, tokenPreference.get())
        assertEquals(listOf(inactive.copy(isActive = true)), discord.getAccounts())
    }
}
// KMK <--
