package eu.kanade.presentation.more.settings.screen

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.fragment.app.FragmentActivity
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.currentOrThrow
import dev.icerock.moko.resources.StringResource
import eu.kanade.presentation.more.settings.Preference
import eu.kanade.tachiyomi.core.security.PrivacyPreferences
import eu.kanade.tachiyomi.core.security.SecurityPreferences
import eu.kanade.tachiyomi.ui.base.delegate.SecureActivityDelegate
import eu.kanade.tachiyomi.ui.category.biometric.BiometricTimesScreen
import eu.kanade.tachiyomi.util.system.AuthenticatorUtil.authenticate
import eu.kanade.tachiyomi.util.system.AuthenticatorUtil.isAuthenticationSupported
import eu.kanade.tachiyomi.util.system.telemetryIncluded
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableMap
import mihon.core.archive.CbzCrypto
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.i18n.MR
import tachiyomi.i18n.kmk.KMR
import tachiyomi.i18n.sy.SYMR
import tachiyomi.presentation.core.i18n.pluralStringResource
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.util.collectAsState
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

object SettingsSecurityScreen : SearchableSettings {
    @Suppress("unused")
    private fun readResolve(): Any = SettingsSecurityScreen

    @ReadOnlyComposable
    @Composable
    override fun getTitleRes() = MR.strings.pref_category_security

    @Composable
    override fun getPreferences(): List<Preference> {
        val securityPreferences = remember { Injekt.get<SecurityPreferences>() }
        val privacyPreferences = remember { Injekt.get<PrivacyPreferences>() }
        return buildList(4) {
            addAll(getSecurityGroup(securityPreferences))
            if (!telemetryIncluded) return@buildList
            add(getFirebaseGroup(privacyPreferences))
        }
    }

    @Composable
    private fun getSecurityGroup(
        securityPreferences: SecurityPreferences,
    ): List<Preference> {
        val context = LocalContext.current
        val authSupported = remember { context.isAuthenticationSupported() }
        val useAuthPref = securityPreferences.useAuthenticator()
        val useAuth by useAuthPref.collectAsState()

        val scope = rememberCoroutineScope()
        val isCbzPasswordSet by remember { CbzCrypto.isPasswordSetState(scope) }.collectAsState()
        val passwordProtectDownloads by securityPreferences.passwordProtectDownloads().collectAsState()

        return listOf(
            Preference.PreferenceGroup(
                title = "Блокировка приложения",
                preferenceItems = persistentListOf(
                    Preference.PreferenceItem.SwitchPreference(
                        preference = useAuthPref,
                        title = stringResource(MR.strings.lock_with_biometrics),
                        subtitle = if (useAuth) null else "Включите, чтобы настроить время блокировки и расписание",
                        enabled = authSupported,
                        onValueChanged = {
                            (context as FragmentActivity).authenticate(
                                title = context.stringResource(MR.strings.lock_with_biometrics),
                            )
                        },
                    ),
                    Preference.PreferenceItem.ListPreference(
                        preference = securityPreferences.lockAppAfter(),
                        entries = LockAfterValues
                            .associateWith {
                                when (it) {
                                    -1 -> stringResource(MR.strings.lock_never)
                                    0 -> stringResource(MR.strings.lock_always)
                                    else -> pluralStringResource(MR.plurals.lock_after_mins, count = it, it)
                                }
                            }
                            .toImmutableMap(),
                        title = stringResource(MR.strings.lock_when_idle),
                        enabled = authSupported && useAuth,
                        onValueChanged = {
                            (context as FragmentActivity).authenticate(
                                title = context.stringResource(MR.strings.lock_when_idle),
                            )
                        },
                    ),
                    run {
                        val navigator = LocalNavigator.currentOrThrow
                        val count by securityPreferences.authenticatorTimeRanges().collectAsState()
                        Preference.PreferenceItem.TextPreference(
                            title = stringResource(SYMR.strings.action_edit_biometric_lock_times),
                            subtitle = pluralStringResource(
                                SYMR.plurals.num_lock_times,
                                count.size,
                                count.size,
                            ),
                            enabled = useAuth,
                            onClick = {
                                navigator.push(BiometricTimesScreen())
                            },
                        )
                    },
                    run {
                        val selection by securityPreferences.authenticatorDays().collectAsState()
                        // KMK -->
                        var dialogOpen by rememberSaveable { mutableStateOf(false) }
                        // KMK <--
                        if (dialogOpen) {
                            SetLockedDaysDialog(
                                onDismissRequest = { dialogOpen = false },
                                initialSelection = selection,
                                onDaysSelected = {
                                    dialogOpen = false
                                    securityPreferences.authenticatorDays().set(it)
                                },
                            )
                        }
                        Preference.PreferenceItem.TextPreference(
                            title = stringResource(SYMR.strings.biometric_lock_days),
                            subtitle = stringResource(SYMR.strings.biometric_lock_days_summary),
                            enabled = useAuth,
                            onClick = { dialogOpen = true },
                        )
                    },
                ),
            ),
            Preference.PreferenceGroup(
                title = "Приватность экрана и уведомлений",
                preferenceItems = persistentListOf(
                    Preference.PreferenceItem.SwitchPreference(
                        preference = securityPreferences.hideNotificationContent(),
                        title = stringResource(MR.strings.hide_notification_content),
                    ),
                    Preference.PreferenceItem.ListPreference(
                        preference = securityPreferences.secureScreen(),
                        entries = SecurityPreferences.SecureScreenMode.entries
                            .associateWith { stringResource(it.titleRes) }
                            .toImmutableMap(),
                        title = stringResource(MR.strings.secure_screen),
                    ),
                    // SY <--
                    Preference.PreferenceItem.InfoPreference(stringResource(MR.strings.secure_screen_summary)),
                ),
            ),
            Preference.PreferenceGroup(
                title = "Пароль скачанных архивов",
                preferenceItems = persistentListOf(
                    run {
                        var dialogOpen by remember { mutableStateOf(false) }
                        if (dialogOpen) {
                            PasswordDialog(
                                onDismissRequest = { dialogOpen = false },
                                onReturnPassword = { password ->
                                    dialogOpen = false

                                    CbzCrypto.deleteKeyCbz()
                                    securityPreferences.cbzPassword().set(CbzCrypto.encryptCbz(password.replace("\n", "")))
                                },
                            )
                        }
                        Preference.PreferenceItem.TextPreference(
                            title = stringResource(SYMR.strings.set_cbz_zip_password),
                            subtitle = if (isCbzPasswordSet) "Пароль установлен" else "Сначала задайте пароль, чтобы включить защиту скачанных архивов",
                            onClick = {
                                dialogOpen = true
                            },
                        )
                    },
                    // SY -->
                    Preference.PreferenceItem.SwitchPreference(
                        preference = securityPreferences.passwordProtectDownloads(),
                        title = stringResource(SYMR.strings.password_protect_downloads),
                        subtitle = stringResource(SYMR.strings.password_protect_downloads_summary) +
                            if (passwordProtectDownloads) "" else "\nВключите защиту, чтобы выбрать тип шифрования",
                        enabled = isCbzPasswordSet,
                    ),
                    Preference.PreferenceItem.ListPreference(
                        preference = securityPreferences.encryptionType(),
                        entries = SecurityPreferences.EncryptionType.entries
                            .associateWith { stringResource(it.titleRes) }
                            .toImmutableMap(),
                        title = stringResource(SYMR.strings.encryption_type),
                        enabled = passwordProtectDownloads,

                    ),
                    run {
                        var confirmPasswordRemoval by remember { mutableStateOf(false) }
                        if (confirmPasswordRemoval && isCbzPasswordSet) {
                            AlertDialog(
                                onDismissRequest = { confirmPasswordRemoval = false },
                                title = { Text("Удалить сохранённый пароль архивов?") },
                                text = { Text("Скачанные архивы не удаляются. Для доступа к уже зашифрованным архивам может потребоваться прежний пароль. Сохраните его перед удалением.") },
                                dismissButton = {
                                    TextButton(onClick = { confirmPasswordRemoval = false }) { Text(stringResource(MR.strings.action_cancel)) }
                                },
                                confirmButton = {
                                    TextButton(onClick = {
                                        confirmPasswordRemoval = false
                                        CbzCrypto.deleteKeyCbz()
                                        securityPreferences.cbzPassword().set("")
                                    }) { Text(stringResource(MR.strings.action_delete)) }
                                },
                            )
                        }
                        Preference.PreferenceItem.TextPreference(
                            title = stringResource(SYMR.strings.delete_cbz_archive_password),
                            enabled = isCbzPasswordSet,
                            onClick = { confirmPasswordRemoval = true },
                        )
                    },
                ),
            ),
        )
    }

    @Composable
    private fun getFirebaseGroup(
        privacyPreferences: PrivacyPreferences,
    ): Preference.PreferenceGroup {
        return Preference.PreferenceGroup(
            title = stringResource(MR.strings.pref_firebase),
            preferenceItems = persistentListOf(
                Preference.PreferenceItem.SwitchPreference(
                    preference = privacyPreferences.crashlytics(),
                    title = stringResource(MR.strings.onboarding_permission_crashlytics),
                    subtitle = stringResource(MR.strings.onboarding_permission_crashlytics_description),
                ),
                /*
                Preference.PreferenceItem.SwitchPreference(
                    preference = privacyPreferences.analytics(),
                    title = stringResource(MR.strings.onboarding_permission_analytics),
                    subtitle = stringResource(MR.strings.onboarding_permission_analytics_description),
                ),
                 */
                Preference.PreferenceItem.InfoPreference(stringResource(MR.strings.firebase_summary)),
            ),
        )
    }

    // SY -->
    enum class DayOption(val day: Int, val stringRes: StringResource) {
        Sunday(SecureActivityDelegate.LOCK_SUNDAY, SYMR.strings.sunday),
        Monday(SecureActivityDelegate.LOCK_MONDAY, SYMR.strings.monday),
        Tuesday(SecureActivityDelegate.LOCK_TUESDAY, SYMR.strings.tuesday),
        Wednesday(SecureActivityDelegate.LOCK_WEDNESDAY, SYMR.strings.wednesday),
        Thursday(SecureActivityDelegate.LOCK_THURSDAY, SYMR.strings.thursday),
        Friday(SecureActivityDelegate.LOCK_FRIDAY, SYMR.strings.friday),
        Saturday(SecureActivityDelegate.LOCK_SATURDAY, SYMR.strings.saturday),
    }

    @Composable
    fun SetLockedDaysDialog(
        onDismissRequest: () -> Unit,
        initialSelection: Int,
        onDaysSelected: (Int) -> Unit,
    ) {
        // KMK -->
        var selected by rememberSaveable(initialSelection) {
            mutableIntStateOf(initialSelection and DayOption.entries.fold(0) { mask, day -> mask or day.day })
        }
        // KMK <--
        AlertDialog(
            onDismissRequest = onDismissRequest,
            title = { Text(text = stringResource(SYMR.strings.biometric_lock_days)) },
            text = {
                LazyColumn {
                    DayOption.entries.forEach { day ->
                        // KMK -->
                        item(key = day.day) {
                            val isSelected = selected and day.day == day.day
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp)
                                    .toggleable(
                                        value = isSelected,
                                        role = Role.Checkbox,
                                        onValueChange = { selected = selected xor day.day },
                                    )
                                    .padding(horizontal = 8.dp, vertical = 8.dp),
                            ) {
                                Checkbox(
                                    checked = isSelected,
                                    onCheckedChange = null,
                                )
                                Text(
                                    text = stringResource(day.stringRes),
                                    style = MaterialTheme.typography.bodyLarge,
                                    modifier = Modifier.weight(1f).padding(start = 16.dp),
                                )
                            }
                        }
                        // KMK <--
                    }
                }
            },
            properties = DialogProperties(
                usePlatformDefaultWidth = true,
            ),
            confirmButton = {
                TextButton(
                    // KMK -->
                    onClick = { onDaysSelected(selected) },
                    // KMK <--
                ) {
                    Text(text = stringResource(MR.strings.action_ok))
                }
            },
            dismissButton = {
                TextButton(onClick = onDismissRequest) {
                    Text(text = stringResource(MR.strings.action_cancel))
                }
            },
        )
    }

    @Composable
    fun PasswordDialog(
        onDismissRequest: () -> Unit,
        onReturnPassword: (String) -> Unit,
        // KMK -->
        title: StringResource = SYMR.strings.cbz_archive_password,
        // KMK <--
        saveInput: Boolean = true,
    ) {
        val passwordState = if (saveInput) rememberSaveable { mutableStateOf("") } else remember { mutableStateOf("") }
        var password by passwordState
        var passwordVisibility by remember { mutableStateOf(false) }
        AlertDialog(
            onDismissRequest = onDismissRequest,

            title = { Text(text = stringResource(title)) },
            text = {
                TextField(
                    value = password,
                    onValueChange = { password = it },

                    maxLines = 1,
                    placeholder = { Text(text = stringResource(MR.strings.password)) },
                    label = { Text(text = stringResource(MR.strings.password)) },
                    trailingIcon = {
                        IconButton(
                            onClick = {
                                passwordVisibility = !passwordVisibility
                            },
                        ) {
                            Icon(
                                // KMK -->
                                imageVector = if (passwordVisibility) {
                                    Icons.Default.VisibilityOff
                                } else {
                                    Icons.Default.Visibility
                                },
                                contentDescription = stringResource(if (passwordVisibility) KMR.strings.hide_password else KMR.strings.show_password),
                                // KMK <--
                            )
                        }
                    },
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Password,
                        imeAction = ImeAction.Done,
                    ),
                    keyboardActions = KeyboardActions(
                        onDone = { onReturnPassword(password) },
                    ),
                    // KMK -->
                    modifier = Modifier
                        .fillMaxWidth()
                        .onPreviewKeyEvent {
                            if (it.key == Key.Enter || it.key == Key.NumPadEnter) {
                                if (it.type == KeyEventType.KeyUp) onReturnPassword(password)
                                true
                            } else {
                                false
                            }
                        },
                    // KMK <--
                    visualTransformation = if (passwordVisibility) {
                        VisualTransformation.None
                    } else {
                        PasswordVisualTransformation()
                    },
                )
            },
            properties = DialogProperties(
                usePlatformDefaultWidth = true,
            ),
            confirmButton = {
                TextButton(
                    onClick = {
                        onReturnPassword(password)
                    },
                ) {
                    Text(text = stringResource(MR.strings.action_ok))
                }
            },
            dismissButton = {
                TextButton(onClick = onDismissRequest) {
                    Text(text = stringResource(MR.strings.action_cancel))
                }
            },
        )
    }
    // SY <--
}

private val LockAfterValues = persistentListOf(
    0, // Always
    1,
    2,
    5,
    10,
    -1, // Never
)
