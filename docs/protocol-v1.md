# Протокол Android TV Remote v1 («старый»)

Спецификация восстановлена статическим реверсом Google `Android TV 1.1.0.3876957.apk`
(`com.google.android.tv.remote`, SHA-256 `b769dcf82ddffe68fa80718026e3f915b6f58688133dbe09334e61af55e9b0d1`)
через JADX 0.7.1 / apktool 3.0.3 и сверена с серверной стороной — сервисом `AtvRemoteService`
живого бокса (Android 9): парсер пакетов, обработчики, распознаватель жестов. Пометки:

- **[сервер]** — прочитано в декомпиле сервиса ТВ (клиент 1.1.0 об этом молчит или расходится);
- **[живой бокс]** — подтверждено нашим JVM-клиентом на реальном ТВ (см. §6).

**Статус:** это наблюдаемый формат конкретных артефактов; наличие других версий протокола
на других ТВ не предполагается. APK клиента не исполнялся.

## 1. Обнаружение

- Собственный mDNS-сканер: multicast `224.0.0.251` (`MdnsConstants.<clinit>`), сервис
  `_androidtvremote._tcp` (строка в таблице строк DEX). Стандартный Android `NsdManager`
  тоже работает — typ сервиса тот же; порт и адрес приходят из SRV/A-записей.
- Резерв: Bluetooth Classic RFCOMM UUID `CBBFE0E1-F7F3-4206-84E0-84CBB3D09DFC`
  (`BluetoothConstants.<clinit>`), плюс BLE-сканирование (`BluetoothLeAgent`).
- Порт управления ТВ обычно **6466**, порт сопряжения — **порт управления + 1** (6467).
  В оригинале порт берётся из mDNS-ответа; при ручном вводе IP используем дефолты.

## 2. Транспорт

`TcpClient.connectImpl()`: `SSLContext.getInstance(SSL_CONTEXT)` → `SSLSocket` к (host, port),
`useClientMode=true`, `needClientAuth=true`, TCP keepalive, noDelay. Обе стороны предъявляют
сертификаты (mTLS). Поверх TLS — поток пакетов из раздела 3.

Клиентский сертификат: self-signed RSA, генерируется и хранится в keystore (`KeyStoreManager`):
- файл `atvremote.keystore`, пароль `KeyStore_Password`;
- алиас локальной identity `atvremote-remote`, алиас сохранённого сертификата ТВ `atvremote-local`,
  шаблон `atvremote-remote-%s`; на новых Android — `AndroidKeyStore`.
- `DynamicTrustManager`: доверяет системным корням + сохранённым сертификатам ТВ.

Современные Android (API 29+) отключают TLSv1.0/1.1 и legacy-шифры → в своей SSL-фабрике
протоколы/шифры включаем явно (на боксе с Android 9 согласуется TLSv1.2).

**[сервер]** Сопряжённый клиент для сервиса — это запись доверенного сертификата
(`atvremote-<hash>`) в его AndroidKeyStore. Пока нашего сертификата там нет, TLS-handshake
на порту управления отклоняется — значит нужно сопряжение (§4). API «забыть клиента» у сервиса нет.

## 3. Формат пакета (PacketConstants / PacketEncoder)

```
offset 0:      version = 0x01              (PACKET_VERSION)
offset 1:      message type (byte)
offset 2..3:   payload size (uint16 BE)    (PAYLOAD_SIZE_OFFSET)
offset 4..:    payload
```
HEADER_SIZE=4, MAX_PACKET_SIZE=65539 (= 4 + 65535), MAX_STRING_LENGTH=1024,
MAX_INTENT_LENGTH=2048, MAX_SUPPORTED_POINTERS=32, MAX_SUPPORTED_TOUCHES=240.

`putCharSequence(s)`: `0x00 + int32 length + UTF-8 bytes`, или `0x01` для null.

**[сервер]** Сервис принимает типы 0..38 (константы клиента 1.1.0 — до 36). Неверная версия,
тип или размер payload — запись в лог «Received invalid packet», соединение не рвётся.
Минимальный размер payload: CONFIGURE 12, KEYEVENT 16, MOTIONEVENT 5, CONFIGURE_FAILURE 4,
PACKET_VERSION_TOO_* 1.

### Таблица типов сообщений (MT_*)

| dec | hex | имя | направление/назначение |
|---|---|---|---|
| 0 | 0x00 | CONFIGURE | телефон → ТВ: `[w:int][h:int][maxPointers:byte][inputMode:byte][0][0][name:string]` (3.1) |
| 2 | 0x02 | KEYEVENT | `[index:long][action:int][keyCode:int]` — кнопки, громкость (3.2) |
| 3 | 0x03 | MOTIONEVENT | `[action:int][nPointers:u8][pointerIds:int×n]` + записи `[time:long][x:float][y:float]×n` (3.3) |
| 5 | 0x05 | SHOWIME | ТВ → телефон: `[inputType:int][imeOptions:int][privateImeOptions:cs][actionLabel:cs][actionId:int][selStart:int][selEnd:int][capsMode:int][hintText:cs][label:cs][packageName:cs][fieldId:int][fieldName:cs][hasExtracted:bool][0x7F][ExtractedText?]` |
| 6 | 0x06 | HIDEIME | ТВ → телефон: пустой пакет `{01 06 00 00}` |
| 7 | 0x07 | CONFIGURE_SUCCESS | ТВ → телефон: `[controllerNumber:int][descriptor:cs][fingerprint:cs][buildId:cs][manufacturer:cs][model:cs][sdk:int]` |
| 8 | 0x08 | CONFIGURE_FAILURE | ТВ → телефон: `[reason:int]` (3.1) |
| 9 | 0x09 | PACKET_VERSION_TOO_HIGH | ТВ → телефон: `[versionFound:int]` |
| 10 | 0x0A | PACKET_VERSION_TOO_LOW | ТВ → телефон: `[versionFound:int]` |
| 11 | 0x0B | START_VOICE | пустой (5) |
| 12 | 0x0C | STOP_VOICE | пустой |
| 13 | 0x0D | VOICE_CONFIG | `[sampleRate:int][channelConfig:int][format:int]` |
| 14 | 0x0E | VOICE_PACKET | сырые байты PCM |
| 15 | 0x0F | STRING | UTF-8 байты (≤1024); **[сервер]** каждый символ превращается в нажатия клавиш (`KeyCharacterMap`) — текст можно набрать и без IME |
| 16 | 0x10 | INTENT | URI intent'а (≤2048) |
| 17 | 0x11 | COMPLETION_INFO | ТВ → телефон: `[n:int]` + `[id:long][position:int][text:cs][label:cs]×n |
| 18 | 0x12 | IME_MESSAGE | `[subtype:byte]` + поля подтипа (1..16) |
| 19 | 0x13 | INTERACTIVE | телефон → ТВ: `[0\|1]` (3.4) |
| 20 | 0x14 | PING | пустой `{01 14 00 00}` — шлёт **только ТВ** (3.5) |
| 21 | 0x15 | PONG | пустой `{01 15 00 00}` — ответ клиента |
| 22..26 | 0x16..0x1A | REPLY_GET_* | ТВ → телефон: `[sequence:long]` + данные |
| 27 | 0x1B | DEVELOPER_STATUS | ТВ → телефон: `[bool]` |
| 28 | 0x1C | TAKE_BUGREPORT | пустой |
| 29 | 0x1D | CANCEL_BUGREPORT | пустой |
| 30 | 0x1E | BUGREPORT_STATUS | ТВ → телефон: `[status:int]` |
| 32 | 0x20 | ASSET_HEADER | `[type:cs][filename:cs][size:int][?int][nMeta:int]` + пары cs |
| 33 | 0x21 | ASSET_FOOTER | `[type:cs][size:int]` |
| 34 | 0x22 | ASSET_DATA | `[type:cs][offset:int][size:int][n:int][bytes]` |
| 35 | 0x23 | BUNDLE | `[0x00FA0000\|type:int][nEntries:short][typeIds:bytes×n]` + `[key:cs][value]`×n (3.6) |
| 36..38 | 0x24..0x26 | CAPABILITIES / second screen | клиент 1.1.0 знает только 36 (`[len:int][payload:bytes]`); **[сервер]** формат новее (3.7) |

### 3.1 CONFIGURE и режим виртуального пульта

`[width:int][height:int][maxPointers:byte][inputMode:byte][0][0][name:cs]`

- Оригинал шлёт `encodeConfigure(1, 1, 32, INPUT_MODE_VIRTUAL_REMOTE = 3, name)`, где `name` =
  `Build.MANUFACTURER + " " + Build.MODEL` — так пульт называется на ТВ.
- **[сервер]** `width`/`height` — 1..10000, `maxPointers` — 1..32, `inputMode` — 0..3 (0 →
  считается 3). Иначе — CONFIGURE_FAILURE с причиной: **1** размер вне диапазона,
  **2** неподдерживаемый inputMode, **4** maxPointers вне 1..32, **0** не удалось создать
  виртуальное input-устройство.
- **[живой бокс]** со значением 24 в четвёртом байте (принятым за «maxTouches») сервис отвечал
  `reason 2`; с `(1, 1, 32, 3)` — CONFIGURE_SUCCESS.
- **[сервер]** при успехе сервис создаёт виртуальное input-устройство «virtual-remote»
  (`controllerNumber` и `descriptor` из него и попадают в CONFIGURE_SUCCESS), распознаватель
  жестов для выбранного режима и голосовой канал; после CONFIGURE_SUCCESS присылает
  DEVELOPER_STATUS (27, 1 байт) и сообщение типа 38 (16 байт) — клиент их игнорирует.
- В режиме 3 клиент шлёт сырые пиксели экрана телефона (density 1.0), а жесты до D-pad
  разбирает сам ТВ (3.3).

### 3.2 KEYEVENT

`[index:long][action:int][keyCode:int]` — **[сервер]**, совпадает с `encodeKeyEvent(index, action, keyCode)`.

- `index` — сквозной счётчик клиента, сервис его отбрасывает.
- `action`: 0 = ACTION_DOWN, 1 = ACTION_UP; другие значения игнорируются. Meta-state
  в протоколе нет.
- Нажатие = два сообщения: DOWN, затем UP; удержание = DOWN … UP. Так делает оригинал
  (`sendKeyEvent(keyCode, action)` из `onKeyDown`/`onKeyUp`).
- **[сервер]** DOWN/UP уходят в виртуальное input-устройство ТВ, т.е. повторы при удержании
  обрабатываются системой ТВ как у физического пульта; нажатые кнопки сервис отслеживает
  и отпускает при переконфигурации.
- **[живой бокс]** DOWN+UP `KEYCODE_DPAD_RIGHT` (22) сдвинул фокус лаунчера ровно на одну плитку.

### 3.3 MOTIONEVENT и разбор жестов

`[action:int][nPointers:u8][pointerIds:int×n]` + `k` записей `[time:long][x:float][y:float]×n`.

- Числа записей на проводе **нет**: `k` выводится из размера payload —
  `(size − 5 − 4·n) / (8 + 8·n)`, остаток обязан быть нулевым, `k ≤ 240`.
- `action` — полный `MotionEvent.getAction()` (действие в младшем байте, индекс указателя
  в старшем); `time` — `getEventTime()` в мс; координаты — пиксели. Один пакет = один
  `MotionEvent`: сначала исторические записи, затем текущая (`MotionEventUtils`).
- **[сервер]** ограничение: указателей не больше 31 с id 0..31, иначе «invalid pointer id».

Разбор жестов в режиме `INPUT_MODE_VIRTUAL_REMOTE` **[сервер]** (распознаватель в сервисе):

- пока указатель не отошёл на **10 единиц** от точки-якоря, ничего не происходит;
- при превышении — нажатие D-pad по направлению (вправо 22, влево 21, вверх 19, вниз 20),
  якорь переносится в текущую точку;
- следующее нажатие не раньше чем через 250 мс после предыдущего (интервал сокращается:
  горизонталь ×0.7 до 100 мс, вертикаль ×0.9 до 190 мс);
- ACTION_UP без единого отклонения на ≥10 от точки касания и строго одним указателем = тап
  → `DPAD_CENTER` (23); второе касание отключает тап.

**[живой бокс]** DOWN(500,500) → MOVE(540,500) через 16 мс → UP дало ровно одно нажатие
«вправо», без DPAD_CENTER.

### 3.4 INTERACTIVE и клавиатура

`[0|1]`. **[сервер]**

- Первый интерактивный клиент → сервис делает свою виртуальную клавиатуру текущим IME
  (и, если на экране есть поле ввода, присылает SHOWIME); когда интерактивных клиентов
  не остаётся — возвращает прежний IME.
- IME-команда от неинтерактивного клиента тоже активирует его — первый `commitText`
  сработает и без INTERACTIVE.
- IME-команды выполняются только когда виртуальный IME зарегистрирован в системе,
  иначе отбрасываются («with unregistered IME»).

**[живой бокс]** Требования и живая проверка (04.12.2026):

- На `.21` `ImeBridgeService` есть в системе, но не в `enabled_input_methods` — включить:
  `ime enable com.google.android.tv.remote.service/.ImeBridgeService` (обратимо: `ime disable`).
  На `.23` прошивка включает его с завода.
- Пока нет интерактивных клиентов, сервис держит прежний IME; с первым активным — переключает
  `default_input_method` на мост (проверено по `dumpsys input_method`: mCurMethodId =
  `…service/.ImeBridgeService`), с уходом последнего — возвращает.
- «Пустые» редакторы с `inputType=0` (лаунчер так делает всегда) сервис игнорирует — по коду
  `onStartInput`; SHOWIME приходит только на настоящее текстовое поле.
- **Живой цикл подтверждён** (бокс `.23` как ТВ, JVM-клиент): фокус в поле → SHOWIME через
  ~0.5 с с реальным EditorInfo (`inputType=1`, `imeOptions=6` (IME_ACTION_DONE), `hintText`,
  `packageName`); `setComposingText("abc")` появился в поле на ТВ (лог тестового приложения:
  `text now: "abc"`); `finishComposingText()` очистил. Подтипы IME_MESSAGE сверены с серверным
  парсером (`c.b.a`): 1=editor action, 2=setComposingText, 3=commitText,
  4=deleteSurroundingText, 8=finishComposingText — совпадают с энкодером клиента.

### 3.5 Keepalive

**[сервер]**

- PING шлёт **только ТВ**: первый — сразу после подключения, дальше после каждого успешно
  разобранного пакета клиента таймер переносится на следующий PING — через 120 с
  (неинтерактивный клиент) или 5 с (интерактивный). Клиент обязан отвечать PONG.
- Один цикл: PING → ожидание PONG **120 с** (интерактивному клиенту — **1,5 с**) → пауза
  **115 с** (соотв. **3,5 с**) → следующий PING. **Три неотвеченных подряд — разрыв соединения.**
- Клиентский PING сервис не разбирает (unknown type, только запись в лог), поэтому клиент
  сам пинги не шлёт и держит чтение без таймаута. Практический вывод: тишина дольше ~20 с
  при интерактивном клиенте означает, что ТВ пропал.

**[живой бокс]** неинтерактивный клиент за 130 с получил два PING — сразу после подключения
и через ~120 с.

### 3.6 BUNDLE

`[marker|type:int][nEntries:short][typeIds:bytes×n]`, затем для каждой записи `key:cs` и значение.

- marker: `0x00FA0000` internal, `0x03E80000` external; `type` — младший байт, 1..4
  (`BM_S_HELLO`=1, `BM_C_HELLO`=2, `BM_S_HELLO2`=3, `BM_C_CURRENT_ID`=4).
- Типы значений: BYTE=0, SHORT=1, INTEGER=2, LONG=3, FLOAT=4, BOOLEAN=5, STRING=6.
- **[сервер]** поле `key` обязательно: сервис читает `ключ:cs` + значение для каждой записи
  и собирает из них `Bundle`; неизвестный тип или чужой marker — ошибка разбора.

### 3.7 Типы 36–38 («second screen», новее клиента 1.1.0)

**[сервер]** 36: `[serviceType:int 256..258][int][int][len:int][bytes]`; 37: `[int][len:int][bytes]`;
клиент их не использует. 38 приходит от ТВ после CONFIGURE_SUCCESS (наблюдалось 16 байт).

### IME-подтипы (MT=18)

1 performEditorAction(int), 2 setComposingText(cs,int), 3 commitText(cs,int),
4 deleteSurroundingText(int,int), 5 beginBatchEdit, 6 commitCompletion, 7 endBatchEdit,
8 finishComposingText, 9 requestCursorUpdates(int), 10 setComposingRegion(int,int),
11 setSelection(int,int), 12 getTextBeforeCursor(long,int,int), 13 getTextAfterCursor(long,int,int),
14 getCursorCapsMode(long,int), 15 getExtractedText(long,request:int×4,int), 16 getSelectedText(long,int).

**[сервер]** На этом сервисе подтипы 14 и 16 при разборе поменяны местами относительно
энкодера клиента 1.1.0 (14 → getSelectedText, 16 → getCursorCapsMode) — учесть в IME-мосте.

## 4. Сопряжение (Google Polo)

`PairingClient.PairingThread.run()` (evidence `ev_ac8769b2`):
- SSL-сокет к (host, port+1) через `DummySSLSocketFactory.fromKeyManagers(...)` — сервер НЕ валидируется.
- `PairingContext.fromSslSocket(socket, false)` — сертификаты клиента/сервера из SSLSession.
- `ClientPairingSession(WireFormat.JSON.getWireInterface(ctx), ctx, serviceName, deviceName)`.
- `EncodingOption(ENCODING_HEXADECIMAL=3, symbolLength=4)` для входа и выхода; роль INPUT_DEVICE=1.

**Провод Polo (JsonWireAdapter):** каждое сообщение = `int32 BE длина + UTF-8 JSON`.
Конверт (JsonMessageBuilder):
```json
{"protocol_version":1,"status":200,"type":<int>,"payload":{...}}
```
Типы: PAIRING_REQUEST=10, PAIRING_REQUEST_ACK=11, OPTIONS=20, CONFIGURATION=30,
CONFIGURATION_ACK=31, SECRET=40, SECRET_ACK=41. Статусы: OK=200, ERROR=400,
BAD_CONFIGURATION=401, BAD_SECRET=403. Секреты в JSON — base64.

**Обмен (клиент):**
1. `PAIRING_REQUEST {"service_name":...,"client_name":...}` → `PAIRING_REQUEST_ACK {"server_name":?}`
2. `OPTIONS {"input_encodings":[{type:3,symbol_length:4}],"output_encodings":[...],"preferred_role":1}`
   → `OPTIONS` от ТВ → выбрать общую конфигурацию
3. `CONFIGURATION {"encoding":{type:3,symbol_length:4},"client_role":1}` → `CONFIGURATION_ACK {}`
4. ТВ показывает на экране 4 hex-символа (PIN); пользователь вводит их в телефоне.
5. Телефон: `gamma = hexDecode(PIN)` (2 байта: 1 байт `alphaPrefix`, 1 байт nonce)
   → проверить `checkGamma(gamma)` → отправить `SECRET {"secret": base64(alpha)}`.
6. Получить `SECRET_ACK` → успех → сохранить сертификат ТВ в keystore → переподключиться на порт управления.

**Крипто (PoloChallengeResponse):**
```
alpha = SHA-256( clientModulus | clientExponent | serverModulus | serverExponent | nonce )
gamma = alpha[0:nonceLen] | nonce        → отображается как 4 hex-символа (nonceLen = 1)
```
Модули/экспоненты RSA — minimal big-endian (без ведущих нулей). При несовпадении сервер отклоняет сопряжение с `BAD_SECRET` (403).

**Серверная сторона [сервер]:**

- Ошибки: `BAD_CONFIGURATION` (401), `BAD_SECRET` (403), всё остальное — generic 400.
- Код на экране показывает `PairingCodeActivity` сервиса. Как только диалог уходит с переднего
  плана (`onStop`), сервис отменяет сопряжение: в сессию летит
  `{"protocol_version":1,"status":400}` **без `type`**, сокет закрывается.
  **[живой бокс]** generic 400 на SECRET — это был закрытый диалог (тестовый клиент запускали
  на самом боксе, и его активность перекрывала диалог с кодом), а не ошибка в формуле alpha.

## 5. Голос (этап 1.5) — проверено на живом боксе

Формат звука — как `VoiceInput` оригинала: `AudioRecord(audioSource=1 MIC, sampleRate=8000,
channelConfig=16 MONO, format=2 PCM_16BIT)`. Обмен идёт по каналу управления:

1. Пульт → ТВ: `START_VOICE` (11) — просьба открыть наш микрофон.
2. **[сервер]** сервис нажимает на ТВ `KEYCODE_SEARCH` (84) и через **0.5–1.3 с** шлёт пульту
   `START_VOICE` (11): микрофон открыт.
3. Пульт → ТВ: `VOICE_CONFIG` (13) `[sampleRate=8000][channels=16][encoding=2]`, затем поток
   `VOICE_PACKET` (14): PCM16LE кусками по 1600 байт (100 мс), **10 в секунду, в реальном времени**.
4. Пока ТВ слушает, на лаунчере раскрыта строка ассистента с индикатором уровня и **живым
   частично распознанным текстом**.
5. ТВ → пульт: `STOP_VOICE` (12) — микрофон закрыт. Либо ТВ распознал конец фразы (~2.8 с после
   своего `START_VOICE` в тесте с WAV-файлом речи), либо не дождался звука (**~8.8 с** тишины).
   После распознавания открывается экран глобального поиска с результатами; BACK возвращает
   на лаунчер.
6. Пульт, остановивший поиск раньше ТВ (пользователь передумал, ушёл с экрана), шлёт `STOP_VOICE`.
   Пакеты, ушедшие после `STOP_VOICE` от ТВ, игнорируются — соединение не рвётся.

Речь 8 кГц/моно/PCM16 в 100-мс кусках распознаётся (тест — синтезированная речь из WAV-файла).
Если ТВ не открывает микрофон за 5 с, пульт отзывает запрос (`STOP_VOICE`) и сообщает об ошибке.

После сессии **без звука** строка ассистента может остаться раскрытой с фокусом внутри: кнопки
D-pad до сетки плиток не доходят, пока не нажат BACK. После сессий из Android-приложения
лаунчер возвращался в исходное состояние сам.

### 5.1. Голос через Bluetooth Classic

**[живой бокс, Android TV 9]** Служба Android TV Remote принимает те же пакеты v1 на защищённом RFCOMM-сокете с UUID из раздела 1. Пара создаётся средствами Bluetooth. Сетевого подключения и Polo для этого канала не требуется.

В режиме «Classic HID + голос» кнопки остаются на HID. Для каждого запроса открывается отдельный RFCOMM-сокет: `CONFIGURE` → `CONFIGURE_SUCCESS` → `START_VOICE` → ответ `START_VOICE` → `VOICE_CONFIG` и PCM, как в разделе 5. На `PING` отвечаем `PONG`. При отпускании кнопки отправляем `STOP_VOICE` и даём ТВ до 1,5 с на ответ перед закрытием сокета. Если ТВ завершил запись сам, повторный `STOP_VOICE` не нужен.

Это позволяет открыть микрофон даже после смены GATT handles при перезапуске приложения. Если RFCOMM не удалось настроить до отправки `START_VOICE`, пульт пробует ATVV. После отправки запроса переключения нет: иначе поиск на ТВ запустится дважды.

## 6. Проверка на живом боксе

Живой бокс: `192.168.1.21` (Android 9, SDK 28). Всё ниже выполнено JVM-клиентом из этого
репозитория без Android:

| что | результат |
|---|---|
| порты | управление 6466, сопряжение 6467; TLSv1.2, mTLS |
| Polo | PAIRING_REQUEST → … → SECRET → `SECRET_ACK 200`; сертификат ТВ сохранён |
| канал управления | `CONFIGURE (1,1,32,3)` → CONFIGURE_SUCCESS (`manufacturer=X3 model=Model-X3 sdk=28`) |
| keepalive | PING сразу после подключения и через ~120 с; PONG отправлен, соединение живо |
| KEYEVENT | DPAD_RIGHT / DPAD_LEFT по одному нажатию, фокус лаунчера двигается |
| MOTIONEVENT | синтетический свайп → ровно одно нажатие D-pad, тапа нет |
| INTERACTIVE | уходит сразу после TLS; ТВ шлёт PING каждые ~5 с, PONG — автоматически |
| голос | START_VOICE → START_VOICE от ТВ через ~0.5 с → VOICE_CONFIG + VOICE_PACKET 10/с (87 пакетов ≈ 140 КБ на проводе за 8.8 с) → STOP_VOICE от ТВ; речь из WAV распознана |
| SHOWIME | бокс `.23`: полный цикл живьём — EditorInfo при фокусе поля, setComposingText отражается в поле, finishComposingText очищает; бокс `.21`: требует `ime enable` ImeBridgeService (см. 3.4); HIDEIME (type 6) приходит периодически даже без поля ввода |

Инструмент — `LivePair` (см. README): клиент запускается **с компьютера**, код с экрана ТВ
читается по read-only скриншоту через adb (`adb exec-out screencap -p`) и подаётся через
`--pin-file`, чтобы не перекрывать диалог сопряжения на ТВ. Проверять кнопки и свайпы нужно
тем, что не меняет состояние бокса: на лаунчере — DPAD_RIGHT, затем DPAD_LEFT. После голосовой
сессии сверить лаунчер с исходным скриншотом (строка ассистента, фокус) и вернуть как было.

Тот же путь проверен и **самим Android-приложением** — в роли пульта второй бокс на Android 9
(`192.168.1.23`): mDNS-поиск находит боксы в сети, сопряжение через интерфейс (код с экрана ТВ),
переподключение по сохранённому identity без нового сопряжения, INTERACTIVE на первом запуске,
D-pad, трекпад (быстрый длинный свайп ТВ читает как два шага D-pad) и голосовой тракт — у бокса
нет микрофона, шла тишина, ТВ закрыл его через 8.8 с.

При отладке по adb: logcat схлопывает одинаковые строки подряд (`chatty: identical N lines`) —
по «пропавшим» строкам TX нельзя судить о потерях; счётчик байтов соединения (`ss -tin`) честный.

## 7. Источники (evidence id)

- `ev_cbed7fd2` / `ev_e9328b52` — package summary (JADX)
- `ev_a6f8e334` — manifest + strings (apktool)
- `ev_9ad57426` / `ev_2b0a9e8c` — PacketConstants (поля + clinit)
- `ev_c4a01579` — PacketEncoder.<clinit> (готовые пакеты ping/pong/voice)
- `ev_98aec247`, `ev_c4a2b6cc`, `ev_18392afc` — KEYEVENT / MOTIONEVENT / CONFIGURE
- `ev_1810eac8` — onSslHandshakeFailed → PairingClient(host, port+1, ...)
- `ev_ac8769b2` — PairingThread.run (Polo/JSON/hex4)
- `ev_67a86659` — TcpClient.connectImpl (mTLS)
- `ev_44960ab7` / `ev_d2a33744` — PairingClient / PairingThread
- `ev_a443364` — VoiceInput (AudioRecord)
- `ev_ad24c809` / `ev_a07815bc` — Bluetooth UUID / mDNS address

Серверная сторона (декомпил сервиса бокса, в репозиторий не входит): парсер `c.b.a` и таблица
минимальных размеров `c.a.a`; обработчики `service.ad`, `service.RemoteService`; распознаватель
жестов `service.P`; keepalive `service.aa`; сопряжение `service.pairing.*`.

## 8. Известный баг прошивки .22 (Ugoos AM3): краш RemoteService при быстром reconnect

`com.google.android.tv.remote.service` на прошивке Ugoos падает при остановке
`ImeBridgeService`:

```
Unable to stop service ImeBridgeService@...
  → IllegalArgumentException: Service not registered: bif@...
  → LoadedApk.forgetServiceDispatcher → ContextImpl.unbindService
  → ImeBridgeService.onDestroy(PG:1)
```

`onDestroy()` вызывает `unbindService()` по уже отвязанному коннекту — ошибка жизненного
цикла внутри самого APK сервиса. Триггер — не клавиатура, а пульт: если клиент отключается
и переподключается в течение ~1.5 с, остановка IME-моста гоняется с новым `openInputBridge()`,
процесс падает целиком, и Android откладывает перезапуск по backoff (порт 6466 закрыт,
`ECONNREFUSED`, пока сервис не поднимется сам).

Со стороны клиента не хаммерить: один адрес — одна проба за раз (в приложении это
`probing` в MainActivity: mDNS-находка и проверка запомненных адресов не дублируются).
