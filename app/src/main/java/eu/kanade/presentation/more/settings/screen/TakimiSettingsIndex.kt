package eu.kanade.presentation.more.settings.screen

internal object TakimiSettingsGroup {
    const val RADAR_SCAN = "Поиск и пакетный скан"
    const val RADAR_CACHE = "Кэш и здоровье источников"
    const val LIBRARY_UPDATE = "Ускоритель обновления библиотеки"
    const val LIBRARY_RULES = "Автоправила категорий"
    const val LIBRARY_FREEZE = "Авто-заморозка онгоингов и аудит"
    const val LIBRARY_BADGES = "Значки и прогресс чтения на обложках"
    const val READER_ENGINE = "Движок и плавность"
    const val READER_SCANS = "Пресеты сканов по умолчанию"
    const val READER_SCROLL = "Автоскролл и индикаторы"
    const val NETWORK_SCHEDULE = "График релизов и ускоритель обновлений"
    const val NETWORK_READER = "Устойчивость загрузки в читалке"
    const val NETWORK_DOWNLOAD = "Умная авто-докачка активных тайтлов"
    const val NETWORK_CLEANUP = "Автоочистка старых скачанных глав"
    const val BACKUP_SCREEN_TITLE = "Перенос данных TakimiSU"
    const val BACKUP_EXPORT = "Экспорт"
    const val BACKUP_IMPORT = "Импорт"
}

/** Shared static labels: search does not need to compose a destination screen. */
internal enum class TakimiSetting(val group: String, val title: String, val aliases: String = "") {
    RADAR_AUTO_CARD(TakimiSettingsGroup.RADAR_SCAN, "Автоскан в карточке тайтла"),
    RADAR_SAME_LANGUAGE(TakimiSettingsGroup.RADAR_SCAN, "Только язык текущего источника"),
    RADAR_AFTER_UPDATE(TakimiSettingsGroup.RADAR_SCAN, "Автоскан после обновления библиотеки"),
    RADAR_NOTIFY(TakimiSettingsGroup.RADAR_SCAN, "Уведомлять после пакетного скана"),
    RADAR_SOURCE_LIMIT(TakimiSettingsGroup.RADAR_SCAN, "Лимит источников за проверку"),
    RADAR_CATEGORY_FILTER(TakimiSettingsGroup.RADAR_SCAN, "Фильтр категорий пакетного Радара"),
    RADAR_PRIORITY(TakimiSettingsGroup.RADAR_SCAN, "Приоритетные источники"),
    RADAR_COOLDOWN(TakimiSettingsGroup.RADAR_CACHE, "Источники на паузе (cooldown)", "блокировка источника ограничение таймаут 429"),
    RADAR_CLEAR_CACHE(TakimiSettingsGroup.RADAR_CACHE, "Очистить файловый кэш Радара"),
    RADAR_CLEAR_IGNORED_TITLES(TakimiSettingsGroup.RADAR_CACHE, "Сбросить игнор-лист тайтлов"),
    RADAR_CLEAR_IGNORED_SOURCES(TakimiSettingsGroup.RADAR_CACHE, "Сбросить чёрный список источников"),
    LIBRARY_PARALLEL_SOURCES(TakimiSettingsGroup.LIBRARY_UPDATE, "Параллельных источников", "скорость обновления одновременно очередь"),
    LIBRARY_SOURCE_THREADS(TakimiSettingsGroup.LIBRARY_UPDATE, "Потоков на один источник", "скорость обновления параллельные запросы адаптивный режим потоки медленно последние 30% хвост"),
    LIBRARY_TITLE_TIMEOUT(TakimiSettingsGroup.LIBRARY_UPDATE, "Таймаут на один тайтл"),
    LIBRARY_CIRCUIT_BREAKER(TakimiSettingsGroup.LIBRARY_UPDATE, "Предохранитель источников (Circuit Breaker)"),
    LIBRARY_SILENT_RULES(TakimiSettingsGroup.LIBRARY_RULES, "Тихое добавление по автоправилам"),
    LIBRARY_SORT_RULES(TakimiSettingsGroup.LIBRARY_RULES, "Рассортировать библиотеку по правилам"),
    LIBRARY_CLEAR_MANUAL_LOCKS(TakimiSettingsGroup.LIBRARY_RULES, "Сбросить защиту ручных переносов"),
    LIBRARY_AUTO_FREEZE(TakimiSettingsGroup.LIBRARY_FREEZE, "Авто-заморозка заброшенных онгоингов"),
    LIBRARY_FREEZE_DAYS(TakimiSettingsGroup.LIBRARY_FREEZE, "Срок неактивности для заморозки"),
    LIBRARY_FREEZE_SKIP_PINNED(TakimiSettingsGroup.LIBRARY_FREEZE, "Не замораживать закреплённые (📌)"),
    LIBRARY_FREEZE_NOW(TakimiSettingsGroup.LIBRARY_FREEZE, "Запустить авто-заморозку сейчас"),
    LIBRARY_FREEZE_CLEAR_EXEMPT(TakimiSettingsGroup.LIBRARY_FREEZE, "Сбросить исключения заморозки"),
    LIBRARY_DUPLICATES(TakimiSettingsGroup.LIBRARY_FREEZE, "Найти скрытые дубли в библиотеке"),
    BADGE_PROGRESS(TakimiSettingsGroup.LIBRARY_BADGES, "Прогресс чтения на обложке"),
    BADGE_RADAR(TakimiSettingsGroup.LIBRARY_BADGES, "Значок опережения Радара", "бейдж опережения молния"),
    BADGE_PIN(TakimiSettingsGroup.LIBRARY_BADGES, "Значок закреплённого тайтла", "бейдж закрепления (📌) закреп пин"),
    BADGE_RATING(TakimiSettingsGroup.LIBRARY_BADGES, "Значок личной оценки", "бейдж рейтинга звезда"),
    BADGE_NOTE(TakimiSettingsGroup.LIBRARY_BADGES, "Значок заметки", "бейдж заметок комментарий"),
    BADGE_COMPACT(TakimiSettingsGroup.LIBRARY_BADGES, "Объединять закрепление, оценку и заметку"),
    BADGE_RIGHT(TakimiSettingsGroup.LIBRARY_BADGES, "Закрепление, оценка и заметка в правом углу"),
    READER_CRUISE(TakimiSettingsGroup.READER_ENGINE, "Круиз-контроль автоскролла на тексте", "автопрокрутка замедление текста"),
    READER_CRUISE_STRENGTH(TakimiSettingsGroup.READER_ENGINE, "Сила замедления на тексте"),
    READER_HIGH_HZ(TakimiSettingsGroup.READER_ENGINE, "Форсировать макс. герцовку (120/144 Гц)", "частота обновления экрана плавность FPS"),
    READER_COMPACT_TRANSITION(TakimiSettingsGroup.READER_ENGINE, "Компактный разделитель глав в вебтуне"),
    READER_SOFT_STOP(TakimiSettingsGroup.READER_ENGINE, "Мягкий стоп на стыке глав"),
    READER_FPS(TakimiSettingsGroup.READER_ENGINE, "Мини-счётчик Hz / FPS в читалке"),
    READER_GPU_PRESET(TakimiSettingsGroup.READER_SCANS, "Глобальный GPU-пресет сканов"),
    READER_GAP_TRIM(TakimiSettingsGroup.READER_SCANS, "Сжатие длинных пустых полос (вебтун)"),
    READER_SEAM_TRIM(TakimiSettingsGroup.READER_SCANS, "Срез артефактных швов (1–3 px)"),
    READER_AMOLED(TakimiSettingsGroup.READER_SCANS, "Умный AMOLED Ч/Б"),
    READER_SHARPEN(TakimiSettingsGroup.READER_SCANS, "Лёгкая резкость сканов (потоковый буфер)"),
    READER_VOLUME_SPEED(TakimiSettingsGroup.READER_SCROLL, "Регулировка скорости кнопками громкости"),
    READER_CONTROL_FADE(TakimiSettingsGroup.READER_SCROLL, "Авто-затухание мини-пульта"),
    READER_ETA(TakimiSettingsGroup.READER_SCROLL, "Показывать время до конца главы (ETA)"),
    READER_CHAPTER_PROGRESS(TakimiSettingsGroup.READER_SCROLL, "Тонкая полоска прогресса главы (2 dp)"),
    READER_AUTO_PIN(TakimiSettingsGroup.READER_SCROLL, "Авто-закреп команды переводчика"),
    READER_SKIP_DUPLICATES(TakimiSettingsGroup.READER_SCROLL, "Авто-пропуск дублей глав других команд"),
    READER_HIDE_BANNERS(TakimiSettingsGroup.READER_SCROLL, "Скрывать баннеры переводчиков (dHash)"),
    NETWORK_SMART_WINDOW(TakimiSettingsGroup.NETWORK_SCHEDULE, "Умное окно обновления (по графику)"),
    NETWORK_UPDATE_SCHEDULE(TakimiSettingsGroup.NETWORK_SCHEDULE, "Расписание автообновления", "автоматическое обновление библиотеки фоновое время интервал"),
    NETWORK_RELEASE_CALENDAR(TakimiSettingsGroup.NETWORK_SCHEDULE, "Открыть календарь релизов"),
    NETWORK_PAGE_RETRY(TakimiSettingsGroup.NETWORK_READER, "Тихий автоповтор битых страниц"),
    NETWORK_THROTTLE(TakimiSettingsGroup.NETWORK_READER, "Адаптивный троттлинг запросов"),
    NETWORK_PRELOAD(TakimiSettingsGroup.NETWORK_READER, "Фоновая предзагрузка следующей главы"),
    DOWNLOAD_SMART_AHEAD(TakimiSettingsGroup.NETWORK_DOWNLOAD, "Авто-докачка активных тайтлов"),
    DOWNLOAD_CHAPTER_BUFFER(TakimiSettingsGroup.NETWORK_DOWNLOAD, "Запас глав вперёд"),
    DOWNLOAD_ACTIVITY_WINDOW(TakimiSettingsGroup.NETWORK_DOWNLOAD, "Окно активности тайтлов"),
    DOWNLOAD_WIFI_ONLY(TakimiSettingsGroup.NETWORK_DOWNLOAD, "Докачивать только по Wi-Fi"),
    DOWNLOAD_DELETE_READ_AUTO(TakimiSettingsGroup.NETWORK_DOWNLOAD, "Удалять прочитанные авто-загрузки"),
    DOWNLOAD_RUN_NOW(TakimiSettingsGroup.NETWORK_DOWNLOAD, "Запустить умную докачку сейчас"),
    CLEANUP_DELETE_READ(TakimiSettingsGroup.NETWORK_CLEANUP, "Удалять прочитанные скачанные главы"),
    CLEANUP_KEEP_RECENT(TakimiSettingsGroup.NETWORK_CLEANUP, "Сколько последних прочитанных сохранять"),
    CLEANUP_RUN_NOW(TakimiSettingsGroup.NETWORK_CLEANUP, "Очистить старые главы сейчас"),
    BACKUP_EXPORT_FILE(TakimiSettingsGroup.BACKUP_EXPORT, "Сохранить в файл", "резервная копия экспорт настроек"),
    BACKUP_IMPORT_FILE(TakimiSettingsGroup.BACKUP_IMPORT, "Из файла", "резервная копия импорт настроек"),
    BACKUP_EXPORT_CLIPBOARD(TakimiSettingsGroup.BACKUP_EXPORT, "Скопировать JSON"),
    BACKUP_IMPORT_CLIPBOARD(TakimiSettingsGroup.BACKUP_IMPORT, "Из буфера обмена"),
}

// KMK --> The diagnostics list also contains optional, read-only comparison and history cards.
internal enum class DiagnosticSection { EXPORT, UPDATE, METRICS, PROBES, CHECKS, CLEAR }

internal fun DiagnosticSection.slot(comparison: Boolean, history: Boolean, checks: Int): Int {
    val update = if (comparison) 3 else 2
    val probes = update + if (history) 3 else 2
    return when (this) {
        DiagnosticSection.EXPORT -> 1
        DiagnosticSection.UPDATE -> update
        DiagnosticSection.METRICS -> update + 1
        DiagnosticSection.PROBES -> probes
        DiagnosticSection.CHECKS -> probes + 1
        DiagnosticSection.CLEAR -> probes + 2 + checks
    }
}
// KMK <--
