# TakimiSU — открытые задачи аудита

Цель: сохранить весь функционал v1.0–v2.6.3 и унаследованное поведение Komikku, данные, настройки и совместимость бэкапов. Работа только в fix/full-audit. Все предыдущие 24 исправления требуют проверки сборкой и тестами. Коммит не означает закрытие задачи.

## P0 — сохранность данных
- [ ] Проверить предыдущие патчи на компиляцию, регрессии, импорты и типы.
- [ ] Бэкапы: создание/восстановление, переносимые снимки, отмена и отказ БД; не удалять снимок при неудаче; совместимость старых форматов.
- [ ] Мосты: атомарная запись, ошибки диска и состояние памяти, обратный индекс, конкурентная сверка, подтверждение БД перед закрытием, замена донора.
- [ ] Миграция и дубли: перенос всех метаданных, категорий, заметок, оценок, закладок, пресетов, скоростей, переводчиков, марафона, заморозки, трекеров, истории, прогресса. Не выдавать ложный успех; сохранить оригинал при отказе; повторный запуск без дублей истории.
- [ ] Миграция на донора, объединение двух активных мостов без потерь; снять временное ограничение после безопасной реализации; отсутствующие главы и закладки.
- [ ] Статистика: активные и закрытые доноры, история после миграции, без двойного учёта, длительность, streak и тепловая карта.
- [ ] Все JSON-хранилища: атомарность, повреждение, ошибки ввода-вывода, потокобезопасность; очередь марафона и мосты не должны сообщать об успешном сохранении при отказе диска.
- [ ] Автокатегории, ручные блокировки, живые полки, нормализация жанров, восстановление категорий заморозки.

## P1 — обновление и сеть
- [ ] LibraryUpdateJob и TakimiUpdateAccelerator: отмена, параллелизм, таймауты, повторы, backoff, circuit breaker, отсутствие сети, остановка и перезапуск.
- [ ] Классификация 404/410, смены URL, удалённого источника, пустых глав, 401/403, 429/Retry-After, Cloudflare, авторизации и таймаутов; не мигрировать при временном сбое.
- [ ] Экран ошибок, повторное обновление, массовая починка: не скрывать неудачи, проверять результат, синхронизировать журнал и радар, сохранить ручное подтверждение.
- [ ] Радар: TTL, кэш, конкурентные сканы, отмена, приоритеты, языковые фильтры, здоровье источников, ошибки записи.
- [ ] Предиктор: конкурентное обновление и инвалидирование, атомарность кэша, умное окно и заморозка, проверка дат.
- [ ] Умная загрузка: активные доноры, ручные vs автоматические загрузки, очистка только подтверждённых авто-загрузок, Wi-Fi/заряд во время выполнения, повторные запуски.

## P2 — читалка и производительность
- [ ] Монотонный таймер истории ReaderViewModel и гонки lifecycle; не менять календарные даты.
- [ ] Автопрокрутка, таймер сна, ETA, анализ текста: отмена, параллелизм, CPU/IO, кэш, переключение глав и тайтлов.
- [ ] GPU/улучшение сканов: память, Bitmap lifecycle, обработка сбоев, кэш и отмена.
- [ ] Марафон: переходы, сохранение очереди, взаимодействие с мостами и миграцией.
- [ ] Утечки памяти, лишние сетевые запросы, энергопотребление, фоновые задачи, конкурентные операции.

## Финальная проверка
- [ ] Сверить функционал с исходным кодом, версиями и экспортом переписки Gemini (не считать экспорт полностью изученным без проверки).
- [ ] Повторный аудит всех коммитов, автоматические регрессионные тесты.
- [ ] Gradle compile/test/lint, CI и сборка APK, проверка подписи.
- [ ] Проверка на Android: обновление поверх старой версии, резервное копирование/восстановление, сценарии радара/мостов/миграции/ошибок и остальных функций.
- [ ] Отчёт об оставшихся рисках; не объявлять всё исправленным без подтверждения.

Обновлять этот реестр при каждом новом выявленном риске. Не закрывать пункты без доказательств.

## Дополнительные сценарии первичного аудита (коммиты 25–29)
- [ ] URL серии изменился: поиск нового URL на том же sourceId, исключение старого URL, перенос на другую запись mangaId, проверка главы/истории/загрузок/моста; альтернативный источник только при отсутствии подходящего результата.
- [ ] Проверить приоритет явной ошибки смены URL над неоднозначными сетевыми сообщениями; тестировать русские и английские варианты.
- [ ] Проверить RadarSourceHealth: таймауты против отмены родительской задачи, поздний успешный ответ, истечение cooldown, ручная разблокировка, повреждённый JSON, восстановление после перезапуска.
- [ ] Проверить общий Mutex ручного/периодического LibraryUpdateJob, отмену до и после захвата, освобождение при ошибке, WorkManager backoff, повторную постановку после остановки.
- [ ] Не повторять целиком updateMangaFromRemote вслепую: операция записывает БД и может завершиться частично. Найти безопасную границу повторов только сетевой стадии; проверить отсутствие потери уведомлений, скачиваний и сверки мостов.
- [ ] Проверить, что пропуск предохранителем не затирает исходную полезную ошибку тайтла; согласовать журнал ошибок, повторные попытки и cooldown радара.

## Text Cruise: подтверждённый пользователем дефект последнего master
- [ ] Воспроизвести неработающее замедление на реальных страницах манхвы и манги, проверить загрузку настройки, получение профиля, соответствие координат viewport/изображения (включая обрезку промежутков и границ), готовность страницы, пороги и задержку реакции. Не считать настройку порогов достаточным исправлением.
- [ ] Проверить активацию перед текстовым блоком, плавное снижение скорости, удержание до окончания текста, возврат к выбранной базовой скорости; исключить ложное срабатывание на рисунках, SFX и водяных знаках. Проверить три уровня чувствительности.
- [ ] Проверить единую панель скорости и паузы, отображение фактической скорости и маркера Т, запуск/возобновление/остановку, кнопки громкости, слоты скорости, таймер и ETA без дублирования. Проверить доступность управления и отсутствие регрессий жестов.
- [ ] Проверить инвалидирование профилей при изменении обрезки/фильтров, ограничение очереди анализа, отмену при закрытии читалки, параллельный анализ из WebtoonPageHolder и ensureAnalyzedAsync, память и FPS.
- [ ] Проверить коммиты fc31bec, ba2cb60, cb3016b, 7961291 сборкой и реальными изображениями.

## SourceRateLimiter и загрузчики страниц
- [ ] В исходном архиве вызовы SourceRateLimiter.withPermit/onResponseCode обнаружены только в HttpPageLoader. Проверить актуальную ветку и интегрировать безопасные сетевые границы радара, обновления библиотеки и загрузчика глав; не блокировать локальные операции БД и не захватывать разрешение рекурсивно.
- [ ] Проверить реальный приоритет READER/USER_ACTION/BACKGROUND, ограничение голодания фоновых задач, конкуренцию ожидающих запросов, отмену, reset/resetAll, очистку неиспользуемых buckets.
- [ ] HTTP 429: Retry-After, распознавание HTTP-кода, согласование с RadarSourceHealth и Circuit Breaker; не считать попадание в локальный кэш успешным HTTP-ответом.
- [ ] Проверить коммиты 3312633, 74f8254, f74d705, 509185e, f37455a: компиляция, lifecycle, счётчик истории, изменение размера DiskLruCache, отмена загрузчика, приоритет ручного retry, гонки вытеснения кэша.

## Архивы и фильтрация рекламных страниц
- [ ] Проверить коммиты e27a0b8, 9ec5d15, cc0377c, ba7a545: все режимы архивов, одинаковые имена файлов, естественная сортировка, EPUB, неверный пароль, закрытие PFD, mmap и потоков, гонки закрытия и чтения; проверить отмену загрузки главы и повторную загрузку.
- [ ] Проверить 73251ef: dHash длинных и обычных изображений, ложные совпадения, область действия edgeOnly/scanlator, неизвестные метаданные, сохранение и восстановление старых хешей. При повреждённом файле не сообщать об успешном сохранении изменений; проверить отказ диска и согласованность памяти.
- [ ] Проверить удержание замыканий recentPageStreams после закрытия читалки, устаревание хешей при смене страниц источником, освобождение ссылок на архивы и загрузчики, взаимодействие фильтра баннеров с Text Cruise и прогрессом чтения.
- [ ] Проверить удаление отдельных правил с одинаковым хешем и различной областью действия, импорт/экспорт и совместимость резервных копий.

## Исходная база для сравнения (не эталон качества)
- [ ] Сравнивать TakimiSU с исходным Komikku (komikku-app/komikku), а не с Mihon. Определить соответствующую базовую ревизию Komikku и отделить унаследованные особенности от изменений TakimiSU. Сохранить функциональность TakimiSU 1.0–2.6.3 и проверить совместимость пользовательских данных.
- [ ] Komikku — база для определения унаследованного функционала, но не эталон корректности. Проверять ошибки и архитектуру независимо от upstream; при необходимости прослеживать происхождение через историю Komikku, промежуточных форков, Mihon и Tachiyomi. Не переносить заведомо ошибочное поведение ради совпадения с upstream. Сохранять пользовательские функции и данные, исправляя дефекты независимо от их происхождения.

## P0/P1 — Единая обработка названий и идентичность произведений
- [ ] Проверить LibraryScreenModel: обычный и Takimi smart search, операторы запросов, оригинальные/пользовательские/альтернативные названия, пробелы, пунктуацию, Unicode, ё/е, частичные слова, раскладки, сохранение поиска по метаданным и заметкам.
- [ ] Проверить TakimiLibraryAudit: ложные дубли, пропущенные дубли, скобки, подзаголовки, номера частей/сезонов, языки, ремейки, спин-оффы; не объединять по одному слабому совпадению.
- [ ] Проверить BaseSmartSearchEngine и обычную/массовую миграцию, SmartLibrarySearchEngine, QuerySanitizer, SmartSearchMerge и ручной выбор: каждый кандидат оценивается, даже если он один (первичное исправление 2a5fd3f, тесты ожидаются). Проверить низкий порог 0.4, смешанные алфавиты, потерю значимых частей названия, неоднозначные результаты, альтернативные запросы и отмену.
- [ ] Проверить SourceRadar: titleMatchScore, titlesMatch, extractAltTitlesPublic, нормализацию, извлечение альтернатив из описаний, совпадение при ремонте URL внутри того же источника, подбор донора моста, автоматическую миграцию; исключить опасные совпадения с продолжениями, новеллами, ремейками и спин-оффами.
- [ ] Общая Unicode-нормализация и набор вариантов названия; отдельные политики для широкого поиска, предложения дублей и строгой идентификации перед миграцией/мостом. Слабые совпадения только как предложения для ручной проверки. Не считать транслитерацию переводом.
- [ ] Проверять метаданные, тип произведения, номера частей, авторов и согласованность глав при наличии надёжных данных; не использовать совпадение числа глав как самостоятельное доказательство идентичности.
- [ ] Регрессионные тесты: точное совпадение, локализованные/оригинальные названия, ё/е, Unicode fullwidth, японский/китайский/корейский, смешанные алфавиты, короткие названия, цифры/римские числа, одинаковый префикс у разных произведений, альтернативные названия, одинаковый URL, смена URL, единственный нерелевантный кандидат. Проверить производительность большой библиотеки.
- [ ] Сверить с Gemini, версиями TakimiSU 1.0–2.6.3 и исходной ревизией Komikku; сохранять функциональность, не наследовать ошибки.

### Обязательный регрессионный случай из Gemini: The King of Soloplay
- [ ] В экспорте Gemini (МоиДействия.html, обсуждение v2.3) зафиксирован пропуск пары The King of Soloplay / Emperor of Solo Play радаром и поиском дублей. Корейское название: 솔플의 제왕. Проверить на реальных карточках и исходных описаниях, не считать обещание Gemini подтверждением исправления.
- [ ] Отдельно проверить массовый поиск дублей Настройки → TakimiSU → Поиск дублей в библиотеке (TakimiV21Coordinator.findLibraryDuplicates → TakimiLibraryAudit.findPotentialDuplicates), включая дубли внутри одного источника, альтернативные названия, короткие CJK-названия, dHash, авторов, исключённые пары и инвалидирование кэша.
- [ ] Отдельно проверить предупреждение при добавлении из источника/карточки/истории/массовом добавлении (GetDuplicateLibraryManga, MangaRepositoryImpl, mangas.sq, DuplicateMangaDialog). В исходном архиве это независимый парсер extractAltTitles; проверить повторный SQL-поиск по совпавшему названию, ложные результаты, ошибки БД, трекеры, chapter counts и карточки без загруженного описания.
- [ ] Общий регрессионный набор для поиска библиотеки, обоих механизмов дублей, обычной/массовой миграции, радара/мостов: Soloplay vs Solo Play (слитное/раздельное), King vs Emperor только при подтверждённой связи альтернативных названий, корейское название из 6 букв без пробелов, Unicode, разные обложки и авторы, отсутствие альтернативных названий, одинаковые обложки у разных произведений. Не делать жёсткий словарь конкретной манхвы или глобальную замену King→Emperor.
- [ ] Проверить возможность уточнения метаданных кандидата при слабом совпадении с ограниченным числом запросов, кэшем и отменой; внешние каталоги (AniList/Shikimori) рассматривать как дополнительный сигнал, не обязательную зависимость и не доказательство идентичности сами по себе.


## Approved demand-driven radar / bridge / migration policy

- [ ] Ordinary automatic radar searches only when at most one unread chapter remains, a genuine missing chapter range needs filling, or a source failure requires repair. Fully read completed works without gaps need no speculative scan.
- [ ] Preserve explicit manual and batch searches, existing settings and backup compatibility. A manual search must still obey server cooldowns.
- [ ] Prefer valid cached results and known donor URLs, then prioritized sources; stop when the current reading/gap task is satisfied. Verify actual chapter coverage, not just maximum number or count.
- [ ] Prefer a chapter bridge over migration for temporary chapter lead or missing chapters. Preserve exact read state and return to the primary source only after verified reconciliation of all outstanding gaps and progress.
- [ ] Automatic migration only when enabled and primary source is confirmed persistently unusable; try same-source URL repair first. Transient network, auth, Cloudflare and rate-limit errors are not grounds for automatic migration. Require unambiguous identity, compatible chapter mapping and verified data preservation before replacement.
- [ ] Library updates and radar network work must not overlap. Give library updates priority at safe cancellation/checkpoint boundaries; preserve pending scans and auto-after-update setting. Consider a configurable post-update quiet period (proposed 60 seconds).
- [ ] Coordinate network limits across radar, library updates, migration, recommendations, bridge and downloads; respect Retry-After, shared host cooldowns, foreground reading priority, request coalescing and bounded retries. Do not guarantee immunity from source bans.
- [ ] Regression tests: unread > 1, final unread, exhausted chapters, finished work with/without gaps, known donor, same-max different coverage, temporary failure, permanent failure, update starts during radar, cancellation, manual cooldown, migration rollback. Verify Android build and cross-module call sites before declaring complete.



## Migration checkpoint — commits 150–176 (2026-12-08)

- [x] Dev update channel and mandatory domain test stage implemented (150–154). GitHub Actions run 47990819410 succeeded, including domain regression stage, APK signature check and publication. Device update across two published dev builds remains unverified.
- [ ] 155–157: ChapterMigrationPlan integrated into migration, tests added for gaps, seasons, complete splits and page alignment. New tests not yet executed in CI.
- [ ] 158–159: verified page bookmark copy, favorite persistence checks and delayed download cleanup. Unmapped page positions remain with original rows; verify accessibility and backup behavior.
- [ ] 160–163: bridge ownership conflict prevention and verified promotion into donor. Test copy/replace, conflicting bridges, historic donor records, pending portable reads and cancellation. Verify all primary progress can be preserved before promotion.
- [ ] 164–166: categories union, preserve existing tracker bindings, notes and cover; migration mutex, history persistence check, destination-first staging and original metadata retention. History SQL upsert adds duration; copied source duration still remains in original history, so global totals can double count. Need atomic/idempotent history policy and retry-safe notes.
- [ ] 167–171: checked writes for marathon queue, category rules, scanlator pins and library audit; audit AtomicFile and migration checks. Verify freeze/restore callers and persistence errors.
- [ ] 172–176: checked synchronous preferences for notes, ratings, pinning, radar queries, scan presets and per-title scroll speeds. Verify corrupt JSON, preference implementation, write failures, imports, existing target conflicts and Android compilation.
- [ ] Migration result must be explicit: single and batch UI currently hide failures; inspect automatic migration and duplicate merge call sites before changing contract.
- [ ] Journal incomplete migration stages with stable source/URL identity. Preserve originals on interruption, never automatically delete downloads during recovery, do not replay ambiguous operations. Test crash between destination staging, metadata, bridge transfer and original removal.
- [ ] Source Radar next after migration checkpoint build. Review structured bridge coverage, donor changes, portable backup read records, local chapter gaps and shared network scheduling.
- [ ] Full Android compile and tests for commits 155 onward, then device scenarios; no checkmarks for unverified correctness.

### Migration journal checkpoint (177–180)
- [ ] 177 f2d2e6f: atomic local migration journal, identity and overlap guards. Test malformed journals, interrupted writes and overlapping IDs.
- [ ] 178 c5adf39: integrate stage transitions with migration. Test failures before and after every checkpoint; ordinary failures still need explicit result handling.
- [ ] 179 7452646: conservative recovery retains destination and restores original favorite where appropriate, no automatic network replay or download cleanup. Verify moved bridge ownership, repeated notes/history and mismatched identity handling; this is not a complete rollback.
- [ ] 180 f3e416f: startup recovery on IO dispatcher and shared migration lock. Verify DB/schema migration and sync ordering; recovery errors must not be silently interpreted as successful migration.
- [ ] Ensure successful copy/replace and failed single/batch/automatic migration are distinguishable at every caller. Validate all updated source files in CI before closing these items.

### Migration result checkpoint (181–184)
- [ ] 181 a15b480: propagate migration precondition failures and exceptions; preserve cancellation. Audit all callers, including automatic repair and duplicate merge; no success on failure.
- [ ] 182 8cd101c: single migration dialog stays open on failure, shows error, only completes on success. Verify repeated taps and localization.
- [ ] 183 f08e86d / 184 7ed80fa: batch retains failed/skipped entries, removes successful entries, reports failures, navigates using verified target ID. Verify cancellation, retries, single-item navigation, concurrent manual actions and localization.
- [ ] Run domain regression tests and Android compilation on updated branch. TakimiSU Build is workflow_dispatch-only; current connector has no dispatch action. Do not mark tests passed without actual CI results.

### Migration and duplicate merge checkpoint (2026-12-08)
- [ ] 9a1d17f: checkpoint CI push trigger limited to workflow-file changes on fix/full-audit; publication remains manual-only. No confirmed run for this commit; user requested deferring builds until substantial changes accumulate.
- [ ] 1e14074: duplicate merge stages metadata before removing original, eliminates max-read inference; verify read/bookmark transfer and failure paths.
- [ ] e717168: refresh manga state under migration lock, avoid repeated note concatenation. Verify retry and concurrent changes.
- [ ] d224cc3: duplicate merge uses ChapterMigrationPlan, exact history evidence and page alignment. Verify split chapters, seasons, unknown numbering, bridge read coverage and unmatched progress. Bridge read progress is no longer inferred from a bare chapter number; verify reconciliation preserves it.
- [ ] 05053f6 / 0f7bf81: shared migration/recovery/duplicate merge mutex. Verify lock ordering, cancellation, and absence of nested acquisition.
- [ ] ed9cd79 / 18cbbcd: reject invalid or overlapping journals and block duplicate merge if journal unavailable or overlapping. Verify malformed JSON, stale checkpoints, startup ordering, and recovery.
- [ ] cf3c42f / a3731bf: preserve missing tracker bindings and verify custom cover copy in duplicate merge. Verify conflicts and actual persisted cover contents.
- [ ] f2f0fbf / e1e318c: preserve earlier destination library date, verify selected metadata and custom cover in migration before original removal. Verify repository mappings and existing destination settings.
- [ ] Remaining P0: journal duplicate merge stages; prevent source removal when unmatched meaningful chapter state or bridge state would become inaccessible; ensure bridge donor ownership and reconciliation are correct; history duration accounting remains unresolved (source rows retained, copied duration may double count); inspect automatic repair call sites, failure UI/localization and concurrent reader updates. Do not treat retained source records as proof that progress is accessible.
- [ ] Next: Source Radar structured coverage, repair identity, demand-driven scan policy and shared network scheduling after P0 risks are addressed. Full Android compile/domain tests and device validation are deferred, not passed.

### Progress preservation and duplicate journal checkpoint
- [ ] c31e508 / 325b61f / 925ccf3: check logical read/bookmark coverage and physical page alignment before removing original. Replacement with selected chapter migration or duplicate merge refuses uncovered progress; copy remains available. Validate whole/split coverage and cross-source partial offsets. Deliberate conservative refusal may require user-facing explanation or bridge fallback.
- [ ] c549b99 / 9ead7ca / 58ab8d8: strict page bookmark coverage on replacement/merge, preserve conflicting labels and originals. Verify same-source URL/translation matches and cross-source rejection.
- [ ] adc030d: regression cases for unmatched progress, incomplete split and partial offsets; tests added, not executed.
- [ ] e7faed0 / 07e7671 / 3fd319b: local duplicate merge uses shared journal checkpoints, bridge ownership preflight and shared-lock recovery on retry. Verify crashes at all boundaries and restoration of moved bridge ownership; recovery retains source/destination but is not transactional rollback.
- [ ] Remaining P0: duration accounting (copied history may inflate global totals), bridge ownership recovery and concurrent reader changes, meaningful progress when chapter migration flag is disabled, user-visible failure/localization, automatic repair policy. Then Source Radar demand-driven scanning and update coordination.
- [ ] Build and test deferred by user. No Android compilation or regression execution confirmed for this checkpoint.

## Cross-fork and inherited architecture audit (required before stable release)

- [ ] Identify exact Komikku baseline and trace relevant inherited implementation through Mihon, Tachiyomi and intermediate forks using Git history; do not assume old code is unchanged or defective solely because of age.
- [ ] Compare relevant implementations in Komikku, Mihon, TachiyomiSY, Yokai and Kotatsu (independent architecture reference), verifying repository identity, revision, license and feature compatibility. Record upstream evidence, measured trade-offs and decisions to keep, adapt or reject; no blind cherry-picks.
- [ ] Map app/domain/data/core/source boundaries, dependency direction, DI initialization and lifetimes, module cycles, duplicated services, global mutable state and ownership of shared resources.
- [ ] Audit coroutine scopes, structured concurrency, dispatcher usage, cancellation propagation, lifecycle, locks and lock ordering, WorkManager scheduling, process death and recovery; verify reader, radar, library update, bridge, migration and downloads together.
- [ ] Audit database transactions, SQLDelight queries/indexes, schema migrations, cache consistency, atomic preference/file writes, backup/restore compatibility and concurrent writes; identify N+1 queries and blocking I/O.
- [ ] Audit networking boundaries, shared rate limits, retries, request deduplication, extension isolation, authentication and security, foreground/background priority and offline behavior.
- [ ] Profile startup, large library (user scenario: 1813 titles, four sources), update duration, memory/GC, CPU, battery, reader FPS and download throughput; establish reproducible baseline and compare before/after. Do not claim performance improvements without measurement.
- [ ] Check Android lifecycle and API compatibility, deprecated APIs and dependencies, error reporting, testability and architecture regressions. Separate proven defects from optional modernization.
- [ ] Prioritize P0 data integrity and P1 stability/performance over broad refactors; preserve all TakimiSU features, old backups, existing settings, database migrations and extension compatibility. Work on fix/full-audit only, use incremental changes and regression tests.
- [ ] Produce architecture findings with file references, severity, rationale, alternatives and acceptance tests. Include this cross-fork and architecture scope in overall audit progress; no completion claim without verification.

### History and interrupted bridge recovery checkpoint
- [ ] 98b5496 / 3589332 / 1f8f304 / 61db941: dedicated transactional history timestamp copy, preserving source duration and destination duration; ordinary session upsert unchanged. Verify SQLDelight generated signatures, repository implementations and cancellation.
- [ ] 5a82b6a / 2426b02: migration and duplicate merge copy only latest read timestamps; no additional accumulated duration on destination. Existing historical double counts are not repaired; per-title totals and streak behavior still need review.
- [ ] e2935a7 / 69c50d2 / 744179a: journal original bridge snapshot and recheck source chapter state before removal. Verify older journal compatibility, concurrent reader and bridge mutations; snapshot checks are not a database transaction.
- [ ] Bridge recovery: restore original journaled donor ownership and union recorded reads when safe, reject unrelated/conflicting ownership, retain journal on failure. Verify interruption before/after move, donor promotion, reconciliation, process death, and old journals without snapshot. No complete rollback guarantee.
- [ ] Next P0: validate bridge graph invariants and donor identity, check progress with CHAPTER flag disabled, cancellation/automatic repair and history statistics. Then demand-driven Source Radar and network coordination.
- [ ] Build and tests remain deferred; no compilation or regression result confirmed.

### Bridge ownership and restore integrity checkpoint
- [ ] 0ba6434 / 9fefd52: enforce unique donor ownership and reject self-links, chains, cycles and same-ID donor identity changes on registration/writes.
- [ ] cc9b833 / 195fbdc: replacement without CHAPTER transfer refuses meaningful read/bookmark/page state and rechecks before removal; validate source donor identity before migrating its bridge.
- [ ] cb157b4: fail closed on invalid persisted bridge graphs, retain original file and consider interrupted AtomicFile .new state. Existing conflicting legacy graphs require a recovery/repair UI; do not silently delete them.
- [ ] f7f66d3 / 644d8fe: registration returns checked persistence result; coordinator refuses donor opening on registration failure. Verify all call sites and existing functionality.
- [ ] d691928 / 5d1a9ae: import validates conflicts and merges compatible read records instead of overwriting; portable and legacy backup restore reports partial bridge failures. Verify legacy raw-ID import identity, portable restore and user-visible recovery; partial restore is not transactional rollback.
- [ ] Next: automatic repair policy, retry/cancellation handling, Source Radar demand-driven scheduling and shared library-update exclusion. Remaining P0: concurrent reader writes, old history double counts, bridge conflict recovery and regression verification.
- [ ] Android compilation and regression tests deferred; no new test results confirmed.

### Source Radar demand-driven checkpoint
- [ ] bcf5d2b: suppress ambiguous season-number gaps; structured seasonal coverage remains to be implemented.
- [ ] 959e04a: explicit manual search does not remove automatic exclusion.
- [ ] 248b17d: same-source repair prioritized before remembered donor.
- [ ] 755bf38: fallback from unsuccessful remembered/known donor lookup to ordinary source search.
- [ ] 8547cb8: do not cache a negative from incomplete scans or invalid short queries. Verify TTL, source eligibility and chapter snapshot invalidation.
- [ ] Automatic batch no longer filters out all titles with >1 unread or fresh cache before checking gaps/errors; central scan gate decides. Measure local DB cost for 1813 titles, preserve network pacing and distinguish explicit batch from automatic invocation.
- [ ] Serialize batch start/stop and atomically update status map; propagate reader screen cancellation. Test lifecycle, cancellation and overlapping scans.
- [ ] Existing implementation already has known-donor preference, library network gate and quiet period; verify rather than duplicate. Still required: automatic migration call-site inventory, persistent failure confirmation, repair identity/coverage, cache atomicity and per-title scan coalescing, chapter-level gaps, source priority and network scheduling integration.
- [ ] No build or test execution confirmed; branch only.

### Source Radar cache and concurrency checkpoint
- [ ] e84eaf6 / fb871b6: AtomicFile cache writes and recovery reads, retain legacy preference until successful atomic migration, explicit write result. Test disk full, corrupt JSON, interrupted migration, cache reset, and preference persistence.
- [ ] 2e1c2d9 / 00ae384: publish only successful/pruned cache snapshots; reject future-dated TTL entries, preserve gap coverage when promoting alternative. Verify UI status on write failure and TTL expiration while screen remains open.
- [ ] e669fb6: cache snapshot fingerprint includes source/URL, title metadata, chapter IDs/names/URLs/numbers/read state and search preferences; legacy entries remain readable for UI but must be revalidated before automatic reuse. Measure hashing/DB cost with large libraries.
- [ ] fea08ce: bounded striped coroutine locks serialize overlapping per-title scans; automatic waiters reuse fresh cache, force scans may still repeat. Verify hash collision latency, manual priority, cancellation and repair search interaction.
- [ ] 68f7102 / 9350936: validate live identity and invalidate in-flight scans upon cache/exclusion changes. Global epoch is intentionally conservative and may invalidate unrelated scans; consider per-title generation and source-policy revision if profiling warrants. Verify stale result is not returned if invalidation races final publication.
- [ ] 28062fc: pace successive automatic network batches without delaying DB-only candidate checks. Verify source cooldown, host limits and library update gate.
- [ ] Next: locate actual automatic migration entry points, verify persistent failure evidence and distinguish manual repair from automatic replacement; structured chapter coverage and network gate integration. Cache corrupt-file policy, source availability changes, and real coalescing of forced scans remain open.
- [ ] Compilation, tests and profiling deferred; no verified runtime results for this checkpoint.

### Radar migration and donor repair checkpoint
- [ ] 3acdf25 / 6db2904 / f42f26b: user-confirmed radar migration rejects expired/mismatched/self candidates, uses all preservation flags except deletion of downloads, and retains alternative gap coverage. Verify localization and override semantics.
- [ ] 00084b7 / e989f25: reject stale bridge links and donor row identity changes before opening or replacing; remaining race between snapshot validation and registration requires compare-and-set.
- [ ] Live replacement identity validation fetches current details, checks URL, edition, title score and creator conflicts before confirmed radar migration. Test source-specific redirects and translated titles; no assumption of perfect identity detection.
- [ ] Automatic donor repair requires two matching permanent failure observations separated by at least 60 seconds within 24h; temporary failures and empty chapters are not sufficient. Evidence is deliberately in-memory, forgotten on restart. Test recovery, cancellation and manual bridge alternatives.
- [ ] Inspection found radar "Автомиграция" button requires manual confirmation, while automatic donor repair is separate; no unattended primary library replacement found in inspected library worker, reader and manga screen paths. Complete call-site inventory before introducing or enabling any unattended migration; do not invent a setting or claim full implementation.
- [ ] Next: structured chapter gap coverage and donor replacement compatibility; check batch repair identity and shared network scheduling, per-source failure evidence and UI. Audit original Gemini requirements for auto-migration separately.
- [ ] Build and tests deferred; no runtime validation yet.

### Structured radar coverage and batch repair checkpoint
- [ ] 61f03db / 77f30e1 / b6fa690 / dc90f28: use ChapterIdentity/ChapterCoverage for actual unscoped whole chapter numbers, infer local gaps from identities and count only consecutive remote chapters after a shared boundary. Do not equate maximum chapter number or release count with available continuation.
- [ ] c7a51a6: conservative numeric fallback suppresses gap/ahead claims for split or unknown chapter identities; explicit season/volume scope also suppressed. This is not full structured radar support: implement scoped and split coverage with translation provenance and UI/backup compatibility, and recover legitimate fractional continuation without guessing.
- [ ] 2dc4348 / 0f9a857: atomic expected-link check during donor replacement, validate shared chapter boundary and immediate next whole chapter before automatic repair. Verify missing donor, existing gaps, chapter 0, fractional and seasonal editions, legacy cursors and concurrent read recording. Conservative refusal can require manual alternative selection.
- [ ] 78d2171: batch repair revalidates live candidate identity and requests all preservation flags excluding downloaded-file deletion. Verify partial failures, review warnings and identity changes.
- [ ] 9b03d21: regression cases added for contiguous continuation, duplicate numbers, extras, parts and season/volume scopes; not executed.
- [ ] Next: shared network access for repair/bridge refresh, library-update priority and cooldown interactions, structured season/part/fraction coverage, candidate ranking by requested gap, and planner audit. Retain original Gemini feature requirements and compare actual behavior.
- [ ] No compile, tests or device performance measurements confirmed for this checkpoint.

### Network arbitration checkpoint
- [ ] 7797261 / d553583 / 9a9cd79: keep source buckets stable on reset (do not clear live server cooldowns), bound reader-preference wait to 5 seconds, periodically recheck deadlines and propagate cancellation. This is not strict priority scheduling; measure starvation, queue latency and bucket growth.
- [ ] 3dcc828: await cancellation of last shared request before releasing caller gate. Verify non-cooperative extension calls, cancellation latency, shared waiter behavior and new requests arriving during cleanup.
- [ ] 783ec20 / c55260a / 77da95a: release library exclusion gate between repair batches; manual repair and explicitly requested chapter recovery bypass post-update quiet period but not running library updates or cooldowns.
- [ ] Source Radar cooldown checks now include shared limiter, use monotonic time for in-memory cooldowns, skip title-specific 404/410 and local deferrals, do not clear active cooldown on late success. Verify classification and persistent RadarSourceHealth synchronization.
- [ ] Coordinate three bridge donor refresh calls with library update gate. Check lock order, reader latency and cancellation; do not wrap library-update-internal reconciliation recursively.
- [ ] Next: inspect actual scheduler/WorkManager lifecycle and smart update window; source health persistence, host cooldown handling, shared downloads/migration network boundaries, complete structured chapter coverage and compile/test checkpoint remain open.
- [ ] No build, regression execution or performance measurements confirmed.

### Smart scheduler and release prediction checkpoint
- [ ] f3892de / 603d92d: reconcile missing periodic WorkManager job after app migration initialization; retain configured interval and disabled (0) state; do not reset healthy periodic work. Verify startup, restore, preference changes, Android restrictions and migration lifecycle races.
- [ ] acf888f / 929319d: prediction-based skipping applies only to automatic global chapter updates, excluding failed and deferred titles from predictive deferral. Existing upstream user restrictions remain effective.
- [ ] Settings network screen shows actual periodic registration and configured interval; explicit tap reconciles missing work. Registered does not mean currently running; enabling smart window alone does not set an auto-update interval.
- [ ] Predictor refresh serialized, release dates grouped by local calendar day, stability requires recent consistent samples. Validate sparse schedules, season breaks, duplicate translations, source date reliability and cache versioning.
- [ ] Full-library completion timestamp and post-update actions distinguish global chapter updates from partial/group/sync operations. Timestamp still represents completed run, not proof every title succeeded.
- [ ] Next: verify scheduler settings callbacks and backup restore; WorkManager cancellation/re-enqueue ordering, startup auto-freeze (currently one-shot delay despite periodic comment), smart-ahead planner scheduling, predictor cache invalidation and regression tests. Recheck previous uncompiled changes.
- [ ] No build, tests or device measurements performed; reported scheduler failure cause is plausible, not device-confirmed.

### Scheduler restore and smart-ahead safety checkpoint
- [ ] f421aaf: apply restored app settings to periodic WorkManager constraints; await operation and report failure. Sync restoration intentionally unchanged.
- [ ] cae229b: await cancellation before reconciling periodic schedule, worker owns status cleanup. Test stop/restart and queued manual work.
- [ ] 86b27a0 / 9cc181c / bcbccf7: serialize smart-ahead runs, recheck enablement, skip already queued chapters, stop marking enqueue as completed download. Temporarily disable smart-ahead automatic deletion entirely because legacy ownership IDs cannot distinguish manual re-downloads or failed requests. Restore functionality only with durable completion provenance, manual takeover and identity validation. Queue count is observed, not transactional.
- [ ] Smart-ahead file writes use AtomicFile; structural chapter identity replaces rounded numeric dedupe; source order preserves season resets and parts. Test duplicate translations, partial read, unknown chapter order, manual selection and download constraints.
- [ ] Age-based cleaner serialized; requires actual reading history rather than upload/fetch date, records last run only after normal completion, propagates cancellation. Existing DownloadManager deletion is asynchronous; counts and success are not verified yet. General age cleanup is separate from smart-ahead ownership and still may delete manually downloaded read chapters if explicitly enabled.
- [ ] Next: auto-freeze durable scheduling and journal category transitions; smart-ahead durable download provenance and actual deletion results, WorkManager constraints during downloads, tests and verification of earlier uncompiled changes.
- [ ] Build and tests deferred; no confirmed device results.

### Smart-ahead completion provenance and deletion verification checkpoint
- [ ] 786c8a4 / 8f1b32e: check directory and CBZ finalization results before publishing download success; retain temporary pages when archive finalization fails. Test SAF, filesystem failure, name collisions and retry.
- [ ] 03ce574 / 805becb / 48b7158 / d5d57f9 / c947bd1: explicit in-memory smart-ahead queue origin and durable completion records with manga/source/chapter identity; only record after successful finalization. Restored queue entries intentionally default to unowned. Legacy ID-only records are not proof of ownership.
- [ ] 95800f3: explicit queue promotion revokes smart-ahead ownership. Remaining provenance work: atomic manual takeover across every enqueue/reorder path, identity-bound filesystem generation, invalidation on all deletion/rename/restore paths, serialized queue and storage operations, successful ledger persistence checks.
- [ ] 39646e3 / 67a4f15: age-based cleanup awaits individual filesystem deletion and counts confirmed successes, rechecks current favorite, identity, chapter read state, category/bookmark exclusions and queue membership. Still not atomic with external filesystem/manual actions; recheck history and current reader use immediately before deletion and guard shared directory aliases.
- [ ] Smart-ahead automatic deletion remains deliberately disabled: recording completion alone is insufficient to authorize deletion of a subsequently replaced or manually claimed file. Do not mark the feature complete.
- [ ] Next: durable periodic auto-freeze and recoverable category changes, then finish smart-ahead provenance; compile/static verification of previous changes and tests remain outstanding.
- [ ] No build or tests run.

### Automatic freeze and category integrity checkpoint
- [ ] 1d55578 / 72a7cae: persist original shelves before changing DB categories; refuse move when journal write fails and verify category update before counting success.
- [ ] 8b9a246 / e678033: bind new freeze records to source and URL, revalidate favorite, status, chapter snapshot, pinned state and user preference before mutation.
- [ ] 23f3c3a: category interactor propagates cancellation.
- [ ] 5366164 / 2aae117: serialize automated freeze/restore transitions; restore only a matching identity still exclusively on the frozen shelf, retain manually changed shelves, recover interrupted move or restore conservatively by exempting records no longer on frozen shelf. Legacy records lacking identity are not automatically restored: portable backup mapping and safe legacy upgrade/manual recovery remain open. Records with additional shelves are retained for review.
- [ ] e3041b0: independent 24h WorkManager auto-freeze job, battery-not-low constraint, checks enablement on execution; startup and preference-change reconciliation; remove old one-shot bootstrap and post-library-update duplicate trigger. Timing is approximate and Android-dependent.
- [ ] Remaining P0: category write compare-and-set at DB transaction level, user/manual race between validation and mutation, durable distinction of pending/committed transitions, backup category identity, source failure/false stale release dates, frozen titles excluded by update restrictions and migration handling. Worker result does not yet report all per-title write failures.
- [ ] Next: verify scheduler/backup behavior and complete freeze recovery, smart-ahead file provenance, prior uncompiled changes; audit remaining Gemini features.
- [ ] No build or tests run.

### Automatic category routing and virtual shelves checkpoint
- [ ] ab6c26e / df4538d / 1b11f03: conditional category mutation contract and SQLDelight transaction compare favorite/source/URL/current shelves before writing; validate target categories, preserve cancellation, fail closed for other repository implementations.
- [ ] 3bb68aa / 960bbc6: bulk sorting, late metadata routing and freeze/restore now use conditional writes; count only accepted mutations. Remaining races include changes to in-memory manual locks/rules, chapter changes, and journal state between validation and transaction; verify SQLDelight generated APIs and integration tests.
- [ ] b67871d / b499de7: stop rewriting user update whitelist from freeze helper, use record's actual frozen category for manual unfreeze, exclude reserved freeze target from routing; fail closed on unavailable category rule storage. Existing library update whitelist behavior requires separate verification, including explicit user exclusions.
- [ ] Smart shelves: validate virtual ID range and nonblank names, deduplicate restored shelf IDs and library items, reject future timestamps in age filters, reuse per-build download count lookups. Verify reserved ID boundary (including legacy shelves), settings editor validation, cache refresh and library sort/filter interactions.
- [ ] Next: migration and portable backup of category rules/locks/freeze journals, test conditional writes against competing user edits, review exclusive routing semantics and manual lock persistence, smart-ahead ownership and reading statistics. Gemini requirement reconciliation remains outstanding.
- [ ] No build/tests executed; no measured performance claims.

### Portable category backup and migration checkpoint
- [ ] 3f825bd / 107f9b3 / a1d6049: portable restore resolves category names only when unambiguous, exports identity-bound freeze records and restores only matching favorites actually on the frozen shelf with all original category names resolved. Legacy identity-less records and missing categories are not guessed; provide explicit recovery UI and export warnings.
- [ ] fb667d9 / c678d69 / df93098: frozen records, rules and manual-lock import return persistence results; conflicting existing records are preserved, partial category/bridge restoration reported. Other stores and preference writes still require equivalent verification; imported rule conflict policy is preserve-local, not replace.
- [ ] 1a0c195 / f4a7542: portable snapshot export failures propagate; staged restore cleared only on confirmed success, stale staging cleared before a new selected app-settings restore; restore errors logged and cancellation propagated. Validate preference restoration filters, sync behavior, staged partial retry and concurrency with backup/export; partial import is not transactional.
- [ ] 8b2982d / 080fc8a / 5b7efa7: frozen metadata transfer requires matching source identity and target frozen-shelf membership, rebinds source/URL, rejects conflicting target records. Frozen migration with mixed shelves or legacy record fails conservatively; preflight earlier before target writes, category write CAS, recovery/rollback and merging original category lists remain open. Existing manual-lock migration retained.
- [ ] Next: reading statistics (duration vs migrated history, date attribution, duplicate/bridge accounting), then smart-ahead provenance and integration/compile verification; Gemini requirements and architecture/other fork comparison still outstanding.
- [ ] No build or regression execution; no runtime claims.

### Reading session statistics checkpoint
- [ ] 5e2e2ce / 3097165: bind monotonic timer to chapter ID, capture the previous session at actual viewer transition and synchronously detach at Activity pause; restart only when resumed and a chapter is available. Validate overlapping loads, rotation, failed load, incognito, fast pause/resume, process death and time spent loading/idle.
- [ ] 7cc7762 / ed05768: add independent reading_sessions table, index and migration 49; cascading history deletion and reset trigger remove associated session rows. Existing cumulative history remains intact. No invented historical session backfill. Verify schema upgrade/fresh install, foreign keys, all history reset and sync paths.
- [ ] 5806fa4 / be49e74 / 3822ddf / 7ad2f42: explicit actual-reader session recording, transaction combines cumulative history and session insert, separate from backup/migration timestamp writes; query scoped sessions in chunks of 500 title IDs. Session persistence failure logged; retry/idempotency, schema generation and reader cancellation at viewer transition remain open.
- [ ] 6bf4812: monotonic last-read timestamp for out-of-order writes; verify imported history and reset semantics.
- [ ] 2f4d9f3 / 8e65cee: compute 7/30-day unique chapter visits, elapsed duration clipped to calendar window, day activity and heatmap from actual sessions, not last-read timestamp carrying lifetime duration. UI explicitly notes new-session coverage and that visits do not prove completion. Legacy total duration unchanged; old day history cannot be reconstructed accurately.
- [ ] Remaining: session UUID/idempotency, retention and portable backup/sync of sessions, provenance across migration/donor changes and deletion of source rows, historical totals already inflated by older builds, true completed chapter events, reader idle/foreground timing, stats performance and source/scanlator attribution. New session schema requires build and upgrade tests before release.
- [ ] Next: integrate session provenance with migration/history backup and test calculations; then remaining smart-ahead file provenance and Gemini/architecture comparison. No build or tests run in this block.

### Reading session identity and backup checkpoint
- [ ] 291d9a6 / 93805f5 / ad252ef: stable session identity with unique constraint, updated unreleased migration 49 (assumes no installed schema 49 from audit branch; verify before shipping). No changes to earlier released schema versions.
- [ ] 49ba122 / 379c0a2: UUID assigned at timer detach, transaction checks duplicate identity before accumulating time; reject conflicting payloads.
- [ ] 0fdc126 / eee3b19 / c20b6e9: optional protobuf session records under chapter history, snapshot export and idempotent import with exact chapter URL, maximum cumulative duration and floor from unique recorded sessions. Legacy duplicate rows use maximum rather than sum; historical time without session IDs cannot be exactly merged across devices. Ambiguous/missing chapter URLs still skipped; improve error reporting and restore option behavior. Test compatibility, partial import, sync and deletion tombstones.
- [ ] 05c05de / e35752b / c769f99 / 9f34068: calendar activity reads global actual sessions to retain history when old title is removed from favorites during migration or duplicate merge; does not copy session time or claim old sessions occurred on new source. UI must disclose global scope; backlog speed estimate now global too. Sessions longer than seven days excluded from analytics as implausible.
- [ ] Remaining: source row deletion still cascades to session ledger; native backup of old nonfavorite entries depends on readEntries option; verify history-only backups, merge semantics across devices, exact source/scanlator attribution, chapter completion event and data retention. Existing v49 audit installs need a follow-up migration if any exist.
- [ ] Next: smart-ahead file ownership/cleanup safety and integration/static verification, then remaining Gemini features, architecture and fork comparisons.
- [ ] No build, schema migration execution or regression tests run.

### Download artifact integrity and cleanup checkpoint
- [ ] b0f146c / e987325: smart-ahead ledger fails closed on unreadable storage, suppresses ambiguous records, invalidates in-memory ownership on failed persistence, ignores legacy enqueue-only ownership claims. Failed durable revocation can leave old on-disk data after restart; do NOT use these records as deletion authorization.
- [ ] 516ce94 / 0b28c04: match orphan files by their own names, exclude resumable temporary directories, check temp directory creation and exact final archive/directory type and refuse an existing final target. Test legacy naming, storage errors and parallel finalization.
- [ ] a87caa6 / 2c57ff0 / 3146c87: persist actual artifact URI and name, deduplicate queue items, revoke ownership on explicit deletion and renames. URI/name alone cannot establish file generation, especially after external replacement or restore; source folder aliases across source IDs and queue/finalization races remain open.
- [ ] 0bd77cc / 10b3fab / 6801eac: preserve unknown files and nonempty manga directories during cleanup; require actual deletion success, protect same-source sanitized manga folder aliases and chapter filename aliases, refresh history cutoff before age-based deletion and skip manga with queued downloads. Explicit nonfavorite folder cleanup retained; aliases across source names/IDs, current reader use, file-system TOCTOU and per-title DB lookup cost still need verification.
- [ ] Smart-ahead automatic deletion remains disabled. To restore safely: durable revocation/tombstones, generation proof, all manual ownership paths and shared storage arbitration including active reader protection. No claim of completed auto-deletion functionality.
- [ ] Next: GPU/image processing and scan enhancement audit, compile/static verification of earlier changes, complete smart-ahead provenance, remaining Gemini requirements and architecture/other fork comparison.
- [ ] No build, tests or performance measurements performed.

### Scan enhancement and reader resource lifecycle checkpoint
- [ ] b1a5423: CPU full-bitmap pipeline bounded by heap-derived pixel budget (max 12M pixels) and one active transform; over-budget or concurrent requests fall back to original image. This is not a global decoded-memory budget and can produce different enhancement across adjacent pages; profile and replace with cancellable bounded scheduling if needed.
- [ ] 6607ab6 / b2b4df4: lossless PNG fallback avoids additional JPEG artifacts, preserve alpha, skip CPU tonal/sharpen transformations on alpha-capable bitmaps; inspect every pixel across rows before trimming, require opaque nearly black/white neutral gap rows and cap cropped fraction. Legitimate blank comic panels can still be mistaken for gaps; opt-in behavior, visual regression fixtures required. Measure CPU/PNG cost; no claimed speedup.
- [ ] e86ccbc: sanitize nonfinite contrast/saturation/warmth, atomic reload counter.
- [ ] 085fbf5 / e9048d2: decode pager merge inputs through peek, close unused second source, recycle temporary decoded/merged bitmaps and bound combined allocation; verify decoder ownership and fallback when merge exceeds memory budget.
- [ ] b8274c0 / c43836e / d4aceda: track/cancel explicit Coil request, generation-check callbacks, release untransferred buffers/bitmaps on cancellation or recycle, clear animated drawable and pager detach resources. Verify Coil 3 API, SSIV bitmap/stream ownership, recycling vs reattachment, dual-page competing loads, and webtoon rebind races.
- [ ] GPU audit: color preset/manual/grayscale/invert paint applied to viewer container via hardware layer in ReaderActivity; CPU gap/seam/AMOLED/sharpen remain software operations. Hardware layer is not proof of GPU-only decode or performance improvement. No shader implementation found in inspected paths. Check double inversion, alpha-capable PNG behavior, actual texture limit and layer memory on device, compressed fallback and preview settings.
- [ ] Remaining: cancellable CPU inner loops, bounded stream/decode budget outside enhancer, all image utility transforms, cache keys including image identity and settings, banner hashes and text cruise coordinate consistency, global current-manga lifecycle, actual GPU profiling. No processed page cache verified. No compilation or runtime tests performed.
- [ ] Next: finish image utility lifecycle and reader settings, then static/compile checkpoint, remaining Gemini requirements and architecture/other fork comparison. Smart-ahead automatic deletion remains disabled pending verified file-generation proof.

### Post-audit roadmap: targeted GPU reader pipeline
- [ ] Proposed future enhancement, not a release-blocking rewrite: retain Android/Skia/SSIV rendering and evaluate a modular GPU effect backend rather than replacing the reader with a custom OpenGL/Vulkan engine.
- [ ] Baseline on representative devices and manga/webtoon pages: frame-time p50/p95/p99, jank, first-page latency, peak process/graphics memory, battery/thermal impact and visual quality. Compare effects off, current CPU path and proposed GPU path.
- [ ] Prototype AGSL RuntimeShader/RenderEffect on API 33+ for per-pixel tonal effects and sharpening at the correct image scale; avoid redundant full-page render targets, CPU round-trips and double inversion. Keep compatible existing ColorMatrix/CPU/original fallback paths. Do not infer page grayscale from screen pixels alone.
- [ ] Preserve tile/region decoding, zoom, animated pages, alpha and color space; investigate seam/gap detection as a separate conservative content-analysis/layout operation, not a blanket GPU shader. Include cache identity, cancellation and bounded resource ownership.
- [ ] Ship only measured improvements with visual regressions and older-device compatibility checks. Custom native renderer remains out of scope unless profiling proves the platform pipeline cannot meet a concrete requirement.

### Reader image cancellation and banner safety checkpoint
- [ ] bbc1048 / ddb9ee8: conservative banner matching (unscoped exact dHash, scoped distance <=3 and exact normalized scanlator), reject low-information hashes, invalidate cached hashes when stream changes, calculate on demand from current stream, publish banner list only after successful AtomicFile write. A perceptual hash is not a cryptographic identity; false positives remain possible. Verify removal/import UI error reporting and legacy hashes.
- [ ] 7783726: webtoon banner classification hashes fresh original bytes before split/rotation/enhancement, skips animated pages, tracks ownership of source buffers. Existing hash lists may have been generated from transformed pages and need revalidation. No automatic banner deletion added.
- [ ] ba399f7 / 80ddd3b / 1694ad5: software enhancer checks page coroutine cancellation between processing chunks and before/after encoding; caller retains raw stream until transfer. Native decode/encode itself is not interruptible; verify cleanup during dispatcher handoff and callbacks.
- [ ] e46236c / 878370f: bounded static-page transforms use peek for non-destructive decode, lossless PNG output, release private bitmaps, fall back to original when unsupported/over budget, preserve odd-width pixels. Test double-page split semantics when fallback returns an unsplit original, alpha, extreme dimensions, decoder formats, PNG latency and memory.
- [ ] 71fa57c: pager attachment starts/restarts page status subscriptions, detachment cancels and releases resources. Test offscreen pages, rapid flips, page reattachment and dual-page concurrent status events.
- [ ] No dedicated processed-page cache implemented: avoid storing full processed bitmaps without verified byte identity, settings key, memory ownership and eviction policy. Banner stream cache and cruise density cache are separate. Text Cruise remains lower priority; transformed geometry and invalidation still require work.
- [ ] Remaining: reader session/global settings ownership; bounds outside enhancement (including input buffering, download tall-image split, decoder tile memory), stale callbacks in SSIV and concurrent dual-page loads; static/compile verification of accumulated patches, regression tests, remaining Gemini features and architecture/fork comparison. Targeted GPU backend remains post-audit roadmap, not implemented.
- [ ] No build or tests run; no measured latency, memory or GPU performance claims.

### Static compatibility and reader lifecycle checkpoint
- [ ] 0e005cb: persist detached reader history session in NonCancellable IO after viewer handoff, even if the transition coroutine is cancelled. Verify overlapping chapter switches and lifecycle teardown.
- [ ] 4f63bee / 62ad5a9: require valid source URL and nonfuture release date for freeze planning/journaling; refresh actual category membership before resolving interrupted records, refuse ambiguous frozen shelf names. Existing records without URL still need explicit recovery. Existing saved category IDs and concurrent DB changes remain risks.
- [ ] 356d77a: smart-ahead chooses an existing downloaded translation among structurally equivalent upcoming chapters rather than downloading a redundant copy. Keep source order; unread holes and scanlator preference need tests. Automatic deletion remains disabled.
- [ ] dba86f3: virtual shelf boundary ID consistent with category predicate, reject negative filter values, avoid querying known zero download counts.
- [ ] 953fcf7: read fragmented image headers fully, close peek streams, avoid divide-by-zero and integer-truncation in tall-image classification.
- [ ] 4f02481 / 76c28fa: expire stale relaunch/resume flags and release touch pause when leaving foreground; global reader session ownership, overlapping activity transitions and rotation need tests.
- [ ] 5d67ba6: protect original tall image until all split encodes succeed, refuse existing output conflicts, recycle decoded segments and clean only newly created files on failure. Test SAF deletion failures, crash recovery, alpha, input buffering and extreme segment sizes; split still uses JPEG.
- [ ] Static inspection confirmed declarations for ChapterIdentity.Key/identify, MangaRepository conditional write/source query, GetLibraryUpdateErrorWithRelations, GetCategories and category SQL queries, existing guava await usage, session history SQL/repository fields. This is partial source-level inspection, NOT compile verification. SQLDelight generation, WorkManager scheduling, protobuf and Kotlin type checks remain unverified.
- [ ] Next: systematic changed-file and import/reference inspection, regression fixtures, compile checkpoint when approved, remaining Gemini requirements and architecture/fork comparison. Do not interpret estimated progress percentages as verified correctness.
- [ ] No Gradle build, CI workflow or regression tests run.

### Pre-release diagnostics and privacy requirements
- [ ] Required before the first large device test build: local opt-in diagnostics center with explicit start/stop, session duration, app build ID, aggregated timings, error counts, reader frame-time/jank and memory metrics, scheduler decisions, migration/backup verification, download throughput and library/Radar counters. Detailed diagnostics disabled by default; bounded memory/storage and no measurable overhead when disabled.
- [ ] Privacy by design: no automatic upload, remote telemetry, analytics SDK, background transmission or third-party service for diagnostics. Audit existing inherited telemetry independently; do not claim it is absent without verification. Export only by explicit user action via Android's system share/save UI.
- [ ] Strict allowlist for export fields: app version, coarse OS/device capability, numeric performance measurements, sanitized error categories and per-session anonymous identifiers. Never collect/export credentials, tokens, cookies, authorization headers, request/response bodies, raw URLs or query strings, IP addresses, device/account identifiers, absolute paths, manga titles, chapter names, search terms, reading history, library contents, notes, or backup/database contents. Source-level grouping uses random session-local aliases by default; no stable hashes of sensitive values. Do not export raw logcat, arbitrary exception messages or stack traces by default.
- [ ] Redact before recording, not just at export; use structured safe event schemas. Preview exactly the report to be shared, show its data categories, allow clearing/cancelling, keep local reports in private app storage (bounded retention and explicit deletion), avoid automatic inclusion in backups. Optional additional diagnostic context requires separate informed opt-in and preview; secrets remain prohibited.
- [ ] Isolated synthetic fixtures and dry-run only for destructive scenarios: 404/429, gaps, interrupted migration, clock-controlled freeze and scheduler; never inject failures or mutate the real library for simulations. Benchmark old/new release-equivalent builds under controlled conditions; distinguish network wait from local processing, warm/cold cache and device temperature. No speedup claims without measurements.
- [ ] Privacy regression tests: inject sentinel secrets and personal data into URLs, headers, errors, titles and paths; assert absence in recorded events and exported JSON/ZIP, verify disabled mode, retention, deletion, backup exclusion, no network requests by diagnostics, and export consent. Review all report entry points and inherited telemetry settings before device testing.
- [ ] Implementation pending; roadmap only. GPU-specific Perfetto/Macrobenchmark profiling remains optional developer-side work, not a requirement for phone-only user tests.

### Regression fixtures and final migration guard checkpoint
- [ ] b3ebc15 / a61a269 / d91a107: distinguish projected chapter coverage from actual persisted read/bookmark/page offsets; use actual coverage before removing original favorites in migration and duplicate merge. Duplicate merge also rechecks live manga source/URL and both favorites. DB transaction covering final check and favorite mutation, cross-operation serialization and recovery still needed.
- [ ] 32f27c3: three migration tests for missing persisted read/bookmark flags, insufficient or mismatched physical offsets, and incomplete split-chapter coverage.
- [ ] 4d52180: four smart-ahead tests for existing downloaded alternate, season/part separation, disabled auto-delete, battery/Wi-Fi restrictions.
- [ ] ccb1db7 / bb6ff3c: exclude future publication times instead of clamping to current time; four predictor tests for regular weekly cadence, batch duplicate dates, future dates and insufficient confidence.
- [ ] 6973353: two freeze planning tests with fixed clock, exact 90-day boundary, pins, completed titles, invalid identity/shelf and future timestamps.
- [ ] 76d1ba9: two in-flight coroutine tests covering shared fetch, one waiter cancellation, last waiter cancellation and subsequent retry.
- [ ] 15 new test cases written; NOT compiled or executed. No real user data/network calls in these fixtures. Additional integration tests required for DB writes, native reader lifecycle, filesystem ownership, scheduler and backup round trips.
- [ ] Next: audit remaining static/API inconsistencies, verify prediction cache identity and cancellation/priority interactions; reconcile outstanding Gemini requirements, review inherited telemetry and architecture comparisons. Local opt-in privacy-first diagnostic center remains mandatory before device test build.

### Prediction identity and update privacy checkpoint
- [ ] 28e401a: bind persisted prediction windows to local SHA-256 fingerprint of exact source ID and manga URL; old identity-less entries are discarded and trigger refresh. Missing identity fails open for normal fetching. Fingerprint is internal cache metadata, not an anonymous diagnostic identifier; never export it. Reused identity with replaced chapter history and durable invalidation failures remain open.
- [ ] a5469ef: library worker passes source/URL for prioritization and deferral, deduplicates priority evaluation, removes repeated prediction lookup from sort comparator and does not use prediction priority for manual/targeted updates. Existing update strategy and inherited user restrictions remain unchanged. Skipped-update log now contains reason/count rather than title lists; inherited logging/telemetry audit still required.
- [ ] 58bc07f: two synthetic identity tests (stable/different source or URL, blank URL); 17 new regression cases across latest checkpoints, NOT compiled or executed. Add actual persisted-cache/restore and worker scheduling integration tests, verify all predictor callers and cache invalidation including chapter metadata edits, migration, restore and process restart.
- [ ] Next: cancellation/priority interactions in library worker, remaining static/API inspection, Gemini requirements, inherited architecture and other fork comparison. Privacy-first local diagnostics center remains required before large device test build; not implemented yet.

### Library worker concurrency and cancellation checkpoint
- [ ] 6a951fa: deduplicate explicitly targeted manga, remove excluded sources from chapter update denominator, re-read favorite/source/URL after throttle wait and use live manga for fetch. Use monotonic elapsed time and serialized nondecreasing progress publication; release active-title list even when notification fails; replace blocking merged-chapter lookup with suspend call. Fatal errors no longer treated as ordinary per-title errors.
- [ ] f353ab2: fixed-size per-source async worker pool consumes existing priority-ordered queue through atomic index rather than launching one coroutine per title; awaitAll propagates independently cancelled workers. Source group concurrency and existing cooldown/throttle policy preserved. Already-started work can still overlap with a new throttle restriction; strict request-start ordering is not guaranteed.
- [ ] afbffa3: own per-title deadline uses withTimeoutOrNull and reports a normal SocketTimeoutException; external cancellation propagates, nested source timeout is separately labelled. Timeout still covers update/persistence, so partially completed DB writes and missing follow-up effects remain possible and require integration tests.
- [ ] Remaining: revalidate queue identity after limiter admission and at DB mutation boundary; source-level deferred fairness, global/manual priority, tracker side traffic, partial-update cancellation recovery, circuit breaker concurrency and sensitive inherited logs. Add deterministic worker-pool, progress and deadline/cancellation tests; no build, test execution or speed measurements in this checkpoint.
- [ ] Next: network priority/cancellation and shared request audit, inherited telemetry/privacy and static compatibility, Gemini requirement reconciliation, architecture/fork comparison. Local opt-in diagnostics center remains mandatory before device test build.

### Shared network requests, reader cooldown and HTTP log privacy checkpoint
- [ ] 81dccf9: retain cancelling shared fetch identity until actual task completion; new same-key waiters join cleanup cancellably rather than overlap a new fetch. Last waiter cancellation no longer joins cleanup in NonCancellable; completed entries removed by identity-aware completion callback. Noncooperative source code can still delay a same-key retry; verify real call cancellation and shared scope lifetime.
- [ ] f9a3a6e: synthetic regression for abandoned retry and delayed cleanup, with explicit cancellation barriers. 18 new regression cases across recent checkpoints, NOT compiled or executed.
- [ ] 861583a: reader page-list cache misses now participate in reader-priority source pacing when enabled; page list/image requests defer rather than sleep through source cooldown, stop retrying wrapped host/source cooldown and 429 errors, use bounded numeric matching for fallback error detection, no longer count local image cache hits as network successes. User-visible retry timing/UX, actual HTTP status extraction, preload vs visible page priority, shared dispatcher queue starvation and duplicate page queue entries still require review. Existing limiter toggle preserved.
- [ ] a7bae7f: inherited extra HTTP logging no longer records raw request URLs or headers; optional logs retain response status and elapsed milliseconds. APK resume failure log no longer includes arbitrary exception text. This intentionally narrows existing debug logging; other inherited logs, error stores, crash reporting, extension clients and report exports remain unaudited. No claim of complete telemetry removal.
- [ ] Next: finish network/client cancellation and priority audit (reader preloads, body ownership and host cooldown tests), then static/API compatibility, remaining Gemini requirements, architecture/fork comparison and privacy-first local diagnostic center. No build or tests run; no measured performance or privacy-completeness claims.

### Reader page queue and image cache checkpoint
- [ ] 96d1f9a / e596eb5 / ed8f8de: replace interruptible blocking queue and separate in-flight map with coroutine-signalled priority queue, one pending work entry per page index, individual demand tickets, priority promotion/demotion and atomic claim/release. Cancelled subscriptions remove only their own pending demand. In-flight loads intentionally continue until loader recycle; repeated persistent boost tickets, worker failures, cross-loader duplicate fetches and active preload promotion remain open. No guaranteed global visible-page preemption.
- [ ] 515ef78: four synthetic queue tests for promotion/deduplication, cancellation preserving other demand, stale ticket and cancellable empty wait/close. 22 new regression cases across latest checkpoints; NOT compiled or executed.
- [ ] c11cc1d / 2fe330f: explicit missing/empty page-list cache failure, reject non-success HTTP, empty and known-length mismatched image bodies before cache commit, cooperative cancellation between read chunks with response cleanup; snapshot loader-owned pages at recycle instead of reading mutable chapter pages later. Body reads themselves may block until socket timeout; verify DiskLruCache commit/abort semantics and response ownership. Existing disk keys retained for compatibility; URL-only image keys, source/account/quality identity, cross-loader cache writer arbitration, expired URLs and asynchronous snapshot ordering require further review.
- [ ] 2fe330f: distinguish dequeued visible/retry work (READER) from speculative preloads (USER_ACTION pacing), prioritize first resume page in ordinary loading; active requests not preempted and aggressive mode may still occupy all workers. USER_ACTION has different pacing/penalty behavior; compare latency and throughput before release. Settings for aggressive loading and thread count retained.
- [ ] Next: host cooldown/HTTP body cancellation and inherited privacy/reporting audit, static/API verification, Gemini requirements and architecture/fork comparison. Local diagnostics center still required before device test build. No compilation, test execution or measured speedup.

### HTTP cooldown, updater stream and inherited log checkpoint
- [ ] 12bb633: atomic expiry lookup for host cooldown avoids missing a concurrent extension during stale-entry removal; redact hostname from exception message, preserve typed host metadata for internal callers. Retry-After date subtraction protected against overflow; existing minimum 60s for 429 and explicit Retry-After for 503 retained.
- [ ] 6469329: four synthetic tests for Retry-After seconds/date, malformed/huge values, HTTP status policy and redacted exception text. 26 new regression cases across recent checkpoints, NOT compiled or executed.
- [ ] 8696bcf / a1de949: APK download performs blocking I/O on Dispatchers.IO; checks cancellation before request and between read/write chunks, rejects unexpected content encoding and writes exceeding known total, invalidates previous entity before accepting a new 200 validator, refuses blind retries on 429, 503 with Retry-After, other 4xx except 416 and typed host cooldown. Existing package/version/signer validation preserved. Still need local-server tests for cancellation during blocked read, 200/206/416, redirects, disk failure, retry progress and partial file lifecycle. Do not claim immediate cancellation or verified download integrity without tests.
- [ ] 0958912 / d50512d / c91206f: remove raw URL from WebView renderer failure logging and raw exceptions from updater logs; updater uses existing logcat utility with exception class only. UI error text, inherited crash/export paths, extension logging and stored errors not yet fully reviewed.
- [ ] Remaining HTTP architecture: network interceptor checks cooldown after connection acquisition; already-admitted requests and WebView traffic are not globally coordinated, shared dispatcher is not strict priority scheduling, host lock/registry lifetimes and WebView cancellation/cleanup need dedicated audit. No changes to app identity, signing or release configuration.
- [ ] Next: inspect inherited crash/reporting and telemetry entry points, static/API verification, Gemini requirements and architecture/fork comparison; local opt-in diagnostic center remains mandatory before large device test build. No build, test execution or performance measurements.

### Inherited telemetry and crash reporting privacy checkpoint
- [ ] 5731e9d / 6d626c7: upstream telemetry module previously conditionally included Firebase Analytics/Crashlytics; its runtime production-package and signer check excluded app.takimisu, but SDK inclusion depended on build config and automatic SDK initialization was not proven absent. All TakimiSU variants now select noop sources and correct noop manifest path; remove application Firebase plugins and force TELEMETRY_INCLUDED=false. No app ID, version, signing or updater settings changed. Verify release dependency graph and merged manifest; other modules/extensions not yet exhaustively checked.
- [ ] 73d39c5: remove automatic shared-storage raw XLog file printer, remote crash printer and Coil DebugLogger; remove boot-time detailed device/install info logging. Existing local Android logcat remains for development and OS default exception handler still receives original throwable. Old log files are not automatically deleted; offer explicit cleanup later. This intentionally narrows inherited verbose logging.
- [ ] 890df87 / f40a076 / 03a2380: replace raw logcat, installation ID, device fingerprint, extension list and throwable text export with allowlisted app version/build commit, Android SDK and fixed error category. Show exact report preview and require confirmation before creating private cache file and opening Android share sheet. Crash activity receives only validated category, no raw stack payload; original exception is still passed to OS default handler. Existing crash UI becomes less detailed by design. Report files older than 24h cleaned on next export, not a guaranteed retention timer; add explicit clear and bounded count, localization, lifecycle tests and export coverage in diagnostic center.
- [ ] e9e0ba9: three synthetic crash privacy tests for exception messages/causes, serialized payload and unrecognized category. 29 new regression cases across recent checkpoints; NOT compiled or executed.
- [ ] Remaining: review other debug/export entry points, raw local logging callsites, backup/sync credential filtering, FileProvider grants and legacy logs. Discord RPC, tracking, user-authorized cloud sync and source networking are separate user features; do not silently remove them or confuse them with diagnostic telemetry. Firebase exclusion is a source/build configuration change, not verified APK contents or complete privacy certification.
- [ ] Next: backup/export and consent audit, static/API compatibility, reconcile Gemini requirements, inherited architecture/fork comparison and local opt-in diagnostic center. No build, tests or network measurements performed.

### Personal fork: Android platform baseline and legacy compatibility audit
- [ ] User identified legacy Android compatibility as an additional modernization opportunity for this personal fork. Verified current buildSrc/src/main/kotlin/mihon/buildlogic/AndroidConfig.kt: MIN_SDK=26, TARGET_SDK=36, COMPILE_SDK=36, Java/JVM 17. README also advertises Android 8.0+. Proposed baseline API 33 (Android 13), compare API 31/34/35 based on actual target devices and dependency constraints; not yet approved as a hard minimum. Do not change minSdk or delete reachable compatibility paths before baseline selection.
- [ ] Inventory SDK_INT/VERSION_CODES checks, @RequiresApi, @TargetApi, @SuppressLint(NewApi), deprecated APIs, versioned resources/manifests, desugaring, AndroidX/third-party compatibility adapters and obsolete OEM workarounds. Separate unreachable legacy code from genuine current platform behavior and required library/extension ABI.
- [ ] Candidates verified in code already reviewed: App.kt pre-29 Conscrypt provider insertion for TLS 1.3, pre-28 WebView process branch; LibraryUpdateJob and AppUpdateDownloadJob pre-28 Wi-Fi/metered restriction fallbacks; updater pre-28 package signatures/versionCode branch and pre-31 installer paths; legacy notification/foreground-service handling. Review actual semantics and current Android restrictions before simplifying. Do not remove Conscrypt dependency without checking all consumers and extension compatibility.
- [ ] Modern platform audit: storage/SAF/media permissions and FileProvider grants, WorkManager/foreground service constraints and Android 15/16 behavior, predictive back and edge-to-edge, WebView capability detection (not solely Android version), image decoding/bitmap memory, optional AGSL RuntimeShader/RenderEffect pipeline on API 33+, native/ABI and extension binary compatibility.
- [ ] Preserve package ID, signing, databases, reading progress, downloads, backups/restore and required functionality; no blanket removal of AndroidX or compatibility APIs. Benchmark startup, memory, reader latency and APK size before claiming improvement. Include minimum and actual device API in regression matrix, merged manifest/lint NewApi and dependency graph checks; keep GPU fallback for unsupported devices/rendering modes.
- [ ] Add as explicit architecture audit workstream after current privacy/backup review and static build verification, before final optimization/release. No source changes other than this plan; current minSdk remains 26.

- [ ] Device baseline clarification (2026-12-08): user reports their personal phone has just updated to Android 17. Reevaluate proposed API 33 floor against Android 15 (API 35), Android 16 (API 36) and Android 17-only operation. Prefer API 35/36 as candidate floor to retain a practical fallback device and compatibility with the current compile SDK 36, unless the user chooses a strictly Android 17-only fork. Audit Android 17 runtime behavior separately; assess SDK/toolchain upgrade before targeting newer APIs. Keep minSdk unchanged until baseline is selected and migration/extension compatibility is verified.
