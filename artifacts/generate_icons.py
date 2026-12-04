#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-or-later
# -*- coding: utf-8 -*-
"""
AndroidTV Remote - complete icon set generator
==============================================

A single-file, dependency-free Python script that generates a coherent icon
set for an Android TV remote control (D-pad, media transport, volume, system
and OTT extras) from one shared geometry description.

Output
------
    <out>/svg/<name>.svg          standalone SVG (currentColor by default)
    <out>/xml/ic_<name>.xml       Android VectorDrawable (res/drawable)
    <out>/png/<density>/<name>.png  raster set (optional, needs cairosvg)
    <out>/contact-sheet.png       review sheet (optional, needs Pillow)
    <out>/sprite.svg              <symbol> sprite for web / Compose
    <out>/preview.html            self-contained preview sheet
    <out>/manifest.json           metadata for tooling / codegen

Design system
-------------
    grid      24 x 24, ~1 px optical padding
    stroke    2 px, round caps, round joins
    fills     solid, only for transport / state accents
    naming    snake_case, stable across releases

Usage
-----
    python generate_icons.py
    python generate_icons.py -o build/icons --color "#FFFFFF"
    python generate_icons.py --formats svg,xml --only power,home,play
    python generate_icons.py --formats svg,xml,png,sheet
    python generate_icons.py --list

Requires Python 3.8+. Core formats use the standard library only.
`png` needs `pip install cairosvg`; `sheet` additionally uses Pillow,
which cairosvg already installs.
"""

from __future__ import annotations

import argparse
import json
import math
import sys
from dataclasses import dataclass, field
from pathlib import Path
from typing import Dict, Iterable, List, Optional, Sequence, Tuple

VIEWBOX = 24.0
DEFAULT_STROKE = 2.0
ICON_NS = "http://www.w3.org/2000/svg"
ANDROID_NS = "http://schemas.android.com/apk/res/android"

Point = Tuple[float, float]

# ---------------------------------------------------------------------------
# geometry primitives -> SVG path data
# ---------------------------------------------------------------------------


def fmt(v: float) -> str:
    """Compact, locale-independent number formatting for path data."""
    if abs(v) < 5e-5:
        v = 0.0
    s = f"{v:.2f}".rstrip("0").rstrip(".")
    return s if s else "0"


def pt(p: Point) -> str:
    return f"{fmt(p[0])} {fmt(p[1])}"


def polar(cx: float, cy: float, r: float, deg: float) -> Point:
    """Point on a circle. Angles use the maths convention (0 deg = right,
    counter-clockwise) and are flipped for the y-down SVG space."""
    a = math.radians(deg)
    return (cx + r * math.cos(a), cy - r * math.sin(a))


def poly(points: Sequence[Point], close: bool = False) -> str:
    d = ["M" + pt(points[0])]
    d.extend("L" + pt(p) for p in points[1:])
    if close:
        d.append("Z")
    return "".join(d)


def line(x1: float, y1: float, x2: float, y2: float) -> str:
    return f"M{fmt(x1)} {fmt(y1)}L{fmt(x2)} {fmt(y2)}"


def rrect(x: float, y: float, w: float, h: float, r: float = 0.0) -> str:
    """Rounded rectangle as a closed path."""
    r = max(0.0, min(r, w / 2.0, h / 2.0))
    if r <= 0.0:
        return poly([(x, y), (x + w, y), (x + w, y + h), (x, y + h)], close=True)
    f = fmt
    return "".join(
        [
            f"M{f(x + r)} {f(y)}",
            f"H{f(x + w - r)}",
            f"A{f(r)} {f(r)} 0 0 1 {f(x + w)} {f(y + r)}",
            f"V{f(y + h - r)}",
            f"A{f(r)} {f(r)} 0 0 1 {f(x + w - r)} {f(y + h)}",
            f"H{f(x + r)}",
            f"A{f(r)} {f(r)} 0 0 1 {f(x)} {f(y + h - r)}",
            f"V{f(y + r)}",
            f"A{f(r)} {f(r)} 0 0 1 {f(x + r)} {f(y)}",
            "Z",
        ]
    )


def circle(cx: float, cy: float, r: float) -> str:
    """Full circle as two 180 deg arcs (no fill-rule surprises)."""
    f = fmt
    return (
        f"M{f(cx - r)} {f(cy)}"
        f"A{f(r)} {f(r)} 0 0 0 {f(cx + r)} {f(cy)}"
        f"A{f(r)} {f(r)} 0 0 0 {f(cx - r)} {f(cy)}Z"
    )


def arc(cx: float, cy: float, r: float, a0: float, a1: float) -> str:
    """Circular arc from a0 to a1 (degrees, maths convention, y flipped)."""
    p0, p1 = polar(cx, cy, r, a0), polar(cx, cy, r, a1)
    delta = a1 - a0
    large = 1 if abs(delta) > 180.0 else 0
    sweep = 1 if delta < 0 else 0
    return f"M{pt(p0)}A{fmt(r)} {fmt(r)} 0 {large} {sweep} {pt(p1)}"


def gear(cx: float, cy: float, r_out: float, r_root: float,
         teeth: int = 8, half_deg: float = 13.0) -> str:
    """Gear outline: tooth arcs on the outer radius joined by straight flanks
    and root arcs. Traversed counter-clockwise, one continuous path."""
    seg = 360.0 / teeth
    f = fmt
    d: List[str] = []
    for i in range(teeth):
        a = i * seg
        d.append(("M" if i == 0 else "L") + pt(polar(cx, cy, r_out, a - half_deg)))
        d.append(f"A{f(r_out)} {f(r_out)} 0 0 0 " + pt(polar(cx, cy, r_out, a + half_deg)))
        d.append("L" + pt(polar(cx, cy, r_root, a + half_deg)))
        d.append(f"A{f(r_root)} {f(r_root)} 0 0 0 " + pt(polar(cx, cy, r_root, a + seg - half_deg)))
        d.append("L" + pt(polar(cx, cy, r_out, a + seg - half_deg)))
    d.append("Z")
    return "".join(d)


def star_path(cx: float, cy: float, r_out: float, r_in: float,
              points: int = 5, rot: float = 90.0) -> str:
    """N-pointed star with a point straight up (rot=90)."""
    pts: List[Point] = []
    for i in range(points * 2):
        ang = math.radians(rot + i * 180.0 / points)
        rad = r_out if i % 2 == 0 else r_in
        pts.append((cx + rad * math.cos(ang), cy - rad * math.sin(ang)))
    return poly(pts, close=True)


# ---------------------------------------------------------------------------
# icon model
# ---------------------------------------------------------------------------


@dataclass(frozen=True)
class Shape:
    d: str
    fill: bool = False
    stroke: bool = True


@dataclass
class Icon:
    name: str
    group: str
    label: str
    shapes: List[Shape] = field(default_factory=list)


GROUPS: Tuple[str, ...] = ("system", "dpad", "media", "volume", "extras")

GROUP_TITLES: Dict[str, str] = {
    "system": "System & navigation",
    "dpad": "D-pad",
    "media": "Media transport",
    "volume": "Volume & channel",
    "extras": "OTT & extras",
}


# ---------------------------------------------------------------------------
# the icon set
# ---------------------------------------------------------------------------


def build_icons() -> List[Icon]:
    S = Shape
    icons: List[Icon] = []

    def add(name: str, group: str, label: str, shapes: Iterable[Shape]) -> None:
        icons.append(Icon(name, group, label, list(shapes)))

    # -- system & navigation ------------------------------------------------
    add("power", "system", "Power", [
        S(arc(12.0, 13.6, 7.2, 68.0, -248.0)),
        S(line(12.0, 3.6, 12.0, 11.8)),
    ])

    add("home", "system", "Home", [
        S(poly([(3.2, 11.4), (12.0, 3.6), (20.8, 11.4)])),
        S(poly([(5.6, 9.8), (5.6, 20.2), (9.9, 20.2), (9.9, 14.6),
                (14.1, 14.6), (14.1, 20.2), (18.4, 20.2), (18.4, 9.8)])),
    ])

    add("back", "system", "Back", [
        S(line(20.0, 12.0, 4.8, 12.0)),
        S(poly([(11.0, 5.8), (4.8, 12.0), (11.0, 18.2)])),
    ])

    add("menu", "system", "Menu", [
        S(line(4.0, 6.8, 20.0, 6.8)),
        S(line(4.0, 12.0, 20.0, 12.0)),
        S(line(4.0, 17.2, 20.0, 17.2)),
    ])

    add("settings", "system", "Settings", [
        S(gear(12.0, 12.0, 9.0, 7.0, teeth=8, half_deg=13.0)),
        S(circle(12.0, 12.0, 3.3)),
    ])

    add("search", "system", "Search", [
        S(circle(10.6, 10.6, 6.4)),
        S(line(15.2, 15.2, 20.4, 20.4)),
    ])

    add("mic", "system", "Voice search", [
        S(rrect(9.0, 2.6, 6.0, 11.4, 3.0)),
        S(arc(12.0, 11.6, 6.2, 0.0, -180.0)),
        S(line(12.0, 17.8, 12.0, 20.8)),
        S(line(8.6, 20.8, 15.4, 20.8)),
    ])

    add("apps", "system", "All apps", [
        S(circle(gx, gy, 1.55), fill=True, stroke=False)
        for gy in (5.4, 12.0, 18.6)
        for gx in (5.4, 12.0, 18.6)
    ])

    add("input", "system", "Input source", [
        S(line(3.2, 12.0, 15.2, 12.0)),
        S(poly([(10.6, 7.4), (15.2, 12.0), (10.6, 16.6)])),
        S(line(19.6, 4.8, 19.6, 19.2)),
    ])

    add("info", "system", "Info", [
        S(circle(12.0, 12.0, 8.6)),
        S(line(12.0, 11.4, 12.0, 16.6)),
        S(circle(12.0, 7.9, 1.2), fill=True, stroke=False),
    ])

    add("exit", "system", "Exit", [
        S("M14.6 3.8H18.8A1.6 1.6 0 0 1 20.4 5.4V18.6A1.6 1.6 0 0 1 18.8 20.2H14.6"),
        S(line(3.6, 12.0, 13.4, 12.0)),
        S(poly([(9.4, 8.0), (13.4, 12.0), (9.4, 16.0)])),
    ])

    add("tv", "system", "TV", [
        S(rrect(3.0, 4.4, 18.0, 13.2, 2.2)),
        S(line(12.0, 17.6, 12.0, 20.6)),
        S(line(8.4, 20.6, 15.6, 20.6)),
    ])

    # -- d-pad --------------------------------------------------------------
    add("dpad_up", "dpad", "D-pad up", [
        S(poly([(6.8, 14.8), (12.0, 9.6), (17.2, 14.8)])),
    ])
    add("dpad_down", "dpad", "D-pad down", [
        S(poly([(6.8, 9.2), (12.0, 14.4), (17.2, 9.2)])),
    ])
    add("dpad_left", "dpad", "D-pad left", [
        S(poly([(14.8, 6.8), (9.6, 12.0), (14.8, 17.2)])),
    ])
    add("dpad_right", "dpad", "D-pad right", [
        S(poly([(9.2, 6.8), (14.4, 12.0), (9.2, 17.2)])),
    ])
    add("dpad_center", "dpad", "OK / Select", [
        S(circle(12.0, 12.0, 4.9)),
    ])
    # Four small arrowheads hung on the inner edge of the ring, pointing
    # outward, centre left empty. Chevrons or centre-hugging triangles merge
    # into a diamond/star at 24 px - these stay separate.
    add("dpad", "dpad", "D-pad (composite)", [
        S(circle(12.0, 12.0, 8.4)),
        S(poly([(12.0, 5.6), (12.9, 7.8), (11.1, 7.8)], close=True), fill=True),
        S(poly([(12.0, 18.4), (12.9, 16.2), (11.1, 16.2)], close=True), fill=True),
        S(poly([(5.6, 12.0), (7.8, 12.9), (7.8, 11.1)], close=True), fill=True),
        S(poly([(18.4, 12.0), (16.2, 12.9), (16.2, 11.1)], close=True), fill=True),
    ])

    # -- media transport ----------------------------------------------------
    add("play", "media", "Play", [
        S(poly([(8.4, 6.0), (18.0, 12.0), (8.4, 18.0)], close=True), fill=True),
    ])

    add("pause", "media", "Pause", [
        S(rrect(7.8, 5.4, 3.4, 13.2, 1.7), fill=True, stroke=False),
        S(rrect(12.8, 5.4, 3.4, 13.2, 1.7), fill=True, stroke=False),
    ])

    add("play_pause", "media", "Play / Pause", [
        S(poly([(3.6, 6.0), (11.2, 12.0), (3.6, 18.0)], close=True), fill=True),
        S(rrect(13.6, 6.0, 2.8, 12.0, 1.4), fill=True, stroke=False),
        S(rrect(17.8, 6.0, 2.8, 12.0, 1.4), fill=True, stroke=False),
    ])

    add("stop", "media", "Stop", [
        S(rrect(6.0, 6.0, 12.0, 12.0, 2.6), fill=True),
    ])

    add("record", "media", "Record", [
        S(circle(12.0, 12.0, 6.2), fill=True, stroke=False),
    ])

    add("rewind", "media", "Rewind", [
        S(poly([(11.6, 6.2), (4.8, 12.0), (11.6, 17.8)], close=True), fill=True),
        S(poly([(19.2, 6.2), (12.4, 12.0), (19.2, 17.8)], close=True), fill=True),
    ])

    add("fast_forward", "media", "Fast forward", [
        S(poly([(4.8, 6.2), (11.6, 12.0), (4.8, 17.8)], close=True), fill=True),
        S(poly([(12.4, 6.2), (19.2, 12.0), (12.4, 17.8)], close=True), fill=True),
    ])

    add("prev", "media", "Previous", [
        S(line(4.8, 6.0, 4.8, 18.0)),
        S(poly([(19.2, 6.0), (7.6, 12.0), (19.2, 18.0)], close=True), fill=True),
    ])

    add("next", "media", "Next", [
        S(line(19.2, 6.0, 19.2, 18.0)),
        S(poly([(4.8, 6.0), (16.4, 12.0), (4.8, 18.0)], close=True), fill=True),
    ])

    add("eject", "media", "Eject", [
        S(poly([(4.8, 14.8), (12.0, 5.8), (19.2, 14.8)], close=True)),
        S(line(4.8, 18.6, 19.2, 18.6)),
    ])

    # -- volume & channel ---------------------------------------------------
    speaker = S(poly([(3.4, 9.6), (7.2, 9.6), (11.6, 5.6),
                      (11.6, 18.4), (7.2, 14.4), (3.4, 14.4)], close=True))

    add("volume_up", "volume", "Volume up", [
        speaker,
        S(arc(11.6, 12.0, 4.9, 55.0, -55.0)),
        S(arc(11.6, 12.0, 8.4, 55.0, -55.0)),
    ])

    add("volume_down", "volume", "Volume down", [
        speaker,
        S(arc(11.6, 12.0, 5.2, 55.0, -55.0)),
    ])

    add("volume_mute", "volume", "Mute", [
        speaker,
        S(line(14.8, 9.6, 20.0, 14.8)),
        S(line(20.0, 9.6, 14.8, 14.8)),
    ])

    add("plus", "volume", "Channel up", [
        S(line(12.0, 4.8, 12.0, 19.2)),
        S(line(4.8, 12.0, 19.2, 12.0)),
    ])

    add("minus", "volume", "Channel down", [
        S(line(4.8, 12.0, 19.2, 12.0)),
    ])

    # -- OTT & extras -------------------------------------------------------
    add("subtitles", "extras", "Subtitles", [
        S(rrect(2.8, 5.2, 18.4, 13.6, 2.4)),
        S(line(6.2, 14.2, 10.0, 14.2)),
        S(line(14.2, 14.2, 18.0, 14.2)),
    ])

    add("pip", "extras", "Picture in picture", [
        S(rrect(2.8, 4.8, 18.4, 14.4, 2.4)),
        S(rrect(11.8, 11.6, 7.0, 5.0, 1.4), fill=True, stroke=False),
    ])

    add("fullscreen", "extras", "Fullscreen", [
        S(poly([(4.0, 9.2), (4.0, 4.0), (9.2, 4.0)])),
        S(poly([(14.8, 4.0), (20.0, 4.0), (20.0, 9.2)])),
        S(poly([(20.0, 14.8), (20.0, 20.0), (14.8, 20.0)])),
        S(poly([(9.2, 20.0), (4.0, 20.0), (4.0, 14.8)])),
    ])

    add("guide", "extras", "TV guide / EPG", [
        S(rrect(2.8, 4.8, 18.4, 14.4, 2.4)),
        S(line(2.8, 9.2, 21.2, 9.2)),
        S(line(9.2, 9.2, 9.2, 19.2)),
    ])

    add("star", "extras", "Favourite", [
        S(star_path(12.0, 12.4, 8.8, 3.9)),
    ])

    add("star_filled", "extras", "Favourite (selected)", [
        S(star_path(12.0, 12.4, 8.8, 3.9), fill=True),
    ])

    add("sleep_timer", "extras", "Sleep timer", [
        S("M21 12.79A9 9 0 1 1 11.21 3 7 7 0 0 0 21 12.79Z"),
    ])

    add("cast", "extras", "Cast", [
        S("M2.8 8.4V6.2A2 2 0 0 1 4.8 4.2H19.2A2 2 0 0 1 21.2 6.2V17.8"
          "A2 2 0 0 1 19.2 19.8H14.4"),
        S(arc(2.8, 19.8, 3.4, 90.0, 0.0)),
        S(arc(2.8, 19.8, 7.2, 90.0, 0.0)),
        S(circle(2.8, 19.8, 1.5), fill=True, stroke=False),
    ])

    add("keyboard", "extras", "On-screen keyboard", [
        S(rrect(2.4, 6.8, 19.2, 10.4, 2.2)),
        S(circle(6.0, 10.6, 0.85), fill=True, stroke=False),
        S(circle(9.0, 10.6, 0.85), fill=True, stroke=False),
        S(circle(12.0, 10.6, 0.85), fill=True, stroke=False),
        S(circle(15.0, 10.6, 0.85), fill=True, stroke=False),
        S(circle(18.0, 10.6, 0.85), fill=True, stroke=False),
        S(line(8.0, 14.4, 16.0, 14.4)),
    ])

    return icons


# ---------------------------------------------------------------------------
# renderers
# ---------------------------------------------------------------------------


def render_svg(icon: Icon, size: float, stroke: float, color: str) -> str:
    out = [
        f'<svg xmlns="{ICON_NS}" width="{fmt(size)}" height="{fmt(size)}" '
        f'viewBox="0 0 {fmt(VIEWBOX)} {fmt(VIEWBOX)}"',
        f'     fill="none" stroke="{color}" stroke-width="{fmt(stroke)}"',
        '     stroke-linecap="round" stroke-linejoin="round"',
        f'     role="img" aria-label="{icon.label}">',
    ]
    for sh in icon.shapes:
        if sh.fill and not sh.stroke:
            out.append(f'  <path d="{sh.d}" fill="{color}" stroke="none"/>')
        elif sh.fill:
            out.append(f'  <path d="{sh.d}" fill="{color}"/>')
        else:
            out.append(f'  <path d="{sh.d}"/>')
    out.append("</svg>")
    return "\n".join(out) + "\n"


def render_symbol(icon: Icon, stroke: float) -> str:
    out = [
        f'  <symbol id="ic-{icon.name}" viewBox="0 0 {fmt(VIEWBOX)} {fmt(VIEWBOX)}">',
        f'    <g fill="none" stroke="currentColor" stroke-width="{fmt(stroke)}"'
        ' stroke-linecap="round" stroke-linejoin="round">',
    ]
    for sh in icon.shapes:
        if sh.fill and not sh.stroke:
            out.append(f'      <path d="{sh.d}" fill="currentColor" stroke="none"/>')
        elif sh.fill:
            out.append(f'      <path d="{sh.d}" fill="currentColor"/>')
        else:
            out.append(f'      <path d="{sh.d}"/>')
    out.append("    </g>")
    out.append("  </symbol>")
    return "\n".join(out)


def render_sprite(icons: Sequence[Icon], stroke: float) -> str:
    body = "\n".join(render_symbol(i, stroke) for i in icons)
    return (
        '<?xml version="1.0" encoding="UTF-8"?>\n'
        f'<svg xmlns="{ICON_NS}" style="display:none" aria-hidden="true">\n'
        f"{body}\n</svg>\n"
    )


def render_vector_drawable(icon: Icon, stroke: float, size: float) -> str:
    out = [
        '<?xml version="1.0" encoding="utf-8"?>',
        "<!-- Generated by generate_icons.py - do not edit by hand. -->",
        "<vector",
        f'    xmlns:android="{ANDROID_NS}"',
        f'    android:width="{fmt(size)}dp"',
        f'    android:height="{fmt(size)}dp"',
        f'    android:viewportWidth="{fmt(VIEWBOX)}"',
        f'    android:viewportHeight="{fmt(VIEWBOX)}"',
        '    android:tint="?attr/colorControlNormal">',
    ]
    for sh in icon.shapes:
        attrs = [f'android:pathData="{sh.d}"']
        attrs.append('android:fillColor="#FF000000"' if sh.fill else 'android:fillColor="#00000000"')
        if sh.stroke:
            attrs.append('android:strokeColor="#FF000000"')
            attrs.append(f'android:strokeWidth="{fmt(stroke)}"')
            attrs.append('android:strokeLineCap="round"')
            attrs.append('android:strokeLineJoin="round"')
        joined = "\n        ".join(attrs)
        out.append(f"    <path\n        {joined} />")
    out.append("</vector>")
    return "\n".join(out) + "\n"


# ---------------------------------------------------------------------------
# preview sheet
# ---------------------------------------------------------------------------

PREVIEW_HEAD = """<!DOCTYPE html>
<html lang="en">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1">
<title>AndroidTV Remote - Icon Set</title>
<style>
  :root{
    --bg:#0d1117; --panel:#151b23; --line:#232c38;
    --fg:#e6edf3; --muted:#7d8590; --accent:#58a6ff;
  }
  body.light{
    --bg:#f6f8fa; --panel:#ffffff; --line:#d8dee4;
    --fg:#1f2328; --muted:#656d76; --accent:#0969da;
  }
  *{box-sizing:border-box}
  body{margin:0;background:var(--bg);color:var(--fg);
       font:14px/1.5 ui-sans-serif,-apple-system,"Segoe UI",Roboto,Arial,sans-serif;
       -webkit-font-smoothing:antialiased}
  header{position:sticky;top:0;z-index:2;background:var(--bg);
         border-bottom:1px solid var(--line)}
  .bar{max-width:1200px;margin:0 auto;padding:16px 24px;display:flex;
       gap:14px;align-items:center;flex-wrap:wrap}
  h1{font-size:15px;margin:0;font-weight:600;letter-spacing:.2px}
  h1 span{color:var(--muted);font-weight:400}
  .spacer{flex:1}
  input[type=search]{background:var(--panel);border:1px solid var(--line);
       color:var(--fg);border-radius:8px;padding:7px 11px;width:190px;
       outline:none;font-size:13px}
  input[type=search]:focus{border-color:var(--accent)}
  button{background:var(--panel);border:1px solid var(--line);color:var(--fg);
       border-radius:8px;padding:7px 12px;cursor:pointer;font-size:13px}
  button:hover{border-color:var(--accent)}
  .rng{display:flex;align-items:center;gap:8px;color:var(--muted);font-size:12px}
  input[type=range]{accent-color:var(--accent);width:104px}
  main{max-width:1200px;margin:0 auto;padding:22px 24px 60px}
  h2{font-size:11px;text-transform:uppercase;letter-spacing:1.2px;
     color:var(--muted);margin:28px 0 12px;font-weight:600}
  h2:first-child{margin-top:0}
  .grid{display:grid;grid-template-columns:repeat(auto-fill,minmax(116px,1fr));gap:12px}
  .card{background:var(--panel);border:1px solid var(--line);border-radius:12px;
       padding:16px 8px 10px;display:flex;flex-direction:column;align-items:center;
       gap:9px;transition:border-color .15s,transform .15s}
  .card:hover{border-color:var(--accent);transform:translateY(-2px)}
  .ico{display:grid;place-items:center;color:var(--fg);height:76px}
  .ico svg{display:block}
  .name{font:11px/1.35 ui-monospace,SFMono-Regular,Menlo,Consolas,monospace;
       color:var(--fg);text-align:center;word-break:break-all;opacity:.92}
  .grp{font-size:9px;text-transform:uppercase;letter-spacing:.9px;
       color:var(--accent);opacity:.65}
</style>
</head>
<body>
<header><div class="bar">
  <h1>AndroidTV Remote <span>&middot; icon set</span></h1>
  <div class="spacer"></div>
  <input id="q" type="search" placeholder="filter icons...">
  <label class="rng">size <input id="size" type="range" min="16" max="72" step="4" value="32"></label>
  <button id="theme">light / dark</button>
</div></header>
<main>
"""

PREVIEW_TAIL = """
</main>
<script>
  const cards = Array.from(document.querySelectorAll('.card'));
  const q = document.getElementById('q');
  q.addEventListener('input', () => {
    const v = q.value.trim().toLowerCase();
    for (const c of cards) {
      const hit = !v || c.dataset.name.includes(v) || c.dataset.group.includes(v);
      c.style.display = hit ? '' : 'none';
    }
  });
  const size = document.getElementById('size');
  size.addEventListener('input', () => {
    for (const s of document.querySelectorAll('.ico svg')) {
      s.setAttribute('width', size.value);
      s.setAttribute('height', size.value);
    }
  });
  document.getElementById('theme')
    .addEventListener('click', () => document.body.classList.toggle('light'));
</script>
</body>
</html>
"""


def render_preview(icons: Sequence[Icon], stroke: float) -> str:
    parts: List[str] = [PREVIEW_HEAD]
    for group in GROUPS:
        group_icons = [i for i in icons if i.group == group]
        if not group_icons:
            continue
        parts.append(f'<h2>{GROUP_TITLES[group]} &middot; {len(group_icons)}</h2>')
        parts.append('<div class="grid">')
        for icon in group_icons:
            svg = render_svg(icon, 32.0, stroke, "currentColor").strip()
            svg = "\n        ".join(svg.splitlines())
            parts.append(
                f'  <div class="card" data-name="{icon.name}" data-group="{icon.group}">\n'
                f'      <div class="ico">\n        {svg}\n      </div>\n'
                f'      <div class="name">{icon.name}</div>\n'
                f'      <div class="grp">{icon.group}</div>\n'
                f'  </div>'
            )
        parts.append("</div>")
    parts.append(PREVIEW_TAIL)
    return "\n".join(parts)


# ---------------------------------------------------------------------------
# manifest
# ---------------------------------------------------------------------------


def build_manifest(icons: Sequence[Icon], stroke: float, prefix: str) -> dict:
    return {
        "name": "androidtv-remote-icons",
        "version": "1.0.0",
        "generator": "generate_icons.py",
        "grid": int(VIEWBOX),
        "stroke": stroke,
        "style": "outline, round caps and joins, selective fills",
        "naming": "snake_case",
        "count": len(icons),
        "groups": [{"id": g, "title": GROUP_TITLES[g],
                    "count": sum(1 for i in icons if i.group == g)} for g in GROUPS],
        "icons": [
            {
                "name": i.name,
                "group": i.group,
                "label": i.label,
                "svg": f"svg/{i.name}.svg",
                "vector_drawable": f"xml/{prefix}{i.name}.xml",
                "sprite_id": f"ic-{i.name}",
            }
            for i in icons
        ],
    }


# ---------------------------------------------------------------------------
# raster output (optional, pip dependencies)
# ---------------------------------------------------------------------------

DENSITIES: Tuple[Tuple[str, float], ...] = (
    ("mdpi", 1.0),
    ("hdpi", 1.5),
    ("xhdpi", 2.0),
    ("xxhdpi", 3.0),
    ("xxxhdpi", 4.0),
)


def _require(module: str, hint: str):
    try:
        return __import__(module)
    except ImportError:
        raise SystemExit(
            f"'{module}' is required for this format - install it with:  pip install {hint}"
        )


def render_png_set(icons: Sequence[Icon], out: Path, base_px: float, stroke: float,
                   color: str, densities: Sequence[str], prefix: str) -> int:
    """Rasterise every icon into per-density PNGs (Android res layout)."""
    cairosvg = _require("cairosvg", "cairosvg")
    wanted = [(d, s) for d, s in DENSITIES if d in densities] or list(DENSITIES)
    count = 0
    for name, scale in wanted:
        px = max(1, int(round(base_px * scale)))
        folder = out / "png" / name
        folder.mkdir(parents=True, exist_ok=True)
        for icon in icons:
            svg = render_svg(icon, base_px, stroke, color)
            cairosvg.svg2png(bytestring=svg.encode("utf-8"),
                             write_to=str(folder / f"{prefix}{icon.name}.png"),
                             output_width=px, output_height=px)
            count += 1
    return count


def _load_font(size: int):
    from PIL import ImageFont

    for candidate in ("segoeui.ttf", "arial.ttf", "DejaVuSans.ttf"):
        try:
            return ImageFont.truetype(candidate, size)
        except Exception:
            continue
    return ImageFont.load_default()


def render_contact_sheet(icons: Sequence[Icon], path: Path, px: int,
                         stroke: float, color: str, cols: int = 7) -> None:
    """Compose a labelled review sheet: every icon on a dark surface."""
    import io

    cairosvg = _require("cairosvg", "cairosvg")
    pil = _require("PIL", "pillow")
    from PIL import Image, ImageDraw

    pad, label_h = 16, 18
    cell_w, cell_h = px + pad * 2, px + pad * 2 + label_h
    rows = (len(icons) + cols - 1) // cols
    sheet = Image.new("RGB", (cols * cell_w, rows * cell_h), "#0d1117")
    draw = ImageDraw.Draw(sheet)
    font = _load_font(12)

    for idx, icon in enumerate(icons):
        svg = render_svg(icon, float(px), stroke, color)
        raw = cairosvg.svg2png(bytestring=svg.encode("utf-8"),
                               output_width=px, output_height=px)
        tile = Image.open(io.BytesIO(raw)).convert("RGBA")
        x = (idx % cols) * cell_w + pad
        y = (idx // cols) * cell_h + pad
        sheet.paste(tile, (x, y), tile)
        draw.text((x, y + px + 4), icon.name, fill="#7d8590", font=font)

    path.parent.mkdir(parents=True, exist_ok=True)
    sheet.save(path)
    del pil  # imported for side effect only


# ---------------------------------------------------------------------------
# cli
# ---------------------------------------------------------------------------


def write_text(path: Path, text: str) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(text, encoding="utf-8", newline="\n")


def main(argv: Optional[Sequence[str]] = None) -> int:
    ap = argparse.ArgumentParser(
        prog="generate_icons.py",
        description="Generate a complete AndroidTV remote icon set "
                    "(SVG + Android VectorDrawable).",
    )
    ap.add_argument("-o", "--out", default="androidtv-icons",
                    help="output directory (default: androidtv-icons)")
    ap.add_argument("--color", default="currentColor",
                    help='stroke/fill colour for SVG files (default: currentColor)')
    ap.add_argument("--stroke", type=float, default=DEFAULT_STROKE,
                    help="stroke width in grid units (default: 2)")
    ap.add_argument("--size", type=float, default=VIEWBOX,
                    help="width/height attribute, px for SVG and dp for Android (default: 24)")
    ap.add_argument("--formats", default="svg,xml,sprite,html,manifest",
                    help="comma separated: svg,xml,png,sheet,sprite,html,manifest "
                         "or 'all' (default: svg,xml,sprite,html,manifest)")
    ap.add_argument("--png-color", default="#FFFFFF",
                    help="colour baked into PNG output, for dark TV surfaces (default: #FFFFFF)")
    ap.add_argument("--densities", default="mdpi,hdpi,xhdpi,xxhdpi,xxxhdpi",
                    help="PNG density buckets to emit (default: all five)")
    ap.add_argument("--cols", type=int, default=7,
                    help="columns in contact-sheet.png (default: 7)")
    ap.add_argument("--only", default="",
                    help="comma separated icon names to render")
    ap.add_argument("--prefix", default="ic_",
                    help="file prefix for VectorDrawables (default: ic_)")
    ap.add_argument("--list", action="store_true", help="list icon names and exit")
    args = ap.parse_args(argv)

    icons = build_icons()
    if args.only:
        wanted = {n.strip() for n in args.only.split(",") if n.strip()}
        unknown = wanted - {i.name for i in icons}
        if unknown:
            ap.error("unknown icon(s): " + ", ".join(sorted(unknown)))
        icons = [i for i in icons if i.name in wanted]
    if not icons:
        print("nothing to do: empty icon selection", file=sys.stderr)
        return 1

    if args.list:
        for group in GROUPS:
            names = [i.name for i in icons if i.group == group]
            if names:
                print(f"{group:8s} {len(names):2d}  " + " ".join(names))
        print(f"{'total':8s} {len(icons):2d}")
        return 0

    formats = {f.strip().lower() for f in args.formats.split(",") if f.strip()}
    if "all" in formats:
        formats = {"svg", "xml", "png", "sheet", "sprite", "html", "manifest"}
    out = Path(args.out)
    written: List[Tuple[str, int]] = []

    if "svg" in formats:
        for icon in icons:
            write_text(out / "svg" / f"{icon.name}.svg",
                       render_svg(icon, args.size, args.stroke, args.color))
        written.append(("svg/<name>.svg", len(icons)))

    if "xml" in formats:
        for icon in icons:
            write_text(out / "xml" / f"{args.prefix}{icon.name}.xml",
                       render_vector_drawable(icon, args.stroke, args.size))
        written.append((f"xml/{args.prefix}<name>.xml", len(icons)))

    if "png" in formats:
        densities = [d.strip() for d in args.densities.split(",") if d.strip()]
        n = render_png_set(icons, out, args.size, args.stroke,
                           args.png_color, densities, args.prefix)
        written.append((f"png/<density>/{args.prefix}<name>.png", n))

    if "sheet" in formats:
        render_contact_sheet(icons, out / "contact-sheet.png", 84,
                             args.stroke, args.png_color, args.cols)
        written.append(("contact-sheet.png", 1))

    if "sprite" in formats:
        write_text(out / "sprite.svg", render_sprite(icons, args.stroke))
        written.append(("sprite.svg", 1))

    if "html" in formats:
        write_text(out / "preview.html", render_preview(icons, args.stroke))
        written.append(("preview.html", 1))

    if "manifest" in formats:
        write_text(out / "manifest.json",
                   json.dumps(build_manifest(icons, args.stroke, args.prefix),
                              indent=2, ensure_ascii=False) + "\n")
        written.append(("manifest.json", 1))

    print("AndroidTV remote icon set")
    print(f"  grid {int(VIEWBOX)}x{int(VIEWBOX)} | stroke {fmt(args.stroke)} | "
          f"{len(icons)} icons | {len(GROUPS)} groups")
    print(f"  output: {out.resolve()}")
    for path, count in written:
        suffix = f"  ({count} files)" if count > 1 else ""
        print(f"    {path}{suffix}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
