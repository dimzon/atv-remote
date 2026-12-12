# Методика испытаний: задержки ввода (input latency) и generic smoke-контроль

Замеры делаются на живых боксах стенда (`.23`/`.24`, X3/Android 9) связкой:
**InputLog на боксе** (приёмная сторона, лог с метками времени) + **PC-харнесс**
(отправитель по ADB с известными моментами генерации). Плюс JVM-тесты в
`core-protocol` — диспетч и провод без железа.

## InputLog (`tools/inputlog/`)

Приложение `dev.atvremote.inputlog`: AccessibilityService + фокусная Activity,
пишут клавиши в `filesDir/inputlog.txt`:

```
KEY seq=1 src=act uptime=8168538595 wall=1797035558492 eventTime=8168538586 action=0 key=22 repeat=0 source=257 device=-1
```

- `src=act` — Activity в фокусе (`dispatchKeyEvent`), `src=svc` — AccessibilityService.
  На прошивке Ugoos X3/Android 9 инжекты `input keyevent` до `onKeyEvent` сервиса
  НЕ доходят (проверено; аппаратный пульт бокса туда попадать должен) — для замеров
  через ADB Activity обязана быть на переднем плане: харнесс делает `am start`.
- `uptime` — монотонные часы (`SystemClock.uptimeMillis`), главная шкала замеров.
  `wall` на боксе может шагать (NTP-коррекции на сотни секунд!) — по wall интервалы не считать.
- DOWN и UP логируются оба; исполнением считается DOWN (`action=0`).
- Ключи не перехватываются (`return false` / `super`).

Сборка и деплой:

```
gradlew -p tools/inputlog :app:assembleDebug
adb -s <box>:5555 install -r tools/inputlog/app/build/outputs/apk/debug/app-debug.apk
adb -s <box>:5555 shell settings put secure enabled_accessibility_services dev.atvremote.inputlog/dev.atvremote.inputlog.KeyLogService
adb -s <box>:5555 shell settings put secure accessibility_enabled 1
adb -s <box>:5555 shell run-as dev.atvremote.inputlog cat files/inputlog.txt
```

## Харнесс (`tools/inputlog/harness.py`)

Транспорт по умолчанию — `exe` (через adb.exe: он авторизован серверным ключом;
собственный wire-клиент с ключом `~/.android/adbkey` на ряде боксов упирается в диалог
«Отладка по USB» — adbd не принимает ключ с диска, пока пользователь не подтвердит на ТВ).
Режим `--transport wire` — свой ADB-wire (CNXN/AUTH), работает после подтверждения ключа.

Сценарии:

- `execrate` — burst из 30 строк в постоянный shell; темп исполнения бокса по uptime-интервалам приёма.
- `hold --mode once|persistent --rate 30 --hold 3` — генерация как удержание аппаратной
  кнопки (~30/с, 3 с), воркер шлёт: `once` — отдельный shell на клавишу (как было в приложении),
  `persistent` — строки в один shell. Метрики: темп провода, темп приёма, лаг
  генерация→приём (первый/медиана/последний), дрэйн после отпускания.

Обязательные приёмы (выучены граблями):

- **Baseline-settle вместо очистки лога**: перед сценарием ждём, пока лог перестанет
  расти (остатки прошлых сценариев доисполнятся), и считаем только строки после базы.
  Очистка `run-as sh -c ': > file'` через adb shell ломается о кавычки.
- **Постоянный shell не закрывать до конца дрэйна**: EOF по stdin выбрасывает
  необработанный буфер shell — строки теряются молча.
- Сдвиг часов PC↔бокс меряется по `/proc/uptime` (монотонно), не по wall.

### Эталонные цифры (.24, 2026-12-12, key=DPAD_RIGHT)

| Замер | Значение |
|---|---|
| Чистое исполнение `input keyevent` на боксе (цикл в shell) | 776 мс/клавишу (VOLUME_UP — 957 мс) |
| `hold --mode once` (3 с @ 30/с = 90 клавиш) | провод 1.2/с, лаг 0.77 с → 75 с, дрэйн после отпускания **75.1 с** |
| `hold --mode persistent` | провод 30/с, приём 1.3/с, дрэйн **65.4 с** |

Вывод: узкое место — не транспорт, а spawn процесса `input` на боксе (~0.8 с/клавиша).
Любой режим, который шлёт повторы удержания быстрее ~1.3/с без отмены, даёт очередь
и «кнопка едет сама» минутами при длинном удержании.

## Фикс в приложении (v54+)

Автоповтор как у настоящего пульта живёт в ядре (`RemoteTV`):

- `pressKey(RemoteKey)` — DOWN, `releaseKey(RemoteKey|int)` — UP + отмена повторов.
- `pressAndHold(...)` — DOWN сразу, повторы цепочкой: очередной только после завершения
  предыдущего `sendKey`. У медленных протоколов темп сам равен скорости исполнения,
  очередь не растёт; release отменяет запланированный повтор — хвост ≤ одно летящее нажатие.
- UI: кнопки (keyButton, медиа-блок, D-pad) — hold через касание; аппаратная громкость
  телефона — `pressAndHold` по первому DOWN (`repeatCount=0`), телефонный репит игнорируется.
- Остаточный лаг одного нажатия на ADB неустраним без смены механизма инъекции
  (app_process-инжектор / sendevent) — это отдельная задача; семантика удержания
  при этом честная на любом темпе исполнения.

## Generic JVM smoke (`RemoteTvGenericSmokeTest`)

`./gradlew :core-protocol:test --tests "*RemoteTvGenericSmokeTest*"`

- Диспетч-матрица: записывающий фейк-клиент во всех capability-комбинациях
  (voice/touchpad/mouse) — все клавиши enum press/release, int pressKey-пара, текст
  (включая пустой и кириллицу), composing, delete, editor actions, трекпад, мышь,
  голосовой цикл, hold с остановкой по release, переключение удерживаемой клавиши,
  молчание после disconnect.
- Loopback-прогоны реальных клиентов ADB/DroidMote/Cetus/Zank против фейк-серверов:
  те же enum-клавиши + hold; эффекты считает серверная сторона, формат пакетов
  тест не знает (интимное дело протокола).
- v1/v2/Ugoos в generic не гоняются (TLS/Kryonet-фейки живут в своих E2E-тестах) —
  диспетч по ним проверяет фейк-матрица.

## Живая проверка на боксах

Серверы на стенде: CetusPlay и Zank стоят из коробки; DroidMote — поставить
`analysis/droidmote/DroidMoteServer.apk` (локальный артефакт, вне git);
Ugoos на `.23` установлен (1.3_build-2331), но его Kryonet-сервис отвечает только
после запуска приложения на боксе; на `.24` только `ugoos.remotecontrolbinder`.

Приёмка фикса удержания: InputLog в фокусе на боксе → с телефона (ADB-устройство
на этот бокс) удержать VOLUME_UP 3 с → в логе приёмы идут темпом исполнения бокса
и прекращаются ≤1 с после отпускания; громкость на ТВ останавливается сразу.
