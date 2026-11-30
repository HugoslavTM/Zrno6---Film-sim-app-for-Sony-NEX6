package com.nex6.filmsim;

import android.content.Context;
import android.os.Environment;

import java.io.BufferedInputStream;
import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

public class LutLoader {
    public static final String CAT_KODAK = "KODAK & AGFA";
    public static final String CAT_CINEMA = "CINEMA";
    public static final String CAT_ARTSY = "POP & ARTSY";
    public static final String CAT_WILD = "IR, LOMO & WILD";
    public static final String CAT_BW = "BLACK & WHITE";
    public static final String CAT_SD = "CUSTOM [SD]";

    public static class LutEntry {
        public final String title;
        public final String category;
        public final String assetPath; // non-null if bundled .BLT asset
        public final File sdFile;      // non-null if from SD card /LUTS/
        public final boolean isCustom;

        public LutEntry(String title, String category, String assetPath, File sdFile, boolean isCustom) {
            this.title = title;
            this.category = category;
            this.assetPath = assetPath;
            this.sdFile = sdFile;
            this.isCustom = isCustom;
        }
    }

    public static class LoadedLut {
        public final String title;
        public final int size;
        public final byte[] rgb8; // size*size*size*3 scaled 0..255
        public final int lutHash;
        public final LutAnalyzer.PreviewProfile preview;

        public LoadedLut(String title, int size, byte[] rgb8, LutAnalyzer.PreviewProfile preview) {
            this.title = title;
            this.size = size;
            this.rgb8 = rgb8;
            this.lutHash = computeLutHash(size, rgb8);
            this.preview = preview;
        }
    }

    public static int computeLutHash(int size, byte[] rgb8) {
        int hash = 0x811c9dc5;
        hash = (hash ^ size) * 16777619;
        for (int i = 0; i < rgb8.length; i++) {
            hash = (hash ^ (rgb8[i] & 0xFF)) * 16777619;
        }
        return hash;
    }

    private static final String[][] BUNDLED_LUTS = new String[][]{
            // KODAK & AGFA (5)
            {"KCHROME.BLT",  "Kodak Kodachrome 64",  CAT_KODAK},
            {"KDP160VC.BLT", "Kodak Portra 160 VC",  CAT_KODAK},
            {"KDEKTAR.BLT",  "Kodak Ektar 100",      CAT_KODAK},
            {"EKTACHR.BLT",  "Ektachrome 100 VS",    CAT_KODAK},
            {"AGFAVIS.BLT",  "Agfa Vista 200",       CAT_KODAK},
            // CINEMA (2)
            {"BLEACH1.BLT",  "Bleach Bypass",        CAT_CINEMA},
            {"TEALORG.BLT",  "Teal & Orange",        CAT_CINEMA},
            // POP & ARTSY (11)
            {"ONLYRED.BLT",  "Sin City (Only Red)",  CAT_ARTSY},
            {"REDBLUE.BLT",  "Only Red & Blue",      CAT_ARTSY},
            {"BLUEMONO.BLT", "Cyanotype Duotone",    CAT_ARTSY},
            {"GOLDMONO.BLT", "Liquid Gold Mono",     CAT_ARTSY},
            {"EDGYEMB.BLT",  "Amber Noir (2-Tone)",  CAT_ARTSY},
            {"VIBCONT.BLT",  "Hyper Pop Contrast",   CAT_ARTSY},
            {"ANIME.BLT",    "Anime Cel Pop",        CAT_ARTSY},
            {"BLADERUN.BLT", "Blade Runner",         CAT_ARTSY},
            {"HONGKONG.BLT", "Hong Kong Neon",       CAT_ARTSY},
            {"ALIENGRN.BLT", "Alien Flora",          CAT_ARTSY},
            {"ROTVIB.BLT",   "Psychedelic Hue Swap", CAT_ARTSY},
            // IR, LOMO & WILD (9)
            {"AEROCHR.BLT",  "Kodak Aerochrome IR",  CAT_WILD},
            {"REDSCAL.BLT",  "Lomo Redscale 100",    CAT_WILD},
            {"LOMOXPR.BLT",  "Lomo X-Pro Slide 200", CAT_WILD},
            {"SUPXPRO.BLT",  "Superia 200 X-Pro",    CAT_WILD},
            {"POLPX70.BLT",  "Polaroid PX-70",       CAT_WILD},
            {"POL669.BLT",   "Polaroid 669",         CAT_WILD},
            {"POLACHR.BLT",  "Polaroid Polachrome",  CAT_WILD},
            {"ANNO187.BLT",  "Anno 1870 Vintage",    CAT_WILD},
            {"DAYNITE.BLT",  "Night From Day",       CAT_WILD},
            // BLACK & WHITE (4)
            {"HP5PLUS.BLT",  "Ilford HP5 Plus 400",  CAT_BW},
            {"TRIX400.BLT",  "Kodak Tri-X 400",      CAT_BW},
            {"KODHIE.BLT",   "Kodak HIE Infrared",   CAT_BW},
            {"SOLARBW.BLT",  "B&W Solarization",     CAT_BW}
    };

    private static final Map<String, LoadedLut> CACHE = Collections.synchronizedMap(
            new LinkedHashMap<String, LoadedLut>(16, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, LoadedLut> eldest) {
                    return size() > 6;
                }
            }
    );

    /** Zero-I/O instant discovery of bundled LUTs for fast app startup. */
    public static List<LutEntry> discoverBundledLuts() {
        List<LutEntry> entries = new ArrayList<LutEntry>(BUNDLED_LUTS.length);
        for (String[] row : BUNDLED_LUTS) {
            entries.add(new LutEntry(row[1], row[2], "luts/" + row[0], null, false));
        }
        return entries;
    }

    /** Background discovery of custom .CUB/.CUBE LUTs in /LUTS/ on SD card. */
    public static List<LutEntry> discoverSdLuts() {
        List<LutEntry> entries = new ArrayList<LutEntry>();
        File sdDir = getSdLutDir();
        if (sdDir.exists() && sdDir.isDirectory()) {
            File[] sdFiles = sdDir.listFiles();
            if (sdFiles != null) {
                Arrays.sort(sdFiles);
                for (File f : sdFiles) {
                    if (!f.isFile()) continue;
                    String up = f.getName().toUpperCase(Locale.US);
                    if (up.endsWith(".CUB") || up.endsWith(".CUBE")) {
                        try {
                            String title = readCubeTitleOnly(new FileInputStream(f), f.getName());
                            entries.add(new LutEntry(title + " [SD]", CAT_SD, null, f, true));
                        } catch (IOException ignored) {
                        }
                    }
                }
            }
        }
        return entries;
    }

    public static File getSdLutDir() {
        File dir = Environment.getExternalStorageDirectory();
        if (dir == null || !dir.exists()) {
            dir = new File("/mnt/sdcard");
        }
        return new File(dir, "LUTS");
    }

    public static LoadedLut getCached(LutEntry entry) {
        if (entry == null) return null;
        String key = (entry.assetPath != null) ? entry.assetPath : entry.sdFile.getAbsolutePath();
        return CACHE.get(key);
    }

    public static LoadedLut load(Context ctx, LutEntry entry) throws IOException {
        String key = (entry.assetPath != null) ? entry.assetPath : entry.sdFile.getAbsolutePath();
        LoadedLut cached = CACHE.get(key);
        if (cached != null) {
            return cached;
        }

        LoadedLut loaded;
        if (entry.assetPath != null) {
            InputStream is = ctx.getAssets().open(entry.assetPath);
            try {
                loaded = loadBinaryBlt(is, entry.title);
            } finally {
                try { is.close(); } catch (IOException ignored) {}
            }
        } else {
            int[] outSize = new int[1];
            byte[] rgb8 = NativeLut.parseCubeFile(entry.sdFile.getAbsolutePath(), outSize);
            if (rgb8 == null || outSize[0] < 2) {
                throw new IOException("Invalid .cube: " + entry.sdFile.getName());
            }
            LutAnalyzer.PreviewProfile profile = LutAnalyzer.analyze(outSize[0], rgb8);
            loaded = new LoadedLut(entry.title, outSize[0], rgb8, profile);
        }

        CACHE.put(key, loaded);
        return loaded;
    }

    private static LoadedLut loadBinaryBlt(InputStream is, String fallbackTitle) throws IOException {
        BufferedInputStream bis = new BufferedInputStream(is, 32768);
        byte[] hdr = new byte[72];
        if (readFully(bis, hdr, 72) != 72
                || hdr[0] != 'B' || hdr[1] != 'L' || hdr[2] != 'T' || hdr[3] != '1') {
            throw new IOException("Bad BLT header");
        }
        int size = (hdr[4] & 0xFF)
                | ((hdr[5] & 0xFF) << 8)
                | ((hdr[6] & 0xFF) << 16)
                | ((hdr[7] & 0xFF) << 24);
        int tlen = 0;
        while (tlen < 64 && hdr[8 + tlen] != 0) tlen++;
        String title = (tlen > 0) ? new String(hdr, 8, tlen, "UTF-8") : fallbackTitle;

        int total = size * size * size * 3;
        byte[] raw = new byte[total * 2];
        if (readFully(bis, raw, raw.length) != raw.length) {
            throw new IOException("Truncated BLT data");
        }

        byte[] rgb8 = new byte[total];
        for (int i = 0; i < total; i++) {
            int b0 = raw[i * 2] & 0xFF;
            int b1 = raw[i * 2 + 1] & 0xFF;
            int v = ((b0 | (b1 << 8)) * 255 + 32768) >> 16;
            rgb8[i] = (byte) (v < 0 ? 0 : (v > 255 ? 255 : v));
        }

        LutAnalyzer.PreviewProfile profile = LutAnalyzer.analyze(size, rgb8);
        return new LoadedLut(title, size, rgb8, profile);
    }

    private static int readFully(InputStream is, byte[] buf, int len) throws IOException {
        int off = 0;
        while (off < len) {
            int r = is.read(buf, off, len - off);
            if (r <= 0) break;
            off += r;
        }
        return off;
    }

    private static String readCubeTitleOnly(InputStream is, String fallbackName) {
        try {
            BufferedReader br = new BufferedReader(new InputStreamReader(is, "UTF-8"), 2048);
            String line;
            int count = 0;
            while ((line = br.readLine()) != null && count < 20) {
                count++;
                line = line.trim();
                if (line.startsWith("TITLE")) {
                    int q1 = line.indexOf('"');
                    int q2 = line.lastIndexOf('"');
                    if (q1 >= 0 && q2 > q1) {
                        return line.substring(q1 + 1, q2);
                    }
                    String rest = line.substring(5).trim();
                    if (rest.length() > 0) return rest;
                }
            }
        } catch (IOException ignored) {
        } finally {
            try { is.close(); } catch (IOException ignored) {}
        }
        int dot = fallbackName.lastIndexOf('.');
        return dot > 0 ? fallbackName.substring(0, dot) : fallbackName;
    }
}
