# Installing Zrno6 on the Sony NEX-6

**Zrno6** runs on the Sony NEX-6 via Sony's PlayMemories Camera App (PMCA) Android 2.3.7 environment. No firmware modification or permanent camera changes are required — it installs alongside your existing camera apps and can be uninstalled anytime.

---

## Requirements

1. **Sony NEX-6** (tested on FW 1.01) with a charged battery and an SD card inserted.
2. **Micro-USB cable** connected directly to your computer.
3. **`zrno6.apk`** — download the latest APK from the **Releases** page of this repository.
4. **[Sony-PMCA-RE](https://github.com/ma1co/Sony-PMCA-RE)** — the open-source tool used to install third-party Android APKs onto Sony cameras.

---

## Camera USB Setup (Do This First)

1. Turn on your NEX-6 and press **Menu → Setup**.
2. Set **USB Connection** to **`MTP`** (recommended for `pmca-console` / `pmca-gui`; if MTP fails, try **`Mass Storage`**).
3. Plug the camera into your PC via USB.

---

## Option A: Install with `pmca-gui` (Windows / macOS / Linux)

1. Download the latest `pmca-gui` release from [Sony-PMCA-RE Releases](https://github.com/ma1co/Sony-PMCA-RE/releases).
2. Open `pmca-gui` and click **Install app** → **Select an APK**.
3. Choose the downloaded **`zrno6.apk`** file and click **Install**.
4. Wait for the camera screen to finish updating and safely unplug the USB cable.

---

## Option B: Install with `pmca-console.py` (CLI)

1. Clone or open [Sony-PMCA-RE](https://github.com/ma1co/Sony-PMCA-RE) and set up its Python environment.
2. **Linux only:** Kill any desktop MTP/gphoto2 daemon that locks the USB interface:
   ```bash
   pkill -f 'gvfsd-(mtp|gphoto2)'
   ```
3. Install `zrno6.apk`:
   ```bash
   python3 pmca-console.py install -f /path/to/zrno6.apk
   ```
4. Once it reports success, unplug the USB cable.

---

## Launching Zrno6 on the Camera

1. On the NEX-6, press **Menu → Application → Application List**.
2. Select **Zrno6** (camera icon).
3. Press **Menu** (`ISV_KEY_SK1`) anytime inside the app (with menus closed) to exit back to the normal Sony camera mode.

---

## Adding Custom `.cube` LUTs (Optional)

You can add your own **sRGB / Rec.709** `.cube` or `.cub` 3D LUTs without rebuilding the app:

1. Create a folder named **`LUTS`** at the root of your SD card (`/LUTS/`).
2. Copy `.cube` / `.cub` files into `/LUTS/`.
3. Launch **Zrno6** — custom LUTs are loaded automatically in the background under the **`CUSTOM [SD]`** category.

> **Tip:** Avoid Log-input LUTs (like S-Log2/3 or V-Log). Zrno6 grades the camera's developed sRGB/Rec.709 output, so standard Rec.709 / sRGB LUTs give accurate colors.

---

## Troubleshooting

- **USB device busy / not found (Linux):** Run `pkill -f 'gvfsd-(mtp|gphoto2)'` right before `pmca-console.py install`, and make sure the camera is not in `PC Remote` USB mode.
- **No camera permissions / capture error:** Check `/mnt/sdcard/FILMSIM/LOG.TXT` on the SD card for detailed diagnostics (`CameraEx.open`, `HW pipeline init`, and per-shot timings).
- **Uninstalling:** Go to **Menu → Application → Application Management** on the NEX-6, select **Zrno6**, and choose **Uninstall** (or use `pmca-console.py`).
