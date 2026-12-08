# TakimiSU targeted fix queue

Companion to AUDIT_TODO.md (overall audit and checkpoint history). Record small findings here before moving on. P0 = potential data loss/security, P1 = reliability or correctness, P2 = efficiency/maintenance. Status "implemented" does not mean device-verified. Never include user title names, URLs, cookies, credentials or raw logs.

| ID | Priority | Status | Location / targeted change | Verification |
|---|---|---|---|---|
| DB-01 | P0 | Implemented, CI #61 passed; device pending | MangaRestorer.kt; mangas.sq; chapters.sq: clear per-entry is_syncing flags after manual and sync restore; avoid suppressing future edit version increments | SQLite fixture and real Android restore + edit + sync |
| DB-02 | P0 | Implemented, CI #61 passed; device pending | MangaRestorer.kt: migrate legacy source identity before lookup, refuse ambiguous manga/chapter matches | Legacy backup and duplicate fixture; no automatic deletion |
| DB-03 | P1 | Implemented, CI #61 passed; device pending | SyncManager.kt; mangas.sq: include favorites without timestamp in sync snapshot; remote removal updates favorite only | SQL fixture, two-device add/removal |
| DB-04 | P0 | Cancellation fix implemented, CI #62 passed; Android integration pending | AndroidDatabaseHandler.kt and transaction context helper: bind runBlocking to caller Job (bf2dd0a); verify nested dispatch, rollback and long-running callers | Android integration test; don't rewrite global dispatcher blindly |
| DB-05 | P1 | Benchmark staged; migration pending | mangas.sq / chapters.sq: candidate (url,source), (manga_id,url) indexes benchmarked on reduced synthetic schema; 978fbe9 reproducible full-schema benchmark; no UNIQUE or deletion; exclusion join fix 2b2a936 | synthetic DB and EXPLAIN QUERY PLAN; validate upgrade |
| DB-06 | P1 | Partial fixes implemented; CI pending | HistoryRepositoryImpl.kt: bounded transactional reset + cancellation, session validation; history.sq: reset retains duration, deletes sessions; tombstones needed to prevent cloud resurrection | repeat restore, reset, migration, concurrent reading |
| DB-07 | P1 | Implemented, CI #62 passed; device pending | MangaRestorer.kt: manual restore preserves max progress/version and newer local memo (1f37515); verify metadata precedence | version/reading/bookmark fixtures |
| DB-08 | P0 | Timestamp guard implemented, CI #62 passed; device pending | SyncManager.kt / MangaRestorer.kt: reject older/tied incoming favorite after recorded local removal; preserve max timestamp (1f37515); clock skew and remote commit race remain | race fixture |
| DB-09 | P1 | Inspected; migration design pending | mangas.sq: nullable description comparison misses NULL transitions; last_modified_at trigger fires on bookkeeping; verify recursive triggers on both drivers; retain seconds protocol | SQL fixture, old/new device sync |
| DB-10 | P1 | N+1 history fix implemented; CI pending | MangaBackupCreator.kt: joined history URL lookup, exact ID dedup, cancellation; skip unused restore queries; coherent snapshot and remaining N+1 still pending | synthetic large library timing |
| SYNC-01 | P0 | Open | GoogleDriveSyncService.kt: conditional write/CAS, duplicate detection and concurrent device conflicts | live disposable account / mocked HTTP |
| SYNC-02 | P1 | Open | SyncMergePolicy.kt: tracker rebind conflicts, bookmark removal semantics, version clocks, category default/system ID mapping, category preference sets | synthetic cross-device cases |
| SYNC-03 | P1 | Open | SyncManager.kt: avoid repeated restore of identical history/tracker sections, respect disabled custom info/category settings, audit readEntries | fixtures with all options toggled |
| SYNC-04 | P1 | Open | SyncDataJob.kt: stop() blocks on WorkManager future and resets shared status early; inspect UI callers and worker lifecycle | cancel/restart race |
| SYNC-05 | P1 | Open | SyncYomi/WebDAV: actual strong ETag and conditional create support; reject corrupt/oversized download; inspect server event timing | protocol fixtures, live disposable data |
| PRIV-01 | P0 | Open | BackupPreferencePolicy.kt: extension-specific credential keys, custom Takimi category references, old reports and sync settings | inspect allow/deny policy; synthetic credentials only |
| PRIV-02 | P1 | Open | Diagnostic summary: explicit opt-in, clear/retention, exclude all app state from export, no raw identifiers | backup/sync tests, UI test |
| BK-01 | P0 | Open | BackupDecoder.kt: bounded decompression, null stream handling, cancellation and malformed payload preflight | large valid and oversized synthetic files |
| BK-02 | P0 | Open | BackupCreator.kt: auto backup rotation serialization, manual SAF overwrite atomicity, preserve existing valid copies | failing provider / cancellation tests |
| BK-03 | P0 | Open | Restore: isolated end-to-end native and portable metadata round trip, partial status and concurrent library/download tasks | never restore over user's only working library |
| NET-01 | P1 | Open | CloudflareInterceptor.kt: lock wait cancellation, renderer death, cookie domain/path, safe login propagation | Android WebView tests |
| NET-02 | P1 | Open | SourceRateLimiter.kt: real timing, concurrent requests, background-only repeated auth penalty, remaining cooldown classifiers | synthetic clock/concurrency tests |
| RAD-01 | P0 | Open | SourceRadar.kt / migration callers: old stored markers, auto migration bypass paths, final coverage and identity recheck | synthetic failed source and migration fixtures |
| PERF-01 | P2 | Open | Library update diagnostic stage timing; attempted vs completed and pre-queue eligibility, local-only opt-in | compare identical workload, no private data upload |
| UI-01 | P2 | Open | New diagnostic/restore/cooldown text: localization resources, lifecycle and UI consistency | Android 16/17 device test |
| ARCH-01 | P1 | Open | Compare actual corresponding implementations in Mihon, TachiyomiSY, Komikku and other relevant forks; reconcile Gemini requirements | dated source references and decision rationale |
| ARCH-02 | P2 | Open | API36 legacy inventory, unused dependency/resource cleanup only after call-site verification | CI, Android 17 smoke test |
| GPU-01 | P2 | Open | Reader GPU/AGSL optional acceleration only after measurements, fallback preserved | synthetic rendering benchmark, quality and memory comparison |

| DB-11 | P0 | Atomic file fix implemented; CI pending | CustomMangaRepositoryImpl.kt: serialized AtomicFile persistence, empty snapshot when last edit removed, block overwrites on unreadable JSON; f894734 restores cover-only override | Android failure injection, restart, concurrent edit, backup reporting, cross-store consistency |
| DB-12 | P1 | Open | MangaRestorer.kt: restore history missing/ambiguous chapter silently skipped; merged references can still duplicate across source identities; test policy when chapters option disabled | native restore with optional sections and ambiguous links |

Update this queue alongside AUDIT_TODO.md; keep resolved items with commit/check evidence. No feature removal or database migration without explicit justification.
