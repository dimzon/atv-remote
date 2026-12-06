# Иконки протоколов для списка «Подключение»

Знак на строке ТВ сразу говорит, по какому протоколу работает устройство —
вместо безликого монитора у каждого протокола свой узнаваемый образ.

| Ключ | Протокол | Знак | Файл ресурса |
|---|---|---|---|
| `v1` | Android TV Remote, старый | голова Android TV | `ic_proto_v1.xml` |
| `v2` | Android TV Remote, новый | знак Google TV | `ic_proto_v2.xml` |
| `ugoog` | Ugoos | фирменная лампочка (квадрат, нить, лучи) | `ic_proto_ugoog.xml` |
| `cetus` | CetusPlay | «cp» — диск с вырезанными буквами | `ic_proto_cetus.xml` |
| `zank` | Zank Remote | монограмма Z | `ic_proto_zank.xml` |

`svg/` — те же иконки в SVG (веб, документация, макеты).
`preview.png` — контрольный лист: 104 / 52 / 26 px на цвете карточки.
`protocol-icons.py` — генератор, из которого получены оба формата.

## Как это подключено в приложении

Выбор иконки живёт в одном месте — `ProtocolIcon.of(protocol)`, чтобы список
и шапка пульта не разъезжались:

```java
// MainActivity: строка списка «Подключение»
((ImageView) view.findViewById(R.id.tv_icon)).setImageResource(ProtocolIcon.of(d.protocol));

// RemoteActivity: шапка пульта рядом с именем текущего ТВ
protoIcon.setImageResource(ProtocolIcon.of(device.protocol));
```

В шапке пульта (`activity_remote.xml`) иконка стоит между гамбургером и именем ТВ:
`menu` → 10dp → `proto_icon` (26dp) → 10dp → `title`. Обновляется в `showHeader()`
и при старте, и при переключении ТВ через `onNewIntent`.

Это `VectorDrawable` 24×24 dp: заливка белая, цвет задаётся `android:tint="#FFE8EAF2"`
внутри файла — как у остального набора иконок приложения, поэтому один файл
работает на любой плотности и перекрашивается одной строкой.

`android:fillType="evenOdd"` (нужен диску «cp», где буквы вырезаны) требует API 24+;
`minSdk` проекта — 24.

## Перегенерация

```bash
python artifacts/protocol-icons/protocol-icons.py -o build/protocol-icons
python artifacts/protocol-icons/protocol-icons.py -o build/protocol-icons --only v1,v2
```

Скрипт самодостаточен (только stdlib), геометрия знаков зашита в него константами.
Выдаёт `svg/protocol-<ключ>.svg` и `drawable/ic_proto_<ключ>.xml`; второй набор
копируется в `app/src/main/res/drawable/`.

Проверено: вывод генератора совпадает с файлами в `app/src/main/res/drawable` байт в байт.

## Происхождение знаков

- `v1` — голова из логотипа Android TV, обведена по растру (собственный трейс).
- `v2` — официальный монохромный знак Google TV (набор Simple Icons).
- `ugoog` — лампочка из логотипа Ugoos, собственный трейс.
- `cetus` — знак «cp» из логотипа CetusPlay, собственный трейс; в монохроме
  круг залит, а буквы вырезаны.
- `zank` — фирменного знака нет, стоит монограмма. Заменить, когда появится
  оригинал (иконку можно вытащить из `analysis/zank/zank.apk`).

Все перечисленные знаки — товарные знаки их владельцев; используются для
обозначения протокола подключения, а не как знак проекта.
