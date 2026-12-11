# R7 · Архитектура TakimiSU и сравнение форков

Срез TakimiSU перед правками — 89fa1ed7. Сверены Git-история, зависимости Gradle, регистрации Injekt и рабочие пути подсистем.

## P-040 · Точная база и совместимость

База TakimiSU — Komikku **1.14.2**, versionCode **82**, коммит **15610e67e4a13e20f104bc515923ddcdc6a92fdc** от 27 ноября 2026. Это общий предок рабочей ветки и Komikku fe080574. Первый собственный workflow TakimiSU 5fba2e4eb имеет его прямым родителем, следующий коммит e63de9ccb добавляет ребрендинг и умные полки. [База Komikku](https://github.com/komikku-app/komikku/commit/15610e67e4a13e20f104bc515923ddcdc6a92fdc) · [Первый коммит TakimiSU](https://github.com/ivnavi78-wq/TakimiSU/commit/5fba2e4eb887b21363a667a49d0e5702955f68ca)

С TachiyomiSY c66aa229 Git находит общего предка 7e151ddb83d5d7e0ea553eca686a8c4aa3a1fa8c от января 2024. Для Mihon f7f29451 общий предок в загруженной истории не найден. Происхождение компонентов Mihon и Tachiyomi сверено по исходникам, маркерам и журналу cherry-pick. [README базы](https://github.com/komikku-app/komikku/blob/15610e67e4a13e20f104bc515923ddcdc6a92fdc/README.md) · [Маркеры наследования](../AGENTS.md#upstreams) · [Журнал переносов](../cherrypick_log.md)

Три примера сверены по обеим сторонам истории. Параметр копирования прочитанных тайтлов вне библиотеки пришёл из Mihon de36357da8 в Komikku f839334c1c. Ошибки загрузки изображения в читалке прошли из Mihon fefa8f8498 в Komikku 6e966746db. Сетевой контракт extensions-lib 1.6 пришёл из Mihon 430b13bb81 в Komikku 87a173929b. [Сопоставление в журнале](../cherrypick_log.md)

| Граница | Что сохраняем и проверяем |
|---|---|
| APK расширений | В Komikku уже есть suspend-контракт и прежние методы совместимости. d972c02ce адаптировал контракт к extensions-lib 1.6. Правка разрешения заглушек сделана во внутреннем domain. На Android проверить снятие и повторную установку расширения при сохранённых тайтлах и загрузках. [API базы](https://github.com/komikku-app/komikku/blob/15610e67e4a13e20f104bc515923ddcdc6a92fdc/source-api/src/commonMain/kotlin/eu/kanade/tachiyomi/source/Source.kt) · [Адаптация 1.6](https://github.com/komikku-app/komikku/commit/d972c02ce24938dfb9cf703921d572abdee9fa36) |
| .tachibk | Формат сохраняет Protobuf/gzip и портативные настройки TakimiSU. Нужна сверка импорта старой копии и новой записи через SAF. [BackupCreator](../app/src/main/java/eu/kanade/tachiyomi/data/backup/create/BackupCreator.kt) |
| Объединённые тайтлы | Делегирование SY встроено в TakimiSU. Перенос нового сопоставления по ID требует проверки поколений расширений. Для доноров отдельно проверяются главы, метаданные и имена папок. [Реестр 81–280](upstream-081-280.md) |

## ARCH-01 · Бэкап, читалка и сеть

| Участок | Сравнение и решение |
|---|---|
| Создание бэкапа | Komikku сериализует объект целиком перед записью. Mihon и SY пишут порции в gzip. TakimiSU одновременно читает из SQL пачками по 32 тайтла, сжимает их до записи через SAF и проверяет обратным чтением. Сохранено порционное сжатие. Проверка общего числа записей и избранных использует один снимок уникальных ID. [Komikku](https://github.com/komikku-app/komikku/blob/fe08057440d1cab4e400e3a1919cfbe7bbbd8cbb/app/src/main/java/eu/kanade/tachiyomi/data/backup/create/BackupCreator.kt) · [Mihon](https://github.com/mihonapp/mihon/blob/f7f294511bd6ffaf67cd9bd4dec5f643888c8346/app/src/main/java/eu/kanade/tachiyomi/data/backup/create/BackupCreator.kt) · [SY](https://github.com/jobobby04/TachiyomiSY/blob/c66aa229944b015a28a0a8b92579be8c36178fe1/app/src/main/java/eu/kanade/tachiyomi/data/backup/create/BackupCreator.kt) |
| Восстановление | Mihon и SY выделяют атомарную запись порции в RestoreRepository. TakimiSU различает ручной импорт и sync по правилам для совпадающих URL, истории и настроек вне SQL. Сохранены текущие границы транзакций. Переход на единый репозиторий потребует эквивалентных гарантий при конфликте идентичности и сбое одного из хранилищ. [SY RestoreRepository](https://github.com/jobobby04/TachiyomiSY/blob/c66aa229944b015a28a0a8b92579be8c36178fe1/domain/src/main/java/tachiyomi/domain/backup/repository/RestoreRepository.kt) · [TakimiSU BackupRestorer](../app/src/main/java/eu/kanade/tachiyomi/data/backup/restore/BackupRestorer.kt) |
| Очередь читалки | Mihon и SY отменяют загрузки вне диапазона и отдельно сохраняют список страниц. У TakimiSU билет принадлежит конкретному потребителю, повтор повышает приоритет страницы, число воркеров ограничено. Сохранены билеты и лимиты. ChapterCache завершает сессию на IO после закрытия читалки. Правило нового владельца защищает от запоздавшей записи предшественника. Активную предзагрузку при прыжке нужно сверить с видимыми страницами на устройстве. [Mihon HttpPageLoader](https://github.com/mihonapp/mihon/blob/f7f294511bd6ffaf67cd9bd4dec5f643888c8346/app/src/main/java/eu/kanade/tachiyomi/ui/reader/loader/HttpPageLoader.kt) · [TakimiSU очередь](../app/src/main/java/eu/kanade/tachiyomi/ui/reader/loader/PageRequestQueue.kt) |
| Сеть | Call.await отменяет вызов и закрывает ответ, поступивший после отмены. После передачи ответа вызывающий код отвечает за закрытие тела. Rx-путь нужен расширениям. Сохранены оба входа OkHttp, а отмена чтения тела после заголовков остаётся отдельным сценарием. [OkHttpExtensions](../core/common/src/main/kotlin/eu/kanade/tachiyomi/network/OkHttpExtensions.kt) |

## P-041 · Граф модулей и время жизни

Проверены **16 модулей и 41 прямая ссылка Gradle** через projects.*. Циклов в этих объявлениях нет. Ключевые runtime-связи сверены в AppModule и DomainModule.

| Подсистема | Владелец и результат |
|---|---|
| Каталог | app создаёт Pager, domain задаёт контракты, data пишет результаты в SQLDelight. Смена запроса отменяет Pager и SQL-подписки карточек старой выдачи. Повторное подключение к той же выдаче использует её кэш. |
| Источники | SourceManager и DatabaseHandler зарегистрированы одиночными экземплярами. Data объединяет снимок расширений с запросами подсчёта из SQL. Отсутствующие источники для счётчиков и доноров разрешаются через suspend. Синхронные вызовы используют существующий контракт. |
| Читалка | Загрузчик главы владеет сетевой очередью. ChapterCache владеет записью списка страниц после закрытия, размер дискового кэша меняется на IO. Core archive отвечает за потоки из архивов. |
| Сборка | app → data → domain → source-api. App также использует source-local, presentation и core. Source-local использует source-api, domain, core archive и core metadata. Переход на другой DI в этом графе затронул бы Worker, расширения и резервное копирование. |

В runtime есть обратная связь между менеджером источников и DownloadManager. DownloadManager получает SourceManager в конструкторе. AndroidSourceManager получает DownloadManager лениво для переименования при обновлении сохранённого источника. Регистрация источников идёт в фоновой области, без ожидания переименования в конструкторе. Смена DI должна сохранить это разделение. [AndroidSourceManager](../app/src/main/java/eu/kanade/tachiyomi/source/AndroidSourceManager.kt) · [DownloadManager](../app/src/main/java/eu/kanade/tachiyomi/data/download/DownloadManager.kt)

## P-042 · Решения по пяти проектам

| Проект и лицензия | Проверенная подсистема и решение |
|---|---|
| [Komikku fe080574](https://github.com/komikku-app/komikku/tree/fe08057440d1cab4e400e3a1919cfbe7bbbd8cbb) · Apache-2.0 | Идея из пункта 218 адаптирована для нашей модели Paging. У каждой выдачи новый экземпляр источника рекомендаций. Чтение тайтла выполняется при suspend-загрузке выдачи, заголовок получает данные из загруженного источника. Отсутствующий тайтл показывает штатную ошибку Paging. [Исходное изменение](https://github.com/komikku-app/komikku/commit/b32a72ab35d2ff40de2055203e357861091426b3) |
| [Mihon f7f29451](https://github.com/mihonapp/mihon/tree/f7f294511bd6ffaf67cd9bd4dec5f643888c8346) · Apache-2.0 | Metro и Navigation вынесены отдельно. Для TakimiSU сохранены Injekt и Voyager с действующими глубокими ссылками и ручной заменой. Изолировано время жизни выдачи внутри существующего экрана. [Граф Mihon](https://github.com/mihonapp/mihon/blob/f7f294511bd6ffaf67cd9bd4dec5f643888c8346/settings.gradle.kts) |
| [TachiyomiSY c66aa229](https://github.com/jobobby04/TachiyomiSY/tree/c66aa229944b015a28a0a8b92579be8c36178fe1) · Apache-2.0 | Item-протокол SyncYomi зависит от сервера и подтверждения удалений. Сохранены собственные правила облачного слияния TakimiSU и транзакционный снимок галерей. Перенос требует обмена между двумя клиентами на совместимом сервере. [Реестр SyncYomi](upstream-081-280.md) |
| [Yōkai 46640b09](https://github.com/null2264/yokai/tree/46640b0967116ab5359e0f5d5803163e76fbed48) · Apache-2.0 | SourceManager собирает карту из потока расширений, а регистрация заглушек в БД в этом срезе закомментирована. В TakimiSU менеджер публикует собранный снимок и сохраняет данные заглушек, нужные загрузкам и миграции. [SourceManager Yōkai](https://github.com/null2264/yokai/blob/46640b0967116ab5359e0f5d5803163e76fbed48/app/src/main/java/eu/kanade/tachiyomi/source/SourceManager.kt) |
| [Kotatsu 34f6e523](https://github.com/KotatsuApp/Kotatsu/tree/34f6e5232bf7f0bcdf8f3fbddb986697518e82a4) · GPL-3.0 | Кэш репозитория объединяет запросы по ключу и использует область процесса. Отдельный PageLoader управляет предзагрузкой. Принцип явного владельца применён своей реализацией. Сетевые операции принадлежат экрану или читалке, запись кэша — кэшу. Перенос сетевых запросов уровня процесса потребовал бы ключей с учётом аккаунта и режима запроса. [CachingMangaRepository](https://github.com/KotatsuApp/Kotatsu/blob/34f6e5232bf7f0bcdf8f3fbddb986697518e82a4/app/src/main/kotlin/org/koitharu/kotatsu/core/parser/CachingMangaRepository.kt) · [PageLoader](https://github.com/KotatsuApp/Kotatsu/blob/34f6e5232bf7f0bcdf8f3fbddb986697518e82a4/app/src/main/kotlin/org/koitharu/kotatsu/reader/domain/PageLoader.kt) |

## Проверки

- Предыдущая версия 89fa1ed7 прошла [Verification Only 48765153369](https://github.com/ivnavi78-wq/TakimiSU/actions/runs/48765153369).
- Локально прошли ktlint, git diff --check и 43 проверки SQLite. [Verification Only 48768990555](https://github.com/ivnavi78-wq/TakimiSU/actions/runs/48768990555) на `46217d23d69f50254ef81e9bf3a0a792aa56fe93` прошёл реестр, SQLite, синтетический замер БД, Spotless и JVM-задачи с компиляцией. Интерфейс SQLDelight восстановлен из CI-кэша. Прошли NativeBackupBatchEncodingTest, PreparedBackupArchiveTest, PageListCacheSessionsTest и PageRequestQueueTest.
- На устройстве остаются смена фильтра во время загрузки, обновление рекомендаций, переустановка расширения, быстрый выход и возврат в читалку, большая копия через SAF и восстановление старой копии. Замеры скорости всего приложения для этого блока остаются открыты.
