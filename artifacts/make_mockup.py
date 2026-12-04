#!/usr/bin/env python3
"""Генерирует самодостаточный HTML-макет пульта из SVG-иконок набора artifacts/tv_remote_icons.py."""
from pathlib import Path
import importlib.util
import sys

ROOT = Path(__file__).resolve().parents[1]
spec = importlib.util.spec_from_file_location("gen", ROOT / "artifacts/tv_remote_icons.py")
gen = importlib.util.module_from_spec(spec)
sys.modules["gen"] = gen
spec.loader.exec_module(gen)

def svg(name):
    return gen.ui_svg(name).replace('stroke="#FFFFFF"', 'stroke="currentColor"').replace('fill="#FFFFFF"', 'fill="currentColor"').strip()

icons = {n: svg(n) for n in ("dpad_up", "dpad_down", "dpad_left", "dpad_right", "dpad_ok",
                            "back", "home", "menu", "mic", "play", "pause", "stop", "prev",
                            "next", "rewind", "fast_forward", "volume_mute", "channel_up",
                            "channel_down", "tv")}
# микрофон «закрытый»: тот же mic + перечёркивание
gen.ICONS["mic_off"] = list(gen.ICONS["mic"]) + [gen.s("M16.4 6.8 7.6 16.2", 1.8)]
icons["mic_off"] = gen.ui_svg("mic_off").replace('stroke="#FFFFFF"', 'stroke="currentColor"').strip()
icons["play_pause"] = ('<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 24 24" '
                       'fill="currentColor"><path d="M6.4 5.5 16.6 12 6.4 18.5Z"/>'
                       '<rect x="17.4" y="5.8" width="2.4" height="12.4" rx="1.2"/>'
                       '<rect x="20.2" y="5.8" width="2.4" height="12.4" rx="1.2"/></svg>')

TEMPLATE = r'''<!DOCTYPE html>
<html lang="ru">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1">
<title>ATV Remote — макет пульта</title>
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
  .phone { width:390px; height:800px; border-radius:30px; padding:10px;
           background:linear-gradient(150deg,#39445c,#151a26); box-shadow:0 24px 60px -20px #000, inset 0 0 0 1px #ffffff14; }
  .screen { width:100%; height:100%; border-radius:22px; background:linear-gradient(160deg,rgba(10,16,48,.95) 0%,rgba(22,53,140,.92) 60%,rgba(23,195,164,.78) 130%); padding:14px 14px 10px;
            display:flex; flex-direction:column; position:relative; overflow:hidden; }
  .statusbar { display:flex; justify-content:space-between; font-size:11px; color:#c9d3e6; padding:0 6px 8px; }
  .row { display:flex; gap:8px; align-items:center; margin-bottom:10px; }
  .spinner { flex:1; display:flex; justify-content:space-between; align-items:center; padding:8px 10px;
             background:#2b2b2b; border-radius:7px; font-size:14px; }
  .caret { color:var(--ink); font-size:11px; }
  .back { width:54px; padding:8px; background:#616161; border-radius:7px; display:grid; place-items:center; }
  .state { font-size:14px; color:var(--ink); padding:0 4px 10px; min-height:40px; }
  .row-icons { display:flex; gap:8px; margin-top:10px; }
  .row-icons > div { flex:1; height:58px; display:grid; place-items:center; border-radius:12px;
                     color:var(--ink); background:#3a3a3a; border:1px solid #8a8a8a;
                     box-shadow:inset 0 1px 0 #ffffff1a; }
  .row-icons > div:hover { background:#5a5a5a; border-color:#b0b0b0; }
  .row-icons > div:active { background:#747474; }
  .icon svg { width:30px; height:30px; display:block; }
  .tabs { display:flex; gap:8px; margin-bottom:12px; }
  .tab { flex:1; padding:11px 2px; background:#616161; border-radius:7px; text-align:center;
         font-size:12.5px; font-weight:600; cursor:pointer; }
  .tab.active { background:#7b7b7b; }
  .content { flex:1; display:grid; place-items:end center; padding-bottom:18px; position:relative; }
  .panel { display:none; width:100%; text-align:center; }
  .panel.active { display:block; }
  .dpad { display:flex; flex-direction:column; align-items:center; gap:6px; }
  .dpad-mid { display:flex; gap:6px; }
  .key { width:66px; height:58px; background:var(--chip); border-radius:11px; display:grid; place-items:center; color:var(--ink); }
  .key.ok { width:74px; }
  .key .icon svg { width:32px; height:32px; }
  /* Круглая кнопка микрофона по центру над D-pad */
  .mic { position:absolute; left:50%; bottom:345px; transform:translateX(-50%); width:90px; height:90px;
         display:grid; place-items:center; color:var(--ink); border-radius:50%;
         background:#3a3a3a; border:1px solid #8a8a8a; box-shadow:inset 0 1px 0 #ffffff1a; }
  .mic svg { width:64px; height:64px; }
  .mic .icon svg { width:30px; height:30px; }
  .trackpad { width:100%; height:100%; min-height:400px; background:#26343c; border-radius:16px; }
  .keyboard { display:flex; flex-direction:column; gap:10px; width:100%; }
  .keyboard .field { color:#b0bec5; font-size:15px; padding:8px 2px; border-bottom:1px solid #616161; }
  .keyboard .btn { padding:13px; background:#616161; border-radius:8px; text-align:center; font-size:13px; font-weight:600; }
  .pair { display:none; align-items:center; gap:8px; padding-top:12px; border-top:1px solid #ffffff10; margin-top:6px; }
  .pair.show { display:flex; }
  .pair .code { flex:1; color:#b0bec5; font-size:13px; border-bottom:1px solid #616161; padding:8px 2px; }
  .pair .act { background:#616161; border-radius:8px; padding:11px 14px; font-size:13px; font-weight:600; }
  .navbar { display:flex; justify-content:space-around; align-items:center; padding-top:10px; color:#c9d3e6; font-size:17px; }
  .media-grid { display:grid; grid-template-columns:repeat(3,1fr); gap:8px; width:100%; }
  .media-grid > div { height:58px; display:grid; place-items:center; border-radius:12px;
                      color:var(--ink); background:#3a3a3a; border:1px solid #8a8a8a; }
  .list-title { font-size:22px; font-weight:600; padding:16px 6px 6px; }
  .list-sub { font-size:12px; color:#b0bec5; padding:0 6px 14px; display:flex; justify-content:space-between; }
  .find { color:#8fd8ff; font-size:10px; }
  .tv-list { display:flex; flex-direction:column; gap:8px; }
  .tv-row { display:flex; align-items:center; gap:12px; padding:14px 12px; border-radius:12px;
            background:#3a3a3a; border:1px solid #8a8a8a; }
  .tv-row b { display:block; font-size:14px; }
  .tv-row small { color:#b0bec5; font-size:11px; }
  .tvico svg { width:26px; height:26px; display:block; }
  .list-actions { display:flex; gap:8px; margin-top:18px; }
  .list-actions > div { flex:1; padding:14px 4px; text-align:center; font-size:12px; font-weight:600;
                        border-radius:10px; background:#4a4a4a; cursor:pointer; }
  .list-hint { color:#90a4ae; font-size:11px; text-align:center; margin-top:14px; }
  .tost { display:none; background:#37474f; border:1px solid #90a4ae; border-radius:8px;
          padding:12px; text-align:center; margin-top:14px; font-size:12px; }
  .dlg { display:none; position:absolute; inset:0; background:#0008; place-items:center; }
  .dlg.show { display:grid; }
  .dlg-card { width:82%; border-radius:14px; background:#3c3c3c; padding:18px; }
  .dlg-title { font-size:17px; font-weight:600; margin-bottom:14px; }
  .dlg-field { border-bottom:1px solid #9e9e9e; padding:12px 2px; color:#cfd8dc; font-size:13px; }
  .dlg-btns { display:flex; justify-content:flex-end; gap:18px; margin-top:18px; color:#8fd8ff; font-size:12px; }
  .legend { color:var(--muted); font-size:12px; max-width:560px; text-align:center; }
  code { color:#8fd8ff; }
</style>
</head>
<body>
  <h1>ATV Remote — макет пульта</h1>
  <p class="hint">Как приложение выглядит на редроиде 5556 в портретной ориентации</p>
  <div class="toolbar">
    <button id="stateBtn" onclick="toggleState()">Состояние: Подключено</button>
    <button id="micBtn" onclick="toggleMic()">Микрофон: закрыт</button>
    <button id="screenBtn" onclick="toggleScreen()">Экран: Пульт</button>
  </div>
  <div class="phone"><div class="screen" id="screenRemote">
    <div class="statusbar"><span>21:08</span><span>&#9666; &#9632; &#9633;</span></div>
    <div class="row">
      <div class="spinner"><span>192.168.1.21</span><span class="caret">&#9660;</span></div>
      <div class="back">__ICON_BACK__</div>
    </div>
    <div class="state" id="stateText">Подключено</div>
    <div class="tabs">
      <div class="tab active" onclick="tab('dpad',this)">D-PAD</div>
      <div class="tab" onclick="tab('trackpad',this)">ТРЕКПАД</div>
      <div class="tab" onclick="tab('keyboard',this)">КЛАВИАТУРА</div>
      <div class="tab" onclick="tab('media',this)">МЕДИА</div>
    </div>
    <div class="content">
      <div class="panel active" id="dpad"><svg viewBox="0 0 300 300" width="300" height="300"><circle cx="150.0" cy="150.0" r="150.0" fill="#37474f"/><path d="M150.0 150.0 L256.1 43.9 A150.0 150.0 0 0 1 256.1 256.1 Z" fill="#546e7a"/><path d="M150.0 150.0 L256.1 256.1 A150.0 150.0 0 0 1 43.9 256.1 Z" fill="#546e7a"/><path d="M150.0 150.0 L43.9 256.1 A150.0 150.0 0 0 1 43.9 43.9 Z" fill="#546e7a"/><path d="M150.0 150.0 L43.9 43.9 A150.0 150.0 0 0 1 256.1 43.9 Z" fill="#546e7a"/><line x1="150.0" y1="150.0" x2="256.1" y2="43.9" stroke="#37474f" stroke-width="3"/><line x1="150.0" y1="150.0" x2="256.1" y2="256.1" stroke="#37474f" stroke-width="3"/><line x1="150.0" y1="150.0" x2="43.9" y2="256.1" stroke="#37474f" stroke-width="3"/><line x1="150.0" y1="150.0" x2="43.9" y2="43.9" stroke="#37474f" stroke-width="3"/><path d="M251.5 139.0 L262.5 150.0 M251.5 161.0 L262.5 150.0" stroke="#fff" stroke-width="4" fill="none"/><path d="M139.0 251.5 L150.0 262.5 M161.0 251.5 L150.0 262.5" stroke="#fff" stroke-width="4" fill="none"/><path d="M48.5 139.0 L37.5 150.0 M48.5 161.0 L37.5 150.0" stroke="#fff" stroke-width="4" fill="none"/><path d="M139.0 48.5 L150.0 37.5 M161.0 48.5 L150.0 37.5" stroke="#fff" stroke-width="4" fill="none"/><circle cx="150.0" cy="150.0" r="60.0" fill="#37474f"/><circle cx="150.0" cy="150.0" r="56.0" fill="#90a4ae"/></svg></div>
      <div class="panel" id="trackpad"><div class="trackpad"></div></div>
      <div class="panel" id="media"><div class="media-grid">
        <div class="icon" title="Предыдущий">__ICON_PREV__</div>
        <div class="icon" title="Перемотка назад">__ICON_REWIND__</div>
        <div class="icon" title="Стоп">__ICON_STOP__</div>
        <div class="icon" title="Play/Pause">__ICON_PLAY_PAUSE__</div>
        <div class="icon" title="Перемотка вперёд">__ICON_FAST_FORWARD__</div>
        <div class="icon" title="Следующий">__ICON_NEXT__</div>
        <div class="icon" title="Mute">__ICON_VOLUME_MUTE__</div>
        <div class="icon" title="Канал +">__ICON_CHANNEL_UP__</div>
        <div class="icon" title="Канал -">__ICON_CHANNEL_DOWN__</div>
      </div></div>
      <div class="panel" id="keyboard"><div class="keyboard">
        <div class="field">Ввод на ТВ: сюда прилетит текст с пульта</div>
        <div class="field">Текст для ТВ</div>
        <div class="btn">ОТПРАВИТЬ ТЕКСТ</div>
        <div class="btn">ENTER</div>
      </div></div>
      <div class="mic" id="micIcon">__ICON_MIC__</div>
    </div>
    <div class="pair" id="pair">
      <div class="code">Код с экрана ТВ (4 hex)</div>
      <div class="act">СОПРЯЧЬ</div>
    </div>
    <!-- Навигация под большой палец: BACK / HOME / PLAY-PAUSE, как в оригинале. -->
    <div class="row-icons">
      <div class="icon" title="Назад">__ICON_BACK__</div>
      <div class="icon" title="Домой">__ICON_HOME__</div>
      <div class="icon" title="Воспроизведение/пауза">__ICON_PLAY_PAUSE__</div>
    </div>
    <div class="navbar"><span>&#9666;</span><span>&#9675;</span><span>&#9633;</span></div>
  </div>
  <div class="screen" id="screenList" style="display:none">
    <div class="statusbar"><span>21:08</span><span>&#9666; &#9632; &#9633;</span></div>
    <div class="list-title">ATV Remote</div>
    <div class="list-sub">ТВ в сети <span class="find">● mDNS: _androidtvremote._tcp</span></div>
    <div class="tv-list">
      <div class="tv-row"><span class="tvico">__ICON_TV__</span><span><b>BigTV</b><small>192.168.1.22:6466</small></span></div>
      <div class="tv-row"><span class="tvico">__ICON_TV__</span><span><b>X3-21</b><small>192.168.1.21:6466</small></span></div>
      <div class="tv-row"><span class="tvico">__ICON_TV__</span><span><b>X3-24</b><small>192.168.1.24:6466</small></span></div>
    </div>
    <div class="list-actions">
      <div onclick="showAdd()">ДОБАВИТЬ ТВ</div>
      <div onclick="showLogMock()">ЛОГ ПРОТОКОЛА</div>
    </div>
    <div class="list-hint">Тап — открыть пульт · долгий тап — удалить</div>
    <div class="tost" id="toast">Удалено: X3-24</div>
    <div class="dlg" id="addDlg">
      <div class="dlg-card">
        <div class="dlg-title">Добавить ТВ</div>
        <div class="dlg-field">Имя</div>
        <div class="dlg-field">IP-адрес</div>
        <div class="dlg-field">6466</div>
        <div class="dlg-btns"><span onclick="hideAdd()">ОТМЕНА</span><span onclick="hideAdd()">OK</span></div>
      </div>
    </div>
    <div class="navbar"><span>&#9666;</span><span>&#9675;</span><span>&#9633;</span></div>
  </div></div>
  <p class="legend">Иконки — из <code>artifacts/tv_remote_icons.py</code>. Кнопки выше переключают состояние и вкладки; это макет, а не рабочий интерфейс.</p>
<script>
  let paired = true, micOpen = false;
  const micOn = `__ICON_MIC__`, micOff = `__ICON_MIC_OFF__`;
  function toggleState() {
    paired = !paired;
    document.getElementById('stateText').textContent = paired ? 'Подключено' : 'Нужно сопряжение: введите код с экрана ТВ';
    document.getElementById('pair').classList.toggle('show', !paired);
    const b = document.getElementById('stateBtn');
    b.textContent = 'Состояние: ' + (paired ? 'Подключено' : 'Сопряжение');
    b.classList.toggle('on', !paired);
  }
  function toggleMic() {
    micOpen = !micOpen;
    document.getElementById('micIcon').innerHTML = micOpen ? micOn : micOff;
    document.getElementById('micBtn').textContent = 'Микрофон: ' + (micOpen ? 'открыт' : 'закрыт');
  }
  function toggleScreen() {
    const remote = document.getElementById('screenRemote');
    const list = document.getElementById('screenList');
    const showList = remote.style.display !== 'none';
    remote.style.display = showList ? 'none' : 'flex';
    list.style.display = showList ? 'flex' : 'none';
    document.getElementById('screenBtn').textContent = 'Экран: ' + (showList ? 'Список ТВ' : 'Пульт');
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
out = ROOT / "artifacts/remote-mockup.html"
out.write_text(TEMPLATE, encoding="utf-8", newline="\n")
print("written:", out, len(TEMPLATE), "bytes")
