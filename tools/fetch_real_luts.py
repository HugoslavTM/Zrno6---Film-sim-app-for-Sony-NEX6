#!/usr/bin/env python3
"""Download, verify, and convert 31 open-source licensed community LUTs (HaldCLUT .png)
into 25^3 BLT1 binary LUTs in assets/luts/. Zero synthetic LUTs are generated."""

import hashlib
import io
import os
import struct
import urllib.parse
import urllib.request
import zipfile

import numpy as np
from PIL import Image

SCRIPT_DIR = os.path.dirname(os.path.abspath(__file__))
PROJECT_DIR = os.path.dirname(SCRIPT_DIR)
OUT_DIR = os.path.join(PROJECT_DIR, "assets", "luts")
SOURCES_MD = os.path.join(PROJECT_DIR, "LUT_SOURCES.md")
CACHE_DIR = "/tmp/nex6_real_luts_cache"

HALD_BASE = "https://raw.githubusercontent.com/cedeber/hald-clut/master/"
GMIC_BASE = "https://gmic.eu/color_presets/"
AERO_ZIP_URL = "https://drive.google.com/uc?export=download&id=1cMBqs9jcYdD1lOHeNtFtLMuZuiR1XOyb"
IDENTITY_12_REL = "HaldCLUT/Fujifilm XTrans III/Hald CLUT Identity 12.png"

TARGET_SIZE = 25
EXPECTED_BYTES = 72 + TARGET_SIZE * TARGET_SIZE * TARGET_SIZE * 3 * 2  # 93822


def fetch_cached(url):
    os.makedirs(CACHE_DIR, exist_ok=True)
    key = hashlib.sha256(url.encode("utf-8")).hexdigest()[:24]
    cache_path = os.path.join(CACHE_DIR, key)
    if os.path.isfile(cache_path) and os.path.getsize(cache_path) > 0:
        with open(cache_path, "rb") as f:
            return f.read()
    req = urllib.request.Request(url, headers={"User-Agent": "Mozilla/5.0"})
    with urllib.request.urlopen(req, timeout=30) as resp:
        data = resp.read()
    if not data:
        raise RuntimeError(f"Empty response from {url}")
    with open(cache_path, "wb") as f:
        f.write(data)
    return data


def load_hald_png_bytes(png_bytes):
    img = Image.open(io.BytesIO(png_bytes)).convert("RGB")
    arr = np.asarray(img, dtype=np.float32) / 255.0
    h, w, c = arr.shape
    if h != w or c != 3:
        raise ValueError(f"HaldCLUT image must be square RGB, got {arr.shape}")
    level = round(w ** (1.0 / 3.0))
    if level ** 3 != w:
        raise ValueError(f"HaldCLUT width {w} is not a cube of an integer")
    n = level * level
    # Standard HaldCLUT layout: pixel idx = (b * n + g) * n + r
    return arr.reshape(n, n, n, 3)


def load_cube_bytes(raw_bytes):
    size = 0
    dmin = [0.0, 0.0, 0.0]
    dmax = [1.0, 1.0, 1.0]
    rows = []
    for raw_line in raw_bytes.decode("utf-8", errors="replace").splitlines():
        line = raw_line.strip()
        if not line or line.startswith("#"):
            continue
        parts = line.split()
        key = parts[0]
        if key == "TITLE":
            continue
        if key == "LUT_3D_SIZE":
            size = int(parts[1])
            continue
        if key == "DOMAIN_MIN":
            dmin = [float(parts[1]), float(parts[2]), float(parts[3])]
            continue
        if key == "DOMAIN_MAX":
            dmax = [float(parts[1]), float(parts[2]), float(parts[3])]
            continue
        if len(parts) == 3:
            try:
                rows.append((float(parts[0]), float(parts[1]), float(parts[2])))
            except ValueError:
                pass
    if size < 2 or len(rows) != size * size * size:
        raise ValueError(f"Invalid .cube: size={size}, rows={len(rows)}")
    grid = np.array(rows, dtype=np.float32).reshape(size, size, size, 3)
    if dmin != [0.0, 0.0, 0.0] or dmax != [1.0, 1.0, 1.0]:
        # Remap domain to [0, 1] by resampling if non-standard domain
        dmin_arr = np.array(dmin, dtype=np.float32)
        dmax_arr = np.array(dmax, dtype=np.float32)
        span = np.where((dmax_arr - dmin_arr) > 1e-6, dmax_arr - dmin_arr, 1.0)
        coords = np.linspace(0.0, 1.0, size, dtype=np.float32)
        u_b = np.clip((coords - dmin_arr[2]) / span[2], 0.0, 1.0) * (size - 1)
        u_g = np.clip((coords - dmin_arr[1]) / span[1], 0.0, 1.0) * (size - 1)
        u_r = np.clip((coords - dmin_arr[0]) / span[0], 0.0, 1.0) * (size - 1)
        grid = trilinear_eval_axes(grid, u_b, u_g, u_r)
    return grid


def trilinear_eval_axes(grid, u_b, u_g, u_r):
    n = grid.shape[0]
    b0 = np.clip(np.floor(u_b).astype(np.int32), 0, n - 2)
    g0 = np.clip(np.floor(u_g).astype(np.int32), 0, n - 2)
    r0 = np.clip(np.floor(u_r).astype(np.int32), 0, n - 2)
    fb = (u_b - b0)[:, None, None, None]
    fg = (u_g - g0)[None, :, None, None]
    fr = (u_r - r0)[None, None, :, None]

    b1 = b0 + 1
    g1 = g0 + 1
    r1 = r0 + 1

    B0, G0, R0 = np.ix_(b0, g0, r0)
    B1, G1, R1 = np.ix_(b1, g1, r1)

    c000 = grid[B0, G0, R0]
    c100 = grid[B0, G0, R1]
    c010 = grid[B0, G1, R0]
    c110 = grid[B0, G1, R1]
    c001 = grid[B1, G0, R0]
    c101 = grid[B1, G0, R1]
    c011 = grid[B1, G1, R0]
    c111 = grid[B1, G1, R1]

    c00 = c000 * (1.0 - fr) + c100 * fr
    c10 = c010 * (1.0 - fr) + c110 * fr
    c01 = c001 * (1.0 - fr) + c101 * fr
    c11 = c011 * (1.0 - fr) + c111 * fr

    c0 = c00 * (1.0 - fg) + c10 * fg
    c1 = c01 * (1.0 - fg) + c11 * fg
    return c0 * (1.0 - fb) + c1 * fb


def resample_to_25(grid):
    n = grid.shape[0]
    if n == TARGET_SIZE:
        return np.clip(grid, 0.0, 1.0)
    coords = np.linspace(0.0, float(n - 1), TARGET_SIZE, dtype=np.float32)
    return np.clip(trilinear_eval_axes(grid, coords, coords, coords), 0.0, 1.0)


def build_identity_25():
    coords = np.linspace(0.0, 1.0, TARGET_SIZE, dtype=np.float32)
    bb, gg, rr = np.meshgrid(coords, coords, coords, indexing="ij")
    return np.stack([rr, gg, bb], axis=-1)


def verify_hald_identity():
    url = HALD_BASE + urllib.parse.quote(IDENTITY_12_REL)
    grid = load_hald_png_bytes(fetch_cached(url))
    n = grid.shape[0]
    coords = np.linspace(0.0, 1.0, n, dtype=np.float32)
    bb, gg, rr = np.meshgrid(coords, coords, coords, indexing="ij")
    expected = np.stack([rr, gg, bb], axis=-1)
    max_err = float(np.max(np.abs(grid - expected)))
    if max_err >= 0.003:
        raise RuntimeError(f"HaldCLUT Identity 12 self-test failed: max_err={max_err:.6f}")
    print(f"[OK] HaldCLUT Identity 12 self-test passed (N={n}, max_err={max_err:.6f})")


def quality_gate(grid25, identity25, title, allow_extreme_curve=False):
    blk = grid25[0, 0, 0]
    mid = grid25[12, 12, 12]
    wht = grid25[24, 24, 24]
    max_diff = float(np.max(np.abs(grid25 - identity25)))
    if max_diff <= 0.02:
        raise ValueError(f"{title}: LUT is near-identity (max_diff={max_diff:.4f})")
    if not allow_extreme_curve:
        if float(np.max(blk)) > 0.22:
            raise ValueError(f"{title}: black point too high {blk.round(3)} (Log LUT?)")
        if float(np.max(wht)) < 0.78:
            raise ValueError(f"{title}: white point too low {wht.round(3)}")
        if float(np.max(wht)) <= float(np.max(blk)) + 0.45:
            raise ValueError(f"{title}: insufficient dynamic range blk={blk.round(3)} wht={wht.round(3)}")
        mid_mean = float(np.mean(mid))
        if not (0.22 <= mid_mean <= 0.78):
            raise ValueError(f"{title}: midgrey mean out of sRGB range: {mid_mean:.3f} ({mid.round(3)})")
    return blk, mid, wht


def write_blt(filename, title, grid25):
    path = os.path.join(OUT_DIR, filename)
    title_bytes = title.encode("utf-8")[:63]
    hdr = b"BLT1" + struct.pack("<I", TARGET_SIZE) + title_bytes.ljust(64, b"\x00")
    payload = np.round(np.clip(grid25, 0.0, 1.0) * 65535.0).astype("<u2").tobytes()
    data = hdr + payload
    if len(data) != EXPECTED_BYTES:
        raise AssertionError(f"Bad BLT size for {filename}: {len(data)} != {EXPECTED_BYTES}")
    with open(path, "wb") as f:
        f.write(data)


# (filename, title, category, kind, source, creator, license, allow_extreme_curve)
CATALOG = [
    # 1. KODAK & AGFA (5)
    ("KCHROME.BLT",  "Kodak Kodachrome 64",  "KODAK & AGFA",    "hald", "HaldCLUT/Film Simulation/Color/Kodak/Kodak Kodachrome 64.png", "Pat David / RawTherapee Film Simulation", "CC BY-SA 4.0", False),
    ("KDP160VC.BLT", "Kodak Portra 160 VC",  "KODAK & AGFA",    "hald", "HaldCLUT/Film Simulation/Color/Kodak/Kodak Portra 160 VC 2.png", "Pat David / RawTherapee Film Simulation", "CC BY-SA 4.0", False),
    ("KDEKTAR.BLT",  "Kodak Ektar 100",      "KODAK & AGFA",    "hald", "HaldCLUT/Film Simulation/Color/Kodak/Kodak Ektar 100.png", "Pat David / RawTherapee Film Simulation", "CC BY-SA 4.0", False),
    ("EKTACHR.BLT",  "Ektachrome 100 VS",    "KODAK & AGFA",    "hald", "HaldCLUT/Film Simulation/Color/Kodak/Kodak Ektachrome 100 VS.png", "Pat David / RawTherapee Film Simulation", "CC BY-SA 4.0", False),
    ("AGFAVIS.BLT",  "Agfa Vista 200",       "KODAK & AGFA",    "hald", "HaldCLUT/Film Simulation/Color/Agfa/Agfa Vista 200.png", "Pat David / RawTherapee Film Simulation", "CC BY-SA 4.0", False),

    # 2. CINEMA (2)
    ("BLEACH1.BLT",  "Bleach Bypass",        "CINEMA",          "hald", "HaldCLUT/Film Simulation/Color/CreativePack-1/BleachBypass3.png", "RawTherapee CreativePack-1", "CC BY-SA 4.0", False),
    ("TEALORG.BLT",  "Teal & Orange",        "CINEMA",          "hald", "HaldCLUT/Film Simulation/Color/CreativePack-1/TealOrange1.png", "RawTherapee CreativePack-1", "CC BY-SA 4.0", False),

    # 3. POP & ARTSY (11)
    ("ONLYRED.BLT",  "Sin City (Only Red)",  "POP & ARTSY",     "gmic", "alexjordan/clut/only_red.png", "Alex Jordan (G'MIC Color Presets)", "CeCILL-2.1 / CeCILL-C", False),
    ("REDBLUE.BLT",  "Only Red & Blue",      "POP & ARTSY",     "gmic", "alexjordan/clut/only_red_and_blue.png", "Alex Jordan (G'MIC Color Presets)", "CeCILL-2.1 / CeCILL-C", False),
    ("BLUEMONO.BLT", "Cyanotype Duotone",    "POP & ARTSY",     "gmic", "others/clut/blue_mono.png", "David Tschumperle / GREYC (G'MIC Color Presets)", "CeCILL-2.1 / CeCILL-C", False),
    ("GOLDMONO.BLT", "Liquid Gold Mono",     "POP & ARTSY",     "gmic", "others/clut/golden_mono.png", "David Tschumperle / GREYC (G'MIC Color Presets)", "CeCILL-2.1 / CeCILL-C", False),
    ("EDGYEMB.BLT",  "Amber Noir (2-Tone)",  "POP & ARTSY",     "hald", "HaldCLUT/Film Simulation/Color/CreativePack-1/EdgyEmber.png", "RawTherapee CreativePack-1", "CC BY-SA 4.0", False),
    ("VIBCONT.BLT",  "Hyper Pop Contrast",   "POP & ARTSY",     "gmic", "others/clut/vibrant_contrast.png", "David Tschumperle / GREYC (G'MIC Color Presets)", "CeCILL-2.1 / CeCILL-C", False),
    ("ANIME.BLT",    "Anime Cel Pop",        "POP & ARTSY",     "hald", "HaldCLUT/Film Simulation/Color/CreativePack-1/Anime.png", "RawTherapee CreativePack-1", "CC BY-SA 4.0", False),
    ("BLADERUN.BLT", "Blade Runner",         "POP & ARTSY",     "gmic", "abigailgonzalez/clut/blade_runner.png", "Abigail Gonzalez (G'MIC Color Presets)", "CeCILL-2.1 / CeCILL-C", False),
    ("HONGKONG.BLT", "Hong Kong Neon",       "POP & ARTSY",     "gmic", "others/clut/hong_kong.png", "David Tschumperle / GREYC (G'MIC Color Presets)", "CeCILL-2.1 / CeCILL-C", False),
    ("ALIENGRN.BLT", "Alien Flora",          "POP & ARTSY",     "gmic", "others/clut/alien_green.png", "David Tschumperle / GREYC (G'MIC Color Presets)", "CeCILL-2.1 / CeCILL-C", False),
    ("ROTVIB.BLT",   "Psychedelic Hue Swap", "POP & ARTSY",     "gmic", "others/clut/rotate_vibrant.png", "David Tschumperle / GREYC (G'MIC Color Presets)", "CeCILL-2.1 / CeCILL-C", False),

    # 4. IR, LOMO & WILD (9)
    ("AEROCHR.BLT",  "Kodak Aerochrome IR",  "IR, LOMO & WILD", "aero", AERO_ZIP_URL, "Marc Roovers (PictureFX)", "CC BY-SA 4.0", False),
    ("REDSCAL.BLT",  "Lomo Redscale 100",    "IR, LOMO & WILD", "hald", "HaldCLUT/Film Simulation/Color/Lomography/Lomography Redscale 100.png", "Pat David / RawTherapee Film Simulation", "CC BY-SA 4.0", False),
    ("LOMOXPR.BLT",  "Lomo X-Pro Slide 200", "IR, LOMO & WILD", "hald", "HaldCLUT/Film Simulation/Color/Lomography/Lomography X-Pro Slide 200.png", "Pat David / RawTherapee Film Simulation", "CC BY-SA 4.0", False),
    ("SUPXPRO.BLT",  "Superia 200 X-Pro",    "IR, LOMO & WILD", "hald", "HaldCLUT/Film Simulation/Color/Fuji/Fuji Superia 200 XPRO.png", "Pat David / RawTherapee Film Simulation", "CC BY-SA 4.0", False),
    ("POLPX70.BLT",  "Polaroid PX-70",       "IR, LOMO & WILD", "hald", "HaldCLUT/Film Simulation/Color/Polaroid/Polaroid PX-70 3.png", "Pat David / RawTherapee Film Simulation", "CC BY-SA 4.0", False),
    ("POL669.BLT",   "Polaroid 669",         "IR, LOMO & WILD", "hald", "HaldCLUT/Film Simulation/Color/Polaroid/Polaroid 669 3.png", "Pat David / RawTherapee Film Simulation", "CC BY-SA 4.0", False),
    ("POLACHR.BLT",  "Polaroid Polachrome",  "IR, LOMO & WILD", "hald", "HaldCLUT/Film Simulation/Color/Polaroid/Polaroid Polachrome.png", "Pat David / RawTherapee Film Simulation", "CC BY-SA 4.0", False),
    ("ANNO187.BLT",  "Anno 1870 Vintage",    "IR, LOMO & WILD", "hald", "HaldCLUT/PictureFX/AnalogFX/AnalogFX-Anno-1870-Color.png", "Marc Roovers (PictureFX AnalogFX)", "CC BY-SA 4.0", False),
    ("DAYNITE.BLT",  "Night From Day",       "IR, LOMO & WILD", "hald", "HaldCLUT/Film Simulation/Color/CreativePack-1/NightFromDay.png", "RawTherapee CreativePack-1", "CC BY-SA 4.0", True),

    # 5. BLACK & WHITE (4)
    ("HP5PLUS.BLT",  "Ilford HP5 Plus 400",  "BLACK & WHITE",   "hald", "HaldCLUT/Film Simulation/Black and White/Ilford/Ilford HP5 Plus 400.png", "Pat David / RawTherapee Film Simulation", "CC BY-SA 4.0", False),
    ("TRIX400.BLT",  "Kodak Tri-X 400",      "BLACK & WHITE",   "hald", "HaldCLUT/Film Simulation/Black and White/Kodak/Kodak TRI-X 400 4 +.png", "Pat David / RawTherapee Film Simulation", "CC BY-SA 4.0", False),
    ("KODHIE.BLT",   "Kodak HIE Infrared",   "BLACK & WHITE",   "hald", "HaldCLUT/Film Simulation/Black and White/Kodak/Kodak HIE (HS Infra).png", "Pat David / RawTherapee Film Simulation", "CC BY-SA 4.0", False),
    ("SOLARBW.BLT",  "B&W Solarization",     "BLACK & WHITE",   "hald", "HaldCLUT/PictureFX/ZilverFX/ZilverFX-B&W-Solarization.png", "Marc Roovers (PictureFX ZilverFX)", "CC BY-SA 4.0", True),
]


def main():
    os.makedirs(OUT_DIR, exist_ok=True)
    verify_hald_identity()
    identity25 = build_identity_25()

    doc_lines = [
        "# Bundled Community LUT Provenance",
        "",
        f"All {len(CATALOG)} LUTs in `assets/luts/` are open-source / Creative Commons licensed HaldCLUTs resampled to `25³` `BLT1` format with zero synthetic curve generation.",
        "",
        "| File | Title | Category | Creator / Collection | License | Source |",
        "| :--- | :--- | :--- | :--- | :--- | :--- |",
    ]

    for idx, (filename, title, cat, kind, src, creator, lic, allow_extreme) in enumerate(CATALOG, 1):
        if kind == "hald":
            src_url = HALD_BASE + urllib.parse.quote(src)
            grid = load_hald_png_bytes(fetch_cached(src_url))
        elif kind == "gmic":
            src_url = GMIC_BASE + urllib.parse.quote(src)
            grid = load_hald_png_bytes(fetch_cached(src_url))
        elif kind == "aero":
            src_url = src
            zdata = fetch_cached(src_url)
            with zipfile.ZipFile(io.BytesIO(zdata)) as zf:
                png_name = [n for n in zf.namelist() if n.lower().endswith(".png")][0]
                grid = load_hald_png_bytes(zf.read(png_name))
        else:
            raise ValueError(f"Unknown kind: {kind}")

        native_n = grid.shape[0]
        grid25 = resample_to_25(grid)
        blk, mid, wht = quality_gate(grid25, identity25, title, allow_extreme_curve=allow_extreme)
        write_blt(filename, title, grid25)
        print(f"[{idx:02d}/{len(CATALOG)}] {filename:12s} ({native_n:3d}³ -> 25³) | {title:22s} | blk={blk.round(2)} mid={mid.round(2)} wht={wht.round(2)}")
        doc_lines.append(f"| `{filename}` | {title} | {cat} | {creator} | {lic} | {src_url} |")

    with open(SOURCES_MD, "w", encoding="utf-8") as f:
        f.write("\n".join(doc_lines) + "\n")
    print(f"\nDone: wrote {len(CATALOG)} verified 25³ BLT1 files to {OUT_DIR} and documented in {SOURCES_MD}")


if __name__ == "__main__":
    main()
