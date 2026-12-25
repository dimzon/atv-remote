# Протокол tvQuickActions (HTTP API) — восьмой протокол

> Статус: спецификация по декомпилу + **живая проверка 2026-12-25 на .21** (tvQA 3.7.0,
> демон 15000); клиент реализован: `core-protocol/TvqaClient.java` + `RemoteTvTvqa.java`
> (JVM-тест `RemoteTvTvqaLoopbackTest`, живой прогон FocusBoard B1→B2→B1).

tvQuickActions (автор vodik7 / Oleksandr Hamlii, домены `tvdevinfo.com`) — приложение-агент,
которое пользователь **сам ставит на бокс**. Начиная с 3.7 оно умеет поднимать на боксе
сетевой API, которым можно управлять снаружи: клавиши, тач/свайпы, скриншоты, shell.
Для Пассатижей это потенциальный транспорт «восьмой протокол»: если на боксе стоит tvQA,
наш пульт может работать через его HTTP API без ADB и без сопряжения.

Два examined-образца:
- **Pro 3.7.0 (4050)** — из Telegram; крэк (testkey + MT Signature Killer), для изучения
  устройства протокола 3.7-ветки годен, как целевая платформа не рассматриваем.
- **Direct 3.10.0 (443)** — оригинал (подпись `CN=Oleksandr Hamlii, O=tvDev, C=UA`).
  Декомпилы: `analysis/tvquickactions/jadx-out` (3.7) и `jadx-out-direct` (3.10),
  полный отчёт — `analysis/tvquickactions/report.md` (локальные каталоги, в git не входят).

## Условия работы

Сервер **выключен по умолчанию** — владелец должен сам включить его в настройках tvQA.
Включить remotely мы не можем (прав нет, и не нужно): это условие поддержки, пишем в
подсказку подключения.

| Версия | Что включает владелец | Чем слушает | Дефолтный порт |
|---|---|---|---|
| 3.10 | «HTTP Server» (`http_server_enabled`) | Java `HttpApiServer` в процессе приложения (класс `U3.C0570s2`) | **7878** (`http_server_port`) |
| 3.10 | опция «ADB Speed Up» (`use_adb_speed_up`) | демон `app_process` (`dev.vodik7.tvquickactions.server.Server`, процесс `:i`), Binder `dev.vodik7.tvquickactions.IServer` | — |
| 3.10 | + «Listen on legacy port 15000» (`http_server_enable_legacy_port`) | второй акцептор того же HttpApiServer («HttpApiServer-LegacyAcceptor-15000») | 15000 |
| 3.7 | «ADB Speed Up» | демон app_process с HTTP-сервером в нативе | 15000 |
| 3.7 | (опция) сырой TCP-пульт | `A3.f` в приложении, `new ServerSocket(port)` — все интерфейсы | **19010** |

Сокеты HTTP на всех интерфейсах (`new ServerSocket(port, 128)`), **аутентификации нет**
ни в 3.7, ни в 3.10 — единственная проверка: на 15000, если легаси-порт не разрешён,
ответ `{"error":"legacy_port_disabled"}`. HTTP plaintext.

Семантика флагов 3.10 (`C0497a0.s()`): сервер стартует, если включён хотя бы один из
`http_server_enabled` / (`use_adb_speed_up` + legacy) / (`use_adb_speed_up` без legacy —
режим совместимости без открытия портов?). Все три дефолтно false.

## Обнаружение

mDNS tvQA не объявляет (только их ADB-discovery `_adb-tls-connect/_pairing._tcp` — это
не про их API). Схема для Пассатижей — как для ADB: скан подсети / ручной IP, порты
**7878, 15000**, fingerprint:

- `GET /api/app-info` (3.10) → JSON с ключами `canPair`, `adbBackend`, `isBinderAlive`,
  `isServiceConnected`, `isDebuggingEnabled`, `discoveredPort`, `discoveredIp`,
  `panelMode` — уникальная сигнатура tvQA;
- `GET /ui` → их веб-пульт (`assets/webui/index.html`);
- `GET /` → тот же index.html.

404/connection-refused → не tvQA. Порт владельцы могут менять — в карточке устройства
нужно поле порта (как у нас уже сделано для ADB custom port).

## Legacy HTTP-эндпоинты (GET, 3.7 и 3.10)

Формат: `GET /имя?ключ=значение&…`, ответ `text/plain; charset=utf-8`, ошибки —
тело `@@ERR@@:<код>:<текст>`. Обслуживает демонная сторона: Java-роутер (`C0570s2.w0`)
склеивает `путь?query` и передаёт в Binder `IServer.P0()` (транзакция 1) → в демоне
`nativeDispatch(6, …)` (нативный парсер, имена параметров в либе закодированы).
Ниже — параметры, подтверждённые артефактами разработчика (строители URL в клиенте 3.7,
плейсхолдеры их веб-пульта 3.10, парсер их TCP-пульта 3.7).

| Эндпоинт | Параметры (подтверждённые) | Примечание |
|---|---|---|
| `/keyevent` | `keycode=<int>` (Android keycode), `action=<0 DOWN\|1 UP>` | из веб-пульта: `keycode=24&action=0` (DOWN) / `action=1` (UP). Остальные ключи парсера (см. TCP-протокол 3.7): `device`, `repeat`, `source`, `scancode`, `flag`, `long`, `meta`, `delay` |
| `/swipe` | `action=<MotionEvent action>`, `x`, `y` (пиксели экрана), `x2`, `y2`, `id`, `dur`; плюс `source`, `button`, `scroll`, `ax`, `ay` | **подтверждено на .21** (см. ниже): action 0=DOWN / 2=MOVE / 1=UP; `source=8194` (SOURCE_MOUSE) → hover/button/scroll! |
| `/touch` | как `/swipe` (тот же парсер) | одноместный тач |
| `/task` | `screenState=<int>` | 3.7 `g()`: 0 → экран off, 1 → on, 2 → toggle; 3/4 → доп. состояния (семантика уточнить живьём) |
| `/adb` | `cmd=<urlencoded shell>` | произвольная shell-команда; вывод stdout text/plain. 3.7: `+`/`%20` декодируются, stdout НЕ возвращается (`Command executed successfully`), демон не поднят → 503. 3.10: stdout возвращается, но пробел ТОЛЬКО `%20` (`+` не декодируется!) |
| `/screenshot` | `_t=<мс>` (cache-buster) | ответ `image/png` |
| `/text` | `text=<urlencoded>` (UTF-8 percent-encoding; пробел `+` или `%20`) | **подтверждено на .21**: `Hello` и `Привет мир` доходят точно, кириллица ОК. Внимание при отладке с Windows: Git Bash отдаёт кириллицу в curl.exe в CP1251 — кодировать надо %D0.. явно (или из Android/Java URLEncoder UTF-8) |
| `/toast`, `/intent`, `/gamepad`, `/native`, `/dream`, `/exit`, `/classes` | пути есть в 3.10-роутере, параметры не подтверждены | живая проверка |

Держать в уме: `/adb` — это shell от shell-UID; используем только для диагностики
(если вообще используем), в обычной работе пульта он не нужен.

### Дополнительные эндпоинты и параметры (по декомпилу 3.10; сверено с tvQaGPL/docs)

Источник: `C:\Work\tvQaGPL\docs\protocol-tvqa-15000.md` (разбор вызовов tvQA 3.10 из того же
декомпила; проект-потребитель — GPL-аналог tvQaGPL). На живом демоне 3.7 (.21) из этого списка
проверены `/keyevent`, `/text`, `/touch`, `/swipe`, `/adb`.

- **`/swipe` — расширенные параметры** (вызовы из `CursorLayout`, `GamepadService`, `AdbLibService`):
  `ax`, `ay` (оси стика/курсора), `exp` (кривая ускорения), `scroll` (значение колеса,
  AXIS_VSCROLL/HSCROLL), `cam=1` (режим камеры: `action=0&id&x&y&x2&y2&ax&ay`),
  `source` (по умолчанию touchscreen 4098; `8194` = SOURCE_MOUSE — см. живые результаты ниже),
  `button`, `meta`, `type`, `long`, `delay`.
  Примеры вызовов tvQA: `?action&x&y&x2&y2&id&dur`; `?id&x&y&x2&y2&exp&dur&scroll`;
  `?x&y&ax=0.0&ay=0.0&action&id=0` (CursorLayout — движение виртуального курсора);
  `?x&y&ax&ay&action&id` (GamepadService — стик);
  `?cam=1&action=0&id&x&y&x2&y2&ax&ay` (камера).
- **`/gamepad`** — кнопки геймпада:
  `?action=<DOWN|UP>&keycode=<int>&meta=<int>&source=769&long=<int>&delay=50`
  (source 769 = SOURCE_GAMEPAD).
- **`/native`** — `?injectUinput=<bool>&path=<urlencoded>` (инжект через uinput / файл).
- **`/task`** — служебные команды: `sendBinder=1000|5000` (IBinder-мост),
  `screenState=<0..4>`, `monitorOverlay=0|1`, `stopAllEvents=0` (сброс всех событий),
  `tcpClientOff=<ip>` (отключение TCP-клиента 3.7-пульта), `stopAllEvents`.
- **`/dream`** — без параметров (Dream/screensaver).
- **`/exit?adb=false`** — остановка сервера (`nativeControl(4)`; `adb=false` — не трогать ADB).

Замечание к доку: там сказано «только loopback» — но это по URL клиента, а не по bind.
Живьём проверено: демон 3.7 слушает все интерфейсы (с ПК ходили на 192.168.1.21:15000),
и сам tvQA 3.7 зовёт чужие боксы по LAN; в 3.10 Java-акцептор `new ServerSocket(15000, 128)`
тоже на все интерфейсы (см. «HTTP API v2»).

## REST API (3.10, JSON; часть с POST/PUT/DELETE)

Роутер `C0570s2.J0(method, path, body, query)`. Полный набор путей из роутера:

`/api/app-info`, `/api/settings`, `/api/keycodes` (+`/api/keycodes/<…>`),
`/api/menus` (+`/api/menu-defaults`, `/api/menus/<uid>`), `/api/mappings`,
`/api/test-mapping`, `/api/test-action` (POST `{<section>: uid}` — запуск сохранённого
действия: `adbCommand`, `inputEvent`, `intent`, `httpRequest`, `tcpCommand`, `tapScreen`,
`btDeviceAction`, `shortcut`, `delay`, `macro`, `webWidget`…),
`/api/triggers`, `/api/variables` (+`/builtins`, `/test-source`, `/api/variables/<uid>`),
`/api/tcp-commands`, `/api/tap-screens`, `/api/shortcuts`, `/api/intents` (+`/api/intent-flags`),
`/api/input-events`, `/api/http-requests`, `/api/delays` (+`/api/delays/<uid>`),
`/api/bt-device-actions`, `/api/bt-devices`, `/api/adb-commands`,
`/api/adb/pairing-status`, `POST /api/adb/pairing/start`, `POST /api/adb/pairing/pair`,
`/api/web-widgets` (+`/upload-zip`, `/upload-html`, `/api/web-widgets/<uid>`),
`/api/tv-inputs`, `/api/hdmi-inputs`, `/api/input-devices`, `/api/icons` (+`/upload`,
`/api/icons/file/<имя>`), `/api/activities` (+`/api/activities/icon/<…>`),
`/api/action-categories?context=…`, `/api/macros-categories`, `/api/logic/…`,
`/api/res/strings`, `/api/res/drawable/<имя>`.

Веб-пульт: `GET /` и `GET /ui` → `assets/webui/index.html` (Tailwind-SPA, ~650 КБ,
без WebSocket — только fetch к этим API).

Встроенные переменные (`{имя}` в действиях): `sys.cpu_load`, `sys.cpu_clock`, `sys.cpu_temp`,
`sys.cpu_governor`, `sys.ram_used_mb`, `sys.ram_total_mb`, `sys.ram_percent`,
`sys.disk_used_gb`, `sys.disk_total_gb`, `sys.download_speed`, `sys.upload_speed`,
`sys.connection_type`, `sys.vpn`, `sys.process_count`, `sys.app_memory`, `sys.app_storage`,
`media.title`, `media.artist`, `media.app`, `media.app_package`, `media.position`,
`media.duration`, `media.is_live`.

## Сырой TCP-пульт 3.7 (порт 19010) — историческая справка

Плоский текстовый протокол, по строке на команду, префикс — один символ:

- `'0'` + `k=v&…` → KeyEvent: `keycode`, `action`, `device`, `repeat`, `source`,
  `scancode`, `flag`, `long`, `meta`, `delay`;
- `'1'` + `k=v&…` → тач **down**: `action`, `button`, `device`, `scroll`, `source`,
  `x`, `y`, `ax`, `ay`, `id`, `x2`, `y2`;
- `'2'` + `k=v&…` → тач **up** (те же ключи).

В 3.10 удалён — заменён REST-действиями «TCP command» (`/api/tcp-commands`).

## Внутреннее устройство (чтобы не копать повторно)

- **Демон** (`app_process`, процесс `dev.vodik7.tvquickactions:i`): бутстрап `w3.T` —
  FakeContext, подмена `ActivityThread$AppBindData.appInfo` на `com.android.shell`,
  загрузка нативной либы, `setArgV0`, конфиг из argv в формате `k=v&k=v`, stdin-цикл
  команд (`sys_json`, `screenState`, `volumeFix`…). Инжект событий — из shell-UID.
- **Binder `dev.vodik7.tvquickactions.IServer`** (`J` — интерфейс, `I` — клиентский
  proxy, `U3.L` — серверная сторона): транзакция 1 = `P0("путь?query")` (legacy-команды),
  `i0(cmd)` = `sh -c` с pipe-stdout (это исполняет `/adb`), `g1()` = pipe скриншота,
  прямые методы инжекта (клавиши/тачи/скроллы, float-координаты), `M1(w,h,name)` —
  Surface (оверлей курсора «adb_privileged_overlay», `W1/W0` — регистрация/resize).
- **Натив**: `liba.so` (17.4 МБ в 3.10) — SSL + input-фреймворк (`KeyLayoutMap`) +
  серверный код; `libd.so` — curl+SSL; `libb/libc.so` — binder-хелперы FPS
  (`initWithJavaVM`, `setFpsCallback`, `fpsControlCommand`); `libspake2.so` — SPAKE2.
- **Ремаппинг вендорских кнопок** (знания, не фича): logcat-парсинг `interceptKeyTq
  keycode=192|219` / `interceptKeyTi keyCode=4062 (TCL→Netflix) | 4020 (TCL→partner)`;
  CEC-коды → приложения: `0001 01e5` YouTube TV, `0001 01eb` Disney+, `0001 01f0`
  Bravia Core, `0001 01fb` Crunchyroll, `0001 0247` Netflix (ninja), `0001 01ea` Prime.
  Производитель-специфичное: Xiaomi — Amazon Ignition/Google TV перезапуск, «soul» —
  `com.mitv.tvhome.atv`.

## Матрица tvQA-транспорта для Пассатижей (проект)

| Фича | Канал | Комментарий |
|---|---|---|
| Клавиши | `/keyevent?keycode=&action=0/1` | подтверждено; DOWN/UP раздельно — hold-репеты делаем сами |
| Трекпад | клиентская эмуляция → `/keyevent` | как у нас на v2/Zank/DroidMote |
| Мышь | `/swipe`/`/touch` (float-координаты) | честный абсолютный курсор; живая проверка |
| Текст | `/text` (параметры TBD) | фолбэк — `/adb?cmd=` (нежелательно), либо keyevent-набор |
| Голос | распознавание на телефоне (наш c121f23) → текст/ассистент | у tvQA своего голоса нет |
| Скриншот/сон | `/screenshot`, `/task?screenState=` | для карточки устройства и сна |
| Запуск приложений | `/intent?…` (TBD) или `/api/intents` + `/api/test-action` (3.10) | |

## Официальная документация (проверено 2026-12-17)

Сайт разработчика: [tvdevinfo.com/tvquickactions](https://tvdevinfo.com/tvquickactions)
(docs на tvquickactions.com, MkDocs; у него же [atvtools.app](https://atvtools.app/)).
Входящий HTTP API сервера **не документирован** — разделы сайта описывают только
исходящие действия: «HTTP request» (GET/POST/PUT/PATCH/DELETE к внешним устройствам,
шаблоны для Sony IRCC: volume/mute/HDMI), «TCP command» (raw TCP к AV-ресиверам),
«ADB command», Web widget. Страница Settings → ADB упоминает «ADB speed up» лишь как
ускорение эмуляции мыши/кнопок, порт 5555 для ADB. Ченджлог подтверждает устройство
API без деталей эндпоинтов:

- 3.5.0 (2024-07): +PUT/DELETE/PATCH для исходящих request;
- 3.5.5 (2025-03): «Send to Remote Device» для Intent/Input Event — требует tvQA +
  включённый «ADB Speed Up» на целевом боксе;
- 3.8.0 (2026-09): Web UI (mappings/actions/macros), TCP-commands как действия,
  эмуляция кнопок умеет слать TCP/HTTP и управлять AudioManager;
- 3.9.0 (2026-11): live-тест действий из Web UI, **экспорт любого действия как cURL**,
  фикс «delay via HTTP API»;
- 3.10.0 (2026-12, beta): «Reworked HTTP API server with its own port setting»,
  15000 опционален («Listen on legacy port 15000»), wireless ADB pairing из Web UI,
  тест-кнопки для local/remote device, сообщения о недоступности HTTP API/ADB удалённого
  устройства.

Полезное следствие «export as cURL» (3.9): пользователь может экспортировать своё
действие в curl — значит формат вызовов API можно уточнить у владельца/на живом боксе
без декомпила. Наша спецификация выше — единственный известный источник по параметрам
legacy-эндпоинтов.

## Тема на 4PDA (проверено 2026-12-17 браузером, аккаунт в сессии)

Тема: `4pda.to/forum/index.php?showtopic=1036317` «tvQuickActions - button mapper &
mouse toggle» (автор темы vodik7, активный хелпер FishBond), 253 страницы (~5050 постов).
Прочитан хвост (сообщения #5022–#5054) + поиск по всей теме по ключевым словам
(HTTP API, 7878, 15000, curl, keyevent, TCP, веб/web ui/браузер, сервер, скриншот,
удаленное устройство). **Собственной документации API в теме нет** — бета 3.10 выложена
только что, обсуждений эндпоинтов ещё не возникло. Полезное из темы:

- Полный рус. ченджлог 3.10.0(443) (пост FishBond #5046) совпадает с нашим разбором,
  дополнения: переназначение кнопок D-PAD в выбранных приложениях; меню эмулируют
  одинарное/длительное/двойное нажатие; hover в режиме курсора; переназначенные жесты
  выполняются в точке курсора; **tvQA теперь работает без Google Play и на Fire TV**;
  Direct-версия — авторизация по QR-коду; ⚠️ на Android 14+ APK ставить только через
  ADB, иначе службу спецвозможностей не включить.
- Ченджлог 3.5.5 (пост #3337): «Режимы ускорения ADB» = «Независимо + Volume Fix»
  (фикс громкости: Настройки-Общие «Фикс кнопок громкости» Выкл + «Использовать ADB для
  громкости» Выкл + «Ускорение ADB» Вкл + режим «Независимо + Volume Fix» + перезагрузка);
  «Восстановить TCP-порт» для ADB-сервиса (Chromecast/Android 14+); «Отправить на
  удаленное устройство» в Intent/Input Event (требует tvQA + ADB Speed Up на цели);
  автоопределение координат при нажатии в действиях курсора.
- Рестарт tvQA по ADB (пост #5045): `adb shell am force-stop dev.vodik7.tvquickactions`
  затем `adb shell settings put secure enabled_accessibility_services
  dev.vodik7.tvquickactions/dev.vodik7.tvquickactions.KeyAccessibilityService`.
- Подтверждение сообществом: tvQA работает **без** спецвозможностей через ADB-отладку
  (пост #5040); на Android 14 установка только через ADB (#5046); медиа-коды через shell:
  85 play/pause, 89 rewind, 90 ffwd (#5052–5053).
- Ответ автора (#5047): MUTE не работает в YouTube ATV, потому что YouTube добавил свои
  кнопки громкости и сломал работу на старых Android.
- GitHub-репозитория у разработчика **нет** (проверено поиском по теме и сети: приложение
  закрытое, Play + Direct). Все GitHub-ссылки в теме сторонние. Упомянутый FishBond
  «Github с keyevent» — популярный сторонний справочник
  [gist arjunv/keyevents.json](https://gist.github.com/arjunv/2bbcca9a1a1c127749f8dcb6d36fb0bc):
  все Android-коды 0–285 с готовыми `adb shell input keyevent N`, включая TV-кнопки
  (каналы 166/167, TV/STB/AVR power+input, цветные prog-клавиши, captions/guide/teletext).
  Годится и как справочник кодов для нашей таблицы `RemoteKey`.

## Ограничения и безопасность

- Включает владелец, сервер по умолчанию выключен — значит поддержка «гостевая»:
  часть владельцев tvQA сервера не включит.
- Нет аутентификации, plaintext: любой в LAN управляет боксом. Кастомный порт —
  единственная пассивная защита; в UI предупредить.
- `/adb` = shell от shell-UID — небезопасно по определению; для пульта не используем.
- Крэкнутые Pro 3.7 — не целевая платформа; их legacy HTTP 15000 совместим, но
  демона может не быть («ADB Speed Up» опционален).

## Живая проверка — результаты (2026-12-25, .21, tvQA Pro 3.7.0, демон 15000)

Пробные GET без параметров (живой демон):
- `GET /` → 404 `Invalid endpoint`; `GET /keyevent` → 500 `Missing or invalid 'keycode'`;
  `GET /task`, `GET /swipe` → 500 `error`; `GET /adb?cmd=` → 400 `Missing or invalid command`.

Подтверждено живьём (FocusBoard на `.21`, лог `filesDir/inputlog.txt`):
- `GET /keyevent?keycode=22&action=0` → 200 `ok` → `KEY action=0 key=22` → **FOCUS B1→B2**
  (eventTime→лог: ~6 мс); `action=1` → 200 `ok` → `KEY action=1 key=22`.
  DPAD_LEFT (21) вернул фокус B2→B1. Формат `/keyevent?keycode=<Android int>&action=0|1`
  (смысл action: 0=DOWN, 1=UP — сходится с плейсхолдерами веб-пульта 3.10).
- `GET /adb?cmd=echo+hello_from_shell` → 200 `Command executed successfully`.
  **stdout этот демон не возвращает** (в отличие от 3.10 через Binder-пайп) — `shell()`
  в клиенте возвращает тело ответа, а не вывод команды.
- **Тач (`/swipe` без source)**: `action=0&x=200&y=200` → `TOUCH action=0 x=200 y=200`
  (source=4098, tool=1); `action=2&x=260&y=230` → `TOUCH action=2 x=260 y=230` (MOVE);
  `action=1&x=310&y=310` → `TOUCH action=1 x=260 y=230` (UP берёт последнюю позицию);
  DOWN+UP в одной точке → CLICK на элементе под координатой. `/touch?x=&y=` — готовый
  тап (DOWN+UP, tool=0, 400/400). Координаты — **пиксели** (`X (px)` в их веб-редакторе);
  экран .21 = 1920x1080 (`wm size`). MOVE без активного DOWN игнорируется.
- **Мышь (`/swipe` + `source=8194`, 0x2002 SOURCE_MOUSE)**: всё приходит как
  Mouse-события (tool=3 TOOL_TYPE_MOUSE):
  - `action=7&x=&y&source=8194` → `GENERIC action=7` (HOVER_MOVE) + HOVER-эффект на
    элементе под точкой (FocusBoard: `HOVER id=B2`);
  - `action=0&x=&y&source=8194&button=1` → `GENERIC action=11` (BUTTON_PRESS);
    `action=1&x=&y&source=8194` → `GENERIC action=12` (BUTTON_RELEASE) → клик + смена фокуса;
  - `action=8&x=&y&source=8194&ay=<±1>` → `GENERIC action=8` (ACTION_SCROLL) — колесо
    (знак/ось `ay` — живая проверка прокрутки в приложении).
- `GET /text?text=Hello` → 200 `ok` → testfield показал `Hello`;
  `GET /text?text=%D0%9F%D1%80%D0%B8%D0%B2%D0%B5%D1%82%20%D0%BC%D0%B8%D1%80` →
  `Привет мир` (точные кодовые точки 0x41F…0x440). Пустой `/text` без `text=` → 500 `error`.
  Значит `/text` ждёт UTF-8 percent-encoding (пробел `+` и `%20` оба принимаются).
- Демон `:i` один раз нативно упал при смене задачи (`onTaskCreated → p0.d.nativeControl →
  fpsControlCommand → std::terminate` в liba/libb, креш AFR-кода); после починки
  владельцем демон стабилен, но риск держим в уме: при падении демона порт 15000 закрыт
  до перезапуска (`netstat -tln | grep 15000`).

## Живая проверка 3.10 — результаты (2026-12-25, .24, tvQA 3.10.0 Direct, взломанная)

Слушают **оба порта** (`netstat`: `:::7878`, `:::15000`, tcp6 wildcard): 7878 — основной
HttpApiServer, 15000 — его же LegacyAcceptor; **API на обоих идентичен**. Процесса
`app_process` нет — 3.10 инжектит без отдельного демона.

- `GET /api/app-info` → `{"packageName":"dev.vodik7.tvquickactions.direct","versionName":"3.10.0"}`
  (200; fingerprint 3.10; на 3.7 `.21` этот путь → 404 `Invalid endpoint`).
- `GET /` → HTML «tvQuickActions – Remote Manager»; `GET /ui` → 200, 647445 байт;
  `GET /api/keycodes` → JSON `[{"keycode":0,"name":"KEYCODE_UNKNOWN"},…]`.
- `GET /keyevent?keycode=22&action=0` → 200 `ok` → FocusBoard `KEY action=0 key=22`,
  `FOCUS B1→B2` (тот же формат, что 3.7; работает **без** демона).
- `GET /text?text=Hello+world`, `?text=Hello%20world`, `?text=%D0%9F…%20…` → все 200,
  в testfield легло `Hello worldHello worldПривет мир` — т.е. `+` и `%20` оба = пробел,
  кириллица UTF-8 ОК.
- `GET /adb?cmd=echo%20hello_310` → `hello_310` (200) — **stdout возвращается** (через
  Binder-пайп) И **пробел только `%20`**: `cmd=echo+hello_310` уходит в sh буквально
  (`sh: echo+hello_310: not found`) — 3.10 НЕ декодирует `+` в `/adb`. `getprop
  ro.build.version.release` → `9`. Ошибка без cmd: 400 JSON `{"error":"Missing 'cmd' parameter"}`
  (3.7: текст `Missing or invalid command`).
- **Мышь/тач 3.10 — один-в-один с 3.7**: hover `action=7&source=8194` → `GENERIC action=7`
  + HOVER; down `action=0&source=8194&button=1` → TOUCH0 + `GENERIC action=11`;
  up `action=1&source=8194` → `GENERIC action=12` + TOUCH1 → CLICK; колесо `action=8` с
  `ay=1` и с `scroll=1` → `GENERIC action=8`; `/touch?x=&y=` → тап (source 4098, tool 0).
- Системный диалог «Отладка по USB» с ключом `2F:67:74:88:D8:C2:A4:93:8F:C9:FE:72:…`
  (не наш ПК, а tvQA-ключ) — подтверждён «ОК, всегда»; после этого всё выше работает.

Ещё не подтверждено (TODO под живые прогоны):
- `screenState` 3/4; направление колеса (`ay` ±1) и axis-значения `scroll`.
- 3.10: `legacy_port_disabled`-ответ 15000 при выключенном легаси-порте (по декомпилу —
  `{"error":"legacy_port_disabled"}`, живьём не ловили — на .24 легаси включён).

Вывод: в v1 клиента — клавиши (`/keyevent`), текст (`/text`, UTF-8 с кириллицей) и
**мышь** (`/swipe`+`source=8194`, виртуальный курсор 1920x1080 px); трекпад клиентский
(жест→клавиша); PCM-голоса нет (`supportsVoice=false`); сырые touch-жесты (`sendMotion`)
не подключены.

## Реализация (сделано)

- `core-protocol/TvqaClient.java` — HTTP GET-транспорт (HttpURLConnection, без зависимостей):
  `keyevent(action, keyCode)`, `task(screenState)`, `swipe(...)`, `adb(cmd)`, `text(text)`,
  `mouseMove/mouseButton/mouseScroll`, `screenSize()`, `alive()`. Константы портов:
  `DEFAULT_PORT=15000` (демон 3.7 / легаси 3.10), `API_PORT=7878` (HttpApiServer 3.10).
  `adb()` кодирует пробел как `%20` (3.10 не декодирует `+`). `alive()` принимает
  сигнатуры обеих версий: 3.7 — 400 «Missing or invalid command»/`@@ERR@@`/200
  «Command executed»; 3.10 — 400 JSON `{"error":"Missing 'cmd' parameter"}`; 404/чужие
  HTTP-серверы/`legacy_port_disabled` не считаются tvQA.
- `core-protocol/RemoteTvTvqa.java` — восьмой протокол (`RemoteTV.TVQA = "tvqa"`):
  health-проверка в `openLink()`, `sendKey` → `/keyevent?keycode=&action=`,
  `sendCommitText` → `/text?text=` (UTF-8), мышь: `sendMouseMove` →
  `/swipe?action=7&x=&y=&source=8194` (hover), `sendMouseClick` → action 0/1 + `button=1`
  (best-effort release при обрыве), `sendMouseWheel` → `action=8`+`ay`. Виртуальный курсор
  в долях экрана; разрешение пробуется из PNG `/screenshot` (первые 24 байта) при первом
  движении мыши, fallback — 1920x1080 (на .21 tvQA 3.7 `/screenshot` отдаёт 404, поэтому
  фактически используется 1920x1080). `RemoteTV.mouseMove` схлопывает промежуточные
  движения в один вызов. `taskScreen()` и `shell()` — синхронная диагностика (не с main-
  потока; сетевая ошибка → `linkLost()`). v1: клавиши + текст + мышь; трекпад клиентский
  (`supportsTouchpad=false`); голос — false.
- Тест: `RemoteTvTvqaLoopbackTest` (мок HttpServer: health, keyevent 0/1, task, adb, text,
  mouse, калибровка /screenshot, отказ чужому HTTP-серверу с 404).
- Регистрация в приложении: `TvProber` (порты 15000 и 7878 → `tryTvqa`; при ручном
  вводе IP без порта `probeTvqa(..., 0, ...)` пробует оба), `MainActivity` (метка «tvQA»,
  скан 15000 и 7878), `ProtocolIcon` (+ `ic_proto_tvqa.xml` — молния), `ConnectionService`
  (tvQA в списке протоколов без TLS), `port_auto` во всех 4 локалях (15000/7878).
- README: список поддержки, матрица возможностей (tvQA: голос Нет⁹, трекпад Да²,
  мышь Да, клавиатура Да), ссылка на docs.

TODO: голос телефонным recognizer'ом; в 3.10 можно использовать `/api/app-info` как
точный fingerprint версии и `/api/*` (CRUD) — пока не нужно; `/screenshot` для калибровки
экрана на 3.10 (на 3.7 его нет).
