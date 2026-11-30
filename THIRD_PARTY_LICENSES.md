# Third-Party Licenses & Attributions

This project incorporates or builds upon the following third-party open-source software and color-grading assets.

---

## 1. OpenMemories-Framework (`ma1co`) — MIT License

The following files from [OpenMemories-Framework](https://github.com/ma1co/OpenMemories-Framework) are compiled into the APK (`DeviceInfo.java`, `DisplayManager.java`, `BiMap.java`), along with compile-time stub interfaces (`openmemories-stubs.jar`):

```text
The MIT License (MIT)

Copyright (c) 2016 ma1co

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all
copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
SOFTWARE.
```

---

## 2. Independent JPEG Group (`libjpeg` 9f) — IJG License

`lib/armeabi/liblutproc.so` statically links decoder components from the Independent JPEG Group's `libjpeg` (release 9f, 14-Jan-2024):

> **This software is based in part on the work of the Independent JPEG Group.**

Per the IJG README: permission is granted to use, copy, modify, and distribute this software (or portions thereof) for any purpose, without fee, subject to retaining the copyright/acknowledgment notice and noting that IJG is not responsible for defects.

---

## 3. Bundled 3D LUT Assets (`assets/luts/*.BLT`)

All 31 bundled `.BLT` files are unmodified visual transforms derived by trilinearly resampling the original community HaldCLUT PNGs to `25³` `BLT1` format via [`tools/fetch_real_luts.py`](tools/fetch_real_luts.py). See [`LUT_SOURCES.md`](LUT_SOURCES.md) for the exact source URL, creator, and license of each file.

### A. RawTherapee Film Simulation Collection & CreativePack-1 — CC BY-SA 4.0
- **Creators:** Pat David, Pavlov Dmitry, Michael Ezra, and RawTherapee contributors
- **License:** [Creative Commons Attribution-ShareAlike 4.0 International (CC BY-SA 4.0)](https://creativecommons.org/licenses/by-sa/4.0/)
- **Changes made:** Resampled from native HaldCLUT PNG grids to `25³` 16-bit `BLT1` binary format (`assets/luts/`).
- **Files:** `KCHROME.BLT`, `KDP160VC.BLT`, `KDEKTAR.BLT`, `EKTACHR.BLT`, `AGFAVIS.BLT`, `BLEACH1.BLT`, `TEALORG.BLT`, `EDGYEMB.BLT`, `ANIME.BLT`, `REDSCAL.BLT`, `LOMOXPR.BLT`, `SUPXPRO.BLT`, `POLPX70.BLT`, `POL669.BLT`, `POLACHR.BLT`, `DAYNITE.BLT`, `HP5PLUS.BLT`, `TRIX400.BLT`, `KODHIE.BLT`.

### B. PictureFX HaldCLUT Collection — CC BY-SA 4.0
- **Creator:** Marc Roovers (PictureFX)
- **License:** [Creative Commons Attribution-ShareAlike 4.0 International (CC BY-SA 4.0)](https://creativecommons.org/licenses/by-sa/4.0/)
- **Changes made:** Resampled from native HaldCLUT PNG grids to `25³` `BLT1` binary format.
- **Files:** `AEROCHR.BLT`, `ANNO187.BLT`, `SOLARBW.BLT`.

### C. G'MIC Color Presets — CeCILL-2.1 / CeCILL-C
- **Creators:** David Tschumperlé / GREYC Lab, Alex Jordan, Abigail Gonzalez, and G'MIC contributors (`https://gmic.eu/color_presets/`)
- **License:** Dual-licensed under [CeCILL-2.1](https://cecill.info/licences/Licence_CeCILL_V2.1-en.html) / [CeCILL-C](https://cecill.info/licences/Licence_CeCILL-C_V1-en.html) (GPL/LGPL-compatible free software licenses).
- **Changes made:** Resampled from native HaldCLUT PNG grids to `25³` `BLT1` binary format.
- **Files:** `ONLYRED.BLT`, `REDBLUE.BLT`, `BLUEMONO.BLT`, `GOLDMONO.BLT`, `VIBCONT.BLT`, `BLADERUN.BLT`, `HONGKONG.BLT`, `ALIENGRN.BLT`, `ROTVIB.BLT`.

---

## 4. Inspirations & Acknowledgments

- [`sony-lut-camera`](https://github.com/EnglandLobster/sony-lut-camera) by EnglandLobster — inspired the zero-copy `CameraSequence` / `libcameraseq.so` grading architecture. No source code or binary assets from `sony-lut-camera` are included in this repository.
- [`Sony-PMCA-RE`](https://github.com/ma1co/Sony-PMCA-RE) by ma1co — PlayMemories Camera App reverse-engineering and APK installation tooling.

---

## 5. Trademark Disclaimer

All product, camera, and film stock names mentioned in LUT titles or documentation (including Sony, Kodak, Kodachrome, Portra, Ektar, Ektachrome, Tri-X, Agfa, Ilford, Polaroid, Lomography, and CineStill) are trademarks or registered trademarks of their respective owners. Their use is strictly descriptive to identify color-grading aesthetics; Nex6FilmSim is not affiliated with or endorsed by any of these companies.
