# Nex6FilmSim Architecture & Developer Notes

Technical reference for maintaining and extending `Nex6FilmSim` on the **Sony NEX-6** (FW 1.01, Android 2.3.7 Gingerbread / API 10, ARM1136JF-S `armeabi`).

---

## 1. Platform Constraints (Critical — Do Not Violate)

1. **Android 2.3.7 / API 10 Target (`AndroidManifest.xml`):**
   - `minSdkVersion="10"`, `targetSdkVersion="10"`.
   - **`v1` JAR Signature Only:** `apksigner` MUST use `--v1-signing-enabled true --v2-signing-enabled false --v3-signing-enabled false`. Android 2.3.7 rejects v2-only APKs or mismatched signatures.
   - **Never Bundle Sony Stubs:** `../Android/openmemories-stubs.jar` must ONLY be on `javac -classpath`. Never pass it to `d8` or package `com/sony/scalar/*` or `com/sony/wifi/*` into `classes.dex` — those classes live in the camera's bootclasspath.
   - **API 10 Bionic Only in `liblutproc.so`:** `jni/build_native.sh` compiles with `-D__ANDROID_API__=10 -march=armv6 -mtune=arm1136jf-s -msoft-float -O3` against NDK GCC 4.9 and statically links `libjpeg.a`. Do not introduce NDK symbols newer than API 10 (`dlopen`, `mmap`, `pthread_*`, `stdio`, `stdlib` are safe).
2. **Memory & Asset Limits:**
   - Android 2.3.7 `AssetManager` has a ~1 MB uncompressed limit per compressed asset. `25³` `BLT1` files are `93,822` bytes (~91.6 KB), well under the limit.
   - Keep `LutLoader.CACHE` bounded (`size() > 6`, ~1.1 MB total Dalvik heap) and `PlaybackActivity.previewCache` bounded (`size() > 8` `RGB_565` bitmaps).
   - **Font Support:** NEX-6 `DroidSans.ttf` lacks Unicode emoji glyphs. Always use plain ASCII (`84%`, `84%+`, `◀`, `▶`, `▸`) in UI `TextView`s.

---

## 2. Project Layout

```text
Nex6FilmSim/
├── AndroidManifest.xml          # Package com.nex6.filmsim, API 10, permissions, 3 landscape activities
├── build.sh                     # Compiles resources (aapt), Java 1.7 -> d8 (API 10), packages .so, zipalign + v1 sign
├── LUT_SOURCES.md               # Creator, license & URL provenance for all 31 bundled LUTs
├── README.md                    # User guide, controls, quick build/install
├── THIRD_PARTY_LICENSES.md      # Open-source licenses, attributions, and trademark notice
├── ARCHITECTURE.md              # This file
├── assets/
│   ├── MAP6.BIN                 # 1680-byte PictureEffectPlus memory map fallback for CameraSequence
│   └── luts/*.BLT               # 31 binary 25^3 BLT1 LUTs (93,822 bytes each)
├── jni/
│   ├── build_native.sh          # Builds static ARMv6 libjpeg.a + lib/armeabi/liblutproc.so
│   └── lutproc.c                # Native C99 grading, UV cache, halation, grain, .cube parser, JPEG decode
├── lib/armeabi/liblutproc.so    # Prebuilt ARMv6 shared library
├── res/layout/
│   ├── activity_main.xml        # Shooting HUD, left LUT category menu, bottom-right picker toast
│   ├── activity_playback.xml    # Matrix-scaled ImageView + top/bottom bars
│   └── activity_wifi.xml        # Hotspot mode, battery, dual QR codes, status log
├── src/com/nex6/filmsim/
│   ├── MainActivity.java        # CameraEx lifecycle, HUD, key/dial routing, capture orchestration
│   ├── HwCapturePipeline.java   # Sony CameraSequence + DefaultDevelopFilter + native grading
│   ├── NativeLut.java           # JNI declarations for liblutproc.so
│   ├── LutLoader.java           # Bundled .BLT & SD /LUTS/*.cube loader + 6-entry LRU cache
│   ├── LutAnalyzer.java         # Derives EVF PictureEffect approximation from 3D LUT
│   ├── EvfPreviewController.java# Applies/restores Sony Camera.Parameters EVF preview approximations
│   ├── CameraControls.java      # Aperture/Shutter/ISO/EV/ModeDial/Focus helpers
│   ├── CameraMediaStore.java    # DCIM+FILMSIM scanner (DCF numeric sort), EXIF/MPF extractor, Avindex fallback
│   ├── PlaybackActivity.java    # In-camera photo viewer, 8-slot cache, +1/-1/+2 prefetch, matrix zoom/rotation
│   ├── WifiTransferActivity.java# Wi-Fi Direct GO / Phone Hotspot setup + QR code display
│   ├── GalleryHttpServer.java   # Lightweight HTTP/1.1 server on :8080 with cache-safe photo routing
│   ├── QrCode.java              # Pure-Java QR code generator (no external dependencies)
│   └── BatteryMonitor.java      # Sticky ACTION_BATTERY_CHANGED monitor + color/ASCII formatting
└── tools/
    └── fetch_real_luts.py       # Downloads, verifies, resamples to 25^3 BLT1, writes LUT_SOURCES.md
```

---

## 3. Binary `BLT1` Format & `fxFlags` Bitmask

### `BLT1` File Format (`assets/luts/*.BLT`)
- **Bytes `0..3`:** Magic `"BLT1"`
- **Bytes `4..7`:** `uint32_t` little-endian grid size `N` (`25` for bundled LUTs)
- **Bytes `8..71`:** 64-byte null-padded UTF-8 title
- **Bytes `72..`:** `N³ × 3` `uint16_t` little-endian RGB values scaled `0..65535`, indexed in C-order `[b][g][r][channel]` (index `((b * N + g) * N + r) * 3 + c`).
- `LutLoader.loadBinaryBlt()` reads `N` dynamically from bytes `4..7`, so any valid `N` works without Java changes.

### `fxFlags` Packed Bitmask (`MainActivity.packFxFlags()` → `lutproc.c`)
- **Bits `0..1`:** `grainLevel` (`0=Off, 1=Subtle, 2=Medium, 3=Strong`)
- **Bits `2..3`:** `grainSize` (`0=Fine, 1=Medium, 2=Coarse`)
- **Bits `4..5`:** `grainTexture` (`0=Crisp, 1=Organic, 2=Soft`)
- **Bits `6..7`:** `grainColor` (`0=Mono, 1=Subtle, 2=Film`)
- **Bits `8..9`:** `halationLevel` (`0=Off, 1=Subtle, 2=Medium, 3=Strong`)
- **Bits `10..11`:** `halationRadius` (`0=Tight, 1=Medium, 2=Wide`)
- **Bits `12..13`:** `halationThresh` (`0=Low, 1=Medium, 2=High`)
- **Bit `14`:** `halfRes` (`1` when `HW4` 4MP fast mode receives a >=3200px buffer and downsamples 2x2 in C)

---

## 4. Hardware Capture & Native Grading Pipeline

1. **Initialization (`HwCapturePipeline.open`):**
   - Calls `NativeLut.checkHwPipeline()` to verify Sony's native shared-memory symbols can be resolved via `dlopen`.
   - Forces `drive-mode=single`, `storage-fmt=jpeg`, best JPEG quality, and `IMAGE_SIZE_L` (`HW16`) or `IMAGE_SIZE_S` (`HW4`) — saving originals to restore on `release()`.
   - Opens `CameraSequence` with firmware `PictureEffectPlus*.so` memmap (or extracted `MAP6.BIN` fallback).
2. **Capture (`MainActivity.shootWithLut`):**
   - Temporarily sets EVF to Neutral (`applyNeutralBaseline`) right before `cameraEx.burstableTakePicture()` so the sensor/develop pipeline starts from neutral.
   - Inside `CameraSequence.ShutterSequenceCallback.onShutterSequence`:
     - `DefaultDevelopFilter` develops the RAW (`setRawFileStoreEnabled(activeTargetMp != 4)` writes `.ARW` in `HW16` mode).
     - Calls `cb.onHwRawDeveloped()` immediately (~0.4s) so the EVF returns to the simulated LUT preview while grading runs.
     - Calls `NativeLut.gradeOptimizedImage(img, lut.size, lut.rgb16, fxFlags)` on the `OptimizedImage` YUV422 (`UYVY`) buffer in-place.
     - Calls `seq.storeImage(img, true)` to write the graded JPEG + EXIF/DCF entry to `DCIM/`.
3. **Native C Pipeline (`jni/lutproc.c`):**
   - **ARMv6 `usat #8`:** Inline assembly saturation in `clamp_u8()`.
   - **Persistent 16,384-slot `mmap` UV Slice Cache:** Caches 256-luma-entry packed YUV LUT evaluations per `(U, V)` chroma pair (~16 MB anonymous `mmap`), keyed by FNV-1a hash of the LUT. Evicts 2,048 slots FIFO when full, and runs lock-free in single-thread mode on the single-core ARM11.
   - **Tetrahedral Interpolation:** `eval_lut_tetra_fast()` on `uint8` LUT with precomputed `idxLut[256]` / `fracLut[256]`.
   - **Halation:** Optional downsampled (8x8 grid) 3-pass separable box blur of highlight-thresholded red/warm energy with `haloRowNonZero` row skipping.
   - **Film Grain:** Pre-scaled `lumaScale[256]` & `chromaScale[256]` curves, 2D-filtered luma noise (`prevY`), and 2-pair dye-cloud chroma noise (`prevU`/`prevV`). In `halfRes` (`HW4`) mode, `effGrainSize` steps down 1 level and `lumaAmp` scales by `154/256` (~0.60x) to match 16MP grain appearance.

---

## 5. Playback & Wi-Fi Gallery Architecture

- **`CameraMediaStore.java`:**
  - Scans `DCIM/*/*.JPG` (sorted numerically by DCF folder `100MSDCF` and 4-digit file counter so AdobeRGB `_DSCxxxx.JPG` and sRGB `DSC0xxxx.JPG` sort in true capture order) + `FILMSIM/SIM*.JPG`, then sorts by `mtime` (with 2s FAT32 tolerance + DCF tie-break).
  - `readJpegPreviews(file, wantMpf)` extracts EXIF IFD1 thumbnail, EXIF orientation, and Sony's embedded CIPA MPF large preview (`1616×1080`) in a single `RandomAccessFile` pass.
- **`PlaybackActivity.java`:**
  - Uses `NativeLut.decodePhotoPreviewRgb565` (single-open `libjpeg` `jpeg_mem_src` + `JDCT_IFAST`), caches up to 8 `PreviewEntry` objects, and prefetches `+1`, `-1`, `+2`.
  - Applies EXIF orientation inside `applyZoomMatrix()` via `Matrix.postRotate` — zero extra rotated `Bitmap` allocations, eliminating Gingerbread `OutOfMemoryError` rotation flips.
- **`GalleryHttpServer.java` & `WifiTransferActivity.java`:**
  - `sendHtml()` sends `Cache-Control: no-store, no-cache, must-revalidate, max-age=0` + `Pragma: no-cache` + `Expires: 0`.
  - `/thumb`, `/preview`, and `/download` URLs carry `?i=<idx>&k=<urlEncodedDataPath>&v=<mtime>_<size>`, and `resolveItem()` matches by `k` (`dataPath`) rather than mutable list index `i`, preventing mobile browsers from serving stale cached thumbnails after new shots.
  - QR URLs append `/?t=<epochSec>` and Refresh/Prev/Next links append `&t=<epochMs>`.

---

## 6. NEX-6 Hardware Gotchas

- **Trash/Delete Key Code:** The NEX-6 bottom-right Trash button emits `ScalarInput.ISV_KEY_SK2` (`513`), NOT `ISV_KEY_DELETE` (`595`). Both `onKeyDown` and `onKeyUp` must return `true` for `ISV_KEY_SK2` (and `ISV_KEY_AEL`), otherwise Sony's system handler intercepts key-up and exits to the Application List.
- **Auto Power-Off During Wi-Fi:** `WifiTransferActivity` broadcasts `com.android.server.DAConnectionManagerService.apo` with `apo_info = "APO/NO"` on `onResume()` and `"APO/NORMAL"` on `onPause()`.
- **AEL Bounce Guard:** `WifiTransferActivity` ignores `ISV_KEY_AEL` within 250ms of `onResume()` and requires `event.getRepeatCount() == 0` so holding/releasing `AEL` doesn't immediately close the screen.
- **AF Focus Modes (`CameraControls.java`):** On `initSession()`, if an AF lens is mounted, focus defaults to `AF-S` (`"auto"` + `"af-s"` + `"center"`), saving `origFocusMode` and `origAutoFocusMode` to restore on `onPause()`.
