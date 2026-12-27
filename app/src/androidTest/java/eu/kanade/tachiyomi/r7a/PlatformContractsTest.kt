package eu.kanade.tachiyomi.r7a

import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.BitmapDrawable
import android.net.Uri
import android.os.SystemClock
import android.view.FrameMetrics
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import androidx.viewpager.widget.ViewPager
import androidx.work.WorkInfo
import eu.kanade.tachiyomi.data.backup.BackupDecoder
import eu.kanade.tachiyomi.data.backup.models.Backup
import eu.kanade.tachiyomi.data.backup.models.BackupChapter
import eu.kanade.tachiyomi.data.backup.models.BackupManga
import eu.kanade.tachiyomi.data.backup.restore.BackupRestoreJob
import eu.kanade.tachiyomi.data.backup.restore.RestoreInputStore
import eu.kanade.tachiyomi.data.backup.restore.RestoreOptions
import eu.kanade.tachiyomi.data.download.DownloadJob
import eu.kanade.tachiyomi.data.download.DownloadStore
import eu.kanade.tachiyomi.data.download.model.Download
import eu.kanade.tachiyomi.data.saver.Image
import eu.kanade.tachiyomi.data.saver.ImageSaver
import eu.kanade.tachiyomi.data.saver.Location
import eu.kanade.tachiyomi.extension.model.LoadResult
import eu.kanade.tachiyomi.extension.util.ExtensionLoader
import eu.kanade.tachiyomi.network.NetworkHelper
import eu.kanade.tachiyomi.network.SourceRateLimiter
import eu.kanade.tachiyomi.network.SourceRequestPriority
import eu.kanade.tachiyomi.network.interceptor.HostCooldownException
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.online.HttpSource
import eu.kanade.tachiyomi.ui.deeplink.searchRequest
import eu.kanade.tachiyomi.ui.library.TakimiMarathonStore
import eu.kanade.tachiyomi.ui.main.MainActivity
import eu.kanade.tachiyomi.ui.reader.BannerEdit
import eu.kanade.tachiyomi.ui.reader.BannerHashEntry
import eu.kanade.tachiyomi.ui.reader.CruisePage
import eu.kanade.tachiyomi.ui.reader.ReaderActivity
import eu.kanade.tachiyomi.ui.reader.ReaderTimer
import eu.kanade.tachiyomi.ui.reader.TakimiBannerFilterStore
import eu.kanade.tachiyomi.ui.reader.TakimiReaderSession
import eu.kanade.tachiyomi.ui.reader.TakimiScanEnhancer
import eu.kanade.tachiyomi.ui.reader.TakimiTextCruiseControl
import eu.kanade.tachiyomi.ui.reader.TextDensity
import eu.kanade.tachiyomi.ui.reader.setting.ReaderPreferences
import eu.kanade.tachiyomi.ui.reader.setting.ReadingMode
import eu.kanade.tachiyomi.ui.reader.viewer.ReaderPageImageView
import eu.kanade.tachiyomi.ui.reader.viewer.pager.L2RPagerViewer
import eu.kanade.tachiyomi.ui.reader.viewer.webtoon.WebtoonBorderCrop
import eu.kanade.tachiyomi.ui.reader.viewer.webtoon.WebtoonViewer
import eu.kanade.tachiyomi.ui.webview.WebViewActivity
import eu.kanade.tachiyomi.util.lang.Hash
import eu.kanade.tachiyomi.util.storage.getUriCompat
import eu.kanade.tachiyomi.util.system.workManager
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.guava.await
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.protobuf.ProtoBuf
import okio.Buffer
import okio.buffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.core.common.util.system.ImageUtil
import tachiyomi.decoder.ImageDecoder
import tachiyomi.domain.chapter.interactor.GetChaptersByMangaId
import tachiyomi.domain.manga.interactor.GetMangaByUrlAndSourceId
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.domain.storage.service.StorageManager
import tachiyomi.domain.storage.service.StoragePreferences
import tachiyomi.i18n.MR
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.zip.GZIPOutputStream

// KMK -->
class PlatformContractsTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val assets = instrumentation.context.assets

    private val fixtureSource = object : HttpSource() {
        override val name = "R7A device fixture"
        override val lang = "en"
        override val supportsLatest = false
        override val baseUrl = "https://fixture.invalid"
    }

    private fun store(): DownloadStore {
        val installed = Injekt.get<SourceManager>()
        val sources = object : SourceManager by installed {
            override fun get(sourceKey: Long) = if (sourceKey == fixtureSource.id) fixtureSource else installed.get(sourceKey)
        }
        return DownloadStore(context, sourceManager = sources)
    }

    @Test
    fun revokedDocumentGrantAfterAdmission() = runBlocking {
        val provider = instrumentation.context.packageName
        val uri = android.provider.DocumentsContract.buildDocumentUri("$provider.r7a.documents", "document-0001")
        fun request(action: String) {
            val cmd = "am start -W -a $action -n $provider/dev.takimisu.fixture.DocumentGrant"
            instrumentation.uiAutomation.executeShellCommand(cmd).use {
                android.os.ParcelFileDescriptor.AutoCloseInputStream(it).use { stream -> stream.readBytes() }
            }
        }
        suspend fun waitForGrant(granted: Boolean) = withTimeout(10_000) {
            while ((
                    context.checkUriPermission(uri, android.os.Process.myPid(), android.os.Process.myUid(), Intent.FLAG_GRANT_READ_URI_PERMISSION) ==
                        android.content.pm.PackageManager.PERMISSION_GRANTED
                    ) != granted
            ) {
                delay(50)
            }
        }
        // KMK --> A second private copy makes the post-revocation read independent of worker scheduling.
        val probe = UUID.randomUUID()
        // Keep the synthetic request outside the worker's orphan cleanup directory.
        val directory = File(context.noBackupFilesDir, "restore-probe-$probe")
        val probeContext = object : ContextWrapper(context) {
            override fun getNoBackupFilesDir() = directory
        }
        val store = RestoreInputStore(probeContext)
        try {
            request("r7a.grant")
            waitForGrant(true)
            assertTrue(BackupRestoreJob.start(context, uri, RestoreOptions(true, false, false, false, false, false)))
            store.stage(probe, uri)
            request("r7a.revoke")
            waitForGrant(false)
            val access = runCatching { context.contentResolver.openInputStream(uri)?.use { it.read() } }.exceptionOrNull()
            assertTrue(access is SecurityException)
            val decoder = BackupDecoder(probeContext)
            assertEquals("R7A document", decoder.decodeStaged(probe) {}.backupManga.single().url)
            withTimeout(60_000) {
                val lookup = Injekt.get<GetMangaByUrlAndSourceId>()
                while (lookup.await("R7A document", 0) == null) delay(100)
                // The database row can be visible while the restore is still finalizing.
                // Finish this request before the host terminates the process for the next scenario.
                while (context.workManager.getWorkInfosForUniqueWork("BackupRestore").await().any { !it.state.isFinished }) delay(100)
                val finished = context.workManager.getWorkInfosForUniqueWork("BackupRestore").await().first()
                assertEquals(WorkInfo.State.SUCCEEDED, finished.state)
                val staged = RestoreInputStore(context).file(finished.id)
                while (staged.exists()) delay(100)
            }
            val expected = "x".repeat(32771)
            val entry = BackupManga(1, "/private", notes = expected)
            val bytes = ProtoBuf.encodeToByteArray(Backup.serializer(), Backup(listOf(entry)))
            val staged = store.file(probe)
            staged.writeBytes(bytes)
            assertEquals(expected, decoder.decodeStaged(probe) {}.backupManga.single().notes)
            staged.writeBytes(bytes.copyOf(bytes.size - 1))
            assertTrue(runCatching { decoder.decodeStaged(probe) {} }.exceptionOrNull() is IOException)
        } finally {
            directory.deleteRecursively()
            request("r7a.revoke")
        }
        // KMK <--
    }

    @Test
    fun rotatedExtensionLoadsAcrossGenerations() = runBlocking {
        val pkg = "dev.takimisu.fixture.r7a"
        try {
            // KMK --> Check upgrade, uninstall and a clean reinstall of the same extension without process death.
            for ((step, version) in listOf("1.4", "1.6", "1.6").withIndex()) {
                if (step == 2) {
                    ExtensionLoader.uninstallPrivateExtension(context, pkg)
                    check(ExtensionLoader.getExtensionPackageInfoFromPkgName(context, pkg) == null)
                }
                // KMK <--
                val apk = File.createTempFile("r7a-extension", ".apk", context.cacheDir)
                try {
                    assets.open("r7a/generated/ext-$version.apk").use { source -> apk.outputStream().use { source.copyTo(it) } }
                    // KMK --> Verify the selected listing before both first install and key rotation.
                    val flags = PackageManager.PackageInfoFlags.of(PackageManager.GET_SIGNING_CERTIFICATES.toLong())
                    val info = checkNotNull(context.packageManager.getPackageArchiveInfo(apk.absolutePath, flags))
                    val history = info.signingInfo!!.signingCertificateHistory
                    val key = Hash.sha256(history.first().toByteArray())
                    val code = version.replace(".", "").toLong()
                    val name = "$version.1"
                    assertTrue(ExtensionLoader.isValidDownload(context, apk, pkg, code, name, key))
                    assertFalse(ExtensionLoader.isValidDownload(context, apk, "$pkg.other", code, name, key))
                    assertFalse(ExtensionLoader.isValidDownload(context, apk, pkg, code + 1, name, key))
                    assertFalse(ExtensionLoader.isValidDownload(context, apk, pkg, code, "$name.2", key))
                    assertFalse(ExtensionLoader.isValidDownload(context, apk, pkg, code, name, "0".repeat(64)))
                    assertFalse(ExtensionLoader.isValidDownload(context, apk, pkg, code, name, "NO_SIGNING_KEY"))
                    // KMK <--
                    assertTrue(ExtensionLoader.installPrivateExtensionFile(context, apk))
                    val loaded = ExtensionLoader.loadExtensionFromPkgName(context, pkg)
                    check(loaded is LoadResult.Success) { "Couldn't load fixture $version: $loaded" }
                    assertEquals(version.toDouble(), loaded.extension.libVersion, 0.0)
                    assertEquals("R7A fixture", loaded.extension.sources.single().name)
                    // KMK -->
                    if (step == 1) {
                        assets.open("r7a/generated/ext-1.4.apk").use { source -> apk.outputStream().use { source.copyTo(it) } }
                        assertFalse(ExtensionLoader.isValidDownload(context, apk, pkg, 14, "1.4.1", key))
                    }
                    apk.writeText("not an APK")
                    assertFalse(ExtensionLoader.isValidDownload(context, apk, pkg, code, name, key))
                    // KMK <--
                } finally {
                    apk.delete()
                }
            }
            val info = checkNotNull(ExtensionLoader.getExtensionPackageInfoFromPkgName(context, pkg))
            assertEquals(2, info.signingInfo!!.signingCertificateHistory.size)
        } finally {
            ExtensionLoader.uninstallPrivateExtension(context, pkg)
        }
    }

    @Test
    fun tlsToLocalSource() {
        val password = "android".toCharArray()
        val store = java.security.KeyStore.getInstance("PKCS12")
        assets.open("r7a/generated/loopback.p12").use { store.load(it, password) }
        val keys = javax.net.ssl.KeyManagerFactory.getInstance(javax.net.ssl.KeyManagerFactory.getDefaultAlgorithm())
        keys.init(store, password)
        val trust = javax.net.ssl.TrustManagerFactory.getInstance(javax.net.ssl.TrustManagerFactory.getDefaultAlgorithm())
        trust.init(store)
        val tls = javax.net.ssl.SSLContext.getInstance("TLS")
        tls.init(keys.keyManagers, trust.trustManagers, null)
        val listener = tls.serverSocketFactory.createServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1"))
        listener.soTimeout = 10000
        listener.use {
            val secureClient = Injekt.get<NetworkHelper>().client.newBuilder()
                .sslSocketFactory(tls.socketFactory, trust.trustManagers.filterIsInstance<javax.net.ssl.X509TrustManager>().single())
                .build()
            val request = okhttp3.Request.Builder().url("https://127.0.0.1:${listener.localPort}/chapter").build()
            fun exchange(code: Int, retryAfter: Int = 0) {
                val server = java.util.concurrent.FutureTask {
                    listener.accept().use { peer ->
                        peer.soTimeout = 10000
                        val reader = peer.getInputStream().bufferedReader()
                        check(reader.readLine()?.startsWith("GET ") == true)
                        while (!reader.readLine().isNullOrEmpty()) Unit
                        val retry = if (retryAfter > 0) "Retry-After: $retryAfter\r\n" else ""
                        peer.getOutputStream().write("HTTP/1.1 $code Test\r\n${retry}Content-Length: 3\r\nConnection: close\r\n\r\nR7A".toByteArray())
                    }
                }
                Thread(server).apply { isDaemon = true }.start()
                secureClient.newCall(request).execute().use { response ->
                    assertEquals(code, response.code)
                    assertTrue(response.handshake != null)
                    assertEquals("R7A", response.body.string())
                }
                server.get(10, java.util.concurrent.TimeUnit.SECONDS)
            }
            fun verifyBlocked(retryAfter: Int) = runBlocking {
                // Network interceptors run after TLS. No HTTP bytes should reach the peer.
                val server = java.util.concurrent.FutureTask {
                    listener.accept().use { peer ->
                        peer.soTimeout = 10000
                        val firstByte = try {
                            peer.getInputStream().read()
                        } catch (_: java.net.SocketException) {
                            // A peer can also reset the socket without an HTTP request.
                            -1
                        }
                        assertEquals(-1, firstByte)
                    }
                }
                Thread(server).apply { isDaemon = true }.start()
                val otherClient = secureClient.newBuilder().build()
                val failure = runCatching {
                    SourceRateLimiter.withPermitOrDefer(fixtureSource.id, SourceRequestPriority.READER) {
                        otherClient.newCall(request).execute().use { error("Unexpected HTTP ${it.code}") }
                    }
                }.exceptionOrNull()
                val cooldown = failure as? SourceRateLimiter.SourceCooldownException ?: throw AssertionError("Missing host deadline", failure)
                assertEquals("host_cooldown", cooldown.reason)
                assertTrue(cooldown.remainingMillis in 1L..retryAfter * 1000L)
                assertEquals(0L, SourceRateLimiter.remainingCooldownMillis(fixtureSource.id))
                otherClient.connectionPool.evictAll()
                server.get(10, java.util.concurrent.TimeUnit.SECONDS)
                checkNotNull(cooldown.hostDeadlineMillis)
            }
            exchange(200)
            exchange(503, 5)
            SystemClock.sleep((verifyBlocked(5) - SystemClock.elapsedRealtime()).coerceAtLeast(0L) + 120L)
            exchange(429, 120)
            assertTrue(verifyBlocked(120) - SystemClock.elapsedRealtime() >= 110_000L)
        }
    }

    @Test
    fun searchEntryPoints() {
        val query = "Тест 漫画"
        for (action in listOf(Intent.ACTION_SEARCH, "com.google.android.gms.actions.SEARCH_ACTION", Intent.ACTION_SEND)) {
            val incoming = Intent(action).apply {
                if (action == Intent.ACTION_SEND) {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_TEXT, android.text.SpannableString(query))
                } else {
                    putExtra(android.app.SearchManager.QUERY, query)
                }
                clipData = android.content.ClipData.newPlainText("fixture", "fixture")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                putExtra("unrelated", "fixture")
            }
            val request = checkNotNull(searchRequest(context, incoming))
            check(request.action == action && request.component?.className == MainActivity::class.java.name)
            check(request.getStringExtra(android.app.SearchManager.QUERY) == query)
            check(request.clipData == null && request.data == null && !request.hasExtra("unrelated"))
            check(request.flags == (Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP))
        }
        val filtered = Intent(MainActivity.INTENT_SEARCH)
            .putExtra(MainActivity.INTENT_SEARCH_QUERY, query)
            .putExtra(MainActivity.INTENT_SEARCH_FILTER, "ja")
        val forwarded = checkNotNull(searchRequest(context, filtered))
        check(forwarded.getStringExtra(MainActivity.INTENT_SEARCH_QUERY) == query)
        check(forwarded.getStringExtra(MainActivity.INTENT_SEARCH_FILTER) == "ja")
        check(searchRequest(context, Intent(Intent.ACTION_VIEW)) == null)
        check(searchRequest(context, Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_TEXT, "   ")) == null)
    }

    @Test
    fun decodeReaderFormats() {
        for (extension in listOf("jpg", "webp", "avif", "jxl", "heic")) {
            val decoder = assets.open("r7a/page.$extension").use { checkNotNull(ImageDecoder.newInstance(it)) { extension } }
            try {
                val bitmap = checkNotNull(decoder.decode()) { extension }
                try {
                    assertEquals(extension, 64, bitmap.width)
                    assertEquals(extension, 48, bitmap.height)
                    val pixel = bitmap.getPixel(32, 24)
                    assertTrue(extension, Color.red(pixel) > 190 && Color.green(pixel) < 55 && Color.blue(pixel) < 55)
                } finally {
                    bitmap.recycle()
                }
            } finally {
                decoder.recycle()
            }
        }
    }

    @Test
    fun selectedPageDecodeFailure() {
        val failures = java.util.concurrent.atomic.AtomicInteger()
        val delivered = java.util.concurrent.CountDownLatch(1)
        lateinit var image: ReaderPageImageView
        instrumentation.runOnMainSync {
            image = ReaderPageImageView(context)
            image.onImageLoadError = {
                failures.incrementAndGet()
                delivered.countDown()
            }
            val corrupt = okio.Buffer().writeUtf8("invalid page data".repeat(256))
            image.setImage(corrupt, false, ReaderPageImageView.Config(0))
            image.onPageSelected(true)
        }
        try {
            assertTrue("selected page error was lost", delivered.await(15, java.util.concurrent.TimeUnit.SECONDS))
            instrumentation.waitForIdleSync()
            assertEquals(1, failures.get())
            assertFalse(image.diagnosticImageReady)
        } finally {
            instrumentation.runOnMainSync { image.recycle() }
        }
    }

    @Test
    fun galleryReplacementSurvivesSourceFailure() {
        val saver = ImageSaver(context)
        val name = UUID.randomUUID().toString()
        val location = Location.Pictures.create("R7A-fixture")
        val page = assets.open("r7a/page.jpg").use { it.readBytes() }
        val uri = saver.save(Image.Page({ page.inputStream() }, name, location))
        try {
            val cover = Bitmap.createBitmap(64, 48, Bitmap.Config.ARGB_8888)
            try {
                cover.eraseColor(Color.BLUE)
                assertEquals(uri, saver.save(Image.Cover(cover, name, location)))
            } finally {
                cover.recycle()
            }
            fun read() = context.contentResolver.openInputStream(uri)!!.use { it.readBytes() }
            val before = read()
            assertFalse(before.contentEquals(page))
            val broken = object : java.io.InputStream() {
                var position = 0
                override fun read(): Int {
                    if (position == 12000) throw IOException("fixture read interrupted")
                    val next = page[position % page.size].toInt() and 255
                    position++
                    return next
                }
            }
            val failure = runCatching { saver.save(Image.Page({ broken }, name, location)) }.exceptionOrNull()
            assertTrue("expected the interrupted input to fail", failure is IOException)
            assertArrayEquals(before, read())
        } finally {
            context.contentResolver.delete(uri, null, null)
        }
    }

    private suspend fun restore(source: Long, title: String, genres: List<String> = emptyList()) {
        val chapter = BackupChapter("$title/Chapter", "Chapter", read = true, bookmark = true, chapterNumber = 1F)
        val backup = Backup(listOf(BackupManga(source, title, title, genre = genres, chapters = listOf(chapter))))
        val document = File.createTempFile("r7a.many.dots.in.this.fixture.document.", ".tachibk", context.cacheDir)
        try {
            GZIPOutputStream(document.outputStream()).use { it.write(Injekt.get<ProtoBuf>().encodeToByteArray(Backup.serializer(), backup)) }
            val uri = document.getUriCompat(context)
            val view = Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/octet-stream").setPackage(context.packageName)
            assertTrue("file manager can resolve the backup", context.packageManager.queryIntentActivities(view, 0).isNotEmpty())
            val options = RestoreOptions(true, false, false, false, false, false)
            assertTrue(BackupRestoreJob.start(context, uri, options))
            assertTrue(document.delete())
            withTimeout(90_000) {
                while (context.workManager.getWorkInfosForUniqueWork("BackupRestore").await().any { !it.state.isFinished }) delay(100)
            }
            assertEquals(WorkInfo.State.SUCCEEDED, context.workManager.getWorkInfosForUniqueWork("BackupRestore").await().first().state)
            val manga = checkNotNull(Injekt.get<GetMangaByUrlAndSourceId>().await(title, source))
            val restored = Injekt.get<GetChaptersByMangaId>().awaitStrict(manga.id).single()
            assertTrue(restored.bookmark && restored.read)
        } finally {
            document.delete()
        }
    }

    @Test
    fun cancelForegroundRestore() = runBlocking { foregroundRestore(false) }

    @Test
    fun systemTimeoutForegroundRestore() = runBlocking { foregroundRestore(true) }

    @Suppress("DEPRECATION")
    private suspend fun foregroundRestore(timeout: Boolean) {
        val activityManager = checkNotNull(context.getSystemService(android.app.ActivityManager::class.java))
        fun active() = activityManager.getRunningServices(Int.MAX_VALUE).any {
            it.foreground && it.service.className == "androidx.work.impl.foreground.SystemForegroundService"
        }
        val key = "activity_manager data_sync_fgs_timeout_duration"
        val previousLimit = if (timeout) shell("device_config get $key").trim().toLongOrNull() else null
        val original = File.createTempFile("r7a-cancel", ".tachibk", context.cacheDir)
        try {
            val rows = List(3000) { BackupManga(0, "cancel-$timeout-$it", "cancel-$it") }
            GZIPOutputStream(original.outputStream()).use {
                it.write(Injekt.get<ProtoBuf>().encodeToByteArray(Backup.serializer(), Backup(rows)))
            }
            if (timeout) {
                shell("device_config put $key 1500")
                assertEquals("1500", shell("device_config get $key").trim())
                shell("input keyevent KEYCODE_HOME")
            }
            assertTrue(BackupRestoreJob.start(context, original.getUriCompat(context), RestoreOptions(true, false, false, false, false, false)))
            withTimeout(30_000) { while (!active()) delay(25) }
            val work = context.workManager.getWorkInfosForUniqueWork("BackupRestore").await().single { !it.state.isFinished }
            if (timeout) {
                withTimeout(30_000) {
                    while (context.workManager.getWorkInfoById(work.id).await()?.stopReason != WorkInfo.STOP_REASON_FOREGROUND_SERVICE_TIMEOUT) delay(50)
                }
            } else {
                BackupRestoreJob.stop(context)
                withTimeout(30_000) {
                    while (context.workManager.getWorkInfoById(work.id).await()?.state != WorkInfo.State.CANCELLED || active()) delay(50)
                }
            }
        } finally {
            if (timeout) {
                BackupRestoreJob.stop(context)
                if (previousLimit == null) shell("device_config delete $key") else shell("device_config put $key $previousLimit")
            }
            original.delete()
        }
    }

    @Test
    fun loseAndRegainDownloadNetwork() = runBlocking {
        fun cmd(value: String) {
            instrumentation.uiAutomation.executeShellCommand(value).use { descriptor ->
                android.os.ParcelFileDescriptor.AutoCloseInputStream(descriptor).use { it.readBytes() }
            }
        }
        suspend fun network(enabled: Boolean) = withTimeout(45_000) {
            val manager = checkNotNull(context.getSystemService(android.net.ConnectivityManager::class.java))
            while ((manager.activeNetwork != null) != enabled) delay(100)
        }
        suspend fun pending() = withTimeout(20_000) {
            var info = context.workManager.getWorkInfosForUniqueWork("Downloader").await().firstOrNull { !it.state.isFinished }
            while (info == null) {
                delay(50)
                info = context.workManager.getWorkInfosForUniqueWork("Downloader").await().firstOrNull { !it.state.isFinished }
            }
            info.id
        }
        try {
            cmd("svc wifi disable")
            cmd("svc data disable")
            network(false)
            DownloadJob.start(context)
            val cancelled = pending()
            assertEquals(WorkInfo.State.ENQUEUED, context.workManager.getWorkInfoById(cancelled).await()?.state)
            DownloadJob.stop(context)
            withTimeout(15_000) {
                while (context.workManager.getWorkInfoById(cancelled).await()?.state != WorkInfo.State.CANCELLED) delay(100)
            }
            DownloadJob.start(context)
            val resume = pending()
            cmd("svc wifi enable")
            cmd("svc data enable")
            network(true)
            withTimeout(60_000) {
                while (context.workManager.getWorkInfoById(resume).await()?.state != WorkInfo.State.SUCCEEDED) delay(150)
            }
            // REPLACE may prune the previously observed CANCELLED row after the replacement finishes.
            val oldRequest = context.workManager.getWorkInfoById(cancelled).await()
            assertTrue(oldRequest == null || oldRequest.state == WorkInfo.State.CANCELLED)
        } finally {
            cmd("svc wifi enable")
            cmd("svc data enable")
        }
    }

    @Test
    fun seedQueue() = runBlocking {
        restore(fixtureSource.id, "R7A queue")
        val manga = checkNotNull(Injekt.get<GetMangaByUrlAndSourceId>().await("R7A queue", fixtureSource.id))
        val chapter = Injekt.get<GetChaptersByMangaId>().awaitStrict(manga.id).single()
        val queue = store()
        queue.addAll(listOf(Download(fixtureSource, manga, chapter)))
        assertEquals(listOf(chapter.id), queue.restore().map { it.download.chapter.id })
        // Persist outstanding SharedPreferences.apply writes before the host terminates this process.
        assertTrue(context.getSharedPreferences("active_downloads", 0).edit().putBoolean("fixture_flush", true).commit())
    }

    @Test
    fun verifyQueueInNewProcess() = runBlocking {
        val queue = store()
        val recovered = queue.restore().single().download
        assertEquals("R7A queue", recovered.manga.title)
        assertEquals("Chapter", recovered.chapter.name)
        assertTrue(recovered.chapter.bookmark && recovered.chapter.read)
        queue.remove(recovered)
        assertTrue(queue.restore().isEmpty())
    }

    @Test
    fun readerCooldownSurvivesRotation() = runBlocking {
        check(android.os.Build.FINGERPRINT.contains("generic") || android.os.Build.MODEL.contains("sdk"))
        val calls = java.util.concurrent.atomic.AtomicInteger()
        val source = object : HttpSource() {
            override val name = "R7A paused reader"
            override val lang = "en"
            override val supportsLatest = false
            override val baseUrl = "https://fixture.invalid"
            override suspend fun getPageList(chapter: SChapter): List<Page> {
                if (calls.incrementAndGet() == 1) {
                    throw HostCooldownException("fixture.invalid", 503, SystemClock.elapsedRealtime() + 15_000)
                }
                throw IOException("Fixture retry reached")
            }
        }
        val manager = Injekt.get<SourceManager>()
        withTimeout(30_000) { manager.isInitialized.first { it } }
        val field = manager.javaClass.getDeclaredField("sourcesMapFlow").apply { isAccessible = true }

        @Suppress("UNCHECKED_CAST")
        val registry = field.get(manager) as MutableStateFlow<Map<Long, Source>>
        val original = registry.value
        fun resumed() = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)
            .filterIsInstance<ReaderActivity>().singleOrNull()
        try {
            registry.value = original + (source.id to source)
            restore(source.id, "R7A paused")
            val manga = checkNotNull(Injekt.get<GetMangaByUrlAndSourceId>().await("R7A paused", source.id))
            val chapter = Injekt.get<GetChaptersByMangaId>().awaitStrict(manga.id).single()
            val prefs = Injekt.get<eu.kanade.tachiyomi.ui.reader.setting.ReaderPreferences>()
            prefs.defaultOrientationType().set(eu.kanade.tachiyomi.ui.reader.setting.ReaderOrientation.FREE.flagValue)
            shell("wm user-rotation lock 0")
            val intent = ReaderActivity.newIntent(context, manga.id, chapter.id, 4).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            val first = instrumentation.startActivitySync(intent) as ReaderActivity
            val retry = context.stringResource(MR.strings.action_retry)
            FixtureUi.visible("Повторить загрузку можно через")
            assertFalse(FixtureUi.clickable(retry).isEnabled)
            shell("wm user-rotation lock 1")
            withTimeout(12_000) {
                var rotated = false
                while (!rotated) {
                    instrumentation.runOnMainSync {
                        val reader = resumed()
                        rotated = reader != null && reader !== first && reader.window.decorView.width > reader.window.decorView.height
                    }
                    if (!rotated) delay(100)
                }
            }
            FixtureUi.visible("Источник временно ограничен")
            FixtureUi.visible("Пауза завершена")
            assertEquals(1, calls.get())
            FixtureUi.tap(retry)
            FixtureUi.visible("Fixture retry reached")
            assertEquals(2, calls.get())
            instrumentation.runOnMainSync {
                assertEquals(4, checkNotNull(resumed()).intent.getIntExtra("page", -1))
            }
        } finally {
            instrumentation.runOnMainSync { resumed()?.finish() }
            registry.value = original
            shell("wm user-rotation free")
        }
    }

    @Test
    fun seedMarathonQueue() = runBlocking {
        val store = TakimiMarathonStore
        store.init(context)
        check(store.exportQueueStrict().isEmpty())
        assertEquals(3, checkNotNull(store.enqueueAll(listOf(10L, 20L, 20L, 30L))))
        val original = store.exportQueueStrict()
        assertTrue(store.move(30L, -1))
        assertFalse(store.clear(original))
        assertFalse(store.finishTitle(10L, original))
        assertTrue(store.migrateMangaId(20L, 40L, replace = false))
        assertFalse(store.importQueueChecked(listOf(50L, -1L)))
        assertEquals(listOf(10L, 30L, 20L, 40L), store.exportQueueStrict())
    }

    @Test
    fun marathonQueueAfterRestart() = runBlocking {
        val store = TakimiMarathonStore
        store.init(context)
        val saved = store.exportQueueStrict()
        assertEquals(listOf(10L, 30L, 20L, 40L), saved)
        assertTrue(store.finishTitle(30L, saved))
        assertTrue(store.migrateMangaId(20L, 40L, replace = true))
        assertTrue(store.importQueueChecked(listOf(40L, 50L, 10L)))
        assertEquals(listOf(10L, 40L, 50L), store.exportQueueStrict())
        assertTrue(store.clear(store.exportQueueStrict()))
        assertTrue(store.exportQueueStrict().isEmpty())
    }

    @Test
    fun readerImageRules() {
        fun page(alpha: Boolean): ByteArray {
            val bmp = Bitmap.createBitmap(576, 600, Bitmap.Config.ARGB_8888)
            try {
                val canvas = android.graphics.Canvas(bmp)
                val ink = android.graphics.Paint()
                canvas.drawColor(Color.GRAY)
                for (i in 0..8) {
                    ink.color = if (i % 2 == 0) Color.DKGRAY else Color.LTGRAY
                    canvas.drawRect(i * 64f, 8f, (i + 1) * 64f, 600f, ink)
                }
                ink.color = Color.BLACK
                canvas.drawRect(0f, 0f, 576f, 1f, ink)
                ink.color = Color.WHITE
                canvas.drawRect(0f, 240f, 576f, 360f, ink)
                if (alpha) bmp.setPixel(200, 60, Color.TRANSPARENT) else bmp.setHasAlpha(false)
                val png = java.io.ByteArrayOutputStream()
                check(bmp.compress(Bitmap.CompressFormat.PNG, 100, png))
                return png.toByteArray()
            } finally {
                bmp.recycle()
            }
        }

        val png = page(alpha = false)
        val source = Buffer().write(png)
        val banners = TakimiBannerFilterStore
        banners.init(context)
        val previous = banners.exportEntriesStrict()
        val hash = checkNotNull(banners.pageHash { png.inputStream() })
        val group = "R6-second-team-".repeat(5)
        val scoped = BannerHashEntry(hash, scanlator = group, edgeOnly = true)
        val global = BannerHashEntry(hash)
        try {
            assertEquals(BannerEdit.SAVED, banners.addRule(scoped))
            assertTrue(banners.isBlocked(source, group, 0, 8))
            assertFalse(banners.isBlocked(source, group, 3, 8))
            assertFalse(banners.isBlocked(source, "other", 0, 8))
            val reviewed = banners.exportEntriesStrict()
            assertEquals(BannerEdit.SAVED, banners.addRule(global))
            assertEquals(BannerEdit.STALE, banners.clearRules(reviewed))
            assertTrue(banners.isBlocked(source, "other", 3, 8))
            assertEquals(BannerEdit.SAVED, banners.removeRule(global))
            assertEquals(BannerEdit.STALE, banners.removeRule(global))
            assertEquals(reviewed, banners.exportEntriesStrict())
            assertArrayEquals(png, source.clone().readByteArray())
        } finally {
            banners.removeRule(scoped)
            banners.removeRule(global)
        }
        assertEquals(previous, banners.exportEntriesStrict())

        val scans = TakimiScanEnhancer
        val prefs = Injekt.get<tachiyomi.core.common.preference.PreferenceStore>()
        val filters = listOf(
            scans.GAP_TRIM_PREF_KEY,
            scans.SEAM_TRIM_PREF_KEY,
            scans.SMART_AMOLED_BW_PREF_KEY,
            scans.SHARPEN_PREF_KEY,
        ).map { prefs.getBoolean(it, false) }
        val original = filters.map { if (it.isSet()) it.get() else null }
        try {
            filters.forEach { it.set(true) }
            val drawable = scans.processImageForDisplay(context.resources, source, true, prefs) as BitmapDrawable
            try {
                assertEquals(507, drawable.bitmap.height)
                assertFalse(drawable.bitmap.hasAlpha())
                assertEquals(Color.BLACK, drawable.bitmap.getPixel(120, 251))
            } finally {
                drawable.bitmap.recycle()
            }
            val encoded = scans.processImageSource(Buffer().write(png), true, prefs)
            val decoded = encoded.inputStream().use { checkNotNull(android.graphics.BitmapFactory.decodeStream(it)) }
            try {
                assertEquals(507, decoded.height)
                assertEquals(Color.BLACK, decoded.getPixel(120, 251))
            } finally {
                decoded.recycle()
            }
            val transparent = scans.processImageForDisplay(
                context.resources,
                Buffer().write(page(alpha = true)),
                true,
                prefs,
            ) as BitmapDrawable
            try {
                assertEquals(Color.TRANSPARENT, transparent.bitmap.getPixel(200, 59))
                assertEquals(Color.WHITE, transparent.bitmap.getPixel(120, 251))
            } finally {
                transparent.bitmap.recycle()
            }
            // KMK -->
            filters.take(3).forEach { it.set(false) }
            fun tallPage(wide: Boolean): ByteArray {
                val space = if (wide) android.graphics.ColorSpace.Named.DISPLAY_P3 else android.graphics.ColorSpace.Named.SRGB
                val bitmap = Bitmap.createBitmap(384, 4097, Bitmap.Config.ARGB_8888, false, android.graphics.ColorSpace.get(space))
                try {
                    bitmap.eraseColor(Color.LTGRAY)
                    val canvas = android.graphics.Canvas(bitmap)
                    val ink = android.graphics.Paint().apply { color = Color.DKGRAY }
                    for (y in 32..4096 step 32) canvas.drawRect(0f, y - 1f, 384f, y + 1f, ink)
                    val out = java.io.ByteArrayOutputStream()
                    check(bitmap.compress(if (wide) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG, 96, out))
                    return out.toByteArray()
                } finally {
                    bitmap.recycle()
                }
            }
            val wide = tallPage(true)
            val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
            android.graphics.BitmapFactory.decodeByteArray(wide, 0, wide.size, bounds)
            check(bounds.outColorSpace?.isWideGamut == true)
            val preserved = Buffer().write(wide)
            check(scans.processImageForDisplay(context.resources, preserved, true, prefs) === preserved)
            assertArrayEquals(wide, preserved.readByteArray())

            val jpeg = tallPage(false)
            val longPage = Buffer().write(jpeg)
            var visits = 0
            val cancelled = runCatching {
                scans.processImageForDisplay(context.resources, longPage, true, prefs, checkActive = {
                    if (++visits == 12) throw kotlinx.coroutines.CancellationException("scroll")
                })
            }
            check(cancelled.exceptionOrNull() is kotlinx.coroutines.CancellationException)
            assertArrayEquals(jpeg, longPage.clone().readByteArray())
            var delivered = 0
            val resultPage = scans.processImageForDisplay(
                context.resources,
                longPage,
                true,
                prefs,
                onFinalBitmap = { delivered++ },
            ) as BitmapDrawable
            try {
                check(delivered == 1 && resultPage.bitmap.height == 4097 && resultPage.bitmap.width == 384)
            } finally {
                resultPage.bitmap.recycle()
            }
            filters.forEach { it.set(true) }
            // KMK <--
            // KMK -->
            val gif = android.util.Base64.decode(
                "R0lGODlhAQABAIAAAAAAAP///yH/C05FVFNDQVBFMi4wAwEAAAAh+QQACgAAACwAAAAAAQABAAACAkQBACH5BAAKAAAALAAAAAABAAEAAAICTAEAOw==",
                android.util.Base64.DEFAULT,
            )
            val animation = Buffer().write(gif)
            check(ImageUtil.pageKind(animation) == ImageUtil.PageKind.ANIMATED)
            check(banners.pageHash { gif.inputStream() } == null)
            check(scans.processImageForDisplay(context.resources, animation, true, prefs) === animation)
            val drawableSource = android.graphics.ImageDecoder.createSource(java.nio.ByteBuffer.wrap(animation.readByteArray()))
            check(android.graphics.ImageDecoder.decodeDrawable(drawableSource) is android.graphics.drawable.AnimatedImageDrawable)
            val cancelledHeader = object : okio.ForwardingSource(Buffer()) {
                override fun read(sink: Buffer, byteCount: Long): Long = throw kotlinx.coroutines.CancellationException("header")
            }
            cancelledHeader.buffer().use { stream ->
                check(runCatching { ImageUtil.pageKind(stream) }.exceptionOrNull() is kotlinx.coroutines.CancellationException)
            }
            // KMK <--
            val invalid = Buffer().writeUtf8("not an image")
            check(ImageUtil.pageKind(invalid) == ImageUtil.PageKind.UNKNOWN)
            assertTrue(scans.processImageSource(invalid, true, prefs) === invalid)
            assertEquals("not an image", invalid.readUtf8())
            val interrupted = Buffer().write(png)
            var result: Bitmap? = null
            try {
                scans.processImageForDisplay(
                    context.resources,
                    interrupted,
                    true,
                    prefs,
                    onFinalBitmap = { result = it },
                    checkActive = { if (result != null) throw kotlinx.coroutines.CancellationException("detached") },
                )
                error("Cancelled page was published")
            } catch (_: kotlinx.coroutines.CancellationException) {
                assertTrue(checkNotNull(result).isRecycled)
                assertArrayEquals(png, interrupted.readByteArray())
            }
        } finally {
            filters.forEachIndexed { i, pref -> original[i]?.let { pref.set(it) } ?: pref.delete() }
        }
    }

    private fun checkHatchedDialogue() {
        val bitmap = Bitmap.createBitmap(360, 900, Bitmap.Config.RGB_565)
        try {
            val canvas = android.graphics.Canvas(bitmap)
            canvas.drawColor(Color.WHITE)
            val ink = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.BLACK
                strokeWidth = 2f
                textSize = 16f
            }
            for (x in -450..360 step 6) {
                canvas.drawLine(x.toFloat(), 0f, x + 450f, 900f, ink)
            }
            fun centerDensity(): Float {
                val profile = CruisePage.fromRenderedBitmap(bitmap) {}
                assertTrue(profile.isNotEmpty())
                return TextDensity.inStrip(profile, 0.45f, 0.55f)
            }
            assertTrue("motion lines slowed the reader", centerDensity() <= 0.18f)
            ink.color = Color.WHITE
            canvas.drawRect(68f, 390f, 292f, 510f, ink)
            ink.color = Color.BLACK
            canvas.drawText("Мы уже приехали?", 94f, 442f, ink)
            canvas.drawText("Да, выходим здесь!", 94f, 465f, ink)
            assertTrue("motion lines hid the caption", centerDensity() > 0.18f)
        } finally {
            bitmap.recycle()
        }
    }

    // KMK -->
    @Test
    fun webtoonSeam() = runBlocking {
        val title = "R6 Join"
        val root = File(context.filesDir, "strip-root").apply { mkdirs() }
        Injekt.get<StoragePreferences>().selectDirectory(Uri.fromFile(root).toString())
        val local = withTimeout(10_000) {
            val manager = Injekt.get<StorageManager>()
            while (manager.getLocalSourceDirectory()?.uri?.path?.startsWith(root.path + "/") != true) delay(50)
            checkNotNull(manager.getLocalSourceDirectory())
        }
        val pages = checkNotNull(checkNotNull(local.createDirectory(title)).createDirectory("Chapter"))
        val prefs = Injekt.get<ReaderPreferences>()
        prefs.defaultReadingMode().set(ReadingMode.RIGHT_TO_LEFT.flagValue)
        prefs.showNavigationOverlayNewUser().set(false)
        prefs.showReadingMode().set(false)
        prefs.cropBordersWebtoon().set(true)
        assertTrue(prefs.useAutoWebtoon().get())

        fun slice(top: Boolean, bottom: Boolean, format: Bitmap.CompressFormat): ByteArray {
            val bitmap = Bitmap.createBitmap(720, 720, Bitmap.Config.ARGB_8888)
            return try {
                val canvas = android.graphics.Canvas(bitmap)
                bitmap.setHasAlpha(false)
                canvas.drawColor(Color.WHITE)
                val paint = android.graphics.Paint().apply { color = Color.rgb(33, 72, 135) }
                val y1 = if (top) 0f else 80f
                val y2 = if (bottom) 720f else 490f
                canvas.drawRect(195f, y1, 525f, y2, paint)
                paint.color = Color.rgb(246, 167, 40)
                canvas.drawRect(292f, y1, 321f, y2, paint)
                if (top) {
                    // An unrelated panel below the join changes the native detector's horizontal bounds.
                    paint.color = Color.rgb(60, 128, 89)
                    canvas.drawRect(0f, 610f, 720f, 695f, paint)
                }
                val bytes = java.io.ByteArrayOutputStream()
                check(bitmap.compress(format, 95, bytes))
                bytes.toByteArray()
            } finally {
                bitmap.recycle()
            }
        }

        fun probe(bytes: ByteArray): Boolean {
            val stream = Buffer().write(bytes)
            val result = WebtoonBorderCrop.canCrop(stream) {}
            assertArrayEquals(bytes, stream.readByteArray())
            return result
        }

        val widths = mutableListOf<Int>()
        for (format in listOf(Bitmap.CompressFormat.PNG, Bitmap.CompressFormat.JPEG, Bitmap.CompressFormat.WEBP_LOSSLESS)) {
            val upper = slice(false, true, format)
            val lower = slice(true, false, format)
            assertFalse(probe(upper))
            assertFalse(probe(lower))
            assertTrue("bounded panel $format", probe(slice(false, false, format)))
            if (format == Bitmap.CompressFormat.PNG) {
                listOf(upper, lower).forEachIndexed { index, bytes ->
                    val decoder = checkNotNull(ImageDecoder.newInstance(bytes.inputStream(), true, null))
                    try {
                        widths.add(decoder.width)
                    } finally {
                        decoder.recycle()
                    }
                    checkNotNull(pages.createFile("00${index + 1}.png")).openOutputStream().use { it.write(bytes) }
                }
            }
        }
        assertFalse(probe(byteArrayOf(1, 2, 3)))
        restore(0L, title, listOf("Манга", "Манхва"))
        val manga = checkNotNull(Injekt.get<GetMangaByUrlAndSourceId>().await(title, 0L))
        val chapter = Injekt.get<GetChaptersByMangaId>().awaitStrict(manga.id).single()
        val intent = ReaderActivity.newIntent(context, manga.id, chapter.id).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val reader = instrumentation.startActivitySync(intent) as ReaderActivity
        suspend fun awaitState(label: String, check: () -> Boolean) {
            val ready = kotlinx.coroutines.withTimeoutOrNull(20_000) {
                var done = false
                while (!done) {
                    instrumentation.runOnMainSync { done = check() }
                    if (!done) delay(60)
                }
                true
            }
            assertTrue(label, ready == true)
        }
        try {
            var dimensions = ""
            suspend fun checkJoin(side: Int) {
                awaitState("joined strip at padding $side") {
                    val state = reader.viewModel.state.value
                    val viewer = state.viewer as? WebtoonViewer ?: return@awaitState false
                    val list = viewer.recycler
                    val frames = (0 until list.childCount).map { list.getChildAt(it) }
                        .filterIsInstance<ReaderPageImageView>().filter { it.diagnosticImageReady }.sortedBy { it.top }
                    dimensions = frames.joinToString { "${it.width}x${it.height} pad=${it.paddingLeft}" }
                    state.modeChoice.automatic && viewer.isContinuous && frames.size == 2 &&
                        frames.all {
                            it.paddingLeft == it.width * side / 100 && it.paddingRight == it.paddingLeft &&
                                kotlin.math.abs(it.height - it.width + it.paddingLeft + it.paddingRight) <= 2
                        } && frames.first().bottom == frames.last().top
                }
            }
            checkJoin(0)
            val window = reader.window
            instrumentation.waitForIdleSync()
            SystemClock.sleep(200)
            val bitmap = Bitmap.createBitmap(window.decorView.width, window.decorView.height, Bitmap.Config.ARGB_8888)
            try {
                val result = java.util.concurrent.CompletableFuture<Int>()
                android.view.PixelCopy.request(window, bitmap, { result.complete(it) }, android.os.Handler(android.os.Looper.getMainLooper()))
                assertEquals(android.view.PixelCopy.SUCCESS, result.get(10, java.util.concurrent.TimeUnit.SECONDS).toInt())
                File(context.filesDir, "joined.png").outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            } finally {
                bitmap.recycle()
            }
            val initial = dimensions
            prefs.webtoonSidePadding().set(10)
            checkJoin(10)
            File(context.filesDir, "join.txt").writeText("individual crop widths=$widths, full=720\njoined=$initial\nwith padding=$dimensions\n")
            prefs.useAutoWebtoon().set(false)
            awaitState("default pager") { reader.viewModel.state.value.modeChoice.mode == ReadingMode.RIGHT_TO_LEFT }
            prefs.useAutoWebtoon().set(true)
            checkJoin(10)
            assertEquals(ReadingMode.RIGHT_TO_LEFT.flagValue, prefs.defaultReadingMode().get())
        } finally {
            instrumentation.runOnMainSync { reader.finish() }
        }

        // No source hints or tags. Only the decoded page shape can override the inherited RTL mode.
        val plainTitle = "R6 Height"
        val tallPages = checkNotNull(checkNotNull(local.createDirectory(plainTitle)).createDirectory("Chapter"))
        val tall = Bitmap.createBitmap(720, 3600, Bitmap.Config.RGB_565)
        try {
            val canvas = android.graphics.Canvas(tall)
            val paint = android.graphics.Paint().apply { color = Color.rgb(246, 167, 40) }
            canvas.drawColor(Color.rgb(33, 72, 135))
            canvas.drawRect(180f, 0f, 540f, 3600f, paint)
            for (page in 1..2) {
                checkNotNull(tallPages.createFile("00$page.png")).openOutputStream().use {
                    check(tall.compress(Bitmap.CompressFormat.PNG, 100, it))
                }
            }
        } finally {
            tall.recycle()
        }
        restore(0L, plainTitle)
        val lookup = Injekt.get<GetMangaByUrlAndSourceId>()
        val plain = checkNotNull(lookup.await(plainTitle, 0L))
        assertTrue(plain.genre.isNullOrEmpty())
        assertEquals(ReadingMode.DEFAULT.flagValue, plain.viewerFlags.toInt() and ReadingMode.MASK)
        val chapterId = Injekt.get<GetChaptersByMangaId>().awaitStrict(plain.id).single().id
        val open = ReaderActivity.newIntent(context, plain.id, chapterId).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val second = instrumentation.startActivitySync(open) as ReaderActivity
        fun rendered(view: View): Boolean = when (view) {
            is ReaderPageImageView -> view.diagnosticImageReady
            is ViewGroup -> (0 until view.childCount).any { rendered(view.getChildAt(it)) }
            else -> false
        }
        try {
            awaitState("untagged tall pages switch from inherited RTL to Webtoon") {
                val state = second.viewModel.state.value
                val viewer = state.viewer as? WebtoonViewer ?: return@awaitState false
                state.modeChoice.automatic && state.modeChoice.mode == ReadingMode.WEBTOON && rendered(viewer.recycler)
            }
            assertEquals(ReadingMode.DEFAULT.flagValue, checkNotNull(lookup.await(plainTitle, 0L)).viewerFlags.toInt() and ReadingMode.MASK)
            second.viewModel.setMangaReadingMode(ReadingMode.LEFT_TO_RIGHT)
            awaitState("manual pager survives decoding the same tall pages") {
                val state = second.viewModel.state.value
                val viewer = state.viewer as? L2RPagerViewer ?: return@awaitState false
                !state.modeChoice.automatic && state.modeChoice.mode == ReadingMode.LEFT_TO_RIGHT && rendered(viewer.pager)
            }
            assertEquals(ReadingMode.RIGHT_TO_LEFT.flagValue, prefs.defaultReadingMode().get())
        } finally {
            instrumentation.runOnMainSync { second.finish() }
        }
    }
    // KMK <--

    @Test
    fun cruiseLocalReader() = runBlocking {
        checkHatchedDialogue()
        val root = File(context.filesDir, "r6-library").apply { mkdirs() }
        Injekt.get<StoragePreferences>().baseStorageDirectory().set(Uri.fromFile(root).toString())
        val local = withTimeout(10_000) {
            val manager = Injekt.get<StorageManager>()
            while (manager.getLocalSourceDirectory()?.uri?.path?.startsWith(root.path + "/") != true) delay(100)
            checkNotNull(manager.getLocalSourceDirectory())
        }
        val pages = checkNotNull(checkNotNull(local.createDirectory("R6 cruise")).createDirectory("Chapter"))
        val prefs = Injekt.get<eu.kanade.tachiyomi.ui.reader.setting.ReaderPreferences>()
        prefs.defaultReadingMode().set(eu.kanade.tachiyomi.ui.reader.setting.ReadingMode.WEBTOON.flagValue)
        prefs.showNavigationOverlayNewUser().set(false)
        val settings = Injekt.get<tachiyomi.core.common.preference.PreferenceStore>()
        settings.getBoolean(TakimiTextCruiseControl.ENABLED_PREF_KEY, false).set(true)
        val bitmap = Bitmap.createBitmap(720, 5400, Bitmap.Config.ARGB_8888)
        try {
            val canvas = android.graphics.Canvas(bitmap)
            canvas.drawColor(Color.WHITE)
            val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                textSize = 30f
                color = Color.BLACK
            }
            for (y in 45..2350 step 42) {
                canvas.drawText("Здесь кто-нибудь есть? Пора идти!", 92f, y.toFloat(), paint)
            }
            checkNotNull(pages.createFile("001.png")).openOutputStream().use {
                check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
            }
        } finally {
            bitmap.recycle()
        }

        restore(0L, "R6 cruise")
        val manga = checkNotNull(Injekt.get<GetMangaByUrlAndSourceId>().await("R6 cruise", 0L))
        val chapter = Injekt.get<GetChaptersByMangaId>().awaitStrict(manga.id).single()
        val intent = ReaderActivity.newIntent(context, manga.id, chapter.id).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val reader = instrumentation.startActivitySync(intent) as ReaderActivity
        val session = TakimiReaderSession
        lateinit var viewer: WebtoonViewer
        lateinit var image: ReaderPageImageView
        suspend fun awaitReader(message: String, condition: () -> Boolean) {
            val passed = kotlinx.coroutines.withTimeoutOrNull(20_000) {
                var ready = false
                while (!ready) {
                    instrumentation.runOnMainSync { ready = condition() }
                    if (!ready) delay(50)
                }
                true
            }
            assertTrue("$message, multiplier=${TakimiTextCruiseControl.liveMultiplier.value}", passed == true)
        }
        try {
            awaitReader("ready webtoon") {
                viewer = reader.viewModel.state.value.viewer as? WebtoonViewer ?: return@awaitReader false
                val recycler = viewer.recycler
                image = (0 until recycler.childCount).map { recycler.getChildAt(it) }
                    .filterIsInstance<ReaderPageImageView>()
                    .firstOrNull { it.diagnosticImageReady && it.height > recycler.height * 2 }
                    ?: return@awaitReader false
                TakimiTextCruiseControl.isEnabled() && session.activeChapterId == chapter.id
            }
            var initial = 0
            instrumentation.runOnMainSync {
                reader.hideMenu()
                initial = image.top
                session.startAutoScroll(manga.id, settings)
            }
            awaitReader("moving and slowing down on text") {
                image.top < initial && TakimiTextCruiseControl.liveMultiplier.value < 0.85f
            }
            instrumentation.runOnMainSync {
                session.toggleAutoScrollPause()
                val old = session.autoScrollSpeed.value
                reader.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_VOLUME_UP))
                reader.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_VOLUME_UP))
                assertTrue(session.autoScrollSpeed.value > old)
            }
            awaitReader("pause releases cruise") { TakimiTextCruiseControl.liveMultiplier.value == 1f }
            instrumentation.runOnMainSync { initial = image.top }
            delay(360)
            instrumentation.runOnMainSync {
                assertEquals(initial, image.top)
                session.toggleAutoScrollPause()
            }
            awaitReader("resumed on text") { TakimiTextCruiseControl.liveMultiplier.value < 0.85f }
            instrumentation.runOnMainSync {
                viewer.recycler.scrollBy(0, image.top + image.height * 2 / 3 - viewer.recycler.height / 2)
                initial = image.top
            }
            awaitReader("moving at normal speed on blank area") {
                image.top < initial && TakimiTextCruiseControl.liveMultiplier.value >= 0.97f
            }
            instrumentation.runOnMainSync {
                session.startChapters(1)
                session.onChapterEntered(chapter.id)
                assertTrue(session.autoScrollActive.value)
                viewer.recycler.scrollBy(0, image.height * 2)
            }
            awaitReader("last chapter stops the timer at the true end") {
                viewer.isBookEndVisible() && !session.autoScrollActive.value && session.timer.value == ReaderTimer.Expired
            }
            instrumentation.runOnMainSync {
                session.cancelSleepTimer()
                session.startAutoScroll(manga.id, settings)
                session.startMinutes(1)
                session.updateDeadline(SystemClock.elapsedRealtime() + 61_000)
            }
            awaitReader("sleep stops movement and opens the menu") {
                !session.autoScrollActive.value && reader.viewModel.state.value.menuVisible && session.timer.value == ReaderTimer.Expired
            }
        } finally {
            instrumentation.runOnMainSync {
                session.cancel()
                reader.finish()
            }
            settings.getBoolean(TakimiTextCruiseControl.ENABLED_PREF_KEY, false).set(false)
        }
    }

    @Test
    fun rotateLocalReader() = runBlocking {
        val root = File(context.filesDir, "r7a-library").apply { mkdirs() }
        Injekt.get<StoragePreferences>().baseStorageDirectory().set(Uri.fromFile(root).toString())
        val local = withTimeout(10_000) {
            val manager = Injekt.get<StorageManager>()
            while (manager.getLocalSourceDirectory()?.uri?.path?.startsWith(root.path + "/") != true) delay(100)
            checkNotNull(manager.getLocalSourceDirectory())
        }
        val pages = checkNotNull(checkNotNull(local.createDirectory("R7A reader")).createDirectory("Chapter"))
        val prefs = Injekt.get<eu.kanade.tachiyomi.ui.reader.setting.ReaderPreferences>()
        prefs.defaultReadingMode().set(eu.kanade.tachiyomi.ui.reader.setting.ReadingMode.LEFT_TO_RIGHT.flagValue)
        // The 64x48 codec fixture is a spread. Auto-zoom would turn the first swipe into a pan.
        prefs.landscapeZoom().set(false)
        prefs.pageLayout().set(eu.kanade.tachiyomi.ui.reader.viewer.pager.PagerConfig.PageLayout.SINGLE_PAGE)
        prefs.showNavigationOverlayNewUser().set(false)
        for (index in 1..8) {
            assets.open("r7a/page.jpg").use { source ->
                checkNotNull(pages.createFile("00$index.jpg")).openOutputStream().use { source.copyTo(it) }
            }
        }
        restore(0L, "R7A reader")
        val manga = checkNotNull(Injekt.get<GetMangaByUrlAndSourceId>().await("R7A reader", 0L))
        val chapter = Injekt.get<GetChaptersByMangaId>().awaitStrict(manga.id).single()
        val intent = ReaderActivity.newIntent(context, manga.id, chapter.id).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        shell("am start -W -a android.settings.SETTINGS")
        var activity = instrumentation.startActivitySync(intent) as ReaderActivity
        fun resumedReader() = ActivityLifecycleMonitorRegistry.getInstance()
            .getActivitiesInStage(Stage.RESUMED).filterIsInstance<ReaderActivity>().singleOrNull()
        fun pageReady(view: View): Boolean = when (view) {
            is ReaderPageImageView -> view.diagnosticImageReady
            is ViewGroup -> (0 until view.childCount).any { pageReady(view.getChildAt(it)) }
            else -> false
        }
        try {
            prefs.defaultOrientationType().set(eu.kanade.tachiyomi.ui.reader.setting.ReaderOrientation.FREE.flagValue)
            for (rotation in listOf(1, 0)) {
                // Rotate the system display. ReaderActivity reapplies the user's rotation policy after recreation.
                prefs.fullscreen().set(rotation == 1)
                shell("wm user-rotation lock $rotation")
                var observed = "reader has not resumed"
                val readyInTime = kotlinx.coroutines.withTimeoutOrNull(30_000) {
                    while (true) {
                        var ready = false
                        instrumentation.runOnMainSync {
                            resumedReader()?.let { reader ->
                                activity = reader
                                val view = reader.window.decorView
                                val imageReady = pageReady(view)
                                observed = "window=${view.width}x${view.height}, insets=${view.rootWindowInsets != null}, imageReady=$imageReady"
                                ready = view.width > 0 && view.height > 0 && view.rootWindowInsets != null &&
                                    (view.width > view.height) == (rotation == 1) && imageReady
                            }
                        }
                        if (ready) break
                        delay(100)
                    }
                    true
                }
                assertTrue("rotation $rotation: $observed", readyInTime == true)
            }
            // Settle the final configuration before measuring. Require each real swipe to change position.
            instrumentation.waitForIdleSync()
            instrumentation.uiAutomation.waitForIdle(500L, 10_000L)
            val initialState = activity.viewModel.state.value
            assertEquals(1, initialState.currentPage)
            assertEquals(8, initialState.viewerChapters?.currChapter?.pages?.size)
            assertTrue("viewer=${initialState.viewer?.javaClass?.simpleName}", initialState.viewer is L2RPagerViewer)
            shell("dumpsys gfxinfo ${context.packageName} reset")
            measureSwipes(activity, 2..7)
            val frameStats = shell("dumpsys gfxinfo ${context.packageName} framestats")
            val frameLines = frameStats.lineSequence().filter {
                it.contains("Total frames rendered:") || it.contains("Janky frames:")
            }.joinToString()
            assertTrue("reader frame counters unavailable", frameLines.contains("Total frames rendered:"))
            android.util.Log.i("R7A-frames", frameLines)
            measureSwipes(activity, 6 downTo 1)
            val task = activity.taskId
            val split = "dumpsys activity service SystemUIService WMShell splitscreen"
            shell("$split moveToSideStage $task 1")
            try {
                withTimeout(15_000) {
                    while (true) {
                        var ready = false
                        instrumentation.runOnMainSync {
                            resumedReader()?.let { reader ->
                                activity = reader
                                ready = reader.isInMultiWindowMode && pageReady(reader.window.decorView) && reader.window.decorView.rootWindowInsets != null
                            }
                        }
                        if (ready) break
                        delay(100)
                    }
                }
            } finally {
                shell("$split exitSplitScreen $task")
            }
            withTimeout(15_000) {
                while (true) {
                    var fullscreen = false
                    instrumentation.runOnMainSync {
                        resumedReader()?.let {
                            activity = it
                            fullscreen = !it.isInMultiWindowMode && it.hasWindowFocus()
                        }
                    }
                    if (fullscreen) break
                    delay(100)
                }
            }
            // Window focus can return while Shell is still animating out of split-screen.
            instrumentation.waitForIdleSync()
            instrumentation.uiAutomation.waitForIdle(750L, 10_000L)
            val height = activity.window.decorView.height / 2
            val width = activity.window.decorView.width
            shell("input swipe 1 $height ${width / 2} $height 260")
            withTimeout(10_000) {
                while (true) {
                    var exited = false
                    instrumentation.runOnMainSync {
                        val state = ActivityLifecycleMonitorRegistry.getInstance().getLifecycleStageOf(activity)
                        exited = resumedReader() == null && (state == Stage.STOPPED || state == Stage.DESTROYED)
                    }
                    val foreground = instrumentation.uiAutomation.rootInActiveWindow?.packageName?.toString()
                    if (exited && foreground != null && foreground != context.packageName) break
                    delay(100)
                }
            }
        } finally {
            instrumentation.runOnMainSync { activity.finish() }
            shell("wm user-rotation free")
        }
    }

    private suspend fun turnPage(activity: ReaderActivity, page: Int, forward: Boolean) {
        val pager = (activity.viewModel.state.value.viewer as L2RPagerViewer).pager
        val settled = kotlinx.coroutines.CompletableDeferred<Unit>()
        val scroll = object : ViewPager.SimpleOnPageChangeListener() {
            override fun onPageScrollStateChanged(state: Int) {
                if (state == ViewPager.SCROLL_STATE_IDLE) settled.complete(Unit)
            }
        }
        val location = IntArray(2)
        instrumentation.runOnMainSync {
            pager.getLocationInWindow(location)
            pager.addOnPageChangeListener(scroll)
        }
        // Deliver every touch sample through the reader window. Shell swipe can coalesce most
        // moves on a software renderer. No direct page assignment or fallback gesture is allowed.
        val start = SystemClock.uptimeMillis()
        val width = pager.width.toFloat()
        val y = location[1] + pager.height * 0.5f
        try {
            for (step in 0..16) {
                val fraction = 0.125f + 0.75f * step / 16f
                val x = location[0] + width * (if (forward) 1f - fraction else fraction)
                val action = when (step) {
                    0 -> MotionEvent.ACTION_DOWN
                    16 -> MotionEvent.ACTION_UP
                    else -> MotionEvent.ACTION_MOVE
                }
                instrumentation.runOnMainSync {
                    val event = MotionEvent.obtain(start, SystemClock.uptimeMillis(), action, x, y, 0)
                    try {
                        event.source = InputDevice.SOURCE_TOUCHSCREEN
                        assertTrue("touch $step to page $page", activity.dispatchTouchEvent(event))
                    } finally {
                        event.recycle()
                    }
                }
                if (action != MotionEvent.ACTION_UP) delay(16)
            }
            withTimeout(8_000) { settled.await() }
            instrumentation.waitForIdleSync()
            val state = activity.viewModel.state.value
            assertEquals("swipe to $page, menu=${state.menuVisible}, pager=${pager.currentItem}", page, state.currentPage)
            assertEquals(page.toString(), state.currentPageText)
            assertEquals(page - 1, state.viewerChapters?.currChapter?.requestedPage)
        } finally {
            instrumentation.runOnMainSync { pager.removeOnPageChangeListener(scroll) }
        }
    }

    private suspend fun measureSwipes(activity: ReaderActivity, pages: IntProgression) {
        val capture = FrameCapture(activity.window)
        capture.use {
            for (page in pages) turnPage(activity, page, pages.step > 0)
        }
        val dropped = capture.dropped
        val timed = capture.frames.filter { it.getMetric(FrameMetrics.DEADLINE) > 0 && it.getMetric(FrameMetrics.TOTAL_DURATION) >= 0 }
        assertTrue("no timed reader frames", timed.isNotEmpty())
        val missed = timed.count { it.getMetric(FrameMetrics.TOTAL_DURATION) >= it.getMetric(FrameMetrics.DEADLINE) }
        fun p95(metric: Int): Long {
            val values = timed.map { it.getMetric(metric) }.filter { it >= 0 }.sorted()
            return if (values.isEmpty()) -1L else values[(values.size * 95 - 1) / 100] / 1000L
        }
        android.util.Log.i(
            "R7A-frames",
            "pages=$pages timed=${timed.size} missed=$missed dropped=$dropped p95_us" +
                " total=${p95(FrameMetrics.TOTAL_DURATION)} deadline=${p95(FrameMetrics.DEADLINE)}" +
                " input=${p95(FrameMetrics.INPUT_HANDLING_DURATION)} layout=${p95(FrameMetrics.LAYOUT_MEASURE_DURATION)}" +
                " draw=${p95(FrameMetrics.DRAW_DURATION)} sync=${p95(FrameMetrics.SYNC_DURATION)}" +
                " issue=${p95(FrameMetrics.COMMAND_ISSUE_DURATION)} gpu=${p95(FrameMetrics.GPU_DURATION)}" +
                " swap=${p95(FrameMetrics.SWAP_BUFFERS_DURATION)} unknown=${p95(FrameMetrics.UNKNOWN_DELAY_DURATION)}",
        )
    }

    private fun shell(command: String): String =
        android.os.ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(command)).bufferedReader().use { it.readText() }

    private fun findWebView(view: View): WebView? {
        if (view is WebView) return view
        if (view is ViewGroup) for (index in 0 until view.childCount) findWebView(view.getChildAt(index))?.let { return it }
        return null
    }

    @Test
    fun webViewRecoversAfterRendererExit() {
        repeat(2) { attempt ->
            val page = "data:text/html,<title>R7A</title><p>device fixture</p>"
            val intent = WebViewActivity.newIntent(context, page).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            val activity = instrumentation.startActivitySync(intent)
            try {
                var ready = false
                val deadline = SystemClock.elapsedRealtime() + 20_000
                while (!ready && SystemClock.elapsedRealtime() < deadline) {
                    instrumentation.runOnMainSync {
                        val web = findWebView(activity.window.decorView)
                        if (web?.title == "R7A") ready = attempt == 1 || web.webViewRenderProcess?.terminate() == true
                    }
                    if (!ready) SystemClock.sleep(100)
                }
                assertTrue("WebView rendered the local fixture", ready)
                if (attempt == 0) {
                    val end = SystemClock.elapsedRealtime() + 8_000
                    while (!activity.isFinishing && SystemClock.elapsedRealtime() < end) SystemClock.sleep(100)
                    assertTrue("renderer exit closed its activity", activity.isFinishing)
                }
            } finally {
                instrumentation.runOnMainSync { activity.finish() }
            }
        }
    }
}
// KMK <--
