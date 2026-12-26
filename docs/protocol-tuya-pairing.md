# Tuya SmartLife 7.11.6 — протокол сопряжения (EZ / AP / BLE и облачная активация)

> **Статус.** Исследование от 2026-12-25 по `com.tuya.smartlife` 7.11.6 (`versionCode 865`),
> её нативным библиотекам, открытому TuyaOpen/TuyaOpen-Core, публичным референсам и
> уже выполненным безопасным сетевым проверкам. **Живьём сопряжение не проверялось**: в
> сессии не было своего Tuya-хаба в pairing-режиме, 2.4-ГГц Wi-Fi и аккаунта/токена.
> Всё, что не проверено на устройстве, помечено явно.
>
> Обозначения: **[APK]** — декомпил/ресурсы SmartLife 7.11.6; **[натив]** — дизассемблированная
> нативная библиотека из APK; **[TuyaOpen]** — открытый исходник Tuya (актуальная ветка,
> протокол сверен с именами/структурами APK); **[реф]** — публичные реализации/документация;
> **[живой]** — проверка в этой или прошлой сессии; **[не проверено]** — требует реального
> хаба/аккаунта.
>
> Дополняет общий отчёт `docs/protocol-tuya-ir.md` (локальный протокол, DP 201/202, IR-API,
> интеграция). Здесь — только **как устройство попадает в сеть и привязывается к аккаунту**,
> какие ключи/токены при этом выдаются и что из этого пригодно «Пассатижам».

---

## 1. Короткий вывод

1. **Для «Пассатижей» провижининг в приложении не нужен.** Туя-хаб один раз добавляется
   в официальном Smart Life (EZ, AP или BLE — что поддерживает конкретная модель), после
   чего «Пассатижи» работают с хабом **локально** по `ip` + `devId` + `localKey` + версии
   протокола (см. `docs/protocol-tuya-ir.md`). Для публичного GPL-приложения это ещё и
   единственный безопасный путь: нельзя встраивать `appSecret`/`appKey`/`clientId`
   SmartLife и нельзя превращать приложение в инструмент обхода привязки чужих устройств.
2. **Основной проводной путь для Wi-Fi IR-хаба — EZ (legacy SmartLink) или AP.**
   - **EZ** — UDP-«ковёр» из нулевых пакетов разной длины на `255.255.255.255:30011` и
     multicast-адреса `226.*:30012`. Формат полностью восстановлен из
     `libThingSmartLink.so` 7.11.6 и совпадает с публичным `tuya-convert` (broadcast +
     multicast). Это не «шифрование», а обфускация: пароль Wi-Fi шифруется AES-128-CBC
     с **публичным** ключом и нулевым IV; `ssid`, `token+secret` идут открыто.
   - **AP** — подключаемся к SoftAP устройства (`SmartLife-XXXX`, `192.168.175.1` или
     `192.168.176.1`), слушаем UDP `6667`, затем TLS-PSK на TCP `6668` (или `7001` для
     pincode-варианта) и внутри — GCM-фреймы `6699` с ключом приложения AP. Форматы
     сверены с открытым `TuyaOpen` (`ap_netcfg.c`, `tuya_protocol.c`) и Java-кодом
     `o6t`/`kqs`/`ppqpqpd` 7.11.6. В 7.11.6 GCM-ключ AP берётся нативом из
     `assets/fixed_key.bmp` (3 ключа, селектор `(Rdf+$9)}Y:x:_pJ`), поэтому
     **нельзя слепо считать**, что в APK используется публичный `MD5("OXLvslCvUxcTPLGO")`
     из TuyaOpen, пока это не сверено на живом AP-устройстве.
3. **BLE-провижининг в 7.11.6 есть, но он большой, фрагментированный и зависит от
   продукта.** В APK сосуществуют:
   - GATT-протокол Tuya BLE (`FRM_PAIR_REQ`, `FRM_QRY_DEV_INFO_REQ`, AES-CBC-GCM-обвязка,
     transparent channel subcmd `0x0001` для `ssid/pwd/token`), описанный в TuyaOpen
     `ble_protocol.h`/`ble_mgr.c`/`ble_cryption.c`;
   - «CommRod» с ECDH SECP-256 (`bqdpddb`: `sendPublicKey` → `sendMachineKey` →
     `fetchDeviceInfo` → `pairDevice` → schema);
   - нативный `libBleLib.so` (`BLEJniLib`) с KLV/TSF-фреймингом и `madeSessionKey` для
     части BLE-устройств/OTA.
   Для IR-хаба BLE обычно нужен только если модель явно BLE-Wi-Fi (или BLE-only);
   воспроизводить это в «Пассатижах» нецелесообразно.
4. **Облако** (mobile ATOP и OpenAPI) — отдельный пласт: оно выдаёт короткоживущий
   **activation token** (`region(2) + token(8) + secret(4+)`, ~10 минут), а после
   активации — `devId/localKey/secKey/schema`. Точные имена/версии мобильных API в 7.11.6
   восстановлены из dex (§6); живой логин и `token.create` без аккаунта не проверялись.
5. **Рекомендация по живому тесту:** нужен **свой** Tuya-хаб в pairing-режиме, свой
   аккаунт (или OpenAPI-проект) и 2.4-ГГц сеть. Чужой `192.168.1.219` из пассивного
   discovery не трогать: его категория/принадлежность не подтверждены.

---

## 2. Термины и общая схема активации

| Сущность | Где живёт | Смысл |
|---|---|---|
| `uuid` | прошивка устройства, анонс, облако | заводской идентификатор устройства (часто 16 hex) |
| `authKey` (`auzkey`) | заводская прошивка/OTP, облако | долговременный ключ аутентификации устройства в облаке; в приложение обычно не попадает |
| `devId` (`gwId`) | облако после активации | 20–22-символьный ID устройства/шлюза; **это** нужно для LAN |
| `localKey` | облако после активации | 16 ASCII-символов; ключ локального LAN-протокола (3.3–3.5) |
| `secKey` | облако после активации | 16 ASCII; используется частью сценариев/OTA, для LAN-управления обычно не нужен |
| `productKey` / `productId` | анонс, облако | PID продукта (не путать с `devId`) |
| activation token | облако, короткоживущий | разрешение на активацию/привязку; **не** `localKey` |
| `tokenGroup` | собирается в приложении | `region(2) + token(8) + secret(4+)`; именно его получает устройство в EZ/AP (и обычно BLE) |

### 2.1 Формат activation token

Из кода 7.11.6 и открытых доков Tuya:

```java
// com.thingclips.smart.interior.config.bean.ActiveTokenBean
public ActiveTokenBean(String str) {
    this.token  = str.substring(2, 10);  // 8 символов
    this.secret = str.substring(10);     // остаток (обычно 4)
}
```

- Полная строка, которую получает устройство: **`{region}{token}{secret}`**.
  Пример из документации Tuya: `region="AY"`, `token="H73H8u7A"`,
  `secret="p4pX"` → `AYH73H8u7Ap4pX` (14 символов).
- `region` — регион аккаунта (`ThingSmartNetWork.getRegion()`, 2 буквы: `AY`, `EU`,
  `US`, `IN`, `CN`, …). В мобильном ответе `token.create` регион может не приходить
  отдельным полем — приложение берёт его из сессии/домена и подставляет само.
- Устройство по первым двум символам понимает регион для активации в облаке; `token`
  и `secret` проверяются облаком, а не самим устройством.
- Срок жизни токена — порядка **10 минут**, обычно одноразовый (после успешной
  привязки повторно не действует); в SDK есть `renewal` и `block`.
- В AP-режиме в JSON кладётся **полный `tokenGroup`** (14 символов), а не только
  8-символьный `token`. В EZ — то же самое (`region + token + secret`).
- В облачных запросах (`m.thing.device.active.token.renewal`, `m.thing.token.block`,
  `thing.m.device.list.token`) используется уже **8-символьный `token`**
  (`new ActiveTokenBean(fullToken).getToken()`).

### 2.2 Последовательность (обобщённо)

```
SmartLife                         Облако Tuya                  Устройство (unprovisioned)
   |  login / sid / регион            |                              |
   |-- token.create ------------------>|                              |
   |<-- {token(8), secret(4+)} --------|                              |
   |  tokenGroup = region+token+secret |                              |
   |                                                                  |
   |== EZ: UDP 30011/30012; AP: SoftAP+UDP 6667+TCP 6668/7001; BLE ==|
   |   (ssid, pwd, tokenGroup[, reg])                                 |
   |                                                                  |
   |                                   |<== устройство подключилось к Wi-Fi
   |                                   |<== активация по authKey/uuid, привязка к дому
   |-- list.token(token) ------------->|                              |
   |<-- ConfigDevResp: GwDevResp с devId/localKey/secKey... ----------|
   |                                                                  |
   |== далее — локальный TCP 6668 / UDP discovery (см. protocol-tuya-ir.md)
```

Важно: **приложению не нужно знать `authKey` для EZ/AP**. Устройство само хранит
заводской `authKey`/`uuid`; облако проверяет `tokenGroup` и привязывает устройство к
дому, после чего отдаёт приложению `devId`, `localKey`, `secKey`. Это ещё одна причина,
почему EZ/AP-сопряжение проще BLE: для него не нужны заводские ключи устройства.

---

## 3. EZ / SmartLink (legacy Wi-Fi provisioning)

Это основной «старый» путь Wi-Fi-устройств Tuya (SmartConfig/EZ). В 7.11.6 он
реализован нативно в `libThingSmartLink.so`; Java-обёртка —
`com.thingclips.smart.android.device.ThingSmartLink.smartLink(...)`, вызов из
`defpackage.lzs` (через `IThingEZConfig.startConfig(ssid, pwd, tokenGroup)`):

```java
// defpackage/lzs.java
ThingSmartLink.smartLink(ssid, pwd, tokenGroup, 5, 2, 1000, 1, 1);
```

- `ssid`, `pwd`, `tokenGroup` — строки; `tokenGroup = region + token + secret`.
- Числа `(5, 2, 1000, 1, 1)` уходят в нативный `thing_smart_link` как
  `gap_ms=5`, `wait_sec=2`, `total=1000`, `mult_mcast=1`, `mult_bcast=1`.
- `ThingSmartLink.sendStatusStop()` выставляет флаг `thing_quit_flag=1`, и нативный
  поток выходит из циклов (проверяется после `select`/`sendto`). В Java вызов
  обёрнут в отдельный `Thread`.

### 3.1 Транспорт и порты

| Назначение | Адрес/порт | Пакет |
|---|---|---|
| Broadcast-«голова» и тело | `255.255.255.255:30011` | нули длины `N` (1…511 байт) |
| Multicast-«голова» и тело | `226.x.y.z:30012` | один нулевой байт (`len=1`) |

Это **не** UDP 6666/6667 (это discovery LAN). EZ шлёт пакеты на 30011/30012; именно
поэтому в терминале видны странные длины и адреса `226.*`.

### 3.2 Broadcast-часть (`broadcast_body_encode`)

Из [натив] `_Z21broadcast_body_encodePKcS0_S0_` @ `0x1e828`:

1. Собирается буфер данных:
   ```
   B = [len(pwd)] + pwd + [len(tokenGroup)] + tokenGroup + ssid
   ```
   (байты); `L = len(B)`.
2. `B` дополняется нулями до `L4 = round_up(L, 4)`.
3. Заголовок — 4 длины UDP-пакетов:
   ```
   16 | (L >> 4)
   32 | (L & 0xF)
   48 | (crc8([L]) >> 4)
   64 | (crc8([L]) & 0xF)
   ```
   где `crc8` — специальный Tuya CRC-8 (см. §3.4).
4. Для каждой 4-байтной группы `g = 0 … L4/4-1`, байты `b0..b3`:
   ```
   crc = crc8([g, b0, b1, b2, b3])
   длины: 0x80 | crc, 0x80 | g, 0x100 | b0, 0x100 | b1, 0x100 | b2, 0x100 | b3
   ```
5. Каждое число списка — длина UDP-пакета из нулей; список отправляется на
   `255.255.255.255:30011` с интервалом 5 мс. Значения `0x100|b` = 256…511 байт;
   буфер отправки в нативе — 1024 нулевых байта.

Проверочный вектор (`ssid="TestAP"`, `pwd="password123"`,
`tokenGroup="AYH73H8u7Ap4pX"`, `L=33`, `L4=36`, `crc8(33)=125`):

```
первые 12 длин: [18, 33, 55, 77, 255, 128, 267, 368, 353, 371, 254, 129]
всего длин: 58 (4 заголовка + 6 * 9 групп)
```
Полный вектор генерируется `analysis/tuya/pairing_vectors.py`.

### 3.3 Multicast-часть (`multicast_body_encode`)

Из [натив] `_Z21multicast_body_encodePKcS0_S0_` @ `0x1ef14`:

1. В начало вектора добавляются 3 «головы» (те же, что в `multicast_head_encode`):
   ```
   IP 226.120.89.84   (= 226.120.'Y'.'T')
   IP 226.121.84.83   (= 226.121.'T'.'S')
   IP 226.122.49.48   (= 226.122.'1'.'0')
   ```
   В паре байт `(a,b)` третий октет IP — `b` (второй байт пары), четвёртый — `a`
   (первый байт). Вместе пары дают ASCII `TYST01` (в обратном порядке байт в паре:
   `'T','Y'`, `'S','T'`, `'0','1'`).
2. Далее три блока в порядке:
   **SSID (plain, тип `0x40`) → пароль (шифрованный, тип `0x00`) → tokenGroup (plain,
   тип `0x20`)**.
3. Каждый блок кодируется `xmitState(data, len, crc32, type, index)`:
   - первый элемент `(type, len, len)` → IP `226.type.len.len`;
   - второй `(type|1, crc_b1, crc_b0)`, третий `(type|2, crc_b3, crc_b2)`;
   - далее пары байт: элемент `(type|3+k, byte[2k+1], byte[2k])`; для нечётной длины
     последний `byte[2k+1] = 0`;
   - `crc32` — стандартный CRC-32 (`zlib.crc32`, init `0xFFFFFFFF`, reflected poly
     `0xEDB88320`, final XOR) от **исходных** байт блока (для пароля — от пароля до
     шифрования).
4. Для пароля отдельно:
   - пустой пароль: `data_len = 0`, блок всё равно даёт 3 заголовочных элемента
     (`type=0`, длины 0);
   - непустой пароль: plaintext дополняется нулями до кратного 16 байтам (`16, 32, …`),
     шифруется **AES-128-CBC** с ключом ASCII `a3c6794oiu876t54` (16 байт) и
     **IV = 16 нулевых байт**; длина в первом элементе блока = длина padded-буфера
     (16, 32, …), в данные пары идут байты шифртекста; CRC-32 считается от исходного
     пароля без нулевого дополнения.
   - В `libThingSmartLink.so` ключ лежит в `.rodata` по адресу `0x12dc0`:
     `a3c6794oiu876t54`, IV обнуляется на стеке (`stp xzr,xzr,[x29,#-0x18]`).
5. Каждый IP отправляется как один нулевой UDP-байт на порт `30012` с интервалом 5 мс.

Проверочный вектор для того же примера (первые 12 IP):
```
226.120.89.84, 226.121.84.83, 226.122.49.48,   # голова T Y S T 0 1
226.64.6.6, 226.65.243.49, 226.66.223.116,     # SSID: type 0x40, len=6, crc32=0xdf74f331
226.67.101.84, 226.68.116.115, 226.69.80.65,
226.0.16.16, 226.1.223.35, 226.2.208.67,       # пароль: type 0, len=16, crc32=0xd043df23
...
всего элементов: 30 (3 голова + 6 SSID + 11 пароль + 10 tokenGroup)
```
(Для пароля `password123` (11 байт) → padded 16 → шифртекст 16 байт → 3+8=11
элементов; tokenGroup 14 байт → 3+7=10; SSID 6 байт → 3+3=6.)

### 3.4 CRC-8

В нативной таблице `crc8_table` (`.data` @ `0x4e0b8`, 256 байт) первый байт `0x00`,
далее `5e bc e2 61 …`. Это тот же CRC-8, что в `tuya-convert/scripts/smartconfig/crc.py`
(с точностью до отражения):

```python
def crc8(data, r=0):
    for b in data:
        for _ in range(8):
            if (r ^ b) & 1:
                r = ((r ^ 0x18) >> 1) | 0x80
            else:
                r >>= 1
            b >>= 1
    return r & 0xFF
```
Проверено: `crc8([i]) == crc8_table[i]` для всех 256 значений.

### 3.5 Тайминги/цикл отправки

`send_data_thread` в `libThingSmartLink.so` после сборки обоих векторов:

- `gap = arg4 * 1000` мкс = 5 мс (`select` после каждого `sendto`);
- заголовки: на каждую итерацию — 3 multicast-пакета (`TYST01`) и 4 broadcast-пакета
  длин `[1, 3, 6, 10]`; число итераций `~arg6/(4*(arg7+arg8))` (=125 при
  `1000,1,1`);
- тело: `limit = arg6 / (arg7 * mcast_count + arg8 * bcast_count)`, затем
  `limit+1` проходов по всем multicast- и broadcast-пакетам тела с 5-мс интервалом;
- после каждого прохода тела — пауза `arg5` секунд (=2 с); тело повторяется 5 раз,
  затем весь цикл «заголовки + 5 циклов тела» повторяется ещё раз (флаг в стеке);
  поток завершается сам либо по `sendStatusStop()`;
- проверка `thing_quit_flag` идёт после каждого пакета/паузы.

Точное время зависит от длин `ssid/pwd/tokenGroup` (число пакетов в теле). Приложение
обычно запускает поток в фоне и останавливает его по таймауту/успеху.

### 3.6 Практические замечания по EZ

- EZ работает через **широковещательные/мультикаст UDP** — телефон и устройство должны
  быть в одном L2-сегменте; многие Android-прошивки/5-ГГц Wi-Fi требуют
  `WifiManager.MulticastLock` и 2.4-ГГц (SmartLife прямо собирает статистику
  `is_5g_wifi` при EZ).
- Пароль Wi-Fi здесь защищён только от «случайного глаза»: ключ и IV публичные,
  `ssid` и `tokenGroup` открыты. Это допустимо только для одноразового токена; не
  использовать для чего-то, кроме провижининга.
- В EZ-режиме `tokenGroup` обязателен для активации в облаке; старые 3.1-устройства
  могли работать без токена, но SmartLife 7.11.6 всегда получает токен через
  `thing.m.device.token.create`.
- Формат из 7.11.6 совпадает с `tuya-convert`:
  `encode_broadcast_body`/`encode_multicast_body` (см. §10). Отличие новой версии от
  совсем старых сборок — только CBC/нулевой IV для пароля длиннее 16 байт; для паролей
  ≤16 байт CBC с нулевым IV совпадает с ECB на одном блоке.

---

## 4. AP-режим (SoftAP + TLS-PSK + GCM 6699)

Источники: [APK] `o6t.java`, `ppqpqpd.java`, `kqs.java`, `ThingNetworkInterface.java`,
`APConfigBeanUDP.java`, `ApTcpBean.java`, `APConfigBeanUDPIP.java`; [TuyaOpen]
`ap_netcfg.c`, `tuya_protocol.c`; [реф] `tinytuya`/`tuya-convert`/`rb9.nl`.

### 4.1 Роль и варианты

AP-режим — запасной путь для Wi-Fi-устройств: устройство поднимает SoftAP
(`SmartLife-XXXX` по последним 4 hex MAC, либо кастомное имя), обычно
`192.168.175.1` или `192.168.176.1` (в TuyaOpen текущей ветке — `192.168.176.1`).
Телефон подключается к этому AP и передаёт `ssid/passwd/token` по локальному каналу.

В 7.11.6 есть два поколения:

| Вариант | Транспорт | Где в APK | Статус |
|---|---|---|---|
| **Optimized AP / 3.5** | SoftAP + UDP 6667 (broadcast) + TLS-PSK TCP 6668/7001 + GCM-фреймы 6699 | `o6t`, `ppqpqpd`, `kqs`, `unt` | основной, разобран ниже |
| Legacy AP / 3.3–3.4 | `ThingNetworkInterface.connectApDevice(...)`, UDP/TCP 6668/6669 и 55AA | `ThingNetworkApi` (натив), `qqpddqd`, `qqpdpbp` | существует как fallback; подробно не разбирался |

Отдельно: **старые прошивки** (BK7231 SDK до 2022, `tuya-cloudcutter`) слушали
UDP `6669` с JSON `{"ssid","passwd","token"}`, иногда без TLS/GCM; это не текущий
путь SmartLife 7.11.6 и не предмет этого документа (эксплойт `token`-переполнения не
воспроизводим и не нужен).

### 4.2 Поиск устройства в AP-режиме

- `o6t.findDevice()` берёт `WifiManager.MulticastLock("localWifi")`, вызывает
  `ThingNetworkInterface.setSecurityContent(assets/fixed_key.bmp)` и
  `ThingNetworkInterface.listenUDP(6667)`.
- Устройство в AP-режиме периодически (в TuyaOpen — раз в 1 с) шлёт на
  `255.255.255.255:6667` GCM-фрейм `6699` с типом **`0x11`**
  (`FRM_TYPE_AP_ENCRYPTION`). После расшифровки — 4-байтовый код возврата `0` +
  JSON вида:
  ```json
  {"ip":"192.168.176.1","uuid":"<16 hex>","active":0,"version":"3.5",
   "sl":0,"apConfigType":1,"CombosFlag":8}
  ```
  TuyaOpen `ap_dev_config_make` добавляет `sl` (security level), `apConfigType=1`,
  `CombosFlag=(1<<3)`; SmartLife `Hgw2Bean` дополнительно умеет читать
  `linkage`, `staticIP`.
- [APK] Натив фильтрует тип `0x11` (17) и отдаёт Java уже JSON-строку
  `OnApConfigDeviceInfoReportCallback(protocolVersion, str)`; `o6t` проверяет:
  - `protocolVersion >= 3.5` (иначе старый путь);
  - `apConfigType & 1` (bit0 — «новое подключение»);
  - далее `Hgw2Bean` разбирается в `o6t.m(...)` и передаётся в `ThingApFindListener`.
- **Ключ шифрования AP-фреймов**:
  - [TuyaOpen] `ap_app_key_make()`: `key = MD5("OXLvslCvUxcTPLGO")` =
    `c6f23aef1cafb170b8d812d7509c8e6d`; этим ключом AES-128-GCM шифруются и broadcast
    UDP 6667, и фреймы внутри TLS.
  - [APK] `ThingUtil.getAssetsData(context, "fixed_key.bmp", "soisiwoejre".getBytes())`
    возвращает **сырой BMP** (22554 байта; `fixed_key.bmp` — не `t_s.bmp`, SHA-256
    `536EEB…41C0`). `setSecurityContent` в `libnetwork-android.so` вызывает
    `read_keys_from_content` с зашитой строкой-селектором
    `(Rdf+$9)}Y:x:_pJ` и извлекает **3 ключа** из BMP; дальнейшее преобразование в
    нативном коде (MD5/производные) не проверено до конца. Поэтому для APK 7.11.6
    считаем ключ **производным от `fixed_key.bmp`**, а `MD5("OXLvslCvUxcTPLGO")` —
    публичным ключом TuyaOpen/сообщества, который нужно сверить с живым AP-устройством.
    Это важное отличие от EZ, где ключ `a3c6794oiu876t54` извлечён прямо из
    `libThingSmartLink.so` и подтверждён.

### 4.3 Подключение к AP и TLS-PSK

После выбора устройства (`Hgw2Bean` с `ip`, `uuid`, `sl`, …):

- **Обычный путь (без pin):**
  - `kqs` вызывает `ThingNetworkInterface.createTlsChannel(ip, 6668, 0)` (до 3 попыток,
    пауза 2000 мс, см. `unt.a`).
  - [TuyaOpen] device-side: `ap_setup_tls_serv` слушает TCP `6668`; `ap_tls_psk_set`
    задаёт TLS-PSK:
    - `psk_identity = "psk_identity"`
    - `psk_key = "123456"` (6 байт)
  - В [APK] `libnetwork-android.so` есть обе строки (`psk_identity`, `123456`), так что
    это согласуется с 7.11.6.
- **Путь с pincode (`ExtendedConfig` из QR/ручного ввода):**
  - `kqs` использует `createSecurityTlsChannel(pin, uuid, ip, 7001, 0)` (порт `7001`).
  - [TuyaOpen] `psk_key = PBKDF2-HMAC-SHA256(pin, salt=uuid, iterations=1024, dkLen=37)`,
    `psk_identity = uuid`. (Именно 37 байт в `AP_TLS_PSK_LEN`.)
- TLS-соединение — **TLS 1.2 PSK**; cipher suite согласуется с устройством (в нативном
  mbedtls присутствуют PSK-наборы; конкретный suite для 7.11.6 не снимали).
  Практическое следствие: стандартный `SSLSocket` Android **не умеет TLS-PSK**
  (нужен native/Conscrypt/BoringSSL или специализированный TLS-стек); для «Пассатижей»
  это отдельный аргумент не делать AP-провижининг на Java.
- Некоторые устройства отдают `ExtendedConfig` с `uuid`/`pin`/`ip` (в AP-режиме
  `ppqpqpd.bdpdqbp(str,str2,str3)`), но для IR-хабов чаще используется обычный
  `6668/123456`.

### 4.4 Формат фрейма 6699 (LPV35)

Используется как для UDP-анонса (`0x11`), так и для всех сообщений внутри TLS
(`0x14`, `0x1E`, `0x1D`, …). [TuyaOpen `tuya_protocol.h/.c`; APK `kqs` проверяет
`00006699`/`00009966`; `gcmDecryptData`].

```
00006699 | VV | RR | seq:u32 BE | type:u32 BE | length:u32 BE | nonce[12] | ciphertext | tag[16] | 00009966
```

- `VV` — младшие 4 бита version, старшие 4 reserved; в AP всегда `0x00` (version=0).
- `RR` — `reserved2`, `0x00`.
- `seq` — номер последовательности (клиент обычно 0; устройство может слать 0 или
  инкрементировать; для AP это не критично).
- `type` — тип команды (`0x11` анонс, `0x14` AP config, `0x1E` ext cmd, `0x1D` reset…).
- `length = 12 + len(ciphertext) + 16` — **включает** nonce и tag, **не включает**
  magic и footer.
- `nonce` — 12 байт; `tag` — 16 байт.
- **AAD** для AES-128-GCM — 14 байт фиксированного заголовка, начиная с `VV`:
  `VV | RR | seq | type | length` (то есть всё между `00006699` и `nonce`).
- Шифрование: AES-128-GCM, ключ — ключ приложения (AP key), nonce/тег — как выше.
- `ciphertext` — plaintext без выравнивания (GCM).
- [APK] `kqs` читает из TLS поток, ищет `00006699` … `00009966`, склеивает кадр и
  вызывает `ThingNetworkInterface.gcmDecryptData(frame)`; после расшифровки Java
  ожидает JSON (`reqType`/`data`). Соответственно, у ответов устройства 4-байтовый
  `ret_code` снимается нативом/обёрткой до Java; в TuyaOpen `lpv35_plaintext_data_t`
  содержит `ret_code` первым (см. ниже).

### 4.5 Команды и JSON-схемы AP

| Тип | Имя | Payload (plaintext) | Ответ |
|---|---|---|---|
| `0x14` | `FRM_AP_CFG_WF_V40` / `AP_CONFIG` | JSON `{"ssid":"…","passwd":"…","token":"<tokenGroup>","ccode":"…"}`; опционально `"reg":{…}`; статический IP — вариант `APConfigBeanUDPIP` с `"staticIP":{ip,mask,gw,dns}` | `0x14` с `ret_code` (0 — принято; иначе ошибка); устройство уходит из AP-режима в STA |
| `0x1E` | `AP_CFG_EXT_CMD` | JSON `{"reqType":"…","data":…}` | GCM 6699, JSON `{"reqType":"…_rpt","data":…}` + retcode |
| `0x1D` | `FRM_LAN_RESET` | пусто | сброс устройства |
| `0x11` | `FRM_TYPE_AP_ENCRYPTION` | (broadcast UDP 6667) | 4-байтовый retcode + JSON анонса |

Поддерживаемые `reqType` в [APK] `ApTcpBean`/`kqs`:

- `query_dev` → `query_dev_rpt` (информация об устройстве; `kqs.n0/qu...`);
- `get_wifi_list` → `wifi_list_rpt`; запрос `data = {"cnt":<n>,"ccode":"…"}`,
  ответ `data = {"wifi_list":[…]}` (`ApQueryWifiBean`, `ApResultWifiBean`);
- `query_netcfg_stat` → `netcfg_stat_rpt`; данные `{type, stage, status}`:
  `stage` 0…3 (этапы подключения/конфигурации), `status=0` — успех/продолжение,
  `status=9` при `stage=3` — завершение (см. `kqs.g0`; [не проверено] на живом хабе);
- `dev_log_collect` → `dev_log_rpt` с `data.log_data`;
- `dev_reset` — сброс (в текущем `kqs` reset идёт отдельным `0x1D`).

Полный plaintext ответа/анонса в TuyaOpen — `ret_code:u32` (0 = ok) + JSON;
в GCM-фрейме клиента (запрос AP config) — сразу JSON без retcode (иначе TuyaOpen
`ap_cfg_cmd_patse` не распарсил бы его). В [APK] `kqs` проверяет только JSON после
`gcmDecryptData`, поэтому детали снятия retcode на стороне APK помечены как
инженерный вывод из связки Java+TuyaOpen, а не живой дамп.

### 4.6 Последовательность AP в 7.11.6

1. `findDevice`: `MulticastLock` + `setSecurityContent(fixed_key.bmp)` + `listenUDP(6667)`.
2. Получен анонс `0x11` (JSON с `ip`, `uuid`, `version`, `sl`, `apConfigType`, …).
3. `connectDevice`/`connectDeviceWithIP` — `kqs` открывает TLS-PSK:
   `ip:6668` (или `ip:7001` + `pin`/`uuid`).
4. При необходимости `query_dev` (получить `Hgw2Bean`/`CombosFlag`/`sl`), затем
   `query_wifi_list` для UI (необязательно).
5. `kqs.u0(ParamsBean)`:
   - собирает `APConfigBeanUDP {ssid, passwd, token, ccode, reg?}`;
   - `token = region + token8 + secret` (полный `tokenGroup`, см. `ppqpqpd.pqdbppq`);
   - `dbqqppp.bdpdqbp(FrameTypeEnum.AP_CONFIG, JSON)` → `ThingFrame`;
   - `encryptGcmDataForApConfig(3.5, frame.data)` → 6699-GCM (ключ AP, тип `0x14`);
   - отправляет в TLS `asyncSendOverTlsChannel`; запускает поток чтения TLS.
6. Устройство отвечает `0x14`/`0x1E` (в GCM 6699); клиент читает, при необходимости
   опрашивает `query_netcfg_stat`/`get_wifi_list`.
7. Устройство переключается в STA, подключается к роутеру и активируется в облаке;
   телефон выходит из AP-режима (или получает `netcfg_stat_rpt` об успехе) и
   переподключается к домашней сети. Приложение опрашивает
   `thing.m.device.list.token` (см. §6), пока не появится устройство/ошибка.
8. Ошибки: таймаут TLS/сокета, обрыв при переключении AP→STA, неверный пароль Wi-Fi
   (устройство вернёт ошибку в `0x14`/`netcfg_stat_rpt`), 5-ГГц SSID (устройство не
   подключится), ограничение «один клиент на SoftAP» (некоторые Android-версии теряют
   AP при подвисании).

### 4.7 Ограничения AP

- Телефон должен уметь подключиться к SoftAP и удержать его; на Android 10+ прямой
  `WifiManager.addNetwork` устарел/ограничен (нужен `WifiNetworkSpecifier` или
  системный диалог), а после отправки конфига устройство закрывает AP — приложение
  должно корректно вернуться в домашнюю сеть.
- TLS-PSK нет в стандартном JSSE Android; реализация AP на чистой Java потребует
  нативного/стороннего TLS-стека → рост APK и сложность.
- AP-режим — **не** способ обойти привязку к облаку: без валидного `tokenGroup` и
  последующей активации устройство не станет управляемым.

---

## 5. BLE-провижининг (обзор; полностью не восстанавливался)

Для IR-хаба BLE обычно означает либо Wi-Fi+BLE комбо-модуль (BLE помогает Wi-Fi
провижинингу), либо BLE-only устройство. В 7.11.6 за это отвечают:

- `ThingActivatorScanDeviceManager.startBlueToothDeviceSearch(...)` и сканер `p22`/`i22`
  (типы `ScanType`, результаты `ScanDeviceBean` → `mxs.*`: `SINGLE_BLE`, `BLE_WIFI`,
  `BLE_WIFI_BLE_FIRST`, `MESH_GW`, `MULT_BLE`, `BLE_WIRED`, …);
- облачные API `com.thingclips.sdk.bluetooth.*` (`pdbbqdp`, `pqdqqbd`, `ppbbqbb`,
  `pqqpqpq`, `qbdqpqq`, `pqdqqbd`);
- BLE-стек управления `com.thingclips.sdk.ble.core.*` + `com.thingclips.sdk.bluetooth.*`
  (включая `bqdpddb` — ECDH-«CommRod» и `IThingBleWifiFlow` для Wi-Fi-провижининга);
- нативный `libBleLib.so` (`com.thingclips.ble.jni.BLEJniLib`) — отдельный
  ThingClips BLE/KLV/TSF-протокол (используется, например, в `qqpppqd` OTA и
  `TimeDpResponseBean`; `madeSessionKey`, `parseDataRecived`, `parseKLVData`,
  `crc4otaPackage`).

### 5.1 Tuya BLE 4.x (GATT provisioning protocol)

По [TuyaOpen `iot-core/ble/ble_protocol.h`, `ble_mgr.c`, `ble_cryption.c`,
`ble_channel.c`, `ble_netcfg.c`] и [реф `ha_tuya_ble`/`tuya_ble_scale`]:

- **GATT-обмен**: одно write- и одно notify-характеристика; большие сообщения
  режутся на субпакеты (заголовок с номером/длиной/версией 4.4), прозрачный канал
  `FRM_DOWNLINK_TRANSPARENT_REQ (0x801B)` / `FRM_UPLINK_TRANSPARENT_REQ (0x801C)`
  (отдельные SPEC-команды — `0x801E`/`0x801F`).
- **Пакет после сборки**:
  ```
  encrypt_mode:u8 | iv[16] | AES-128-CBC(PKCS#7)(key, iv, plaintext)
  plaintext = sn:u32 BE | ack_sn:u32 BE | cmd:u16 BE | len:u16 BE | data[len] | crc16:u16 BE
  ```
  - `cmd = 0x0000` — `FRM_QRY_DEV_INFO_REQ` (запрос информации об устройстве);
  - `0x0001` — `FRM_PAIR_REQ` (в data — UUID устройства, 16 байт);
  - `0x0003` — `FRM_STATE_QUERY`; `0x0005` — `FRM_UNBONDING_REQ`;
  - `0x8001` — `FRM_STAT_REPORT`; `0x001E` — `FRM_RPT_NET_STAT_REQ`;
  - субкоманды transparent: `0x0001` — **BT_NETCFG** (JSON `{"ssid","pwd","token"}`,
    опционально `"reg"`), `0x0002` — SET_WIFI (активация), `0x0004` — NETCFG_STAT,
    `0x0005` — DEV_LOG, `0x0006` — GET_AP_NAME.
- **Режимы ключа** (`ble_key_mode_t`):
  - `0` — без шифрования;
  - `11` — `MD5(authKey(32) || uuid(16) || serviceRand(16))` (первый обмен с
    незарегистрированным устройством; `IV` пакета несёт `serviceRand`);
  - `12` — `MD5(key11(16) || pairRand(6))` (используется для `pair request`, пока
    устройство не привязано);
  - `14` — `MD5(loginKey(16) || secKey(16))` (привязанное устройство);
  - `15` — `MD5(loginKey(16) || secKey(16) || pairRand(6))` (сессионный ключ
    привязанного устройства).
  - IV всегда передаётся в открытом виде в пакете; AES-CBC с PKCS#7.
- **Провижининг**: после установления связи/pairing приложение отправляет JSON
  `{"ssid":"…","pwd":"…","token":"<tokenGroup>"}` через `FRM_DATA_TRANS_SUBCMD_BT_NETCFG`
  (`0x0001`); устройство отвечает статусом (`subcmd 0x0001`, result byte: `0` — ok,
  иное — ошибка), подключается к Wi-Fi и активируется в облаке.
- **UUID в APK** (разные семейства/ревизии; выбирать по типу устройства/анонсу):
  - `ddbbqdb`: сервис/пара `00010203-0405-0607-0809-0a0b0c0d1912` /
    `…2b12`; `0000180a` (Device Info), `00002a26`;
    `00001827`/`00002adb`/`00002adc`/`00007fdd`;
    `00001828`/`00002add`/`00002ade`; `00001910`/`00002b10`/`00002b11`;
    `0000fd50-0000-1000-8000-00805f9b34fb`;
    `00000001-0000-1001-8001-00805F9B07D0` и `00000002-…`;
    CCCD `00002902-…`.
  - `dpqpbdp`: `00001910`/`00002b10`/`00002b11`, `00001912`/`00002b12`,
    `00001920`/`00002b23`/`00002b24`, `0000fd50`, `00000001/2`.
  - `lri`: сервис/характеристики Telink (`SERVICE/PAIR/COMMAND/NOTIFY/OTA`), по
    умолчанию `telink_mesh1`.
- **Важно:** в 7.11.6 полный код этого GATT-провижининга не лежит целиком в
  decompiled-исходниках (часть в плагинах/обфусцированных классах); формулы и
  последовательность выше — из TuyaOpen и совпадающих публичных реализаций. Для
  конкретного IR-хаба нужно сначала увидеть его BLE-анонс и UUID, затем подтвердить
  вариант на живом устройстве.

### 5.2 «CommRod» / ECDH-вариант (`bqdpddb`)

В [APK] `com.thingclips.sdk.bluetooth` есть отдельный Modern BLE-флоу для
«нового» уровня безопасности (`ConnectOpt.SECURITY_LEVEL_NEW = 2`):

- при подключении: `ECDHEngine.generateKeyPair(ECDHEngine.SECP_256)` →
  `sendPublicKey(...)` → `sendMachineKey(...)` → `fetchDeviceInfo(...)` →
  `pairDevice(...)` → `checkSchema`/`syncSchema` → `deviceConnectSuccess`;
- `GattCode` содержит коды ошибок этапов: `205206…205212` (`AUTH_STEP*`),
  `205228` (`DEVICE_PAIR_ERROR`), `205238` (`CONNECT_TIMEOUT`), `205750/205751`
  (`SEND_PUBLIC_KEY_FAILURE`/`SEND_MACHINE_KEY_FAILURE`) и т.д.;
- `PairRep` возвращает `bindStatus` (`0/2` — успех, `1` — ошибка), после чего
  выполняется schema-check.
- Это отдельный транспорт от BLE 4.x/KLV; для IR-хаба он используется только если
  модель явно требует «новый BLE» (например, BLE-only устройства с ECDH pairing).

### 5.3 `libBleLib.so` / KLV (`BLEJniLib`)

- `libBleLib.so` (AArch64, 70 632 байта) содержит `create_trsmitr_init`,
  `trsmitr_send_pkg_encode`/`recv_pkg_decode`, `make_klv_list`/`klvlist_2_data`/
  `data_2_klvlist`, `getCommandRequestData`/`getNormalRequestData`,
  `parseDataRecived`, `parseKLVData`, `madeSessionKey`, `crc4otaPackage`.
- Java-обёртка — `com.thingclips.ble.jni.BLEJniLib`; в 7.11.6 она подключена к
  BLE-устройствам/OTA (например, `qqpppqd` режет OTA-пакеты и считает
  `crc4otaPackage`; `TimeDpResponseBean` разбирает KLV-ответы). Это не тот же самый
  GATT provisioning-стек, что в §5.1; не смешивать их при реализации.
- `madeSessionKey`/KLV относятся к BLE-сессиям конкретного SDK; полный разбор
  формата KLV (T/L/V, контрольная сумма) и последовательности pairing в этой сессии
  не завершён. Для «Пассатижей» это не требуется, пока хаб добавляется официальным
  приложением.

### 5.4 Облачная часть BLE (основное, что нужно знать)

Из [APK] `pdbbqdp`, `pqdqqbd`, `ppbbqbb`, `pqqpqpq`, `qbdqpqq`, `pqdqqbd`:

- сканирование BLE → `ScanDeviceBean` (`uuid`, `mac`, `productId`, `productKey`,
  `deviceType`, RSSI, adv-флаги) → выбор активатора (`kxs.SINGLE_BLE`/`BLE_WIFI`/
  `MULT_BLE`/`MULT_MODE`/`BEACON`/…);
- получение токена `thing.m.device.token.create` v2.0 / QR-варианты;
- получение/проверка ключей:
  - `thing.m.device.auth.key.get` v2.0 (`uuid`, `mac`, gid) → `AuthKeyBean`
    (`encryptedAuthKey`, `random`, `resetKey`);
  - `m.thing.device.auth.key.get` v3.0 (`uuid`, `mac`);
- регистрация/активация BLE:
  - `thing.m.device.register` v3.0/1.0 (`uuid`, `encryptedAuthKey`/`authKey`,
    `productKey`, `mac`, `ability=5`, `options`) → `BLERegisterBean {devId}`;
  - `thing.m.device.active` v4.1/2.0 (основной BLE active; параметры `devId`,
    `encryptedAuthKey`, `productKey`, `pv`, `sv`, `ability=5`, `timeZone`,
    `bindUser=true`, `cloudPv=2.2`, `options`, …) → `BLEActiveBean`
    (`devId`, `localKey`, `secKey`, `schema`, `schemaId`, `uuid`, `beaconKey`);
  - `thing.m.device.blu.active` v1.0 / `m.thing.device.blu.active` v2.0
    (`mac`, `productId`, `uuid`, `bindUser`, `isShare`, `options`, `cloudPv`,
    `type`, `protocolOpt`, `timeZone`) → `BLEActiveBean`;
  - `thing.m.device.beacon.active` v1.0 (`mac`, `encryptedData`, `ability`, `pv`,
    `sv`, `timeZone`, `bindUser`, `isShare`) → результат beacon-активации;
  - `thing.m.device.bind.status.get` v1.1/2.0 (`uuid`, `mac`, `encryptValue`) →
    `Boolean`; batch-вариант `m.thing.device.bind.status.get.batch` v2.0 (`data`);
  - `m.thing.device.pair.key.get` v1.0 / `m.thing.device.pair.key.batch.get`
    (beacon mesh pairing keys);
  - сброс/разблокировка: `m.thing.device.reset.key.get` v1.0, `thing.m.device.reset`
    (варианты), `m.thing.token.block` v1.0.
- **Практика:** BLE-путь требует либо заводских `authKey`/`secKey`, либо сложного
  ECDH-обмена, либо облачных `encryptedAuthKey`; без реального устройства и
  аккаунта проверить конкретную ветку невозможно. Для IR-хаба, который умеет
  Wi-Fi EZ/AP, BLE не нужен.

---

## 6. Облачная активация и токены (мобильный ATOP и OpenAPI)

### 6.1 Мобильный ATOP 7.11.6: проверенные имена и параметры

Подпись/конверт `POST /api.json` — как в `docs/protocol-tuya-ir.md` §4.1 и
`analysis/tuya/signing-profile.md` (не дублируем секреты в этом документе).
Все перечисленные ниже имена и версии вытащены из dex/декомпила 7.11.6
(`[APK]`); **живьём** без аккаунта проверен только `token.get` (см. §7).

| API | Версия | postData / особенности | Результат / назначение |
|---|---|---|---|
| `thing.m.device.token.create` | `2.0` | без postData; `sessionRequire=true`; gid не задаётся | `ActiveTokenBean {token(8), secret(4+), key?}` — токен для EZ/AP/обычного BLE. Регион берётся из сессии |
| `m.thing.device.active.token.renewal` | `1.0` | `{"token":"<token8>"}`, session | `Boolean` — продлить activation token |
| `m.thing.token.block` | `1.0` | `{"token":"<token8>"}`, session | `Boolean` — погасить токен (отмена/ошибка) |
| `thing.m.device.list.token` | `5.0` | `{"token":"<token8>"}`; `sessionRequire=true`; `ctId` + `bizDM="device_config_add"` | `ConfigDevResp {successDevices:[GwDevResp], errorDevices:[ConfigErrorRespBean]}`; `GwDevResp` содержит `gwId/devId`, `productKey`, `uuid`, `mac`, `localKey`, `secKey`, `isOnline` и др. |
| `thing.m.device.qrcode.token.create` | `1.0` | `{"uuid":"…"}`, `setGid(gid)` | `ActiveTokenBean` — токен по QR/UUID |
| `m.thing.device.qrcode.token.create` | `2.0` | `{"uuid":"…","gid":<long>}`, `setGid(gid)` | `ActiveQRTokenBean` (расширенный QR-токен) |
| `thing.m.qrcode.parse` | `4.0` | `{"code":"…"}` | `QrScanBean` — разбор QR |
| `thing.m.device.register` | `3.0` / `1.0` | BLE-регистрация: `uuid`, `encryptedAuthKey`/`authKey`, `productKey`, `mac`, `ability=5`, `options`; gid | `BLERegisterBean {devId}` |
| `thing.m.device.active` | `4.1` / `2.0` | BLE-активация: `devId`, `encryptedAuthKey`, `productKey`, `pv`, `sv`, `ability=5`, `timeZone`, `bindUser=true`, `cloudPv=2.2`, `options`; gid | `BLEActiveBean` (`devId`, `localKey`, `secKey`, `schema`, `schemaId`, `uuid`, `beaconKey`, `relyCloud`, `sign`) |
| `thing.m.device.blu.active` | `1.0` | `mac`, `productId`, `uuid`, `bindUser`, `isShare`, `options`, `cloudPv`, `timeZone`, `type`, `protocolOpt`; gid | `BLEActiveBean` |
| `m.thing.device.blu.active` | `2.0` | те же поля + `options` | `BLEActiveBean` |
| `thing.m.device.beacon.active` | `1.0` | `mac`, `encryptedData`, `ability`, `pv`, `sv`, `timeZone`, `bindUser`, `isShare`; gid | результат beacon-активации |
| `thing.m.device.auth.key.get` | `2.0` | `uuid`, `mac`; session; gid | `AuthKeyBean` (`encryptedAuthKey`, `random`, `resetKey`, `uuid`, `devId`, …) |
| `m.thing.device.auth.key.get` | `3.0` | `uuid`, `mac` / `m.thing.device.auth.key.get` 3.0 | `AuthKeyBean` |
| `thing.m.device.bind.status.get` | `1.1` / `2.0` | `uuid`, `mac`, `encryptValue`; session | `Boolean` |
| `m.thing.device.bind.status.get.batch` | `2.0` | `{"data":"<json массива>"}`; session | `ArrayList<BindStatusBean>` |
| `m.thing.device.pair.key.get` | `1.0` | `mac`, `deviceRandom`, `encryptValue`; session | ключ(и) beacon/mesh pairing |
| `m.thing.device.pair.key.batch.get` | `1.0` / `2.0` | `data` / `number,meshId,data`; session | пакетные pairing-ключи |
| `thing.m.device.reset.key.get` / `m.thing.device.reset.key.get` | `2.0` / `1.0` | `uuid`, `mac`, `encryptedValue` (или `shortUrl`) | `ResetKeyBean`/`AuthKeyBean` — сброс/разлочка |
| `thing.m.device.get` | `4.1` | `{"devId":"…"}` | карточка устройства с `localKey`, `secKey`, `productId`, `uuid`, `ip`, … (см. IR-док) |
| `m.life.my.group.device.list` | `2.2` | `{"gid": homeId}` (+ top-level `gid`) | список устройств дома (в т.ч. `localKey`) |

Примечания:

- Мобильный `token.create` возвращает объект, который Fastjson кладёт в
  `ActiveTokenBean` (default ctor + setters `token/secret/key`), а не строку;
  `ActiveTokenBean(String)` используется в приложении для уже собранной строки
  `region+token+secret` (QR/билдер), чтобы отрезать первые 2 символа и снова
  разделить `token/secret`.
- `thing.m.device.list.token` v5.0 — именно поллинг результата активации для
  EZ/AP/QR. `qpqddqd`/`bqbppdq` поллит его с интервалом ~2 с (Matter — 0.5 с),
  `ConfigDevResp.successDevices` → `GwDevResp`, после чего приложение обновляет
  кэш устройств. При ошибке `EXPIRE` вызывается `onTokenExpire`.
- После получения `GwDevResp`/`BLEActiveBean` приложение может отдельно запросить
  `thing.m.device.get` v4.1, чтобы получить `localKey/secKey` (в `BLEActiveBean`
  они уже есть).
- Все перечисленные API требуют валидную `sid`-сессию (и MFA/капчу на логине);
  мобильный ATOP не является публичным контрактом и может меняться с версией APK.
  Для публичного приложения использовать **только OpenAPI** (или ручной ввод
  `localKey`), не встраивая ключи SmartLife.

### 6.2 OpenAPI-провижининг (официальный путь)

Для собственного backend/интеграции без реверса приложения Tuya предоставляет
OpenAPI-провижининг (документация Tuya / Agentic-kit):

| Шаг | Метод и путь | Назначение |
|---|---|---|
| 1 | `POST /v1.0/apps/{schema}/user` | создать/синхронизировать пользователя (`country_code`, `username`, `password` MD5, `username_type`: 1 телефон / 2 email / 3 прочее) → `uid` |
| 2 | `POST /v1.0/device/paring/token` | сгенерировать provisioning token: `uid`, `paring_type` = `EZ` / `AP` / `BLE`, `time_zone_id` → `{region, token, secret, expire_time, extension}` |
| 3 | (устройству) | передать `tokenGroup = region + token + secret` тем же способом (EZ/AP/BLE) |
| 4 | `GET /v1.0/device/paring/tokens/{token}` | опрашивать результат активации |
| 5 | `GET /v2.0/cloud/thing/{device_id}` (или `/v1.0/iot-03/devices/{device_id}`) | получить карточку устройства/`local_key` (в зависимости от версии API и прав) |
| 6 | `POST /v2.0/cloud/thing/{device_id}/reset` | сброс/отвязка (осторожно: меняет состояние устройства) |

- Токен живёт ограниченное время (обычно ~10 минут), одноразовый; поллинг —
  `pairing tokens/{token}` (в примере Agentic-kit до 100 с).
- OpenAPI требует Access ID/Secret **пользователя**, привязанного к проекту IoT;
  это не ключи SmartLife и не требует встраивания чужих секретов.
- Для собственного продукта/хаба OpenAPI также позволяет создавать токен на
  сервере и передавать его устройству без приложения Tuya; но для уже существующего
  потребительского хаба проще: официальное приложение для сопряжения + OpenAPI
  для чтения `localKey`/управления (см. `docs/protocol-tuya-ir.md` §4.2).

### 6.3 Типичный тайминг/ошибки активации

- После отправки EZ/AP-конфига устройство подключается к Wi-Fi 5–30 с (зависит от
  роутера/DHCP/региона), затем активируется в облаке; приложение ждёт появления в
  `list.token` и/или MQTT-события.
- Частые причины ошибок: неверный пароль Wi-Fi, 5-ГГц-only SSID, изоляция клиентов
  на AP/роутере, блокировка multicast на телефоне (EZ/AP discovery), истёкший
  `token` (`EXPIRE`), устройство уже привязано к другому аккаунту, устройство
  сброшено не до конца, неверный регион endpoint/аккаунта.
- При ошибке токен можно погасить `m.thing.token.block` (мобильный) или просто
  дождаться истечения; для повторной попытки брать новый `token.create`.

---

## 7. Что проверено и что нет

| Утверждение | Статус | Доказательство/где |
|---|---|---|
| EZ: порты 30011/30012, broadcast длины, multicast IP `TYST01` | [натив] | дизассембл `libThingSmartLink.so`: `broadcast_head_encode`, `broadcast_body_encode`, `multicast_head_encode`, `multicast_body_encode`, `send_data_thread`; сохранено в `analysis/tuya/disasm_smartlink_all.txt` |
| EZ: AES-128-CBC, key `a3c6794oiu876t54`, IV=0, zero-pad | [натив] | `.rodata` `0x12dc0`, вызов `AES128_CBC_encrypt_buffer` (x3=key, x4=IV), `AES128_CBC_encrypt_buffer` @ `0x1e020` + key schedule `0x1d784` |
| EZ: CRC-8/CRC-32 и списки длин; тестовый вектор | [натив]+[реф] | `crc8_table` @ `0x4e0b8`, `pairing_vectors.py`, совпадение с `tuya-convert` (`crc.py`/`broadcast.py`/`multicast.py`) |
| EZ: Java-вызов `smartLink(ssid,pwd,tokenGroup,5,2,1000,1,1)` | [APK] | `defpackage/lzs.java`, `com/thingclips/smart/android/device/ThingSmartLink.java`; поток останавливается `sendStatusStop()` |
| AP: анонс UDP 6667, GCM 6699, тип `0x11`, JSON | [APK]+[TuyaOpen] | `o6t.java`, `ThingNetworkInterface.java`, `ap_netcfg.c` (`AP_BROADCAST_PORT 6667`, `FRM_TYPE_AP_ENCRYPTION 0x11`) |
| AP: TLS-PSK 6668 (`123456`/`psk_identity`), pincode 7001/PBKDF2 | [APK]+[TuyaOpen] | `kqs.java`/`unt.java`, `ThingNetworkApi` native; строки `psk_identity`,`123456` в `libnetwork-android.so`; `ap_netcfg.c`/`ap_pbkdf2.c` |
| AP: 6699-фрейм, `length`, AAD, nonce/tag | [TuyaOpen]+[APK] | `tuya_protocol.h/.c`; проверки `00006699`/`00009966` в `kqs.java` |
| AP: ключ TuyaOpen `MD5("OXLvslCvUxcTPLGO")`; в APK 7.11.6 — из `fixed_key.bmp` | [TuyaOpen]+[APK] частично | `ap_netcfg.c`; `o6t.java` → `setSecurityContent(fixed_key.bmp)`; в `libnetwork-android.so` @ `0x23fe40` вызов `read_keys_from_content("(Rdf+$9)}Y:x:_pJ", …)`, 3 ключа. Точное преобразование 3 ключей в AP-key не добито; живой сверки нет |
| AP: JSON `ssid/passwd/token/ccode/reg`, `0x14`/`0x1E`/`0x1D`, `reqType` | [APK]+[TuyaOpen] | `APConfigBeanUDP.java`, `ApTcpBean.java`, `kqs.java`, `ap_netcfg.c` |
| BLE 4.x: `sn/ack_sn/cmd/len/data/crc16` + AES-CBC, KEY11/12/14/15, subcmd `0x0001` | [TuyaOpen]+[реф] | `TuyaOpen-Core/iot-core/ble/ble_protocol.h`, `ble_mgr.c`, `ble_cryption.c`, `ble_channel.c`, `ble_netcfg.c`; в APK — `bqdpddb`, `IThingBleWifiFlow`, UUID-таблицы |
| BLE «CommRod» ECDH SECP-256 / `GattCode` | [APK] | `com/thingclips/sdk/bluetooth/bqdpddb.java`, `GattCode.java` |
| BLE KLV/`libBleLib.so` (`BLEJniLib`) | [APK/натив] | `libBleLib.so`, `BLEJniLib.java`; используется в OTA/`qqpppqd`/`TimeDpResponseBean`, не путать с GATT-провижинингом |
| Cloud API: имена/версии/поля `token.create`, `list.token`, `renewal`, `block`, `active`, `blu.active`, `auth.key.get`, `bind.status.get`, `register` | [APK] | `pqdqqbd.java`, `pdbbqdp.java`, `ppbbqbb.java`, `qbdqpqq.java`, `pqqpqpq.java`, `pqdqqbd.java`, `qpqddqd.java`; `ActiveTokenBean`/`ActiveQRTokenBean`/`ConfigDevResp`/`BLEActiveBean` |
| Cloud API: живой `token.create`/`active`/`list.token` | [не проверено] | нет аккаунта/хаба; логин/пароль не использовались |
| Mobile ATOP подпись 7.11.6 | [живой] | `thing.m.user.username.token.get` v2.0 HTTP 200 на dummy username, см. `analysis/tuya/live/2026-12-25-checks.md` (профиль подписи — локальный `analysis/tuya/signing-profile.md`) |
| EZ/AP/BLE на реальном IR-хабе | [не проверено] | нет своего хаба в pairing-режиме; `.219` не трогали (категория не подтверждена) |
| OpenAPI provisioning (`/v1.0/device/paring/token` и т.д.) | [реф] | открытая документация Tuya/Agentic-kit; живой вызов не делался |

---

## 8. Как встроить в «Пассатижи»

### 8.1 Рекомендуемая стратегия (сейчас)

1. **Сопряжение — вне приложения.** Пользователь добавляет хаб в Smart Life
   (EZ/AP/BLE — как поддерживает модель). Это единственный практичный вариант для
   GPL-приложения без встраивания ключей Tuya и без BLE-стека.
2. **Получение ключей — минимально необходимое:**
   - либо ручной ввод/импорт `ip`, `devId`, `localKey`, `version`, `productKey`
     (можно получить через OpenAPI или `tinytuya wizard` на ПК);
   - либо собственный backend/OpenAPI-клиент с Access ID/Secret **пользователя**
     (не SmartLife), который отдаёт приложению только `ip/devId/localKey/version`;
   - mobile ATOP с ключами SmartLife — только локальный исследовательский скрипт
     (`signing-profile.md`), **не** в APK.
3. **Runtime — локальный LAN-протокол** (3.3/3.4/3.5, DP 201/202) из
   `docs/protocol-tuya-ir.md`; к нему уже есть план классов `TuyaLanClient`,
   `TuyaFrameCodec`, `TuyaSessionKeys`, `TuyaIrCodec`, `TuyaIrHubEmitter`.
4. **Проверка и UX:** при вводе ключей — опциональный тест `handshake` (3.4/3.5) или
   ACK CONTROL 3.3; не требовать `DP_QUERY` (IR-хаб отвечает
   `json obj data unvalid` — это норма). Не логировать `localKey`/`token`/`secret`.

### 8.2 Если всё-таки реализовывать провижининг

| Путь | Сложность в чистой Java | Что нужно | Вердикт |
|---|---|---|---|
| **EZ / SmartLink** | средняя: ~150–250 строк (DatagramSocket, multicast, CRC8/CRC32, AES-CBC) | токен из OpenAPI/своего backend; `INTERNET`, `ACCESS_WIFI_STATE`, `CHANGE_WIFI_MULTICAST_STATE`, `MulticastLock`; 2.4-ГГц; 10-сек таймаут + `stop` | **единственный относительно реальный** путь, если очень нужно; но без токена бесполезен, токен всё равно из облака |
| **AP** | высокая: SoftAP join + TLS-PSK + GCM-фреймы + AP-key из `fixed_key.bmp` | нативный TLS-PSK (JSSE Android не умеет PSK) → +размер APK; `WifiNetworkSpecifier`/возврат в домашнюю сеть; pincode-PBKDF2 | не рекомендуется в текущем размере APK; оставить официальному приложению |
| **BLE (4.x / CommRod / KLV)** | очень высокая: GATT, фрагментация, AES-CBC, ECDH/ECDH-SECP256, варианты UUID/ключей, облачные `active`-схемы | реальный хаб для проверки каждого варианта; риск несовместимости с конкретной моделью | не делать; официальное приложение |
| **Облако/токены** | средняя для OpenAPI; высокая и хрупкая для mobile ATOP | OpenAPI Access ID/Secret пользователя (или backend); логин/MFA для mobile — только исследовательский скрипт | OpenAPI — да, если нужен UX «ввести логин → получить ключи»; mobile ATOP — нет |

Если когда-либо делать EZ в приложении:

- исходники/формат — по §3; ключ `a3c6794oiu876t54`, IV=0; не путать с discovery
  UDP 6666/6667;
- модель токена: `tokenGroup = region + token8 + secret`, получать с backend
  пользователя; **не** хранить `appSecret/appKey`/`chKey` SmartLife в APK;
- экран провижининга — только для своей сети 2.4 ГГц; проверять `WifiManager` и
  multicast lock; предупреждать, что EZ не работает через VLAN/изоляцию/5-ГГц;
- после EZ-рассылки — поллинг `thing.m.device.list.token` v5.0 на backend (или
  OpenAPI `paring/tokens/{token}`), пока не придёт `devId`; затем локальный тест
  хабом;
- не пытаться «угадать» BLE/AP-ключи для чужих устройств и не добавлять обход
  привязки.

### 8.3 Требования проекта, которые нельзя забыть

- **Gson-модели:** если появятся классы, сериализуемые Gson (например, ответы
  OpenAPI/токенов), каждый класс и каждое поле — `@Keep` + `@SerializedName("…")`;
  иначе R8 full mode ломает Gson на release (см. `AGENTS.md`). Для простых
  `IrSignal`/внутренних структур без Gson это не требуется.
- **Локализация:** любые новые строки UI — сразу в `values/` (русский),
  `values-en/`, `values-be/`, `values-uk/`; иначе `:app:validateTranslations`
  упадёт. Кириллические литералы в Java запрещены без baseline (он пустой).
- **Размер:** никаких AndroidX/AppCompat/Material/сторонних BLE/TLS-библиотек;
  ориентир APK ≤ 300 КБ. Нативный TLS-PSK/большой BLE-стек сразу ломает цель.
- **Чистая Java** (без Kotlin), minSdk 24, targetSdk как в проекте; GPL-3.0-or-later
  заголовки в новых файлах.
- **Секреты:** `localKey`, `secKey`, `token`, `secret`, `authKey`, `sid` не
  логировать/не коммитить; в отчётах и тестах — только фиктивные значения.
- **Тестовое железо:** свои устройства/аккаунт; `.21` — read-only; `.22` — только по
  явной команде; `.23/.24` — по правилам AGENTS; чужие Tuya-устройства (в т.ч.
  `.219`) не сопрягать и не сбрасывать.

---

## 9. Что нужно для живой проверки pairing

Без этого все «живые» пункты §7 остаются статикой:

1. **Свой Tuya IR-хаб** (не `.219` и не чужие устройства), переведённый в режим
   сопряжения по инструкции (обычно удержание кнопки/цикл питания).
2. **Сеть 2.4 ГГц** с известным `ssid/pwd`; телефон/ПК в том же L2-сегменте для
   passive-сниффа UDP 6667/30011/30012 (и, для AP, возможность подключиться к
   `SmartLife-XXXX`).
3. **Свой аккаунт Smart Life** (или OpenAPI-проект, привязанный к аккаунту) для
   получения `tokenGroup` и проверки `list.token`/`active`; при использовании
   mobile ATOP — только локальный исследовательский клиент, не APK.
4. **План проверок:**
   - EZ: перехватить UDP 30011/30012 (пассивно/на своём телефоне) и сверить
     последовательности длин/IP с §3 и тестовым вектором; проверить, что хаб
     появляется в `list.token` и получает `localKey`; затем LAN handshake/DP 201.
   - AP: перехватить UDP 6667 анонс `0x11`; расшифровать AP-key (сверить
     `MD5("OXLvslCvUxcTPLGO")` против ключа из `fixed_key.bmp`); выполнить TLS-PSK
     6668 и `0x14`; сравнить `reqType`/retcode.
   - BLE: nRF Connect / HCI snoop: UUID, adv, `FRM_QRY_DEV_INFO_REQ`/`PAIR_REQ`,
     subcmd `0x0001`; определить, какой из стеков (BLE 4.x, CommRod, KLV) у
     конкретного хаба.
5. **Ничего не менять на чужих/неизвестных устройствах**; на `.219` — только
   пассивный анализ уже увиденного discovery; после тестов вернуть своё устройство
   в исходное состояние.

---

## 10. Источники и локальные артефакты

**Основные документы проекта:**

- `docs/protocol-tuya-ir.md` — общий отчёт: LAN-протокол, DP 201/202, IR-API,
  архитектура интеграции, ограничения.
- `analysis/tuya/signing-profile.md` — профиль подписи mobile ATOP 7.11.6 (локально,
  не в git).
- `analysis/tuya/live/2026-12-25-checks.md` — живые сетевые проверки и разбор
  UDP 6667 `.219`.
- `analysis/tuya/pairing_vectors.py` — генератор тестовых векторов EZ (broadcast
  длины и multicast IP) — можно использовать как эталон при портировании.
- `analysis/tuya/disasm_smartlink_all.txt`, `disasm_multicast_body.txt`,
  `analysis/tuya/extracted/libThingSmartLink.so`, `libBleLib.so`,
  `libnetwork-android.so` — локальные артефакты дизассембла/библиотек (в git не
  входят).

**Исходники/APK (локально):**

- `D:\ATV-REMOTE-IR\apks\phone\com.tuya.smartlife\base.apk` (assets
  `fixed_key.bmp`, `t_s.bmp`).
- `D:\ATV-REMOTE-IR\decompiled\phone-com.tuya.smartlife\sources\` — декомпил 7.11.6
  (в т.ч. `o6t.java`, `ppqpqpd.java`, `kqs.java`, `lzs.java`,
  `ThingNetworkInterface.java`, `ThingNetworkApi.java`, `pqdqqbd.java`,
  `pdbbqdp.java`, `bqdpddb.java`, `BLEJniLib.java`, `ActiveTokenBean.java`).
- Отдельные классы, отсутствовавшие в общем декомпиле, дособраны jadx 1.5.6:
  `kqs`, `ThingActivatorScanDeviceManager`, `pqdqqbd`, `bdbpddb`/`bqdpddb`
  (см. временный каталог `C:\Users\User\AppData\Local\Temp\opencode\decomp`).

**Внешние ссылки:**

- TuyaOpen: `ap_netcfg.c`, `ap_pbkdf2.c` (ветка `tuya/TuyaOpen`, путь
  `src/system/netmgr/src/`); `TuyaOpen-Core`: `iot-core/protocol/tuya_protocol.c`,
  `iot-core/ble/ble_protocol.h`, `ble_mgr.c`, `ble_cryption.c`, `ble_channel.c`,
  `ble_netcfg.c`.
- TuyaOpen token format / OpenAPI provisioning:
  `https://agentic-kit.tuya.com/en/docs/tutorials/openapi-activate` (и зеркало
  `https://developer.tuya.com/...`), `https://developer.tuya.com/en/docs/cloud/5a3e590722?id=Kb03nje9njyhb`.
- `tuya-convert` (EZ «smartconfig»): `scripts/smartconfig/smartconfig.py`,
  `broadcast.py`, `multicast.py`, `crc.py`.
- `tinytuya` discussion #260 (формат 6699/3.5, ключ discovery), `tinytuya` `PROTOCOL.md`.
- `tuya-cloudcutter` / `rb9.nl` — старый AP-режим (UDP 6669/SDK ≤2.x) и контекст
  безопасности; не использовать для текущего пути 7.11.6.
- `ha-tuya-ble` / `tuya_ble_scale` — публичные реализации Tuya BLE 4.x
  (AES-CBC, KEY11/12/14/15, subcmd `BT_NETCFG`).
- `tuya-sign-hacking` (`read_keys.c`) и `tuya_mobile_crypto.py` — алгоритм
  извлечения ключей из BMP (`t_s.bmp`/подобные).
