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
                            "back", "home", "menu", "mic", "play", "pause")}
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
  .screen { width:100%; height:100%; border-radius:22px; background:var(--screen); padding:14px 14px 10px;
            display:flex; flex-direction:column; position:relative; overflow:hidden; }
  .statusbar { display:flex; justify-content:space-between; font-size:11px; color:#c9d3e6; padding:0 6px 8px; }
  .row { display:flex; gap:8px; align-items:center; margin-bottom:10px; }
  .spinner { flex:1; display:flex; justify-content:space-between; align-items:center; padding:8px 10px;
             background:#2b2b2b; border-radius:7px; font-size:14px; }
  .caret { color:var(--ink); font-size:11px; }
  .back { width:54px; padding:8px; background:#616161; border-radius:7px; display:grid; place-items:center; }
  .state { font-size:14px; color:var(--ink); padding:0 4px 10px; min-height:40px; }
  .row-icons { display:flex; margin-bottom:10px; }
  .row-icons > div { flex:1; height:54px; display:grid; place-items:center; border-radius:9px; color:var(--ink); }
  .row-icons > div:hover { background:#ffffff12; }
  .icon svg { width:30px; height:30px; display:block; }
  .tabs { display:flex; gap:8px; margin-bottom:12px; }
  .tab { flex:1; padding:11px 2px; background:#616161; border-radius:7px; text-align:center;
         font-size:12.5px; font-weight:600; cursor:pointer; }
  .tab.active { background:#7b7b7b; }
  .content { flex:1; display:grid; place-items:center; position:relative; }
  .panel { display:none; }
  .panel.active { display:block; }
  .dpad { display:flex; flex-direction:column; align-items:center; gap:6px; }
  .dpad-mid { display:flex; gap:6px; }
  .key { width:66px; height:58px; background:var(--chip); border-radius:11px; display:grid; place-items:center; color:var(--ink); }
  .key.ok { width:74px; }
  .key .icon svg { width:32px; height:32px; }
  .mic { position:absolute; right:4px; top:50%; transform:translateY(-50%); width:56px; height:56px;
         display:grid; place-items:center; color:var(--ink); }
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
  </div>
  <div class="phone"><div class="screen">
    <div class="statusbar"><span>21:08</span><span>&#9666; &#9632; &#9633;</span></div>
    <div class="row">
      <div class="spinner"><span>192.168.1.21</span><span class="caret">&#9660;</span></div>
      <div class="back">__ICON_BACK__</div>
    </div>
    <div class="state" id="stateText">Подключено</div>
    <div class="row-icons">
      <div title="Домой">__ICON_HOME__</div>
      <div title="Назад">__ICON_BACK__</div>
      <div title="Воспроизведение/пауза">__ICON_PLAY_PAUSE__</div>
      <div title="Лог">__ICON_MENU__</div>
    </div>
    <div class="tabs">
      <div class="tab active" onclick="tab('dpad',this)">D-PAD</div>
      <div class="tab" onclick="tab('trackpad',this)">ТРЕКПАД</div>
      <div class="tab" onclick="tab('keyboard',this)">КЛАВИАТУРА</div>
    </div>
    <div class="content">
      <div class="panel active" id="dpad"><svg viewBox="0 0 220 220" width="220" height="220"><circle cx="110" cy="110" r="110" fill="#2b2b2b"/><path d="M110 110 L187.8 32.2 A110 110 0 0 1 187.8 187.8 Z" fill="#4a4a4a"/><path d="M110 110 L187.8 187.8 A110 110 0 0 1 32.2 187.8 Z" fill="#4a4a4a"/><path d="M110 110 L32.2 187.8 A110 110 0 0 1 32.2 32.2 Z" fill="#4a4a4a"/><path d="M110 110 L32.2 32.2 A110 110 0 0 1 187.8 32.2 Z" fill="#4a4a4a"/><line x1="110" y1="110" x2="187.8" y2="32.2" stroke="#212121" stroke-width="2"/><line x1="110" y1="110" x2="187.8" y2="187.8" stroke="#212121" stroke-width="2"/><line x1="110" y1="110" x2="32.2" y2="187.8" stroke="#212121" stroke-width="2"/><line x1="110" y1="110" x2="32.2" y2="32.2" stroke="#212121" stroke-width="2"/><path d="M166.5 84 L192.5 110 M166.5 136 L192.5 110" stroke="#fff" stroke-width="2" fill="none"/><path d="M84 166.5 L110 192.5 M136 166.5 L110 192.5" stroke="#fff" stroke-width="2" fill="none"/><path d="M53.5 84 L27.5 110 M53.5 136 L27.5 110" stroke="#fff" stroke-width="2" fill="none"/><path d="M84 53.5 L110 27.5 M136 53.5 L110 27.5" stroke="#fff" stroke-width="2" fill="none"/><circle cx="110" cy="110" r="45.8" fill="#2b2b2b"/><circle cx="110" cy="110" r="43.8" fill="#616161"/></svg></div>
      <div class="panel" id="trackpad"><div class="trackpad"></div></div>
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
