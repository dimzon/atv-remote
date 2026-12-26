# Формат архива `.pstr` (пульт и ИК-излучатель) и версионирование схемы

**Дата:** 26.12.2026  
**Статус:** реализовано (v1). Код: `IrRemoteArchive`, `IrRemoteArchiveCodec`,
`IrArchiveEnvelope`, `IrArchiveException`, `IrEmitterArchive`, `IrEmitterArchiveCodec`,
`IrEmitterImport`, `IrArchiveMigrations`, `IrShareProvider`, `IrArchiveShare`, `IrImportActivity`.

## 1. Назначение

`.pstr` — самодостаточный архив одного объекта «Пассатижей» для «Поделиться» (`ACTION_SEND`) и
импорта по клику из файлового менеджера (`ACTION_VIEW`) или через in-app импорт. Поддерживаются
два вида содержимого (различаются по полю `format` конверта):

- `passatizhi-remote` — один сохранённый/свежий ИК-пульт;
- `passatizhi-emitter` — одна строка таблицы `emitters` (сетевой ИК-излучатель).

Внутри — обычный ZIP с расширением `.pstr`:

- `manifest.json` — единственная запись с конвертом и payload;
- ZIP-комментарий `PSTR` — необязательный быстрый маркер (не источник истины).

## 2. Манифест v1: ИК-пульт (`format: "passatizhi-remote"`)

```json
{
  "format": "passatizhi-remote",
  "schemaVersion": 1.0,
  "data": {
    "name": "Мой пульт",
    "brand": "Samsung",
    "model": "TV",
    "deviceType": "TV",
    "templateId": "TV-01",
    "catalogRemoteId": 40320,
    "patternEncoding": "hex-le",
    "buttons": {
      "power": { "f": 38000, "w": 0, "p": "941194113002..." }
    },
    "layout": { "rows": [[{ "key": "power", "span": 4 }, { "span": 8 }]] },
    "pool": [
      { "f": 36000, "w": 0, "p": "0a000b000c000d00", "hint": "ch_up,ch_down" }
    ]
  }
}
```

| Поле | Смысл |
|---|---|
| `format` | Константа `passatizhi-remote`; не меняется между версиями схемы |
| `schemaVersion` | Версия схемы `data` (целое число, на проводе `double`, сейчас `1.0`) |
| `data.name/brand/model/deviceType` | Метаданные пульта |
| `data.templateId` | ID шаблона раскладки (`TV-01`, …) или `null` |
| `data.catalogRemoteId` | ID пульта в каталоге (0, если неизвестен) |
| `data.patternEncoding` | Кодировка `buttons[].p` / `pool[].p`; в v1 — `hex-le` |
| `data.buttons` | Кнопки: ключ → `{ f: частота Гц, w: 0 = uint16 / 1 = uint32, p: hex raw-паттерна }` |
| `data.layout` | Пользовательская раскладка (`IrSavedLayout`), только если она отличается от шаблона; иначе `null`/нет |
| `data.pool` | Пул свободных сигналов (`hint` — подсказка ключей или `null`); может отсутствовать |

**Кодировка паттернов `hex-le`:** сырые байты `IrSignal.rawPattern()` (little-endian длительности,
как в каталоге) в нижнем регистре hex, ровно 2 символа на байт. Длина blob кратна 2 (`w=0`) или 4
(`w=1`).

**Лимиты импорта (`IrRemoteArchiveCodec`):**

- архив ≤ 10 МБ, `manifest.json` ≤ 2 МБ, записей в ZIP ≤ 64;
- кнопок ≤ 500, сигналов в пуле ≤ 2000, строк раскладки ≤ 200;
- паттерн ≤ 64 КБ, частота 1000…1 000 000 Гц, `w ∈ {0,1}`;
- ключ кнопки — непустая строка ≤ 64 символов без control-символов; имя/бренд/модель ≤ 200.

Архив пульта **не содержит** секретов излучателей и привязок к конкретному устройству/аккаунту.

## 2.1. Манифест v1: ИК-излучатель (`format: "passatizhi-emitter"`)

```json
{
  "format": "passatizhi-emitter",
  "schemaVersion": 1.0,
  "data": {
    "name": "Гостиная",
    "type": "tuya",
    "config": {
      "v": 1,
      "ip": "192.168.1.209",
      "port": 6668,
      "version": "3.5",
      "devId": "bf00112233445566778899aabbccddee",
      "localKey": "0123456789abcdef"
    }
  }
}
```

Пример для драйвера «телефон с ИК по ADB» (TLS wireless debugging; для classic — порт `5555`):

```json
{
  "format": "passatizhi-emitter",
  "schemaVersion": 1.0,
  "data": {
    "name": "Phone IR",
    "type": "adb_phone",
    "config": {
      "v": 1,
      "ip": "192.168.1.162",
      "port": 34555
    }
  }
}
```

| Поле | Смысл |
|---|---|
| `format` | Константа `passatizhi-emitter` |
| `schemaVersion` | Версия схемы `data` (сейчас `1.0`) |
| `data.name` | Название излучателя (до 200 символов; при пустом — `type`) |
| `data.type` | Ключ драйвера из `emitters.type` / `IrDriverFactory.type()` (сейчас `tuya`, `adb_phone`) |
| `data.config` | JSON-объект конфигурации драйвера, как в `emitters.json`; **может включать секреты** |

- Лимиты: архив ≤ 1 МБ, `manifest.json` ≤ 256 КБ, `config` ≤ 64 КБ, `type` ≤ 32.
- Локальные данные (`uid` строки, привязки `bindings`, активный по умолчанию излучатель) в архив
  не входят.
- **Секреты:** по решению проекта архив эмиттера **не шифруется**. У `tuya` внутри лежат
  `localKey`, IP, DevID и прочие ключи подключения в открытом виде (облачных токенов/`Access
  Secret` там нет). У `adb_phone` в `config` только IP и порт ADB; ключи/сертификаты
  сопряжения и общая identity остаются в приватном хранилище приложения-пульта и в архив не
  попадают. Угроза — случайная передача файла (не декомпилятор): `localKey` действует лишь
  внутри той же LAN, где находится хаб; IP/порт — личные сетевые данные. Файл предназначен для
  доверенной локальной передачи.
- **Импорт:** `type` должен быть зарегистрирован в `IrDriverRegistry` (иначе
  `UNSUPPORTED_DRIVER`); `config` нормализуется `factory.normalizeJson(config)` и проверяется
  `factory.isComplete(...)` (иначе `INVALID_CONFIG`).
- **Дедупликация:** перед вставкой нормализованный JSON сравнивается с
  `factory.normalizeJson(existing.json)` всех записей того же `type`. Если совпал — дубликат:
  новая строка не создаётся, существующая не изменяется (UID, имя и привязки сохраняются).
  Если не совпал — `IrEmitterStore.insert(name, type, normalizedJson)`; при пустом
  `irDefaultEmitter` новый излучатель становится активным.

## 3. Версионирование схемы

Правила обязательны для всех будущих изменений формата.

1. **Писатель** всегда пишет `format` и `schemaVersion = IrRemoteArchive.CURRENT_SCHEMA`
   (`GsonBuilder.setVersion(CURRENT_SCHEMA)`).
2. **Читатель** сначала разбирает конверт вручную (`IrArchiveEnvelope`):
   - `format` не совпал → ошибка `NOT_OURS` («Это не архив…»);
   - `schemaVersion` не число / не целое / < 1 → `CORRUPT`;
   - `schemaVersion > CURRENT_SCHEMA` → `NEWER_VERSION` (вежливый отказ, без попытки угадать).
3. **Аддитивные изменения полей** — через Gson `@Since(v)` / `@Until(v)` в DTO
   (`IrRemoteArchive.Data`, `Signal`, `PoolSignal`), без ручных миграций:
   - новое необязательное поле помечается `@Since(2.0)` и имеет дефолт в коде;
   - удаляемое поле остаётся в DTO с `@Until(2.0)`;
   - чтение старых архивов идёт через `new GsonBuilder().setVersion(version)`, запись — через
     `setVersion(CURRENT_SCHEMA)`.
   - **Важно:** field-инициализаторы в Gson-моделях не выполняются (Gson создаёт объект в обход
     конструктора), поэтому дефолты для отсутствующих полей выставляются в коде после разбора.
4. **Ломающие изменения** (переименование/удаление/смена типа/структуры, смена
   `patternEncoding`) — поднять `schemaVersion`, добавить шаг `vN → vN+1` в
   `IrArchiveMigrations.migrateRemote(...)` / `migrateEmitter(...)`; старые ветки миграций
   **не удалять и не менять**. После миграции `data` десериализуется текущим `Gson` и
   валидируется.
5. **R8 / ProGuard:** все поля Gson-моделей — `@Keep` + `@SerializedName` (правило `AGENTS.md`);
   `@Since`/`@Until` сохраняются благодаря `-keepattributes *Annotation*` в `app/proguard-rules.pro`.
   Проверено на release-сборке (`dexdump -a` показывает runtime-аннотации на полях).
6. **Golden-фикстуры:** `app/src/test/resources/ir-archive/v1-simple.pstr`,
   `v1-edited.pstr`, `v1-emitter-tuya.pstr` — замороженные архивы v1; тесты
   `IrRemoteArchiveTest` и `IrEmitterArchiveTest` читают их текущим кодом. При появлении v2
   добавляются новые фикстуры и тесты миграции; старые **не перегенерируются**.

### История версий

| `format` | `schemaVersion` | Изменения | Миграция |
|---|---|---|---|
| `passatizhi-remote` | `1.0` | Исходный формат: `manifest.json`, hex-le паттерны, кнопки/раскладка/пул | — |
| `passatizhi-emitter` | `1.0` | Одна строка `emitters`: `name`, `type`, `config` (включая секреты) | — |

## 4. Экспорт и импорт

- **Экспорт пульта:** `IrRemoteActivity` (кнопка «Поделиться» в шапке — для сохранённого и
  свежего/превью пульта) и меню строки ИК-пульта в `MainActivity`.
- **Экспорт излучателя:** меню строки в `IrEmittersActivity` → «Поделиться излучателем»
  (встроенный телефонный излучатель `uid=0` не экспортируется; `adb_phone` экспортируется с
  `type: "adb_phone"` и конфигом `ip`/`port`).
- Архив пишется в `cacheDir/ir_share/`, отдаётся через `IrShareProvider`
  (`content://<applicationId>.irshare/p/<token>?name=<display>`) с
  `FLAG_GRANT_READ_URI_PERMISSION`; `DISPLAY_NAME` — `<имя>.pstr`. MIME при отправке —
  `application/octet-stream`; временные файлы старше 24 ч чистятся.
- **Импорт:** `IrImportActivity` (`exported=true`) с `ACTION_VIEW`:
  `content`/`file` + `mimeType="*/*"` + `pathPattern=".*\\.pstr"`, а также
  `mimeType="application/x-passatizhi-remote"`. In-app входы:
  - «Импортировать пульт из файла» (`AddDeviceSheet`, `EXTRA_PICK=true`);
  - «Импортировать излучатель из файла» (`IrEmittersActivity`, `EXTRA_PICK=true`).
  `IrImportActivity` читает конверт и по `format` выбирает сценарий (пульт или излучатель).
- **Сохранение импорта пульта:** всегда новый UID `import-<UUID>` (существующие пульты не
  перезаписываются); после подтверждения пользователем: `save` + `saveLayout` (если была своя
  раскладка) + `addPool` (если был пул) → открывается `IrRemoteActivity`.
- **Сохранение импорта излучателя:** проверка драйвера/конфига, дедупликация по нормализованному
  JSON; новая строка → `IrEmittersActivity` (или возврат в список, если импорт запущен оттуда);
  дубликат → без изменений, кнопка «Открыть список».
- **Восстановление после ошибок:** чужие/битые/слишком большие архивы, архивы более новой версии,
  неизвестный тип излучателя, неполный конфиг — понятное сообщение и кнопки «Выбрать файл» /
  «Закрыть», без падения.
