# TakimiSU — утверждённые UX-концепты и визуальная приёмка

## Индивидуальная доработка интерфейса и обновления (10.12.2026; приёмка OPEN)

Код 467c6d7 + d7cb6f3. Сверены исходные скриншоты Build 186, выполнено независимое ревью разных блоков. Это реализация и проверка кода, не новые Android-скриншоты и не приёмка пользователем. Локальные ktlint (33 файла)/SQLite 38/38 прошли; общая Verification Only #36 [48593734292](https://github.com/ivnavi78-wq/TakimiSU/actions/runs/48593734292) завершилась успешно на d7cb6f3: Spotless, SQLite, бенчмарк, компиляция приложения и JVM-тесты. Шесть новых тестов выполнены успешно; domain/core взяты из кэша. APK не запускался.

| Область | Что изменено | Что проверить на устройстве |
|---|---|---|
| Настройки и «Ещё» | Тональные связанные группы; настройки и реальная очередь загрузок наверху, без большого settings hero | Доступность первых действий, условные History/Updates, переносы и контраст |
| Данные и хранение | Создание/восстановление и расписание копий вместе; JSON/CSV ниже; честное состояние последней синхронизации | Все backup/export/restore маршруты и подтверждения |
| Внешний вид | Компактный текущий выбор; полный список названий и реальных палитр; одиночный режим светлая/тёмная/системная | Monet/custom/AMOLED, крупный шрифт, landscape, выбранная тема |
| Статистика | Выбор периода; интерактивные столбцы с точной длительностью; номера/значения вместо полос рейтинга | Все периоды и пустой период, узкая ширина, TalkBack, карта активности |
| Библиотека | Явный активный фильтр; три состояния и выделение; адаптивные категории, поля полок и вкладки; scroll диалога удаления | Include/exclude/neutral, все selection/actions и сохранённые фильтры |
| Источники и расширения | Управление каталогом и категориями с живыми счётчиками; сохраняемый черновик; связанные переключатели и отдельное обслуживание | Поворот/Cancel/OK, скрытые категории, source settings, bulk callbacks и uninstall |
| Читалка | Полные подписи режима/ориентации; прокручиваемая сетка и видимые переносящиеся действия | Крупный шрифт/landscape, Default/Apply/dismiss, все режимы |
| Обновление | Точный завершённый/остановленный/ошибочный итог; прямая ссылка на ошибки; активные источники впереди, завершённые раскрываются | Пустая очередь, отмена после terminal outcome, повторное открытие, все счётчики и реальный медленный хвост |

Ни одна строка таблицы не объявляется принятой только по CI. Реальные низкая яркость AMOLED, TalkBack, телефоны/планшеты и итоговая скорость обновления остаются открытыми. Исходные пользовательские изображения и диагностический JSON не включены в репозиторий.

## Sync functional follow-up (10.12.2026)

6a4f653 changes chapter/history synchronization only; 0b99928 is formatter-only diagnostics repair. Functional checks passed in Verification Only #35 (48586920690, d3298f3); this is not visual acceptance. Existing Build 186 visual rejection and all screen/AMOLED/large-font acceptance remain OPEN. No new rendered screen or approved UX composition is claimed.

## Следующий проход после Build 186 (приёмка OPEN)

Общие компоненты: нет пустого отступа под отсутствующую иконку, пояснения используют onSurfaceVariant, переключатель имеет единое действие и семантику состояния, неинтерактивные строки не получают ложного disabled-click. Списки выбора показывают направление раскрытия, выбранный вариант выделен тональной поверхностью и radio-семантикой; текст получает всю доступную ширину. Поисковик: управление репозиториями впереди, навигационные строки со стрелками, локальный источник отдельной секцией, рекомендации только с актуальными зависимостями. Функциональные маршруты сохранены. Требуется физическая проверка контраста, крупного шрифта, длинных названий, переключателей, всех других вложенных экранов и диалогов. Не считать завершённым редизайном.

## Build 186 — приёмка НЕ пройдена (10.12.2026)

По восьми скриншотам пользователя: основной экран настроек и отдельные карточки стали ближе к концепту, но не приняты как завершённые. У «Больше» слишком большой логотип и лишний разделитель; в данных/хранении обычные строки не сгруппированы, в статистике чрезмерно насыщенные большие плашки и полосы рейтинга выглядят как индикаторы операций, в выборе темы длинные названия переносятся посреди слова, предпросмотр занимает большую часть экрана. Подменю «Поисковик» всё ещё выглядит как однотипная лента. Пользователь требует индивидуальной доработки всех экранов, не только замены фона и рамок. Функционально сохраняются жалобы на уведомление и хвост обновления. Новые кандидаты 237430d8, 46f0f61a, 7032502d, 93a4918c частично исправляют видимые дефекты, не являются полной приёмкой. Остальные вложенные экраны, реальные скриншоты и low-brightness тест OPEN. Не закрывать ни один блок по зелёному CI.

**Статус: OPEN.** Пользователь 10 декабря 2026 года согласовал четыре концепта и впоследствии отверг результат Build 182 как несоответствующий им. Этот файл — текстовая фиксация согласованных в чате макетов, а не утверждение, что они уже реализованы. Не заменяет оригинальные изображения/интерактивные макеты, если они доступны. Приоритет: актуальное явное решение пользователя, затем утверждённый макет, затем существующие UX-правила. Не переносить демонстрационные числа в продукт.

## Текущий кандидат (код, визуальная приёмка OPEN)

- Главное меню: f5e30618, 35f58229; независимый поиск, порядок групп, карточка TakimiSU, стрелки, статистика.
- Данные и хранение: 1c55b67e, 35f58229; плитки бэкапа, хранилище, Drive-карточка с реальными действиями и признаком сохранённых учётных данных, прежние маршруты поиска сохранены.
- Обновление: 50829d08 и последующие правки вошли в Build 183; CI прошёл, реальный рендер ещё не проверен.
- Статистика: 0f51c32d, 643a136d; действительные графики и счётчики сессий за неделю/месяц/12 календарных месяцев. Отличия от макета: главы/тайтлы с сессиями не равны дочитанным; предпочтения показывают имеющиеся жанры, не выдуманные доли типов тайтлов; кнопка остановки обновления не является возобновляемой паузой. Эти отличия требуют визуальной/пользовательской приёмки, не скрывать их.

## Постоянные требования

- Material 3 Expressive на реальных поддерживаемых компонентах; AMOLED с чистым чёрным основным фоном, различимыми тональными поверхностями и вторичным текстом на низкой яркости. Цвет акцента из выбранной темы (сиреневый в концепте только пример), сохранить Monet, пользовательские/обычные темы. Осмысленные иконки, информационная иконка рядом с пояснением, не отдельной строкой. Группировка по задачам, частоте и смыслу, а не одинаковые карточки везде.
- Реализовать всю композицию экрана по макету: иерархию, расположение, размер и относительный вес блоков, формы, визуальные состояния, навигацию. Адаптация под размеры/шрифты допустима; существенное отступление согласовать явно. Сохранить функции, маршруты, поиск, значения/дефолты настроек, данные, скорость и приватность. Никаких выдуманных функций или статистики.
- Отличать локальный polish от редизайна. Не заявлять о завершении по количеству коммитов, строк, файлов, успешной компиляции или наличию Material-компонентов. Не повышать проценты аудита из-за документации или непроверенной визуальной работы.

## 1. Главное меню настроек

Эталон: чёрный фон; крупный заголовок; заметная горизонтальная строка поиска с иконкой; отдельная тональная карточка TakimiSU с крупной иконкой, заголовком и подзаголовком; ниже компактные открытые строки с иконками на небольших тональных подложках, названиями, краткими описаниями и стрелками. Группы «Персонализация» (внешний вид, читалка, библиотека) и «Данные и сервисы» (данные/хранилище, загрузки, источники, статистика, безопасность) задают визуальную иерархию; все остальные существующие пункты должны оставаться доступными. Без рамки вокруг каждой строки.
- [ ] Полная компоновка соответствует макету.
- [ ] Поиск, все маршруты, группы, крупный шрифт и AMOLED проверены на рендере/устройстве.

## 2. Данные и хранение

Эталон: вверху самостоятельная выразительная карточка хранилища с крупным свободным объёмом, подписью общего объёма, понятной полосой и явными занятыми/свободными значениями. Сегментацию по приложению/прочим файлам показывать лишь при наличии достоверных измерений. Далее группа резервных копий: две заметные соседние кнопки/плитки создания и восстановления (основная и вторичная), частота автоматической копии и фактическая последняя копия. Облачная синхронизация: отдельный статусный блок Google Диска, фактический статус аккаунта, действие подключения/синхронизации по состоянию. Папка хранения и пояснение с иконкой в одной строке. Удаление облачных данных обособлено, цвет ошибки и подтверждение. Все существующие настройки и варианты резервирования доступны, без фальшивого статуса OAuth.
- [ ] Полная компоновка соответствует макету.
- [ ] Визуально проверены подключённый/отключённый аккаунт, доступность данных, бэкап/восстановление, крупный шрифт и AMOLED.

## 3. Обновление библиотеки

Эталон: полноценный экран с заголовком/назад, крупной тональной карточкой «Обновление выполняется». Круговой индикатор с процентом рядом с обработано/всего и временем. Под ними три выразительные метрики «Успешно», «Ошибки», «Осталось»; реальные отложенные и пропущенные/в работе тоже доступны, область выборки и причины сохранены. Основное действие управления в карточке. Внизу открытый раздел «Активность источников» с названиями, процентами, полосами и состоянием/счётчиком каждого источника. Цвет успеха/ошибки читаем и имеет смысл. Нет выдуманных процентов или запросов ради интерфейса. В макете кнопка «Приостановить», но текущая реализация поддерживает только остановку с подтверждением; не выдавать остановку за паузу с возобновлением, функциональное расхождение оставить явным до согласования.
- [ ] Фактический полноэкранный рендер сравнен с оригинальным макетом.
- [ ] Проверены ожидание, активный источник, хвост, ошибки/отложенные, завершение и остановка.
- [ ] Проверено на устройстве при низкой яркости, без ложных счётчиков.

## 4. Статистика чтения

Эталон: заголовок, заметный компактный переключатель периода; большая тональная карточка времени чтения с графиком активности и подписями периода, далее две соседние карточки прочитанных глав и тайтлов, затем открытый раздел предпочтений с полосами и доступом к расширенной статистике. Не выдумывать годовой агрегат, разбивку жанров/типов, прочитанные тайтлы или график. Проверить какие реальные агрегаты доступны, недостающие реализовать обоснованно либо согласовать изменение макета; не заменять график произвольной текстовой строкой и не объявлять соответствие. Существующая статистика не теряется.
- [ ] Полная компоновка соответствует макету; доступные периоды и графики подтверждены источниками данных.
- [ ] Проверены пустые данные, реальные периоды, прокрутка, крупный шрифт и AMOLED.

## Остальные экраны

Библиотека, тайтл, читалка, источники, расширения, загрузки, история, все настройки/подменю, Радар, миграция, автоматизация, диалоги и панели: разработать индивидуальную компоновку, не унифицировать всё одинаковыми карточками. Для экранов без утверждённого макета не утверждать, что он был согласован; показать конкретную композицию и явно зафиксировать решения. Сохранять существующие функции.

### Additional composition candidates (2026-12-10; not individually approved)

- «Ещё»: featured settings entry, tonal container for offline/incognito switches, open library/activity and maintenance lists. Check conditional routes and actual queue status.
- Categories: title and drag handle above wrapping management buttons, visible hidden/active-rule state, error color for deletion. Check reordering, rename, hide/show, rules, deletion and long names.
- TakimiSU: actual Radar cache/ahead and cooldown metrics with direct action, then reading/releases, automation and maintenance. Check all routes and dialogs.
- Downloads: fixed adaptive header with real queue count, source count, downloader state and pause/resume; original grouped draggable queue below; clear-all confirmation. Check empty/repopulate, rotation, large text, order, progress and cancellation.
- History: latest entry highlighted in normal unfiltered list with explicit resume; no duplicate history entries; search, filters and selection retain original rows. Check resume, cover, favorite, selection and deletion.
- Sources: move actions beneath names only when width/font scale requires; normal options grouped, disable separated. Check all source/listing and pin paths, settings and categories, large font and low-brightness AMOLED.

All these candidates require compilation and real rendered acceptance, not a claim of completed UI. Other screens/dialogs remain subject to the same acceptance rules.

### Additional nested-screen candidates (2026-12-10, not individually approved)

- Reader: four settings pages organize per-title mode/orientation, viewer navigation, general display/E-Ink, scan preview/reload and night settings, and remote with real autoscroll state, timer, bookmarks, banner filtering and recovery. Check preview, actual pause/resume, timer changes, settings persistence, orientation and no added frame cost.
- Native backup and sync: visible effective selection, private-data warning, restore validation loading/error/warning/success states and asynchronous validation, existing operation actions. Sync selection changes are immediate; trigger selection is not live connection status. Check large/invalid/missing-component backups, cancellation, no restore until validated, actual selected options and no lost data.
- Chapter selection: labeled wrapping actions, scroll on constrained height, destructive action color; verify all original callbacks and library bulk actions. Scanlator filter: searchable names and actual excluded count; verify reset/select-all semantics including unseen names.

These changes are not evidence that all other nested menus have been individually redesigned or accepted. No APK release until user-directed coverage review is complete.

### Additional library and specialized menu candidates (2026-12-10; device review OPEN)

- Library four-tab panel: reading/download filters, extra conditions, sort direction, layout/columns, badges and grouping. Chapter three-tab panel: title filter, sort/display and live offline state. Validate selection, scope, search, and all original options.
- Migration source selection: visible counts, labeled sort/filter; verify counts after search and obsolete-source filtering.
- Language and color: selected language semantics, saved color swatch and scrollable palette. Cleanup: selection count and explicit destructive confirmation. Extension details: enabled source count, separated uninstall. Biometric schedule: saved interval count, no claim of active protection.

Prior CI passed only at bd0e4f36. Later candidates require build and real screenshots. User requested a test build; other niche/account dialogs and all visual acceptance remain OPEN.

## Условие закрытия каждого экрана

1. Зафиксировать эталон и реализовать всю композицию.
2. Проверить компиляцию и регрессии; не отключать тесты.
3. Получить фактический рендер/скриншот соответствующего APK и сравнить с эталоном по блокам; не использовать вместо него макет или описание кода.
4. Проверить состояния, адаптивность, TalkBack, крупный шрифт, AMOLED на низкой яркости и отсутствие регрессий. Если устройство недоступно, статус визуальной приёмки OPEN.
5. Отдельно указать доказательства и оставшиеся расхождения; не считать экран принятым до подтверждения пользователем. Последовательные статусы: макет согласован → код реализован → CI пройден → визуально проверен → принят пользователем.

Исторические отчёты о «переработано» описывают внесённые изменения, а не соответствие макетам. Полезные функциональные правки сохранять. Не запускать сборку на каждую мелочь; выпускать согласованный проверяемый блок.

### Device layout choice — More and reader scans

The user chose the single-column More concept with a correction for one-handed use. Keep Settings pinned directly above tab navigation, reachable on entry and after scrolling. Keep Download Queue at the top with actual active status. The remaining destinations scroll in tonal groups. For reader scans the user preferred the compact left preview concept. These decisions approve the layout direction; device acceptance is still open.

Radar layout approved: one cover card for one library title ahead, compact rows for two or three, three-row preview and searchable full list for four or more. Sort by last reading activity, count each library title once, and open its matching sources. Keep scan control at the bottom and allow inspecting active local pauses. Device acceptance open.

### Очередь загрузки — согласован правый вариант с правкой

Вверху краткая сводка, затем группа «Скачиваются» с источником, главой и прогрессом. Ниже — «Ожидают» со счётчиком в заголовке, без повторяющейся метки на каждой строке. Пауза и возобновление закреплены внизу. Ошибки выводятся отдельно при наличии. Макет согласован, изменения внесены в код; проверка на устройстве открыта.

### Ошибки обновления — согласован левый вариант с переключением

Основная группировка по источнику, под тайтлом причина сбоя. Заголовок группы сворачивает список. В меню доступна обратная группировка по ошибке с названием источника под тайтлом. Выбор сохраняется. Кнопка Радара внизу открывает существующий диалог работы с ошибками. Приёмка на устройстве открыта.
