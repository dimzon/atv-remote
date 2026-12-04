# ATV Remote

Собственный Android-пульт для ТВ-боксов на **старом протоколе** Android TV Remote
(`com.google.android.tv.remote`, mDNS `_androidtvremote._tcp`). Чистая Java, без AndroidX UI,
framework Views, R8 — размер release-APK **~91 КБ** (оригинальное приложение Google — ~7 МБ).

## Что умеет v1

- **Ручной ввод IP** ТВ: имя + IP + порт (по умолчанию 6466; сопряжение — порт+1 = 6467).
- **Список нескольких ТВ** с переключением прямо из пульта (добавление/удаление долгим тапом).
- Обнаружение по mDNS (`_androidtvremote._tcp`) через `NsdManager` — как дополнение, ждать не обязательно.
- Сопряжение Google Polo (JSON wire, PIN 4 hex-символа) с сохранением сертификата ТВ.
- D-Pad, трекпад (жесты → `MT_MOTIONEVENT`), клавиатура (`commitText`).
- **Аппаратные кнопки громкости телефона** управляют громкостью ТВ (как в оригинале).
- Встроенный трейс-лог протокола (экран «Лог протокола»).

## Архитектура

```
core-protocol/   чистая Java, JVM-тестируемая: PacketCodec, PoloClient, IdentityStore,
                 LegacyTls, RemoteClient
app/             тонкий Android-слой: MainActivity, RemoteActivity, ConnectionService,
                 DeviceRepository (SharedPreferences + Gson)
docs/            protocol-v1.md — полная спецификация протокола
```

Голос (этап 1.5) и «новый» protobuf-протокол (этап 2) пока не реализованы.

## Сборка и тесты

Нужны JDK 17+ (проверено на Temurin 25), Android SDK, Gradle wrapper 9.8.2, AGP 9.4.0.

```bash
./gradlew :core-protocol:test     # golden-тесты пакетов + JVM-loopback Polo/TLS/ping-pong
./gradlew :app:assembleDebug      # APK для установки
./gradlew :app:assembleRelease    # R8 + shrinkResources, ~91 КБ
```

Логика протокола отлаживается **без Android**: тесты поднимают TLS-сервер на loopback и
прогоняют сопряжение и поток кнопок целиком на JVM.

## Хранилище

- список ТВ: `SharedPreferences` + Gson JSON (`@Keep` + `@SerializedName` обязательны — см. AGENTS.md);
- identity и доверенные сертификаты: `SharedPreferences` + компактный бинарный блоб `IdentityStore`;
- лог: только в памяти (кольцевой буфер).

## Происхождение и лицензия

Протокол восстановлен clean-room статическим реверсом публичного APK Google. Декомпилированные
исходники и извлечённые ресурсы **не входят в репозиторий** (см. `.gitignore`). Код — оригинальная
реализация, не копия кода Google. Это не аффилированный с Google проект.

Лицензия: **GPL-3.0-or-later**, см. [LICENSE](LICENSE).
