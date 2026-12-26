# Протокол ADB (сетевой: classic 5555 и TLS-ADB / wireless debugging) — шестой протокол

Управление боксом/ТВ/телефоном по сетевому ADB. Два транспорта:
- **classic** (TCP 5555, RSA-AUTH с подтверждением «Разрешить отладку?» на экране ТВ);
- **TLS-ADB** (Android 11+ «Беспроводная отладка»: STLS → TLS 1.3 с клиентским сертификатом;
  сопряжение — 6-значный код + SPAKE2, порт подключения и порт сопряжения из mDNS/экрана).

Подключение выбирается автоматически (`AdbClient.connectAuto`): на CNXN сервер отвечает
`AUTH`/`CNXN` — classic, `STLS` — TLS. Тот же транспорт используется для ИК-излучателя
«телефон с ИК по ADB» (см. раздел ниже). Основной путь ввода — собственный инжектор ввода
на устройстве (`app_process`, dex из приложения): клавиши, текст (включая кириллицу)
и мышь уходят строками его loopback-сокету за миллисекунды. Инжектор обязателен:
без него соединение не поднимается (переподключение с нуля), shell-ввода как
фолбэка нет. Не требует сервисов Android TV
Remote — работает везде, где включена «Отладка по сети» / «Беспроводная отладка». Реализация:
`core-protocol/.../AdbClient.java` (транспорт, авторизация, demux стримов) +
`core-protocol/.../tlsadb/` (`AdbTlsConnection`, `AdbTlsPairing`, `Spake2`, `AesGcmCipher`) +
`RemoteTvAdb.java` (протокол для `RemoteTV`) + `tools/injector/` (инжектор).

## Пакет

24-байтный заголовок, little-endian: `command:u32, arg0:u32, arg1:u32, length:u32,
checksum:u32, magic:u32`, где `magic = command ^ 0xFFFFFFFF`, затем payload.

| command | значение | смысл |
|---|---|---|
| CNXN | 0x4e584e43 | приветствие/баннер (`arg0` version, `arg1` maxdata) |
| AUTH | 0x48545541 | авторизация: `arg0` 1=TOKEN, 2=SIGNATURE, 3=RSAPUBLICKEY |
| OPEN | 0x4e45504f | открыть сервис (`arg0` local-id), payload `имя\0` |
| OKAY | 0x59414b4f | подтверждение потока (`arg0` свой id, `arg1` чужой) |
| WRTE | 0x45545257 | данные потока |
| CLSE | 0x45534c43 | закрыть поток |
| STLS | 0x534c5453 | переход на TLS-ADB (Android 11+ wireless debugging), поддерживается |

**Skip checksum**: с версии `0x01000001` поле `checksum` может быть 0 — тогда CRC32
не проверяется (так делает adbd на Android 8+; мы такой пакет принимаем).

## Авторизация (без сопряжения по коду)

1. Клиент шлёт `CNXN` (`host::\0`, version `0x01000001`, maxdata 256 КБ).
2. adbd, если ключ незнаком: `AUTH(TOKEN, 20 байт)`.
3. Клиент подписывает токен своим RSA-2048 ключом (`SHA1withRSA`) и отвечает
   `AUTH(SIGNATURE)`; если и это не принято — `AUTH(RSAPUBLICKEY)`:
   `base64(android_pubkey-блоб) + " passatizhi@atv\0"`.
   Блоб — 524 байта: `len_words(64), n0inv, modulus LE, rr LE, exponent`.
4. ТВ показывает диалог «Разрешить отладку?» — пользователь подтверждает физическим
   пультом (это и есть запись сопряжения для ADB, ключ ложится в adb_keys).
5. adbd отвечает `CNXN` с баннером — соединение установлено.

Наш ключ — тот же RSA из `IdentityStore` (сертификат v1/v2), отдельного хранилища нет:
живёт в той же identity, что и TLS-сопряжения.

## TLS-ADB (Android 11+, «Беспроводная отладка»)

1. На ТВ/телефоне включить **«Беспроводная отладка»**; на экране показаны IP и
   порт подключения (`_adb-tls-connect._tcp` в mDNS, TXT `name` = модель).
2. Для сопряжения открыть **«Использовать код сопряжения»** (Pair device with pairing code):
   на экране IP, **порт сопряжения** (`_adb-tls-pairing._tcp`) и **6-значный код**.
3. `AdbTlsPairing.pair(host, pairPort, code, AdbTlsIdentity.from(identity), clientName)`:
   - TLS 1.3 (клиентский сертификат = self-signed RSA из `IdentityStore`);
   - экспорт keying material `adb-label\0` (64 байта, RFC 5708/8446);
   - SPAKE2 (Edwards25519, роли `adb pair client` / `adb pair server`, BoringSSL-совместимо);
   - AES-128-GCM (HKDF-SHA256 info `adb pairing_auth aes-128-gcm key`, nonce = LE64 seq):
     `PeerInfo` 8192 байта, `type=0` ADB public key (blob 524 байта), ответ `type=1` GUID.
   - Устройство записывает наш ключ в доверенные (`adb_keys`).
4. Подключение по порту `_adb-tls-connect._tcp`: CNXN → STLS (arg0=1) → TLS 1.3 с тем же
   сертификатом → adbd присылает CNXN (AUTH уже не нужен) → shell/инжектор как в classic.
   Если сертификат не сопряжён, handshake падает (`certificate_unknown`) → UI показывает
   сопряжение по коду.
5. Клиент должен поддерживать TLS 1.3: **Android 10+** (реальный прогон — Infinix X6855,
   Android 16: pairing `guid=adb-13809705AB002114-…`, STLS → `getprop` = `16`, `id` =
   `uid=2000(shell)`). Classic `adb tcpip 5555` на Android 11+ тоже продолжает работать.

Общие детали реализации: единый контракт `AdbLink`/`AdbStream` (`AdbClient` и TLS-ветка
дают одинаковые `shell`/`openShell`/`openStream`), поэтому `RemoteTvAdb` и ADB-драйвер
ИК-излучателя работают поверх любого транспорта. mDNS-поиск портов вынесен в
`app/.../adb/AdbMdnsDiscovery.java`, UI-поля pairing-порта/кода — в
`app/.../ui/AdbPairingExtras.java`.

## Команды

Сначала пробуем поднять инжектор (`tools/injector`, `app_process` на боксе,
exec-shell-сессия держит процесс, команды — его loopback TCP-сокет, порт в
`/data/local/tmp/inj.port`). Строки протокола инжектора: `K<code>D|U|T` — клавиши,
`P<base64 UTF-8>` — текст буфером обмена + Ctrl+V, `M<dx>,<dy>` / `B` / `W<steps>` —
мышь (hover/клик/колесо, `MotionEvent` SOURCE_MOUSE). Подробности и грабли
транспорта — в [`testing-input-latency.md`](testing-input-latency.md).

Shell_once командами ввода не ходит (только служебно при старте инжектора:
доставка dex и чтение порта). Нет живого инжектора — нет соединения:
`linkLost` и переподключение с нуля (ранний shell-фолбэк убран: полуживая
сессия клинила очередь команд, жалобы с форума).

## ИК-излучатель на телефоне по ADB (remote IR)

Тот же ADB-транспорт (classic или TLS wireless debugging) позволяет использовать другой
телефон с ИК-передатчиком как сетевой ИК-излучатель. Реализация:
`core-protocol/.../adbir/AdbIrPhoneSession.java` + helper `tools/irphone/` (dex
`core-protocol/src/main/resources/irphone.bin`, ~9 КБ) + `app/.../ir/adbphone/`
(драйвер `type="adb_phone"`, JSON `{"v":1,"ip":"…","port":5555}` плюс TLS-порт
wireless debugging). Пользовательская инструкция —
[`user-guide-adb-ir-emitter.md`](user-guide-adb-ir-emitter.md).

1. `AdbIrPhoneSession` подключается через `AdbClient.connectAuto`, сверяет размер
   `/data/local/tmp/atv-irphone-1.dex` (`wc -c`) и при отличии заливает dex через
   `printf %s '<base64>' | base64 -d > …`.
2. Запускает helper в удерживаемой shell-сессии:
   `CLASSPATH=/data/local/tmp/atv-irphone-1.dex app_process / io.github.dimzon.atvremote.irphone.Main`;
   helper слушает loopback TCP, пишет порт в `/data/local/tmp/irphone.port`, лог — в
   `/data/local/tmp/irphone.log`.
3. Открывает `openStream("tcp:<port>")`; helper шлёт приветствие
   `R ir=1 api=36 model=…` (`ir=0`, если ИК-передатчика нет — проба отклоняется).
4. Строковый протокол (UTF-8, одна команда — одна строка):

   | Строка | Смысл | Ответ |
   |---|---|---|
   | `R ir=0\|1 api=<N> model=<...>` | приветствие при коннекте (от helper) | — |
   | `T<base64>` | передать ИК: `int32 BE freq`, `int32 BE count`, `count × int32 BE` длительностей (мкс) | `A` или `E<ошибка>` |
   | `P` / пустая строка | ping/keepalive | `A` |
   | `Q` | закрыть соединение | — (helper продолжает слушать) |
   | другое | — | `Eunknown` |

   Лимиты helper: `freq` 1…2 000 000 Гц, `count` 1…4096, длина payload ровно
   `8 + count*4` байт. Сессия шлёт `P` каждые 10 с, ждёт ответ на команду до 4 с (таймаут
   соединения 20 с), разбирая свежий вывод `capturedOutput()`; при обрыве — переподключение
   и повторный запуск helper.
5. Под shell-UID (`com.android.shell`) передача идёт через binder `consumer_ir`
   (`IConsumerIrService$Stub.asInterface(ServiceManager.getService("consumer_ir"))`):
   на Android 12+ сигнатура `transmit(String packageName, int freq, int[] pattern)` —
   передаётся `"com.android.shell"`, на старых — `transmit(int, int[])`. Права
   `android.permission.TRANSMIT_IR` у shell уже выданы (`granted=true`), root/установка
   приложений на телефоне-излучателе не нужны. Путь через `Context`/`ConsumerIrManager`
   в `app_process` ненадёжен (нужен `Looper`, на Android 16 `ActivityThread.systemMain()`
   падает без него), поэтому используется binder напрямую.

**Сборка helper:** `pwsh tools/irphone/build.ps1` — `javac --release 8` против
`android-36/android.jar` → `jar` → `d8` (build-tools 36.0.0) →
`core-protocol/src/main/resources/irphone.bin`. **Диагностика на телефоне:**
`adb shell cat /data/local/tmp/irphone.log` (`START`, `BINDER consumer_ir ok`,
`IR has=… api=… model=…`, `PORT …`, `TX_ERR …`), файлы в `/data/local/tmp`
(`atv-irphone-1.dex`, `irphone.port`, `irphone.log`) можно удалить.

**Приложение:** `AdbPhoneIrConfig` (`@Keep` + `@SerializedName`, нормализация IP/порта),
`AdbPhoneDriverFactory` / `ConfiguredAdbPhoneIrDriver` (дедупликация `sameDevice` по IP,
`adoptEndpoint` обновляет порт сохранённой записи), `AdbPhoneIrTransport`
(`probe`/`send`/`transmitBlocking`, `supportsLearning=false`), `AdbPhoneConfigUi` (поля IP/порт,
поиск `_adb-tls-connect._tcp` через `AdbMdnsDiscovery`, pairing-порт/6-значный код через
`AdbPairingExtras` + `AdbTlsPairing`, «Проверить связь» не излучает ИК).

Живая проверка на Infinix X6855 (Android 16, `192.168.1.162:34555`, TLS-ADB): helper
поднялся (`IR has=true api=36 model=Infinix X6855`), `probe` = OK, NEC 38 кГц
(`38000`, `{9000,4500,560,560,560,1690}`) → ACK `A` (две передачи подряд — OK).
Обучение с ADB-телефона недоступно (`supportsLearning=false`) — только передача.

## Ограничения

- PCM-голоса нет. Голосовой поиск на ADB — распознавание на телефоне
  (RecognizerIntent), результат открывает ассистента на ТВ (`launchAssistant`) и
  вставляется в его поле; работает только при живом инжекторе.
- Жестов/motion нет — трекпад на телефоне превращается в клавиши
  (`supportsTouchpad=false`); мышь (курсор) при живом инжекторе есть.
- Инжектор обязателен: без него нет ни клавиш, ни текста, ни мыши.
- TLS-ADB требует TLS 1.3 на клиентском телефоне (Android 10+); на старых пультах
  доступен только classic ADB. Порт wireless debugging меняется при каждом переключении
  «Беспроводной отладки»; актуальный порт находится по mDNS или вводится вручную.
- Скорость: событие инжектора — миллисекунды (про спавн `input` ~0.8 с см. методику).

## Живая проверка

`.21` (X3, Android 9), `./gradlew :core-protocol:livePair --args="--host 192.168.1.21
--port 5555 --protocol adb --no-pair --key 22"`: CNXN → подпись токена → публичный
ключ → диалог на ТВ → `CONNECTED` (9 000 мс с момента старта, включая подтверждение),
`input keyevent 22` отправлен. Для постоянного доступа ключ подтверждается один раз.

Инжектор и мышь/кириллица проверены на `.24` (X3, Android 9): телефонный
hold DPAD_RIGHT — 20 повторов с интервалами 146–171 мс и хвост +0 после
отпускания (про `input`-очередь на минуты см. методику); мышь с телефона —
HOVER/CLICK по FocusBoard; текст «Привет, мышь!» через `P` встал в тестовое
поле целиком; голосовой поиск с телефона поднимает распознаватель Google
(русский — по локали телефона).
