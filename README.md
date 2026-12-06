# Zrno6

**Zrno6** (*"zrno"* = grain) is an open-source in-camera **3D LUT film simulation, organic film grain, and halation** app for the **Sony NEX-6** (PlayMemories Camera App / Android 2.3.7, ARMv6). On-camera processing takes roughly **~10s per full-res 16MP image** or **~5s per 4MP image**.

- **[Installation Guide (docs/INSTALL.md)](docs/INSTALL.md)** — How to install `zrno6.apk` from **Releases** onto your NEX-6 and add custom `.cube` LUTs.
- **[Look Settings Manual (docs/LOOK_MANUAL.md)](docs/LOOK_MANUAL.md)** — Visual reference for all 8 Film FX parameters (Grain + Halation) and all 31 bundled LUTs.
- **[Architecture Notes (ARCHITECTURE.md)](ARCHITECTURE.md)** — Technical overview of the zero-copy `CameraSequence` + ARMv6 C99 pipeline.

It grades 16MP RAW+JPG and 4MP Fast JPG captures directly inside Sony's zero-copy hardware `CameraSequence` pipeline (`liblutproc.so`) and saves standard EXIF-tagged JPEGs straight to `DCIM/`, with an approximate live EVF preview, fast in-camera playback, and a built-in Wi-Fi web gallery for phone transfer.

---

## Features

- **Zero-Copy Hardware Pipeline (`HwCapturePipeline` + `lutproc.c`):**
  - **HW 16MP (`HW16`):** Develops RAW + saves `.ARW` + grades the 16MP YUV422 buffer in-place (~0.4s RAW develop + ~8.4s LUT/Grain/Halation + ~0.8s JPEG store).
  - **HW 4MP (`HW4`):** Fast 4MP JPEG-only mode for quick snapshots.
  - **Immediate EVF Restore:** Live view switches back from Neutral to the simulated LUT preview right after RAW develop (~0.4s) while grading finishes in the background.
- **31 Open-Source Community 3D LUTs (`25³` `BLT1`):**
  - Organized into 5 navigable categories: `KODAK & AGFA`, `CINEMA`, `POP & ARTSY`, `IR, LOMO & WILD`, and `BLACK & WHITE`.
  - Zero synthetic/generated LUTs; all bundled LUTs are converted from open-source / Creative Commons HaldCLUT `.png` sources. See [LUT_SOURCES.md](LUT_SOURCES.md) for full provenance, [THIRD_PARTY_LICENSES.md](THIRD_PARTY_LICENSES.md) for licenses & attributions, and [docs/LOOK_MANUAL.md](docs/LOOK_MANUAL.md) for visual examples of all Film FX & LUTs.
  - Drop custom sRGB/Rec.709 `.CUB` or `.CUBE` files into `/LUTS/` on the SD card to load them under `CUSTOM [SD]`.
- **Film FX (7 Tunable Parameters):**
  - **Grain:** Strength (`Off` / `Subtle` / `Medium` / `Strong`), Size (`Fine` / `Medium` / `Coarse`), Texture (`Crisp` / `Organic` / `Soft`), Color (`Mono` / `Subtle` / `Film`).
  - **Halation:** Strength (`Off` / `Subtle` / `Medium` / `Strong`), Radius (`Tight` / `Medium` / `Wide`), Threshold (`Low` / `Medium` / `High`).
- **Fast In-Camera Playback (`PlaybackActivity`):**
  - Native `libjpeg` preview decoding, 8-slot LRU bitmap cache, neighbor prefetching, 5-step zoom & pan, and zero-copy EXIF matrix rotation.
- **Wi-Fi Phone Transfer (`WifiTransferActivity` + `GalleryHttpServer`):**
  - Camera Wi-Fi Direct Hotspot or Phone Hotspot mode, side-by-side Wi-Fi + Gallery QR codes, and a mobile web gallery on port `8080`.
- **Live Battery Indicator (`BatteryMonitor`):**
  - Color-coded charge percentage (`84%`, `84%+` when charging) shown on the Shooting HUD, Playback top bar, and Wi-Fi screen.

---

## Sample Photos (Straight Out of Camera) & Wi-Fi Web UI

All photos below were graded **directly in-camera on the Sony NEX-6** with zero external post-processing (resized for web display):

### Before & After (Original RAW vs. Zrno6 In-Camera)

#### Night Train Platform — Halation, Warm Highlights & Film Grain
| Original (Unedited RAW) | Zrno6 (In-Camera SOOC) |
| :---: | :---: |
| ![Night platform original](docs/examples/ba_4302_orig.jpg) | ![Night platform Zrno6](docs/examples/ba_4302_zrno6.jpg) |

#### Metro Underpass — Film Color Shift & Shadow Contrast
| Original (Unedited RAW) | Zrno6 (In-Camera SOOC) |
| :---: | :---: |
| ![Metro underpass original](docs/examples/ba_4088_orig.jpg) | ![Metro underpass Zrno6](docs/examples/ba_4088_zrno6.jpg) |

#### Night Street & Van — Taillight Halation, Light Trails & Grain
| Original (Unedited RAW) | Zrno6 (In-Camera SOOC) |
| :---: | :---: |
| ![Night street original](docs/examples/ba_4286_orig.jpg) | ![Night street Zrno6](docs/examples/ba_4286_zrno6.jpg) |

#### Hlavni Nadrazi — Fluorescent Tube Halation & Tonal Balance
| Original (Unedited RAW) | Zrno6 (In-Camera SOOC) |
| :---: | :---: |
| <img src="docs/examples/ba_4318_orig.jpg" alt="Station bench original" width="380"> | <img src="docs/examples/ba_4318_zrno6.jpg" alt="Station bench Zrno6" width="380"> |

#### Night Tram — Point-Source Halation & Organic Grain
| Original (Unedited RAW) | Zrno6 (In-Camera SOOC) |
| :---: | :---: |
| <img src="docs/examples/ba_4404_orig.jpg" alt="Night tram original" width="380"> | <img src="docs/examples/ba_4404_zrno6.jpg" alt="Night tram Zrno6" width="380"> |

### More Straight-Out-of-Camera Shots

| | | |
| :---: | :---: | :---: |
| ![SOOC Sample 1](docs/examples/sooc_4090.jpg) | ![SOOC Sample 2](docs/examples/sooc_4156.jpg) | ![SOOC Sample 3](docs/examples/sooc_4198.jpg) |

### Early Pre-Release Test Shots

> **Note:** The three photos below (`prerelease_3933`, `prerelease_4054`, `prerelease_4064`) were taken during early pre-release testing. The slight grain streakiness visible in them has since been **fixed** in v1.0.0 using a directionless 2D multi-scale grain generator.

| | | |
| :---: | :---: | :---: |
| ![Pre-release Sample 1](docs/examples/prerelease_3933.jpg) | ![Pre-release Sample 2](docs/examples/prerelease_4054.jpg) | ![Pre-release Sample 3](docs/examples/prerelease_4064.jpg) |

### Built-in Wi-Fi Web Gallery

Connect your phone via the on-camera QR codes to browse and download JPEGs directly from the NEX-6:

<img src="docs/examples/wifi_web_ui.png" alt="Zrno6 Wi-Fi Web Gallery" width="260">

---

## Camera Controls

### Shooting Screen (`MainActivity`)

| Button / Dial | Action |
| :--- | :--- |
| **Top Dial** | Aperture (`A`/`M`), Shutter (`S`), Program Shift (`P`), or active picker value |
| **Rear Control Wheel** | Shutter (`M`), ISO (`A`/`S`/`P`), or active picker / LUT stock |
| **Left** (`Drive`) | Open **LUT Category Menu** (`Left/Right`: Category, `Up/Down/Dial/Wheel`: Stock) |
| **Right** | Open **ISO** picker / step ISO |
| **Down** | Open **EV Compensation** picker / step EV |
| **Up** | Cycle HUD layout (`Full` → `Minimal` → `Clean`), or navigate open picker |
| **OK / Center** | Close active picker, or toggle **EVF Sim Preview vs. Neutral** |
| **Movie / Rec** (`ISV_KEY_STASTOP`) | Open/close **Film FX** 7-parameter menu (`Up/Dn`: setting, `Lt/Rt/Dials`: value) |
| **Fn** | Toggle **`HW16`** (16MP RAW+JPG) ↔ **`HW4`** (4MP Fast JPG) |
| **Delete / Trash** (`ISV_KEY_SK2`) | Cycle Focus Mode (`AF-S` → `AF-C` → `DMF` → `MF`) when an AF lens is mounted |
| **AEL** | Open **Wi-Fi Transfer** |
| **Play** | Open **Playback Gallery** |
| **Half-Shutter** (`S1`) | Trigger Auto Focus (closes LUT menu if open) |
| **Full-Shutter** (`S2`) | Capture & grade photo |
| **Menu** (`ISV_KEY_SK1`) | Close active picker, or exit app to Sony Application List |

### Playback Screen (`PlaybackActivity`)

| Button / Dial | Action |
| :--- | :--- |
| **Dial / Wheel / Left / Right** | Scroll photos (or pan Left/Right when zoomed) |
| **OK / Center** | Enter zoom (`2.0x`) / reset zoom (`1.0x`) |
| **Up** | Toggle clean view (or pan Up when zoomed) |
| **Down** | Pan Down when zoomed |
| **Play / Menu** | Return to camera |

### Wi-Fi Transfer Screen (`WifiTransferActivity`)

| Button | Action |
| :--- | :--- |
| **Fn** | Toggle **Camera Hotspot** (Wi-Fi Direct) ↔ **Phone Hotspot** (client) |
| **AEL / Play / Menu / Del** | Close Wi-Fi server and return to camera |

---

## Managing LUTs

### Adding Custom LUTs via SD Card
Place standard **sRGB / Rec.709** `.cube` or `.cub` files in `/LUTS/` on the NEX-6 SD card. They are discovered in the background on startup under the **`CUSTOM [SD]`** category. (Avoid Log-input LUTs like S-Log2/3 or V-Log, as the camera JPEG/develop output is sRGB.)

### Updating the Bundled LUT Catalog
The bundled `assets/luts/*.BLT` files are built by [tools/fetch_real_luts.py](tools/fetch_real_luts.py):
1. Downloads `.cube` / HaldCLUT `.png` files (caching raw downloads in `/tmp/nex6_real_luts_cache/`).
2. Runs a self-test against `Hald CLUT Identity 12.png` (`max_err < 0.003`) and an sRGB black/midgrey/white quality gate on every LUT.
3. Resamples to `25³` `BLT1` format (`93,822` bytes per file) and updates [LUT_SOURCES.md](LUT_SOURCES.md).
4. Matching filenames, titles, and categories are listed in `BUNDLED_LUTS` inside [src/com/nex6/filmsim/LutLoader.java](src/com/nex6/filmsim/LutLoader.java).

```bash
python3 tools/fetch_real_luts.py
```

---

## Build, Verify & Install

### Prerequisites (Expected Relative Paths)
`build.sh` and `jni/build_native.sh` expect the sibling `Android/` and `OpenMemories-Framework/` directories under the parent `NEX_6/` workspace:
- `../Android/jdk` (JDK)
- `../Android/sdk/platforms/android-10/android.jar` & `../Android/sdk/build-tools/30.0.3` (`aapt`, `d8`, `zipalign`, `apksigner`, `dexdump`)
- `../Android/ndk` (NDK with `arm-linux-androideabi-4.9`) & `../Android/libjpeg`
- `../Android/openmemories-stubs.jar` & `../Android/debug.keystore`
- `../OpenMemories-Framework`

### Build & Verify
```bash
# Optional: force-rebuild native liblutproc.so (build.sh also runs this if lutproc.c is newer)
bash jni/build_native.sh

# Build signed zrno6.apk
bash build.sh

# Verify v1-only JAR signature (required by Android 2.3.7)
../Android/sdk/build-tools/30.0.3/apksigner verify --verbose zrno6.apk

# Verify no Sony stub classes were bundled into classes.dex (must print nothing)
../Android/sdk/build-tools/30.0.3/dexdump -f zrno6.apk | grep "Class descriptor" | grep -E "com/sony/(scalar|wifi)"
```

### Install to Sony NEX-6
Connect the NEX-6 via USB (MTP/Mass Storage mode as required by `pmca-console.py`), kill any GVFS MTP/gphoto2 daemon holding the USB interface, and run from `../Sony-PMCA-RE`:

```bash
cd ../Sony-PMCA-RE
pkill -f 'gvfsd-(mtp|gphoto2)' ; .venv/bin/python pmca-console.py install -f ../Nex6FilmSim/zrno6.apk
```

### On-Camera Logs & Output
- **Runtime Log:** `/mnt/sdcard/FILMSIM/LOG.TXT` on the SD card (logs `CameraEx.open` errors, HW pipeline init info, and per-shot `dev`/`lut`/`store` timings).
- **Captured Photos:** Saved to `DCIM/100MSDCF/` (with `.ARW` alongside `.JPG` in `HW16` mode).
- **Saved App Preferences:** `SharedPreferences` (`nex6_filmsim_prefs`) stores last LUT title, `HW16`/`HW4` mode, EVF sim toggle, display mode, and all 8 Film FX parameters.

---

## License, Credits & Third-Party Notices

**Zrno6** is licensed under the **GNU General Public License v3.0 ([LICENSE](LICENSE))** — forks and modifications are welcome, and any distributed derivative works must remain open-source under GPL-3.0. Third-party libraries and bundled LUT assets remain under their respective licenses:

- **OpenMemories-Framework** (`ma1co`) — MIT License (`DeviceInfo.java`, `DisplayManager.java`, `BiMap.java`, and compile-time stubs).
- **Independent JPEG Group (`libjpeg` 9f)** — *"This software is based in part on the work of the Independent JPEG Group."*
- **Bundled 3D LUTs:**
  - **RawTherapee Film Simulation Collection & CreativePack-1** (Pat David, Pavlov Dmitry, Michael Ezra, et al.) — **CC BY-SA 4.0** (resampled to `25³` `BLT1`).
  - **Marc Roovers / PictureFX** (`AEROCHR.BLT`, `ANNO187.BLT`, `SOLARBW.BLT`) — **CC BY-SA 4.0** (resampled to `25³` `BLT1`).
  - **G'MIC Color Presets** (David Tschumperlé / GREYC Lab, Alex Jordan, Abigail Gonzalez) — **CeCILL-2.1 / CeCILL-C** (resampled to `25³` `BLT1`).
- **Inspiration & Ecosystem:** Inspired by the `CameraSequence` / `PictureEffectPlus` research in [`sony-lut-camera`](https://github.com/EnglandLobster/sony-lut-camera) (EnglandLobster) and built for [`Sony-PMCA-RE`](https://github.com/ma1co/Sony-PMCA-RE) (ma1co).

See [THIRD_PARTY_LICENSES.md](THIRD_PARTY_LICENSES.md) and [LUT_SOURCES.md](LUT_SOURCES.md) for complete license texts, per-LUT provenance, and trademark disclaimers.
