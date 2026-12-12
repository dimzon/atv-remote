# InputLog — smoke-стенд замера задержек ввода

Вспомогательное приложение для измерения input-пути на живых боксах:
на боксе ловит входящие клавиши с метками времени, с PC их шлёт харнесс.

- `app/` — `dev.atvremote.inputlog`: AccessibilityService + фокусная Activity,
  лог `filesDir/inputlog.txt` (формат и caveats — в `docs/testing-input-latency.md`).
- `harness.py` — PC-харнесс: ADB-wire / adb.exe, сценарии `execrate` и `hold`
  (удержание с замером дрэйна после отпускания).

Сборка: `gradlew -p tools/inputlog :app:assembleDebug` (от корня репозитория).
Полная методика, цифры и интерпретация: `docs/testing-input-latency.md`.
