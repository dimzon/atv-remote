# Протокол Android TV Remote v2 (protobuf)

Источник истины: декомпил официального `Android TV Remote Service 7.00.999235495`
(`analysis/v2/official_service_v7/decompiled` — вне git). Все шаги проверены живым боксом
`192.168.1.21` (X3, Android 9, сервис v7): сопряжение, рукопожатие, KEY_INJECT (04.12.2026).

## Транспорт

- mDNS: `_androidtvremote2._tcp`; порт управления **6466**, сопряжения **6467** (порт+1).
- TLS: серверный сертификат — trust-on-first-use (в v1 клиент доверял после Polo, в v2 —
  после успешного сопряжения). Клиентский сертификат обязателен (mutual TLS).
  На TLS 1.3 ТВ завершает handshake и отклоняет незнакомый клиентский сертификат только
  при первом чтении/записи алертом `certificate_unknown` (`SSLV3_ALERT_CERTIFICATE_UNKNOWN`
  в BoringSSL) — это признак неспаренного клиента, требование сопряжения, а не обрыв.
- **Кадр на обоих портах: varint-длина + protobuf-сообщение** (protobuf delimited,
  `parseDelimitedFrom`) — НЕ однобайтовая длина: сообщения >127 байт кодируются
  много-байтным varint (первая же посылка ТВ — 130 байт).

## Направления сообщений — РАЗНЫЕ наборы

- Клиент → ТВ: `bzm` (RemoteClientMessage): configure **1**, set_active **2**, ping **8**,
  pong **9**, key **10**; ещё 11, 20, 21, 22, 30, 31(varint), 32, 50, 51, 60, 61, 70, 90.
- ТВ → клиент: `cam` (RemoteServerMessage): configure **1**, ready **2**, error **3**,
  ping **8**, pong **9**; ещё 20 (текущее приложение), 50 (state), 29–31, 40, 60, 70.

## Сопряжение (порт 6467)

Все сообщения клиента: `PairMessage{version=2 (поле 1), status=200 (поле 2), …}`.
Последовательность (каждый шаг — отдельный кадр, ТВ отвечает после каждого):

1. `pairing_request(10) = {1: имя, 2: имя}` → ТВ отвечает `field 11` (пусто).
2. `pairing_option(20) = {encoding(1)={1: 3 (HEXADECIMAL), 2: 6 (длина кода)}, role(3)=1 (INPUT)}`
   → ТВ подтверждает и возвращает выбранный encoding (`field 20`).
3. `pairing_configuration(30) = {encoding(1)={1: 3, 2: 6}, output(2)=1}` → `field 31`.
4. ТВ показывает код: `hex(alpha[0]) + hex(nonce[0]) + hex(nonce[1])`, 6 символов,
   буквы строчные в декомпиле (на экране — заглавные). **nonce = hex-декод символов 3–6**
   (последние 4 символа кода; A–F — легитимные hex-цифры, вырезать их «как не цифры» нельзя).
5. `secret(40) = PairingSecret{1: 32 байта alpha}` где
   `alpha = SHA256(q(clientMod) ‖ q(clientExp) ‖ q(serverMod) ‖ q(serverExp) ‖ nonce)`,
   `q()` = BigInteger.toByteArray() (abs) без ведущих нулей; client = НАШ сертификат,
   server = сертификат ТВ из pairing-сессии. Порядок: клиент первый.
   Ответ ТВ: `status=200, field 40 = SecretAck{1: наш alpha}` (эхо). Иначе `status=402` (BAD_SECRET).
6. Сохранить серверный сертификат; переподключиться к 6466.

## Рукопожатие управления (порт 6466)

1. Клиент → `configure(1) = {1: маска возможностей, 2: bzi{1: модель, 2: производитель,
   3: ОС (2=Android), 4: версия ОС, 5: имя приложения, 6: версия приложения}}`.
   Биты возможностей (`bzn`): PING=1, KEYBOARD=2, IME=4, VOICE=8, PTT_ASSISTANT=16,
   POWER=32, VOLUME=64, MEDIA_SESSION=128, GAMEPAD=256, APP_LINK=512.
   Мы шлём `PING|KEYBOARD|IME|VOLUME = 71`.
2. ТВ сразу после TLS-подключения присылает свой configure (cam 1): `{1: маска ТВ,
   2: bzi}` (у X3 v7: 639 = всё без MEDIA_SESSION/GAMEPAD/PTT, имя Model-X3).
3. ТВ инициализирует фичи асинхронно; когда все поднялись — шлёт `ready` (cam **2**, пустое
   сообщение). До ready любые сообщения, кроме configure, дают `error` (NOT_READY=3) и разрыв.
4. Клиент → `set_active(2) = {1: маска}` (подмножество запрошенного). Теперь ТВ управляем.

## Клавиши

`key(10) = {1: keyCode, 2: direction}`; direction: **1 = START_LONG (DOWN),
2 = END_LONG (UP)**, 3 = SHORT. Коды — стандартные Android KEYCODE_*.
Проверено: DPAD_RIGHT/LEFT двигают фокус лаунчера X3 (скриншот до/после байт-в-байт).

## Ошибки (cam 3, `caj{1: код, 2: исходное сообщение}`)

Код = значение+1: 2 ALREADY_CONFIGURED, 3 NOT_READY, 4 FEATURE_NOT_AVAILABLE,
5 FEATURE_NOT_REQUESTED, 6 UNKNOWN_CLIENT_MESSAGE, 7 GENERIC_FAILURE, 8 INVALID_ARGUMENT.
Любая ошибка управления = разрыв соединения ТВ-сервером (`bxk.b()` шлёт error и закрывает).

## Серверные уведомления (наблюдение)

- cam 20 (`cad`): текущее приложение — пакет лаунчера (виден при смене фокуса/запуска).
- cam 50 (`cat`): `{1, 2, 3: имя модели, 4}` — служебное состояние.

## IME (текст)

Схема `remotemessage.proto` (сверена с OpenTV-Remote и upstream androidtvremote2):

- `RemoteMessage{20: RemoteImeKeyInject{1: RemoteAppInfo, 2: RemoteTextFieldStatus}}` — ТВ
  сообщает приложение и статус поля; `RemoteAppInfo{12: app_package, 10: label}`.
- `RemoteMessage{21: RemoteImeBatchEdit{1: ime_counter, 2: field_counter,
  3: RemoteEditInfo}}`; `RemoteEditInfo{1: insert, 2: RemoteImeObject{1:start,2:end,3:value}}`.
- `RemoteMessage{22: RemoteImeShowRequest{2: RemoteTextFieldStatus}}` — ТВ просит показать IME;
  `RemoteTextFieldStatus{1: counter_field, 2: value, 3: start, 4: end, 6: label}`.

Наш клиент запрашивает KEYBOARD|IME, хранит счётчики из входящих 20/21/22 и шлёт замену
диапазона `[0, текущая_длина)` новым текстом (insert=1). Enter/Delete — обычные KEY_INJECT.
Это проверено JVM-тестами структуры сообщений; живой прогон ввода на боксе ещё впереди.

## Голос

Схема из официального сервиса v7 (`VoiceFeature`, классы `can`/`cpt`/`cap`) отличается от
публичного proto: поля аудиоформата и raw-payload.

Рабочая последовательность (проверена вживую на `.21`, распознано «Hello телевизион»):

1. Клиент → ТВ: `RemoteMessage{30: RemoteVoiceBegin{1: session<0, 10: 8000, 11: 16, 12: 2}}`.
   Отрицательный id — просьба поднять ассистента. KEYCODE_VOICE_ASSIST не нужен.
2. ТВ → клиент: `RemoteMessage{30: RemoteVoiceBegin{1: session>0, 2: package}}`. Это значит,
   что ассистент реально запросил микрофон; `package` — имя приложения ассистента.
3. Клиент → ТВ: **эхо** `VoiceBegin{session>0, 10: 8000, 11: 16, 12: 2}` (ACK). Без него
   `VoiceFeature` держит `j = -1`, а `EmoteDevice` уже переключился на положительный id,
   и payload'ы отбрасываются.
4. Клиент → ТВ: `RemoteMessage{31: bytes}` — **сырые PCM-байты без вложенного сообщения**:
   8000 Гц, 16 бит, 2. НЕ `{session_id, samples}`.
5. Клиент → ТВ: `RemoteMessage{32: RemoteVoiceEnd{1: session}}` — уже положительный id из
   шага 2/3.

В configure нужны биты VOICE (8) и PTT_ASSISTANT (16). Сервис логирует
`Voice config for <id> is 8000 16 2 0`, decoder NOOP — PCM проходит как есть.

### Особенность Android 9 (SDK < 29)

Сервис 7.00 в `AssistantServiceLauncher` инициализирует `SearchManager` только при
`SDK_INT >= 29`, а на более старых идёт через `ACTION_ASSIST` + `SHOW_SESSION_ARGS`.
Katniss 3.13 в этой прошивке читает `AUDIO_STREAM_KEY` с верхнего уровня intent и падает
с `Null audioStream`. Стоковый сервис 4.1 всегда использует `SearchManager.launchAssist`
и работает. Поэтому на `.21` стоит пропатченный сервис 7.00 (versionName **111**):
убран SDK-гейт, всегда `SearchManager`; после этого v2-голос распознаётся. Откат —
`pm uninstall com.google.android.tv.remote.service` (вернётся системный 4.1).

## Не реализовано / отсутствует (v2)

Громкость отдельными полями 50/60 клиента — не разобрана. В v2-схеме **нет touch/motion
сообщения**: трекпад в v2 — клиентский: motion-сообщения в схеме нет, пульт сам превращает
жест в нажатие D-pad (взмах — один шаг, тап — OK) и шлёт обычный `key(10)`;
на проводе для трекпада отдельных сообщений нет.
