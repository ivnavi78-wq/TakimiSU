# Сверка истории после 2.6.3

От 2.6.3 (исключая её) до `7154bab6ddde5bf3bc6c1c54a4253c3758588107` включительно — 2297 коммитов, 1007 путей, без изменений дерева — 1.

| Область по путям Git | Коммитов | Пакеты для сверки | Опорные проверки |
|---|---:|---|---|
| Канал обновлений и сборка | 281 | P-001 P-044 P-054 | GetApplicationReleaseTest PlatformContractsTest |
| Копии, импорт и перенос | 276 | BK-01 BK-02 BK-03 P-003 P-004 P-005 P-006 | RestoreContractsTest NativeBackupBatchEncodingTest |
| БД, история и ручные правки | 202 | DB-03 DB-06 DB-08 DB-09 DB-10 DB-11 DB-12 | CustomMetadataPolicyTest RestoreConflictPolicyTest |
| Синхронизация и облако | 198 | P-009 SYNC-01 SYNC-02 SYNC-03 SYNC-04 SYNC-05 | SyncExchangeTest SyncHttpIntegrationTest |
| Приватность и авторизация | 61 | P-007 P-008 PRIV-01 PRIV-02 | PrivacyAndSyncTest BackupPreferencePolicyTest |
| Сеть и обновление библиотеки | 277 | NET-01 NET-02 P-010 P-011 P-012 P-013 | LibraryWorkloadTest LibrarySourceWorkersTest |
| Идентичность, Радар и перенос | 356 | P-014 P-015 P-016 P-017 P-018 P-019 P-020 P-021 P-022 P-023 P-024 RAD-01 | TransferContractsTest RadarDemandTest WorkIdentityIntegrationTest |
| Загрузки и хранилище | 166 | P-026 P-027 P-044 | DownloadRenameJournalTest StorageContractsTest |
| Полки, планировщик, статистика | 461 | P-025 P-028 P-029 P-030 | FeatureAuditTest LibraryIntegrityTest TakimiReleasePredictorTest |
| Чтение и графика | 389 | P-031 P-032 P-033 P-034 P-035 P-036 P-037 P-038 P-039 ARCH-01 GPU-01 P-055 | ReaderArchiveTest ReaderControlsTest ScanRenderingTest |
| Расширения, DI и платформа | 630 | P-040 P-041 P-042 ARCH-02 P-043 P-045 P-047 P-048 | PlatformContractsTest ExtensionMatchingTest |
| Интерфейс и доступность | 901 | P-046 P-051 UI-01 | LibrarySettingsTest SettingsSearchRankingTest AmoledColorSchemeTest |
| Профиль нагрузки | 114 | P-049 P-050 PERF-01 | LibrarySourcePhaseTimingsTest LibraryWorkloadTest |
| Методика и журнал | 597 | P-002 P-052 P-053 P-054 | check_audit_history |

В полном клоне выполнить `python3 scripts/audit_history_index.py 7154bab6ddde5bf3bc6c1c54a4253c3758588107`. Флаг `--list` выдаёт для каждого SHA все совпавшие области. Диапазон до 2.6.3 проверяется отдельно командой `python3 scripts/check_audit_history.py`. Сценарии, восстановленные из старых обсуждений, находятся в [карте функций](gemini-evidence.md).

Для каждой ревизии взяты пути добавленных, удалённых и изменённых файлов. Переименование учитывает оба пути. Для слияния сравнение сделано с первым родителем, коммиты второй стороны также присутствуют в полном диапазоне. Один коммит может попасть в несколько строк, поэтому складывать их нельзя. `a4690158c` не меняет дерево. Индекс сверяет все SHA с `git rev-list`, обнаруживает непокрытые пути, неизвестные номера пакетов и отсутствующие проверки в зафиксированной ревизии.

Это указатель для просмотра истории. Связь пути с областью не означает, что указанная проверка покрывает каждую строку изменения. Для приёмки используются [результаты прогонов](candidate-review.md) и [остаток по пакетам](remaining.md).
