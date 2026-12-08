# TakimiSU — дорожная карта разработки и полного аудита

Актуальность: 2026-12-08. Ветка: `fix/full-audit`. Последний подтверждённый контрольный билд: 158 ([CI #76](https://github.com/ivnavi78-wq/TakimiSU/actions/runs/48145098969)); все настроенные этапы CI прошли, публикация пропущена, проверка на устройстве открыта. Последняя опубликованная тестовая версия: 139. Не считать более новые контрольные APK опубликованными или установленными.

## 1. Источники истины и порядок работы

- Этот ROADMAP — последовательность этапов, зависимости, критерии приёмки, ближайшие действия и отложенные решения.
- [AUDIT_TODO.md](AUDIT_TODO.md) — полный реестр требований, найденных проблем, сценариев, контрольных точек и исторических решений. Не заменяется сокращённой картой.
- [AUDIT_FIX_QUEUE.md](AUDIT_FIX_QUEUE.md) — адресные задачи с ID, приоритетом, файлами, доказательствами коммитов, тестами и CI. Новые конкретные дефекты получают ID; мелкие правки не теряются в чате.
- При расхождении сверить текущий HEAD, фактический код, историю и результаты CI. Исторические записи не стирать; явно отмечать, что их сменило.
- После каждого блока обновить TODO, очередь и AUDIT_PROGRESS.md (A/I/V/C с доказательствами); ROADMAP обновлять при смене контрольной точки, приоритета, зависимостей или подтверждённого статуса. Для передачи в новый чат сначала прочитать все три файла и проверить HEAD/CI, затем продолжить с раздела 3.
- Порядок, утверждённый пользователем: стабильность → сохранность данных → сохранение функционала → приватность → модернизация архитектуры → производительность. P0 (потеря данных, безопасность) прерывает текущую работу; P1 — функциональность и архитектурные риски; P2 — оптимизация, UI и долг.
- Работа небольшими проверяемыми коммитами в `fix/full-audit`; master не трогать. Не останавливать пользователя на каждой мелочи: собирать логически связанные блоки до обоснованного CI, спрашивать только при критическом решении (несовместимость, риск данных, необратимые действия, изменение согласованного поведения). Перед очередной сборкой — сводка по коммитам с прямыми ссылками, рисками и ожидаемыми тестами.
- Уточнение пользователя: не собирать APK после каждого локального фикса или нескольких тестов. Накапливать несколько связанных подзадач/компонентов в крупный проверяемый блок; документация и небольшие безопасные исправления сами по себе не повод для CI. Продолжать ревизию, статические проверки и запись доказательств между сборками. Ранний контрольный билд оправдан при рискованной миграции БД/данных, существенной смене архитектуры или SDK, блокирующей ошибке компиляции либо когда дальнейшая работа действительно зависит от результата; перед сборкой объяснить необходимость и дать сводку. Не вводить произвольный лимит числа коммитов и не откладывать критические проверки ради редких билдов. Build 158 завершён успешно; следующие изменения накапливать крупным блоком.
- Обычный контрольный CI без публикации. Публикация тестового обновления только по отдельному явному решению; не заменять опубликованные артефакты. Сохранить package ID, подпись, данные, расширения и совместимость старых бэкапов.
- Минимум Android 16/API 36 (утверждено пользователем), Android 17 — основной реальный тест. Compile/target 36 до обоснованного изменения. Удалять только доказанно ненужные legacy-ветки Android 8–15, сохраняя аппаратные, WebView и ABI-фолбэки.

## 2. Прогресс без фиктивной точности

Единый реестр прогресса: [AUDIT_PROGRESS.md](AUDIT_PROGRESS.md) — стабильные ID рабочих пакетов, критерии приёмки, A/I/V/C, сводка по всем этапам и история срезов. Исторические записи этого файла остаются источником доказательств; не считать их второй раз как отдельные пакеты.

Актуальный расширенный срез v1 (Build 158): 85 пакетов во всём плане (83 до финального аудита включительно), A 69/85 = 81,2%, I 61/85 = 71,8%, V 40/85 = 47,1%, C 0/85 по строгим критериям полной приёмки. Это покрытие пакетов доказательствами, а не процент трудозатрат или готовности приложения. GPU post-audit отдельно. Ниже прежний показатель 24/30 сохранён только как исторический срез FIX_QUEUE.

Статусы этапов: не начат / исследуется / частично реализован / CI подтверждён для конкретного объёма / проверен на устройстве / закрыт по критериям. CI не доказывает прохождение всех сценариев и не закрывает этап автоматически.

Начальный измеримый срез: из 30 записей текущей FIX_QUEUE 24 (80%) имеют явный успешный CI для части реализации. 6 не имеют такого статуса. Счёт ведётся по ID и полю Status, не по количеству коммитов; частично исправленный ID учитывается только как наличие CI-доказательства. Ниже — покрытие зарегистрированных задач таким доказательством, НЕ процент завершённости направления.

| Направление | ID | CI / зарегистрировано | Покрытие | Состояние всего этапа |
|---|---|---:|---:|---|
| БД, бэкапы, восстановление | DB, BK | 15/15 | 100% | Частично; интеграция, целостность и совместимость открыты |
| Облачная синхронизация | SYNC | 3/5 | 60% | Частично; конфликты, протоколы, жизненный цикл |
| Сеть, Radar и миграция | NET, RAD | 3/3 | 100% | Частично; NET-01 частично подтверждён CI, большая область TODO вне этих ID |
| Приватность | PRIV | 2/2 | 100% | Частично; широкая инвентаризация не завершена |
| Архитектура и legacy | ARCH | 0/2 | 0% | Исследуется; есть реальные сравнения и патчи в TODO |
| Производительность, UI, GPU | PERF, UI, GPU | 1/3 | 33% | Частично; замеры, UI, GPU впереди |
| Итого по очереди | 30 ID | 24/30 | 80% | Не является готовностью приложения |

Историческое обоснование расширения реестра (процент полной готовности по-прежнему не определён): полный перечень уникальных проверок по функциям и Gemini ещё не сведён, нет полного device-отчёта. Для будущего расчёта: разбить этапы на уникальные проверяемые задачи, назначить критерии приёмки, считать отдельно долю реализованных, CI-подтверждённых и закрытых по всем критериям; публиковать знаменатель, дату и изменения объёма. Не приравнивать зелёный билд к исправлению всего приложения. Не превращать пользовательский smoke-test Build 139 в проверку всех функций.

## 3. Ближайшие действия — точка продолжения

1. [x] Проверен результат [CI #73 / Build 155](https://github.com/ivnavi78-wq/TakimiSU/actions/runs/48126916212), HEAD контрольной сборки [5310487](https://github.com/ivnavi78-wq/TakimiSU/commit/53104874700b3413d6e95b7ec4603f7ff29f2678). Все настроенные этапы прошли, доказательства записаны в TODO/FIX_QUEUE, публикация пропущена. Продолжить с пункта 2.
2. [ ] NET-01: ревизия вложенных read/write lock и восстановления read holds при отмене, детерминированные конкурентные тесты, освобождение Response, WebView renderer death/setup/cleanup, область cookie domain/path, безопасная авторизация. Уже изменены [e0bb1c5](https://github.com/ivnavi78-wq/TakimiSU/commit/e0bb1c59d883333d4db35cc47a793cb45b719f0a) и [55b8122](https://github.com/ivnavi78-wq/TakimiSU/commit/55b8122583e11c24a1ead19de797db9402f08a65); 100 ms — интервал опроса, не гарантия максимальной задержки при восстановлении внешних read holds. После CI #72 добавлены [ac370d8](https://github.com/ivnavi78-wq/TakimiSU/commit/ac370d8ef9fdca0711972d826c4f7aa0ea3ad258) (WebView setup/Android 12 legacy), [ca2fd5c](https://github.com/ivnavi78-wq/TakimiSU/commit/ca2fd5c75931710c71290223c67a5d70e7fb527f) (response cleanup), [58b62dc](https://github.com/ivnavi78-wq/TakimiSU/commit/58b62dcb8e1d4cb1777e716f13b126b125d05db6) (3 теста nested ownership). Build 155 / CI #73 прошёл; продолжить оставшиеся конкурентные и Android lifecycle/cookie сценарии без отдельного билда на каждый локальный фикс.
3. [ ] NET-02 / RAD-01: инвентаризация всех сетевых границ и триггеров автоматической миграции; старые persisted health/error flags, отмена, общие cooldown, дедупликация, справедливость reader/user/background. Проверить журнал миграции и сохранность внешних мостов при сбоях. После 155: [67efc79](https://github.com/ivnavi78-wq/TakimiSU/commit/67efc793f0d4b4d7b620f41e60c37ad36e041d79) сохраняет причину ошибки, [a017f60](https://github.com/ivnavi78-wq/TakimiSU/commit/a017f6074fec4079d0491d18a982b0ab29f147c1) исключает обёрнутую отмену/старые cooldown-сообщения; общая политика health и 24h TTL реализованы [932fdf6](https://github.com/ivnavi78-wq/TakimiSU/commit/932fdf6b1330d03fa81c60e75076468154208b11), [b43d9d6](https://github.com/ivnavi78-wq/TakimiSU/commit/b43d9d6644eca4afc87c536c845e5147aa0239b5), [f1eefa2](https://github.com/ivnavi78-wq/TakimiSU/commit/f1eefa20d6e2c176b80209bbb7bd9b9555d277eb); 5 тестов [8c436ec](https://github.com/ivnavi78-wq/TakimiSU/commit/8c436ecbc88ebbe0f9e82cdd0fa07773004eb3ad) ещё не запускались. Дальше active persisted deadlines/clock skew, все auto callers, journal/recovery.
4. [ ] Reader: проверить demand-ticket queue, отмену далёких страниц, ручной retry/forced reload без потери валидного кэша, app-scope cache lifetime, гонки закрытия архивов, bitmap/stream ownership; сопоставить с Mihon, SY, Komikku. Не заменять загрузчик целиком без доказанной выгоды. После 155: [afd9bad](https://github.com/ivnavi78-wq/TakimiSU/commit/afd9bad323dc8e9a9436adaa5fa4fded3de6d93b) учитывает body/cache write при reader activity и сбрасывает отменённые загрузки; [2dd387f](https://github.com/ivnavi78-wq/TakimiSU/commit/2dd387f9168fa30048922f0198ed8f20e02916ca) защищает cache cleanup. [22c5beb](https://github.com/ivnavi78-wq/TakimiSU/commit/22c5beb124858b55f40113fee522fc1e43914942) исправляет передачу wake-up при отмене потребителя очереди, [4efe300](https://github.com/ivnavi78-wq/TakimiSU/commit/4efe30001ffad3afd25a3fec95b06392456146b4) добавляет 3 теста. Дальше ручной retry, ownership и активная preemption; новые изменения ещё не компилировались, CI не запускать до накопления связного блока.
5. [ ] Контрольная сборка после связного блока сетевых/reader-изменений; затем вернуться к P0/P1 остаткам БД, бэкапов и sync. Если обнаружится P0, он получает приоритет над шагами 2–4.
6. [ ] Обновить отдельный план тестов на Android и приватные измерения; согласовать публикацию только когда накоплен проверяемый блок и риски описаны.

Накопление после 155 (продолжение): [cbf2eff](https://github.com/ivnavi78-wq/TakimiSU/commit/cbf2effad0670b161472a520033bf614435a4345), [f4aec1c](https://github.com/ivnavi78-wq/TakimiSU/commit/f4aec1c2a8c620bfdc43d5ca327f6b52b238811e), [4ac4c1f](https://github.com/ivnavi78-wq/TakimiSU/commit/4ac4c1f12d1c14fc88bfb724a92d7af7f028280b), [6a7f87e](https://github.com/ivnavi78-wq/TakimiSU/commit/6a7f87ec5ae760f2548ccf633841174e0141031d), [721377a](https://github.com/ivnavi78-wq/TakimiSU/commit/721377a5f955171a01ccc5106ad88932150774bf), [6f672ab](https://github.com/ivnavi78-wq/TakimiSU/commit/6f672abf8a6d75f000063369af01a23109c6878f) — принудительный retry и ownership очереди, проверка занятого cache editor, Webtoon ENOENT, три теста. [33d7584](https://github.com/ivnavi78-wq/TakimiSU/commit/33d758455eb2c9dc1eea02febc28e6552ed40aa7) — строгие чтения глав при автопочинке донора. Все новые изменения без CI. Следующая точка: оставшиеся авто/ручные repair callers, identity/coverage и generation ownership при recycle/cache save; контрольная сборка только после завершения связного блока или при критическом блокере. Старые файлы кэша заранее не удаляются, но сохранность при любом сбое DiskLruCache пока не доказана.

Контрольная точка после накопления: [9f6e1c6](https://github.com/ivnavi78-wq/TakimiSU/commit/9f6e1c653b8a4d26f8d381e8501c4a9172aa3f7d), [550a0d7](https://github.com/ivnavi78-wq/TakimiSU/commit/550a0d7278e8e4ddc36eb16519cf56b2341dc9fc), [e7836fa](https://github.com/ivnavi78-wq/TakimiSU/commit/e7836fa0c3dbc647691808132b96061dde1ce9b9), [bae53c0](https://github.com/ivnavi78-wq/TakimiSU/commit/bae53c07a0a22ae46973b6de0cc0788f4cd3475f) — ownership отложенного кэша, 4 теста; [64f5f83](https://github.com/ivnavi78-wq/TakimiSU/commit/64f5f8370b18ea771428bf9dc088b1f2efb83ce3), [5781489](https://github.com/ivnavi78-wq/TakimiSU/commit/5781489070b8b0a87f61eb1bba2fc83c19b0d74b), [d4e153c](https://github.com/ivnavi78-wq/TakimiSU/commit/d4e153c57af726ee6af4a9164d435c27473ac54e), [ae2cea6](https://github.com/ivnavi78-wq/TakimiSU/commit/ae2cea626c02de60989d1c2c6cba867199942b33) — сериализация и поколения загрузки главы, 4 теста; [9eff17e](https://github.com/ivnavi78-wq/TakimiSU/commit/9eff17e978572345da917c24e234ae3c7c98fae2), [c1b9086](https://github.com/ivnavi78-wq/TakimiSU/commit/c1b908680343f00fe77c2f36cca85c6ddf9dcd93), [937358e](https://github.com/ivnavi78-wq/TakimiSU/commit/937358e640af27a8f3edda8ca4c6e54faafcf04a), [ac328df](https://github.com/ivnavi78-wq/TakimiSU/commit/ac328df7e9d54489741b731ef40b200fb5c79bd8) — lifecycle архивов. С Build 155 написано суммарно 19 новых тестов; Build 156 без публикации успешно завершён (CI #74). Причина: накоплены связанные изменения Radar/сети/мостов/очереди и жизненного цикла ридера; продолжение без компиляции повышает риск. CI проверен: все 19 новых тестов явно PASSED в логе job 147719983201; 14 SQLite тестов, APK/подпись/артефакты подтверждены. Далее вернуться к оставшимся автоматическим repair/migration callers и Android modernization. Полная инвентаризация вызовов, отмена retired initialization, archive/device/cache races остаются открытыми.

Актуальная точка продолжения: [Build 156 / CI #74](https://github.com/ivnavi78-wq/TakimiSU/actions/runs/48134714845), e9a4eb1, 19/19 новых тестов PASSED по логу. Следующий блок — оставшиеся автоматические repair/migration callers, журнал и мосты, Android 16/17 (R7A), затем остатки reader/cache/WebView. Проверки на устройстве открыты. Исторические отметки о pending CI для блока 156 заменены этим результатом; общий прогресс 24/30 ID не означает готовность всего аудита.

После Build 156: [19606d7](https://github.com/ivnavi78-wq/TakimiSU/commit/19606d7a148520c7dc6520d63d4fcbff1c6749c4), [ae5b86f](https://github.com/ivnavi78-wq/TakimiSU/commit/ae5b86f47e7d438bbae8e4151df8344c98fe499a), [23fbdcb](https://github.com/ivnavi78-wq/TakimiSU/commit/23fbdcbceefe9ccefdc8cf26a8e12f493efb37f1), [e56151b](https://github.com/ivnavi78-wq/TakimiSU/commit/e56151b9123c2c96e17ac65b2f9bae54b25a7ad7) — fail-closed журнала, строгие чтения тайтлов и проверка донора при recovery, 4 новых теста (не запускались); [37850c7](https://github.com/ivnavi78-wq/TakimiSU/commit/37850c77316d444bb4e0daaa34d7601ea4fd23fc), [04d2b10](https://github.com/ivnavi78-wq/TakimiSU/commit/04d2b109d6989a4e0c9a8ab0da45bc1a31091e15) — отсутствие локального донора не равно поломке расширения, строгие чтения при ручной замене. [d3f7e31](https://github.com/ivnavi78-wq/TakimiSU/commit/d3f7e31081da02a16c9e26a7330b42dbe5d5d7fd) — R7A AND-01/03/05, пять недостижимых проверок SDK в ReaderActivity. Следующий шаг: merge duplicates, финальные транзакции/metadata races, repair evidence/auto callers, дальнейший legacy audit. Журнал повреждённого состояния не удалять автоматически, полноценный recovery UX и fault injection открыты. CI не запускать до связного блока.

Следующий накопленный блок после 156: [7df22c6](https://github.com/ivnavi78-wq/TakimiSU/commit/7df22c6b3b06f25c95b2890038d65fa5b07c39c7), [cfc709a](https://github.com/ivnavi78-wq/TakimiSU/commit/cfc709a2d0a3ec1b7221ebadab5558c4ba760a72), [4b22223](https://github.com/ivnavi78-wq/TakimiSU/commit/4b22223e471b747caeb154bd84c2d69eec68d0ae), [332d2aa](https://github.com/ivnavi78-wq/TakimiSU/commit/332d2aaa4035eedadfe1db4fd2c6a345db37505a), [7bceaa3](https://github.com/ivnavi78-wq/TakimiSU/commit/7bceaa3ffacdc86118683a04c7f3a2f823615bae), [204c3a0](https://github.com/ivnavi78-wq/TakimiSU/commit/204c3a0f44cd167db458f177ed0acb9e71488154), [77538bd](https://github.com/ivnavi78-wq/TakimiSU/commit/77538bd4ec3e875617d3d17c2230f18da38f278e), [a6df497](https://github.com/ivnavi78-wq/TakimiSU/commit/a6df49788a8b05788bc58db06c6612a6c374b91b) — транзакционные partial progress updates и финальное исключение дубля, четыре теста; [d733f73](https://github.com/ivnavi78-wq/TakimiSU/commit/d733f73b9f8964cde63249122cc8662de28f8756), [fcaa98f](https://github.com/ivnavi78-wq/TakimiSU/commit/fcaa98f8ddb1012c66162d123c13729b2ecb3e05), [68abb8c](https://github.com/ivnavi78-wq/TakimiSU/commit/68abb8c7ec0a0cd0422a3f2187bf6b20a8264efe) — nullable strict query для настоящего отсутствия строки; [0c17d97](https://github.com/ivnavi78-wq/TakimiSU/commit/0c17d9712870974d9bef84ff0a049710811a0b75) — AND-01/05 удалён pre-Android 12 splash workaround. CI pending. Дальше конкурентные metadata/history/track/category changes, внешние сторы/bridge journal и инвентаризация автоматических вызовов; проверка реальных транзакций и Android devices остаётся открытой. Не запускать отдельный билд только для cleanup.

Контрольная точка после Build 156: [5e86b3a](https://github.com/ivnavi78-wq/TakimiSU/commit/5e86b3ab536ef98985bf3aa177bc558f7faabc86), [3d633a4](https://github.com/ivnavi78-wq/TakimiSU/commit/3d633a40642c9eb0a6c55fb36074f524e42b5c82), [eb2e033](https://github.com/ivnavi78-wq/TakimiSU/commit/eb2e03346a220874117a74c6429873ffd3550ae0) — категории/заметки/даты/настройки; [04e085a](https://github.com/ivnavi78-wq/TakimiSU/commit/04e085a5fcb89048d3e5c6fbfd7589dc47844904), [6a8fd0f](https://github.com/ivnavi78-wq/TakimiSU/commit/6a8fd0f2dff883186af302ff80385a607afb19dd) — снимки трекеров; [2ad2153](https://github.com/ivnavi78-wq/TakimiSU/commit/2ad215344341fa32b14add94d3c7d35278895c01), [3e8e01d](https://github.com/ivnavi78-wq/TakimiSU/commit/3e8e01da18e044f872a29a2f3507c8b3dbf11eeb) — история; [9941444](https://github.com/ivnavi78-wq/TakimiSU/commit/9941444091e44aa780110c5b10ae88e4ca421c6d), [c9a9690](https://github.com/ivnavi78-wq/TakimiSU/commit/c9a969009811bb96f788357a8be93032ed02543f), [808ae82](https://github.com/ivnavi78-wq/TakimiSU/commit/808ae82c9e29d56f9ddfc3ff26dff7fca089cf09) — идентичность и отмена; [ab717f8](https://github.com/ivnavi78-wq/TakimiSU/commit/ab717f84b96b659749311615b8c9d9b7354d31bd), [9cbbdf9](https://github.com/ivnavi78-wq/TakimiSU/commit/9cbbdf9b08f0b2d4dfe544e7252ce051ab70e10f) — четыре JVM теста. Итого 40 коммитов с учётом документации и 12 новых тестов до workflow commit. Build 157 / CI #75 [упал на компиляции](https://github.com/ivnavi78-wq/TakimiSU/actions/runs/48142424152); [af022cb](https://github.com/ivnavi78-wq/TakimiSU/commit/af022cbb55b296da3bfccd00a7e110e022e16a05) исправляет ссылку SplashScreen, контрольный повтор необходим. Причина сборки: накопился существенный P0-блок миграций и транзакций, дальнейшие рискованные изменения до проверки нежелательны. После CI проверить фактические тесты, продолжить auto repair triggers, внешние bridge/journal recovery, R7A. Тесты реальной конкурентной работы SQLite/Android и атомарность внешних файлов не подтверждены.

**Актуальная точка продолжения: Build 158 / [CI #76](https://github.com/ivnavi78-wq/TakimiSU/actions/runs/48145098969), ca8f344.** Все 12 новых тестов PASSED по логу job 147756824574, 14 SQLite tests, regression/APK/signature/upload успешны, publication skipped. CI #75 исправлен без восстановления legacy-анимации. PROGRESS V=40/85 (47,1%), A/I=69/61, C=0. Следующий кодовый блок: инвентаризация automatic repair/migration entrypoints, конфликтующие tracker identities, внешние bridge/journal recovery и fault injection, R7A Android modernization. Не считать реальные транзакции и Android проверенными; P-022 остаётся V=0 до прямого теста. Старые pending-отметки по блоку 157/158 исторические. Не запускать CI ради документации.

## 4. Этапы, зависимости и условия приёмки

Этапы могут пересекаться: уже выполненные исправления не переделывать ради порядка строк. Для каждого сохранять ссылки на соответствующие подразделы TODO и ID очереди. Непроверенные пункты считаются открытыми.

### R0 — Базовая стабильность и инфраструктура (частично, непрерывно)

- [ ] Подтвердить сборку, подпись, тестовые отчёты, воспроизводимость зависимостей, корректность updater и upgrade path. Отдельно проверить Gradle lint/Android Lint, SQLDelight и release-вариант; не утверждать, что текущий CI включает lint.
- [ ] Свести inventory функций TakimiSU 1.0–2.6.3 и исходную Komikku-ревизию. Установить соответствие исходного архива, истории коммитов и экспорта Gemini; изучить непрочитанные части при доступности. Помечать источник дефекта: Takimi/Gemini, upstream или пока неизвестно.
- Приёмка: воспроизводимый контрольный APK, реестр функций и дефектов, traceability; последующие этапы используют этот реестр.

### R1 — Сохранность данных, БД и backup (P0/P1; частично)

- [ ] DB-01…12, BK-01…03: SQLDelight/SQLCipher, upgrade migration 50, индексы, триггеры, transactions/rollback, chapter identity, история и tombstones, атомарные JSON/настройки, relink merged children, snapshot consistency, ограничения памяти и SAF.
- [ ] Проверить native старые/новые .tachibk и отдельный Takimi JSON, portable metadata, все комбинации настроек, ошибку/отмену/повтор, восстановление на изолированной копии, а не поверх единственной рабочей библиотеки. Не удалять успешный старый бэкап при сбое нового.
- [ ] Проверить мосты, прогресс, историю, трекеры, закладки, заметки, оценки, пользовательские поля, категории, пресеты, скорости, переводчиков, марафон и заморозку; защитить оригинал при ошибке миграции.
- Приёмка: старый→новый upgrade и round trip без потерь, доказанное восстановление при сбое, отсутствие ложного успеха, synthetic fixtures и Android-тесты; непроверенные ограничения документированы.

### R2 — Облачная синхронизация и приватность (P0/P1; частично; зависит от R1)

- [ ] SYNC-01…05, DB-06/08, PRIV-01/02: конфликты и clocks, tombstones, tracker rebind, bookmark removals, mapping категорий, disabled options, лишние restore, WorkManager stop/restart, ETag/CAS, одновременная запись/создание и ошибки Drive/WebDAV/SyncYomi, heap и отмена блокирующего I/O.
- [ ] Использовать mock HTTP и изолированные тестовые аккаунты; не гарантировать CAS без поддержки сервера. Инвентаризация extension credentials, OAuth state/PKCE, cookies, preferences, crash reports, analytics, HTTP logs и путей передачи.
- [ ] Диагностика opt-in, только локально, агрегаты и монотонные длительности, исключение из backup/sync, отзыв согласия и очистка. Никаких названий пользовательских тайтлов, URL, аккаунтов, токенов, cookies, сырых логов в отчётах и репозитории.
- Приёмка: двусторонние конфликтные сценарии без тихой перезаписи, корректное выключение sync, приватные данные не утекают, согласие и UI проверены.

### R3 — Сеть и фоновые обновления (P1; активен)

- [ ] NET-01/02: общий limiter, shared host cooldown, Retry-After, типизированные причины, WebView и cookie lifecycle, отмена/приоритеты, bounded retries, extension ABI, offline/reconnect, request coalescing.
- [ ] LibraryUpdateJob / TakimiUpdateAccelerator: отмена и перезапуск, таймауты, circuit breaker, безопасные границы повторов, ручное и периодическое обновление, честные counts/status и экран ошибок.
- [ ] Не блокировать foreground чтение фоновыми auth-сбоями; реальные серверные ограничения сохранять. Не обещать отсутствие блокировок источников.
- Приёмка: тесты синтетического времени/конкуренции, реальные безопасные запросы на Android, отсутствие ложных маркеров поломки и утечек, сетевые лимиты соблюдены.

### R4 — Идентичность, Source Radar, мосты и миграция (P0/P1; частично; R1/R3)

- [ ] RAD-01 и подразделы TODO об identity, journal, duplicate merge, donor repair. Unicode, альтернативные названия, части/сезоны, CJK, авторы и тип произведения; слабые совпадения только как ручные предложения. Обязательный публичный regression case The King of Soloplay / Emperor of Solo Play, корейское название 솔플의 제왕, из обсуждения Gemini; не использовать приватные записи библиотеки как fixtures.
- [ ] Утверждённая demand-driven политика: автоматический поиск при ≤1 непрочитанной главе, реальном пропуске или подтверждённой проблеме; завершённые без пропусков не сканировать спекулятивно. Кэш и известные доноры первыми, сравнивать фактическое покрытие глав. Ручной и batch-поиск сохранить.
- [ ] Мост при временном отставании; миграция только при разрешённой автоматике и подтверждённой устойчивой непригодности основного источника, сначала same-source URL repair. Auth/Cloudflare/429/временная сеть не основания. Не пересекать radar network с обновлением библиотеки; обеспечить безопасную приостановку, возврат и восстановление журнала.
- [ ] Перенос без потери прогресса и дополнительных метаданных, проверка оригинала/назначения перед удалением favorite, конкурентное чтение, повтор после сбоя, reconciliation двух активных мостов, доноры и закрытые мосты, дубли и статистика.
- Приёмка: ложные совпадения и временные ошибки не меняют библиотеку; реальные пропуски, смена URL, миграция, откат и повтор успешно проверены на fixtures и Android.

### R5 — Планировщик, загрузки, библиотека и статистика (P1/P2; частично; R1/R3/R4)

- [ ] Smart scheduler / release prediction: корректные даты, cache identity/invalidation, автоокно, пропуски, отмена, WorkManager и process death. Уточнить состояние запуска умного планировщика на устройстве, не путать выключенную функцию с ошибкой.
- [ ] Smart-ahead: происхождение автозагрузок, ручные загрузки не удалять, проверка фактических файлов, Wi-Fi/заряд/место во время работы, доноры, повторы и прерывания.
- [ ] Auto-freeze, автокатегории, ручные блокировки, живые полки, жанры, перенос категорий/настроек. Library smart search, массовые дубли, фильтры и метаданные.
- [ ] Статистика чтения: монотонная длительность и календарные даты, streak/heatmap, объединение истории/доноров без двойного счёта, миграция и backup.
- Приёмка: функциональная матрица с восстановлением после перезапуска, без удаления пользовательских данных и неявных изменений настроек.

### R6 — Читалка, ресурсы, архивы и Text Cruise (P1/P2; частично; R3)

- [ ] Page queue/cache/lifecycle, prefetch/retry, cancellation, memory, bitmap, image streams, архивы/EPUB/PFD/пароли, sorting, закрытие и чтение, анимации, zoom/tiles.
- [ ] Фильтр баннеров/dHash: ложные совпадения, длинные изображения, edge/scanlator scope, backup и cache invalidation; не терять страницы/прогресс.
- [ ] Text Cruise — известный дефект, не главный текущий приоритет. Проверить реальную реакцию на текст, координаты после обрезки, плавное замедление до текста и возврат скорости, три уровня чувствительности, ложные срабатывания на рисунках/SFX; панель скорости, таймер сна, ETA, кнопки громкости, жесты, очередь анализа и закрытие читалки.
- [ ] Марафон, переходы глав/тайтлов, история, взаимодействие с мостами и миграцией. CPU scan enhancement/fallback, cache, memory и качество.
- Приёмка: Android manga/webtoon smoke + целевые сценарии, отмена и смена глав без зависаний/утечек; Cruise должен реально реагировать, а не просто иметь настройку.

### R7 — Наследие Tachiyomi и архитектурная модернизация (P1/P2; исследуется параллельно, крупные изменения после стабилизации)

- [ ] ARCH-01/02: установить точную Komikku-базу; трассировать изменения Mihon/Tachiyomi и промежуточных форков. Сравнить Komikku, Mihon, TachiyomiSY, Yokai, Kotatsu как независимый архитектурный ориентир; проверить реальные репозитории, ревизии и лицензии. Существующие сравнения backup/reader/network в TODO не равны полной проверке.
- [ ] Карта app/domain/data/core/source, DI, scopes/dispatcher/lifetime, module cycles, ownership, общие сервисы, storage/SQL, тестируемость. Выявить унаследованные ошибки и Gemini-код по фактам, а не по возрасту или авторству.
- [ ] Legacy API audit и зависимости на API 36, Android 17 runtime, foreground services, storage/SAF, WebView features, predictive back/edge-to-edge, manifest, extension ABI, APK size. Удалять только доказанно ненужное, без blanket rewrite.
- Приёмка: реестр архитектурных решений keep/adapt/reject с source SHA, критериями и измерениями; module/lint/CI/Android проверки; нет потери функциональности.

### R7A — Нативная модернизация под Android 16/17 (отдельное обязательное направление; ARCH-02, P1/P2)

Цель: не просто minSdk 36, а реальное упрощение и улучшение приложения для Android 16/17. Android 17 — основной телефон пользователя; Android 16 — поддерживаемый минимум. Не повышать compile/target автоматически, не удалять работающие фолбэки. Выполнять безопасные локальные улучшения в ходе соответствующих этапов R1–R8; закончить до R9.

Уже реализованные изменения (по TODO; исторические статусы отдельных тестов требуют актуальной проверки):
- [c5468a6](https://github.com/ivnavi78-wq/TakimiSU/commit/c5468a6): minSdk 36; compile/target остаются 36.
- [0982837](https://github.com/ivnavi78-wq/TakimiSU/commit/0982837): удалены старые ветки TLS и WebView на startup; per-process WebView setup сохранён. Conscrypt dependency пока сохранена.
- [ca725fd](https://github.com/ivnavi78-wq/TakimiSU/commit/ca725fd): современный updater, SigningInfo/PackageInfoFlags, foreground dataSync, сетевые ограничения; проверка подписи и fallback установки сохранены.
- [4ea6c8f](https://github.com/ivnavi78-wq/TakimiSU/commit/4ea6c8f): удалены устаревшие ветки сетевых условий LibraryUpdateJob; современный NetworkRequest, VPN и условия WorkManager сохранены.
- [2ecfca6](https://github.com/ivnavi78-wq/TakimiSU/commit/2ecfca6): убраны устаревшие READ/WRITE_EXTERNAL_STORAGE из manifest; необходимые SAF/media/extension permissions не удалять без аудита.

- [ac370d8](https://github.com/ivnavi78-wq/TakimiSU/commit/ac370d8ef9fdca0711972d826c4f7aa0ea3ad258): удалена недостижимая ветка Android 12 Samsung WebView pre-init; MIUI workaround сохранён. Исправлено освобождение WebView при ошибке настройки; CI #73 прошёл, device pending.

- [d3f7e31](https://github.com/ivnavi78-wq/TakimiSU/commit/d3f7e31081da02a16c9e26a7330b42dbe5d5d7fd): ReaderActivity, удалены пять недостижимых веток до API 36 (анимации открытия/закрытия, контраст навигации, старый запрос разрешения хранилища, display fallback); сохранены современные рабочие пути. CI/device pending, прирост скорости не измерен.

- [0c17d97](https://github.com/ivnavi78-wq/TakimiSU/commit/0c17d9712870974d9bef84ff0a049710811a0b75): удалён недостижимый pre-Android 12 splash exit workaround в MainActivity, системный splash сохранён; CI/device pending.

Дальнейшие работы (кандидаты, не утверждение о найденных дефектах):
- [ ] AND-01: инвентаризация SDK_INT, @RequiresApi, deprecated APIs, старых resource/manifest overrides, compatibility adapters, desugaring, dependencies и native ABI. Удалять только доказанно недостижимый или ненужный код; проверить module graph, extension ABI и APK size.
- [ ] AND-02: WorkManager, foreground services, dataSync timeout, ограничения фона, process death, энергопотребление, уведомления и restart/cancellation на Android 16/17. Не ослаблять ограничения системы и источников.
- [ ] AND-03: современный storage/SAF, scoped storage, файловые разрешения, FileProvider, APK installer/signing/update, atomic storage. Сохранить старые бэкапы, скачанные главы и миграцию установленного приложения.
- [ ] AND-04: WebView feature detection, networking/TLS, cookies и изоляция расширений; оценить legacy Conscrypt/AndroidX только после проверки всех потребителей. Не заменять capability checks проверкой версии ОС.
- [ ] AND-05: edge-to-edge, system insets, predictive back, navigation, gesture handling, lifecycle/rotation, reader full-screen, доступность и поведение на Android 17.
- [ ] AND-06: современный графический и memory pipeline, аппаратное ускорение, decoding/Bitmap lifecycle, AGSL/RenderEffect в рамках R10; сравнить CPU/GPU, сохранить fallback. Не считать полноценный новый графический движок обязательным.
- [ ] AND-07: исследовать Android 17 runtime и доступность стабильного SDK/toolchain, затем предложить обоснованное изменение compile/target с перечнем behavior changes, тестов и рисков. До проверки сохранить 36; новые API внедрять только при реальной пользе и совместимости с минимумом 36.
- [ ] AND-08: измерить startup, memory/GC, CPU/battery, reader jank, APK size до/после на сопоставимой нагрузке; lint NewApi, merged manifests, extension compatibility, CI, upgrade/backup и device checks. Использовать только приватные агрегаты.

Приёмка: реестр удалённых legacy paths и внедрённых современных APIs с SHA, доказательства совместимости API 36 и реальной работы на Android 17, результаты измерений и отсутствие потери функциональности. AND-01…08 — подзадачи ROADMAP, не новые записи FIX_QUEUE: переносить конкретные найденные дефекты туда с доказательствами. Прогресс отдельно от общего архитектурного аудита; численный процент пока не определён.

### R8 — Производительность и полировка (P2; частично; после базовой стабильности)

- [ ] PERF-01/UI-01: воспроизводимый baseline до оптимизации и одинаковая нагрузка после. Startup, update phases, eligibility/attempted/completed/deferred/error counts, duration, throughput, memory/GC, CPU/battery/thermal, reader frame times/jank, download/cache/database.
- [ ] Пользовательский сценарий — библиотека порядка 1813 тайтлов, четыре источника; использовать агрегаты или синтетическую модель без публикации состава. Не сравнивать разные сети/нагрузки как одинаковые; прежние 10–15 минут обновления — приблизительное наблюдение, не бенчмарк.
- [ ] UI локализация новых сообщений, диагностики, ошибок и restore/cooldown; доступность и consistency. Проверить regressions на Android 16/17.
- Приёмка: измеренные изменения с методикой и погрешностью/условиями, отсутствие ухудшения приоритетных свойств.

### R9 — Финальный аудит и выпуск (не начат как единая приёмка; R0–R8)

- [ ] Проверить всю историю fix/full-audit, оригинальные функции, экспорт Gemini и регрессии; разрешить все P0/P1 или явно согласовать неприемлемые к выпуску ограничения. Открытые критические риски блокируют стабильный выпуск.
- [ ] CI: SQLite, regression, compile/test/lint, optimized APK, подпись; подтверждённые отчёты, clean install и upgrade, rollback/backup, extensions, сеть, Radar, sync, библиотека, reader, downloads, scheduler и настройки на целевой платформе.
- [ ] Приватный device-отчёт, матрица проверок, открытые риски и планы; только отдельное решение о публикации. Не объявлять stable/master merge автоматически.

### R10 — После аудита: целевой GPU pipeline (GPU-01; отложен)

- [ ] Не блокирует финальный аудит само по себе: текущий CPU/Android/Skia/SSIV pipeline сначала сделать корректным. Измерить effects off/current CPU/AGSL RuntimeShader/RenderEffect, FPS p50/p95/p99 frame-time, jank, latency, peak graphics/process memory, battery/thermal и качество.
- [ ] Прототип GPU для тональных эффектов/резкости, preserve tiles/zoom/animated/alpha/color space, оригинал/CPU fallback; seam/gap detection — отдельная задача контентного анализа. Полноценный OpenGL/Vulkan/custom engine только если измерения покажут конкретный предел платформы и будет принято отдельное решение. Не удалять работающие фолбэки.
- Приёмка: воспроизводимый выигрыш без потери качества и совместимости. Новые функции добавлять после проверки базового функционала, а не маскировать ими старые баги.

## 5. Device-проверки, которые нельзя заменить CI

| Группа | Что подтвердить | Статус |
|---|---|---|
| Build 139 | запуск на Android 17, библиотека, чтение/прогресс, расширения, поиск, обновление, уведомления | Частичный пользовательский smoke-test; в TODO также сообщалось о восстановившемся источнике и чтении старого/нового бэкапа, точные сценарии/артефакты требуется сверить; не считать полным restore |
| Upgrade / DB | обновление поверх установленной версии, миграция 50, SQLite/SQLCipher, сохранность всех данных | Открыто |
| Backup | старый/новый native и Takimi JSON, isolated restore, сравнение метаданных, cancellation, SAF | Открыто |
| Network / Radar | recovered source, reader vs background auth, cooldown, same-source repair, donor и миграция, отказ/rollback | Частичные наблюдения; целевая проверка открыта |
| Sync | изолированные аккаунты, конфликт/удаление/перезапуск, privacy | Открыто |
| Scheduler / reader | умный планировщик, загрузки, Cruise, марафон, архивы и фильтры | Открыто |
| Performance | одинаковая нагрузка, aggregate-only opt-in diagnostics, Android 16/17 | Открыто |

## 6. Правила отчёта и передачи работы

Каждый блок: список коммитов со ссылками и назначением, что исправлено, что только исследовано, тесты (фактически запущенные отдельно от написанных), результат CI/артефакт/публикация, ограничения, следующий шаг. «Доверяй, но проверяй»: ссылки не являются заявлением о криптографической подписи коммитов. Перед закрытием задачи сверить код и критерий; если CI прошёл лишь частичный фикс, оставить остаток открытым.

При новом чате: не восстанавливать прогресс по памяти и не считать этот файл неизменяемым. Сверить актуальные три документа, ветку, HEAD и CI; последний результат пользователя записать как пользовательскую проверку, отдельно от результатов CI. Если нужный экспорт или артефакт недоступен, указать это и не заявлять, что он изучен. Обновить точку продолжения и действовать до следующего оправданного контрольного билда.
