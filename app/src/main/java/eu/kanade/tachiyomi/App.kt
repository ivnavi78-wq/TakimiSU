package eu.kanade.tachiyomi

import android.annotation.SuppressLint
import android.app.ActivityManager
import android.app.Application
import android.app.ApplicationStartInfo
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.SystemClock
import android.webkit.WebView
import androidx.core.content.ContextCompat
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.lifecycle.lifecycleScope
import androidx.work.Configuration
import androidx.work.WorkManager
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.disk.DiskCache
import coil3.disk.directory
import coil3.memory.MemoryCache
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import coil3.request.allowRgb565
import coil3.request.crossfade
import com.elvishew.xlog.LogConfiguration
import com.elvishew.xlog.LogLevel
import com.elvishew.xlog.XLog
import com.elvishew.xlog.printer.AndroidPrinter
import com.elvishew.xlog.printer.Printer
import dev.mihon.injekt.patchInjekt
import eu.kanade.domain.DomainModule
import eu.kanade.domain.KMKDomainModule
import eu.kanade.domain.SYDomainModule
import eu.kanade.domain.base.BasePreferences
import eu.kanade.domain.sync.SyncPreferences
import eu.kanade.domain.ui.UiPreferences
import eu.kanade.domain.ui.model.setAppCompatDelegateThemeMode
import eu.kanade.tachiyomi.crash.CrashActivity
import eu.kanade.tachiyomi.crash.GlobalExceptionHandler
import eu.kanade.tachiyomi.data.coil.BufferedSourceFetcher
import eu.kanade.tachiyomi.data.coil.MangaCoverFetcher
import eu.kanade.tachiyomi.data.coil.MangaCoverKeyer
import eu.kanade.tachiyomi.data.coil.MangaCoverMetadata
import eu.kanade.tachiyomi.data.coil.MangaKeyer
import eu.kanade.tachiyomi.data.coil.PagePreviewFetcher
import eu.kanade.tachiyomi.data.coil.PagePreviewKeyer
import eu.kanade.tachiyomi.data.coil.TachiyomiImageDecoder
import eu.kanade.tachiyomi.data.connections.discord.DiscordRPCService
import eu.kanade.tachiyomi.data.library.TakimiActivityTimings
import eu.kanade.tachiyomi.data.library.TakimiTimings
import eu.kanade.tachiyomi.data.notification.Notifications
import eu.kanade.tachiyomi.data.sync.SyncDataJob
import eu.kanade.tachiyomi.di.AppModule
import eu.kanade.tachiyomi.di.PreferenceModule
import eu.kanade.tachiyomi.di.SYPreferenceModule
import eu.kanade.tachiyomi.network.NetworkHelper
import eu.kanade.tachiyomi.ui.base.delegate.SecureActivityDelegate
import eu.kanade.tachiyomi.util.system.DeviceUtil
import eu.kanade.tachiyomi.util.system.GLUtil
import eu.kanade.tachiyomi.util.system.WebViewUtil
import eu.kanade.tachiyomi.util.system.animatorDurationScale
import eu.kanade.tachiyomi.util.system.cancelNotification
import eu.kanade.tachiyomi.util.system.isDebugBuildType
import eu.kanade.tachiyomi.util.system.notify
import exh.log.EHLogLevel
import exh.log.xLogD
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import logcat.AndroidLogcatLogger
import logcat.LogPriority
import logcat.LogcatLogger
import mihon.core.migration.Migrator
import mihon.core.migration.migrations.migrations
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.core.common.preference.Preference
import tachiyomi.core.common.preference.PreferenceStore
import tachiyomi.core.common.util.system.ImageUtil
import tachiyomi.core.common.util.system.LogPrivacy
import tachiyomi.core.common.util.system.PrivacyLogcatLogger
import tachiyomi.core.common.util.system.logcat
import tachiyomi.i18n.MR
import tachiyomi.presentation.widget.WidgetManager
import timber.log.Timber
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import uy.kohesive.injekt.injectLazy

class App : Application(), DefaultLifecycleObserver, SingletonImageLoader.Factory {
    private var diagnosticActivityTimings: TakimiActivityTimings? = null

    internal fun refreshDiagnosticFrames() {
        diagnosticActivityTimings?.refreshFrames()
    }

    private val basePreferences: BasePreferences by injectLazy()

    private val disableIncognitoReceiver = DisableIncognitoReceiver()

    @SuppressLint("LaunchActivityFromNotification")
    override fun onCreate() {
        val initializationStarted = SystemClock.elapsedRealtime()
        super<Application>.onCreate()
        patchInjekt()
        // KMK -->
        if (isDebugBuildType) {
            Timber.plant(
                object : Timber.DebugTree() {
                    override fun log(priority: Int, tag: String?, message: String, t: Throwable?) {
                        val safe = if (t == null) LogPrivacy.message(message) else LogPrivacy.failure(t)
                        super.log(priority, LogPrivacy.tag(tag.orEmpty()), safe, null)
                    }
                },
            )
        }
        // KMK <--

        GlobalExceptionHandler.initialize(applicationContext, CrashActivity::class.java)

        // Android 16+ provides TLS 1.3 and per-process WebView data directories.
        val process = getProcessName()
        if (packageName != process) WebView.setDataDirectorySuffix(process)

        Injekt.importModule(PreferenceModule(this))
        Injekt.importModule(AppModule(this))
        Injekt.importModule(DomainModule())
        // KMK -->
        Injekt.importModule(KMKDomainModule())
        // KMK <--
        // SY -->
        Injekt.importModule(SYPreferenceModule(this))
        Injekt.importModule(SYDomainModule())
        val initialization = if (process == packageName) {
            TakimiTimings.begin(TakimiTimings.Metric.APP_INITIALIZATION, initializationStarted)
        } else {
            null
        }
        if (process == packageName) {
            val firstFrame = TakimiTimings.begin(TakimiTimings.Metric.PROCESS_FIRST_ACTIVITY_PREDRAW, android.os.Process.getStartElapsedRealtime())
            diagnosticActivityTimings = TakimiActivityTimings(firstFrame).also { registerActivityLifecycleCallbacks(it) }
        }

        // SY <--
        // TakimiSU -->
        eu.kanade.presentation.more.settings.screen.TakimiBootstrap.init(applicationContext)
        mihon.domain.migration.usecases.TakimiMigrationJournal.init(applicationContext)
        // TakimiSU <--

        setupExhLogging() // EXH logging
        if (!LogcatLogger.isInstalled) {
            val minLogPriority = when {
                // KMK -->
                EHLogLevel.isExtraLogging() -> LogPriority.VERBOSE
                // KMK <--
                BuildConfig.DEBUG -> LogPriority.DEBUG
                else -> LogPriority.INFO
            }
            LogcatLogger.install()
            // KMK --> XLog already has its own AndroidPrinter. Avoid copying each logcat entry there.
            LogcatLogger.loggers += PrivacyLogcatLogger(AndroidLogcatLogger(minLogPriority))
            // KMK <--
        }

        setupNotificationChannels()

        ProcessLifecycleOwner.get().lifecycle.addObserver(this)

        val scope = ProcessLifecycleOwner.get().lifecycleScope

        if (initialization != null) {
            scope.launch(Dispatchers.IO) {
                try {
                    eu.kanade.tachiyomi.data.backup.restore.BackupRestoreJob.pruneStagedInputs(this@App)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    logcat(LogPriority.WARN) { "Deferred restore input cleanup" }
                }
            }
            scope.launch(Dispatchers.IO) {
                // Historical records also work if the completion callback was missed.
                // Match only this live process; never reuse a previous process's result.
                var outcome = "record_unavailable"
                try {
                    val manager = getSystemService(ActivityManager::class.java)
                    for (wait in listOf(2_000L, 3_000L)) {
                        kotlinx.coroutines.delay(wait)
                        val info = manager?.getHistoricalProcessStartReasons(16)
                            ?.firstOrNull { it.pid == android.os.Process.myPid() }
                            ?: continue
                        if (info.startType != ApplicationStartInfo.START_TYPE_COLD ||
                            info.startComponent != ApplicationStartInfo.START_COMPONENT_ACTIVITY
                        ) {
                            outcome = "not_cold_activity"
                            break
                        }
                        val launch = info.startupTimestamps[ApplicationStartInfo.START_TIMESTAMP_LAUNCH]
                        val firstFrame = info.startupTimestamps[ApplicationStartInfo.START_TIMESTAMP_FIRST_FRAME]
                        if (launch != null && firstFrame != null && firstFrame >= launch) {
                            TakimiTimings.enqueue(
                                initialization.store,
                                initialization.consent,
                                TakimiTimings.Metric.SYSTEM_COLD_FIRST_FRAME,
                                TakimiTimings.Sample((firstFrame - launch) / 1_000_000L, "returned", false),
                            )
                            outcome = "available"
                            break
                        }
                        outcome = "timestamps_missing"
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    outcome = "api_error"
                }
                try {
                    TakimiTimings.enqueue(
                        initialization.store,
                        initialization.consent,
                        TakimiTimings.Metric.SYSTEM_STARTUP_STATUS,
                        TakimiTimings.Sample(0L, outcome, false),
                    )
                } catch (_: Exception) {
                    // Diagnostic only.
                }
            }
        }

        if (process == packageName) {
            scope.launch(Dispatchers.IO) {
                // KMK --> Prune legacy diagnostics without blocking startup or touching the current summary.
                val store = Injekt.get<PreferenceStore>()
                val cleaned = try {
                    eu.kanade.tachiyomi.data.library.LibraryUpdateSummary.pruneObsolete(store)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    false
                }
                if (!cleaned) {
                    logcat(LogPriority.WARN) { "Diagnostic cleanup could not be committed. Will retry on next launch." }
                }
                // KMK <--
                eu.kanade.tachiyomi.data.library.LibraryUpdateSummary.consentPreference(store)
                    .changes().collectLatest { consent ->
                        if (consent.isNotEmpty()) {
                            while (true) {
                                TakimiTimings.sampleConditions(applicationContext, consent)
                                TakimiTimings.recordMemory(applicationContext)
                                kotlinx.coroutines.delay(if (TakimiTimings.foreground) 15_000L else 30_000L)
                            }
                        }
                    }
            }
        }

        // Show notification to disable Incognito Mode when it's enabled
        basePreferences.incognitoMode().changes()
            .onEach { enabled ->
                if (enabled) {
                    disableIncognitoReceiver.register()
                    notify(
                        Notifications.ID_INCOGNITO_MODE,
                        Notifications.CHANNEL_INCOGNITO_MODE,
                    ) {
                        setContentTitle(stringResource(MR.strings.pref_incognito_mode))
                        setContentText(stringResource(MR.strings.notification_incognito_text))

                        setColor(ContextCompat.getColor(applicationContext, R.color.ic_launcher))

                        setOngoing(true)

                        val pendingIntent = PendingIntent.getBroadcast(
                            this@App,
                            0,
                            Intent(ACTION_DISABLE_INCOGNITO_MODE).setPackage(BuildConfig.APPLICATION_ID),
                            PendingIntent.FLAG_ONE_SHOT or PendingIntent.FLAG_IMMUTABLE,
                        )
                        setContentIntent(pendingIntent)
                    }
                } else {
                    disableIncognitoReceiver.unregister()
                    cancelNotification(Notifications.ID_INCOGNITO_MODE)
                }
            }
            .launchIn(scope)

        basePreferences.hardwareBitmapThreshold().let { preference ->
            if (!preference.isSet()) preference.set(GLUtil.DEVICE_TEXTURE_LIMIT)
        }

        basePreferences.hardwareBitmapThreshold().changes()
            .onEach { ImageUtil.hardwareBitmapThreshold = it }
            .launchIn(scope)

        setAppCompatDelegateThemeMode(Injekt.get<UiPreferences>().themeMode().get())

        // KMK -->
        MangaCoverMetadata.load()
        // KMK <--

        // Updates widget update
        WidgetManager(Injekt.get(), Injekt.get()).apply { init(scope) }

        if (!WorkManager.isInitialized()) {
            WorkManager.initialize(this, Configuration.Builder().build())
        }
        val syncPreferences: SyncPreferences = Injekt.get()
        val syncTriggerOpt = syncPreferences.getSyncTriggerOptions()
        if (syncPreferences.isSyncEnabled() && syncTriggerOpt.syncOnAppStart) {
            SyncDataJob.startNow(this@App)
        }

        initializeMigrator()
        scope.launch(Dispatchers.IO) {
            Migrator.await()
            val enabledPref = Injekt.get<PreferenceStore>().getBoolean(
                eu.kanade.tachiyomi.ui.library.TakimiLibraryAudit.AUTO_FREEZE_ENABLED_PREF_KEY,
                false,
            )
            suspend fun reconcileFreeze() {
                try {
                    eu.kanade.tachiyomi.data.library.TakimiAutoFreezeJob.reconcile(applicationContext, enabledPref.get())
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    logcat(LogPriority.ERROR, e) { "Failed to reconcile automatic freeze" }
                }
            }
            reconcileFreeze()
            enabledPref.changes().onEach { reconcileFreeze() }.collect { }
        }
        scope.launch(Dispatchers.IO) {
            try {
                Migrator.await()
                eu.kanade.tachiyomi.data.library.LibraryUpdateJob.reconcilePeriodicTask(applicationContext)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logcat(LogPriority.ERROR, e) { "Failed to reconcile periodic library update" }
            }
        }
        scope.launch(Dispatchers.IO) {
            try {
                Migrator.await()
                Injekt.get<mihon.domain.migration.usecases.MigrateMangaUseCase>().recoverInterruptedMigrations()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logcat(LogPriority.ERROR) { "Migration recovery requires local attention" }
            }
        }
        TakimiTimings.finish(initialization)
    }

    private fun initializeMigrator() {
        val preferenceStore = Injekt.get<PreferenceStore>()
        // SY -->
        val preference = preferenceStore.getInt(Preference.appStateKey("eh_last_version_code"), 0)
        // SY <--
        logcat { "Migration from ${preference.get()} to ${BuildConfig.VERSION_CODE}" }
        Migrator.initialize(
            old = preference.get(),
            new = BuildConfig.VERSION_CODE,
            migrations = migrations,
            onMigrationComplete = {
                logcat { "Updating last version to ${BuildConfig.VERSION_CODE}" }
                preference.set(BuildConfig.VERSION_CODE)
            },
        )
    }

    override fun newImageLoader(context: Context): ImageLoader {
        return ImageLoader.Builder(this).apply {
            val callFactoryLazy = lazy { Injekt.get<NetworkHelper>().client }
            components {
                // NetworkFetcher.Factory
                add(OkHttpNetworkFetcherFactory(callFactoryLazy::value))
                // Decoder.Factory
                add(TachiyomiImageDecoder.Factory())
                // Fetcher.Factory
                add(BufferedSourceFetcher.Factory())
                add(MangaCoverFetcher.MangaCoverFactory(callFactoryLazy))
                add(MangaCoverFetcher.MangaFactory(callFactoryLazy))
                // Keyer
                add(MangaCoverKeyer())
                add(MangaKeyer())
                // SY -->
                add(PagePreviewKeyer())
                add(PagePreviewFetcher.Factory(callFactoryLazy))
                // SY <--
            }

            diskCache(
                DiskCache.Builder()
                    .directory(context.cacheDir.resolve("image_cache"))
                    .maxSizePercent(0.02)
                    .build(),
            )

            memoryCache(
                MemoryCache.Builder()
                    .maxSizePercent(context)
                    .build(),
            )

            crossfade((300 * this@App.animatorDurationScale).toInt())
            allowRgb565(DeviceUtil.isLowRamDevice(this@App))
            // KMK -->
            // KMK <--

            // Coil spawns a new thread for every image load by default
            fetcherCoroutineContext(Dispatchers.IO.limitedParallelism(8))
            decoderCoroutineContext(Dispatchers.IO.limitedParallelism(3))
        }
            .build()
    }

    private var backgroundTiming: TakimiTimings.Token? = null

    override fun onStart(owner: LifecycleOwner) {
        TakimiTimings.finish(backgroundTiming)
        backgroundTiming = null
        TakimiTimings.foreground = true
        SecureActivityDelegate.onApplicationStart()

        val syncPreferences: SyncPreferences = Injekt.get()
        val syncTriggerOpt = syncPreferences.getSyncTriggerOptions()
        if (syncPreferences.isSyncEnabled() && syncTriggerOpt.syncOnAppResume) {
            SyncDataJob.startNow(this@App)
        }

        // AM (DISCORD) -->
        DiscordRPCService.start(applicationContext)
        // <-- AM (DISCORD)
    }

    override fun onStop(owner: LifecycleOwner) {
        TakimiTimings.foreground = false
        backgroundTiming = TakimiTimings.begin(TakimiTimings.Metric.PROCESS_BACKGROUND)
        SecureActivityDelegate.onApplicationStopped()

        // AM (DISCORD) -->
        DiscordRPCService.stop(applicationContext)
        // <-- AM (DISCORD)
    }

    override fun getPackageName(): String {
        try {
            // Override the value passed as X-Requested-With in WebView requests
            val stackTrace = Thread.currentThread().stackTrace
            // KMK -->
            val chromiumClasses = setOf("org.chromium.base.buildinfo", "org.chromium.base.apkinfo")
            val chromiumMethods = setOf("getall", "getpackagename", "<init>")
            // KMK <--
            val isChromiumCall = stackTrace.any { trace ->
                trace.className.lowercase() in chromiumClasses &&
                    trace.methodName.lowercase() in chromiumMethods
            }

            if (isChromiumCall) return WebViewUtil.spoofedPackageName(applicationContext)
        } catch (_: Exception) {
        }

        return super.getPackageName()
    }

    private fun setupNotificationChannels() {
        try {
            Notifications.createChannels(this)
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e) { "Failed to modify notification channels" }
        }
    }

    // EXH
    private fun setupExhLogging() {
        EHLogLevel.init(
            this,
            // KMK -->
            isDebugBuildType = isDebugBuildType,
            // KMK <--
        )

        val logLevel = when {
            // KMK -->
            EHLogLevel.isExtremeLogging() -> LogLevel.ALL
            EHLogLevel.isExtraLogging() -> LogLevel.DEBUG
            // KMK <--
            else -> LogLevel.WARN
        }

        val logConfig = LogConfiguration.Builder()
            .logLevel(logLevel)
            // KMK --> Built-in JSON and XML formatters can report parser failures outside the printer.
            .jsonFormatter { LogPrivacy.OMITTED }
            .xmlFormatter { LogPrivacy.OMITTED }
            .throwableFormatter { LogPrivacy.failure(it) }
            // KMK <--
            .disableStackTrace()
            .disableBorder()
            .build()

        // Never persist arbitrary inherited messages to a shared log directory or remote printer.
        // KMK --> Include inherited direct XLog calls and cached tag loggers in the same policy.
        val output = AndroidPrinter()
        XLog.init(
            logConfig,
            Printer { level, tag, message ->
                output.println(level, LogPrivacy.tag(tag.orEmpty()), LogPrivacy.message(message.orEmpty()))
            },
        )
        // KMK <--

        xLogD("Application booting...")
    }

    private inner class DisableIncognitoReceiver : BroadcastReceiver() {
        private var registered = false

        override fun onReceive(context: Context, intent: Intent) {
            basePreferences.incognitoMode().set(false)
        }

        fun register() {
            if (!registered) {
                ContextCompat.registerReceiver(
                    this@App,
                    this,
                    IntentFilter(ACTION_DISABLE_INCOGNITO_MODE),
                    ContextCompat.RECEIVER_NOT_EXPORTED,
                )
                registered = true
            }
        }

        fun unregister() {
            if (registered) {
                unregisterReceiver(this)
                registered = false
            }
        }
    }
}

private const val ACTION_DISABLE_INCOGNITO_MODE = "tachi.action.DISABLE_INCOGNITO_MODE"
