# Future Upgrade Ideas

Small potential optimizations and quality investigations noted during performance profiling:

1. **Investigate NEX-6 JPEG Quality (`q=50`)**
   - `LOG.TXT` shows Sony's `DefaultDevelopFilter` writing `large q=50` JPEGs.
   - Check `jpeg-quality-values` in the camera parameters on-device to see whether Sony's firmware allows setting a higher `jpeg-quality` (e.g., `85`–`95`) on `DefaultDevelopFilter`.

2. **Reuse Halation Scratch Buffers Across Shots**
   - `build_halation_map()` in `jni/lutproc.c` currently allocates and frees `haloGrid`, `tmp`, and `haloRowNonZero` per shot.
   - Reusing persistent buffers across captures would avoid per-shot `malloc`/`free` overhead (minor win, ~10–20 ms).

3. **Grain Inner-Loop Micro-Optimization**
   - `apply_luma_grain_row_full()` and `apply_luma_chroma_grain_row_full()` in `jni/lutproc.c` still perform per-pixel `lumaScale[ny]` lookups and `clamp_u8` calls.
   - Minor gains possible here, though much smaller than the LUT UV-cache work.
