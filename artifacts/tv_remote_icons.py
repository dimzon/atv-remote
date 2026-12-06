#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-or-later
# -*- coding: utf-8 -*-
"""
tv_remote_icons.py — генератор полного комплекта иконок для пульта Android TV.

Что генерируется:
  * UI-набор        — 38 одноцветных иконок 24x24 (SVG + PNG по всем плотностям)
  * Иконка приложения — adaptive icon (background / foreground / monochrome),
                        legacy mipmap (квадрат + круг), иконка Play Store 512x512
  * TV banner       — 320x180 dp, все плотности (требование Google TV / Android TV)
  * Android-ассеты — VectorDrawable XML, mipmap-anydpi-v26, colors.xml, res/
  * Превью          — contact sheet PNG + HTML-галерея

Единственные зависимости для растрирования: cairosvg + Pillow.
Если их нет — скрипт всё равно сгенерирует SVG/XML (см. --no-png).

Использование:
    python tv_remote_icons.py                     # всё, в ./dist
    python tv_remote_icons.py --out build --no-png
    python tv_remote_icons.py --app-name "Remote TV" --tagline "Пульт для Android TV"
"""

from __future__ import annotations

import argparse
import math
import re
import re
import shutil
import zipfile
from dataclasses import dataclass, field
from pathlib import Path

# ---------------------------------------------------------------------------
# Константы сетки
# ---------------------------------------------------------------------------

GRID = 24.0          # базовая сетка UI-иконок (24dp)
STROKE = 1.8         # толщина штриха по умолчанию
SAFE = 2.0           # минимальный отступ от края

APP = 108.0          # холст adaptive icon (108dp, safe-зона 72dp)
WHITE = "#FFFFFF"

# Палитра приложения
BG_STOPS = [(0.0, "#0A1030"), (0.52, "#16358C"), (1.0, "#17C3A4")]
GLOW = "#8FD8FF"

DENSITIES = [("mdpi", 1.0), ("hdpi", 1.5), ("xhdpi", 2.0), ("xxhdpi", 3.0), ("xxxhdpi", 4.0)]


# ---------------------------------------------------------------------------
# Геометрические хелперы: всё возвращается как path data
# ---------------------------------------------------------------------------

def n(v: float) -> str:
    """Компактная запись числа (без хвостовых нулей)."""
    s = f"{v:.2f}".rstrip("0").rstrip(".")
    return "0" if s in ("-0", "") else s


def rr(x: float, y: float, w: float, h: float, r: float) -> str:
    """Скруглённый прямоугольник."""
    r = min(r, w / 2, h / 2)
    return (
        f"M{n(x + r)} {n(y)}H{n(x + w - r)}"
        f"A{n(r)} {n(r)} 0 0 1 {n(x + w)} {n(y + r)}"
        f"V{n(y + h - r)}"
        f"A{n(r)} {n(r)} 0 0 1 {n(x + w - r)} {n(y + h)}"
        f"H{n(x + r)}"
        f"A{n(r)} {n(r)} 0 0 1 {n(x)} {n(y + h - r)}"
        f"V{n(y + r)}"
        f"A{n(r)} {n(r)} 0 0 1 {n(x + r)} {n(y)}Z"
    )


def circ(cx: float, cy: float, r: float) -> str:
    return (
        f"M{n(cx - r)} {n(cy)}"
        f"a{n(r)} {n(r)} 0 1 0 {n(2 * r)} 0"
        f"a{n(r)} {n(r)} 0 1 0 {n(-2 * r)} 0Z"
    )


def poly(points, close: bool = True) -> str:
    d = "M" + "L".join(f"{n(x)} {n(y)}" for x, y in points)
    return d + ("Z" if close else "")


def star(cx: float, cy: float, ro: float, ri: float, points: int = 5, rot: float = -90.0) -> str:
    pts = []
    for i in range(points * 2):
        a = math.radians(rot + i * 180.0 / points)
        r = ro if i % 2 == 0 else ri
        pts.append((cx + r * math.cos(a), cy + r * math.sin(a)))
    return poly(pts)


def gear(cx: float, cy: float, ro: float, ri: float, teeth: int = 8,
         tooth_deg: float = 19.0) -> str:
    """Шестерёнка как полигон: впадины/зубья чередуются."""
    step = 360.0 / teeth
    pts = []
    for k in range(teeth):
        base = k * step - 90.0
        for ang, r in (
            (base - tooth_deg / 2, ro),
            (base + tooth_deg / 2, ro),
            (base + tooth_deg / 2, ri),
            (base + step - tooth_deg / 2, ri),
        ):
            a = math.radians(ang)
            pts.append((cx + r * math.cos(a), cy + r * math.sin(a)))
    return poly(pts)


def arc_open(cx: float, cy: float, r: float, a0: float, a1: float) -> str:
    """Незамкнутая дуга по часовой стрелке (углы в градусах, y вниз)."""
    p0 = (cx + r * math.cos(math.radians(a0)), cy + r * math.sin(math.radians(a0)))
    p1 = (cx + r * math.cos(math.radians(a1)), cy + r * math.sin(math.radians(a1)))
    large = 1 if (a1 - a0) % 360 > 180 else 0
    return f"M{n(p0[0])} {n(p0[1])}A{n(r)} {n(r)} 0 {large} 1 {n(p1[0])} {n(p1[1])}"


# ---------------------------------------------------------------------------
# Модель фигуры
# ---------------------------------------------------------------------------

@dataclass
class Sh:
    d: str
    fill: bool = False
    w: float | None = None

    def rounded(self, w: float = 0.8) -> "Sh":
        """Скруглить вершины заливки тонкой обводкой того же цвета."""
        self.w = w
        return self

    def svg(self, color: str, base: float) -> str:
        if self.fill:
            # у заливки обводка нужна только чтобы скруглить вершины (w задаётся вручную)
            if self.w:
                return (f'<path d="{self.d}" fill="{color}" stroke="{color}" '
                        f'stroke-width="{n(self.w)}" stroke-linejoin="round"/>')
            return f'<path d="{self.d}" fill="{color}"/>'
        sw = self.w if self.w is not None else base
        return (f'<path d="{self.d}" fill="none" stroke="{color}" stroke-width="{n(sw)}" '
                f'stroke-linecap="round" stroke-linejoin="round"/>')


def s(d: str, w: float | None = None) -> Sh:
    """Штриховая фигура."""
    return Sh(d, fill=False, w=w)


def f(d: str) -> Sh:
    """Залитая фигура."""
    return Sh(d, fill=True)


# ---------------------------------------------------------------------------
# Набор UI-иконок (сетка 24x24, отступ >= 2)
# ---------------------------------------------------------------------------

SPEAKER = "M3.6 9.7H6.9L11.2 5.7V18.3L6.9 14.3H3.6Z"

ICONS: dict[str, list[Sh]] = {
    # --- навигация / D-pad --------------------------------------------------
    "dpad_up":     [s("M6.6 14.4 12 8.9 17.4 14.4", 2.2)],
    "dpad_down":   [s("M6.6 9.6 12 15.1 17.4 9.6", 2.2)],
    "dpad_left":   [s("M14.4 6.6 8.9 12 14.4 17.4", 2.2)],
    "dpad_right":  [s("M9.6 6.6 15.1 12 9.6 17.4", 2.2)],
    "dpad_ok":     [s(circ(12, 12, 7.8), 1.7), f(circ(12, 12, 2.9))],
    "back":        [s("M18.4 17V12H6.4"), s("M9.6 8.6 6.4 12 9.6 15.4")],
    "home":        [s("M4.2 11.2 12 4.6 19.8 11.2"),
                    s("M6.7 9.5V19.4H17.3V9.5"),
                    s("M10.5 19.4V14.6H13.5V19.4", 1.6)],
    "menu":        [s("M4.6 7H19.4", 2.0), s("M4.6 12H19.4", 2.0), s("M4.6 17H19.4", 2.0)],
    "apps":        [f(rr(4.4, 4.4, 6.4, 6.4, 1.9)), f(rr(13.2, 4.4, 6.4, 6.4, 1.9)),
                    f(rr(4.4, 13.2, 6.4, 6.4, 1.9)), f(rr(13.2, 13.2, 6.4, 6.4, 1.9))],
    "more":        [f(circ(5.6, 12, 1.6)), f(circ(12, 12, 1.6)), f(circ(18.4, 12, 1.6))],

    # --- питание -----------------------------------------------------------
    "power":       [s(arc_open(12, 12.6, 7.2, -50, 230)), s("M12 3.6V11.2")],

    # --- звук --------------------------------------------------------------
    "volume_up":   [s(SPEAKER),
                    s("M13.7 9.4A4.1 4.1 0 0 1 13.7 14.6", 1.6),
                    s("M16.7 6.9A7.6 7.6 0 0 1 16.7 17.1", 1.6)],
    "volume_down": [s(SPEAKER), s("M13.7 9.4A4.1 4.1 0 0 1 13.7 14.6", 1.6)],
    "volume_mute": [s(SPEAKER), s("M13.9 9.7 18.5 14.3"), s("M18.5 9.7 13.9 14.3")],

    # --- транспорт ---------------------------------------------------------
    "play":        [f("M9.0 5.7 18.4 12 9.0 18.3Z").rounded(0.9)],
    "pause":       [f(rr(6.8, 5, 3.4, 14, 1.7)), f(rr(13.8, 5, 3.4, 14, 1.7))],
    "stop":        [f(rr(6.2, 6.2, 11.6, 11.6, 2.6))],
    "prev":        [f(rr(4.8, 5.8, 2.5, 12.4, 1.25)),
                    f("M19.4 6.5 10.6 12 19.4 17.5Z").rounded(0.9)],
    "next":        [f(rr(16.7, 5.8, 2.5, 12.4, 1.25)),
                    f("M4.6 6.5 13.4 12 4.6 17.5Z").rounded(0.9)],
    "rewind":      [f("M12.4 6.6 5.8 12 12.4 17.4Z").rounded(0.8),
                    f("M19.4 6.6 12.8 12 19.4 17.4Z").rounded(0.8)],
    "fast_forward": [f("M11.6 6.6 18.2 12 11.6 17.4Z").rounded(0.8),
                     f("M4.6 6.6 11.2 12 4.6 17.4Z").rounded(0.8)],
    "record":      [f(circ(12, 12, 4.9))],

    # --- каналы ------------------------------------------------------------
    "channel_up":  [s("M4.6 4.8H19.4", 2.0),
                    s("M12 8.4V18.6", 2.0),
                    s("M7.9 12.5 12 8.4 16.1 12.5", 2.0)],
    "channel_down": [s("M4.6 19.2H19.4", 2.0),
                     s("M12 15.6V5.4", 2.0),
                     s("M7.9 11.5 12 15.6 16.1 11.5", 2.0)],

    # --- экраны / источники ------------------------------------------------
    "tv":          [s(rr(2.8, 5.4, 18.4, 12.2, 2.4)), s("M12 17.6V20.6"),
                    s("M8.4 20.6H15.6", 1.6)],
    "cast":        [s(rr(2.8, 5.4, 18.4, 13.0, 2.4)),
                    f(circ(6.6, 15.6, 1.0)),
                    s("M6.6 12.4A3.2 3.2 0 0 1 9.8 15.6", 1.6),
                    s("M6.6 9.2A6.4 6.4 0 0 1 13.0 15.6", 1.6)],
    "input_source": [s(rr(2.8, 4.6, 18.4, 11.6, 2.4)),
                     s("M7.6 10.4H16.0"), s("M12.9 7.3 16.2 10.4 12.9 13.5"),
                     s("M8.8 20.2H15.2", 1.6)],

    # --- сервис / утилиты --------------------------------------------------
    "mic":         [s(rr(9.0, 3.4, 6.0, 10.6, 3.0)),
                    s("M5.9 11.4A6.1 6.1 0 0 0 18.1 11.4"),
                    s("M12 17.6V20.4"), s("M9.4 20.4H14.6", 1.6)],
    "keyboard":    [s(rr(2.6, 6.6, 18.8, 10.8, 2.4)),
                    f(circ(6.5, 10.0, 0.75)), f(circ(9.6, 10.0, 0.75)),
                    f(circ(12.7, 10.0, 0.75)), f(circ(15.8, 10.0, 0.75)),
                    f(circ(6.5, 13.0, 0.75)), f(circ(9.6, 13.0, 0.75)),
                    s("M12.6 13.4H17.4", 1.6)],
    "search":      [s(circ(10.8, 10.8, 5.4)), s("M14.9 14.9 19.4 19.4", 2.0)],
    "settings":    [s(gear(12, 12, 9.4, 6.9, teeth=8)), s(circ(12, 12, 3.1), 1.7)],
    "info":        [s(circ(12, 12, 8.0)), f(circ(12, 7.9, 1.05)), s("M12 11.1V16.6")],
    "subtitles":   [s(rr(2.6, 5.2, 18.8, 13.6, 2.6)),
                    s("M6.4 10.4H11.4", 1.6), s("M13.4 10.4H17.6", 1.6),
                    s("M6.4 13.8H10.2", 1.6), s("M12.2 13.8H17.6", 1.6)],
    "guide":       [s(rr(2.8, 4.2, 18.4, 15.6, 2.6)),
                    s("M2.8 8.7H21.2"), s("M9.3 8.7V19.8"),
                    s("M12.3 12.4H18.0", 1.6), s("M12.3 15.7H16.4", 1.6)],
    "gamepad":     [s(rr(2.4, 7.6, 19.2, 8.8, 4.4)),
                    s("M7.7 10.2V14.2", 1.8), s("M5.7 12.2H9.7", 1.8),
                    f(circ(15.9, 11.2, 1.1)), f(circ(18.0, 13.6, 1.1))],
    "mouse":       [s(rr(6.0, 3.4, 12.0, 16.8, 6.0)), s("M12 4.6V8.6", 1.6)],
    "star":        [f(star(12, 12.4, 9.2, 3.9)).rounded(1.0)],
    "timer":       [s(circ(12, 12, 8.0)), s("M12 7.3V12.3"), s("M12 12.3 15.3 14.2")],
}


# ---------------------------------------------------------------------------
# Иконка приложения (108dp)
# ---------------------------------------------------------------------------

def app_background_svg(defs_prefix: str = "") -> str:
    stops = "".join(
        f'<stop offset="{o}" stop-color="{c}"/>' for o, c in BG_STOPS
    )
    rings = "".join(
        f'<circle cx="88" cy="96" r="{r}" fill="none" stroke="#FFFFFF" '
        f'stroke-opacity="{op}" stroke-width="1.6"/>'
        for r, op in ((26, 0.10), (40, 0.07), (54, 0.05))
    )
    return (
        f'<defs>'
        f'<linearGradient id="{defs_prefix}bg" x1="6" y1="2" x2="102" y2="106" '
        f'gradientUnits="userSpaceOnUse">{stops}</linearGradient>'
        f'<radialGradient id="{defs_prefix}glow" cx="0.26" cy="0.16" r="0.8">'
        f'<stop offset="0" stop-color="{GLOW}" stop-opacity="0.42"/>'
        f'<stop offset="1" stop-color="{GLOW}" stop-opacity="0"/>'
        f'</radialGradient>'
        f'</defs>'
        f'<rect width="108" height="108" fill="url(#{defs_prefix}bg)"/>'
        f'<rect width="108" height="108" fill="url(#{defs_prefix}glow)"/>'
        f'{rings}'
    )


def app_foreground_shapes(color: str = WHITE) -> str:
    """Корпус пульта + крестовина + OK-кнопка + питание. Всё внутри safe-зоны."""
    body = s(rr(37.5, 17.0, 33.0, 74.0, 14.5), 6.4)
    cross_v = Sh(rr(51.0, 28.6, 6.0, 18.4, 3.0), fill=True)
    cross_h = Sh(rr(44.8, 34.8, 18.4, 6.0, 3.0), fill=True)
    ok_bar = Sh(rr(49.4, 53.2, 9.2, 4.4, 2.2), fill=True)
    pwr_arc = s(arc_open(54, 73.0, 7.0, -50, 230), 4.6)
    pwr_stem = s("M54 65.6V73.0", 4.6)
    return "".join(
        sh.svg(color, 1.0) for sh in (body, cross_v, cross_h, ok_bar, pwr_arc, pwr_stem)
    )


def app_monochrome_shapes() -> str:
    """Слой monochrome (Android 13+): плоский силуэт, цвет задаёт система."""
    body = s(rr(37.5, 17.0, 33.0, 74.0, 14.5), 6.4)
    cross_v = Sh(rr(51.0, 28.6, 6.0, 18.4, 3.0), fill=True)
    cross_h = Sh(rr(44.8, 34.8, 18.4, 6.0, 3.0), fill=True)
    ok_bar = Sh(rr(49.4, 53.2, 9.2, 4.4, 2.2), fill=True)
    pwr_arc = s(arc_open(54, 73.0, 7.0, -50, 230), 4.6)
    pwr_stem = s("M54 65.6V73.0", 4.6)
    return "".join(sh.svg(WHITE, 1.0) for sh in (body, cross_v, cross_h, ok_bar, pwr_arc, pwr_stem))


def app_full_svg(mask: str = "squircle") -> str:
    """Готовая (не adaptive) иконка: фон по маске + передний план сверху."""
    if mask == "circle":
        clip = f'<clipPath id="m"><path d="{circ(54, 54, 54)}"/></clipPath>'
    else:
        clip = f'<clipPath id="m"><path d="{rr(0, 0, 108, 108, 25)}"/></clipPath>'
    return (
        f'<svg xmlns="http://www.w3.org/2000/svg" width="108" height="108" '
        f'viewBox="0 0 108 108" fill="none">'
        f'<defs>{clip}</defs>'
        f'<g clip-path="url(#m)">{app_background_svg()}</g>'
        # Тот же поворот/масштаб, что в ic_launcher_foreground.xml: без него
        # legacy-иконка расходится с adaptive на Android 8+.
        f'<g transform="translate(54,54) rotate(30) scale(1.2) translate(-54,-54)">'
        f'{app_foreground_shapes()}'
        f'</g>'
        f'</svg>'
    )


def app_foreground_svg(color: str = WHITE) -> str:
    return (f'<svg xmlns="http://www.w3.org/2000/svg" width="108" height="108" '
            f'viewBox="0 0 108 108" fill="none">{app_foreground_shapes(color)}</svg>')


def app_background_only_svg() -> str:
    return (f'<svg xmlns="http://www.w3.org/2000/svg" width="108" height="108" '
            f'viewBox="0 0 108 108" fill="none">{app_background_svg()}</svg>')


def app_monochrome_svg() -> str:
    return (f'<svg xmlns="http://www.w3.org/2000/svg" width="108" height="108" '
            f'viewBox="0 0 108 108" fill="none">{app_monochrome_shapes()}</svg>')


# ---------------------------------------------------------------------------
# SVG-документы UI-иконок
# ---------------------------------------------------------------------------

def ui_svg(name: str, color: str = WHITE) -> str:
    body = "".join(sh.svg(color, STROKE) for sh in ICONS[name])
    return (f'<svg xmlns="http://www.w3.org/2000/svg" width="24" height="24" '
            f'viewBox="0 0 24 24" fill="none">{body}</svg>')


def ui_svg_templated(name: str) -> str:
    """Версия для веба: цвет через currentColor."""
    body = "".join(sh.svg("currentColor", STROKE) for sh in ICONS[name])
    return (f'<svg xmlns="http://www.w3.org/2000/svg" width="24" height="24" '
            f'viewBox="0 0 24 24" fill="none">{body}</svg>')


# ---------------------------------------------------------------------------
# Android VectorDrawable
# ---------------------------------------------------------------------------


ARITY = {"M": 2, "L": 2, "H": 1, "V": 1, "A": 7, "C": 6, "S": 4, "Q": 4, "T": 2}


def explicit(d: str) -> str:
    """Разворачивает неявные повторы команд (M x y x y -> M x y L x y): так надёжнее для AAPT."""
    toks = re.findall(r"[A-Za-z]|-?\d*\.?\d+", d)
    out, cur, vals = [], None, []

    def flush():
        nonlocal vals
        if cur and vals:
            k = ARITY[cur.upper()]
            for i in range(0, len(vals) - k + 1, k):
                cmd = cur if i == 0 else ("L" if cur == "M" else "l" if cur == "m" else cur)
                out.append(cmd + " " + " ".join(vals[i:i + k]))
        vals = []

    for tk in toks:
        if tk.isalpha():
            flush()
            cur = None if tk.upper() == "Z" else tk
            if tk.upper() == "Z":
                out.append("Z")
        else:
            vals.append(tk)
    flush()
    return " ".join(out)



ARITY = {"M": 2, "L": 2, "H": 1, "V": 1, "A": 7, "C": 6, "S": 4, "Q": 4, "T": 2}


def explicit(d: str) -> str:
    """Разворачивает неявные повторы команд (M x y x y -> M x y L x y): так надёжнее для AAPT."""
    toks = re.findall(r"[A-Za-z]|-?\d*\.?\d+", d)
    out, cur, vals = [], None, []

    def flush():
        nonlocal vals
        if cur and vals:
            k = ARITY[cur.upper()]
            for i in range(0, len(vals) - k + 1, k):
                cmd = cur if i == 0 else ("L" if cur == "M" else "l" if cur == "m" else cur)
                out.append(cmd + " " + " ".join(vals[i:i + k]))
        vals = []

    for tk in toks:
        if tk.isalpha():
            flush()
            cur = None if tk.upper() == "Z" else tk
            if tk.upper() == "Z":
                out.append("Z")
        else:
            vals.append(tk)
    flush()
    return " ".join(out)


VD_HEAD = ('<vector xmlns:android="http://schemas.android.com/apk/res/android" '
           'android:width="{w}dp" android:height="{h}dp" '
           'android:viewportWidth="{vw}" android:viewportHeight="{vh}"{extra}')


def vector_drawable(name: str, tint: str = "?attr/colorControlNormal") -> str:
    paths = []
    for sh in ICONS[name]:
        if sh.fill:
            paths.append(f'    <path\n        android:fillColor="#FFFFFF"\n'
                         f'        android:pathData="{explicit(sh.d)}"/>')
        else:
            sw = sh.w if sh.w is not None else STROKE
            paths.append(
                f'    <path\n'
                f'        android:fillColor="@android:color/transparent"\n'
                f'        android:strokeColor="#FFFFFF"\n'
                f'        android:strokeWidth="{n(sw)}"\n'
                f'        android:strokeLineCap="round"\n'
                f'        android:strokeLineJoin="round"\n'
                f'        android:pathData="{explicit(sh.d)}"/>'
            )
    head = VD_HEAD.format(w="24", h="24", vw="24", vh="24",
                          extra=f'\n    android:tint="{tint}"') + ">"
    return ('<?xml version="1.0" encoding="utf-8"?>\n' + head + "\n"
            + "\n".join(paths) + "\n</vector>\n")


def vector_from_shapes(shapes: list[Sh], viewport: float = 108.0, size: int = 108) -> str:
    paths = []
    for sh in shapes:
        if sh.fill:
            paths.append(f'    <path\n        android:fillColor="#FFFFFF"\n'
                         f'        android:pathData="{explicit(sh.d)}"/>')
        else:
            sw = sh.w if sh.w is not None else STROKE
            paths.append(
                f'    <path\n'
                f'        android:fillColor="@android:color/transparent"\n'
                f'        android:strokeColor="#FFFFFF"\n'
                f'        android:strokeWidth="{n(sw)}"\n'
                f'        android:strokeLineCap="round"\n'
                f'        android:strokeLineJoin="round"\n'
                f'        android:pathData="{explicit(sh.d)}"/>'
            )
    head = VD_HEAD.format(w=size, h=size, vw=n(viewport), vh=n(viewport), extra="") + ">"
    return ('<?xml version="1.0" encoding="utf-8"?>\n' + head + "\n"
            + "\n".join(paths) + "\n</vector>\n")


def launcher_background_drawable() -> str:
    """Фон adaptive-иконки как VectorDrawable (градиент + кольца)."""
    stops = "".join(f'\n            <item android:offset="{o}" android:color="{c}"/>'
                    for o, c in BG_STOPS)
    return f'''<?xml version="1.0" encoding="utf-8"?>
<vector xmlns:android="http://schemas.android.com/apk/res/android"
    xmlns:aapt="http://schemas.android.com/aapt"
    android:width="108dp"
    android:height="108dp"
    android:viewportWidth="108"
    android:viewportHeight="108">
    <path android:pathData="M0,0h108v108h-108z">
        <aapt:attr name="android:fillColor">
            <gradient
                android:type="linear"
                android:startX="6"
                android:startY="2"
                android:endX="102"
                android:endY="106">{stops}
            </gradient>
        </aapt:attr>
    </path>
    <path
        android:fillColor="#00000000"
        android:strokeColor="#1AFFFFFF"
        android:strokeWidth="1.6"
        android:pathData="{circ(88, 96, 40)}"/>
    <path
        android:fillColor="#00000000"
        android:strokeColor="#12FFFFFF"
        android:strokeWidth="1.6"
        android:pathData="{circ(88, 96, 54)}"/>
</vector>
'''


# ---------------------------------------------------------------------------
# Растеризация
# ---------------------------------------------------------------------------

def _cairosvg():
    try:
        import cairosvg  # noqa: WPS433
        return cairosvg
    except Exception:  # pragma: no cover
        return None


def render(svg: str, out: Path, w: int, h: int | None = None) -> bool:
    cairosvg = _cairosvg()
    if cairosvg is None:
        return False
    out.parent.mkdir(parents=True, exist_ok=True)
    cairosvg.svg2png(bytestring=svg.encode("utf-8"), write_to=str(out),
                     output_width=w, output_height=h or w)
    return True


# ---------------------------------------------------------------------------
# TV banner (320x180 dp) + превью — на Pillow
# ---------------------------------------------------------------------------

def _find_font(bold: bool) -> str | None:
    import os
    names = (["seguisb.ttf", "segoeuib.ttf", "arialbd.ttf", "calibrib.ttf", "DejaVuSans-Bold.ttf"]
             if bold else
             ["segoeui.ttf", "arial.ttf", "calibri.ttf", "DejaVuSans.ttf"])
    roots = [Path(os.environ.get("WINDIR", "C:/Windows")) / "Fonts",
             Path("/usr/share/fonts"), Path("/System/Library/Fonts"),
             Path.home() / ".fonts"]
    for r in roots:
        for nm in names:
            p = r / nm
            if p.exists():
                return str(p)
    for r in (Path("/usr/share/fonts"),):
        if r.exists():
            for p in r.rglob("*.ttf"):
                if "Bold" in p.name and bold or (not bold and "Regular" in p.name):
                    return str(p)
    return None


def _font(size: int, bold: bool = False):
    from PIL import ImageFont
    path = _find_font(bold)
    if path:
        try:
            return ImageFont.truetype(path, size)
        except Exception:
            pass
    try:
        return ImageFont.load_default(size)
    except Exception:  # Pillow < 10.1
        return ImageFont.load_default()


def _grad(size: tuple[int, int], top: str, bottom: str):
    from PIL import Image
    w, h = size
    grad = Image.new("RGB", (1, h))
    tr, tg, tb = int(top[1:3], 16), int(top[3:5], 16), int(top[5:7], 16)
    br, bg_, bb = int(bottom[1:3], 16), int(bottom[3:5], 16), int(bottom[5:7], 16)
    px = grad.load()
    for y in range(h):
        t = y / max(1, h - 1)
        px[0, y] = (int(tr + (br - tr) * t), int(tg + (bg_ - tg) * t), int(tb + (bb - tb) * t))
    return grad.resize((w, h))


def _glow(size: tuple[int, int], cx: float, cy: float, r: float,
          color: tuple[int, int, int], alpha: int):
    """Мягкое радиальное свечение: рисуем в низком разрешении и растягиваем."""
    from PIL import Image
    w, h = 120, max(1, int(120 * size[1] / size[0]))
    small = Image.new("RGBA", (w, h), (0, 0, 0, 0))
    px = small.load()
    ccx, ccy, rad = cx * w, cy * h, r * w
    for y in range(h):
        for x in range(w):
            d = math.hypot(x - ccx, y - ccy) / rad
            if d < 1.0:
                px[x, y] = (*color, int(alpha * (1.0 - d) ** 2.2))
    return small.resize(size, Image.LANCZOS)


def build_banner(out: Path, width: int, height: int, app_name: str, tagline: str,
                 logo_png: Path | None = None) -> bool:
    try:
        from PIL import Image, ImageDraw
    except Exception:
        return False
    try:
        sys_font_bold = _font(1, True)
    except Exception:
        sys_font_bold = None

    k = width / 320.0
    S = 2  # суперсэмплинг
    W, H = int(width * S), int(height * S)
    img = _grad((W, H), "#070B1A", "#14275C").convert("RGBA")

    # мягкие свечения вместо жёстких геометрических пятен
    img.alpha_composite(_glow((W, H), 0.10, 0.02, 0.85, (58, 128, 255), 78))
    img.alpha_composite(_glow((W, H), 1.02, 1.05, 1.15, (23, 195, 164), 44))
    img.alpha_composite(_glow((W, H), 0.72, 0.45, 0.55, (110, 90, 255), 26))
    draw = ImageDraw.Draw(img)

    # логотип
    logo_px = int(84 * k * S)
    lx, ly = int(34 * k * S), int((height - 84 * k) / 2 * S)
    if logo_png and logo_png.exists():
        logo = Image.open(logo_png).convert("RGBA").resize((logo_px, logo_px), Image.LANCZOS)
        # мягкая тень
        shadow = Image.new("RGBA", (logo_px, logo_px), (0, 0, 0, 0))
        shadow.paste((4, 8, 22, 150), (0, 0), logo.split()[3])
        img.alpha_composite(shadow, (lx, ly + int(4 * k * S)))
        img.alpha_composite(logo, (lx, ly))

    # текст
    tx = int((34 + 84 + 22) * k * S)
    fb = _font(int(30 * k * S), True)
    ft = _font(int(13.5 * k * S), False)
    draw.text((tx, int(H * 0.40)), app_name, font=fb, fill=(255, 255, 255, 255), anchor="lm")
    draw.text((tx, int(H * 0.585)), tagline, font=ft, fill=(150, 175, 220, 255), anchor="lm")
    # тонкая акцентная линия
    draw.rounded_rectangle([tx, int(H * 0.70), tx + int(34 * k * S), int(H * 0.70) + max(2, int(3 * k * S))],
                           radius=int(2 * k * S), fill=(23, 195, 164, 210))

    out.parent.mkdir(parents=True, exist_ok=True)
    img.resize((width, height), Image.LANCZOS).convert("RGB").save(out)
    return True


def build_contact_sheet(out: Path, cols: int = 7, cell: int = 150, scale: int = 2) -> bool:
    """Один PNG: все иконки на тёмном фоне + превью иконки приложения."""
    try:
        from PIL import Image, ImageDraw
    except Exception:
        return False
    cairosvg = _cairosvg()
    if cairosvg is None:
        return False

    names = list(ICONS)
    rows = math.ceil(len(names) / cols)
    pad = 28
    head = 96
    icon_px = 56
    W = cols * cell + pad * 2
    H = head + rows * cell + pad + 240
    img = Image.new("RGBA", (W, H), (10, 14, 26, 255))
    ov = Image.new("RGBA", (W, H), (0, 0, 0, 0))
    od = ImageDraw.Draw(ov)
    draw = ImageDraw.Draw(img)
    f_title = _font(26, True)
    f_lbl = _font(13, False)
    f_small = _font(12, False)
    draw.text((pad, 34), "Android TV Remote — icon set", font=f_title, fill=(255, 255, 255, 255))
    draw.text((pad, 66), f"UI {len(names)} icons · 24dp · app icon · TV banner", font=f_small,
              fill=(130, 150, 190, 255))

    for i, nm in enumerate(names):
        cx = pad + (i % cols) * cell
        cy = head + (i // cols) * cell
        od.rounded_rectangle([cx + 6, cy + 4, cx + cell - 6, cy + cell - 18],
                             radius=14, fill=(255, 255, 255, 10), outline=(255, 255, 255, 26))
        png = cairosvg.svg2png(bytestring=ui_svg(nm).encode(), output_width=icon_px * 2,
                               output_height=icon_px * 2)
        import io
        icon = Image.open(io.BytesIO(png)).convert("RGBA").resize((icon_px, icon_px), Image.LANCZOS)
        img.alpha_composite(icon, (cx + (cell - icon_px) // 2, cy + 20))
        label = nm.replace("_", " ")
        tw = draw.textlength(label, font=f_lbl)
        draw.text((cx + (cell - tw) / 2, cy + cell - 44), label, font=f_lbl,
                  fill=(170, 190, 220, 255))

    img.alpha_composite(ov)
    draw = ImageDraw.Draw(img)

    # --- превью иконки приложения ---
    y0 = head + rows * cell + 6
    draw.line([(pad, y0), (W - pad, y0)], fill=(255, 255, 255, 22))
    draw.text((pad, y0 + 18), "App icon", font=_font(17, True), fill=(255, 255, 255, 255))

    full = app_full_svg("squircle")
    for idx, size in enumerate((128, 96, 64, 48)):
        png = cairosvg.svg2png(bytestring=full.encode(), output_width=size * scale,
                              output_height=size * scale)
        import io
        ic = Image.open(io.BytesIO(png)).convert("RGBA").resize((size, size), Image.LANCZOS)
        x = pad + idx * 160
        img.alpha_composite(ic, (x, y0 + 52))
        draw.text((x, y0 + 52 + size + 6), f"{size}px", font=f_small, fill=(130, 150, 190, 255))

    # monochrome preview
    mono = app_monochrome_svg()
    png = cairosvg.svg2png(bytestring=mono.encode(), output_width=(72 * scale), output_height=(72 * scale))
    import io
    mi = Image.open(io.BytesIO(png)).convert("RGBA").resize((72, 72), Image.LANCZOS)
    img.alpha_composite(mi, (pad + 4 * 160, y0 + 74))
    draw.text((pad + 4 * 160, y0 + 152), "monochrome", font=f_small, fill=(130, 150, 190, 255))

    out.parent.mkdir(parents=True, exist_ok=True)
    img.convert("RGB").save(out)
    return True


# ---------------------------------------------------------------------------
# HTML-галерея
# ---------------------------------------------------------------------------

def build_gallery(out: Path, app_name: str) -> None:
    cards = "\n".join(
        f'      <figure class="card"><img src="../svg/ui/{nm}.svg" alt="{nm}">'
        f'<figcaption>{nm}</figcaption></figure>'
        for nm in ICONS
    )
    html = f"""<!DOCTYPE html>
<html lang="ru">
<head>
<meta charset="utf-8">
<title>{app_name} — icon set</title>
<style>
  :root {{ color-scheme: dark; }}
  * {{ box-sizing: border-box; }}
  body {{
    margin: 0; padding: 48px 40px 72px;
    background: radial-gradient(120% 80% at 50% 0%, #14203c 0%, #0a0e1a 60%, #070a12 100%);
    color: #eaf0fb; font-family: "Segoe UI", Inter, system-ui, sans-serif;
  }}
  header {{ display: flex; align-items: center; gap: 28px; max-width: 1160px; margin: 0 auto 44px; }}
  header img {{ width: 108px; height: 108px; border-radius: 24px;
    box-shadow: 0 18px 40px -12px rgba(0,0,0,.9), 0 0 0 1px rgba(255,255,255,.06); }}
  h1 {{ font-size: 30px; margin: 0 0 6px; letter-spacing: -.02em; }}
  p.sub {{ margin: 0; color: #8fa3c6; font-size: 14px; }}
  h2 {{ max-width: 1160px; margin: 40px auto 18px; font-size: 13px; letter-spacing: .14em;
    text-transform: uppercase; color: #6f87ad; font-weight: 600; }}
  .grid {{ max-width: 1160px; margin: 0 auto; display: grid; gap: 14px;
    grid-template-columns: repeat(auto-fill, minmax(124px, 1fr)); }}
  .card {{ margin: 0; display: flex; flex-direction: column; align-items: center; gap: 14px;
    padding: 22px 10px 16px; border-radius: 18px; background: rgba(255,255,255,.035);
    border: 1px solid rgba(255,255,255,.06); transition: .18s; }}
  .card:hover {{ background: rgba(255,255,255,.075); transform: translateY(-2px);
    border-color: rgba(120,180,255,.35); }}
  .card img {{ width: 44px; height: 44px; }}
  figcaption {{ font: 500 11.5px/1 ui-monospace, "Cascadia Mono", monospace; color: #93a7c9; }}
</style>
</head>
<body>
<header>
  <img src="../svg/app/ic_launcher.svg" alt="{app_name}">
  <div>
    <h1>{app_name}</h1>
    <p class="sub">{len(ICONS)} UI icons · 24dp grid · adaptive launcher icon · TV banner 320×180dp</p>
  </div>
</header>
<h2>UI icons</h2>
<div class="grid">
{cards}
</div>
</body>
</html>
"""
    out.parent.mkdir(parents=True, exist_ok=True)
    out.write_text(html, encoding="utf-8")


# ---------------------------------------------------------------------------
# Сборка
# ---------------------------------------------------------------------------

README = """# {app_name} — иконки для пульта Android TV

Сгенерировано `tv_remote_icons.py` (SVG + Python, без дизайн-редактора).
Чтобы изменить что-либо — правьте скрипт и запускайте заново: результат детерминирован.

## Что внутри

| Папка | Содержимое |
|---|---|
| `svg/ui/` | {count} UI-иконок, сетка 24×24, штрих {stroke}, `currentColor`-версии |
| `svg/app/` | `ic_launcher.svg`, `ic_launcher_foreground.svg`, `ic_launcher_background.svg`, `ic_launcher_monochrome.svg`, `tv_banner.svg` |
| `png/ui/drawable-*` | те же иконки в px по плотностям: 24 / 36 / 48 / 72 / 96 |
| `png/app/mipmap-*` | legacy launcher 48/72/96/144/192 (квадрат и круг) |
| `png/app/play_store_icon_512.png` | иконка для магазина |
| `png/app/banner/drawable-*` | TV banner 320×180dp во всех плотностях |
| `android/res/` | готовый res-дерево: VectorDrawable, `mipmap-anydpi-v26`, `values/colors.xml` |
| `preview/` | contact sheet + HTML-галерея |

## Установка в проект

```bash
cp -r android/res/*  app/src/main/res/
```

`android/res/drawable/ic_*.xml` — это VectorDrawable (24dp), красятся через
`android:tint` / `?attr/colorControlNormal`, поэтому один файл заменяет 5 PNG.

В манифесте:

```xml
<application
    android:icon="@mipmap/ic_launcher"
    android:roundIcon="@mipmap/ic_launcher_round"
    android:banner="@drawable/tv_banner">
```

Для Android TV баннер обязателен для показа в лончере (320×180dp, xhdpi+).
Иконка 512×512 из `png/app/` — для Google Play Console.

## Перегенерация

```bash
pip install cairosvg pillow
python tv_remote_icons.py --out dist --app-name "{app_name}" --tagline "{tagline}"
python tv_remote_icons.py --no-png          # только SVG + XML, без зависимостей
python tv_remote_icons.py --icons play,power,mic
```

## Принципы набора

* одна сетка 24×24, отступ ≥ 2dp, штрих {stroke}dp, round cap/join — иконки не «пляшут» в ряду;
* сплошная заливка только у «физических» объектов (play, stop, record, star, apps, центр D-pad);
* имена = `ic_<snake_case>.xml`, совпадают с Material-конвенцией;
* цвет не зашит в UI-иконки (кроме белых PNG) — красьте в рантайме.
"""


def main() -> int:
    ap = argparse.ArgumentParser(description="Генератор иконок пульта Android TV")
    ap.add_argument("--out", default="dist", help="папка результата (по умолчанию dist)")
    ap.add_argument("--app-name", default="TV Remote", help="название приложения")
    ap.add_argument("--tagline", default="Пульт для Android TV", help="подпись на баннере")
    ap.add_argument("--no-png", action="store_true", help="только SVG/XML (без cairosvg)")
    ap.add_argument("--icons", default="", help="подмножество имён через запятую")
    ap.add_argument("--no-zip", action="store_true", help="не упаковывать в zip")
    args = ap.parse_args()

    out = Path(args.out).resolve()
    if out.exists():
        shutil.rmtree(out)
    names = list(ICONS)
    if args.icons:
        want = [x.strip() for x in args.icons.split(",") if x.strip()]
        unknown = [x for x in want if x not in ICONS]
        if unknown:
            print("!! неизвестные иконки:", ", ".join(unknown))
            return 2
        names = want

    dirs = {k: out / v for k, v in {
        "svg_ui": "svg/ui", "svg_app": "svg/app",
        "png_ui": "png/ui", "png_app": "png/app", "png_banner": "png/app/banner",
        "res": "android/res", "preview": "preview",
    }.items()}
    for d in dirs.values():
        d.mkdir(parents=True, exist_ok=True)

    # --- SVG -------------------------------------------------------------
    for nm in names:
        (dirs["svg_ui"] / f"{nm}.svg").write_text(ui_svg(nm), encoding="utf-8")
        (dirs["svg_ui"] / f"{nm}.currentColor.svg").write_text(ui_svg_templated(nm), encoding="utf-8")

    (dirs["svg_app"] / "ic_launcher.svg").write_text(app_full_svg("squircle"), encoding="utf-8")
    (dirs["svg_app"] / "ic_launcher_round.svg").write_text(app_full_svg("circle"), encoding="utf-8")
    (dirs["svg_app"] / "ic_launcher_foreground.svg").write_text(app_foreground_svg(), encoding="utf-8")
    (dirs["svg_app"] / "ic_launcher_background.svg").write_text(app_background_only_svg(), encoding="utf-8")
    (dirs["svg_app"] / "ic_launcher_monochrome.svg").write_text(app_monochrome_svg(), encoding="utf-8")
    (dirs["svg_app"] / "tv_banner.svg").write_text(
        '<svg xmlns="http://www.w3.org/2000/svg" width="320" height="180" '
        'viewBox="0 0 320 180"><rect width="320" height="180" fill="#0B1226"/></svg>',
        encoding="utf-8")  # плейсхолдер, реальный баннер — PNG (текст)

    # --- Android XML ------------------------------------------------------
    res = dirs["res"]
    (res / "drawable").mkdir(exist_ok=True)
    (res / "mipmap-anydpi-v26").mkdir(exist_ok=True)
    (res / "values").mkdir(exist_ok=True)
    for nm in names:
        (res / "drawable" / f"ic_{nm}.xml").write_text(vector_drawable(nm), encoding="utf-8")
    (res / "drawable" / "ic_launcher_monochrome.xml").write_text(
        vector_from_shapes([
            Sh(rr(37.5, 17.0, 33.0, 74.0, 14.5), False, 6.4),
            Sh(rr(51.0, 28.6, 6.0, 18.4, 3.0), True),
            Sh(rr(44.8, 34.8, 18.4, 6.0, 3.0), True),
            Sh(rr(49.4, 53.2, 9.2, 4.4, 2.2), True),
            Sh(arc_open(54, 73.0, 7.0, -50, 230), False, 4.6),
            Sh("M54 65.6V73.0", False, 4.6),
        ]), encoding="utf-8")
    (res / "drawable" / "ic_launcher_background.xml").write_text(
        launcher_background_drawable(), encoding="utf-8")
    adaptive = """<?xml version="1.0" encoding="utf-8"?>
<adaptive-icon xmlns:android="http://schemas.android.com/apk/res/android">
    <background android:drawable="@drawable/ic_launcher_background"/>
    <foreground android:drawable="@mipmap/ic_launcher_foreground"/>
    <monochrome android:drawable="@drawable/ic_launcher_monochrome"/>
</adaptive-icon>
"""
    (res / "mipmap-anydpi-v26" / "ic_launcher.xml").write_text(adaptive, encoding="utf-8")
    (res / "mipmap-anydpi-v26" / "ic_launcher_round.xml").write_text(adaptive, encoding="utf-8")
    colors = ('<?xml version="1.0" encoding="utf-8"?>\n<resources>\n'
              + "".join(f'    <color name="ic_launcher_bg{i}">{c}</color>\n'
                        for i, (_, c) in enumerate(BG_STOPS))
              + '    <color name="ic_launcher_mark">#FFFFFF</color>\n</resources>\n')
    (res / "values" / "colors.xml").write_text(colors, encoding="utf-8")

    # --- PNG --------------------------------------------------------------
    png_ok = not args.no_png and _cairosvg() is not None
    if not args.no_png and not png_ok:
        print("!! cairosvg недоступен — PNG пропущены (pip install cairosvg)")

    if png_ok:
        ui_total = 0
        for dname, f in DENSITIES:
            ddir = dirs["png_ui"] / f"drawable-{dname}"
            ddir.mkdir(parents=True, exist_ok=True)
            for nm in names:
                render(ui_svg(nm), ddir / f"ic_{nm}.png", int(round(24 * f)))
                ui_total += 1
        print(f"  UI PNG: {ui_total}")

        # legacy launcher
        for mask, base in (("squircle", "ic_launcher"), ("circle", "ic_launcher_round")):
            svg = app_full_svg(mask)
            for dname, f in DENSITIES:
                ddir = dirs["png_app"] / f"mipmap-{dname}"
                ddir.mkdir(parents=True, exist_ok=True)
                render(svg, ddir / f"{base}.png", int(round(48 * f)))
        # adaptive layers
        for dname, f in DENSITIES:
            ddir = dirs["png_app"] / f"mipmap-{dname}"
            ddir.mkdir(parents=True, exist_ok=True)
            render(app_foreground_svg(), ddir / "ic_launcher_foreground.png", int(round(108 * f)))
            render(app_background_only_svg(), ddir / "ic_launcher_background.png", int(round(108 * f)))
        # play store + hi-res
        render(app_full_svg("squircle"), dirs["png_app"] / "play_store_icon_512.png", 512)
        render(app_full_svg("squircle"), dirs["png_app"] / "ic_launcher_1024.png", 1024)

        # banner
        logo_src = dirs["png_app"] / "play_store_icon_512.png"
        for dname, f in DENSITIES:
            bdir = dirs["png_banner"] / f"drawable-{dname}"
            bdir.mkdir(parents=True, exist_ok=True)
            build_banner(bdir / "tv_banner.png", int(320 * f), int(180 * f),
                         args.app_name, args.tagline, logo_src)
            # дублируем в res/, чтобы Android видел @drawable/tv_banner
            rdir = res / f"drawable-{dname}"
            rdir.mkdir(parents=True, exist_ok=True)
            shutil.copyfile(bdir / "tv_banner.png", rdir / "tv_banner.png")
            # дублируем в res/, чтобы Android видел @drawable/tv_banner
            rdir = res / f"drawable-{dname}"
            rdir.mkdir(parents=True, exist_ok=True)
            shutil.copyfile(bdir / "tv_banner.png", rdir / "tv_banner.png")
        build_banner(dirs["png_app"] / "tv_banner_preview.png", 960, 540,
                     args.app_name, args.tagline, logo_src)

        build_contact_sheet(dirs["preview"] / "contact_sheet.png")
        print("  PNG app icon + banner + preview")

    build_gallery(dirs["preview"] / "gallery.html", args.app_name)

    (out / "README.md").write_text(
        README.format(app_name=args.app_name, count=len(names), stroke=n(STROKE),
                      tagline=args.tagline), encoding="utf-8")

    # --- zip --------------------------------------------------------------
    if not args.no_zip:
        zpath = out.parent / "tv_remote_icons.zip"
        with zipfile.ZipFile(zpath, "w", zipfile.ZIP_DEFLATED) as z:
            for p in sorted(out.rglob("*")):
                if p.is_file():
                    z.write(p, p.relative_to(out.parent))
        print(f"  zip: {zpath}")

    print(f"\nГотово: {out}\n  иконок UI: {len(names)}  |  файлов: {sum(1 for _ in out.rglob('*') if _.is_file())}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
