# TakimiSU — полезные upstream-идеи и решения о переносе

Согласовано пользователем 2026-12-09. Ветка `fix/full-audit`. Связанные документы: [AUDIT_HANDOFF.md](AUDIT_HANDOFF.md#33-обязательный-принцип-обоснованность-всего-проекта-и-реестр-upstream-идей-подтверждено-пользователем-2026-12-09), [AUDIT_SIMPLICITY.md](AUDIT_SIMPLICITY.md), [AUDIT_ROADMAP.md](AUDIT_ROADMAP.md).

## Как пользоваться

Это накопительный реестр полезных находок из Mihon, Komikku, TachiyomiSY и других релевантных проектов, а не обещание перенести всё. Добавлять даже отложенные идеи при чтении реального исходного кода. Каждая запись имеет стабильный ID, upstream SHA/путь, отличие, ожидаемую пользу, затраты и риски, приоритет и связанный рабочий пакет, условия проверки, статус. При реализации проверить актуальность, лицензию и требования атрибуции; не копировать код без проверки. Для найденных только по описаниям идей использовать статус TO_RESEARCH, не выдавать их за проверенные. Статусы: TO_RESEARCH, CANDIDATE, PLANNED, IN_PROGRESS, IMPLEMENTED_UNVERIFIED, VERIFIED, DEFERRED, REJECTED, KEEP_LOCAL. При изменении статуса записывать основания, фактические коммиты и тесты/CI. Ссылаться на существующие пакеты, не считать идею новым выполненным критерием аудита.

## Начальные находки из уже проведённых сравнений

### UP-001 — Потоковый экспорт protobuf-бэкапа
- Статус: IN_PROGRESS (порционная сериализация, не полный streaming); приоритет высокий (производительность большой библиотеки); P-006 / ARCH-01 / SIMPLE-06.
- Источники: [Mihon BackupCreator.kt](https://github.com/mihonapp/mihon/blob/f7f294511bd6ffaf67cd9bd4dec5f643888c8346/app/src/main/java/eu/kanade/tachiyomi/data/backup/create/BackupCreator.kt), [TachiyomiSY BackupCreator.kt](https://github.com/jobobby04/TachiyomiSY/blob/c66aa229944b015a28a0a8b92579be8c36178fe1/app/src/main/java/eu/kanade/tachiyomi/data/backup/create/BackupCreator.kt). Оба собирают Flow манги и пишут protobuf в gzip потоком; [Komikku](https://github.com/komikku-app/komikku/blob/fe08057440d1cab4e400e3a1919cfbe7bbbd8cbb/app/src/main/java/eu/kanade/tachiyomi/data/backup/create/BackupCreator.kt) использует целый массив байтов.
- Отличие: TakimiSU ограничивает размер и записывает/сверяет байты порциями, но формирует целый массив protobuf, но теперь сериализует граф объектов пачками. Потенциал: уменьшить peak heap и риск OOM. Не обещать численного ускорения.
- Условия: совместимость native .tachibk и portable snapshot, полный набор настроек/истории/сессий, cancellation, предел размера, эквивалентная проверка записанного файла до ротации, старые версии и реальные SAF. Сравнить синтетические 100/2000/10000 тайтлов по памяти, времени и результату восстановления. LICENSE Mihon/SY/TakimiSU — Apache 2.0; прочитаны BackupCreator/BackupDecoder, реализация самостоятельно адаптирована, не копировался upstream BackupWriter. Конкретный полный streaming ещё не выбран.
- Первый шаг: https://github.com/ivnavi78-wq/TakimiSU/compare/efffd0e7485177c99d4efe4b94dec88d26551fdb...0f73446a924e2a5a5594485e69b8866bd9416a71; суммарный буфер, ByteArray и полное декодирование остаются; два теста прошли Verify #19 attempt 2; побайтовая эквивалентность подтверждена на синтетическом наборе; измерение памяти и совместимости открыто.
- Verification Only #19 attempt 2 https://github.com/ivnavi78-wq/TakimiSU/actions/runs/48370515974, job 148544752149, checkout 97e37c3a5441bf62184e9ab1312977dbe7a9e549: all stages successful, 506 JVM PASSED, SQLite 36/36, Spotless, ledger and synthetic benchmark passed; NativeBackupBatchEncodingTest 2/2 including native wire byte equivalence and cross-batch session conflict. Spotless 1m35s, JVM Gradle 3m29s. No APK, device or heap measurements. Supersedes attempt 1 Maven 429 failure; no dependency changes. Does not include R7A blocks. Промежуточный вариант подтверждён CI, полный streaming и измерения памяти остаются открыты.

### UP-002 — Пакетное получение данных при экспорте
- Статус: VERIFIED (первый проход, CI; устройство открыто); приоритет высокий; P-006 / ARCH-01 / SIMPLE-06.
- Источники: [Mihon MangaBackupCreator.kt](https://github.com/mihonapp/mihon/blob/f7f294511bd6ffaf67cd9bd4dec5f643888c8346/app/src/main/java/eu/kanade/tachiyomi/data/backup/create/creators/MangaBackupCreator.kt), [TachiyomiSY MangaBackupCreator.kt](https://github.com/jobobby04/TachiyomiSY/blob/c66aa229944b015a28a0a8b92579be8c36178fe1/app/src/main/java/eu/kanade/tachiyomi/data/backup/create/creators/MangaBackupCreator.kt). Наблюдалась порционная обработка; в SY явно читаются главы и треки по набору ID.
- Отличие: TakimiSU теперь экспортирует основную часть данных пачками по 32 внутри транзакции. Рассмотреть ограниченные батчи глав/истории/трекеров и остальных секций, но не утверждать, что все секции уже пакетные в upstream.
- Условия: точная идентичность source/url/ID, прежние опции экспорта, порядок и содержимое записей, сессии, custom metadata вне БД, предел SQL параметров, отмена и согласованность снимка; сравнить число запросов и peak heap. Лицензия/атрибуция ещё не проверены.
- Реализация: https://github.com/ivnavi78-wq/TakimiSU/compare/8023a7040ae3cb60f5a7c9182d1b51d76545b5cc...8b79a952c6a0c21cce6a964b14752dd46937ea45. Пачки по 32, семь основных секций; старые мапперы и форматы сохранены. SQL fixtures и полный настроенный JVM/SQLDelight CI прошли в Verify #18. Merged/flat metadata, heap/transaction tradeoff, реальная совместимость остаются открыты. Не считать UP-001 реализованным.

### UP-003 — ReleaseSchedule нового поколения
- Статус: DEFERRED; приоритет средний; P-025 / SIMPLE-05.
- Источники: [Mihon FetchInterval.kt](https://github.com/mihonapp/mihon/blob/f7f294511bd6ffaf67cd9bd4dec5f643888c8346/domain/src/main/java/tachiyomi/domain/manga/interactor/FetchInterval.kt), [TachiyomiSY FetchInterval.kt](https://github.com/jobobby04/TachiyomiSY/blob/c66aa229944b015a28a0a8b92579be8c36178fe1/domain/src/main/java/tachiyomi/domain/manga/interactor/FetchInterval.kt). Используют ReleaseSchedule и различают найденный релиз/ожидание релиза.
- Отличие: TakimiSU сохраняет текущий estimator, ручные интервалы, disabled sentinel и собственное умное окно. Потенциал: более ясная модель расчёта следующей проверки; точность не измерена.
- Условия: прочитать сам ReleaseSchedule и его тесты, сравнить результаты на одинаковых фикстурах, DST/пустые и будущие даты/новые главы/ручной disable, не ломать настройки и восстановление. Не переносить целиком только ради новизны. Лицензия/атрибуция ещё не проверены.

### UP-004 — Неблокирующее управление WorkManager
- Статус: CANDIDATE; приоритет средний; P-025 / SIMPLE-05 / P-043.
- Источники: [Mihon LibraryUpdateWorker.kt](https://github.com/mihonapp/mihon/blob/f7f294511bd6ffaf67cd9bd4dec5f643888c8346/app/src/main/java/eu/kanade/tachiyomi/data/library/LibraryUpdateWorker.kt), [Komikku LibraryUpdateJob.kt](https://github.com/komikku-app/komikku/blob/fe08057440d1cab4e400e3a1919cfbe7bbbd8cbb/app/src/main/java/eu/kanade/tachiyomi/data/library/LibraryUpdateJob.kt), [TachiyomiSY LibraryUpdateWorker.kt](https://github.com/jobobby04/TachiyomiSY/blob/c66aa229944b015a28a0a8b92579be8c36178fe1/app/src/main/java/eu/kanade/tachiyomi/data/library/LibraryUpdateWorker.kt).
- Отличие: у Mihon startNow suspend, Komikku/SY сохраняют цепочку sync-before-update. TakimiSU всё ещё имеет блокирующий startNow; часть запросов в worker/reconciliation уже переведена на await.
- Условия: карта всех вызывающих мест, сохранение уникальных имён и sync chain, UI feedback, pending/running/stop, upgrade/restart, Android 16/17. Проверить, что перенос действительно убирает блокировку и не плодит обёртки. Лицензия/атрибуция ещё не проверены.

### UP-005 — Прямое определение скачанной главы в читалке
- Статус: KEEP_LOCAL; P-027 / SIMPLE-03. Реализовано ранее в TakimiSU; не новый перенос и не основание для увеличения индекса.
- Источники: [Mihon ChapterLoader.kt](https://github.com/mihonapp/mihon/blob/f7f294511bd6ffaf67cd9bd4dec5f643888c8346/app/src/main/java/eu/kanade/tachiyomi/ui/reader/loader/ChapterLoader.kt), [TachiyomiSY ChapterLoader.kt](https://github.com/jobobby04/TachiyomiSY/blob/c66aa229944b015a28a0a8b92579be8c36178fe1/app/src/main/java/eu/kanade/tachiyomi/ui/reader/loader/ChapterLoader.kt); основной путь использует дисковый lookup.
- Решение: сохранить уже реализованный actual-file lookup; не требовать совпадения stale cache и диска. Реальные SAF/reader/rename сценарии остаются открытыми; см. SIMPLE-03.

### UP-006 — Упрощение переименования и восстановления очереди
- Статус: KEEP_LOCAL для non-destructive restore, DEFERRED для дальнейшей ревизии rename; P-027 / SIMPLE-01/02/03.
- Источники: закреплённые DownloadStore.kt, SyncChaptersWithSource.kt всех трёх форков в [AUDIT_SIMPLICITY.md](AUDIT_SIMPLICITY.md#первое-сравнение-исходников-2026-12-09).
- Решение: прямой upstream rename проще, но не доказывает атомарность DB/SAF; очистка очереди перед восстановлением имеет окно потери. Не копировать эти варианты автоматически. Искать проще реализуемую совместимую альтернативу для pending rename при подтверждении пользы и сценариев отказа.

## Дальнейшее исследование

Приоритетно продолжить UP-001/002, затем по необходимости UP-003/004. По мере полного аудита расширять реестр на читалку, сеть, архитектуру, UI/UX, функции библиотеки, статистику, источники, загрузки и Android API. Другие форки (Yokai, TachiyomiJ2K, Neko, Kotatsu и т.д.) пока кандидаты на изучение, не считать их проверенными. Не добавлять пункт только ради количества.

### R7A comparison note (2026-12-09)

https://github.com/ivnavi78-wq/TakimiSU/compare/97e37c3a5441bf62184e9ab1312977dbe7a9e549...7873eed7f202a9ea9da41e6fd42cecf907215a8e: compared pinned ContextExtensions, DisplayExtensions, NotificationExtensions, NetworkExtensions in Mihon/Komikku/TachiyomiSY. All keep earlier Android compatibility paths; TakimiSU minSdk 36 permits local removal. No new transfer candidate from this comparison. UP-001 awaiting same-SHA Verify #19 retry after Maven 429; do not mark verified.


### R7A installer and WebView comparison (2026-12-09)

https://github.com/ivnavi78-wq/TakimiSU/compare/ab89fbc57b8b66e7f0054a86c6245683c197f94e...9bab9e7fea4a95e0828492ad714d0f4888b63fec: all three inspected pinned upstream installers setSize after createSession; local correction sets size before creating session. PackageInstaller API31 and WebView API34 fallbacks retained upstream, unnecessary at our minSdk 36. Keep actual user confirmation and FGS dataSync path. No new transfer candidate; local improvement only.

### UP-007 — Прямой поиск заголовков групп настроек
- Статус: CANDIDATE; приоритет средний; P-051 / SIMPLE-07.
- Источники: [Mihon SettingsSearchScreen.kt](https://github.com/mihonapp/mihon/blob/f7f294511bd6ffaf67cd9bd4dec5f643888c8346/app/src/main/java/eu/kanade/presentation/more/settings/screen/SettingsSearchScreen.kt), [SY SettingsSearchScreen.kt](https://github.com/jobobby04/TachiyomiSY/blob/c66aa229944b015a28a0a8b92579be8c36178fe1/app/src/main/java/eu/kanade/presentation/more/settings/screen/SettingsSearchScreen.kt). Searchable group headings and index-keyed snapshotFlow; still first 10. Komikku retains query-only produceState.
- Отличие: локальный первый блок https://github.com/ivnavi78-wq/TakimiSU/compare/95177688950c351bc1e7883171d41b5f8c8ba955...49b26aa240754f62756f719798e8a1bdb0dca768 ранжирует текущие результаты и добавляет shortcuts TakimiSU; название группы участвует в поиске через breadcrumbs, но прямой переход к заголовку группы ещё отсутствует.
- Польза: поиск по задаче и переход к группе вместо длинного списка отдельных пунктов. Риски: стабильность идентификаторов, дубли названий, disabled groups, точный scroll index и two-pane back behavior. Сначала определить stable key/route и UI fixture, не переносить весь upstream navigation или дополнительный coroutine слой без необходимости. Apache 2.0 уже проверена для Mihon/SY; конкретный перенос/атрибуция при реализации.

### SIMPLE-07 local title engine consolidation

https://github.com/ivnavi78-wq/TakimiSU/compare/9ee328d8755b29aea2e27c029af6e49e2b4ed632...c283416f045b434cfcb54ff46b3657038bedc950: one shared algorithm, app compatibility facade retained because full branch consumer enumeration unavailable. No upstream transplant in this block. UP-007 remains CANDIDATE; direct group target and precise setting links still open. Verify #20 green for R7A; new title/UI code requires #21.
