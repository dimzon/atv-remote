# Протокол Zank Remote (UDP 1028 / TCP 1029)

Спецификация восстановлена из `Zank_Remote_21.0.7_pro.apk` (`zank.remote`, versionCode 153)
декомпиляцией jadx и живой проверкой на боксе `192.168.1.21` с включённым приёмником Zank.

**Модель:** отдельного server.apk нет — на ТВ ставится тот же Zank Remote и переводится в режим
приёма (`AndroidTV` + `ControlServiceATV`/`AccessService`). Для инъекции ввода приёмнику нужны
accessibility/overlay/ADB-права; сам протокол прав не даёт.

## 1. Discovery

- mDNS/NSD: `_zank-remote._tcp`, порт **1029**.
- UDP: команда `getName`, отправленная на `<ip>:1028`; приёмник отвечает `Brand Model`
  на адрес/порт отправителя (`Model Model-X3` на тестовом боксе).
- На практике UDP-ответ иногда теряется из-за гонки в потоках приёмника (в логе —
  `Long monitor contention ... DatagramSocket.receive`); поэтому клиент делает discovery
  по TCP/1029 через Java `writeUTF("getName")` → `readUTF()`. Это надёжно.

## 2. Команды

UDP/1028 — plaintext UTF-8, команды разделены пробелами, без длины и без ответа:

| Команда | Назначение |
|---|---|
| `dpadUp` / `dpadDown` / `dpadLeft` / `dpadRight` / `dpadCenter` | D-pad, полное нажатие |
| `home`, `back`, `recent`, `pressMenu` | системные клавиши |
| `keycode KEYCODE_*` | клавиша по имени Android (например `KEYCODE_ENTER`) |
| `volumeUp` / `volumeDown` / `volumeMute` | громкость |
| `mediaPlayPause` / `mediaNext` / `mediaPrevious` / `mediaStop` | медиа |
| `fastForward` / `fastRewind` | перемотка |
| `channelUp` / `channelDown` | каналы |
| `move <dx> <dy>` | относительное движение курсора (мышиный режим) |
| `click` / `longClick` | клик мышью |
| `swipe <x1> <y1> <x2> <y2> <ms>` | свайп в процентах экрана |
| `pressEnter <text>` | вставить текст и нажать Enter |
| `voiceSearch <text>` | открыть Google Search с текстом (распознаёт телефон) |

Механика мыши на сервере: собственный оверлей-курсор (`R.layout.mouse`, окно
25×40 типа 2038 — приложению выдан SYSTEM_ALERT_WINDOW при сетапе). `move dx dy` —
относительные пиксели: позиция копится в `LayoutParams.x/y` (`clamp` по экрану),
курсор — картинка приложения, не системный указатель. `click` — инжект тапа по точке
курсора: через plugin-биндр (`IInputManager`, touchscreen MotionEvent DOWN/UP),
без него — accessibility `dispatchGesture`. Наш клиент шлёт доли экрана ×1000;
официальный — пиксельные дельты тача, порядок величин тот же.

TCP/1029 — Java modified-UTF (`DataOutputStream.writeUTF`): служебные команды (`getName`,
`getAppList`, файлы, `shell <cmd>`). Привилегированные `shell`/`adbPair` в клиенте не используем.

Сопряжения, токена и шифрования нет: любой хост в LAN может отправлять команды.

## 3. Ограничения

- Числовая форма `keyevent <code> <action>` на живом боксе не сработала (в отличие от `dpad*`);
  для клавиш используем `keycode KEYCODE_*`.
- Голосового PCM-канала нет: микрофон слушает телефон, на ТВ уходит только распознанный текст
  (`voiceSearch`). Поэтому в «Пассатижах» у Zank кнопка микрофона скрыта.
- Состояние приёма: accessibility-режим (`setting.mode=1`) или ADB/plugin-режим (Shizuku).
