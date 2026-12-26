# Запуск приложений и получение списка приложений — исследование всех протоколов

Дата: 25.12.2026. Область: все восемь сетевых протоколов, которые поддерживает «Пассатижи»:
**v1, v2, Ugoos, CetusPlay, Zank, ADB, DroidMote, tvQA** (3.7 и 3.10).

Цель: выяснить для каждого протокола, есть ли штатный способ:

1. **запустить внешнее приложение** (пакет/Activity/URL/Intent);
2. **получить список приложений** (установленных или launchable/leanback).

Метод: чтение текущего кода `core-protocol`, существующих `docs/protocol-*.md`, декомпилов
клиентов/серверов в `analysis/` и, где это безопасно (read-only), живые HTTP/TCP-проверки на
стендах `.21` и `.24`. Состояние «в нашем клиенте» — что реально реализовано в `RemoteTV` и
`RemoteTv*` на момент исследования, а не что умеет протокол.

## Сводная таблица

| Протокол | Запуск приложения | Список приложений | Механизм | В нашем клиенте |
|---|---:|---:|---|---|
| **v1** (Android TV Remote, 6466) | **Да** | **Нет** | `MT_INTENT` (type 16), payload — UTF-8 `Intent.toUri(...)` | Нет: только константа `MT_INTENT` в `PacketCodec` |
| **v2** (Android TV Remote, protobuf) | **Да** | **Нет** | `RemoteMessage` field 90 `RemoteAppLinkLaunchRequest`; нужен capability bit `APP_LINK` (512) | Нет: capability mask без 512, field 90 не отправляется |
| **Ugoos** (Kryonet) | **Частично** | **Частично** | `remote_video start <url> [DEFAULT\|pkg cls]`; `video-apps-list` — только видеоплееры | Нет |
| **CetusPlay UDP 12305** | **Нет** | **Нет** | В UDP-обработчике только клавиши/громкость/мышь/свайп/тап | Нет |
| CetusPlay HTTP 12104 (соседний канал) | Да | Да | `open`, `list`, `list_all`, `intent`, `youtube` — но это отдельный HTTP-сервер CetusPlay | Нет |
| **Zank** (UDP 1028 / TCP 1029) | **Да** | **Да** | UDP: `openApp <pkg>`, `openAppDelay`, `openLink <uri>`; TCP: `getAppList`, `getAppIcon`, `openLink`, `shell` | Нет: `ZankClient` умеет только discovery/keys/mouse |
| **ADB** (TCP 5555) | **Да** | **Да** | произвольный `shell:`-поток: `am start`, `monkey`, `pm list packages`, `cmd package ...` | Транспорт `AdbClient.shell()`/`openShell()` есть, публичных методов запуска/списка нет; `RemoteTvAdb` требует живой инжектор |
| **DroidMote** (TCP 2302) | **Нет** | **Нет** | Только uinput-ввод (`uke/dke/ke`, `x/y`, `t0`, кнопки мыши, колесо, геймпад) | Нет |
| **tvQA 3.7** (15000) | **Да** | **Нет** | `/intent?type=0&uri=<Intent URI>`; также `/adb?cmd=am start ...` | Нет: `TvqaClient` умеет keyevent/text/swipe/adb, `/intent` не обёрнут; `shell()` синхронный |
| **tvQA 3.10** (7878/15000) | **Да** | **Да** | legacy `/intent`; `GET /api/activities`; `/api/intents` + `/api/test-action`; `/adb` | Частично: `adb()`/`shell()` есть, `/intent` и `/api/activities` нет |

---

## 1. Android TV Remote v1

### Запуск приложения — есть

В протоколе v1 **есть** штатное сообщение `MT_INTENT` (тип **16**). Оно было в таблице
`docs/protocol-v1.md` (строка 79), но раньше не было описано и не реализовано в клиенте.

**Формат:**

```
[0x01][0x10][payloadLen:u16 BE][payload: UTF-8 bytes of Intent URI]
```

- payload — сырые байты строки, без внутреннего префикса длины;
- максимум **2048 байт** (`MAX_INTENT_LENGTH` в декомпиле оригинального клиента;
  `PacketEncoder.encodeIntent` бросает `Intent is too long`);
- подходит URI из `Intent.toUri(Intent.URI_INTENT_SCHEME)` вида
  `intent:#Intent;package=...;end`, а также URI, который понимает `Intent.parseUri(..., 1)`.

**Что делает сервер на ТВ** (декомпил `svc41`, Android TV Remote Service 4.1):

- `analysis/atvservice/work/svc41/sources/com/google/android/tv/remote/c/b/a.java:374`:
  ```java
  this.f3555a.a(Intent.parseUri(new String(bArr), 1));
  ```
- `analysis/atvservice/work/svc41/sources/com/google/android/tv/remote/service/ad.java:304`:
  ```java
  Log.i("RemoteService", "Intent %s", intent);
  intent.setFlags(268435456); // FLAG_ACTIVITY_NEW_TASK
  this.f3714a.startActivity(intent);
  ```
  при `ActivityNotFoundException` пишет `Failed to startActivity %s`.

**Эталон кодирования в стороннем клиенте** (`analysis/v2/amplez/decompiled/sources/com/google/android/tv/remote/PacketEncoder.java:132`):

```java
public byte[] encodeIntent(Intent intent) {
    byte[] bytes = intent.toUri(1).getBytes();
    if (bytes.length > 2048) throw new IllegalArgumentException("Intent is too long");
    PacketBuilder packetBuilder = new PacketBuilder((byte) 16);
    packetBuilder.put(bytes);
    return packetBuilder.build();
}
```

и `AbstractDeviceImpl.sendIntent(Intent)` (`.../support/remote/core/AbstractDeviceImpl.java:359`)
отправляет эти байты в канал. Это подтверждает формат: тип 16, UTF-8 байты URI, лимит 2048.

**Как это делает Konka TV** (приложение `com.allrcs.konkatv`, которое пользователь проверил
на `.22` — YouTube реально запустился):

- v1-коннектор `analysis/...` / временный декомпил: `s9/f.java`, `q() → ANDROID_V1`;
- список приложений в UI: `s9/e.java` (`KEYCODE_YOUTUBE` → `https://www.youtube.com/`,
  Netflix → `https://www.netflix.com/title.*`, Prime → `https://app.primevideo.com`, и т.д.);
- запуск: `s9/e.z(key)` находит `DeviceApp` по keyCode и вызывает `V(deviceApp.getPath())`;
- `s9/f.V(String str)`:
  ```java
  Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse(str));
  intent.putExtra("deeplink", "&source_type=1");
  intent.addFlags(32);
  ```
- `ac/z0.java` (case 17):
  ```java
  String uri = intent.toUri(4);
  byte[] bytes = uri.getBytes();
  if (bytes.length > 2048) return null;
  byteBuffer.put((byte) 1);
  byteBuffer.put((byte) 16);
  byteBuffer.putShort((short) 0); // затем размер = position - 4
  byteBuffer.put(bytes);
  fVar2.f0(bArr); // запись в TLS-сокет
  ```
- Для YouTube это фактически `ACTION_VIEW` на `https://www.youtube.com/` (Konka использует
  `toUri(4)` — `URI_ALLOW_UNSAFE`; для data-URI получается URL-строка), сервер парсит её
  через `Intent.parseUri(..., 1)` и запускает YouTube. Если нужен запуск по пакету/компоненту,
  надёжнее отправлять полноценный `intent:#Intent;...;end` (`toUri(1)`).

### Список приложений — нет

В таблице типов v1 (0..38) нет запроса «список установленных/launchable приложений».
Входящие сообщения не содержат списка пакетов:

- `SHOWIME` (5) содержит `packageName` только текущего поля ввода;
- `COMPLETION_INFO` (17) — подсказки IME, не приложения;
- `BUNDLE` (35), `CAPABILITIES` (36..38) — служебные, не список пакетов.

Итого: **v1 умеет запускать приложение (через Intent), но не умеет получать их список**.
Наш клиент сейчас не реализует ни `PacketCodec.intent(...)`, ни метод в `RemoteTvV1`.
Для реализации достаточно добавить `PacketCodec.intent(String uri)` (payload ≤ 2048)
и `RemoteTvV1.sendIntent(...)`; для YouTube можно повторить кодировку Konka либо
собирать `Intent` URI на стороне телефона.

---

## 2. Android TV Remote v2 (protobuf)

### Запуск приложения — есть

В v2 есть сообщение **`RemoteMessage.remoteAppLinkLaunchRequest`**:

- внешний `bzm` (`RemoteClientMessage`) — поле **90** (`bzmVar.b == 90`, см.
  `analysis/v2/official_service_v7/decompiled/sources/defpackage/bqt.java:37`);
- вложенный `RemoteAppLinkLaunchRequest` (класс `bze`):
  - поле **1** (`c`) — `String url` (обязательно; без него сервер отвечает
    `INVALID_ARGUMENT=8`: `Url is not explicitly set in an app link launch request`);
  - поле **2** (`d`) — `String package` (опционально);
  - поле **3** (`e`) — `bool playStoreRedirect` (если пакета нет и true — открыть Play Store
    `market://details?id=<pkg>&url=<url>`);
  - поле **4** (`f`) — `bool startPlayback` (при наличии добавляет
    `Intent.EXTRA_START_PLAYBACK`).

**Требование к возможностям:** сервер включает `AppLinkFeature` только если клиент запросил
бит **512** (`APP_LINK`) в `configure`. Иначе обработчик бросает `FEATURE_NOT_REQUESTED=5`
(`bqt.java:31-36`). В нашем `RemoteTvV2.capabilityMask()` сейчас бита 512 нет
(`CAP_PING|KEYBOARD|IME|VOICE|PTT_ASSISTANT|VOLUME = 1+2+4+8+16+64 = 95`).

**Поведение сервера** (`bqt.java:50-87`):

1. если `package` задан и `getLeanbackLaunchIntentForPackage(pkg) == null`:
   - при `e=true` открывает Play Store;
   - иначе ничего не запускает;
2. иначе строит `Intent(ACTION_VIEW, Uri.parse(url))`, при необходимости `.setPackage(pkg)`,
   добавляет `EXTRA_START_PLAYBACK`, вызывает `startActivity`.
   (хелпер `bqu.a(uri, package)` — `new Intent("android.intent.action.VIEW", uri)` с
   `setPackage`).

**Эталон клиента** — Konka v2 (`s9/g.java:90-99`):

```java
RemoteMessage.newBuilder()
    .setRemoteAppLinkLaunchRequest(
        RemoteAppLinkLaunchRequest.newBuilder().setAppLink(str).build())
    .build();
```

и отправка через `c0(..., false)`. У Konka `str` — тот же URL приложения
(`https://www.youtube.com/` и т.п.), т.е. на v2 это App Link, а не произвольный Intent URI.

### Список приложений — нет

В `RemoteMessage`/`RemoteServerMessage` v2 нет запроса списка пакетов. Сервер присылает
только:

- `RemoteAppInfo` внутри `RemoteImeKeyInject` (сообщение 20) — пакет/лейбл **текущего**
  приложения/поля ввода;
- `cam 20` (текущее приложение) и `cam 50` (служебное состояние).

Это не список. Клавиша `KEYCODE_ALL_APPS` (открыть экран всех приложений) может лишь
показать UI, но получить список пакетов по v2 нельзя.

**В нашем клиенте:** нужно добавить `CAP_APP_LINK = 512` в маску configure (и учитывать
`tvCapabilities`), метод `RemoteTV.launchAppLink(url, pkg, ...)`, сериализацию
`RemoteMessage{90: {1: url, ...}}`. Список приложений протоколом не даётся.

---

## 3. Ugoos (Kryonet)

### Список приложений — частично

Команда **`video-apps-list`** (UDP-запрос `SomeRequest`, ответ TCP `SomeResponse{1, text}`,
текст зашифрован AES-128-CTR):

- сервер: `analysis/ugoos/server_decompiled/sources/com/ugoos/ugoos_tv_remote/remote_control/DeviceController.java:255`;
- `makeApkListString()` (`DeviceController.java:608-628`):
  ```java
  Intent intent = new Intent("android.intent.action.VIEW");
  intent.setDataAndType(Uri.fromFile(new File("resolve.mp4")), "video/mp4");
  queryIntentActivities(intent, 131072);
  // label,pkg,activity;label,pkg,activity;...
  ```
  исключает `com.google.android.tv.frameworkpackagestubs` и приложения с label `none`.

Это **не все установленные приложения**, а только activity, обрабатывающие
`ACTION_VIEW` для `video/mp4` (локальные видеоплееры). Формат: `label,pkg,class;`.
Официальный клиент (`RemoteVideoActivity`) использует это только для выбора плеера.

### Запуск приложения — частично / ограниченно

- Команда **`remote_video start <url> [DEFAULT|<pkg> <class>]`**
  (`DeviceController.java:554-580`):
  - `DEFAULT` → запускает собственный `RemoteVideoActivity` Ugoos с `videoUrl`;
  - иначе создаёт `ComponentName(pkg, cls)`, `Intent(ACTION_VIEW)`, `setComponent`,
    `setDataAndType(uri, mimeByExtension)`, flags `1342341120`, `startActivity`.
  Это явный запуск выбранной activity с URL/файлом (задумано для видеоплееров);
  универсального «запустить произвольный пакет» или произвольного `Intent` в протоколе нет.
- Клавиша `apps` (`kd/ku apps`, Linux-код 580) открывает системный экран приложений
  (app drawer), но это не API запуска и не список.
- `kd/kc` и остальные команды — только uinput-ввод; `get_logs`, `minicap`, `apk_install`,
  `images_gallery` — отдельные сервисные фичи, не launch intent.

**В нашем клиенте:** `RemoteTvUgoos` умеет клавиши/мышь/текст/голос-поиск, но не
`video-apps-list` и не `remote_video`. Для добавления нужно расшифровать AES-ответ,
после чего список/запуск плеера реализуются довольно прямолинейно.

---

## 4. CetusPlay (UDP 12305) и соседний HTTP 12104

### UDP-протокол CetusPlay — ни запуска, ни списка

Сервер CetusPlay For TV 3.9.4.0 (`analysis/cetusplay/tv/sources/com/wukongtv/wkhelper/h/a.java`):

- UDP 12305, switch по `cmd` (`h/a.java:240-255`) обрабатывает только:
  `2081` (key), `2083` (volume), `2088/2089` (mouse/cursor), `2113` (swipe),
  `2114` (tap); `2086` — connect/hello (`h/b.java:42`), плюс discovery `2073`/`2080`.
- Ни `openApp`, ни `intent`, ни запроса списка пакетов среди UDP-команд нет.
- Команды **2099** и **2103** — это **не** список приложений, а push-уведомления сервера
  клиенту:
  - `2099` (`common.d`): информация об **одном** приложении — `appName, packageName,
    versionName, versionCode` (+ размеры строк);
  - `2103` (`common.a`): статистика хранилища — `version, available, total`.
  (В `docs/protocol-cetus.md` строка «2099 / 2103 память / список установленных приложений»
  неточна; корректное описание — выше.)

### HTTP-сервер CetusPlay 12104 — есть, но это отдельный канал

Внутри CetusPlay For TV есть встроенный **NanoHTTPD** (порт **12104**, bind всех интерфейсов;
`analysis/cetusplay/tv/sources/com/wukongtv/wkhelper/c/c.java:466-473, 525-526`),
обработчик — `com/wukongtv/wkhelper/c/b.java` (`b(Context)` → `d()` → `b()` стартует сервер;
см. `RemoteService.java:414`). В нём есть действия (`enum a`, `c/b.java:67-84`):

- `list` (`LISTLAUNCHABLE`) — массив JSON `{pkg, dir, label, version, version_code,
  installstate, size?}` по `ACTION_MAIN` + `CATEGORY_LAUNCHER` + `CATEGORY_LEANBACK_LAUNCHER`;
- `list_all` (`LISTALL`) — все установленные пакеты (`getInstalledPackages(0)`);
- `open?pkg=<package>` (`OPEN`) → `context.getPackageManager().getLaunchIntentForPackage(pkg)`,
  flags `268484608`, `startActivity` (`wkhelper/a/i.java:43-48`);
- `intent` (POST JSON с полем `i` — Intent URI, действия `START_ACTIVITY`/`SEND_BROADCAST`/
  `START_SERVICE`; `c/b.java:349-374, 787-805`);
- `youtube`, `push_apk`, `push_file`, `imeinput`, `screencap`, `clean`, `uninstall` и др.

Это **не тот UDP-протокол, который реализован в `CetusClient`**; наш клиент на 12104 не ходит.
Если нужно, CetusPlay можно расширить HTTP-клиентом к 12104 (plain HTTP, без auth), но это
новый канал и отдельная зависимость от версии CetusPlay TV.

**В нашем клиенте:** `CetusClient`/`RemoteTvCetus` поддерживают только UDP 12305
(клавиши, мышь, свайп/тап) — запуска/списка нет.

---

## 5. Zank Remote (UDP 1028 / TCP 1029)

Самый «готовый» протокол для обеих задач: всё в plaintext, без auth/шифрования.

### Запуск приложения — есть

UDP 1028 (`analysis/zank/out/sources/defpackage/bs.java`):

- `openApp <package>` (`bs.java:88-90`) → `s32.H(context, pkg)`
  (`s32.java:127-138`):
  ```java
  Intent i = pm.getLeanbackLaunchIntentForPackage(pkg);
  if (i != null) { context.startActivity(i); return; }
  i = pm.getLaunchIntentForPackage(pkg);
  if (i != null) context.startActivity(i);
  ```
- `openAppDelay <package>` (`bs.java:141-143`) — то же через 3 с;
- `openLink <uri>` (`bs.java:148-154`) → `startActivity(new Intent(ACTION_VIEW,
  Uri.parse(uri)).setFlags(FLAG_ACTIVITY_NEW_TASK))`.

TCP 1029 (`pb0.java:630-646`, `h4.java` — варианты приёмника):
- `openLink` + Java `writeUTF(uri)` — `ACTION_VIEW` URI (можно открыть YouTube по
  `https://www.youtube.com/`);
- `shell <cmd>` — выполнение shell-команды с возвратом stdout (`writeUTF`).

### Список приложений — есть

TCP 1029, `writeUTF("getAppList")` (`pb0.java:598-620`, `216-238`; `h4.java:438-458`):

```java
Intent i = new Intent(ACTION_MAIN, null);
i.addCategory(CATEGORY_LAUNCHER);
queryIntentActivities(i, 0) → label + "\n" + packageName + "\n"
Intent i2 = new Intent(ACTION_MAIN, null);
i2.addCategory(CATEGORY_LEANBACK_LAUNCHER);
queryIntentActivities(i2, 0) → label + "\n" + packageName + "\n"
dataOutputStream.writeUTF(result);
```

- Ответ — Java `writeUTF`-строка, пары `label\npackage\n` (могут дублироваться между
  LAUNCHER и LEANBACK_LAUNCHER).
- `getAppIcon` + `writeUTF(package)` → PNG-байты иконки (`pb0.java:644-690`).
- Живая read-only проверка на `.21:1029` (25.12.2026): `getAppList` вернул 354 строки =
  **177 пар** `label\npackage` (Галерея, Настройки, SmartTube beta, YouTube Music, ...;
  ответ — 6000 байт).

**В нашем клиенте:** `ZankClient` умеет `discover()` (TCP), UDP `command/keycode/move/click`;
методов `openApp`/`getAppList` и TCP-клиента для списка пока нет. По сложности это самый
простой протокол для добавления обеих функций.

---

## 6. ADB (сетевой, TCP 5555)

### Запуск и список — да, через произвольный shell

ADB — не «пульт-протокол», а shell-транспорт: возможности ограничены только правами
`shell`-UID на боксе.

**В `AdbClient` уже есть:**

- `String shell(String command)` (`AdbClient.java:158-186`) — открывает `shell:<command>`
  и **возвращает stdout** до `CLSE` (таймаут 5 с);
- `ShellSession openShell(String service)` (`AdbClient.java:343+`) — интерактивный поток;
- демux нескольких стримов по local-id (см. `onPacket`/`streams`), т.е. transport
  поддерживает отдельные команды.

**Примеры команд:**

Список:
- `pm list packages -3` — сторонние пакеты (или `pm list packages` — все);
- `cmd package query-activities --brief -a android.intent.action.MAIN -c
  android.intent.category.LEANBACK_LAUNCHER` (на новых Android; на Android 9, если
  `cmd package` не поддерживает `query-activities`, — `pm list packages` +
  `cmd package resolve-activity --brief -a ... -c ... -p <pkg>` или `dumpsys package`);
- `pm list packages -3` + для каждого `monkey -p <pkg> ...` (проверка запускаемости).

Запуск:
- `monkey -p com.google.android.youtube.tv -c android.intent.category.LEANBACK_LAUNCHER 1`;
- `am start -a android.intent.action.VIEW -d 'https://www.youtube.com/'`;
- `am start -n <package>/<activity>` (в т.ч. неэкспортированная activity — у shell есть
  права повыше обычного приложения).

**Ограничения и текущее состояние:**

- Протокол ADB сам по себе даёт и запуск, и список, пока adbd принимает shell. Наш
  `AdbClient.shell()` уже готов; нужно лишь добавить публичные методы/UI.
- `RemoteTvAdb.openLink()` **требует живой инжектор** (иначе `linkLost`): инжектор
  стартует через `connection.shell(...)` и держит долгоживущий `injectorShell`. При
  добавлении shell-команд в `RemoteTvAdb` нужно не конфликтовать с этим потоком
  (отдельный `OPEN shell:...` и проверка demux; либо выполнять команды до/вместо инжектора
  как отдельный режим). В `AdbClient` есть предупреждение: `shell(String)` и
  `openShell`-читатель входа не должны одновременно владеть одним connection.
- Android 11+ с TLS-adb (`STLS`) поддерживается: `AdbClient.connectAuto` выбирает classic/TLS,
  сопряжение — `AdbTlsPairing` (SPAKE2 + TLS 1.3, 6-значный код). На Android 9 (`.21/.24`)
  работает classic-путь. Живой прогон TLS-ADB — Infinix X6855 (Android 16).
- Инжектор уже проверен живьём на `.24` (мышь/кириллица/удержание); shell-команды
  `pm list`/`am start` на `.21/.24` доступны обычному adb (`adb shell`), но в нашем
  клиенте отдельным тестом не закреплены.

---

## 7. DroidMote (TCP 2302)

**Запуск — нет, список — нет.**

Протокол DroidMote — только текстовые команды ввода в нативный демон `dmshelper`
(подробно `docs/protocol-droidmote.md`):

- `uke<code>`/`dke<code>`/`ke<code>` — Linux input-event-codes (клавиши uinput);
- `x<dx>y<dy>` — относительная мышь, `x0y0`+`uke272`/`dke272` — клик, `r0/r1` — колесо;
- `t0x<x>y<y>` — touch-устройство;
- `a<x>b<y>`/`c<x>d<y>` — стики геймпада.

В декомпиле DroidMote Server/Client (`analysis/droidmote/server_out`,
`.../client_out`) нет обработки Intent/пакетов/списка приложений; Java-часть сервера —
только ланчер, вся работа в native `dmshelper`. Получить список пакетов нельзя; запустить
приложение можно только эмуляцией клавиш (например, открыть app drawer и навигировать
D-pad), но это не штатный launch API. В нашем `RemoteTvDroidMote` реализованы только
клавиши/мышь/текст US-раскладкой — добавлять нечего.

---

## 8. tvQuickActions (tvQA) — 3.7 и 3.10

### 8.1. tvQA 3.7 (демон 15000)

**Запуск приложения — есть, двумя путями.**

#### `/intent?type=<t>&uri=<encoded Intent URI>`

Источник параметров — клиентский код самого tvQA 3.7:
`analysis/tvquickactions/jadx-out/sources/J0/t.java:350-374`:

```java
Intent uri = Intent.parseUri(hVar.k(), 0);              // hVar.k() — uri из БД
...
String strI = ... "intent?type=" ... "&uri=" ...
Uri.encode(hVar.k())
l("http://" + host + ":" + port + "/" + strI + strEncode);
```

- `uri` — строка в формате `Intent.parseUri(..., 0)` (например,
  `intent:#Intent;component=dev.atvremote.inputlog/dev.atvremote.inputlog.FocusBoardActivity;end`);
- `type` — ordinal `X2.Y` (`X2/Y.java:9-25`):
  - `0` = `ACTIVITY` → `context.startActivity(uri)` (если `flags == 0`, добавляет
    `FLAG_ACTIVITY_NEW_TASK`);
  - `1` = `BROADCAST_RECEIVER` → `sendBroadcast(uri)`;
  - `2` = `SERVICE` → `startService(uri)`;
  - `3` — ветка для `non_exported=true` activity (используется при отправке на удалённое
    устройство; см. `(hVar.g() == ACTIVITY && hVar.d()) ? 3 : ordinal`, там же).
- HTTP GET, без авторизации, порт 15000.

**Живая проверка на `.21:15000` (25.12.2026, read-only по эффекту):**

```
GET /intent?type=0&uri=intent%3A%23Intent%3Bcomponent%3Ddev.atvremote.inputlog%2Fdev.atvremote.inputlog.FocusBoardActivity%3Bend
→ 200 "Intent processed successfully"
```
(на переднем плане осталась та же `FocusBoardActivity`; это подтверждает, что `/intent`
на 3.7 есть и обрабатывается; `GET /intent` без параметров → `400 Invalid URI or type`).

#### `/adb?cmd=<urlencoded shell>`

- выполняется от **shell-UID** (демон `app_process`, подмена `appInfo` на
  `com.android.shell`), поэтому `am start -a android.intent.action.VIEW -d ...` или
  `am start -n pkg/activity` запускает приложения;
- **в 3.7 stdout НЕ возвращается** — ответ только `200 Command executed successfully`
  (проверено `GET /adb?cmd=echo+hello_from_shell` ранее; см. `docs/protocol-tvqa.md`);
- следовательно, `/adb` в 3.7 годится для запуска/побочных действий, но не для
  чтения результата.

**Список приложений — нет (в 3.7):**

- `/adb?cmd=pm list packages` выполнит команду, но stdout в 3.7 потерян;
- отдельного endpoint списка приложений в 3.7 нет; `/classes` на `.21` вернул
  `404 Invalid endpoint`; REST `/api/activities` и `/api/*` — уже 3.10;
- сырой TCP-пульт 3.7 (19010) содержит только KeyEvent (`0` + key=value) и
  MotionEvent (`1`/`2`); запуск по package там отсутствует (вопреки встречающейся
  формулировке про «`0`+packageName» — в декомпиле `A3/f.java`, `A3/d.java`, `A3/e.java`
  `0` — это префикс KeyEvent-запроса).

**В нашем клиенте:** `TvqaClient` уже имеет `adb(cmd)` и `RemoteTvTvqa.shell()`
(синхронный, диагностический), а также keyevent/text/swipe/mouse/task. `/intent` не
обёрнут; для запуска достаточно добавить `intent(type, uri)` → `GET /intent?type=&uri=...`
(кодировать `uri` через `URLEncoder` UTF-8) и `RemoteTV.launchIntent`/UI.

### 8.2. tvQA 3.10 (HTTP API 7878/15000)

С 25.12.2026 в проекте добавлена поддержка 3.10 (`59f6bdf`): `TvqaClient.API_PORT=7878`,
пробы 7878/15000, `/adb` с `%20`. Возможности для приложений:

- **Список приложений — есть:** `GET /api/activities` возвращает JSON-массив
  `[{"packageName": "...", "title": "..."}, ...]` (запускаемые activity/приложения),
  также `GET /api/activities/<pkg>/classes`, `GET /api/activities/icon/<...>`,
  `/api/icons/...` (`U3/C0570s2.java` router, строки ~1414-1439).
  Живая read-only проверка `.24:15000/api/activities` (25.12.2026): 200, JSON-массив
  (`1.1.1.1`, `APKPure`, `ATV Smart YouTube TV Bridge`, `ATV Поиск`, ...).
- **Запуск — есть:**
  - legacy `GET /intent?type=0&uri=...` (путь в списке legacy-роутов 3.10, строка 1510;
    семантика та же — `Intent.parseUri` и `startActivity`; параметры подтверждены по
    клиенту 3.7);
  - `GET /adb?cmd=<cmd>` **возвращает stdout** в 3.10 (пробел — только `%20`, `+` не
    декодируется!), значит `am start`/`monkey` и `pm list packages` работают с чтением
    результата;
  - REST `/api/intents` (CRUD сохранённых intent-действий) + `POST /api/test-action`
    `{section: uid}` — запуск сохранённого действия; `/api/test-mapping`;
  - `/api/adb-commands`, `/api/shortcuts`, `/api/tap-screens` и т.д.
- `/api/app-info` → `{"packageName":"dev.vodik7.tvquickactions.direct","versionName":"3.10.0"}`.

В нашем клиенте пока нет `/api/activities`, `/api/intents`, `/api/test-action` и обёртки
`/intent`; `/adb` уже есть, но в `docs/protocol-tvqa.md` и коде он числится
диагностическим. Для 3.10 список приложений через `/api/activities` — самый простой путь.

---

## Итоговые выводы и приоритеты реализации

### Что вообще возможно

| Возможность | Протоколы |
|---|---|
| **Запуск приложения** (пакет/URL/Intent) | v1, v2, ADB, Zank, tvQA (3.7/3.10), частично Ugoos (только видеоплеер/компонент), Cetus HTTP 12104 |
| **Список приложений** | ADB, Zank (`getAppList`), tvQA 3.10 (`/api/activities`), Cetus HTTP 12104 (`list`/`list_all`), частично Ugoos (`video-apps-list` — только видео) |
| **Ни запуска, ни списка** | DroidMote, Cetus UDP 12305 |
| **Только запуск, без списка** | v1, v2, tvQA 3.7 |

### Порядок по соотношению «польза / трудозатраты»

1. **Zank** (просто, plaintext, уже есть живой `.21`):
   - UDP `openApp <pkg>`, `openAppDelay`, `openLink <uri>`;
   - TCP `getAppList` (пары `label\npackage`, учитывать дубли LAUNCHER/LEANBACK),
     `getAppIcon`, `openLink`, `shell`.
   - В `ZankClient` добавить TCP-метод для `getAppList` (отдельный сокет) и UDP-методы
     `openApp/openLink`; в `RemoteTvZank` — методы/UI.
2. **ADB** (уже есть `AdbClient.shell()`, максимум покрытия):
   - `listLaunchableApps()` — `pm list packages` + `cmd package resolve-activity`/`query-activities`;
   - `launchApp(pkg)` — `monkey -p pkg -c android.intent.category.LEANBACK_LAUNCHER 1`;
   - `openUrl(url)` — `am start -a android.intent.action.VIEW -d ...`;
   - нужна аккуратная работа с concurrent shell при живом инжекторе; лимит Android 11+ STLS
  снят (TLS-ADB поддержан в `AdbClient.connectAuto` + `tlsadb/`).
3. **tvQA** (уже есть `TvqaClient`):
   - `/intent?type=0&uri=<encoded Intent URI>` — работает и в 3.7, и в 3.10;
   - в 3.10 — `GET /api/activities` для списка (JSON), плюс `/api/test-action` для
     сохранённых intent-действий; `/adb` с stdout.
   - В 3.7 список через протокол недоступен; можно только запускать.
4. **v1**:
   - `PacketCodec.intent(String uri)` (type 16, ≤2048 байт) + `RemoteTvV1`;
   - запуск произвольного `intent:#Intent;...;end` или URL (`https://www.youtube.com/`);
   - список протоколом не предусмотрен.
5. **v2**:
   - добавить `CAP_APP_LINK = 512` в configure;
   - `RemoteMessage{90: RemoteAppLinkLaunchRequest{1:url, 2:package?, 3:playStoreRedirect?, 4:startPlayback?}}`;
   - список протоколом не предусмотрен.
6. **Ugoos**:
   - `video-apps-list` (AES-ответ, только видеоплееры) и `remote_video start ...`;
   - полноценного списка всех приложений и универсального запуска нет.
7. **CetusPlay**:
   - через UDP 12305 — невозможно;
   - при необходимости — отдельный HTTP-клиент на 12104 (`list`, `list_all`, `open`,
     `intent`), но это другой канал/зависимость от версии CetusPlay TV.
8. **DroidMote** — невозможно без дополнительного приложения/ADB на ТВ; только
   навигация клавишами.

### Важные оговорки

- «Список приложений» в разных протоколах означает разное: Zank/ADB/Cetus `list` —
  launchable LAUNCHER/LEANBACK; Ugoos — только обработчики `video/mp4`; tvQA 3.10
  `/api/activities` — activity/приложения по данным tvQA.
- Запуск через Intent/URL зависит от установленных на ТВ обработчиков (YouTube TV,
  leanback-launcher) и от того, экспортирована ли activity; v1/v2/ADB shell обычно
  справляются, DroidMote — нет.
- Для tvQA 3.7 `/intent` и `/adb` не имеют аутентификации; это штатная особенность
  tvQA, не наша рекомендация открывать порт в недоверенную сеть.
- 3.10 — бета (по исходной договорённости вне основного scope), но в текущем коде
  поддержана; её `/api/*` описаны отдельно, чтобы не путать с 3.7.

## Источники (локальные, вне git — `analysis/`)

- v1: `docs/protocol-v1.md`; `analysis/atvservice/work/svc41/sources/com/google/android/tv/remote/c/b/a.java:374`,
  `.../service/ad.java:304`; `analysis/v2/amplez/decompiled/sources/com/google/android/tv/remote/PacketEncoder.java:132`,
  `.../support/remote/core/AbstractDeviceImpl.java:359`; декомпил Konka `ac/z0.java`, `s9/e.java`, `s9/f.java`.
- v2: `docs/protocol-v2.md`; `analysis/v2/official_service_v7/decompiled/sources/defpackage/{bqt,bze,bzm,bqu}.java`;
  Konka `s9/g.java`; `core-protocol/.../RemoteTvV2.java` (capability mask).
- Ugoos: `docs/protocol-ugoos.md`; `analysis/ugoos/server_decompiled/sources/com/ugoos/ugoos_tv_remote/remote_control/DeviceController.java`
  (`video-apps-list` 255, `remote_video` 554-580, `makeApkListString` 608-628).
- CetusPlay: `docs/protocol-cetus.md`; `analysis/cetusplay/tv/sources/com/wukongtv/wkhelper/h/a.java:240-255`,
  `.../wkhelper/c/b.java` (HTTP enum/обработчики), `.../wkhelper/c/c.java:466-473` (порт 12104),
  `.../wkhelper/a/i.java:43-48` (`open`).
- Zank: `docs/protocol-zank.md`; `analysis/zank/out/sources/defpackage/bs.java` (`openApp/openLink`),
  `s32.java:127-138`, `pb0.java:598-646` (`getAppList/getAppIcon/openLink/shell`); живой `getAppList`
  на `.21:1029` — 25.12.2026.
- ADB: `docs/protocol-adb.md`; `core-protocol/.../AdbClient.java:158-186, 343+;
  .../RemoteTvAdb.java`.
- DroidMote: `docs/protocol-droidmote.md`; `analysis/droidmote/...`; `core-protocol/.../RemoteTvDroidMote.java`.
- tvQA: `docs/protocol-tvqa.md`; `analysis/tvquickactions/jadx-out/sources/J0/t.java:350-374`,
  `A3/f.java`, `A3/d.java`, `A3/e.java`, `X2/Y.java`; живой `GET /intent` на `.21:15000` 25.12.2026;
  `analysis/tvquickactions/jadx-out-direct/sources/U3/C0570s2.java` (`/api/activities`, `/intent`,
  legacy routes); живой `GET /api/activities` на `.24:15000` 25.12.2026.
