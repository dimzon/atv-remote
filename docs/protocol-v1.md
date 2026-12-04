# Протокол Android TV Remote v1 («старый»)

Спецификация восстановлена статическим реверсом Google `Android TV 1.1.0.3876957.apk`
(`com.google.android.tv.remote`, SHA-256 `b769dcf82ddffe68fa80718026e3f915b6f58688133dbe09334e61af55e9b0d1`)
через JADX 0.7.1 / apktool 3.0.3. Ссылки на evidence-id из сессии реверса приведены там, где важно.

**Статус:** это наблюдаемый формат проводных сообщений конкретного артефакта. Наличие других
версий протокола на других ТВ не предполагается. APK не исполнялся.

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
сертификаты (mTLS). Поверх TLS — поток пакетов из раздела 3. Keepalive: MT_PING/MT_PONG.

Клиентский сертификат: self-signed RSA, генерируется и хранится в keystore (`KeyStoreManager`):
- файл `atvremote.keystore`, пароль `KeyStore_Password`;
- алиас локальной identity `atvremote-remote`, алиас сохранённого сертификата ТВ `atvremote-local`,
  шаблон `atvremote-remote-%s`; на новых Android — `AndroidKeyStore`.
- `DynamicTrustManager`: доверяет системным корням + сохранённым сертификатам ТВ.

Современные Android (API 29+) отключают TLSv1.0/1.1 и legacy-шифры → в своём SSL-фактори
 protoколы/шифры включаем явно.

## 3. Формат пакета (PacketConstants / PacketEncoder)

```
offset 0:      version = 0x01              (PACKET_VERSION)
offset 1:      message type (byte, 0..36)  (MT_*)
offset 2..3:   payload size (short, BE)    (PAYLOAD_SIZE_OFFSET)
offset 4..:    payload
```
HEADER_SIZE=4, MAX_PACKET_SIZE=65539 (= 4 + 65535), MAX_STRING_LENGTH=1024,
MAX_INTENT_LENGTH=2048, MAX_SUPPORTED_POINTERS=32, MAX_SUPPORTED_TOUCHES=240.

`putCharSequence(s)`: `0x00 + int32 length + UTF-8 bytes`, или `0x01` для null.

### Таблица типов сообщений (MT_*)

| dec | hex | имя | направление/назначение |
|---|---|---|---|
| 0 | 0x00 | CONFIGURE | телефон → ТВ: `[w:int][h:int][maxPointers:byte][maxTouches:byte][0][0][name:string]` |
| 1 | 0x01 | (bundle var BYTE) | — |
| 2 | 0x02 | KEYEVENT | `[index:long][keycode:int][metaState:int]` — кнопки, громкость |
| 3 | 0x03 | MOTIONEVENT | `[action:int][nPointers:u8][pointerIds:int×n][nRecords:u8]` + записи: `[time:long][x:float][y:float]×n` (dip) |
| 4 | 0x04 | (bundle var FLOAT) | — |
| 5 | 0x05 | SHOWIME / bundle var BOOLEAN | `[inputType:int][imeOptions:int][privateImeOptions:cs][actionLabel:cs][actionId:int][selStart:int][selEnd:int][capsMode:int][hintText:cs][label:cs][packageName:cs][fieldId:int][fieldName:cs][hasExtracted:bool][0x7F][ExtractedText?]` |
| 6 | 0x06 | HIDEIME / bundle var STRING | пустой пакет `{01 06 00 00}` |
| 7 | 0x07 | CONFIGURE_SUCCESS | `[controllerNumber:int][name:cs][fingerprint:cs][id:cs][manufacturer:cs][model:cs][sdk:int]` |
| 8 | 0x08 | CONFIGURE_FAILURE | `[reason:int]` |
| 9 | 0x09 | PACKET_VERSION_TOO_HIGH | `[versionFound:int]` |
| 10 | 0x0A | PACKET_VERSION_TOO_LOW | `[versionFound:int]` |
| 11 | 0x0B | START_VOICE | пустой |
| 12 | 0x0C | STOP_VOICE | пустой |
| 13 | 0x0D | VOICE_CONFIG | `[sampleRate:int][channelConfig:int][format:int]` |
| 14 | 0x0E | VOICE_PACKET | сырые байты PCM |
| 15 | 0x0F | STRING | UTF-8 байты (≤1024) |
| 16 | 0x10 | INTENT | URI intent'а (≤2048) |
| 17 | 0x11 | COMPLETION_INFO | `[n:int]` + `[id:long][position:int][text:cs][label:cs]×n` |
| 18 | 0x12 | IME_MESSAGE | `[subtype:byte]` + зависимые поля (1..16) |
| 19 | 0x13 | INTERACTIVE | `[bool]` |
| 20 | 0x14 | PING | пустой `{01 14 00 00}` |
| 21 | 0x15 | PONG | пустой `{01 15 00 00}` |
| 22..26 | 0x16..0x1A | REPLY_GET_* | `[sequence:long]` + данные |
| 27 | 0x1B | DEVELOPER_STATUS | `[bool]` |
| 28 | 0x1C | TAKE_BUGREPORT | пустой |
| 29 | 0x1D | CANCEL_BUGREPORT | пустой |
| 30 | 0x1E | BUGREPORT_STATUS | `[status:int]` |
| 32 | 0x20 | ASSET_HEADER | `[type:cs][filename:cs][size:int][?int][nMeta:int]` + пары cs |
| 33 | 0x21 | ASSET_FOOTER | `[type:cs][size:int]` |
| 34 | 0x22 | ASSET_DATA | `[type:cs][offset:int][size:int][n:int][bytes]` |
| 35 | 0x23 | BUNDLE | `[marker:int=0x010A0000|type:int(1..4)][nEntries:short][types:bytes][key:cs][value]×n]` |
| 36 | 0x24 | CAPABILITIES | `[len:int][payload:bytes]` |

Bundle-маркеры: `0x010A0000` internal (`BM_*`: S_HELLO=1, C_HELLO=2, S_HELLO2=3, C_CURRENT_ID=4).
Типы bundle-переменных: BYTE=0, SHORT=1, INTEGER=2, LONG=3, FLOAT=4, BOOLEAN=5, STRING=6.

`MIN_MESSAGE_LENGTH` (по индексу типа): [0]=12, [2]=16, [3]=5, [5..7]=0, [8]=4, [9]=1, [10]=1.

### IME-подтипы (MT=18)

1 performEditorAction(int), 2 setComposingText(cs,int), 3 commitText(cs,int),
4 deleteSurroundingText(int,int), 5 beginBatchEdit, 6 commitCompletion, 7 endBatchEdit,
8 finishComposingText, 9 requestCursorUpdates(int), 10 setComposingRegion(int,int),
11 setSelection(int,int), 12 getTextBeforeCursor(long,int,int), 13 getTextAfterCursor(long,int,int),
14 getCursorCapsMode(long,int), 15 getExtractedText(long,request:int×4,int), 16 getSelectedText(long,int).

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

**Обмен ( клиент ):**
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

## 5. Голос (этап 1.5)

`VoiceInput`: `AudioRecord(audioSource=1 MIC, sampleRate=8000, channelConfig=16 MONO,
format=2 PCM_16BIT)`. Перед START_VOICE отправить VOICE_CONFIG(8000, 16, 2), затем
START_VOICE, поток VOICE_PACKET(PCM bytes), STOP_VOICE.

## 6. Заметка по живому боксу (192.168.1.21, Android 9)

Проверено на реальном ТВ-боксе: сервер слушает 6466/6467; TLS-handshake на 6466
отклоняется до сопряжения (ожидаемо), на 6467 — проходит. Сообщения Polo
PAIRING_REQUEST/OPTIONS/CONFIGURATION и CONFIGURATION_ACK принимаются сервером без
замечаний; ТВ показывает 4 hex-символа, они совпадают с локально вычисленным
`gamma = alpha[0] | nonce`. При отправке SECRET сервер этого экземпляра отвечает
`{"protocol_version":1,"status":400}` (generic error) вместо ожидаемого `SECRET_ACK`.
Причина не в формуле alpha (совпадает с декомпилированным `AtvRemoteService.apk`) и не
в Gson-экранировании (исправлено: `disableHtmlEscaping()`). Требуется дополнительная
отладка именно серверной реализации на этом боксе; на JVM-loopback полный цикл
сопряжения проходит (see `PoloPairingLoopbackTest`).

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
