package eu.kanade.tachiyomi.r7a

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import androidx.test.platform.app.InstrumentationRegistry
import eu.kanade.tachiyomi.data.notification.NotificationReceiver
import eu.kanade.tachiyomi.data.updater.PublishedUpdate
import eu.kanade.tachiyomi.util.system.confirmedInstallParams
import eu.kanade.tachiyomi.util.system.isPackageInstalled
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

// KMK -->
class InstallerConsentTest {
    @Test
    fun waitsForConfirmation() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        verifyDownloadIntents(context)
        val manager = context.packageManager
        val flags = PackageManager.PackageInfoFlags.of(PackageManager.GET_PERMISSIONS.toLong())
        val requested = manager.getPackageInfo(context.packageName, flags).requestedPermissions.orEmpty()
        assertFalse("android.permission.UPDATE_PACKAGES_WITHOUT_USER_ACTION" in requested)
        assertTrue("android.permission.REQUEST_INSTALL_PACKAGES" in requested)

        // Use a disposable extension signed by the CI fixture key. Never open or accept the prompt.
        val pkg = "dev.takimisu.fixture.r7a"
        assertFalse(context.isPackageInstalled(pkg))
        val installer = manager.packageInstaller
        val responses = LinkedBlockingQueue<Intent>()
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                responses.offer(intent)
            }
        }
        val action = "${context.packageName}.CHECK_CONFIRMATION"
        context.registerReceiver(receiver, IntentFilter(action), Context.RECEIVER_NOT_EXPORTED)
        try {
            val id = installer.createSession(confirmedInstallParams())
            try {
                installer.openSession(id).use { session ->
                    val fixture = File.createTempFile("test-update-", ".apk", context.cacheDir)
                    try {
                        val bytes = instrumentation.context.assets.open("r7a/generated/ext-1.6.apk").use { it.readBytes() }
                        fixture.writeBytes(bytes)
                        val digest = MessageDigest.getInstance("SHA-256").digest(bytes).toHexString()
                        val asset = requireNotNull(
                            PublishedUpdate.parse(
                                repository = "local/fixture",
                                tag = "v1.6",
                                url = "https://github.com/local/fixture/releases/download/v1.6/fixture.apk",
                                digest = "sha256:$digest",
                                devChannel = false,
                            ),
                        )
                        session.openWrite("base.apk", 0, fixture.length()).use { output ->
                            runBlocking { asset.verify(fixture, output) }
                            session.fsync(output)
                        }
                    } finally {
                        fixture.delete()
                    }
                    val callback = PendingIntent.getBroadcast(
                        context,
                        id,
                        Intent(action).setPackage(context.packageName),
                        PendingIntent.FLAG_MUTABLE,
                    )
                    session.commit(callback.intentSender)
                }
                val result = checkNotNull(responses.poll(45, TimeUnit.SECONDS))
                assertEquals(
                    result.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE),
                    PackageInstaller.STATUS_PENDING_USER_ACTION,
                    result.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE),
                )
                assertNotNull(result.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java))
                assertFalse(context.isPackageInstalled(pkg))
            } finally {
                installer.abandonSession(id)
            }
            assertFalse(context.isPackageInstalled(pkg))
        } finally {
            context.unregisterReceiver(receiver)
        }
    }

    private fun verifyDownloadIntents(context: Context) {
        fun pending(revision: Int, digit: Char): PendingIntent {
            val tag = "takimi-dev-$revision"
            return NotificationReceiver.downloadAppUpdatePendingBroadcast(
                context,
                "https://example.invalid/$tag/TakimiSU-dev-x86_64.apk",
                tag,
                "sha256:${digit.toString().repeat(64)}",
            )
        }

        val first = pending(208, 'a')
        val newVersion = pending(209, 'a')
        val changedAsset = pending(208, 'b')
        try {
            assertTrue(first.isImmutable)
            assertEquals(first, pending(208, 'a'))
            assertFalse(first == newVersion)
            assertFalse(first == changedAsset)
        } finally {
            first.cancel()
            newVersion.cancel()
            changedAsset.cancel()
        }
    }
}
// KMK <--
