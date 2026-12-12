# Проверки без телефона и первые замеры R10 · 12 декабря 2026 года

Ветка `fix/build187-feedback`, проверенная ревизия [`106df56a3`](https://github.com/ivnavi78-wq/TakimiSU/commit/106df56a39ca186f521f2652aa6cade9735652e1). [23 коммита](https://github.com/ivnavi78-wq/TakimiSU/compare/de22aa1bc91ca7ba0ce2395b12c3317d5a8f351c...106df56a39ca186f521f2652aa6cade9735652e1) с момента записи по Google Drive. В блок вошли 38 файлов рабочего кода, 4 файла JVM-тестов и 9 файлов Android-тестов. Отдельно изменены тестовое окно, процессы CI, сценарии и карта истории.

Полный план **70,3% → 74,9%**, основной **72,0% → 74,8%**, R10 **79,2%**. Принято **20 из 85** пакетов. Подробные критерии есть у всех 85 пакетов. Шкала и веса сохранены. Полностью приняты P-021 и P-042. В реестре A=85, I=82, V=84, C=20. Открыты 19 P0, 35 P1 и 9 P2 основного плана. Это пакеты без полной приёмки. Рост включает разбор работ и инструменты проверок.

[Verify №107](https://github.com/ivnavi78-wq/TakimiSU/actions/runs/49005724487) на [`106df56a3`](https://github.com/ivnavi78-wq/TakimiSU/commit/106df56a39ca186f521f2652aa6cade9735652e1) прошёл 712 JVM-тестов без ошибок и пропусков, 50 проверок SQLite и четыре теста карты истории. Lint без ошибок, предупреждений 185, подсказок 1. [Android №39](https://github.com/ivnavi78-wq/TakimiSU/actions/runs/49005724438) прошёл по 64 сценария на API 36 с 4 КиБ и API 37 с 4 и 16 КиБ. [Машинная сводка](ci-results/feedback-r10.json) содержит идентификаторы ревизий, контрольные суммы отчётов, имена сценариев и результаты. [Карта 61 коммита](legacy-map.md) охватывает 29 групп ранней истории, отдельно отмечено снятие OCR в 2.0. `python3 scripts/check_audit_history.py --require-acceptance` по-прежнему возвращает ненулевой код при незакрытых пакетах. Обычная проверка выводит их список.

После 2.6.3 до проверенного SHA в Git ещё 2163 коммита. По `git log --format=@@%H --name-only 7459f5c97..106df56a3` в 1412 записях менялись файлы src/main или src/commonMain, в 282 — тесты src/test, src/commonTest или src/androidTest, в 565 — реестры и документация. Группы пересекаются. Между этими срезами различаются 827 путей. Это инвентаризация изменений. Содержательная сверка всех функций после 2.6.3 и полной выгрузки Gemini остаётся открытой.

## Перенос, восстановление и чтение

- **P-020 и P-022**. Сохраняли по паре тайтлов на каждой из пяти стадий журнала, принудительно останавливали процесс, дважды запускали восстановление. Отдельно SQL-триггер прерывал снятие дубля с полки. После отката обе записи оставались избранными. Повтор сохранял разные заметки «chapter 12» и «chapter 120», добавленный вручную абзац и метку страницы. Снимки локальных данных сверяются до и после финальной записи. Нельзя исключить две противоположные правки в одну секунду. Между файлами и БД нет общей транзакции.
- **P-021**. В новом JSON записана группа перевода. Для старой схемы оставлено строгое совпадение уникальной ссылки главы в пределах источника и тайтла. Два источника с одинаковыми URL получили новые идентификаторы тайтлов и глав. Смена группы отклонила только неподходящую привязку. Повторный импорт сохранил обе метки. При одинаковом времени конфликт подписей прерывает запись пакета меток. Дополнительно проверены логическое покрытие, закладки и смещение целых и разделённых глав. Сценарии используют изолированные записи источников.
- **P-042**. Сопоставлены решения [пяти проектов](r7-architecture.md). Тест проверил отсутствие тайтла, кнопку повтора, порядок и ранг 53 результатов, запоздалую загрузку, смену подбора и сброс заголовка. Опубликованные результаты теперь разбиваются на страницы без повторного разбиения всей выдачи при каждом переходе. Реальный удалённый каталог не требуется для этого сценария.
- **P-032 и P-039**. Устаревший ответ не затирает свежую страницу после очистки. Раздельно проверены параллельная очистка, отмена и обрезанный временный файл с последующим декодированием. Остался случай полного диска. При неопределённом формате обработка пропускается. Проверены GIF с двумя кадрами, прозрачность, Display P3, длинный JPEG 384 × 4097, отмена и повтор. Поддержка gain map защищена проверкой в коде, визуальной проверки HDR не было.
- **Android и интерфейс**. Календарь использует ширину текущего окна Compose. Сокращены копирования списков при сворачивании групп и упаковка примитивов в частых обновлениях. Учитываются ночные интервалы блокировки и вложенные диапазоны, проверка дня недели относится к текущему локальному дню. Для четырёх входов поиска заново создаётся явный запрос с текстом и при наличии фильтром.
- **PRIV-02**. Проверены запись текущей сводки с локальными идентификаторами и историей, отсутствие данных диагностики в двух вариантах бэкапа и параметрах sync, очистка при отключении и повторном запуске. При отзыве согласия во время записи экспорт останавливается. В выбранном документе могут остаться уже записанные байты. Приложение не объявляет успех и не удаляет чужое содержимое. Расхождение между исходным критерием одной сводки и локальным сравнением нескольких запусков оставлено открытым.

## Бэкап и очередь

Тестовый DocumentsProvider работает в другом процессе. Проверялись короткая запись, подмена байта, лишние данные, недоступное чтение, отказ открытия и сохранение стороннего содержимого. Сформирован архив с 1813 тайтлами и 1812 главами, повторно декодирован и сверен. Время создания включает проверку закрытого архива. Отдельное декодирование входит в период замеров кучи. PSS измерен после декодирования. Максимум по выборке не гарантирует точного пика. Для JVM дополнительно проверены 2000 × 32 главы.

| API / КиБ | Создание, мс | Куча до / максимум проб / после, КиБ | Проб | PSS, КиБ | Очередь | Вся очередь, мс | Последние 541, мс |
|---|---:|---:|---:|---:|---:|---:|---:|
| 36 / 4 | 725 | 7232 / 9240 / 8852 | 43 | 184585 | 1805/1805 | 387564 | 189386 |
| 37 / 4 | 1035 | 7740 / 9844 / 9264 | 58 | 187833 | 1805/1805 | 388442 | 189907 |
| 37 / 16 | 629 | 7432 / 9272 / 7896 | 39 | 193459 | 1805/1805 | 277811 | 115412 |

Очередь измеряется отдельно на имитации источников с заданной задержкой. Режимы различаются по конфигурации, результаты не позволяют оценить скорость реального сервера. С выбором Drive без OAuth и с отключённой синхронизацией прошли по 80 из 80 записей.

## R10 · GPU-01 и P-055

Изолированное окно debug. Три круга с разным порядком режимов на одном синтетическом непрозрачном sRGB-рисунке 384 × 513. Каждый режим проходит пять прогревочных кадров и 36 принудительных перерисовок за круг. OFF показывает исходник, CPU — уже обработанную страницу. Разовая резкость измерена отдельно, пять проходов. Медианы ядра CPU по конфигурациям равны 1,60, 1,58, 1,24 мс в порядке таблицы. AGSL применяет RuntimeShader к исходной текстуре, EFFECT — RenderEffect к отрисованному слою. Пропуск срока определяется по полю DEADLINE каждого полученного FrameMetrics. Число подтверждений отрисовки в секунду в JSON не равно частоте показа экрана.

| API / КиБ | Режим | Время кадра p50 / p95 / p99, мс | Поздно / измерено | Потеряно отчётов | PSS, КиБ | Графика, КиБ | Макс. ошибка 1× |
|---|---|---:|---:|---:|---:|---:|---:|
| 36 / 4 | OFF | 27,38 / 38,14 / 50,63 | 74/105 | 0 | 211262 | 0 | 0 |
| 36 / 4 | CPU | 33,49 / 52,49 / 59,08 | 72/104 | 0 | 212022 | 0 | 0 |
| 36 / 4 | AGSL | 33,53 / 36,54 / 50,22 | 84/104 | 0 | 212930 | 0 | 1 |
| 36 / 4 | EFFECT | 50,15 / 50,81 / 53,78 | 105/105 | 0 | 213762 | 0 | 1 |
| 37 / 4 | OFF | 31,48 / 41,65 / 50,32 | 73/105 | 0 | 214172 | 0 | 0 |
| 37 / 4 | CPU | 33,49 / 41,52 / 52,33 | 76/104 | 0 | 214876 | 0 | 0 |
| 37 / 4 | AGSL | 33,63 / 50,16 / 52,96 | 85/105 | 0 | 215805 | 0 | 1 |
| 37 / 4 | EFFECT | 50,17 / 51,59 / 56,27 | 104/105 | 0 | 216705 | 0 | 1 |
| 37 / 16 | OFF | 21,26 / 37,98 / 42,93 | 54/104 | 0 | 215085 | 0 | 0 |
| 37 / 16 | CPU | 19,76 / 35,56 / 39,17 | 56/105 | 0 | 218802 | 0 | 0 |
| 37 / 16 | AGSL | 31,17 / 34,13 / 37,20 | 75/104 | 0 | 224847 | 0 | 1 |
| 37 / 16 | EFFECT | 33,89 / 50,13 / 50,21 | 98/103 | 0 | 217990 | 0 | 1 |

Значения памяти — максимумы шести проб на режим. Системный счётчик graphics на эмуляторах вернул нули, поэтому расход видеопамяти по нему оценить нельзя. Независимый расчёт резкости по целым числам сверяется со всеми пикселями штатного CPU-фильтра. В отдельном прогоне при 2× окно сдвинуто так, что обе границы фрагментов видны. Числа ниже показывают, у скольких пикселей хотя бы один канал отклоняется более чем на единицу из 255. Контроль сверяет увеличенный CPU с расчётом координат.

| API / КиБ | Контроль | Без фильтра | AGSL | RenderEffect | 4 фрагмента | С перекрытием 1 px |
|---|---:|---:|---:|---:|---:|---:|
| 36 / 4 | 0 | 100634 | 0 | 96920 | 2448 | 0 |
| 37 / 4 | 0 | 100634 | 0 | 96920 | 2448 | 0 |
| 37 / 16 | 0 | 100634 | 0 | 96920 | 2448 | 0 |

**Решение по R10** — сохранить текущий путь чтения. При 2× RenderEffect после масштабирования меняет результат фильтрации на 96 920 из 196 992 пикселей сверх допуска. AGSL по исходным координатам без полей даёт 2448 таких пикселей у швов. Один соседний пиксель с каждой стороны устраняет отклонения сверх допуска на трёх конфигурациях. Для дальнейших опытов годится вариант с перекрытием. Стабильного преимущества по времени кадра на SwiftShader не обнаружено. Решение о внедрении отложено до замеров на физическом GPU с реальным масштабированием, расходом энергии и температурой. Ни один из двух пакетов R10 полностью не принят.

Исходные данные для повторного расчёта через `python3 scripts/check_scan_rendering.py` — [API 36, 4 КиБ](ci-results/scan-api-36-page-4096.json), [API 37, 4 КиБ](ci-results/scan-api-37-page-4096.json) и [API 37, 16 КиБ](ci-results/scan-api-37-page-16384.json). В них только тайминги, ошибки пикселей и состояние синтетического теста.

## Проверки, которые пришлось исправить

В [№35](https://github.com/ivnavi78-wq/TakimiSU/actions/runs/48998432389) отмена записи прерывалась до ожидаемого шага. Тест создаёт пустой файл MediaStore до начала записи. В [№36](https://github.com/ivnavi78-wq/TakimiSU/actions/runs/48999780733) и [№37](https://github.com/ivnavi78-wq/TakimiSU/actions/runs/49000777922) возвращаемое значение логирования мешало JUnit запускать весь класс переноса. Тип результата всех шести методов теперь задан явно. В №36 на 16 КиБ один сценарий ожидания WorkManager превысил 240 секунд, причина не установлена. В №37 при повороте обнаружена гонка в тестовом сборе кадров. Отписка и создание снимка теперь выполняются в очереди обработчика кадров. На [№38](https://github.com/ivnavi78-wq/TakimiSU/actions/runs/49002385205) прошло по 64 сценария на трёх конфигурациях, включая повтор ранее истёкшего ожидания на 16 КиБ без увеличения лимита. После этого изменения касались только тестового сбора кадров и запуска Verify. Прежние красные прогоны не засчитывались за успешные сценарии итогового SHA.

## Что остаётся

В коде открыты устойчивость журнала при обрыве самой записи, одновременные правки в нескольких хранилищах, согласованный снимок бэкапа, зависание провайдера и нехватка места, а также полная проверка меню и доступности. Внешние условия — выгрузка Gemini для сверки, OAuth-клиент проекта и реальный обмен Google Drive, подписанная установка и откат, физический экран, графический процессор, нагрев и расход батареи.

Публикации и слияния нет. В канале обновлений остаётся [№200](https://github.com/ivnavi78-wq/TakimiSU/releases/tag/takimi-dev-200). Исправление очереди при недоступном Google Drive и текущий блок остаются в feedback до следующей сборки. Вход в Drive требует клиента OAuth.

## Коммиты по порядку

| SHA | Изменение |
|---|---|
| [`7fa4fa1a0`](https://github.com/ivnavi78-wq/TakimiSU/commit/7fa4fa1a045f0e3374f6f5883e1416aad5c32ccc) | Verify closed backup and diagnostic files and keep replacement documents on open failures |
| [`c57bfa5ab`](https://github.com/ivnavi78-wq/TakimiSU/commit/c57bfa5abf41599efc00708d201b1f0f65ef4c24) | Retire in-flight chapter cache editors when clearing and reject truncated disk entries |
| [`4dffe8636`](https://github.com/ivnavi78-wq/TakimiSU/commit/4dffe8636a321f75a07541f19c3db193c5522b24) | Preserve wide gamut and HDR scan sources and batch monochrome mapping in bounded blocks |
| [`ce5b3b4bc`](https://github.com/ivnavi78-wq/TakimiSU/commit/ce5b3b4bc4e297d27397263fad65c574bc4d5a2c) | Revalidate local edits before retiring a source and merge complete note paragraphs only |
| [`6554fac1b`](https://github.com/ivnavi78-wq/TakimiSU/commit/6554fac1b3e6fd270b460fd250984ee0e89c0425) | Exercise SAF failures and interrupted metadata transfer across process restart |
| [`30493d5f5`](https://github.com/ivnavi78-wq/TakimiSU/commit/30493d5f526501b753606c6f9fb443df6c6cc715) | Measure reader sharpening with CPU, AGSL and RenderEffect on Android 16 and 17 |
| [`9e11d3aa8`](https://github.com/ivnavi78-wq/TakimiSU/commit/9e11d3aa838c4101eadb3cf22a209afde61a21f3) | Recheck duplicate ownership and preserve distinct notes and page labels on retry |
| [`f707ee27b`](https://github.com/ivnavi78-wq/TakimiSU/commit/f707ee27b843d080d2a6be50198239ccb91b621b) | Bind exported page marks to the scanlation group and preserve equal-time label conflicts |
| [`7a064e3f4`](https://github.com/ivnavi78-wq/TakimiSU/commit/7a064e3f43a357e010ec2d79a410f1e689a06f75) | Exercise truncated cache edits, long and wide-gamut scans and a verified 1813-title SAF backup |
| [`46b0ead3c`](https://github.com/ivnavi78-wq/TakimiSU/commit/46b0ead3c583f5bfe21998b85bea9ace3ca11cab) | Page ranked recommendations once and discard stale headers on refresh |
| [`d38342ac6`](https://github.com/ivnavi78-wq/TakimiSU/commit/d38342ac6918b32ea4e419cbf86f18cd98dce020) | Trace 61 TakimiSU changes to active code and report pending audit acceptance in Verify |
| [`a7b186fbb`](https://github.com/ivnavi78-wq/TakimiSU/commit/a7b186fbb2348af53b4dc917abe68552afaaf07c) | Preserve animation and unknown headers through scan, banner and page transforms |
| [`c78de4885`](https://github.com/ivnavi78-wq/TakimiSU/commit/c78de488554a20522ba735bc20e74d47ae494a25) | Materialize the pending MediaStore document before exercising mid-write cancellation |
| [`9c26da018`](https://github.com/ivnavi78-wq/TakimiSU/commit/9c26da0183474d50060b3924440c43965c4e9ce9) | Measure 2x zoom and tile seams before and after a one-pixel shader overlap |
| [`5d852338e`](https://github.com/ivnavi78-wq/TakimiSU/commit/5d852338ec0df7a588784bd4327af5b9f87bbff2) | Exercise portable import after both owners and chapters change IDs and sample archive heap |
| [`7566a8eb8`](https://github.com/ivnavi78-wq/TakimiSU/commit/7566a8eb854123d06eea90a49c79b09aaee590d6) | Respect overnight biometric windows and detect contained or overlapping time ranges |
| [`8798c1da6`](https://github.com/ivnavi78-wq/TakimiSU/commit/8798c1da6e54ccaf8648a00e691af633415de8bf) | Use live Compose window bounds and reduce allocations while folding groups and updating reader controls |
| [`8a5cffad9`](https://github.com/ivnavi78-wq/TakimiSU/commit/8a5cffad940ced661803f230761bf4306abe0d71) | Route declared search actions through a fresh explicit intent with just the search fields |
| [`275b100f3`](https://github.com/ivnavi78-wq/TakimiSU/commit/275b100f355ab28bf9f76953b799d64be6ab2ee2) | Handle diagnostic consent withdrawal during export and verify report isolation across restart |
| [`9ac41a3f3`](https://github.com/ivnavi78-wq/TakimiSU/commit/9ac41a3f3b356276ed308f0cf614363f35b23473) | Invalidate in-flight page responses before network return and skip active cache files on clear |
| [`20d02d499`](https://github.com/ivnavi78-wq/TakimiSU/commit/20d02d499062b81d3dc35899aeb7d6b41012f71d) | Keep all transfer instrumentation tests void regardless of their final expression |
| [`a8e836202`](https://github.com/ivnavi78-wq/TakimiSU/commit/a8e8362021e17df02ed106309218d616b7feaefe) | Freeze frame samples on the callback looper before analysing rotation and scan rendering |
| [`106df56a3`](https://github.com/ivnavi78-wq/TakimiSU/commit/106df56a39ca186f521f2652aa6cade9735652e1) | Verify the complete feedback snapshot with frame capture isolation |
