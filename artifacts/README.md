# Артефакты: генераторы иконок

Скрипты, которыми сделаны иконки приложения (исходники для регенерации):

- `tv_remote_icons.py` — основной генератор: набор векторных иконок пульта (24×24),
  adaptive-иконка приложения (фон / foreground / monochrome) и превью.
  Именно отсюда взяты `app/src/main/res/drawable/ic_*.xml`,
  `ic_launcher_background.xml`, `ic_launcher_foreground.xml`,
  `ic_launcher_monochrome.xml` и `mipmap-*/ic_launcher*.png`.
- `generate_icons.py` — альтернативный набор; из него взята форма иконки
  `ic_play_pause.xml` (remaining варианты при желании можно сгенерировать отсюда же).
- `protocol-icons/` — иконки протоколов для списка «Подключение»
  (`ic_proto_v1/v2/ugoog/cetus/zank.xml`): генератор, SVG-исходники и превью.
  Подробности — в `protocol-icons/README.md`.

```bash
python artifacts/tv_remote_icons.py --out <папка> --app-name "ATV Remote" \
    --tagline "Пульт для Android TV"
python artifacts/generate_icons.py -o <папка> --formats xml --only play_pause
```

Генераторы самодостаточны (stdlib); для PNG-превью нужен `cairosvg` + `Pillow`.
Сгенерированные ресурсы уже лежат в `app/src/main/res` — при изменении скрипта
перегенерируйте только нужные файлы и проверьте размер release-APK.
