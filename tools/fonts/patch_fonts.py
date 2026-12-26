#!/usr/bin/env python3
"""
Embed monochrome remote-control icon glyphs (PUA U+E001..) into Play and PT Sans Narrow TTFs.

Reads source TTFs from --src (Play and PT Sans Narrow regular/bold) and writes
patched TTFs embedding the icons into --dst (default: app/src/main/assets/fonts).

Each icon is rendered in pure TrueType quadratic contours inside the 24x24 viewport, scaled to fit
cleanly between baseline (-120..820 in UPM=1000) so button glyphs align vertically with text.
"""
import argparse
import math
import os
from fontTools.fontBuilder import FontBuilder
from fontTools.pens.ttGlyphPen import TTGlyphPen
from fontTools.pens.cu2quPen import Cu2QuPen
from fontTools.ttLib import TTFont

GLYPH_MAP = {
    0xE001: ("ir_ic_power", "power"),
    0xE002: ("ir_ic_up", "up"),
    0xE003: ("ir_ic_down", "down"),
    0xE004: ("ir_ic_left", "left"),
    0xE005: ("ir_ic_right", "right"),
    0xE006: ("ir_ic_play", "play"),
    0xE007: ("ir_ic_pause", "pause"),
    0xE008: ("ir_ic_play_pause", "play_pause"),
    0xE009: ("ir_ic_stop", "stop"),
    0xE00A: ("ir_ic_rew", "rew"),
    0xE00B: ("ir_ic_ff", "ff"),
    0xE00C: ("ir_ic_prev", "prev"),
    0xE00D: ("ir_ic_next", "next"),
    0xE00E: ("ir_ic_record", "record"),
    0xE00F: ("ir_ic_eject", "eject"),
    0xE010: ("ir_ic_mute", "mute"),
    0xE011: ("ir_ic_back", "back"),
    0xE012: ("ir_ic_home", "home"),
    0xE013: ("ir_ic_menu", "menu"),
    0xE014: ("ir_ic_settings", "settings"),
    0xE015: ("ir_ic_info", "info"),
    0xE016: ("ir_ic_input", "input"),
    0xE017: ("ir_ic_vol_up", "vol_up"),
    0xE018: ("ir_ic_vol_down", "vol_down"),
}

ADVANCE = 900
# 24x24 viewport mapped to x:[80..820], y:[-20..720] (flip Y: y_font = 720 - y*scale)
SCALE = 740.0 / 24.0
OX = 80.0
OY = 720.0


def tx(x, y):
    return (round(OX + x * SCALE), round(OY - y * SCALE))


def add_poly(pen, pts):
    # Ensure clockwise orientation for TrueType outer contour (screen y-down -> font y-up reverses winding)
    pts = [tx(x, y) for x, y in pts]
    area = 0
    for i in range(len(pts)):
        x1, y1 = pts[i]
        x2, y2 = pts[(i + 1) % len(pts)]
        area += x1 * y2 - x2 * y1
    if area > 0:
        pts = list(reversed(pts))
    pen.moveTo(pts[0])
    for p in pts[1:]:
        pen.lineTo(p)
    pen.closePath()


def add_rect(pen, x1, y1, x2, y2):
    add_poly(pen, [(x1, y1), (x2, y1), (x2, y2), (x1, y2)])


def add_stroke_seg(pen, x1, y1, x2, y2, w):
    dx, dy = x2 - x1, y2 - y1
    length = math.hypot(dx, dy)
    if length < 1e-6:
        return
    hw = w / 2.0
    nx, ny = -dy / length * hw, dx / length * hw
    ux, uy = dx / length * hw * 0.4, dy / length * hw * 0.4
    add_poly(pen, [
        (x1 - ux + nx, y1 - uy + ny),
        (x2 + ux + nx, y2 + uy + ny),
        (x2 + ux - nx, y2 + uy - ny),
        (x1 - ux - nx, y1 - uy - ny),
    ])


def add_stroke_polyline(pen, pts, w, closed=False):
    n = len(pts)
    for i in range(n - (0 if closed else 1)):
        x1, y1 = pts[i]
        x2, y2 = pts[(i + 1) % n]
        add_stroke_seg(pen, x1, y1, x2, y2, w)


def add_circle(pen, cx, cy, r, steps=24):
    pts = []
    for i in range(steps):
        a = 2 * math.pi * i / steps
        pts.append((cx + r * math.cos(a), cy + r * math.sin(a)))
    add_poly(pen, pts)


def add_ring(pen, cx, cy, r_outer, r_inner, steps=32):
    # Outer clockwise in font coords, inner counter-clockwise
    outer = [tx(cx + r_outer * math.cos(2 * math.pi * i / steps),
                cy + r_outer * math.sin(2 * math.pi * i / steps)) for i in range(steps)]
    inner = [tx(cx + r_inner * math.cos(2 * math.pi * i / steps),
                cy + r_inner * math.sin(2 * math.pi * i / steps)) for i in range(steps)]
    # In tx(), y is flipped, so positive angle gives clockwise in font coords
    pen.moveTo(outer[0])
    for p in outer[1:]:
        pen.lineTo(p)
    pen.closePath()
    inner_rev = list(reversed(inner))
    pen.moveTo(inner_rev[0])
    for p in inner_rev[1:]:
        pen.lineTo(p)
    pen.closePath()


def add_arc_stroke(pen, cx, cy, r, a0_deg, a1_deg, w, steps=24):
    pts_out = []
    pts_in = []
    hw = w / 2.0
    for i in range(steps + 1):
        a = math.radians(a0_deg + (a1_deg - a0_deg) * i / steps)
        ca, sa = math.cos(a), math.sin(a)
        pts_out.append((cx + (r + hw) * ca, cy + (r + hw) * sa))
        pts_in.append((cx + (r - hw) * ca, cy + (r - hw) * sa))
    add_poly(pen, pts_out + list(reversed(pts_in)))


def draw_icon(kind, pen):
    if kind == "power":
        add_rect(pen, 10.9, 2.2, 13.1, 11.4)
        add_arc_stroke(pen, 12.0, 13.0, 6.8, -50, 230, 2.2, steps=28)
    elif kind == "up":
        add_poly(pen, [(12.0, 5.5), (19.0, 16.5), (5.0, 16.5)])
    elif kind == "down":
        add_poly(pen, [(5.0, 7.5), (19.0, 7.5), (12.0, 18.5)])
    elif kind == "left":
        add_poly(pen, [(16.5, 5.0), (16.5, 19.0), (5.5, 12.0)])
    elif kind == "right":
        add_poly(pen, [(7.5, 5.0), (18.5, 12.0), (7.5, 19.0)])
    elif kind == "play":
        add_poly(pen, [(6.5, 5.0), (18.5, 12.0), (6.5, 19.0)])
    elif kind == "pause":
        add_rect(pen, 6.2, 5.2, 10.2, 18.8)
        add_rect(pen, 13.8, 5.2, 17.8, 18.8)
    elif kind == "play_pause":
        add_poly(pen, [(4.2, 5.6), (13.0, 12.0), (4.2, 18.4)])
        add_rect(pen, 14.4, 5.8, 16.7, 18.2)
        add_rect(pen, 18.2, 5.8, 20.5, 18.2)
    elif kind == "stop":
        add_rect(pen, 6.0, 6.0, 18.0, 18.0)
    elif kind == "rew":
        add_poly(pen, [(11.8, 6.2), (11.8, 17.8), (4.5, 12.0)])
        add_poly(pen, [(19.5, 6.2), (19.5, 17.8), (12.2, 12.0)])
    elif kind == "ff":
        add_poly(pen, [(4.5, 6.2), (11.8, 12.0), (4.5, 17.8)])
        add_poly(pen, [(12.2, 6.2), (19.5, 12.0), (12.2, 17.8)])
    elif kind == "prev":
        add_rect(pen, 5.0, 5.8, 7.6, 18.2)
        add_poly(pen, [(19.0, 6.0), (19.0, 18.0), (9.5, 12.0)])
    elif kind == "next":
        add_poly(pen, [(5.0, 6.0), (14.5, 12.0), (5.0, 18.0)])
        add_rect(pen, 16.4, 5.8, 19.0, 18.2)
    elif kind == "record":
        add_circle(pen, 12.0, 12.0, 6.2, steps=28)
    elif kind == "eject":
        add_poly(pen, [(12.0, 5.2), (19.0, 13.4), (5.0, 13.4)])
        add_rect(pen, 5.0, 15.6, 19.0, 18.4)
    elif kind == "mute":
        add_poly(pen, [(3.6, 9.6), (7.0, 9.6), (11.5, 5.5), (11.5, 18.5), (7.0, 14.4), (3.6, 14.4)])
        add_stroke_seg(pen, 14.2, 9.2, 19.4, 14.8, 2.0)
        add_stroke_seg(pen, 19.4, 9.2, 14.2, 14.8, 2.0)
    elif kind == "back":
        add_stroke_polyline(pen, [(18.4, 17.0), (18.4, 11.5), (6.4, 11.5)], 2.1)
        add_stroke_polyline(pen, [(9.8, 8.0), (6.2, 11.5), (9.8, 15.0)], 2.1)
    elif kind == "home":
        add_stroke_polyline(pen, [(4.2, 11.2), (12.0, 4.6), (19.8, 11.2)], 2.0)
        add_stroke_polyline(pen, [(6.7, 9.5), (6.7, 19.2), (17.3, 19.2), (17.3, 9.5)], 2.0)
        add_stroke_polyline(pen, [(10.5, 19.2), (10.5, 14.4), (13.5, 14.4), (13.5, 19.2)], 1.8)
    elif kind == "menu":
        add_rect(pen, 4.5, 5.8, 19.5, 8.0)
        add_rect(pen, 4.5, 10.9, 19.5, 13.1)
        add_rect(pen, 4.5, 16.0, 19.5, 18.2)
    elif kind == "settings":
        add_ring(pen, 12.0, 12.0, 6.2, 3.2, steps=28)
        for i in range(8):
            a = math.radians(i * 45)
            x1 = 12.0 + 5.6 * math.cos(a)
            y1 = 12.0 + 5.6 * math.sin(a)
            x2 = 12.0 + 8.6 * math.cos(a)
            y2 = 12.0 + 8.6 * math.sin(a)
            add_stroke_seg(pen, x1, y1, x2, y2, 2.4)
    elif kind == "info":
        add_ring(pen, 12.0, 12.0, 8.6, 6.6, steps=28)
        add_circle(pen, 12.0, 7.8, 1.25, steps=16)
        add_rect(pen, 10.9, 10.8, 13.1, 16.8)
    elif kind == "input":
        # TV screen frame + arrow entering from left
        add_stroke_polyline(pen, [(7.0, 6.5), (7.0, 4.8), (20.4, 4.8), (20.4, 19.2), (7.0, 19.2), (7.0, 17.5)], 2.0)
        add_stroke_seg(pen, 3.4, 12.0, 14.4, 12.0, 2.0)
        add_poly(pen, [(11.5, 8.8), (15.8, 12.0), (11.5, 15.2)])
    elif kind == "vol_up":
        add_poly(pen, [(3.6, 9.6), (7.0, 9.6), (11.4, 5.5), (11.4, 18.5), (7.0, 14.4), (3.6, 14.4)])
        add_arc_stroke(pen, 12.4, 12.0, 4.2, -45, 45, 1.9, steps=16)
        add_arc_stroke(pen, 12.4, 12.0, 7.6, -50, 50, 1.9, steps=20)
    elif kind == "vol_down":
        add_poly(pen, [(4.2, 9.6), (7.6, 9.6), (12.0, 5.5), (12.0, 18.5), (7.6, 14.4), (4.2, 14.4)])
        add_arc_stroke(pen, 13.0, 12.0, 4.6, -45, 45, 2.0, steps=16)


def patch_font(src_path, dst_path):
    font = TTFont(src_path)
    glyph_order = list(font.getGlyphOrder())
    glyf = font["glyf"]
    hmtx = font["hmtx"]
    cmap_table = font["cmap"]

    for cp, (gname, kind) in GLYPH_MAP.items():
        pen = TTGlyphPen(glyf)
        draw_icon(kind, pen)
        glyph = pen.glyph()
        if gname not in glyph_order:
            glyph_order.append(gname)
        glyf[gname] = glyph
        hmtx[gname] = (ADVANCE, 80)
        for sub in cmap_table.tables:
            if sub.isUnicode():
                sub.cmap[cp] = gname

    font.setGlyphOrder(glyph_order)
    font.save(dst_path)
    print(f"Patched {os.path.basename(dst_path)}: {len(GLYPH_MAP)} icons -> {len(glyph_order)} glyphs")


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--src", required=True,
                        help="directory with original play_*.ttf / pt_sans_narrow_*.ttf")
    parser.add_argument("--dst", default=r"app\src\main\assets\fonts")
    args = parser.parse_args()
    os.makedirs(args.dst, exist_ok=True)
    for fn in [
        "play_regular.ttf",
        "play_bold.ttf",
        "pt_sans_narrow_regular.ttf",
        "pt_sans_narrow_bold.ttf",
    ]:
        patch_font(os.path.join(args.src, fn), os.path.join(args.dst, fn))


if __name__ == "__main__":
    main()
