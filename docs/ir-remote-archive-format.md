# Формат архива ИК-пульта `.pstr` и версионирование схемы

**Дата:** 26.12.2026  
**Статус:** реализовано (v1). Код: `IrRemoteArchive`, `IrRemoteArchiveCodec`,
`IrArchiveMigrations`, `IrShareProvider`, `IrRemoteShare`, `IrImportActivity`.

## 1. Назначение

`.pstr` — самодостаточный архив одного ИК-пульта для «Поделиться пультом» (`ACTION_SEND`) и
импорта по клику из файлового менеджера (`ACTION_VIEW`) или через «Импортировать пульт из файла».

Внутри — обычный ZIP с расширением `.pstr`:

- `manifest.json` — единственная запись с метаданными пульта, кнопками, раскладкой и пулом сигналов;
- ZIP-комментарий `PSTR` — необязательный быстрый маркер (не источник истины).

Архив **не содержит** секретов излучателей (`localKey`, токены, IP/Dev ID, pairing-ключи) и
привязок к конкретному устройству/аккаунту.

## 2. Манифест v1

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

## 3. Версионирование схемы

Правила обязательны для всех будущих изменений формата.

1. **Писатель** всегда пишет `format` и `schemaVersion = IrRemoteArchive.CURRENT_SCHEMA`
   (`GsonBuilder.setVersion(CURRENT_SCHEMA)`).
2. **Читатель** сначала разбирает конверт вручную:
   - `format` не совпал → ошибка `NOT_OURS` («Это не архив пульта…»);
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
   `IrArchiveMigrations.migrate(data, fromVersion)`; старые ветки миграций **не удалять и не
   менять**. После миграции `data` десериализуется текущим `Gson` и валидируется.
5. **R8 / ProGuard:** все поля Gson-моделей — `@Keep` + `@SerializedName` (правило `AGENTS.md`);
   `@Since`/`@Until` сохраняются благодаря `-keepattributes *Annotation*` в `app/proguard-rules.pro`.
   Проверено на release-сборке (`dexdump -a` показывает runtime-аннотации на полях).
6. **Golden-фикстуры:** `app/src/test/resources/ir-archive/v1-simple.pstr`,
   `v1-edited.pstr` — замороженные архивы v1; тест `IrRemoteArchiveTest` читает их текущим кодом.
   При появлении v2 добавляются новые фикстуры и тесты миграции; старые **не перегенерируются**.

### История версий

| `schemaVersion` | Изменения | Миграция |
|---|---|---|
| `1.0` | Исходный формат: `manifest.json`, hex-le паттерны, кнопки/раскладка/пул | — |

## 4. Экспорт и импорт

- **Экспорт:** `IrRemoteActivity` (кнопка «Поделиться» в шапке — для сохранённого и свежего/превью
  пульта) и меню строки ИК-пульта в `MainActivity`. Архив пишется в `cacheDir/ir_share/`,
  отдаётся через `IrShareProvider` (`content://<applicationId>.irshare/p/<token>?name=<display>`)
  с `FLAG_GRANT_READ_URI_PERMISSION`; `DISPLAY_NAME` — `<имя пульта>.pstr`. MIME при отправке —
  `application/octet-stream`.
- **Импорт:** `IrImportActivity` (`exported=true`) с `ACTION_VIEW`:
  `content`/`file` + `mimeType="*/*"` + `pathPattern=".*\\.pstr"`, а также
  `mimeType="application/x-passatizhi-remote"` (без зависимости от расширения). Плюс in-app вход
  «Импортировать пульт из файла» (`EXTRA_PICK=true`, системный `ACTION_OPEN_DOCUMENT`) в
  `AddDeviceSheet`.
- **Сохранение импорта:** всегда новый UID `import-<UUID>` (существующие пульты не
  перезаписываются); после подтверждения пользователем: `save` + `saveLayout` (если была своя
  раскладка) + `addPool` (если был пул) → открывается `IrRemoteActivity`.
- **Восстановление после ошибок:** чужие/битые/слишком большие архивы и архивы более новой версии
  показывают понятное сообщение и кнопки «Выбрать файл» / «Закрыть», без падения.
