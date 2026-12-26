# Tuya SmartLife 7.11.6 и универсальный ИК-хаб: протоколы, облако, интеграция

> **Статус.** Спецификация собрана 2026-12-25 по декомпилу `com.tuya.smartlife` 7.11.6
> (base + arm64 split, 56 926 классов), apktool-разбору, нативным библиотекам
> `libnetwork-android.so` / `libthing_security*.so`, публичным референсам и безопасным
> живым проверкам в локальной сети. Живьём подтверждены: пассивное обнаружение Tuya-устройства
> по UDP/6667 (протокол 3.3) и приём подписи мобильного ATOP `thing.m.user.username.token.get`
> правильным профилем 7.11.6. **Не проверены живьём** сопряжение/провижининг, IR-API
> `tuya.m.infrared.*`, отправка DP 201 и обучение DP 202 — в сессии не было ни Tuya-хаба
> с известными `devId/localKey`, ни аккаунта Tuya. Это явно помечено ниже.
>
> Обозначения: **[APK]** — прочитано в APK/декомпиле; **[натив]** — строки/интерфейс
> нативной библиотеки; **[реф]** — публичные реализации/доки Tuya и сообщества;
> **[живой]** — проверено в этой сессии; **[не проверено]** — требует хаба/аккаунта.

---

## 1. Что такое SmartLife 7.11.6 и где в нём IR-логика

### 1.1 Пакет и состав

| Параметр | Значение |
|---|---|
| Пакет | `com.tuya.smartlife`, Smart Life, versionName `7.11.6`, versionCode `865` |
| APK | `D:\ATV-REMOTE-IR\apks\phone\com.tuya.smartlife\base.apk` (166 МБ) + `split1-split_config.arm64_v8a.apk` (50 МБ) |
| SDK | Thing Smart SDK (пакеты `com.thingclips.smart.*`, `com.thingclips.sdk.*`), SDK/core `7.11.0` по умолчанию (`ThingSdk.getSdkVersion/getDeviceCoreVersion`) |
| Сборка | minSdk 24, target/compileSdk 36; приложение на Java/Kotlin + RN/Lynx + TUNI-плагины + нативные `.so` |
| Подпись | сертификат `CN=www.tuya.com`; SHA-256 `0F:C3:61:99:9C:C0:C3:5B:A8:AC:A5:7D:AA:55:93:A2:0C:F5:57:27:70:2E:A8:5A:D7:B3:22:89:49:F8:88:FE` |

Основные слои:

- `com.thingclips.smart.android.network.*` — мобильный ATOP-клиент (`POST /api.json`),
  подпись `ThingApiSignManager`, шифрование `et=3`, домены/пиннинг;
- `com.thingclips.sdk.hardware.*`, `com.thingclips.smart.android.hardware.service.*`,
  `com.thingclips.smart.android.device.ThingNetworkInterface/ThingNetworkApi` — локальный
  LAN-протокол Tuya, discovery UDP 6666/6667/7000, TCP 6668;
- `libnetwork-android.so` — нативная реализация локального протокола (фрейминг 55AA/6699,
  AES-ECB/GCM, session-key handshake, CRC/HMAC, DTLS/TLS для отдельных сценариев);
- `com.thingclips.smart.security.jni.*` + `libthing_security.so` /
  `libthing_security_algorithm.so` — нативная подпись мобильных запросов и ключи;
- `com.thingclips.smart.scene.*` — сцены/автоматизации, включая IR-действия;
- `com.thingclips.smart.infraredsubdev_storage_*`, `InfraredSubDeviceArcherCell` — только
  отображение/настройки видимости IR-субдевайсов;
- TUNI-плагины (`assets/thing_plugin_config.json`), мини-аппы и RN/Lynx-панели —
  динамические UI-компоненты, догружаемые из облака.

### 1.2 Где именно живёт управление ИК-хабом

В base APK **нет** IR-панели, IR-базы кодов и строк `send_ir`/`compressPulse`/`keydata.get`.
Проверено поиском по dex/res/assets: `send_ir`, `study_exit`, `compressPulseList`,
`keydata.get`, `infrared.gateway` отсутствуют. Кэшированные мини-аппы в
`D:\ATV-REMOTE-IR\tmp\tuya_miniapp` — это `IPC Smart Push`, `SingleDevicePair` и
«Голосовой помощник стороннего производителя», не IR.

При этом в base APK есть точки интеграции с IR:

- `com.thingclips.smart.scene.model.constant.ActionConstantKt`:
  `ACTION_TYPE_IRISSUEVII = "irIssueVii"`, `ACTION_TYPE_INFRARED = "irIssue"`;
  `irIssueVii` входит в `localExecuteArray`/`newLocalExecuteArray` (сцена может выполняться локально).
- `IThingDevice.infraredPublishDps(subDevId, actionDps, reportDps, callback)` — интерфейс
  публикации IR DPS через физический хаб; в base есть только заглушки matter-реализаций,
  рабочая реализация приходит из динамического плагина/панели.
- `DeviceRespBean.BASE_ATTRIBUTE_INFRARED_GATEWAY = 256` (флаг атрибута шлюза);
  `ProductBean.hasInfrared()` — бит `capability & 8192`; `DeviceBean.isInfraredSubDev()` /
  `isInfraredWifi()` различают виртуальный IR-субдевайс и Wi-Fi IR-хаб (capability & 1).
- `ThingDeviceType.InfraredGateway = 7` (в `tunihomedatamanager`).
- IR-панель/плагин (`com.thingclips.smart...infrared`) в этой сборке не скачан; именно она
  содержит вызовы `tuya.m.infrared.*` и UI выбора пультов. Поэтому точные формы ответов
  `gateway.get`/`keydata.get` ниже взяты из сообщества/референсов и помечены как
  **[реф]/[не проверено]**, а не как дословный дамп 7.11.6.

### 1.3 Модель IR-устройства Tuya

| Сущность | Где живёт | Идентификаторы | Примечание |
|---|---|---|---|
| Физический IR-хаб (Wi-Fi blaster) | локальная сеть + облако | `devId` (20–22 символа), `localKey` (16 ASCII), `productKey`, `ip`, `uuid`, `mac`, `version` (3.3/3.4/3.5) | именно он принимает DP 201/202 по TCP 6668 |
| Виртуальный IR-пульт (TV/AC/…) | **только облако** | `remoteId`, `devTypeId`, `gwId`/`parentDevId`, `vender` | не LAN-устройство: у хаба нет его `cid`, `devid not found` |
| Ключи пульта | облако (`keydata.get`) + кэш приложения | `keyName`, `keyCode`, `compressPulse`, `head`/`exts` | локально хаб отдаёт только выученные коды (DP 202) |

Категория IR-хаба в Tuya — `qt` (универсальный ИК-пульт); в списках устройств также
встречаются виртуальные субдевайсы с `deviceTopo.parentDevId` = `devId` хаба и/или
`communication.infrared`. В `DeviceRespBean` есть блок `communication.infrared` (`DevModule`).

---

## 2. Обнаружение, сопряжение и получение ключей

> Подробный разбор провижининга (EZ/SmartLink, AP с TLS-PSK, BLE и облачные токены) —
> в отдельном документе [protocol-tuya-pairing.md](protocol-tuya-pairing.md).

### 2.1 Как SmartLife ищет устройства

- **LAN discovery Tuya**: `GwBroadcastMonitorService` слушает UDP **6666**, **6667**,
  **7000**, держит `WifiManager.MulticastLock`; отправляет broadcast JSON
  `{"ip":"<ip телефона>","from":"app"}` на `255.255.255.255:7000` (и на подсеть) через
  `ThingNetworkInterface.sendBroadcast`, `FrameTypeEnum.APP_SEND_BROADCAST`,
  `ProtocolVersion.LAN_PROTOCOL_VERSION_3_5`.
- Приём: 6666 — старые plaintext-анонсы 3.1; 6667 — AES-ECB-анонсы 3.2/3.3/3.4; 6669 —
  AP-режим; 7000 — solicited discovery 3.5 (запрос/ответ 6699 GCM).
- **BLE-сканирование**: `IThingActivatorScanDevice.startBlueToothDeviceSearch(...)` и
  `ActivatorBuilder` (EZ/AP/BLE), `ThingBleManager`; BLE-провижининг использует
  `thing.m.device.active`, `m.thing.device.auth.key.get`, `thing.m.device.bind.status.get`
  и т.п.
- **AP-режим**: точка доступа устройства (`SmartLife|SL` и т.п.), телефон подключается к ней;
  приложение/мини-апп `SingleDevicePair` шлёт Wi-Fi-креды и токен активации.
- **mDNS/NSD**: SDK содержит `com.thingclips.sdk.mdns` и NSD-хелперы, но для IR-хаба
  основной путь — UDP discovery; mDNS не является обязательным.

### 2.2 Провижининг (как добавляется хаб)

В SDK есть фабрики `IThingDeviceActivator`: `newActivator`, `newEZWifiConfigDevActivator`
(SmartConfig/EZ), `newAutoConfigDevActivator`, `newApContinueConfig`/`newOptimizedActivator`
(AP), `newQRCodeDevActivator`, `newGwActivator`, `newGwSubDevActivator`, BLE-варианты.
`ActivatorBuilder` несёт `ssid`, `password`, `token`, `timeout`, `context`, `listener`.
Последовательность в общем виде:

1. Вход в аккаунт, получение домашнего `gid`/`homeId`.
2. Запрос токена активации через облачный API (в SDK видны `thing.m.device.token.create`,
   `thing.m.device.list.token` v5.0, `thing.m.device.qrcode.token.create`; в BLE-ветке
   `thing.m.device.list.token` v5.0 с `token`).
3. Передача `ssid/password/token` устройству выбранным способом (EZ/AP/BLE/QR); устройство
   подключается к Wi-Fi и активируется в облаке, привязывается к дому.
4. Приложение получает `devId` (и `uuid`/`mac`/`productKey`) и сохраняет устройство.
5. Облако выдаёт/хранит `localKey`; приложение забирает его из списка устройств или через
   `thing.m.device.key.get` / `thing.m.device.get`.

**Практический вывод:** для «Пассатижей» не нужно повторять провижининг Tuya (BLE-ключи,
EZ-крипто, токены активации, MFA/капча, региональные домены — это большой и хрупкий пласт).
Хаб один раз добавляется в официальном Smart Life, а «Пассатижи» получают `devId/localKey`
через облако (однократно) или вручную.

### 2.3 Какие данные нужны и откуда их взять

| Данные | Где взять | Замечание |
|---|---|---|
| `devId` хаба | `m.life.my.group.device.list` v2.2, `m.life.app.smart.local.device.list` v1.1, `thing.m.device.get` v4.1, OpenAPI, или UDP-анонс (`gwId`) | **именно `devId` хаба**, не `remoteId` виртуального пульта |
| `localKey` | `thing.m.device.get` v4.1 (поля `localKey`/`secKey`), `m.life.my.group.device.list` (если отдаёт), `thing.m.device.key.get` v1.0 (`{"gwId": devId}`), OpenAPI/tinytuya | 16 ASCII; **меняется при перепривязке** хаба в Smart Life |
| `productKey` | UDP-анонс, список устройств (`productId`/`productKey`), `thing.m.device.get` | нужен для идентификации модели/категории |
| `uuid`, `mac` | список устройств, анонс/облако | `mac` обычно есть в cloud-записи |
| `ip`, `version` | UDP 6667 (живой анонс), DHCP/ARP, список устройств | версия протокола 3.3/3.4/3.5; 3.5 — 6699/GCM |
| `secKey` | `thing.m.device.get` v4.1 | используется BLE-активацией/некоторыми сценариями, для LAN-управления обычно не нужен |
| Аккаунт/сессия | email/телефон + пароль + MFA, либо OpenAPI Access ID/Secret | см. §4 |

Без `localKey` управлять устройством по LAN нельзя (для 3.1 можно читать статус без ключа,
но команды всё равно шифруются ключом; IR-хабы 3.3+ не отдают даже статус без ключа).
Через LAN `localKey` не передаётся. На телефоне приложение хранит его в зашифрованных
MMKV/SharedPreferences (ключи завязаны на Android Keystore), поэтому **без root/бэкапа
приложения** вытащить ключ с телефона нельзя; `adb backup` на современных Android не
поможет. Остаются: облачный mobile API (аккаунт), OpenAPI (проект + привязка аккаунта)
или ручной ввод ключа, полученного через `tinytuya wizard`/аналог.

---

## 3. Локальный протокол Tuya LAN

### 3.1 Порты

| Порт | Транспорт | Назначение |
|---|---|---|
| 6666 | UDP | анонсы старых устройств 3.1 (plaintext JSON) |
| 6667 | UDP | анонсы 3.2–3.5, AES-ECB (3.2–3.4) или 6699 GCM (3.5); ключ `MD5("yGAdlopoPVldABfn")` |
| 6668 | TCP | управление по LAN (55AA для 3.1–3.4, 6699 для 3.5; handshake 3.4/3.5) |
| 6669 | TCP/UDP | AP-режим сопряжения (по докам Tuya/сообщества) |
| 7000 | UDP | solicited discovery 3.5 (JSON `{"from":"app","ip":...}`), а также AP-конфиг |
| 6670 | — | константа в SDK (`qbqddpp`), в управлении IR-хабом не используется |

В `com.thingclips.sdk.hardware.qbqddpp` зашиты константы `6666, 6667, 6668, 6669,
6670, 7000` и версии `3.1–3.5`.

### 3.2 Варианты протокола

| Версия | Фрейм | Шифрование payload | Целостность | Handshake |
|---|---|---|---|---|
| 3.1 | 55AA | AES-128-ECB только CONTROL + base64 + MD5-префикс; STATUS/DP_QUERY plaintext | CRC32 | нет |
| 3.2 | 55AA | AES-128-ECB (кроме части query/heartbeat) + открытый заголовок `3.2\0…` | CRC32 | нет; часто device22 |
| 3.3 | 55AA | AES-128-ECB + открытый `3.3` + 12 нулей (кроме query/heartbeat) | CRC32 | нет |
| 3.4 | 55AA | AES-128-ECB session key; заголовок `3.4` внутри шифртекста | HMAC-SHA256 (32 байта) | 3 сообщения (`0x03/0x04/0x05`) |
| 3.5 | 6699 | AES-GCM session key; IV 12 байт, tag 16 байт | GCM tag | те же 3 сообщения, session key через GCM |

Детали по первоисточникам/реализациям: `tinytuya/PROTOCOL.md` и `tuya-mobile`/`tinytuya`
(ссылки в §10). В SmartLife нативная библиотека поддерживает все версии:
`ThingNetworkInterface.ProtocolVersion` (`DEFAULT`, `LAN_PROTOCOL_VERSION_3_2..3_5_1`),
`ThingNetworkApi.connectDeviceWithKey(gwId, localKey, protocolVersion, netId)`.
`DevTransferService` выбирает для `version >= 3.5` `LAN_PROTOCOL_VERSION_3_5` (6699/GCM),
иначе `connectDeviceWithKey` (по умолчанию 3.4), затем `startSwapKey(gwId, localKey)`.

### 3.3 Фрейм 55AA (3.1–3.4)

```
000055AA | seq:u32 BE | cmd:u32 BE | length:u32 BE | [retcode:u32 BE] | payload | crc32/hmac | 0000AA55
```

- `length` считает от первого байта retcode (у ответов устройства) или payload (у запросов)
  до конца футера включительно.
- `retcode` (0 = ok) присутствует только в ответах устройства.
- 3.1–3.3: `crc32` (4 байта BE) по `prefix..payload`; 3.4: 32-байтовый HMAC-SHA256
  на session key по `prefix..retcode..ciphertext`.
- Команды: `0x03/0x04/0x05` handshake, `0x07 CONTROL`, `0x08 STATUS`, `0x09 HEART_BEAT`,
  `0x0A DP_QUERY`, `0x0D CONTROL_NEW`, `0x10 DP_QUERY_NEW`, `0x12 UPDATEDPS`,
  `0x13 UDP_NEW` (discovery), `0x23 BOARDCAST_LPV34`, `0x25 REQ_DEVINFO` (3.5 UDP/7000),
  `0x40 LAN_EXT_STREAM`.

Для 3.3 CONTROL: JSON → AES-128-ECB (PKCS#7) ключом `localKey` (16 ASCII) →
открытый префикс `"3.3" + 12*0x00` → 55AA + CRC32. `DP_QUERY`/`HEART_BEAT` идут без
префикса. Для 3.4 префикс `3.4` входит в шифруемый блок, HMAC заменяет CRC32.
Заголовок источника (`3.3 | CRC32 | seq | source_id`, 15 байт) встречается в ответах
3.3+ и просто снимается перед JSON.

### 3.4 Фрейм 6699 (3.5)

```
00006699 | reserved:u16 | seq:u32 BE | cmd:u32 BE | length:u32 BE | iv[12] | ciphertext | tag[16] | 00009966
```

- `length` = 12 (IV) + len(ciphertext) + 16 (tag), без футера.
- AAD = `reserved(2) || seq(4) || cmd(4) || length(4)` (14 байт).
- После расшифровки первые 4 байта — `retcode`, далее (если есть) 15-байтный заголовок
  `3.5…`, затем JSON.
- seq в ответах устройства — глобальный счётчик, не обязательно эхо запроса.
- Handshake 3.5: те же `0x03/0x04/0x05`, но сообщения уже внутри GCM-фреймов на статическом
  `localKey`; session key = AES-GCM(`localKey`, IV=client_nonce[0:12], plaintext =
  client_nonce XOR device_nonce)[12:28].

### 3.5 Handshake 3.4 / 3.5

1. Клиент → устройство: `SESS_KEY_NEG_START (0x03)`, payload = `AES(localKey, client_nonce[16])`
   (для 3.5 — payload внутри GCM-фрейма).
2. Устройство → клиент: `SESS_KEY_NEG_RESP (0x04)`, внутри `device_nonce[16] ||
   HMAC-SHA256(localKey, client_nonce)[32]`.
3. Клиент проверяет HMAC, шлёт `SESS_KEY_NEG_FINISH (0x05)` =
   `HMAC-SHA256(localKey, device_nonce)[32]`.
4. `session_key`: для 3.4 — `AES-ECB(localKey, client_nonce XOR device_nonce)` (16 байт);
   для 3.5 — `AES-GCM(localKey, IV=client_nonce[0:12], client_nonce XOR device_nonce)[12:28]`.
5. Далее весь обмен идёт на `session_key`; при обрыве TCP handshake повторяется.

### 3.6 Discovery на проводе (живой пример)

Живой пассивный пакет от `192.168.1.219` (сохранён в
`analysis/tuya/live/udp6667_192_168_1_219.bin`):

```
000055aa 00000000 00000013 000000ac 00000000 <160 B AES-ECB> d8aa9599 0000aa55
```

- Команда `0x13`, длина `0xac` (172 = 4 retcode + 160 ciphertext + 4 CRC + 4 footer).
- Ключ: `MD5("yGAdlopoPVldABfn")` = `6c1ec8e2bb9bb59ab50b0daf649b410a`.
- После AES-ECB расшифровки:
  `{"ip":"192.168.1.219","gwId":"10260620708976fdedfd","active":2,"ability":0,"mode":0,"encrypt":true,"productKey":"muushnich7dcbbxi","version":"3.3"}`
  (дополнено `\r` до границы блока — не PKCS#7; обрезать по `}`).
- CRC32 по `header+retcode+ciphertext` = `0xd8aa9599`.

Для 3.5: тот же ключ; broadcast может приходить 6699-GCM на 6667, либо устройство молчит
до solicitation на UDP 7000: клиент шлёт 6699-GCM JSON `{"from":"app","ip":"<ip клиента>"}`
(cmd `0x25`), устройство отвечает unicast на 7000.

### 3.7 DPS и особенность IR-хабов

- `CONTROL` (0x07/0x0D) / `CONTROL_NEW`: JSON с `"dps":{"201":"<json-строка>"}`; в 3.4/3.5
  типично `{"protocol":5,"t":<epoch>,"data":{"dps":{...}}}` (точная обёртка зависит от
  версии/прошивки; tinytuya принимает и плоский `dps`).
- IR-хабы **отклоняют `DP_QUERY`** строкой `json obj data unvalid` (это нормально для
  gateway-класса; статус-поллинг не признак недоступности). Подключение проверяется
  handshake-ом (3.4/3.5) или ACK на CONTROL (3.3). Хаб держит **одно TCP-соединение** и
  может закрывать idle-сессию; нужен heartbeat/reconnect.
- Обучение асинхронное: `study` → хаб отвечает ACK и может закрыть соединение; выученный код
  приходит позже push-сообщением DP `202`, поэтому нужен постоянный цикл чтения/переподключения.
- Через хаб нельзя адресовать виртуальный `remoteId` как `cid`: это облачный объект.

---

## 4. Облачные пути

### 4.1 Mobile ATOP API (как у приложения SmartLife)

**Endpoint:** `POST https://a1.tuyaeu.com/api.json` (и региональные:
`a1.tuyaus.com`, `a1-sg.iotbing.com`, `a1.tuyacn.com`, `a1.tuyain.com`).
Регион определяется аккаунтом/`countryCode`; успешный логин возвращает
`result.domain.mobileApiUrl` — его и надо использовать дальше.

**Envelope:** `application/x-www-form-urlencoded`, поля:
`a` (API), `v` (версия), `clientId`, `deviceId`, `appVersion`, `sdkVersion`,
`deviceCoreVersion`, `os=Android`, `osSystem`, `platform`, `lang`, `channel`, `ttid`,
`appRnVersion`, `et`, `time` (unix), `requestId` (uuid), `chKey`, `bizData`, `cp`, `nd`,
`timeZoneId`, `sid` (если есть), `postData` (JSON-строка или шифртекст), `sign`.
Заголовок `Content-Type: application/x-www-form-urlencoded`, `Accept-Encoding: identity`.

#### Подпись (важно: старый `tuya-ref` для 7.11.6 неверен)

Актуальный алгоритм (проверен живым `token.get`, реализация — `tuya-mobile/signer.py`):

```
G = packageName + "_" + certSHA256_upper_colon + "_" + embeddedKey + "_" + appSecret
signing_key = SHA256(G)
chKey = HMAC-SHA256(key=clientId, msg=packageName + "_" + certSHA256_upper_colon).hex()[8:16]
sign = HMAC-SHA256(key=signing_key, msg=canonical).hexdigest()
```

Каноническая строка: ключи из whitelist `a, v, lat, lon, lang, deviceId, appVersion,
ttid, h5, h5Token, os, clientId, postData, time, requestId, et, n4h5, sid, chKey, sp`
(непустые), сортировка по имени, `key=value` через `||`; `postData` заменяется на
`swap(md5_hex(postData))`, где `swap = md5[8:16] + md5[0:8] + md5[24:32] + md5[16:24]`.

Для SmartLife 7.11.6 из APK: `packageName=com.tuya.smartlife`,
`clientId=ekmnwp9f5pnh3trdtpgy` (`BuildConfig.THING_SMART_APPKEY`), `appSecret` и
`embeddedKey` — `BuildConfig.THING_SMART_SECRET` и ключ из `assets/t_s.bmp`
(алгоритм извлечения — `extract_bmp_keys`; `assets/cers` — другой контейнер ключей,
декодируемый нативом). Точные значения и `chKey` намеренно не вынесены в публичный
документ; они лежат в локальном `analysis/tuya/signing-profile.md` (каталог в git не входит).
`ttid` в 7.11.6 — `smartlife` (`BuildConfig.THING_SMART_TTID`), `channel` — `international`
(`UMENG_CHANNEL`/`BuildConfig.FLAVOR`), `sdkVersion/deviceCoreVersion=7.11.0`.

Старый скрипт `D:\ATV-REMOTE-IR\tmp\tuya-ref\tools_tuya_mobile_login.py` использует
`HMAC-SHA256(G, ...)` и фиксированный `chKey=3f7060ea`; на 7.11.6 это даёт
`ILLEGAL_CLIENT_ID`. Использовать его нужно только после замены на `SHA256(G)` и расчёта
`chKey` (либо взять `tuya-mobile`/`signing-profile.md`).

#### Шифрование `et=3`

```
aes_key = HMAC-SHA256(key=requestId, msg=G + (ecode ? "_" + ecode : "")).hexdigest()[:16].encode()
postData = base64( nonce[12] || AES-GCM(aes_key, nonce, utf8(json), aad=null) )
```

Ответ `result` расшифровывается тем же `aes_key` (AES-GCM; внутри может быть gzip).
Сервер также принимает `et=0`/`et=0.0.1` с plaintext JSON (проверено на `token.get`).

#### Логин

1. `thing.m.user.username.token.get` v2.0, `postData={"countryCode","username","isUid":false}`
   → `result.{token, publicKey, exponent}`. Вызывается без `sid`.
2. Пароль: `md5_hex(password)` → RSA PKCS#1 v1.5 шифрование (`publicKey`, `exponent`) в hex.
   (В приложении используется фиксированный padding-seed, но валидный PKCS#1 v1.5
   принимается сервером; в `tuya-mobile` — стандартный `RSA PKCS1v15`.)
3. Email: `thing.m.user.email.password.login` v3.0
   `{countryCode, email, passwd, token, ifencrypt:1, options:"{\"group\":1,\"mfaCode\":\"\"}"}`.
   Телефон: `thing.m.user.mobile.passwd.login` v4.0 (fallback
   `smartlife.m.user.mobile.passwd.login`, `options`/`extInfo`) с `mobile`, `passwd`, `token`.
4. При `MFA_NEED_SEND_CODE`: новый `username.token.get`, затем
   `thing.m.user.username.mfa.code.get` v1.0 (с паролем/токеном) для отправки кода на email,
   затем новый `token.get` и повторный логин с `options.mfaCode="<6 цифр>"`.
   Бывает капча/блокировка — обрабатывать как отдельные состояния, не долбить пароль.
5. Успех → `result.{sid, ecode, uid, domain}`. `sid` — сессия (Cookie/параметр `sid`),
   `ecode` — для ключа шифрования запросов. Отдельного refresh-token в mobile ATOP нет:
   при истечении `sid` нужен повторный логин (и снова MFA, если включён). Альтернатива —
   OTP по email (`thing.m.user.email.code.send/login`), но это менее «как приложение».
6. MQTT (опционально): username/password выводятся из `signing_key`, `sid`, `ecode`,
   `partnerIdentity`, `uid` (см. `tuya-mobile/mqtt_auth.py` и `aventproxy/PROTOCOL.md`);
   для IR-хаба MQTT не обязателен.

#### Нужные API устройств

| Назначение | API | Версия | postData |
|---|---|---|---|
| Дома | `m.life.home.space.list` | 1.0 | — |
| Устройства дома | `m.life.my.group.device.list` | 2.2 | `{"gid": homeId}` (+ top-level `gid`) |
| Локальные/direct | `m.life.app.smart.local.device.list` | 1.1 | `{"homeId":..., "groupType":"homeGroup"}` |
| Product refs | `tuya.m.device.ref.info.my.list` | 1.0 | `{"gid":..., "productIds":[...]}` |
| Детали устройства | `thing.m.device.get` | 4.1 | `{"devId":...}` → `localKey`, `secKey`, `productId`, `uuid`, `ip`, `category` |
| Ключи | `thing.m.device.key.get` | 1.0 | `{"gwId": hubDevId}` / `{"gwId":..., "nodeIds":"[\"...\"]"}` |
| Action-устройства (IR-пульты) | `thing.m.linkage.dev.list` | 3.0/4.0 | `{"gid": homeId, "sourceType":"action"}` |
| Функции action-устройства | `thing.m.linkage.function.list` | 3.0 | `{"params":{"gid":homeId,"devId":remoteId}}` |
| Сцены | `thing.m.linkage.rule.query` / `.simple.query` / `.detail.find` | 5.0/4.0/2.0 | `gid`, `ruleId` |

#### IR-API (mobile)

| API | Версия | Назначение | postData (из референсов/панели) | Ответ |
|---|---|---|---|---|
| `tuya.m.infrared.gateway.get` | 1.0 | список IR-пультов, привязанных к хабу | `{"gwId": hubDevId, "vender":"3"}` + top-level `gid` | `result` со списками (`ir`/`standby`/`user`/`rf`/`downloadList`/`remoteSubDevList`…), элементы с `remoteId`, `devTypeId`, `devId`/`subDevId`, `devName`, `vender` |
| `tuya.m.infrared.record.get` | 1.0 (панель/старые модули) | метаданные пульта/проверка DIY/RF | `{"devId":<remoteId>, "gwId":<hubDevId>, "subDevId":<hubDevId>, "vender":"3"}` + `gid` | `result.{remoteId, devTypeId, exts}`; например `exts:"{\"study\":6}"` — RF/study-ветка |
| `tuya.m.infrared.keydata.get` | 5.0 (в актуальном референсе; в старых модулях 2.0) | коды кнопок пульта | `{"remoteId", "devTypeId", "gwId", "vender":"3"}` + `gid` | `result` с `head` и списками ключей (`keyCodeList`/`remoteDeviceKeys`/`keys` или старый `compressPulseList:[{keyName, keyCode, compressPulse, exts}]`) |
| `tuya.m.infrared.learn.get` | 1.0 | выученные DIY-коды | IR: `{"devId":hub, "gwId":hub, "subDevId":remote, "vender":"3"}`; RF: `vender:"20"` | список `{keyName, compressPulse}` (IR — hex, RF — JSON-строка) |
| `tuya.m.device.dp.publish` / `thing.m.device.dp.publish` | 1.0 | отправить DP на **хаб** | `{"devId":hubDevId, "gwId":hubDevId, "dps":"{\"201\":\"{...}\"}"}` | `result:true` |

Сценарный путь: в сцене `actionExecutor` = `irIssueVii` (или старый `irIssue`),
`executorProperty` = `actionDps` (`{"201":"<json>"}` или иной DPS), `extraProperty` =
`reportDps` (оптимистичное состояние, хабу не отправляется). Панель SmartLife собирает
`actionDps` из keydata; для прямой отправки надёжнее публиковать DP 201 на **физический хаб**,
а не на виртуальный remote. **(всё IR-API — [реф]/[не проверено] живьём)**

### 4.2 Tuya OpenAPI (IoT Core + IR Control Hub)

Официальный путь без реверса приложения и без встраивания чужих ключей:

1. Пользователь создаёт проект на `iot.tuya.com` в регионе аккаунта Smart Life, получает
   `Access ID`/`Access Secret`, привязывает Smart Life аккаунт через QR
   (`Devices → Link App Account → Add App Account`).
2. Региональные endpoint: `https://openapi.tuyaeu.com`, `openapi.tuyaus.com`,
   `openapi.tuyain.com`, `openapi.tuyacn.com`, `openapi-sg.iotbing.com`.
3. Токен: `GET /v1.0/token?grant_type=1` с заголовками `client_id`, `t` (13 цифр мс),
   `nonce` (опционально), `sign_method=HMAC-SHA256`, `sign`.
   Подпись: `stringToSign = HTTPMethod + "\n" + SHA256(body) + "\n" + headers + "\n" + url`
   (для пустого body — SHA256 пустой строки; заголовки — только из `Signature-Headers`,
   каждый `key:value\n`); для token `sign = HMAC-SHA256(secret, client_id + t + nonce +
   stringToSign).toUpperCase()`. Для бизнес-запросов добавляется `access_token`:
   `client_id + access_token + t + nonce + stringToSign`. Обновление токена:
   `GET /v1.0/token/{refresh_token}?grant_type=2` (те же заголовки/подпись без `access_token`).
4. Получение `devId/localKey`: через `GET /v1.0/iot-03/devices/{device_id}` (или
   `tinytuya.Cloud`/`wizard`), либо `GET /v2.0/cloud/thing/{device_id}` — в ответе есть
   `local_key`/`localKey` (зависит от версии API).
5. IR Control Hub API (v2.0, актуальные доки Tuya):

| Назначение | Метод и путь |
|---|---|
| Список пультов | `GET /v2.0/infrareds/{infrared_id}/remotes` |
| Ключи пульта | `GET /v2.0/infrareds/{infrared_id}/remotes/{remote_id}/keys` |
| Бренды/категории/индексы/правила | `GET /v2.0/infrareds/{infrared_id}/categories/{category_id}/brands`, `.../remotes/{remote_index}/brands`, `.../rules`, `.../remote-indexs`, `.../categories` |
| Отправить ключ (raw) | `POST /v2.0/infrareds/{infrared_id}/remotes/{remote_id}/raw/command`, body `{"category_id":2,"key":"power","key_id":1}` |
| Стандартная команда | `POST /v2.0/infrareds/{infrared_id}/remotes/{remote_id}/command`, body `{"category_id":...,"key":...}` |
| Добавить/удалить/переименовать пульт | `POST/DELETE/PUT /v2.0/infrareds/{infrared_id}/remotes[/{remote_id}]` |
| Тест при подборе | `POST /v2.0/infrareds/{infrared_id}/testing/raw/command`, `/testing/command` |
| Обучение | `PUT /v2.0/infrareds/{infrared_id}/learning-state`, `GET/POST/PUT/DELETE .../learning-codes`, `POST /v2.0/infrareds/{infrared_id}/remotes/{remote_id}/learning-codes` |
| Кондиционеры | `GET /v2.0/infrareds/{infrared_id}/remotes/{remote_id}/ac/status`, `POST .../air-conditioners/{remote_id}/command`, `.../scenes/command`, `.../testing/command` |

Здесь `infrared_id` = `device_id` физического хаба, `remote_id` = id виртуального пульта/AC.
Старый Go SDK использовал `/v1.0/infrareds/.../command`; в новых доках — v2.0.

| Критерий | Mobile ATOP | OpenAPI |
|---|---|---|
| Что нужно | аккаунт SmartLife + пароль + MFA; профиль подписи конкретной версии APK | проект Tuya IoT + Access ID/Secret + привязка аккаунта по QR |
| Ключи приложения | appSecret/appKey из APK (не наши, могут ротироваться) | только пользовательские Access ID/Secret |
| Стабильность | ломается с версией APK/капчей | официальный контракт, есть лимиты/квоты |
| Для «Пассатижей» | только как локальный исследовательский инструмент/Python-скрипт | **предпочтительно** для получения `localKey`/списка пультов |

---

## 5. ИК-коды, DP 201/202 и форматы

### 5.1 Точки данных

TuyaOS IR DP (подтверждено доками Tuya и tinytuya):

| DPS | Имя | Тип | Назначение |
|---|---|---|---|
| 201 | `ir_send` | JSON-строка (rw) | отправка ИК-кода (`send_ir`) и режимы обучения (`study`, `study_exit`) |
| 202 | `ir_study_code` | base64 (ro) | асинхронный отчёт выученного кода |
| 1 | `control` | enum (rw) | старый layout: `send_ir` / `study_key` |
| 2 | `study_code` | string | старый layout: отчёт обучения |
| 3 | `ir_code` | string | старый layout: `head` |
| 4,5,6,11 | `key_code`..`key_code4` | string | старый layout: `key1`..`key4` |
| 7,8,9,12 | `key_study`..`key_study4` | string | старый layout: обучение |
| 10 | `delay_time` | int | задержка |
| 13 | `type` | int | идентификатор IR-библиотеки/тип кода |

Современный вариант — **control type 1** (DP 201/202); старые/часть новых — **type 2**
(DP 1–13). У большинства Wi-Fi IR-хабов (S06/S09/S16/S18/S11 и т.п.) используются 201/202.

### 5.2 Отправка (DP 201, type 1)

```json
{"control":"send_ir","head":"","key1":"1<base64>","type":0,"delay":300}
```

- `key1` начинается с селектора формата:
  - `1` — **raw base64**: base64 от последовательности `uint16 little-endian` длительностей
    в микросекундах (первая — импульс, затем пауза, …). Частота в raw-режиме фиксирована
    **38 кГц** (важно для 36/40/56 кГц пультов).
  - `0` — **head/key**: `0` + 2 hex-цифры повтора (обычно `01`, в cloud-значениях может уже
    приходить `001…` — нормализовать до 3-символьного префикса) + символьный поток.
- `head` для `0`-режима (hex):
  `тип(1) | freq/100(2) | 5 зарезервированных | num_timings(1) | timing[2*num]`.
  `freq` в единицах 100 Гц (0x15E0 = 5600 → 56 кГц; 0x0ED8 = 3800 → 38 кГц).
  Символы таймингов: `@#$%^&*()QWRLTXKVNM{}[]JUP<>|=HS~` (33 символа);
  `head` задаёт пары «импульс/пауза» для символов, а цифры/hex в `key1` — битовые поля
  (MSB-first, формат `00<num_bits><hex>`).
- `type:0` = «сырой/DIY» код; `delay` — мс.
- Для старых DP 1–13: `{"1":"send_ir","13":0,"3":"<head>","4":"<key>","10":300}`.

Примеры:

```json
{"201":"{\"control\":\"send_ir\",\"head\":\"\",\"key1\":\"1<base64>\",\"type\":0,\"delay\":300}"}
{"201":"{\"control\":\"send_ir\",\"head\":\"020ed8000000000006002500250048007000920474\",\"key1\":\"001%^$...\",\"type\":0,\"delay\":300}"}
```

### 5.3 Обучение

1. `DP 201 = {"control":"study"}` (arm learning); для старого layout `DP 1 = "study_key"`.
2. Пользователь нажимает кнопку физического пульта; хаб асинхронно публикует `DP 202` =
   base64 raw-пульсов (little-endian u16 µs) или `DP 2` в старом layout.
3. `DP 201 = {"control":"study_exit"}` (disarm).
4. Хаб может рвать idle-соединение; нужен heartbeat/чтение сокета, чтобы не потерять DP 202.

### 5.4 Форматы из облака и преобразования

| Формат | Где | Вид | Преобразование |
|---|---|---|---|
| cloud hex | `compressPulse`/`exts` из `keydata.get`/`learn.get` | hex, пары байт little-endian uint16 µs (напр. `c42230112602f401` → `[0x22c4=8900, 0x1130=4400, 0x0226=550, 0x01f4=500]`) | `hex ↔ pulses`: little-endian u16 |
| head/key | `head` + `compressPulse`/`key1` | символьный DSL (см. §5.2) | `IRRemoteControlDevice.head_key_to_pulses` / `pulses_to_head_key` |
| raw base64 | DP 202 / DP 201 (`key1:"1…"`) | base64 от little-endian u16 µs | `base64 ↔ pulses`; в tinytuya WiFi IR-хабы **не** сжимают (FastLZ — у части Zigbee/старых устройств; gist mildsunrise описывает FastLZ для другого класса) |
| cloud `exts` | элемент keydata (`{"99999":"<head>"}`) | JSON-строка; `99999` = head для key1 | подставить в `head` |
| `reportDps` | сцена/интеграция | `101` power, `102` mode, `103` temp, `104` fan (AC), и т.п. | только оптимистичный state, **хабу не отправлять** |

Примечание: в `tuya-ir-local` встречается утверждение о FastLZ для local base64, но
актуальный `tinytuya/Contrib/IRRemoteControlDevice.py` (и `tuya-local/infrared.py`) читают
local base64 как сырые little-endian u16 без декомпрессии; для Zigbee-хабов (UFO-R11/ZS08)
FastLZ описан в gist mildsunrise. Для нашего сценария (Wi-Fi IR-хаб, DP 201/202) исходим
из raw base64 little-endian u16; при получении реального `DP 202` от конкретного хаба
проверяем, декодируется ли он как raw (если нет — проверять FastLZ).

### 5.5 Кондиционеры (AC)

AC-пульт stateful: каждый код — полное состояние (power/mode/temp/fan/swing).
В `keydata` ключи обычно называются `M0_T25_S1` (cool 25°C fan 1), `M2_S0` (fan-only) и т.п.
Отправка — тем же DP 201 готовым ключом (часто с предварительным `power on`, если кондиционер
выключен). Состояние AC на хабе не читается; `reportDps` (DP 101–104) — только оптимистичная
модель для UI. Для произвольных брендов без облачной библиотеки генерация AC-кода требует
отдельного кодека (например, Gree — открытый протокол), иначе использовать `keydata.get`.

---

## 6. Живая проверка (2026-12-25)

Подробности и сырые файлы — `analysis/tuya/live/2026-12-25-checks.md`,
`analysis/tuya/live/udp6667_192_168_1_219.bin`. Кратко:

| Проверка | Результат |
|---|---|
| Пассивный UDP 6667 (18 с) | 1 хост: `192.168.1.219`, пакеты 3.3 (188 байт), расшифрованы: `gwId=10260620708976fdedfd`, `productKey=muushnich7dcbbxi`, `version=3.3`, `encrypt=true` |
| TCP-порты .219 | TCP 6668 открыт; 6666/6667/6669/7000/8883/80/443 закрыты/не ответили; handshake и команды **не отправлялись** |
| Категория .219 | по `productKey` без облака не определена; **не подтверждено, что это IR-хаб**; устройство не трогали |
| ARP/mDNS | `.21–.24` — боксы (не Tuya); `.10` — шлюз/роутер; mDNS adb показывает телефон; Tuya mDNS-сервисов не найдено |
| Телефон `13809705AB002114` | USB нет; mDNS анонсирует wireless ADB `192.168.1.162:40977`, но `adb connect` → connection refused; pairing не делали; кэш SmartLife не прочитан |
| Мини-аппы | IR-плагина нет (IPC Smart Push / SingleDevicePair / голосовой помощник) |
| Mobile ATOP | `thing.m.user.username.token.get` v2.0 с dummy username и подписью 7.11.6 (`SHA256(G)`, `chKey=ec9709a4`) → HTTP 200, `result` с `publicKey/exponent/token`. Логин/пароль не проверялись |
| IR API / DP201 / DP202 / обучение / провижининг | **не проверено живьём**: нет хаба с известным localKey и нет аккаунта |

---

## 7. Ограничения и риски

- **Ключи и подпись mobile API** — собственность Tuya, меняются с версией APK; нельзя
  встраивать `appSecret`/`appKey`/`appId` SmartLife в публичное GPL-приложение «Пассатижи».
  Mobile API также может требовать капчу/MFA и банить за автоматизацию. Для продукта —
  только OpenAPI с ключами пользователя или ручной ввод `localKey`/`ip`/`devId`.
- **localKey** — секрет; утечка = управление хабом в LAN. Меняется при перепривязке;
  хранить только в приватном хранилище, не логировать, не класть в облако/Git.
- **IR-хаб односторонний**: нет подтверждения доставки ИК; состояние TV/AC оптимистичное.
  Хаб может не отвечать на `DP_QUERY` (это норма, а не offline), держит одно соединение,
  рвёт idle, теряет обучение без heartbeat/чтения push.
- **Версии/прошивки**: 3.3/3.4/3.5, control type 1 (201/202) и type 2 (1–13), разные
  форматы `keydata` (v2.0 vs v5.0), FastLZ у части устройств, фиксированные 38 кГц в raw.
  Универсальной «одной кнопки» нет — нужна проверка версии и DP-layout.
- **Провижининг** (BLE/EZ/AP) сложный и завязан на облако/аккаунт; нецелесообразен в
  «Пассатижах». Использовать официальное приложение для добавления хаба.
- **Юридически/этически**: не трогать чужие Tuya-устройства и чужие аккаунты; в живой
  проверке использовать только свои устройства/аккаунт и обратимые команды. Не публиковать
  логины, `sid`, `localKey`, ключи подписи.

---

## 8. Как встроить в «Пассатижи»

> Провижининг и его ограничения (EZ/AP/BLE, токены, зачем это вне приложения) разобраны
> в [protocol-tuya-pairing.md](protocol-tuya-pairing.md) §8; ниже — интеграция локального
> управления ИК-хабом.

### 8.1 Что уже есть в приложении

В `C:\Work\ATV-REMOTE` уже есть полноценный ИК-контур для встроенного передатчика телефона:

- `core-protocol/IrSignal.java` — `freq` + `wide` + сырой little-endian blob длительностей
  (`pattern()` возвращает `int[]` микросекунд);
- `app/IrEmitter.java` — обёртка `ConsumerIrManager` (`isAvailable`, `send`,
  `transmitBlocking`), single-thread `ir-tx`;
- `IrRemoteActivity`, `IrAutoPickActivity`, `IrSignalPoolActivity`, `MainActivity` —
  используют `IrEmitter` напрямую; каталог `IrCatalog`/`IrRemoteStore` (SQLite) хранит
  пульты/кнопки/пул сигналов; `IrSignalHashIndex` — поиск похожих сигналов.

То есть «Пассатижам» не нужен Tuya-облачный каталог, чтобы управлять ТВ через Tuya-хаб:
достаточно один раз получить `ip/devId/localKey/version` хаба и отправлять уже имеющиеся
`IrSignal` в DP 201. Облачный `keydata.get` нужен только для специфичных пультов/AC,
которых нет в локальном каталоге.

### 8.2 Рекомендуемая архитектура

1. **Разделить транспорт ИК в приложении.** Ввести интерфейс (в app или core):
   ```java
   public interface IrTransport extends Closeable {
       boolean isAvailable();
       void send(IrSignal signal);
       boolean transmitBlocking(IrSignal signal);
   }
   ```
   `PhoneIrEmitter` = текущий `IrEmitter`; `TuyaIrHubEmitter` — адаптер над
   `TuyaLanClient` (core-protocol), который строит DP 201 из `IrSignal`.
   UI-экраны IR используют `IrTransport` вместо конкретного `IrEmitter`;
   выбор источника — в настройках ИК-пульта («Телефон» / «Tuya-хаб …»).

2. **`core-protocol` — новые классы (чистая Java, без Android-зависимостей, GPL-3.0-or-later):**
   - `TuyaLanClient` (по аналогии с `TvqaClient`/`DroidMoteClient`) — транспорт и кодек:
     ```java
     public final class TuyaLanClient implements Closeable {
         public enum Version { V3_3, V3_4, V3_5 }
         public TuyaLanClient(String host, int port, String devId, String localKey,
                              Version version, ProtocolLog log);
         public void connect() throws IOException; // TCP 6668 + handshake 3.4/3.5
         public void close();
         public boolean sendDps(String jsonDps) throws IOException; // CONTROL 0x07/0x0D
         public boolean sendIrRaw(int[] pulsesUs, int repeat) throws IOException;
         public boolean sendIrHeadKey(String headHex, String key1, int delayMs) throws IOException;
         public boolean studyStart()/studyExit() throws IOException;
         public void setPushListener(PushListener listener); // DP 202/2
         public void heartbeat() throws IOException;
     }
     ```
     Плюс отдельные небольшие классы: `TuyaFrameCodec` (55AA/6699, CRC32/HMAC/GCM,
     AES-ECB/GCM, PKCS#7/unpad), `TuyaSessionKeys` (handshake nonces/HMAC/session key),
     `TuyaIrCodec` (IrSignal `int[]` ↔ base64 LE u16, head/key DSL, hex ↔ pulses),
     `TuyaDiscovery` (пассивный UDP 6667 + solicitation 7000 + 6666, парсинг анонса).
   - `TuyaOpenApiClient` (опционально, для получения `localKey`/списка пультов):
     `signOpenApi`, `getToken`, `listDevices`, `getDeviceLocalKey`, `listIrRemotes`,
     `getIrKeys`, `sendIrRaw`; хранит только токен в памяти.
   - **Не наследовать `RemoteTV`** для IR-хаба: `RemoteTV` — контракт ТВ-пульта
     (клавиши/трекпад/голос), у ИК-хаба другая семантика (передать готовый `IrSignal`).
     Если нужен единый список устройств, завести отдельный тип/таблицу хаба или
     протокол-идентификатор `"tuya-ir"` только для UI, но не подменять `RemoteTV`.

3. **Первый минимальный протокол — локальный, не облачный.**
   - MVP: TCP 6668, **3.3** (`55AA` + AES-128-ECB + CRC32), CONTROL DP 201 raw
     (`key1:"1<base64(u16 LE µs)>"`), без `DP_QUERY`; проверка соединения — ACK CONTROL
     или (для 3.4/3.5) handshake; `study`/`DP 202` — сразу после MVP.
   - Сразу за ним — **3.5** (6699, AES-GCM, 3-message handshake): новые IR-хабы часто 3.5,
     и без него половина устройств не заработает. 3.4 — по мере надобности (редок).
   - 3.1/3.2 — legacy, только если попадётся конкретный хаб.
   - Облако — не в рантайме: только однократное получение `localKey`/`devId` (OpenAPI)
     и, при желании, импорт `keydata` в `IrRemoteStore`. Рантайм-управление ИК — локальное.

4. **Конвертация `IrSignal` → DP 201.** Для `IrSignal.pattern()` (`int[]` µs, `freq`):
   - убедиться, что длина чётная (при необходимости добавить финальную паузу ~5000 µs);
   - длительности > ~50000 µs разбить/зажать по правилам хаба (как в `tuya-local`;
     иначе буфер может не принять);
   - упаковать little-endian `uint16` и base64 → `{"control":"send_ir","head":"",
     "key1":"1"+b64,"type":0,"delay":300}` и отправить `{"201":"..."}`;
   - помнить: raw-режим — 38 кГц; для `freq != 38000` либо строить `head` с частотой,
     либо предупреждать пользователя; проверить на реальном ТВ.
   - Для кодов из Tuya `keydata`: `head` из `keydata.head`/`exts["99999"]`,
     `key1` нормализовать (ведущий `0` + 2 цифры повтора), `type`/`delay`.

5. **Хранение конфигурации/ключей.**
   - `TuyaHubConfig`: `devId`, `name`, `host`, `port` (6668), `localKey`, `productKey`,
     `version`, `protocolLayout` (201/202 vs 1–13). Если сериализуется Gson — строго
     `@Keep` на классе и каждом поле + `@SerializedName("...")` (правило AGENTS.md),
     например:
     ```java
     @Keep
     public final class TuyaHubConfig {
         @Keep @SerializedName("devId") public final String devId;
         @Keep @SerializedName("host") public final String host;
         @Keep @SerializedName("localKey") public final String localKey;
         @Keep @SerializedName("version") public final String version;
         // ...
     }
     ```
   - `localKey` — в приватное хранилище: можно переиспользовать
     `IdentityStore.rememberAuthKey("tuya-ir:" + devId, localKey)` (уже есть сериализация
     в `identity.bin`, `allowBackup=false`) или отдельную таблицу; в логи/UI не выводить
     (маска `••••`); редактирование/удаление хаба — очищать ключ.
   - Токены OpenAPI: только в private SharedPreferences/памяти, с expiry; пароль
     SmartLife не хранить. В публичную сборку **не** вшивать `appSecret`/`appKey`/`chKey`.
   - UI: экран «ИК-хаб Tuya» — поля IP, devId/имя, localKey (password), версия
     (авто/3.3/3.4/3.5), layout DP (201/202 или 1–13), кнопка «Проверить» (handshake/ACK),
     импорт `devices.json`/QR (опционально), выбор хаба в ИК-пульте. Все новые строки —
     сразу в `values/`, `values-en/`, `values-be/`, `values-uk/`; UI только framework View.

6. **JVM-тесты и loopback (в `core-protocol/src/test`):**
   - `TuyaIrCodecTest`: golden `int[] ↔ base64 LE` (включая чётность/хвост), cloud hex ↔
     pulses (`c42230112602f401` → `[8900,4400,550,500]`), head/key пример из issue #74,
     DP 201 JSON точное совпадение.
   - `TuyaDiscoveryTest`: расшифровка реального сохранённого пакета
     `analysis/tuya/live/udp6667_192_168_1_219.bin` (ключ `MD5("yGAdlopoPVldABfn")`,
     CRC32 `d8aa9599`, JSON `gwId=10260620708976fdedfd`), плюс synthetic 3.1/3.5.
   - `TuyaFrameCodecTest`: 55AA 3.3 encode/decode, CRC32, PKCS#7, AES-ECB; 3.4 HMAC;
     3.5 6699 GCM с AAD/IV/tag; handshake 3.4/3.5 (векторы nonce/HMAC/session key).
   - `TuyaLanClientLoopbackTest`: in-process TCP-мок на `127.0.0.1`:
     3.3 — принимает CONTROL 0x07, расшифровывает, проверяет `{"201":"...send_ir..."}`,
     отвечает ACK; 3.5 — handshake 0x03/0x04/0x05 → GCM CONTROL → ACK; проверка, что
     клиент не шлёт DP_QUERY; обрыв/idle → reconnect; study → push DP 202 приходит в listener.
   - `TuyaOpenApiTest` (если облако): векторы подписи token/get, HMAC-канонизация,
     парсинг `local_key`; без сетевых вызовов.
   - По правилу проекта: сначала JVM-тесты (включая loopback), потом живой хаб через
     `./gradlew :core-protocol:tuyaLive --args="--host <ip> --dev-id ... --local-key ... --version 3.5"`
     (аналог `cetusLive`/`livePair`), потом UI.

### 8.3 Пошаговый план

1. **MVP локальный 3.3**: `TuyaFrameCodec` + `TuyaLanClient`, DP 201 raw, loopback-тест,
   `TuyaIrHubEmitter` + выбор источника в ИК-экранах. Проверка на реальном хабе 3.3.
2. **3.5**: handshake/GCM/6699, heartbeat/reconnect, `study`/DP 202; loopback + живой хаб 3.5.
3. **Настройки хаба**: `TuyaHubConfig`, хранение `localKey`, экран добавления/проверки,
   импорт `devices.json` (или ввод вручную).
4. **OpenAPI-помощник** (опционально): ввод Access ID/Secret, получение `localKey`/списка
   IR-пультов, импорт `keydata` в `IrSignal`/`IrRemoteStore`; без рантайм-зависимости.
5. **AC/type 2** — по необходимости: DP 1–13, `reportDps`/оптимистичное состояние,
   кодеки AC или облачные keydata.

---

## 9. Что нужно от пользователя для живой проверки

Сейчас в сессии нет Tuya-хаба с известными ключами и нет аккаунта, поэтому дальше нужен
один из вариантов:

**A. OpenAPI (безопасный, рекомендуемый):**
- регион аккаунта Smart Life;
- `Access ID` + `Access Secret` проекта Tuya IoT (с привязанным по QR аккаунтом);
- `devId` хаба, `localKey`, `ip`, `productKey`, версия (`3.3`/`3.4`/`3.5`) — из
  `tinytuya wizard`/`devices.json` или из ответа OpenAPI;
- подтверждение, что можно отправить одну безопасную ИК-команду (например, на ТВ,
  который вы разрешите) и/или прочитать список пультов/ключей.

**B. Mobile ATOP (если нужен именно mobile-путь):**
- email/телефон аккаунта Smart Life, пароль (через stdin/env, не в чат), страна/регион,
  готовность ввести MFA-код; для теста логина — только свой аккаунт;
- понимание, что профиль подписи привязан к версии APK 7.11.6 и может измениться.

**C. Ручной минимум (без облака):**
- IP хаба, `devId`, `localKey` (16 символов), версия протокола, `productKey` (если есть);
- для проверки обучения — физический пульт под рукой (можно прислать только результат
  DP 202, без раскрытия ключей).

Как получить эти поля без root (официальный путь): на ПК `pip install tinytuya`, затем
`python -m tinytuya wizard` (нужны Access ID/Secret проекта Tuya IoT и привязка аккаунта
Smart Life по QR); мастер создаст `devices.json` с `id` (`devId`), `key` (`localKey`),
`product_id`, `version`, `ip`. `python -m tinytuya scan` покажет UDP-анонсы и версию
протокола хаба. Если проект/аккаунт дать нельзя — в Smart Life открыть карточку хаба и
посмотреть «свойства/информацию об устройстве» (там обычно есть `devId`/`productKey`;
`localKey` в UI не показывается — нужен cloud/root); его можно получить через тот же
`wizard` или запросить `thing.m.device.get` v4.1 мобильным API (вариант B).

После получения этих данных безопасный минимум проверки:
1. discovery/подключение без изменения состояния (handshake 3.4/3.5 или ACK на пустой
   CONTROL/безопасный `study_exit`);
2. чтение списка пультов/ключей (`gateway.get`/`keydata.get` или OpenAPI `/remotes`,
   `/keys`) — только чтение;
3. отправка одного согласованного ИК-кода (DP 201) на согласованное устройство;
4. `study` → нажатие физического пульта → приём DP 202 → `study_exit` (по согласованию).

---

## 10. Источники и локальные артефакты

**APK/декомпил (локально, в git не входит):**
- `D:\ATV-REMOTE-IR\apks\phone\com.tuya.smartlife\base.apk`, `split1-split_config.arm64_v8a.apk`
- `D:\ATV-REMOTE-IR\decompiled\phone-com.tuya.smartlife\sources` — `BuildConfig`,
  `SmartApplication`, `ThingNGConfig`, `ThingApiSignManager`, `ThingApiParams`,
  `ThingNetworkInterface/Api`, `GwBroadcastMonitorService`, `DevTransferService`,
  `qbqddpp`, `qqdqqpd`, `IThingDevice`, `ActionConstantKt`, `ProductBean`, `DeviceBean`,
  `DeviceRespBean`, `ActivatorNetworkApiVersionManager`, `JNICLibrary`;
- `D:\ATV-REMOTE-IR\tmp\tuya_apktool\assets\{t_s.bmp,fixed_key.bmp,cers,thing_plugin_config.json}`;
- `C:\Work\ATV-REMOTE\analysis\tuya\extracted\{libnetwork-android.so,libthing_security.so,
  libthing_security_algorithm.so}`;
- `C:\Work\ATV-REMOTE\analysis\tuya\signing-profile.md` — **полный профиль подписи 7.11.6**
  (секреты, локально);
- `C:\Work\ATV-REMOTE\analysis\tuya\live\2026-12-25-checks.md` + сохранённый UDP-пакет.

**Публичные реализации/доки (для формул и форматов):**
- `tuya-mobile` 1.2.0 (MIT): `signer.py`, `profiles.py`, `client.py`, `password_client.py` —
  `C:\Work\ATV-REMOTE\analysis\tuya\refs\tuya-mobile`;
- `jasonacox/tinytuya` — `PROTOCOL.md`, `core/XenonDevice.py`, `Contrib/IRRemoteControlDevice.py`;
- `home-assistant-plugins/tuya-smart-life` — `docs/ir-local-dp201.md`,
  `docs/tuya-smart-android-api-findings.md`, `tools_tuya_mobile_login.py` (подпись устарела);
- `mildsunrise` gist «Tuya weird compression scheme» (FastLZ), `milindmadhukar/tuya-ir-local`
  (`docs/PROTOCOL.md`), `make-all/tuya-local` (`infrared.py`), `fandaymon/majordomo-tuya`
  (`tuya_search.inc.php`, `tuyaFunctions.php` — старые mobile-вызовы `record.get`/`keydata.get`/`learn.get`);
- Tuya Developer: Sign Requests, IR Control Hub Open Service, Get Keys/Send Key Command,
  Infrared Radiation (DP table 1–13/201–202);
- `aventproxy/TUYA_API_RE.md`, `PROTOCOL.md` (mobile signing/MQTT/поля логина/регионы);
- `mildsunrise`/issue tinytuya #74 (`head`/`key1` битовый формат, примеры).

**Ссылки на ключевые классы/строки (для повторной проверки):**
- `com/thingclips/sdk/hardware/qbqddpp.java:8-24` — порты и версии LAN;
- `com/thingclips/smart/android/device/ThingNetworkInterface.java:35-66,140-158` — версии/handshake;
- `com/thingclips/smart/android/hardware/service/DevTransferService.java:270,298` — выбор 3.5/3.4;
- `com/thingclips/smart/android/hardware/service/GwBroadcastMonitorService.java:286,531,566-610` —
  UDP 6666/6667/7000 и discovery broadcast;
- `com/thingclips/smart/android/hardware/bean/ThingFrame.java:5-6` — magic `0x55AA/0xAA55`;
- `com/thingclips/smart/sdk/bean/DeviceBean.java:951-972`, `ProductBean.java:222-224` — IR-флаги;
- `com/thingclips/smart/scene/model/constant/ActionConstantKt.java:87,114` — `irIssueVii`;
- `com/thingclips/smart/sdk/api/IThingDevice.java:34` — `infraredPublishDps`;
- `com/thingclips/smart/home/sdk/api/IThingDeviceActivator.java`,
  `com/thingclips/smart/activator/core/kit/inter/IThingActivatorScanDevice.java` — провижининг/скан;
- `com/thingclips/sdk/network/ThingApiSignManager.java:20-70`, `ThingApiParams.java:225-245,427-495`
  — мобильная подпись/envelope.

---

*Документ описывает наблюдаемые артефакты и проверенные части; поведение облака Tuya и
IR-панели может меняться без предупреждения. Лицензия проекта — GPL-3.0-or-later.*
