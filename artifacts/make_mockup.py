#!/usr/bin/env python3
"""Генерирует самодостаточный HTML-макет пульта из SVG-иконок набора artifacts/tv_remote_icons.py."""
from pathlib import Path
import importlib.util
import sys
import math

ROOT = Path(__file__).resolve().parents[1]
spec = importlib.util.spec_from_file_location("gen", ROOT / "artifacts/tv_remote_icons.py")
gen = importlib.util.module_from_spec(spec)
sys.modules["gen"] = gen
spec.loader.exec_module(gen)

def svg(name):
    return gen.ui_svg(name).replace('stroke="#FFFFFF"', 'stroke="currentColor"').replace('fill="#FFFFFF"', 'fill="currentColor"').strip()

icons = {n: svg(n) for n in ("dpad_up", "dpad_down", "dpad_left", "dpad_right", "dpad_ok",
                            "back", "home", "menu", "mic", "play", "pause", "stop", "prev",
                            "next", "rewind", "fast_forward", "volume_mute", "volume_up",
                            "volume_down", "channel_up", "channel_down", "tv")}
# микрофон «закрытый»: тот же mic + перечёркивание
gen.ICONS["mic_off"] = list(gen.ICONS["mic"]) + [gen.s("M16.4 6.8 7.6 16.2", 1.8)]
icons["mic_off"] = gen.ui_svg("mic_off").replace('stroke="#FFFFFF"', 'stroke="currentColor"').strip()

def _dpad_svg():
    """D-pad «как знак радиации»: 4 лепестка-стекла (заливка как у круглой кнопки микрофона)
    с рамкой по всему контуру, включая внешнюю дугу. Один лепесток × поворот на 90°."""
    gap = 10.0
    border = 2.0
    r1 = 65.0                 # внутренний радиус (центр 60 + кольцевой зазор 5)
    r2 = 150.0 - border       # внешняя дуга с рамкой внутри круга
    c = gap / 2 * math.sqrt(2)
    ix = (c + math.sqrt(2 * r1 * r1 - c * c)) / 2
    iy = c - ix
    ox = (c + math.sqrt(2 * r2 * r2 - c * c)) / 2
    oy = c - ox
    piece = ('M %.1f %.1f L %.1f %.1f A %.1f %.1f 0 0 1 %.1f %.1f '
             'L %.1f %.1f A %.1f %.1f 0 0 0 %.1f %.1f Z'
             % (150 + ix, 150 + iy, 150 + ox, 150 + oy, r2, r2, 150 + ox, 150 - oy,
                150 + ix, 150 - iy, r1, r1, 150 + ix, 150 + iy))
    parts = ['<svg viewBox="0 0 300 300" width="300" height="300">']
    parts.append('<defs>')
    parts.append('<g id="dpadPiece"><path d="%s" fill="rgba(255,255,255,0.05)" '
                 'stroke="rgba(255,255,255,0.5)" stroke-width="1" '
                 'stroke-linejoin="round"/></g>' % piece)
    parts.append('</defs>')
    for angle in (0, 90, 180, 270):
        parts.append('<use href="#dpadPiece" transform="rotate(%d 150 150)"/>' % angle)
    parts.append('<path d="M251.5 139.0 L262.5 150.0 M251.5 161.0 L262.5 150.0" '
                 'stroke="#fff" stroke-width="4" fill="none"/>')
    parts.append('<path d="M139.0 251.5 L150.0 262.5 M161.0 251.5 L150.0 262.5" '
                 'stroke="#fff" stroke-width="4" fill="none"/>')
    parts.append('<path d="M48.5 139.0 L37.5 150.0 M48.5 161.0 L37.5 150.0" '
                 'stroke="#fff" stroke-width="4" fill="none"/>')
    parts.append('<path d="M139.0 48.5 L150.0 37.5 M161.0 48.5 L150.0 37.5" '
                 'stroke="#fff" stroke-width="4" fill="none"/>')
    parts.append('<circle cx="150.0" cy="150.0" r="60.0" fill="#2A3842"/>')
    parts.append('<circle cx="150.0" cy="150.0" r="56.0" fill="#8FA2AC" '
                 'stroke="rgba(255,255,255,0.5)" stroke-width="2"/>')
    parts.append('</svg>')
    return ''.join(parts)

icons["play_pause"] = ('<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 24 24" '
                       'fill="none" stroke="currentColor" stroke-width="1.8" '
                       'stroke-linecap="round" stroke-linejoin="round">'
                       '<path d="M4.6 5.8 12.6 12 4.6 18.2Z"/>'
                       '<path d="M15.8 5.8V18.2"/><path d="M18.8 5.8V18.2"/></svg>')

TEMPLATE = r'''<!DOCTYPE html>
<html lang="ru">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1">
<title>Пассатижи — макет пульта</title>
<style>
  :root { color-scheme: dark; --screen:#212121; --chip:#4a4a4a; --ink:#e8eaf2; --muted:#b0bec5; --accent:#03a9f4; }
  * { box-sizing:border-box; }
  body { margin:0; min-height:100vh; background:radial-gradient(90% 70% at 50% 0%,#1b2440,#0c1018 70%);
         color:var(--ink); font:14px/1.4 "Segoe UI",Roboto,Arial,sans-serif; display:flex; flex-direction:column;
         align-items:center; gap:18px; padding:32px 16px 48px; }
  h1 { font-size:19px; margin:0; font-weight:600; }
  .hint { color:var(--muted); font-size:12.5px; margin:-10px 0 2px; text-align:center; }
  .toolbar { display:flex; gap:8px; flex-wrap:wrap; justify-content:center; }
  .toolbar button { background:#1d2740; color:var(--ink); border:1px solid #2e3d63; border-radius:9px;
                    padding:8px 12px; cursor:pointer; font:inherit; font-size:12.5px; }
  .toolbar button:hover { border-color:var(--accent); }
  .toolbar button.on { background:#173854; border-color:var(--accent); }
  .phone { position:relative; overflow:hidden; width:390px; height:800px; border-radius:30px; padding:10px;
           background:linear-gradient(150deg,#39445c,#151a26); box-shadow:0 24px 60px -20px #000, inset 0 0 0 1px #ffffff14; }
  .screen { width:100%; height:100%; border-radius:22px; background:linear-gradient(160deg,#17254F 0%,#17414F 60%,#174F41 100%); padding:14px 14px 10px;
            display:flex; flex-direction:column; position:relative; overflow:hidden; }
  .statusbar { display:flex; justify-content:space-between; font-size:11px; color:#c9d3e6; padding:0 6px 8px; }
  .row { display:flex; gap:8px; align-items:center; margin-bottom:10px; }
  .spinner { flex:1; display:flex; justify-content:space-between; align-items:center; padding:8px 10px;
             background:rgba(255,255,255,.05); border:1px solid rgba(255,255,255,.35); border-radius:7px;
             font-size:14px; }
  .tvname { flex:1; padding:8px 10px; font-size:17px; font-weight:600; }
  .caret { color:var(--ink); font-size:11px; }
  .back { width:54px; padding:8px; background:rgba(255,255,255,.05); border:1px solid rgba(255,255,255,.4);
          border-radius:7px; display:grid; place-items:center; cursor:pointer; }
  .back svg { width:26px; height:26px; display:block; }
  .state { font-size:14px; color:var(--ink); padding:0 4px 10px; min-height:40px; }
  .row-icons { display:flex; gap:8px; margin-top:10px; }
  .row-icons > div { flex:1; height:74px; display:grid; place-items:center; border-radius:12px;
                     color:var(--ink); background:rgba(255,255,255,.05); border:1px solid rgba(255,255,255,.5); }
  .row-icons .icon svg { width:54px; height:54px; }
  .row-icons > div:hover { background:#5a5a5a; border-color:#b0b0b0; }
  .row-icons > div:active { background:#747474; }
  .icon svg { width:30px; height:30px; display:block; }
  .tabs { display:flex; gap:8px; margin-bottom:12px; }
  .tab { flex:1; padding:11px 2px; background:rgba(255,255,255,.05); border:1px solid rgba(255,255,255,.35);
         border-radius:7px; text-align:center; font-size:12.5px; font-weight:600; cursor:pointer; }
  .tab.active { background:rgba(255,255,255,.16); border-color:rgba(255,255,255,.6); }
  .content { flex:1; display:grid; place-items:end center; padding-bottom:18px; position:relative; }
  .panel { display:none; width:100%; text-align:center; }
  .panel.active { display:block; }
  .dpad { display:flex; flex-direction:column; align-items:center; gap:6px; }
  .dpad-mid { display:flex; gap:6px; }
  .key { width:66px; height:58px; background:var(--chip); border-radius:11px; display:grid; place-items:center; color:var(--ink); }
  .key.ok { width:74px; }
  .key .icon svg { width:32px; height:32px; }
  /* Круглая кнопка микрофона по центру над D-pad */
  .mic.mute { width:90px; height:90px; bottom:345px; transform:translateX(calc(-50% + 115px)); }
  .mic.mute svg { width:54px; height:54px; }
  .mic.menu { width:90px; height:90px; bottom:345px; transform:translateX(calc(-50% - 115px)); }
  .mic.menu svg { width:54px; height:54px; }
  .mic { position:absolute; left:50%; bottom:345px; transform:translateX(-50%); width:90px; height:90px;
         display:grid; place-items:center; color:var(--ink); border-radius:50%;
         background:rgba(255,255,255,.05); border:1px solid rgba(255,255,255,.5); }
  .mic svg { width:64px; height:64px; }
  .mic .icon svg { width:30px; height:30px; }
  .trackpad { width:100%; height:100%; min-height:400px; background:#26343c; border-radius:16px; }
  .keyboard { display:flex; flex-direction:column; gap:10px; width:100%; }
  .keyboard .field { color:#b0bec5; font-size:15px; padding:8px 2px; border-bottom:1px solid #616161; }
  .keyboard .btn { padding:13px; background:rgba(255,255,255,.05); border:1px solid rgba(255,255,255,.5);
                   border-radius:8px; text-align:center; font-size:13px; font-weight:600; }
  /* Гамбургер-меню как в оригинале: Подключение / О программе / Лицензия. */
  .drawer-scrim { position:absolute; top:10px; left:10px; right:10px; bottom:10px; border-radius:22px;
                  background:#0007; z-index:20; display:none; }
  .drawer-scrim.show { display:block; }
  .drawer { position:absolute; top:10px; left:10px; bottom:10px; width:290px; z-index:21; padding:18px 12px;
            border-radius:22px 0 0 22px; background:linear-gradient(180deg,#0d1530,#0a2a4a);
            border-right:1px solid rgba(255,255,255,.3); transform:translateX(-110%); transition:transform .18s ease; }
  .drawer.show { transform:translateX(0); }
  .drawer h3 { margin:6px 10px 16px; font-size:17px; font-weight:600; }
  .drawer .item { padding:13px 10px; border-radius:10px; font-size:14.5px; cursor:pointer; }
  .drawer .item:hover { background:rgba(255,255,255,.12); }
  .drawer .item.active { background:rgba(255,255,255,.16); }
  /* Сопряжение — отдельный экран, а не полоска на пульте (как PairingFragment в оригинале). */
  .pair-screen { position:absolute; inset:0; z-index:15; display:none; place-items:center;
                 background:var(--screen); padding:22px; }
  .pair-screen.show { display:grid; }
  .pair-card { width:100%; border-radius:16px; padding:18px; background:rgba(255,255,255,.05);
               border:1px solid rgba(255,255,255,.5); }
  .pair-card h3 { margin:0 0 6px; font-size:18px; }
  .pair-card p { margin:0 0 14px; color:var(--muted); font-size:12.5px; }
  .pair-card .code { border-bottom:1px solid #9e9e9e; padding:10px 2px; color:#cfd8dc; font-size:13px; }
  .pair-btns { display:flex; justify-content:flex-end; gap:18px; margin-top:16px; font-size:12px; color:#8fd8ff; }
  .navbar { display:flex; justify-content:space-around; align-items:center; padding-top:10px; color:#c9d3e6; font-size:17px; }
  /* Медиа-зона как на пульте: капсулы-рокеры на 2–3 кнопки, без обрамлений и подписей. */
  .media-wrap { display:flex; flex-direction:column; gap:8px; width:100%; height:100%; }
  /* Блок транспорта начинается сразу под круглыми кнопками и тянется до нижнего ряда. */
  .panel#media { position:absolute; left:0; right:0; top:calc(100% - 345px + 12px); bottom:18px; }
  .capsule { display:flex; border-radius:14px; overflow:hidden; color:var(--ink);
             background:rgba(255,255,255,.05); border:1px solid rgba(255,255,255,.5); }
  .capsule > div { flex:1; height:68px; display:grid; place-items:center; }
  .capsule > div + div { border-left:1px solid rgba(255,255,255,.18); }
  .capsule > div:active { background:rgba(255,255,255,.14); }
  .capsule .icon svg { width:36px; height:36px; }
  .rocker-row { display:flex; gap:10px; flex:1; min-height:0; }
  .rocker-row .capsule { flex:1; height:100%; }
  .capsule.vertical { flex-direction:column; }
  .capsule.vertical > div { height:auto; }
  .capsule.vertical > div + div { border-left:0; border-top:1px solid rgba(255,255,255,.18); }
  .list-title { font-size:22px; font-weight:600; padding:16px 6px 6px; }
  .list-sub { font-size:12px; color:#b0bec5; padding:0 6px 14px; display:flex; justify-content:space-between; }
  .find { color:#8fd8ff; font-size:10px; }
  .tv-list { display:flex; flex-direction:column; gap:8px; }
  .tv-row { display:flex; align-items:center; gap:12px; padding:14px 12px; border-radius:12px;
            background:rgba(255,255,255,.05); border:1px solid rgba(255,255,255,.4); }
  .tv-row b { display:block; font-size:14px; }
  .tv-row small { color:#b0bec5; font-size:11px; }
  .tvico svg { width:26px; height:26px; display:block; }
  .list-actions { display:flex; gap:8px; margin-top:18px; }
  .list-actions > div { flex:1; padding:14px 4px; text-align:center; font-size:12px; font-weight:600;
                        border-radius:10px; background:rgba(255,255,255,.05); border:1px solid rgba(255,255,255,.5);
                        cursor:pointer; }
  .list-hint { color:#90a4ae; font-size:11px; text-align:center; margin-top:14px; }
  /* Сканирование подсети: прозрачный прямоугольник с белой рамкой, заливка белым;
     «ПРЕРВАТЬ» — справа от прогресса в том же ряду. */
  .scan { display:none; margin-top:12px; }
  /* Отдельной кнопки нет: «СКАНИРОВАТЬ» на время скана становится «ПРЕРВАТЬ». */
  .scan-text { font-size:11px; color:var(--muted); padding-bottom:3px; }
  .scan-bar { height:10px; border-radius:3px; border:1px solid rgba(255,255,255,.8);
              background:transparent; overflow:hidden; }
  .scan-fill { height:100%; width:0%; background:#FFFFFF; transition:width .12s linear; }
  .tost { display:none; background:#37474f; border:1px solid #90a4ae; border-radius:8px;
          padding:12px; text-align:center; margin-top:14px; font-size:12px; }
  .dlg { display:none; position:absolute; inset:0; background:#0008; place-items:center; }
  .dlg.show { display:grid; }
  .dlg.app { inset:10px; border-radius:22px; }
  /* «Подключение» — не карточка, а сплошная область на весь экран. */
  .dlg.conn-screen { inset:10px; border-radius:22px; place-items:stretch;
                     background:linear-gradient(160deg,#17254F 0%,#17414F 60%,#174F41 100%); }
  .dlg.conn-screen .dlg-card.conn { width:100%; height:100%; max-height:none; border-radius:22px;
                                   background:transparent; border:none; padding:18px; overflow:auto; }
  .dlg-card { width:82%; border-radius:14px; background:rgba(48,48,48,.9); padding:18px;
              border:1px solid rgba(255,255,255,.45); }
  .dlg-title { font-size:17px; font-weight:600; margin-bottom:14px; }
  .dlg-field { border-bottom:1px solid #9e9e9e; padding:12px 2px; color:#cfd8dc; font-size:13px; }
  .dlg-btns { display:flex; justify-content:flex-end; gap:18px; margin-top:18px; color:#8fd8ff; font-size:12px; }
  .pill { border:1px solid rgba(255,255,255,.45); border-radius:8px; padding:8px 12px; color:var(--ink);
          font-size:11.5px; cursor:pointer; }
  .legend { color:var(--muted); font-size:12px; max-width:560px; text-align:center; }
  code { color:#8fd8ff; }
</style>
</head>
<body>
  <h1>Пассатижи — макет пульта</h1>
  <p class="hint">Как приложение выглядит на редроиде 5556 в портретной ориентации</p>
  <div class="toolbar">
    <button id="stateBtn" onclick="toggleState()">Состояние: Подключено</button>
    <button id="micBtn" onclick="toggleMic()">Микрофон: закрыт</button>
  </div>
  <div class="phone"><div class="screen" id="screenRemote">
    <div class="statusbar"><span>21:08</span><span>&#9666; &#9632; &#9633;</span></div>
    <div class="row">
      <div class="back" title="Меню" onclick="openDrawer()">__ICON_MENU__</div>
      <div class="tvname" id="tvname">X3-21</div>
    </div>
    <div class="state" id="stateText">Подключено</div>
    <div class="tabs">
      <div class="tab active" onclick="tab('dpad',this)">D-PAD</div>
      <div class="tab" onclick="tab('trackpad',this)">ТРЕКПАД</div>
      <div class="tab" onclick="tab('keyboard',this)">КЛАВИАТУРА</div>
      <div class="tab" onclick="tab('media',this)">МЕДИА</div>
    </div>
    <div class="content">
      <div class="panel active" id="dpad">__DPAD_SVG__</div>
      <div class="panel" id="trackpad"><div class="trackpad"></div></div>
      <div class="panel" id="media"><div class="media-wrap">
        <div class="capsule">
          <div class="icon" title="Предыдущий">__ICON_PREV__</div>
          <div class="icon" title="Play/Pause">__ICON_PLAY_PAUSE__</div>
          <div class="icon" title="Следующий">__ICON_NEXT__</div>
        </div>
        <div class="capsule">
          <div class="icon" title="Перемотка назад">__ICON_REWIND__</div>
          <div class="icon" title="Стоп">__ICON_STOP__</div>
          <div class="icon" title="Перемотка вперёд">__ICON_FAST_FORWARD__</div>
        </div>
        <div class="rocker-row">
          <div class="capsule vertical">
            <div class="icon" title="Громкость +">__ICON_VOLUME_UP__</div>
            <div class="icon" title="Громкость −">__ICON_VOLUME_DOWN__</div>
          </div>
          <div class="capsule vertical">
            <div class="icon" title="Канал +">__ICON_CHANNEL_UP__</div>
            <div class="icon" title="Канал −">__ICON_CHANNEL_DOWN__</div>
          </div>
        </div>
      </div></div>
      <div class="panel" id="keyboard"><div class="keyboard">
        <div class="field">Ввод на ТВ: сюда прилетит текст с пульта</div>
        <div class="field">Текст для ТВ</div>
        <div class="btn">ОТПРАВИТЬ ТЕКСТ</div>
        <div class="btn">ENTER</div>
      </div></div>
      <div class="mic menu" id="menuIcon" title="Меню">__ICON_MENU__</div>
      <div class="mic" id="micIcon">__ICON_MIC__</div>
    <div class="mic mute" id="muteIcon" title="Mute">__ICON_VOLUME_MUTE__</div>
    </div>
    <!-- Навигация под большой палец: BACK / HOME / PLAY-PAUSE. -->
    <div class="row-icons">
      <div class="icon" title="Назад">__ICON_BACK__</div>
      <div class="icon" title="Домой">__ICON_HOME__</div>
      <div class="icon" title="Воспроизведение/пауза">__ICON_PLAY_PAUSE__</div>
    </div>
    <div class="navbar"><span>&#9666;</span><span>&#9675;</span><span>&#9633;</span></div>
    <div class="pair-screen" id="pairScreen">
      <div class="pair-card">
        <h3>Сопряжение</h3>
        <p>Введите код с экрана ТВ (4 hex-символа)</p>
        <div class="code">Код с экрана ТВ</div>
        <div class="pair-btns"><span style="cursor:pointer" onclick="pairCancel()">ОТМЕНА</span>
          <span style="cursor:pointer" onclick="pairOk()">ОК</span></div>
      </div>
    </div>
  </div>
  <!-- Диалог «Подключение»: открыт при старте, вызывается из меню.
       Отмена = ничего не меняется, выбор ТВ = переключение (и сопряжение, если нужно). -->
  <div class="dlg app conn-screen show" id="connDlg">
    <div class="dlg-card conn">
      <div class="dlg-title">Подключение</div>
      <div class="list-sub" style="padding:0 0 10px">ТВ в сети <span class="find">● mDNS: _androidtvremote._tcp</span></div>
      <div class="tv-list">
        <div class="tv-row" onclick="pickTv('BigTV', false)"><span class="tvico">__ICON_TV__</span><span><b>BigTV</b><small>192.168.1.22:6466</small></span></div>
        <div class="tv-row" onclick="pickTv('X3-21', false)"><span class="tvico">__ICON_TV__</span><span><b>X3-21</b><small>192.168.1.21:6466</small></span></div>
        <div class="tv-row" onclick="pickTv('X3-24', true)"><span class="tvico">__ICON_TV__</span><span><b>X3-24</b><small>192.168.1.24:6466 · не сопряжён</small></span></div>
      </div>
      <div class="list-actions">
        <div onclick="showAdd()">ДОБАВИТЬ ТВ</div>
        <div id="scanBtn" onclick="startScan()">СКАНИРОВАТЬ</div>
        <div onclick="showLogMock()">ЛОГ</div>
      </div>
      <!-- Прогресс сканирования подсети: счётчик, ряд «полоса + ПРЕРВАТЬ». -->
      <div class="scan" id="scanBox">
        <div class="scan-text" id="scanText">Проверено 0/254 · найдено ТВ: 0</div>
        <div class="scan-bar"><div class="scan-fill" id="scanFill"></div></div>
      </div>
      <div class="list-hint">Выберите телевизор — при необходимости запустится сопряжение</div>
      <div class="tost" id="toast">Удалено: X3-24</div>
      <div class="dlg-btns" style="margin-top:14px"><span style="cursor:pointer" onclick="closeConnections()">ОТМЕНА</span></div>
      <div class="dlg" id="addDlg">
        <div class="dlg-card">
          <div class="dlg-title">Добавить ТВ</div>
          <div class="dlg-field">Имя</div>
          <div class="dlg-field">IP-адрес</div>
          <div class="dlg-field">6466</div>
          <div class="dlg-btns"><span onclick="hideAdd()">ОТМЕНА</span><span onclick="hideAdd()">OK</span></div>
        </div>
      </div>
    </div>
  </div>
  <!-- Гамбургер-меню в стиле оригинала: Подключение / О программе / Лицензия. -->
  <div class="drawer-scrim" id="drawerScrim" onclick="closeDrawer()"></div>
  <div class="drawer" id="drawer">
    <h3>Пассатижи</h3>
    <div class="item" id="navConnections" onclick="goConnections()">Подключение</div>
    <div class="item" onclick="showInfo('about')">О программе</div>
    <div class="item" onclick="showInfo('license')">Лицензия</div>
  </div>
  <div class="dlg app" id="infoDlg">
    <div class="dlg-card">
      <div class="dlg-title" id="infoTitle">О программе</div>
      <div class="dlg-field" id="infoText"></div>
      <!-- Проверка версии и обновление: пока пустые заглушки. -->
      <div class="dlg-btns" id="infoExtra" style="display:none; justify-content:flex-start; gap:10px">
        <span class="pill">ПРОВЕРИТЬ ВЕРСИЮ</span>
        <span class="pill">ОБНОВИТЬ</span>
      </div>
      <div class="dlg-btns"><span onclick="hideInfo()">ЗАКРЫТЬ</span></div>
    </div>
  </div></div>
  <p class="legend">Иконки — из <code>artifacts/tv_remote_icons.py</code>. Кнопки выше переключают состояние и вкладки; это макет, а не рабочий интерфейс.</p>
<script>
  let paired = true, micOpen = false;
  const micOn = `__ICON_MIC__`, micOff = `__ICON_MIC_OFF__`;
  function toggleState() {
    paired = !paired;
    document.getElementById('stateText').textContent = paired ? 'Подключено' : 'Нужно сопряжение: введите код с экрана ТВ';
    document.getElementById('pairScreen').classList.toggle('show', !paired);
    const b = document.getElementById('stateBtn');
    b.textContent = 'Состояние: ' + (paired ? 'Подключено' : 'Сопряжение');
    b.classList.toggle('on', !paired);
  }
  function openDrawer() {
    closeDrawer();
    document.getElementById('drawer').classList.add('show');
    document.getElementById('drawerScrim').classList.add('show');
  }
  function closeDrawer() {
    document.getElementById('drawer').classList.remove('show');
    document.getElementById('drawerScrim').classList.remove('show');
  }
  function goConnections() {
    closeDrawer();
    document.getElementById('connDlg').classList.add('show');
  }
  function closeConnections() {
    document.getElementById('connDlg').classList.remove('show');
    stopScan();
  }
  let scanTimer = null;
  function startScan() {
    if (scanTimer) {
      return;
    }
    let done = 0, found = 0;
    const btn = document.getElementById('scanBtn');
    btn.textContent = 'ПРЕРВАТЬ';
    btn.onclick = stopScan;
    document.getElementById('scanBox').style.display = 'block';
    scanTimer = setInterval(() => {
      done = Math.min(254, done + 6);
      if (done === 42) found = 2;
      if (done === 180) found = 3;
      document.getElementById('scanFill').style.width = (done / 254 * 100) + '%';
      document.getElementById('scanText').textContent =
        'Проверено ' + done + '/254 · найдено ТВ: ' + found;
      if (done >= 254) {
        document.getElementById('scanText').textContent += ' · готово';
        stopScan();
      }
    }, 120);
  }
  function stopScan() {
    if (scanTimer) {
      clearInterval(scanTimer);
      scanTimer = null;
    }
    const btn = document.getElementById('scanBtn');
    if (btn) {
      btn.textContent = 'СКАНИРОВАТЬ';
      btn.onclick = startScan;
    }
    const box = document.getElementById('scanBox');
    if (box) {
      box.style.display = 'none';
    }
  }
  let pendingTv = null;
  function pickTv(name, needPair) {
    closeConnections();
    if (needPair) {
      pendingTv = name; // переключимся только после успешного сопряжения
      document.getElementById('pairScreen').classList.add('show');
    } else {
      document.getElementById('tvname').textContent = name;
    }
  }
  function pairOk() {
    if (pendingTv) {
      document.getElementById('tvname').textContent = pendingTv;
      pendingTv = null;
    }
    document.getElementById('pairScreen').classList.remove('show');
  }
  function pairCancel() {
    pendingTv = null;
    document.getElementById('pairScreen').classList.remove('show');
  }
  function showInfo(kind) {
    closeDrawer();
    const about = kind === 'about';
    document.getElementById('infoTitle').textContent = about ? 'О программе' : 'Лицензия';
    document.getElementById('infoText').innerHTML = about
      ? 'Пассатижи — собственный пульт для Android TV: старый v1, новый v2 и Ugoos-протокол.<br>Версия 0.1 · GPL-3.0'
      : 'GNU General Public License v3.0. Полный текст — в файле LICENSE репозитория.';
    document.getElementById('infoExtra').style.display = about ? 'flex' : 'none';
    document.getElementById('infoDlg').classList.add('show');
  }
  function hideInfo() {
    document.getElementById('infoDlg').classList.remove('show');
  }
  function toggleMic() {
    micOpen = !micOpen;
    document.getElementById('micIcon').innerHTML = micOpen ? micOn : micOff;
    document.getElementById('micBtn').textContent = 'Микрофон: ' + (micOpen ? 'открыт' : 'закрыт');
  }
  function showAdd() { document.getElementById('addDlg').classList.add('show'); }
  function hideAdd() { document.getElementById('addDlg').classList.remove('show'); }
  function showLogMock() {
    const t = document.getElementById('toast');
    t.textContent = 'Лог протокола (в приложении — диалог со списком строк)';
    t.style.display = 'block';
  }
  function tab(id, el) {
    document.querySelectorAll('.panel').forEach(p => p.classList.remove('active'));
    document.querySelectorAll('.tab').forEach(t => t.classList.remove('active'));
    document.getElementById(id).classList.add('active'); el.classList.add('active');
  }
</script>
</body>
</html>
'''

for key, value in icons.items():
    TEMPLATE = TEMPLATE.replace("__ICON_" + key.upper() + "__", value)
assert "__ICON_" not in TEMPLATE, "не все плейсхолдеры заменены"
TEMPLATE = TEMPLATE.replace("__DPAD_SVG__", _dpad_svg())

# Стеклянный D-pad: полупрозрачные заливки, чтобы сквозь него просвечивал градиент экрана.
# (SVG не умеет backdrop-filter — прозрачность даёт «стекло» по краям градиента.)
TEMPLATE = TEMPLATE.replace('fill="#37474f"', 'fill="rgba(30,42,52,0.62)"')
TEMPLATE = TEMPLATE.replace('fill="#546e7a"', 'fill="rgba(84,110,122,0.45)"')
TEMPLATE = TEMPLATE.replace('fill="#90a4ae"', 'fill="rgba(144,164,174,0.55)" stroke="rgba(255,255,255,0.5)" stroke-width="2"')
TEMPLATE = TEMPLATE.replace('stroke="#37474f"', 'stroke="rgba(30,42,52,0.65)"')
out = ROOT / "artifacts/remote-mockup.html"
out.write_text(TEMPLATE, encoding="utf-8", newline="\n")
print("written:", out, len(TEMPLATE), "bytes")
