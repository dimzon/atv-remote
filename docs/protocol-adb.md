# Протокол ADB (сетевой, TCP 5555) — шестой протокол

Управление боксом по сетевому ADB: клавиши через `input keyevent`, текст через
`input text`. Не требует сервисов Android TV Remote — работает везде, где включена
«Отладка по сети». Реализация: `core-protocol/.../AdbClient.java` (транспорт и
авторизация) + `RemoteTvAdb.java` (протокол для `RemoteTV`).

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
| STLS | 0x534c5453 | переход на TLS-adb (Android 11+) — не поддерживаем |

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

## Команды

Каждая команда — отдельный сервис `shell:<cmd>` (OPEN → OKAY → WRTE… → CLSE):

- Клавиши: `input keyevent <код Android>` — одно полное нажатие на ТВ
  (`RemoteTvAdb` шлёт только на ACTION_DOWN: UP дал бы второе нажатие).
- Текст: `input text '<строка>'` — только ASCII/латиница (`%s` = пробел);
  кириллицу `input` не умеет (виртуальная KeyCharacterMap — US-раскладка).
- Enter: `input keyevent 66`; backspace: `input keyevent 67`.

## Ограничения

- Голоса нет (PCM-канала в ADB нет).
- Жестов/motion нет — трекпад на телефоне превращается в клавиши (`supportsTouchpad=false`).
- Текст — только латиница.
- Android 11+ с включённым TLS-adb ответит `STLS` — мы честно сообщаем ошибку.
- Скорость: каждое нажатие — `input`-процесс на боксе (~100–300 мс).

## Живая проверка

`.21` (X3, Android 9), `./gradlew :core-protocol:livePair --args="--host 192.168.1.21
--port 5555 --protocol adb --no-pair --key 22"`: CNXN → подпись токена → публичный
ключ → диалог на ТВ → `CONNECTED` (9 000 мс с момента старта, включая подтверждение),
`input keyevent 22` отправлен. Для постоянного доступа ключ подтверждается один раз.
