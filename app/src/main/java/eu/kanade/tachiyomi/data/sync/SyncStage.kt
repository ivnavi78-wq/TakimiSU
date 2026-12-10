package eu.kanade.tachiyomi.data.sync

/** Count-only diagnostic stages; never store server URLs, credentials or exception messages. */
internal enum class SyncStage(val failureCode: String, val label: String) {
    FOREGROUND("sync_failure_foreground", "Запуск фоновой задачи"),
    LOCAL_SNAPSHOT("sync_failure_local_snapshot", "Подготовка локальных данных"),
    REMOTE_EXCHANGE("sync_failure_remote_exchange", "Обмен с сервером"),
    PRE_UPLOAD_CHECK("sync_failure_pre_upload_check", "Проверка изменений перед отправкой"),
    POST_UPLOAD_CHECK("sync_failure_post_upload_check", "Проверка изменений после отправки"),
    PREPARE_RESTORE("sync_failure_prepare_restore", "Подготовка восстановления"),
    LOCAL_RESTORE("sync_failure_local_restore", "Применение данных"),
    FINALIZE("sync_failure_finalize", "Завершение синхронизации"),
}
