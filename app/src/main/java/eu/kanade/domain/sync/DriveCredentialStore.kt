package eu.kanade.domain.sync

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import androidx.preference.PreferenceManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.stateIn
import tachiyomi.core.common.preference.Preference
import tachiyomi.core.common.preference.PreferenceStore
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.security.KeyStore
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

internal class DriveTokens(val access: String, val refresh: String)

/** Versioned AES-GCM envelope bound to its purpose. */
internal object SyncCredentialCipher {
    private const val PREFIX = "v1:"
    private fun aad(purpose: String) = "TakimiSU:$purpose:v1".toByteArray(Charsets.UTF_8)

    fun seal(key: SecretKey, bytes: ByteArray, purpose: String): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key)
        cipher.updateAAD(aad(purpose))
        check(cipher.iv.size == 12)
        return PREFIX + Base64.getEncoder().encodeToString(cipher.iv + cipher.doFinal(bytes))
    }

    fun open(key: SecretKey, value: String, purpose: String): ByteArray {
        require(value.startsWith(PREFIX))
        val bytes = Base64.getDecoder().decode(value.removePrefix(PREFIX))
        require(bytes.size >= 12 + 16)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, bytes, 0, 12))
        cipher.updateAAD(aad(purpose))
        return cipher.doFinal(bytes, 12, bytes.size - 12)
    }
}

internal object SyncAndroidKeyStore {
    private fun store(): KeyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    fun key(alias: String, allowCreate: Boolean): SecretKey {
        val store = store()
        val existing = store.getKey(alias, null)
        if (existing is SecretKey) return existing
        check(allowCreate && !store.containsAlias(alias))
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(
                KeyGenParameterSpec.Builder(
                    alias,
                    KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
                )
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .build(),
            )
        }.generateKey()
    }

    fun delete(alias: String) = store().deleteEntry(alias)
}

/** Versioned, authenticated token pair. Never log plaintext or ciphertext. */
internal object DriveTokenCipher {
    private const val PURPOSE = "GoogleDrive:token-pair"

    fun encrypt(key: SecretKey, tokens: DriveTokens): String {
        val bytes = ByteArrayOutputStream().apply {
            DataOutputStream(this).use {
                it.writeUTF(tokens.access)
                it.writeUTF(tokens.refresh)
            }
        }.toByteArray()
        return SyncCredentialCipher.seal(key, bytes, PURPOSE)
    }

    fun decrypt(key: SecretKey, value: String): DriveTokens =
        DataInputStream(ByteArrayInputStream(SyncCredentialCipher.open(key, value, PURPOSE))).use {
            val tokens = DriveTokens(it.readUTF(), it.readUTF())
            require(it.read() == -1)
            tokens
        }
}

/**
 * Drive tokens were already excluded from portable backups. Keep the legacy keys
 * readable until the first successful token publication, then replace both in
 * a single checked editor commit. An unreadable vault must never fall back to
 * stale plaintext credentials. Process-local coordination only.
 */
class DriveCredentialStore(context: Context) {
    private val preferences = PreferenceManager.getDefaultSharedPreferences(context.applicationContext)

    companion object {
        private const val ALIAS = "takimisu_google_drive_tokens_v1"
        internal val ACCESS = Preference.appStateKey("connection_google_drive_access_token")
        internal val REFRESH = Preference.appStateKey("connection_google_drive_refresh_token")
        internal val PAIR = Preference.appStateKey("connection_google_drive_token_pair_v1")
    }

    @Synchronized
    internal fun read(): DriveTokens = try {
        if (preferences.contains(PAIR)) {
            DriveTokenCipher.decrypt(SyncAndroidKeyStore.key(ALIAS, allowCreate = false), checkNotNull(preferences.getString(PAIR, null)))
        } else {
            DriveTokens(preferences.getString(ACCESS, "").orEmpty(), preferences.getString(REFRESH, "").orEmpty())
        }
    } catch (_: Exception) {
        throw IllegalStateException("Unable to read Google Drive authorization; disconnect and sign in again")
    }

    @Synchronized
    internal fun write(tokens: DriveTokens) {
        try {
            val encrypted = DriveTokenCipher.encrypt(SyncAndroidKeyStore.key(ALIAS, allowCreate = !preferences.contains(PAIR)), tokens)
            check(preferences.edit().putString(PAIR, encrypted).remove(ACCESS).remove(REFRESH).commit())
        } catch (_: Exception) {
            throw IllegalStateException("Unable to persist Google Drive authorization")
        }
    }

    @Synchronized
    internal fun clear() {
        check(preferences.edit().remove(PAIR).remove(ACCESS).remove(REFRESH).commit()) {
            "Unable to clear Google Drive authorization"
        }
        // Clearing authorization does not require a working decryption key.
        // A subsequent sign-in can generate a new key after explicit disconnect.
        runCatching { SyncAndroidKeyStore.delete(ALIAS) }
    }

    internal fun preference(store: PreferenceStore, access: Boolean): Preference<String> {
        val legacy = store.getString(if (access) ACCESS else REFRESH, "")
        val pair = store.getString(PAIR, "")
        val other = store.getString(if (access) REFRESH else ACCESS, "")
        return object : Preference<String> by legacy {
            override fun get(): String = read().let { if (access) it.access else it.refresh }
            override fun set(value: String) = synchronized(this@DriveCredentialStore) {
                val current = read()
                write(if (access) DriveTokens(value, current.refresh) else DriveTokens(current.access, value))
            }
            override fun delete() = set("")
            override fun isSet(): Boolean = get().isNotEmpty()
            override fun changes(): Flow<String> = combine(
                legacy.changes(),
                pair.changes(),
                other.changes(),
            ) { _, _, _ -> get() }.distinctUntilChanged()
            override fun stateIn(scope: CoroutineScope): StateFlow<String> =
                changes().stateIn(scope, SharingStarted.Eagerly, get())
        }
    }
}
