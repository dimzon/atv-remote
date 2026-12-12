# Протокол Ugoos Remote (Kryonet) — «третий» протокол

Источник истины: декомпил клиента `UGOOS Remote 1.3_build-2331` (`com.ugoos.ugoos_tv_remote`,
analysis/ugoos/decompiled) и сервера `com.ugoos.ugoos_tv_remote_srv 1.2_build-854`
(analysis/ugoos/server_decompiled) — обе стороны, вне git. Проверки на живом боксе ещё не было.

## Транспорт

- Библиотека **Kryonet 2.x** (Kryo-сериализация) поверх TCP **54555** и UDP **54777**.
- TCP-кадр: `[длина: int32 BE][kryo-объект]` (KryoSerialization.getLengthLength()==4).
- UDP-датаграмма: kryo-объект без обёртки.
- **Запросы клиент шлёт по UDP**, ответы сервер шлёт по TCP (`connection.sendTCP`).

## Kryo-кодировки (проверены по декомпилу kryo 2.x)

Kryo сначала регистрирует 9 встроенных классов (Integer, String, Float, Boolean, Byte,
Character, Short, Long, Double → id 0..8, проверено в конструкторе Kryo обеих сборок),
поэтому реальные id (подтверждено живым сервером .22 и его APK build-857):
| id | класс | на проводе (varint id+2) |
|----|-------|------|
| 9 | FrameworkMessage.RegisterTCP | 0x0B |
| 10 | FrameworkMessage.RegisterUDP | 0x0C |
| 11 | FrameworkMessage.KeepAlive | 0x0D |
| 12 | FrameworkMessage.DiscoverHost | 0x0E |
| 13 | FrameworkMessage.Ping | 0x0F |
| 14 | SomeRequest | 0x10 |
| 15 | SomeResponse | 0x11 |
| 16 | PairingRequest | 0x12 |

Объект = `varint(id+2, plain)` + поля в порядке объявления:
- `SomeRequest {String text}` / `PairingRequest {String text}` — только строка.
- `SomeResponse {int responseType; String text}` — int **zigzag-varint**, затем строка.

Kryo 2.x строка (`Output.writeString`):
- null → `0x80`; пустая → `0x81`;
- ASCII 2..63 симв.: байты символов, у **последнего установлен 0x80** (терминатор);
- иначе: `writeUtf8Length(len+1)` (varint 6/13/20/27 бит по байтам) + UTF-8.
  Так длина ≤63 идёт одним байтом `len+1 | 0x80`; для hex-строк (≈344 симв.) — два байта.

int zigzag-varint: `(v>>31)^(v<<1)`, little-endian 7-бит группы.

## Соединение (Kryonet handshake) — проверено живым .22

1. TCP connect 54555 → **сервер САМ присылает** `RegisterTCP{connectionID}` (zigzag int).
   Клиент в TCP ничего не пишет: «pending»-соединение, на которое пришли TCP-байты,
   сервер закрывает (RST). Официальный клиент тоже молчит.
2. Клиент шлёт UDP на 54777 `RegisterUDP{connectionID}` (id 10 → varint 0x0C, zigzag id).
3. Сервер привязывает UDP-адрес к TCP-соединению и отвечает TCP `RegisterUDP` (`0C 00`).
4. TCP KeepAlive (id 11 → 0x0D) периодически, после UDP-регистрации — уже можно.

Ответ сервера на discovery (`DiscoverHost`, 0x0E) — пустая UDP-датаграмма,
адрес источника и есть ТВ.

## Discovery

- Клиент рассылает UDP-бродкаст на 54777 с kryo-объектом `DiscoverHost` (id 3 → 5).
- **Сервер отвечает пустой датаграммой** — клиенту достаточно адреса источника.
- После этого — TCP identity-запрос (ниже), чтобы узнать имя/серийник/порт.

## Идентификация (белый список IP не нужен)

Клиент → (UDP) `SomeRequest{text="server-identity"}` → сервер → (TCP)
`SomeResponse{responseType=0, text=MODEL+"\n"+IP+"\n"+54555+"\n"+serial}`.

## Сопряжение (RSA + код на ТВ)

Сервер при старте генерирует RSA-пару (2048?). Публичный ключ отдаётся клиенту:

1. Клиент → (UDP) `PairingRequest{text="begin_messaging"}`.
2. Сервер → (TCP) `SomeResponse{responseType=3, text=hex(reversed(RSA public key DER))}`.
   Клиент разворачивает строку и парсит X509EncodedKeySpec.
3. Клиент → (UDP) `PairingRequest{text=hex(RSA_encrypt(payload, serverPublic))}`:
   - без сохранённого ключа: `"start_auth"` (старые серверы) или `"start_auth b<build>"`;
   - с сохранённым: `"start_auth b<build> <authKey>"` (или `"start_auth <authKey>"`).
   Сервер дешифрует приватным ключом.
4. Если authKey известен серверу (`getAuthorizedKeys`) → `SomeResponse{2, hex(RSA_sign("SUCCESS_KEY"))}`,
   сервер запоминает IP клиента как authorizedIp (Authorization по IP!).
5. Если ключа нет → сервер показывает на ТВ 5-значный код (цифры, `AuthConnectionActivity`).
   Клиент → `PairingRequest{hex(RSA_encrypt("auth <код>"))}` →
   сервер генерирует authKey (16 символов из `0123456789ABCDEF`), запоминает, IP авторизует,
   отвечает `SomeResponse{2, hex(RSA_sign("SUCCESS <reversed(authKey)>"))}`.
   Клиент разворачивает → сохраняет authKey (16 ASCII-символов).
- **RSA — RAW (без паддинга!)**. Проверено живым .22: `Cipher "RSA"` на вендорской прошивке
  ведёт себя как NoPadding — расшифровка PKCS1-блока даёт мусор БЕЗ ошибки паддинга, поэтому
  клиент обязан шифровать raw: сообщение слева добивается нулями до длины модуля (256 байт),
  `RSA/ECB/NoPadding`. «Подпись» сервера — raw private op; клиент делает raw public-дешифровку
  и срезает ведущие нули.
  На ПК/PKCS1-провайдерах `Cipher "RSA"` (PKCS1) НЕсовместим с сервером — только NoPadding.

## Команды (после сопряжения)

Клиент → (UDP) `SomeRequest{text = hex(AES-128-CTR(cmd, key=authKey, iv=authKey))}`.
Нет ключа — сервер молчит. Сервер дешифрует; при `isConnectionAuthorized == false` (IP не тот) — молчит.
Ответы (если есть) — (TCP) `SomeResponse{type, hex(AES(текст))}`.

Команды (текст, пробелы):
- `check-connection` → `SomeResponse{4, "OK"}` (проверка ключа/авторизации)
- `kd <имя|код>` / `ku <имя|код>` — key down/up, Linux **uinput** коды:
  left=105, up=103, right=106, down=108, center=353, backspace=14, home=102, menu=139,
  apps=580, back=158; иначе — числом: `kd 116` (power).
- `kc <имя>` — короткий клик: enter, backspace, menu, home, apps, back, up/down/left/right/center,
  playpause, fastforward, rewind, forward_long, rewind_long, volume_up, volume_down.
- `m <dx> <dy>` — относительное движение мыши; `mc left|right|middle|longpress|up_left|down_left` — клики;
  `w <wheel>` — колесо.
- `touch down|move <pointerId> <x> <y>`, `touch up <pointerId>`.

Мышь на сервере — нативная uinput-мышь: Java пишет текстовые команды в
`NativeMethods.CMD(...)` (`move dx dy` — относительные REL_X/REL_Y,
`key click 272` — BTN_LEFT), а вендорская `.so` пишет их в `/dev/uinput`.
Курсор рисует сама система (PointerController видит настоящее kernel-устройство) —
оверлея в сервере нет, в отличие от CetusPlay (свой `CursorView`) и нашего
ADB-инжектора (свой оверлей, потому что инжектнутые события системный указатель
не показывает). Официальный клиент шлёт в `m` сырые пиксельные дельты тача;
наш клиент — доли экрана ×1000, по величине то же самое.
- `gp_dpad <button> <state>`, `gp_abs <x> <y>`, `gp_abs_r`, `gp_dpad x|y 0` — геймпад.
- `text <строка>` — ввод (сервер переключает свою IME), `vtext <строка>` — голосовой результат,
  `ok_search <запрос>` — глобальный поиск, `set_ugoos_keyboard 1` / `set_default_keyboard 1`.
- Прочее: `get_serial`, `video-apps-list` (→ SomeResponse{1, aes("label,pkg,act;…")}),
  `hw_monitor start|stat|stop`, `minicap start <WxH>` / `minicap stop` (трансляция экрана),
  `images_gallery start <url> <count>` / `exit`, `remote_video start <url> [pkg cls]` / `position N` /
  `backward|backward_long|forward|forward_long|play?|exit`, `apk_install <url> <count>`, `get_logs dummy`.
- ТВ → клиент также шлёт свои `SomeResponse` (например, 1 — список видео-приложений).

## Отличия/особенности

- Авторизация привязана к **IP** (authorizedIp), а не к идентификатору устройства:
  смена IP клиента требует повторного сопряжения (или сервер просто игнорирует).
- AES-128-CTR с ключом-строкой из 16 символов, ключ == IV, каждая команда шифруется отдельно (counter стартует с 0!).
- Подпись сервера = RSA private encrypt (не SHA-подпись, а «raw» RSA) — проверка через public decrypt.
- Discovery-ответ — пустой UDP-пакет.
- authKey хранится на клиенте по serial сервера (`AUTH_KEY_<serial>`).

## Статус

- [x] Провод восстановлен по обеим сторонам (клиент+сервер декомпилированы).
- [x] Живой .22: discovery (пустой UDP-ответ), register-хендшейк, identity:
  `Model-X3 
 192.168.1.22 
 54555 
 <serial>`.
- [x] Клиент Ugoos в core-protocol (UgoosKryo + RemoteTvUgoos), сквозной тест
  «сопряжение с кодом → check-connection → kd/ku» на фейковом сервере — зелёный.
- [x] Живое сопряжение (5-значный код на экране ТВ) и клавиши на .22:
  окно с кодом появилось (raw-RSA start_auth), SUCCESS → authKey сохранён,
  reconnect по ключу, check-connection → OK, DPAD RIGHT/LEFT двигают фокус
  лаунчера Google TV (проверено скриншотами).
- [x] Интеграция в приложение: UgoosProbe (IP/скан) → protocol=ugoos,
  fingerprint = "ugoos:" + serial; проверено на .23 → .22.
- [x] Попытка поднять сервер на .21 (не-Ugoos прошивка): Java-часть работает, но
  вендорский `libugoos_remote.so` падает в `JNI_OnLoad` (uinput) — не портируется;
  .21 возвращён в исходное состояние.
