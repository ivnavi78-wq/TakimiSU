# Происхождение функций TakimiSU до 2.6.3

От родителя первого изменения Komikku `15610e67e` до `7459f5c97` в Git есть 61 коммит. Отдельного патча 1.0 в этом диапазоне нет. Первая запись создаёт сборочный процесс, первая явная версия в описаниях изменений — 1.1. Диапазон SHA включает обе границы. Путь указан по уникальному окончанию пути в текущем коде. Пакет ведёт к критериям и проверкам в [реестре](../AUDIT_PROGRESS_V2.json).

| Версия | От | До | Что проследили | Текущие файлы | Пакеты |
|---|---|---|---|---|---|
| Старт | 5fba2e4eb | 5fba2e4eb | Сборка тестового APK | takimisu_build.yml | P-001 |
| 1.1–1.1.1 | e63de9ccb | 85325c850 | Своя сборка, умные полки и сортировка по текущей библиотеке | SmartShelves.kt | P-001 P-029 |
| 1.2–1.2.5 | 49868e8d6 | 98f54d1aa | Радар, приоритет закреплённых источников, ручная проверка, отсутствующие расширения | SourceRadar.kt | P-016 P-018 |
| 1.3a–1.3b | 27169be9e | ce6295337 | Альтернативные имена, переход к миграции, пакетный поиск, полка опережений | RadarIdentityPolicy.kt SourceRadar.kt SmartShelves.kt | P-014 P-016 P-023 P-029 |
| 1.4a–1.4b | b3a036717 | 29bef44a2 | Языки, пауза источника, автопоиск после обновления, счётчики и отметки | LibraryUpdateJob.kt RadarSourceHealth.kt SmartShelves.kt | P-011 P-016 P-029 P-051 |
| 1.5a–1.5b | 4fc0c50e4 | 86df704e7 | Открытие, игнорирование, уведомления, фильтр, JSON | SourceRadar.kt TakimiBackupManager.kt | P-003 P-013 P-018 |
| 1.6–1.6.2 | a4f948bba | cf22d968f | Три источника, ограничения, выбор нескольких тайтлов, русские номера глав, сортировка | SourceRadar.kt RadarChapterPolicy.kt SmartShelves.kt | P-016 P-017 P-018 P-029 |
| Подпись | dd7ea8692 | dd7ea8692 | Постоянный сертификат и рост versionCode | takimisu_build.yml | P-001 |
| 1.6.3 | 300569035 | 300569035 | Отключённые источники, ё/е и имена из описания | RadarIdentityPolicy.kt SourceRadar.kt | P-014 P-015 P-018 |
| Сертификат | 9acc97707 | 712bd3110 | Проверка подписи собранного APK | takimisu_build.yml | P-001 |
| 1.7 | 660fac3ac | fff5af720 | Быстрый просмотр, метки глав, сон и ETA, заметки, очистка загрузок, статистика, сезоны | BrowseQuickPeek.kt TakimiReaderTools.kt MangaNotesStore.kt TakimiDownloadCleaner.kt | P-017 P-022 P-027 P-030 P-037 |
| 1.8 | d612fdc57 | 1b6cf7fb8 | R8, прокрутка, ночной фильтр, закрепление и оценки. OCR снят в 2.0 | TakimiReaderTools.kt TakimiMetadataStore.kt | P-001 P-022 P-037 P-051 |
| 1.9 | 403681032 | 403681032 | Автомиграция и локальные данные, пресеты, пробелы, швы, AMOLED, выделение области, экспорт JSON | MigrateMangaUseCase.kt TakimiScanEnhancer.kt TakimiBackupManager.kt | P-003 P-022 P-024 P-039 |
| 2.0–2.0.1 | 11c8d897b | ef4bc69a8 | Настройки, 144 Гц и диагностика, резкость, перезагрузка страницы, backup v2 и tachibk | TakimiReaderTools.kt TakimiScanEnhancer.kt BackupCreator.kt | P-003 P-037 P-039 P-049 P-051 |
| 2.1 | e9540076f | dc378d5a1 | Правила категорий, заморозка, дубли, мост, группа перевода, загрузка вперёд, закладки страниц | TakimiCategoryRuleEngine.kt TakimiV21Coordinator.kt TakimiChapterBridgeStore.kt TakimiScanlatorPinStore.kt TakimiPageBookmarkStore.kt | P-019 P-021 P-022 P-026 P-028 P-029 |
| 2.1.1 | 6c6890ac2 | 6c6890ac2 | Кэш, открытие моста, сортировка, периодическая заморозка | ChapterCache.kt TakimiChapterBridgeStore.kt TakimiAutoFreezeJob.kt | P-019 P-028 P-029 P-032 |
| 2.2 | cb6439d91 | cb6439d91 | ETA, громкость, пропуски глав, dHash баннеров, сон и полный бэкап | TakimiReaderTools.kt TakimiBannerFilterStore.kt BackupCreator.kt | P-003 P-017 P-035 P-037 |
| 2.3 | 66643c391 | 2b4d88602 | Восстановление источника, перенос моста и хранилищ, поиск дублей по обложкам | TakimiErrorRepair.kt TakimiLibraryAudit.kt MigrateMangaUseCase.kt | P-014 P-019 P-020 P-022 P-024 |
| 2.3.1 | ef8a4b5ee | ef8a4b5ee | Альтернативные имена, переиздания и отметка разных произведений | RadarIdentityPolicy.kt TakimiLibraryAudit.kt | P-014 P-015 |
| 2.3.2 | 242ad2b31 | c64afbc4d | Сохранение дублей, объединение прогресса, пакетное объединение и заметки | TakimiV21Coordinator.kt MangaNotesStore.kt | P-021 P-022 |
| 2.3.3 | 1fe4b7b88 | 1fe4b7b88 | Омонимы, автор, возрастные метки, показ совпавшего названия | RadarIdentityPolicy.kt TakimiTitleEngine.kt | P-014 P-015 |
| 2.4 | 6361de8ba | 8870481bf | Параллельная очередь, HTTP 429, таймаут, повтор по группе, открытие WebView | TakimiUpdateAccelerator.kt LibraryUpdateJob.kt ui/libraryUpdateError/LibraryUpdateErrorScreen.kt | P-010 P-011 P-013 |
| 2.4.1 | 1a2af8328 | 1a2af8328 | Восстановление донора, прокрутка без швов и Text Cruise | TakimiChapterBridgeStore.kt TakimiTextCruiseControl.kt | P-019 P-036 P-037 |
| 2.4.2 | 87e536a27 | 87e536a27 | Пул запросов и дедупликация, кэш, загрузка главы, декодирование, построчная резкость и Cruise | InFlightRequests.kt ChapterCache.kt TakimiScanEnhancer.kt TakimiTextCruiseControl.kt | P-012 P-031 P-032 P-033 P-036 P-039 |
| 2.5 | 09f88c48a | 09f88c48a | Переносимый v3, ключи полок, перезагрузка настроек | TakimiBackupManager.kt SmartShelves.kt | P-003 P-005 P-008 P-029 |
| 2.6 | 32df50775 | dfd710017 | Даты и счётчики, недоступный источник, титры, марафон, прогноз и статистика | ReaderViewModel.kt TakimiMarathonStore.kt TakimiReleasePredictor.kt | P-013 P-025 P-030 P-035 P-038 |
| 2.6.1 | 8a489d049 | c29d9083a | Очередь марафона, отмена поиска, расписание, полночь и заморозка | TakimiMarathonStore.kt TakimiReleasePredictor.kt TakimiLibraryAudit.kt | P-025 P-028 P-038 |
| 2.6.2 | e8e2b98dd | 0b6113fc2 | Отмена декодирования, кэш Радара, чтение статистики, перенос идентификаторов, лимит баннеров | TakimiScanEnhancer.kt TakimiMetadataStore.kt TakimiBannerFilterStore.kt | P-018 P-022 P-030 P-035 P-039 |
| 2.6.3 | 8a0e06ee0 | 7459f5c97 | Переходы, батарея, швы, теги, ранжирование поиска и сверка до уведомлений | TakimiScanEnhancer.kt TakimiCategoryRuleEngine.kt | P-029 P-039 P-041 P-050 |

## Границы сверки

[В версии 2.0](https://github.com/ivnavi78-wq/TakimiSU/commit/11c8d897b) удалены TakimiOcrEngine и три зависимости распознавания латиницы, японского и корейского. Text Cruise оценивает расположение строк для прокрутки. Извлечения текста он не даёт. Возврат OCR требует отдельного решения о функциональности и размере APK.

[Разбор Soloplay](https://github.com/ivnavi78-wq/TakimiSU/commit/6929c7c80) дополнен [сверкой по экспорту Gemini](gemini-evidence.md). В ней разделены запросы, реализованные сценарии и оставшиеся расхождения. [Указатель после 2.6.3](history-index.md) проверяет охват истории вплоть до кандидата. Приёмку определяет реестр, а не наличие файла или упоминание функции в обсуждении.
