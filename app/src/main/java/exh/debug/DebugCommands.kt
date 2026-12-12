package exh.debug

// KMK -->
import dev.icerock.moko.resources.StringResource
import tachiyomi.i18n.kmk.KMR

internal class DebugCommand(
    val title: StringResource,
    val changesData: Boolean,
    val execute: suspend DebugFunctions.() -> Any?,
)

// No reflective discovery. Adding a method must never make it accessible from settings.
internal val debugCommands = listOf(
    DebugCommand(KMR.strings.takimi_cmd_count_manga_in_database_in_library, changesData = false) { countMangaInDatabaseInLibrary() },
    DebugCommand(KMR.strings.takimi_cmd_count_manga_in_database_not_in_library, changesData = false) { countMangaInDatabaseNotInLibrary() },
    DebugCommand(KMR.strings.takimi_cmd_count_manga_in_database, changesData = false) { countMangaInDatabase() },
    DebugCommand(KMR.strings.takimi_cmd_count_metadata_in_database, changesData = false) { countMetadataInDatabase() },
    DebugCommand(KMR.strings.takimi_cmd_count_manga_in_library_with_missing_metadata, changesData = false) { countMangaInLibraryWithMissingMetadata() },
    DebugCommand(KMR.strings.takimi_cmd_list_scheduled_jobs, changesData = false) { listScheduledJobs() },
    DebugCommand(KMR.strings.takimi_cmd_list_all_sources, changesData = false) { listAllSources() },
    DebugCommand(KMR.strings.takimi_cmd_list_all_sources_class_name, changesData = false) { listAllSourcesClassName() },
    DebugCommand(KMR.strings.takimi_cmd_list_visible_sources, changesData = false) { listVisibleSources() },
    DebugCommand(KMR.strings.takimi_cmd_list_all_http_sources, changesData = false) { listAllHttpSources() },
    DebugCommand(KMR.strings.takimi_cmd_list_visible_http_sources, changesData = false) { listVisibleHttpSources() },
    DebugCommand(KMR.strings.takimi_cmd_get_delegated_source_list, changesData = false) { getDelegatedSourceList() },
    DebugCommand(KMR.strings.takimi_cmd_get_eh_manga_list_with_aged_flag_info, changesData = false) { getEHMangaListWithAgedFlagInfo() },
    DebugCommand(KMR.strings.takimi_cmd_count_aged_flag_in_exh_manga, changesData = false) { countAgedFlagInExhManga() },
    DebugCommand(KMR.strings.takimi_cmd_export_protobuf_scheme, changesData = false) { exportProtobufScheme() },
    DebugCommand(KMR.strings.takimi_cmd_kill_library_jobs, changesData = true) { killLibraryJobs() },
    DebugCommand(KMR.strings.takimi_cmd_kill_sync_jobs, changesData = true) { killSyncJobs() },
    DebugCommand(KMR.strings.takimi_cmd_cancel_all_scheduled_jobs, changesData = true) { cancelAllScheduledJobs() },
    DebugCommand(KMR.strings.takimi_cmd_clear_saved_searches, changesData = true) { clearSavedSearches() },
    DebugCommand(KMR.strings.takimi_cmd_reset_reader_viewer_for_all_manga, changesData = true) { resetReaderViewerForAllManga() },
    DebugCommand(KMR.strings.takimi_cmd_fix_reader_viewer_backup_bug, changesData = true) { fixReaderViewerBackupBug() },
    DebugCommand(KMR.strings.takimi_cmd_add_all_manga_in_database_to_library, changesData = true) { addAllMangaInDatabaseToLibrary() },
    DebugCommand(KMR.strings.takimi_cmd_force_upgrade_migration, changesData = true) { forceUpgradeMigration() },
    DebugCommand(KMR.strings.takimi_cmd_force_setup_jobs, changesData = true) { forceSetupJobs() },
    DebugCommand(KMR.strings.takimi_cmd_reset_aged_flag_in_exh_manga, changesData = true) { resetAgedFlagInExhManga() },
    DebugCommand(KMR.strings.takimi_cmd_reset_eh_galleries_for_updater, changesData = true) { resetEHGalleriesForUpdater() },
    DebugCommand(KMR.strings.takimi_cmd_convert_all_ehentai_galleries_to_exhentai, changesData = true) { convertAllEhentaiGalleriesToExhentai() },
    DebugCommand(KMR.strings.takimi_cmd_convert_all_exhentai_galleries_to_ehentai, changesData = true) { convertAllExhentaiGalleriesToEhentai() },
    DebugCommand(KMR.strings.takimi_cmd_test_launch_ehentai_background_updater, changesData = true) { testLaunchEhentaiBackgroundUpdater() },
    DebugCommand(KMR.strings.takimi_cmd_reschedule_ehentai_background_updater, changesData = true) { rescheduleEhentaiBackgroundUpdater() },
    DebugCommand(KMR.strings.takimi_cmd_migrate_lang_nhentai_to_multi_lang_source, changesData = true) { migrateLangNhentaiToMultiLangSource() },
)

internal val DebugToggles.label: StringResource
    get() = when (this) {
        DebugToggles.ENABLE_EXH_ROOT_REDIRECT -> KMR.strings.takimi_toggle_enable_exh_root_redirect
        DebugToggles.ENABLE_DEBUG_OVERLAY -> KMR.strings.takimi_toggle_enable_debug_overlay
        DebugToggles.PULL_TO_ROOT_WHEN_LOADING_EXH_MANGA_DETAILS -> KMR.strings.takimi_toggle_pull_to_root_when_loading_exh_manga_details
        DebugToggles.RESTRICT_EXH_GALLERY_UPDATE_CHECK_FREQUENCY -> KMR.strings.takimi_toggle_restrict_exh_gallery_update_check_frequency
        DebugToggles.INCLUDE_ONLY_ROOT_WHEN_LOADING_EXH_VERSIONS -> KMR.strings.takimi_toggle_include_only_root_when_loading_exh_versions
        DebugToggles.HIDE_COVER_IMAGE_ONLY_SHOW_COLOR -> KMR.strings.takimi_toggle_hide_cover_image_only_show_color
    }
// KMK <--
