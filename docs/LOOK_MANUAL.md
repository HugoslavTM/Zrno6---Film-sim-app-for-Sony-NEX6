# Zrno6 — Look Settings Manual

Visual reference for every **Film FX** parameter (Grain + Halation) and all **31 bundled open-source 3D LUTs** in **Zrno6**. Every image below was rendered using the exact `lutproc.c` math and the actual `.BLT` files inside the app.

---

## Quick Controls Cheat Sheet

- **Choose Film / Look:** Press **Left (`Drive`)** → **Left/Right** switches category, **Up/Down/Dials** picks the LUT (live EVF updates immediately).
- **Tune Film FX (Grain & Halation):** Press **Movie/Rec** to open the Film FX Menu with live preview → **Up/Down** selects any of the 8 settings, **Left/Right/Dials** changes the value, **OK / Rec** closes.
- **Cycle Display Mode:** Press **Up (`DISP`)** to cycle through `Full` → `Minimal` → `Clean` → **`Data Dashboard`** (LCD-only rangefinder telemetry screen; EVF stays normal when you look through it!).
- **Toggle EVF Preview Mode:** Press **OK** (when menus are closed) to switch live view between `SIM` (approximate Picture Effect preview) and `NEU` (neutral unfiltered viewfinder). Saved photos are identical either way.
- **4MP vs 16MP / Mode Lock (`A*`):**
  - **Short-press `Fn`:** toggles `HW16` (16MP RAW+JPG) ↔ `HW4` (4MP Fast JPG). Grain size and strength automatically calibrate so 4MP and 16MP match visually.
  - **Long-press `Fn` (`>= 0.6s`):** toggles **Force Aperture Priority (`A*`)**, locking the camera to Aperture Priority and ignoring the physical mode dial.
- **Custom SD LUTs:** Place any sRGB/Rec.709 `.cube` or `.cub` file in `/LUTS/` on the SD card to load it under **`CUSTOM [SD]`**.

---

## 1. Film Grain (FX `1/8` – `4/8`)

Grain is applied in YUV space using a **directionless 2D multi-scale generator** (zero horizontal/vertical streaking) and weighted by a **midtone bell curve** peaking at `Y = 118` so deep shadows and bright highlights stay clean.

### `1/8` Grain Strength (`Off` · `Very Subtle` · `Subtle` *(default)* · `Medium` · `Strong` · `Heavy` · `Extreme`)

Controls overall grain amplitude (`0`, `9`, `16`, `26`, `40`, `58`, `80` base units, modulated by texture/size compensation and the midtone curve).

![Grain Strength](visuals/01_grain_strength.png)

### `2/8` Grain Size (`Micro` · `Fine` · `Medium` *(default)* · `Coarse` · `Chunky`)

Controls the physical cluster scale of the silver halide / dye clumps:
- **`Micro`:** Pure `1×1` pixel specks — ultra-fine modern 50/100-ISO film look.
- **`Fine`:** `37.5%` square `2×2` clumps + `62.5%` `1×1` specks — crisp 100/200-ISO 35mm feel.
- **`Medium` *(default)*:** `50%` square `2×2` clumps + `50%` `1×1` specks — classic 400-ISO 35mm feel.
- **`Coarse`:** `62.5%` square `4×4` clumps + `37.5%` `1×1` specks — pushed 1600/3200-ISO or 16mm texture.
- **`Chunky`:** `75%` square `8×8` clumps + `25%` `1×1` specks — bold Super-8 / heavy archival grit.
*(In `HW4` 4MP mode, size steps down 1 level and amplitude scales by `~0.71×` / `~0.60×` so grain matches 16MP.)*

![Grain Size](visuals/02_grain_size.png)

### `3/8` Grain Texture (`Crisp` · `Organic` *(default)* · `Soft`)

Controls how each grain speck blends into its neighbors (with automatic amplitude compensation):
- **`Crisp`:** Raw unsmoothed pixel-for-pixel bite — gritty pushed Tri-X / sharp scan look.
- **`Organic` *(default)*:** Symmetric 5-tap cross filter (`50%` center + `12.5%` each cardinal neighbor) — irregular natural film clusters.
- **`Soft`:** Symmetric 9-tap 3×3 filter (`25%` center, `12.5%` edges, `6.25%` corners) — creamy C-41 dye-cloud / optical enlarger look.

![Grain Texture](visuals/03_grain_texture.png)

### `4/8` Grain Color (`Mono` *(default)* · `Subtle` · `Film` · `Vivid`)

Controls color dye-cloud variation (smoothed over square `2×2` chroma blocks with a 9-tap 3×3 filter):
- **`Mono` *(default)*:** Luminance-only grain (cleanest, best for B&W and crisp color).
- **`Subtle`:** Adds `40%` chroma dye-cloud variation — authentic modern Kodak/Fuji color negative.
- **`Film`:** Adds `75%` chroma dye-cloud variation — rich vintage C-41 / high-ISO color film.
- **`Vivid`:** Adds `120%` chroma dye-cloud variation — expressive high-ISO / expired color stock speckles.

![Grain Color](visuals/04_grain_color.png)

---

## 2. Halation (FX `5/8` – `8/8`)

Simulates light bouncing off the film base back through the red-sensitive emulsion layer (like **CineStill 800T**). It builds a `1/4`-resolution highlight map with a **smooth soft-knee nonlinear curve** (`~t^2.55`) and a **dual-scale PSF** (tight warm-orange core at `1/4` + wide deep-crimson outer bloom at `1/8`), so intense light sources bloom wide and bright while weaker highlights fade out smoothly to zero.

### `5/8` Halation Strength (`Off` *(default)* · `Subtle` · `Medium` · `Strong` · `Heavy` · `Extreme`)

Controls glow intensity (`0`, `40`, `80`, `130`, `190`, `255` gain):

![Halation Strength](visuals/05_halation_strength.png)

### `6/8` Halo Radius & `7/8` Halo Threshold

- **Halo Radius (`Micro` · `Tight` · `Medium` *(default)* · `Wide` · `X-Wide` · `Huge`):** Controls both the tight core (`1–10` on `1/4`) and wide outer bloom (`2–22` on `1/8`). `Micro`/`Tight` hug neon tubes cleanly; `X-Wide`/`Huge` create dramatic atmospheric bloom.
- **Halo Threshold (`Very Low` · `Low` · `Medium` *(default)* · `High` · `Specular`):** Sets the smooth soft-knee onset (`Y > 148 / 172 / 196 / 216 / 232`) — intensity ramps up smoothly rather than cutting on abruptly.
  - **`Very Low` (`Y > 185`) / `Low` (`Y > 205`):** Glows on bright signs, sunlit concrete, and bright skies.
  - **`Medium` (`Y > 224`, default):** Glows on bright windows, lamps, and specular highlights.
  - **`High` (`Y > 238`) / `Specular` (`Y > 248`):** Only triggers on clipped bulbs, sun orbs, and direct reflections.

![Halation Radius and Threshold](visuals/06_halation_radius_thresh.png)

### `8/8` Halo Area Limit (`Off (Always)` *(default)* · `1/2` · `1/3` · `1/5` · `1/8` · `1/12` · `1/20`)

Automatically suppresses halation whenever **more than `1/X` of the frame** exceeds the Halo Threshold (and skips the blur pass completely, saving time too!):
- **Daytime skies / bright clouds** typically cover `25%–60%` of the frame → **`1/5 (20%)` or `1/8 (12%)`** cleanly disables halation in daylight.
- **Night streetlamps / neon signs** typically cover `< 5%–10%` of the frame → halation stays active at night!

![Halation Area Limit](visuals/06b_halation_area_limit.png)

---

## 3. Bundled 3D LUTs (31 Open-Source Community Looks)

Each contact sheet shows the **exact `25³` `.BLT` LUT** on a classic red-and-cream **Tatra K2** tram in Brno (with lush green foliage, sky, and dark rails — Wikimedia Commons: *Brno, Město Brno, Moravské náměstí, Tatra K2 (2).jpg*) plus 6 color swatches (**Red · Skin · Green · Blue · Yellow · Shadow-to-Highlight Ramp**).

### Category 1: `KODAK & AGFA` (5 LUTs)
Kodachrome 64 *(default)*, Portra 160 VC, Ektar 100, Ektachrome 100 VS, and Agfa Vista 200 (RawTherapee Film Simulation Collection, CC BY-SA 4.0).

![Kodak and Agfa LUTs](visuals/08_luts_kodak_agfa.png)

### Category 2: `CINEMA` (2 LUTs)
Bleach Bypass and Teal & Orange (RawTherapee CreativePack-1, CC BY-SA 4.0).

![Cinema LUTs](visuals/09_luts_cinema.png)

### Category 3: `POP & ARTSY` (11 LUTs)
Selective color (`Sin City`, `Only Red & Blue`), duotones (`Cyanotype`, `Liquid Gold`, `Amber Noir`), high-contrast pop (`Hyper Pop Contrast`, `Anime Cel Pop`), neon (`Blade Runner`, `Hong Kong Neon`), and surreal hue shifts (`Alien Flora`, `Psychedelic Hue Swap`) (G'MIC CeCILL-2.1/C & RawTherapee CC BY-SA 4.0).

![Pop and Artsy LUTs](visuals/10_luts_pop_artsy.png)

### Category 4: `IR, LOMO & WILD` (9 LUTs)
Marc Roovers' **PictureFX Kodak Aerochrome IR** (turns green foliage magenta-red), Lomography Redscale & X-Pro, Superia X-Pro, Polaroid PX-70 / 669 / Polachrome, Anno 1870 Vintage, and Night From Day (CC BY-SA 4.0).

![IR Lomo and Wild LUTs](visuals/11_luts_ir_lomo_wild.png)

### Category 5: `BLACK & WHITE` (4 LUTs)
Ilford HP5 Plus 400, Kodak Tri-X 400, Kodak HIE Infrared, and PictureFX B&W Solarization (CC BY-SA 4.0).

![Black and White LUTs](visuals/12_luts_bw.png)

---

## 4. Ready-to-Shoot Recipes

| Vibe | LUT | Grain (`Str / Size / Tex / Col`) | Halation (`Str / Rad / Thr / Area`) |
| :--- | :--- | :--- | :--- |
| **Everyday Classic** | `Kodak Kodachrome 64` | `Subtle / Fine / Organic / Mono` | `Off` |
| **Warm Portrait** | `Kodak Portra 160 VC` | `Subtle / Fine / Soft / Subtle` | `Off` |
| **Night Neon Cinema** | `Teal & Orange` or `Bleach Bypass` | `Medium / Medium / Soft / Subtle` | `Medium / Medium / High / 1/8` |
| **Sunny Vivid Travel** | `Kodak Ektar 100` | `Very Subtle / Micro / Organic / Mono` | `Subtle / Tight / High / 1/8` |
| **Gritty Street B&W** | `Kodak Tri-X 400` | `Strong / Coarse / Crisp / Mono` | `Off` |
| **Surreal IR Foliage** | `Kodak Aerochrome IR` | `Subtle / Fine / Organic / Mono` | `Off` |
| **Graphic Pop Art** | `Sin City (Only Red)` or `Hyper Pop Contrast` | `Off` | `Off` |
