#!/usr/bin/env python3
"""Render exact visual reference plates for Zrno6 Look Settings Manual
(docs/visuals/*.png) using the exact grain/halation math from jni/lutproc.c
and the actual 31 bundled 25^3 .BLT LUTs in assets/luts/."""

import os
import re
import struct
import numpy as np
from PIL import Image, ImageDraw, ImageFont

SCRIPT_DIR = os.path.dirname(os.path.abspath(__file__))
PROJECT_DIR = os.path.dirname(SCRIPT_DIR)
LUTS_DIR = os.path.join(PROJECT_DIR, "assets", "luts")
LUT_LOADER_JAVA = os.path.join(PROJECT_DIR, "src", "com", "nex6", "filmsim", "LutLoader.java")
OUT_DIR = os.path.join(PROJECT_DIR, "docs", "visuals")
PREVIEW_JPG = os.path.join(OUT_DIR, "base_tram.jpg")

BG_COLOR = (24, 20, 17)
CARD_BG = (35, 29, 24)
BORDER_COL = (62, 52, 43)
AMBER = (224, 159, 90)
CREAM = (243, 233, 210)
MUTED = (168, 154, 138)


def load_font(size, bold=False):
    candidates = [
        "/usr/share/fonts/dejavu-sans-fonts/DejaVuSans-Bold.ttf" if bold else "/usr/share/fonts/dejavu-sans-fonts/DejaVuSans.ttf",
        "/usr/share/fonts/truetype/dejavu/DejaVuSans-Bold.ttf" if bold else "/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf",
        "/usr/share/fonts/liberation-sans/LiberationSans-Bold.ttf" if bold else "/usr/share/fonts/liberation-sans/LiberationSans-Regular.ttf",
    ]
    for p in candidates:
        if os.path.isfile(p):
            try:
                return ImageFont.truetype(p, size)
            except Exception:
                pass
    return ImageFont.load_default()


FONT_TITLE = load_font(18, bold=True)
FONT_SUB = load_font(13, bold=False)
FONT_LABEL = load_font(13, bold=True)
FONT_SMALL = load_font(11, bold=False)


def clamp_u8(arr):
    return np.clip(arr, 0, 255).astype(np.int32)


def rgb_to_yuv_bt601(rgb):
    r = rgb[..., 0].astype(np.int32)
    g = rgb[..., 1].astype(np.int32)
    b = rgb[..., 2].astype(np.int32)
    y = clamp_u8((77 * r + 150 * g + 29 * b + 128) >> 8)
    u = clamp_u8(((-43 * r - 85 * g + 128 * b + 128) >> 8) + 128)
    v = clamp_u8(((128 * r - 107 * g - 21 * b + 128) >> 8) + 128)
    return y, u, v


def yuv_to_rgb_bt601(y, u, v):
    c = y.astype(np.int32)
    cb = u.astype(np.int32) - 128
    cr = v.astype(np.int32) - 128
    r = clamp_u8(c + ((359 * cr) >> 8))
    g = clamp_u8(c - ((88 * cb + 183 * cr) >> 8))
    b = clamp_u8(c + ((454 * cb) >> 8))
    return np.stack([r, g, b], axis=-1).astype(np.uint8)


def build_grain_scales(strength, size_idx, tex_idx, color_idx):
    if strength <= 0:
        return np.zeros(256, dtype=np.int32), np.zeros(256, dtype=np.int32)
    k_base = [0, 9, 16, 26, 40, 58, 80]
    k_tex = [256, 340, 440]
    k_size = [256, 330, 362, 352, 344]
    k_chroma = [0, 40, 75, 120]
    s = min(6, max(0, strength))
    z = min(4, max(0, size_idx))
    t = min(2, max(0, tex_idx))
    c = min(3, max(0, color_idx))
    luma_amp = (k_base[s] * k_tex[t]) >> 8
    luma_amp = (luma_amp * k_size[z]) >> 8
    chroma_amp = (luma_amp * k_chroma[c]) // 100
    y = np.arange(256, dtype=np.int32)
    d = y - 118
    wval = np.clip(255 - ((d * d) // 86), 36, 255)
    return (luma_amp * wval).astype(np.int32), (chroma_amp * wval).astype(np.int32)


def tri_noise(rng, shape):
    a = rng.integers(0, 128, size=shape, dtype=np.int32)
    b = rng.integers(0, 128, size=shape, dtype=np.int32)
    return a + b - 127


def apply_grain_rgb(rgb, strength, size_idx, tex_idx, color_idx, seed=42):
    if strength <= 0:
        return rgb.copy()
    h, w, _ = rgb.shape
    y, u, v = rgb_to_yuv_bt601(rgb)
    luma_scale, chroma_scale = build_grain_scales(strength, size_idx, tex_idx, color_idx)
    rng = np.random.default_rng(seed)

    # Multi-scale luma raw noise (v2: 0=Micro 1x1, 1=Fine 2x2(3/8), 2=Med 2x2(4/8), 3=Coarse 4x4(5/8), 4=Chunky 8x8(6/8))
    fine = tri_noise(rng, (h, w))
    if size_idx <= 0:
        raw_y = fine
    else:
        k_blk = [1, 2, 2, 4, 8]
        k_cw = [0, 3, 4, 5, 6]
        z = min(4, size_idx)
        blk = k_blk[z]
        cw = k_cw[z]
        fw = 8 - cw
        ch, cw_n = (h + blk - 1) // blk, (w + blk - 1) // blk
        coarse = tri_noise(rng, (ch, cw_n))
        coarse_up = np.repeat(np.repeat(coarse, blk, axis=0), blk, axis=1)[:h, :w]
        raw_y = (coarse_up * cw + fine * fw) >> 3

    pad = np.pad(raw_y, ((1, 1), (1, 1)), mode="edge")
    if tex_idx == 0:
        filt_y = raw_y
    elif tex_idx == 1:
        filt_y = (pad[1:-1, 1:-1] * 4 + pad[1:-1, :-2] + pad[1:-1, 2:] + pad[:-2, 1:-1] + pad[2:, 1:-1]) >> 3
    else:
        filt_y = (
            pad[1:-1, 1:-1] * 4
            + (pad[1:-1, :-2] + pad[1:-1, 2:] + pad[:-2, 1:-1] + pad[2:, 1:-1]) * 2
            + pad[:-2, :-2] + pad[:-2, 2:] + pad[2:, :-2] + pad[2:, 2:]
        ) >> 4

    y = clamp_u8(y + ((filt_y * luma_scale[y]) >> 15))

    if color_idx > 0:
        bh, bw = (h + 1) // 2, (w + 1) // 2
        raw_u = tri_noise(rng, (bh, bw))
        raw_v = tri_noise(rng, (bh, bw))
        pu = np.pad(raw_u, ((1, 1), (1, 1)), mode="edge")
        pv = np.pad(raw_v, ((1, 1), (1, 1)), mode="edge")
        fu = (pu[1:-1, 1:-1] * 4 + (pu[1:-1, :-2] + pu[1:-1, 2:] + pu[:-2, 1:-1] + pu[2:, 1:-1]) * 2
              + pu[:-2, :-2] + pu[:-2, 2:] + pu[2:, :-2] + pu[2:, 2:]) >> 4
        fv = (pv[1:-1, 1:-1] * 4 + (pv[1:-1, :-2] + pv[1:-1, 2:] + pv[:-2, 1:-1] + pv[2:, 1:-1]) * 2
              + pv[:-2, :-2] + pv[:-2, 2:] + pv[2:, :-2] + pv[2:, 2:]) >> 4
        fu_up = np.repeat(np.repeat(fu, 2, axis=0), 2, axis=1)[:h, :w]
        fv_up = np.repeat(np.repeat(fv, 2, axis=0), 2, axis=1)[:h, :w]
        cs = chroma_scale[y]
        u = clamp_u8(u + ((fu_up * cs) >> 15))
        v = clamp_u8(v + ((fv_up * cs) >> 15))

    return yuv_to_rgb_bt601(y, u, v)


def box_blur_1d(arr, r, axis):
    if r <= 0:
        return arr.copy()
    win = 2 * r + 1
    inv = (65536 + (win >> 1)) // win
    pad_w = [(r, r), (0, 0)] if axis == 0 else [(0, 0), (r, r)]
    p = np.pad(arr.astype(np.int32), pad_w, mode="edge")
    cs = np.cumsum(p, axis=axis)
    if axis == 0:
        zeros = np.zeros((1, p.shape[1]), dtype=np.int32)
        cs = np.concatenate([zeros, cs], axis=0)
        s = cs[win:, :] - cs[:-win, :]
    else:
        zeros = np.zeros((p.shape[0], 1), dtype=np.int32)
        cs = np.concatenate([zeros, cs], axis=1)
        s = cs[:, win:] - cs[:, :-win]
    return ((s * inv + 32768) >> 16).astype(np.int32)


def apply_halation_rgb(rgb, strength, radius_idx, thresh_idx, area_limit_idx=0, grid_step=4):
    if strength <= 0:
        return rgb.copy()
    h, w, _ = rgb.shape
    y, u, v = rgb_to_yuv_bt601(rgb)

    knee = [148, 172, 196, 216, 232][min(4, max(0, thresh_idx))]
    denom = max(1, 255 - knee)
    ex_lut = np.zeros(256, dtype=np.int32)
    for yv in range(knee + 1, 256):
        t = min(255, ((yv - knee) * 255) // denom)
        t2 = (t * t + 128) >> 8
        t3 = (t2 * t + 128) >> 8
        ex_lut[yv] = min(255, (t2 * 3 + t3 * 5 + 4) >> 3)

    gh = max(2, (h + grid_step - 1) // grid_step)
    gw = max(2, (w + grid_step - 1) // grid_step)

    grid = np.zeros((gh, gw), dtype=np.int32)
    bright_cells = 0
    for gy in range(gh):
        y0 = gy * grid_step
        y1 = min(h, y0 + grid_step)
        for gx in range(gw):
            x0 = gx * grid_step
            x1 = min(w, x0 + grid_step)
            ymax = int(np.max(y[y0:y1, x0:x1]))
            ex = int(ex_lut[ymax])
            if ex > 0:
                if ex >= 24:
                    bright_cells += 1
                grid[gy, gx] = ex

    area_denoms = [0, 2, 3, 5, 8, 12, 20]
    if area_limit_idx > 0 and bright_cells * area_denoms[min(6, area_limit_idx)] > gw * gh:
        return rgb.copy()

    r_idx = min(5, max(0, radius_idx))
    r_core = [1, 2, 3, 5, 7, 10][r_idx]
    for _ in range(2):
        grid = box_blur_1d(grid, r_core, axis=1)
        grid = box_blur_1d(grid, r_core, axis=0)

    # Dual-scale outer bloom on 1/2-grid (1/8 full res) blended back into core
    gw2 = (gw + 1) >> 1
    gh2 = (gh + 1) >> 1
    wide = np.zeros((gh2, gw2), dtype=np.int32)
    for wy in range(gh2):
        sy0 = wy * 2
        sy1 = min(gh - 1, sy0 + 1)
        for wx in range(gw2):
            sx0 = wx * 2
            sx1 = min(gw - 1, sx0 + 1)
            wide[wy, wx] = (int(grid[sy0, sx0]) + int(grid[sy0, sx1]) + int(grid[sy1, sx0]) + int(grid[sy1, sx1]) + 2) >> 2

    r_wide = [2, 4, 7, 11, 16, 22][r_idx]
    for _ in range(3):
        wide = box_blur_1d(wide, r_wide, axis=1)
        wide = box_blur_1d(wide, r_wide, axis=0)

    wy_c = np.clip(np.arange(gh, dtype=np.float32) * 0.5, 0, gh2 - 1)
    wx_c = np.clip(np.arange(gw, dtype=np.float32) * 0.5, 0, gw2 - 1)
    wy0 = np.clip(np.floor(wy_c).astype(np.int32), 0, max(0, gh2 - 2))
    wx0 = np.clip(np.floor(wx_c).astype(np.int32), 0, max(0, gw2 - 2))
    wy1 = np.minimum(gh2 - 1, wy0 + 1)
    wx1 = np.minimum(gw2 - 1, wx0 + 1)
    wfy = (wy_c - wy0)[:, None]
    wfx = (wx_c - wx0)[None, :]
    w_up = (
        wide[wy0[:, None], wx0[None, :]] * (1 - wfy) * (1 - wfx)
        + wide[wy0[:, None], wx1[None, :]] * (1 - wfy) * wfx
        + wide[wy1[:, None], wx0[None, :]] * wfy * (1 - wfx)
        + wide[wy1[:, None], wx1[None, :]] * wfy * wfx
    ).astype(np.int32)
    grid = np.minimum(255, (grid * 170 + w_up * 150) >> 8)

    # Upsample grid bilinearly to image size
    gy_c = np.clip(np.arange(h, dtype=np.float32) / grid_step, 0, gh - 1)
    gx_c = np.clip(np.arange(w, dtype=np.float32) / grid_step, 0, gw - 1)
    y0 = np.clip(np.floor(gy_c).astype(np.int32), 0, gh - 2)
    x0 = np.clip(np.floor(gx_c).astype(np.int32), 0, gw - 2)
    fy = (gy_c - y0)[:, None]
    fx = (gx_c - x0)[None, :]
    g_full = (
        grid[y0[:, None], x0[None, :]] * (1 - fy) * (1 - fx)
        + grid[y0[:, None], x0[None, :] + 1] * (1 - fy) * fx
        + grid[y0[:, None] + 1, x0[None, :]] * fy * (1 - fx)
        + grid[y0[:, None] + 1, x0[None, :] + 1] * fy * fx
    ).astype(np.int32)

    halo_gain = [0, 40, 80, 130, 190, 255][min(5, max(0, strength))]
    g = (g_full * halo_gain) >> 8
    warm = np.minimum(128, g)
    edge_fade = np.where(y < 220, 256, (255 - y) * 7)
    dY = (g * (64 + (warm >> 2))) >> 8
    cg = (g * edge_fade) >> 8
    y = clamp_u8(y + dY)
    u = clamp_u8(u - ((cg * (32 + (warm >> 2))) >> 8))
    v = clamp_u8(v + ((cg * (128 + (warm >> 2))) >> 8))
    return yuv_to_rgb_bt601(y, u, v)


def make_header_canvas(w, h, title, subtitle):
    img = Image.new("RGB", (w, h), BG_COLOR)
    draw = ImageDraw.Draw(img)
    draw.text((16, 12), title, fill=AMBER, font=FONT_TITLE)
    draw.text((16, 36), subtitle, fill=MUTED, font=FONT_SUB)
    draw.line([(16, 58), (w - 16, 58)], fill=BORDER_COL, width=1)
    return img, draw


def render_grain_strength():
    ph, pw = 110, 62
    grad = np.linspace(30, 225, ph, dtype=np.uint8)[:, None]
    base = np.repeat(grad, pw, axis=1)
    base[ph // 3: 2 * ph // 3, :] = 118
    patch = np.stack([base, base, base], axis=-1)

    labels = ["0: Off", "1: V.Subtle", "2: Subtle*", "3: Medium", "4: Strong", "5: Heavy", "6: Extreme"]
    zoom = 2
    tile_w, tile_h = pw * zoom, ph * zoom
    pad = 14
    W = pad * 2 + 7 * tile_w + 6 * 10
    H = 68 + tile_h + 36 + 76
    canvas, draw = make_header_canvas(
        W, H,
        "1. GRAIN STRENGTH v2 (Size: Medium, Texture: Organic, Color: Mono)",
        "2x zoomed crop on shadow -> midtone (Y=118) -> highlight ramp; 7 levels from Off (0) to Extreme (80)."
    )
    for i, lbl in enumerate(labels):
        out = apply_grain_rgb(patch, strength=i, size_idx=2, tex_idx=1, color_idx=0, seed=10 + i)
        pil_p = Image.fromarray(out).resize((tile_w, tile_h), Image.NEAREST)
        x = pad + i * (tile_w + 10)
        y = 70
        draw.rectangle([x - 1, y - 1, x + tile_w, y + tile_h], outline=BORDER_COL)
        canvas.paste(pil_p, (x, y))
        draw.text((x, y + tile_h + 6), lbl, fill=AMBER if i == 2 else CREAM, font=FONT_LABEL)

    # Draw midtone protection curve bar at bottom
    by = 70 + tile_h + 34
    draw.text((pad, by), "Midtone Sensitivity Curve (wval across luma Y = 0..255, peaks at Y=118):", fill=MUTED, font=FONT_SMALL)
    gy = by + 18
    gw = W - 2 * pad
    gh = 36
    draw.rectangle([pad, gy, pad + gw, gy + gh], fill=CARD_BG, outline=BORDER_COL)
    pts = []
    for px in range(gw):
        yy = int(px * 255 / max(1, gw - 1))
        d = yy - 118
        wval = max(36, min(255, 255 - ((d * d) // 86)))
        py = gy + gh - 3 - int((wval / 255.0) * (gh - 6))
        pts.append((pad + px, py))
    draw.line(pts, fill=AMBER, width=2)
    draw.text((pad + 4, gy + 4), "Shadows (min 14%)", fill=MUTED, font=FONT_SMALL)
    draw.text((pad + gw // 2 - 48, gy + 4), "Midtones (100%)", fill=CREAM, font=FONT_SMALL)
    draw.text((pad + gw - 118, gy + 4), "Highlights (min 14%)", fill=MUTED, font=FONT_SMALL)
    canvas.save(os.path.join(OUT_DIR, "01_grain_strength.png"))


def render_panel_grain(filename, title, subtitle, configs):
    ph, pw = 64, 58
    patch = np.full((ph, pw, 3), 124, dtype=np.uint8)
    zoom = 3
    tile_w, tile_h = pw * zoom, ph * zoom
    pad = 16
    n = len(configs)
    W = pad * 2 + n * tile_w + (n - 1) * 14
    H = 70 + tile_h + 44
    canvas, draw = make_header_canvas(W, H, title, subtitle)
    for i, (lbl, desc, s, sz, tx, col) in enumerate(configs):
        out = apply_grain_rgb(patch, strength=s, size_idx=sz, tex_idx=tx, color_idx=col, seed=77 + i)
        pil_p = Image.fromarray(out).resize((tile_w, tile_h), Image.NEAREST)
        x = pad + i * (tile_w + 14)
        y = 70
        draw.rectangle([x - 1, y - 1, x + tile_w, y + tile_h], outline=BORDER_COL)
        canvas.paste(pil_p, (x, y))
        draw.text((x, y + tile_h + 6), lbl, fill=AMBER if "(default)" in lbl else CREAM, font=FONT_LABEL)
        draw.text((x, y + tile_h + 23), desc, fill=MUTED, font=FONT_SMALL)
    canvas.save(os.path.join(OUT_DIR, filename))


def make_night_scene(w, h):
    # Dark architectural night scene with 3 light sources at Y=255, Y=232, Y=212
    yy, xx = np.mgrid[0:h, 0:w]
    img = np.zeros((h, w, 3), dtype=np.uint8)
    img[..., 0] = 16
    img[..., 1] = 20
    img[..., 2] = 26
    # Subtle building silhouette
    img[int(h * 0.45):, :] = [22, 24, 28]
    # Lamp 1: Y ~ 255 (bright white streetlamp)
    d1 = (xx - int(w * 0.28)) ** 2 + (yy - int(h * 0.34)) ** 2
    m1 = d1 <= (int(h * 0.11)) ** 2
    img[m1] = [255, 252, 245]
    # Lamp 2: Y ~ 232 (warm window)
    wx0, wx1 = int(w * 0.56), int(w * 0.72)
    wy0, wy1 = int(h * 0.52), int(h * 0.76)
    img[wy0:wy1, wx0:wx1] = [245, 232, 200]
    # Lamp 3: Y ~ 212 (cooler sign)
    sx0, sx1 = int(w * 0.78), int(w * 0.92)
    sy0, sy1 = int(h * 0.30), int(h * 0.44)
    img[sy0:sy1, sx0:sx1] = [206, 214, 224]
    return img


def render_halation_plates():
    sw, sh = 148, 110
    scene = make_night_scene(sw, sh)
    pad = 14

    # 05: Halation Strength (6 levels: Off..Extreme)
    W = pad * 2 + 6 * sw + 5 * 10
    H = 70 + sh + 42
    canvas, draw = make_header_canvas(
        W, H,
        "5. HALATION STRENGTH v2 (Radius: Medium, Threshold: Medium)",
        "CineStill 800T-style red-orange anti-halation glow bleeding out from clipped highlights (6 levels)."
    )
    for i, lbl in enumerate(["0: Off", "1: Subtle", "2: Medium", "3: Strong", "4: Heavy", "5: Extreme"]):
        out = apply_halation_rgb(scene, strength=i, radius_idx=2, thresh_idx=2)
        x = pad + i * (sw + 10)
        y = 70
        draw.rectangle([x - 1, y - 1, x + sw, y + sh], outline=BORDER_COL)
        canvas.paste(Image.fromarray(out), (x, y))
        draw.text((x, y + sh + 6), lbl, fill=AMBER if i == 2 else CREAM, font=FONT_LABEL)
    canvas.save(os.path.join(OUT_DIR, "05_halation_strength.png"))

    # 06: Radius (6 levels) & Threshold (5 levels)
    W2 = pad * 2 + 6 * sw + 5 * 10
    H2 = 70 + 2 * (sh + 44) + 20
    c2, d2 = make_header_canvas(
        W2, H2,
        "6. HALATION RADIUS & THRESHOLD v2 (at Strength: Strong)",
        "Top: 6 glow spread radii (Micro to Huge). Bottom: 5 luma cutoffs (Bulb Y=255, Window Y=232, Sign Y=212)."
    )
    rad_items = [
        ("0: Micro", 0, 2), ("1: Tight", 1, 2), ("2: Medium*", 2, 2),
        ("3: Wide", 3, 2), ("4: X-Wide", 4, 2), ("5: Huge", 5, 2),
    ]
    for i, (lbl, r_i, t_i) in enumerate(rad_items):
        out = apply_halation_rgb(scene, strength=3, radius_idx=r_i, thresh_idx=t_i)
        x = pad + i * (sw + 10)
        y = 70
        d2.rectangle([x - 1, y - 1, x + sw, y + sh], outline=BORDER_COL)
        c2.paste(Image.fromarray(out), (x, y))
        d2.text((x, y + sh + 6), lbl, fill=AMBER if r_i == 2 else CREAM, font=FONT_LABEL)

    thr_items = [
        ("0: V.Low (185)", 2, 0), ("1: Low (205)", 2, 1), ("2: Med* (224)", 2, 2),
        ("3: High (238)", 2, 3), ("4: Specular (248)", 2, 4),
    ]
    for i, (lbl, r_i, t_i) in enumerate(thr_items):
        out = apply_halation_rgb(scene, strength=3, radius_idx=r_i, thresh_idx=t_i)
        x = pad + i * (sw + 10)
        y = 70 + sh + 46
        d2.rectangle([x - 1, y - 1, x + sw, y + sh], outline=BORDER_COL)
        c2.paste(Image.fromarray(out), (x, y))
        d2.text((x, y + sh + 6), lbl, fill=AMBER if t_i == 2 else CREAM, font=FONT_LABEL)
    c2.save(os.path.join(OUT_DIR, "06_halation_radius_thresh.png"))

    # 06b: Halation Area Limit (Daytime sky vs Night lamps)
    dw, dh = 188, 124
    # Create a daytime scene (~45% bright sky) and night scene (~6% bright lamp)
    day = np.zeros((dh, dw, 3), dtype=np.uint8)
    day[:int(dh * 0.45), :] = [235, 240, 248]  # bright sky > 224
    day[int(dh * 0.45):, :] = [52, 62, 48]     # dark trees/buildings
    night = make_night_scene(dw, dh)

    W3 = pad * 2 + 4 * dw + 3 * 12
    H3 = 70 + 2 * (dh + 36) + 18
    c3, d3 = make_header_canvas(
        W3, H3,
        "6b. HALATION AREA LIMIT (Daytime Sky Suppression vs Night Lamps)",
        "Skips halation completely when > 1/X of the image exceeds the threshold (Strength: Strong, Thresh: Med)."
    )
    limits = [("Off (Always)", 0), ("1/3 (33% max)", 2), ("1/8 (12% max)", 4), ("1/20 (5% max)", 6)]
    for i, (lbl, lim) in enumerate(limits):
        x = pad + i * (dw + 12)
        out_day = apply_halation_rgb(day, strength=3, radius_idx=2, thresh_idx=2, area_limit_idx=lim)
        y1 = 70
        d3.rectangle([x - 1, y1 - 1, x + dw, y1 + dh], outline=BORDER_COL)
        c3.paste(Image.fromarray(out_day), (x, y1))
        d3.text((x, y1 + dh + 5), "Day (~45% bright): " + lbl, fill=AMBER if lim == 4 else CREAM, font=FONT_SMALL)

        out_night = apply_halation_rgb(night, strength=3, radius_idx=2, thresh_idx=2, area_limit_idx=lim)
        y2 = 70 + dh + 36
        d3.rectangle([x - 1, y2 - 1, x + dw, y2 + dh], outline=BORDER_COL)
        c3.paste(Image.fromarray(out_night), (x, y2))
        d3.text((x, y2 + dh + 5), "Night (~6% bright): " + lbl, fill=AMBER if lim == 4 else CREAM, font=FONT_SMALL)
    c3.save(os.path.join(OUT_DIR, "06b_halation_area_limit.png"))


def load_blt(path):
    with open(path, "rb") as f:
        data = f.read()
    size = struct.unpack("<I", data[4:8])[0]
    arr = np.frombuffer(data[72:], dtype="<u2").reshape(size, size, size, 3).astype(np.float32) / 65535.0
    return size, arr


def eval_lut_image(rgb_u8, size, grid):
    f = rgb_u8.astype(np.float32) / 255.0 * (size - 1)
    r0 = np.clip(np.floor(f[..., 0]).astype(np.int32), 0, size - 2)
    g0 = np.clip(np.floor(f[..., 1]).astype(np.int32), 0, size - 2)
    b0 = np.clip(np.floor(f[..., 2]).astype(np.int32), 0, size - 2)
    dr = (f[..., 0] - r0)[..., None]
    dg = (f[..., 1] - g0)[..., None]
    db = (f[..., 2] - b0)[..., None]

    c000 = grid[b0, g0, r0]
    c100 = grid[b0, g0, r0 + 1]
    c010 = grid[b0, g0 + 1, r0]
    c110 = grid[b0, g0 + 1, r0 + 1]
    c001 = grid[b0 + 1, g0, r0]
    c101 = grid[b0 + 1, g0, r0 + 1]
    c011 = grid[b0 + 1, g0 + 1, r0]
    c111 = grid[b0 + 1, g0 + 1, r0 + 1]

    c00 = c000 * (1.0 - dr) + c100 * dr
    c10 = c010 * (1.0 - dr) + c110 * dr
    c01 = c001 * (1.0 - dr) + c101 * dr
    c11 = c011 * (1.0 - dr) + c111 * dr
    c0 = c00 * (1.0 - dg) + c10 * dg
    c1 = c01 * (1.0 - dg) + c11 * dg
    out = c0 * (1.0 - db) + c1 * db
    return np.clip(np.round(out * 255.0), 0, 255).astype(np.uint8)


def parse_bundled_luts():
    with open(LUT_LOADER_JAVA, "r", encoding="utf-8") as f:
        src = f.read()
    cat_map = dict(re.findall(r'public static final String (CAT_\w+)\s*=\s*"([^"]+)";', src))
    rows = re.findall(r'\{"([^"]+\.BLT)",\s*"([^"]+)",\s*(CAT_\w+)\}', src)
    grouped = {}
    for fname, title, cat_const in rows:
        cat_name = cat_map[cat_const]
        grouped.setdefault(cat_name, []).append((fname, title))
    return grouped


def make_tile_base():
    # Resize base_tram.jpg to 192x144 (4:3) and attach an 18px swatch strip (Red, Skin, Green, Blue, Yellow, Ramp)
    tw, th = 192, 144
    im = Image.open(PREVIEW_JPG).convert("RGB")
    iw, ih = im.size
    target_ar = tw / th
    if iw / ih > target_ar:
        nw = int(ih * target_ar)
        x0 = (iw - nw) // 2
        im = im.crop((x0, 0, x0 + nw, ih))
    else:
        nh = int(iw / target_ar)
        y0 = (ih - nh) // 2
        im = im.crop((0, y0, iw, y0 + nh))
    im = im.resize((tw, th), Image.LANCZOS)
    arr = np.asarray(im, dtype=np.uint8)

    # Swatch bar (18px tall)
    sw = np.zeros((18, tw, 3), dtype=np.uint8)
    colors = [
        (215, 35, 35),   # Red
        (215, 165, 130), # Skin
        (45, 155, 55),   # Foliage Green
        (40, 105, 215),  # Sky Blue
        (230, 195, 35),  # Yellow
    ]
    cw = 22
    for idx, c in enumerate(colors):
        sw[:, idx * cw:(idx + 1) * cw] = c
    rx0 = len(colors) * cw
    ramp = np.linspace(0, 255, tw - rx0, dtype=np.uint8)[None, :, None]
    sw[:, rx0:] = np.repeat(ramp, 18, axis=0)
    return np.concatenate([arr, sw], axis=0)


def render_lut_sheets():
    grouped = parse_bundled_luts()
    base_tile = make_tile_base()
    th, tw, _ = base_tile.shape

    sheet_defs = [
        ("KODAK & AGFA",    "08_luts_kodak_agfa.png",    "KODAK & AGFA (5 LUTs) - Negative & Slide Film"),
        ("CINEMA",          "09_luts_cinema.png",        "CINEMA (2 LUTs) - Bleach Bypass & Teal/Orange"),
        ("POP & ARTSY",     "10_luts_pop_artsy.png",     "POP & ARTSY (11 LUTs) - Selective Color, Duotone & Neon"),
        ("IR, LOMO & WILD", "11_luts_ir_lomo_wild.png",  "IR, LOMO & WILD (9 LUTs) - Aerochrome, Polaroid & X-Pro"),
        ("BLACK & WHITE",   "12_luts_bw.png",            "BLACK & WHITE (4 LUTs) - Monochrome, IR & Solarized"),
    ]

    pad = 16
    cols = 4
    gap_x = 12
    gap_y = 28

    for cat_key, out_name, heading in sheet_defs:
        items = [("__NEUTRAL__", "Original (Neutral)")] + grouped[cat_key]
        rows = (len(items) + cols - 1) // cols
        W = pad * 2 + cols * tw + (cols - 1) * gap_x
        H = 72 + rows * (th + gap_y) + 8
        canvas, draw = make_header_canvas(
            W, H,
            heading,
            "Each tile shows the exact 25^3 .BLT LUT applied to a reference scene + Red / Skin / Green / Blue / Yellow / Ramp swatches."
        )
        for idx, (fname, title) in enumerate(items):
            r = idx // cols
            c = idx % cols
            x = pad + c * (tw + gap_x)
            y = 72 + r * (th + gap_y)
            if fname == "__NEUTRAL__":
                graded = base_tile
            else:
                sz, grid = load_blt(os.path.join(LUTS_DIR, fname))
                graded = eval_lut_image(base_tile, sz, grid)
            draw.rectangle([x - 1, y - 1, x + tw, y + th], outline=BORDER_COL)
            canvas.paste(Image.fromarray(graded), (x, y))
            draw.text((x, y + th + 5), title, fill=AMBER if fname == "__NEUTRAL__" else CREAM, font=FONT_SMALL)
        canvas.save(os.path.join(OUT_DIR, out_name))
        print(f"Wrote {out_name} ({len(items) - 1} LUTs)")


def main():
    os.makedirs(OUT_DIR, exist_ok=True)
    render_grain_strength()
    render_panel_grain(
        "02_grain_size.png",
        "2. GRAIN SIZE v2 (Strength: Strong, Texture: Organic, Color: Mono)",
        "3x zoomed neutral patch; 4MP automatically steps down 1 size level to match 16MP physical scale.",
        [
            ("0: Micro", "1x1 sharp specks", 4, 0, 1, 0),
            ("1: Fine", "2x2 (3/8 coarse)", 4, 1, 1, 0),
            ("2: Medium (default)", "2x2 (4/8 coarse)", 4, 2, 1, 0),
            ("3: Coarse", "4x4 (5/8 coarse)", 4, 3, 1, 0),
            ("4: Chunky", "8x8 (6/8 coarse)", 4, 4, 1, 0),
        ]
    )
    render_panel_grain(
        "03_grain_texture.png",
        "3. GRAIN TEXTURE v2 (Strength: Strong, Size: Medium, Color: Mono)",
        "3x zoomed neutral patch; controls edge crispness between neighboring grain specks.",
        [
            ("0: Crisp", "Raw unsmoothed bite", 4, 2, 0, 0),
            ("1: Organic (default)", "5-tap cross cluster", 4, 2, 1, 0),
            ("2: Soft", "9-tap 3x3 creamy", 4, 2, 2, 0),
        ]
    )
    render_panel_grain(
        "04_grain_color.png",
        "4. GRAIN COLOR v2 (Strength: Strong, Size: Medium, Texture: Organic)",
        "3x zoomed neutral patch; adds directionless 2x2 C-41 color dye clouds.",
        [
            ("0: Mono (default)", "Pure luminance grain", 4, 2, 1, 0),
            ("1: Subtle", "40% chroma dye", 4, 2, 1, 1),
            ("2: Film", "75% chroma dye", 4, 2, 1, 2),
            ("3: Vivid", "120% chroma dye", 4, 2, 1, 3),
        ]
    )
    render_halation_plates()
    render_lut_sheets()
    print(f"All 12 visual plates saved to {OUT_DIR}")


if __name__ == "__main__":
    main()
