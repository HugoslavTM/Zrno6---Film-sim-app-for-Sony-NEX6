package com.nex6.filmsim;

import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.hardware.Camera;
import android.os.Bundle;
import android.os.Handler;
import android.view.KeyEvent;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.RelativeLayout;
import android.widget.TextView;
import com.github.ma1co.openmemories.framework.DisplayManager;
import com.sony.scalar.hardware.CameraEx;
import com.sony.scalar.sysutil.ScalarInput;

import java.io.BufferedWriter;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.FileWriter;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

public class MainActivity extends Activity implements SurfaceHolder.Callback, DisplayManager.Listener {
    private static final String PREFS_NAME = "nex6_filmsim_prefs";
    private static final String[] GRAIN_NAMES = new String[]{
            "Off", "Very Subtle", "Subtle", "Medium", "Strong", "Heavy", "Extreme"
    };
    private static final String[] GRAIN_SIZE_NAMES = new String[]{
            "Micro", "Fine", "Medium", "Coarse", "Chunky"
    };
    private static final String[] GRAIN_TEX_NAMES = new String[]{"Crisp", "Organic", "Soft"};
    private static final String[] GRAIN_COLOR_NAMES = new String[]{"Mono", "Subtle", "Film", "Vivid"};
    private static final String[] HALO_NAMES = new String[]{
            "Off", "Subtle", "Medium", "Strong", "Heavy", "Extreme"
    };
    private static final String[] HALO_RADIUS_NAMES = new String[]{
            "Micro", "Tight", "Medium", "Wide", "X-Wide", "Huge"
    };
    private static final String[] HALO_THRESH_NAMES = new String[]{
            "Very Low", "Low", "Medium", "High", "Specular"
    };
    private static final String[] HALO_AREA_LIMIT_NAMES = new String[]{
            "Off (Always)", "1/2 (50%)", "1/3 (33%)", "1/5 (20%)", "1/8 (12%)", "1/12 (8%)", "1/20 (5%)"
    };
    private static final String[] LUT_SPEED_NAMES = new String[]{
            "Exact (8-bit)", "Fast (7-bit)"
    };
    private static final String[] FX_PARAM_LABELS = new String[]{
            "Grain Strength", "Grain Size", "Grain Texture", "Grain Color",
            "Halation", "Halo Radius", "Halo Threshold", "Halo Area Limit",
            "LUT Speed"
    };
    private static final String[] FX_PARAM_DESCS = new String[]{
            "Amount of film grain added across midtones (fades in deep shadows and highlights).",
            "Clump size of grain particles: Micro (1x1) up to Chunky (8x8).",
            "Micro-contrast of grain: Crisp (raw), Organic (film-like), or Soft (smooth).",
            "Color dye noise in grain: Mono (B&W) through Vivid color speckles.",
            "Red-orange glow around bright lights (CineStill-style anti-halation).",
            "Spread distance of the red-orange halation glow.",
            "Minimum brightness required for a light source to trigger halation.",
            "Suppresses halation completely if more than 1/X of the frame is bright (blocks daytime skies).",
            "Fast (7-bit) speeds up LUT grading ~25-40% with negligible chroma rounding; Exact (8-bit) uses full precision."
    };
    private static final int FX_PARAM_COUNT = 9;
    private static final int FX_MENU_ROWS = 5;

    private static final int COL_AMBER = 0xFFE09F5A;
    private static final int COL_AMBER_BG = 0x2EE09F5A;
    private static final int COL_CREAM = 0xFFF3E9D2;
    private static final int COL_CREAM_SUB = 0xFFD6C9B8;
    private static final int COL_DIM = 0x70B8A99A;
    private static final int COL_RETICLE = 0x99F3E9D2;
    private static final int COL_AF_LOCK = 0xFF8FBC8F;
    private static final int COL_AF_WARN = 0xFFD97A54;
    private static final int COL_GREEN = 0xFF8FBC8F;
    private static final int COL_MUTED = 0xFFB8A99A;

    private static final long PREVIEW_DEBOUNCE_MS = 150L;
    private static final long LUT_LOAD_DEBOUNCE_MS = 90L;
    private static final long SAVE_DEBOUNCE_MS = 1000L;
    private static final long MODE_DIAL_DEBOUNCE_MS = 180L;
    private static final long FN_LONG_PRESS_MS = 600L;
    private static final long STATUS_CLEAR_MS = 2500L;
    private static final long SHUTTER_WATCHDOG_MS = 3000L;
    private static final long PICKER_TIMEOUT_MS = 2800L;
    private static final long FX_PICKER_TIMEOUT_MS = 15000L;
    private static final long LUT_MENU_TIMEOUT_MS = 15000L;

    private static final int PICKER_NONE = 0;
    private static final int PICKER_LUT = 1;
    private static final int PICKER_ISO = 2;
    private static final int PICKER_EV = 3;
    private static final int PICKER_GRAIN = 4;

    private static final int DISP_FULL = 0;
    private static final int DISP_MINIMAL = 1;
    private static final int DISP_CLEAN = 2;
    private static final int DISP_DATA = 3;

    private SurfaceHolder surfaceHolder;
    private DisplayManager displayManager;
    private CameraEx cameraEx;
    private final EvfPreviewController evfController = new EvfPreviewController();
    private final ExecutorService bgExecutor = Executors.newSingleThreadExecutor();
    private final Handler uiHandler = new Handler();

    private List<LutLoader.LutEntry> lutEntries;
    private LutLoader.LoadedLut activeLut;
    private int currentLutIndex = 0;
    private static final String[] OUTPUT_MODE_LABELS = new String[]{"HW16", "HW4"};
    private static final String[] OUTPUT_MODE_NAMES = new String[]{"HW 16MP (RAW+JPG)", "HW 4MP (Fast JPG)"};

    private int grainLevel = 2; // 0=Off, 1=Very Subtle, 2=Subtle, 3=Medium, 4=Strong, 5=Heavy, 6=Extreme
    private int grainSize = 2; // 0=Micro, 1=Fine, 2=Medium, 3=Coarse, 4=Chunky
    private int grainTexture = 1; // 0=Crisp, 1=Organic, 2=Soft
    private int grainColor = 0; // 0=Mono, 1=Subtle, 2=Film, 3=Vivid
    private int halationLevel = 1; // 0=Off, 1=Subtle, 2=Medium, 3=Strong, 4=Heavy, 5=Extreme
    private int halationRadius = 2; // 0=Micro, 1=Tight, 2=Medium, 3=Wide, 4=X-Wide, 5=Huge
    private int halationThresh = 2; // 0=Very Low, 1=Low, 2=Medium, 3=High, 4=Specular
    private int halationAreaLimit = 2; // 0=Off (Always), 1=1/2, 2=1/3, 3=1/5, 4=1/8, 5=1/12, 6=1/20
    private boolean fastUvCache = true;
    private int fxParamIdx = 0;
    private String savedLutTitle = null;
    private boolean evfSimEnabled = true;
    private int outputMode = 0; // 0=HW 16MP, 1=HW 4MP
    private boolean forceAperturePriority = false;
    private boolean fnKeyDown = false;
    private boolean fnLongPressFired = false;

    private static final String CAT_LOVED = "LOVED LOOKS";
    private List<LovedLooksStore.LovedLook> lovedLooks = new ArrayList<LovedLooksStore.LovedLook>();
    private boolean inLovedCategory = false;
    private int lovedCursor = 0;
    private int pendingDeleteLovedIdx = -1;
    private long pendingDeleteExpiresMs = 0L;

    private boolean launchingChild = false;
    private static boolean crashHandlerInstalled = false;

    private static void installCrashHandler() {
        if (crashHandlerInstalled) return;
        crashHandlerInstalled = true;
        final Thread.UncaughtExceptionHandler prev = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler(new Thread.UncaughtExceptionHandler() {
            @Override
            public void uncaughtException(Thread t, Throwable e) {
                try {
                    StringWriter sw = new StringWriter();
                    e.printStackTrace(new PrintWriter(sw));
                    File f = new File(CameraMediaStore.getFilmSimDir(), "LOG.TXT");
                    BufferedWriter w = new BufferedWriter(new FileWriter(f, true));
                    w.write("CRASH[" + t.getName() + "]: " + sw.toString());
                    w.newLine();
                    w.close();
                } catch (Throwable ignored) {}
                if (prev != null) {
                    prev.uncaughtException(t, e);
                }
            }
        });
    }

    private int packFxFlags() {
        return (grainLevel & 7)
                | ((grainSize & 7) << 3)
                | ((grainTexture & 3) << 6)
                | ((grainColor & 3) << 8)
                | ((halationLevel & 7) << 10)
                | ((halationRadius & 7) << 13)
                | ((halationThresh & 7) << 16)
                | ((halationAreaLimit & 7) << 19)
                | (fastUvCache ? (1 << 23) : 0);
    }

    private static int parsePropInt(Properties p, String k, int defVal) {
        String v = p.getProperty(k);
        if (v == null) return defVal;
        try { return Integer.parseInt(v.trim()); } catch (Throwable ignored) { return defVal; }
    }

    private static long parsePropLong(Properties p, String k, long defVal) {
        String v = p.getProperty(k);
        if (v == null) return defVal;
        try { return Long.parseLong(v.trim()); } catch (Throwable ignored) { return defVal; }
    }

    private static boolean parsePropBool(Properties p, String k, boolean defVal) {
        String v = p.getProperty(k);
        if (v == null) return defVal;
        return "true".equalsIgnoreCase(v.trim());
    }

    private Properties loadSdProps() {
        FileInputStream fis = null;
        try {
            File f = new File(CameraMediaStore.getFilmSimDir(), "PREFS.CFG");
            if (!f.exists()) return null;
            Properties p = new Properties();
            fis = new FileInputStream(f);
            p.load(fis);
            return p;
        } catch (Throwable t) {
            logLine("PrefsLoad: sd err=" + t);
            return null;
        } finally {
            if (fis != null) {
                try { fis.close(); } catch (Throwable ignored) {}
            }
        }
    }

    private void loadSavedSettings() {
        String src = "def";
        SharedPreferences sp = null;
        boolean spHasGrain = false;
        long spSavedAt = 0L;
        try {
            sp = getSharedPreferences(PREFS_NAME, MODE_PRIVATE);
            spHasGrain = sp.contains("grain_level");
            spSavedAt = sp.getLong("saved_at", 0L);
        } catch (Throwable t) {
            logLine("PrefsLoad: sp err=" + t);
            sp = null;
        }

        Properties sd = loadSdProps();
        boolean sdHasGrain = (sd != null && sd.getProperty("grain_level") != null);
        long sdSavedAt = (sd != null) ? parsePropLong(sd, "saved_at", 0L) : 0L;

        if (sp != null && spHasGrain && (!sdHasGrain || spSavedAt >= sdSavedAt)) {
            src = "sp";
            savedLutTitle = sp.getString("lut_title", null);
            int savedMode = sp.getInt("output_mode", 0);
            outputMode = (savedMode == 1) ? 1 : 0;
            evfSimEnabled = sp.getBoolean("evf_sim", true);
            forceAperturePriority = sp.getBoolean("force_ap_mode", false);
            displayMode = clampIdx(sp.getInt("display_mode", DISP_FULL), 4);
            fastUvCache = sp.getBoolean("fast_uv_cache", true);

            boolean v2 = sp.getBoolean("fx_v2_migrated", false);
            int gLvl = sp.getInt("grain_level", 2);
            int gSz = sp.getInt("grain_size", 2);
            int gTex = sp.getInt("grain_tex", 1);
            int gCol = sp.getInt("grain_color", 0);
            int hLvl = sp.getInt("halo_level", 1);
            int hRad = sp.getInt("halo_radius", 2);
            int hThr = sp.getInt("halo_thresh", 2);
            int hArea = sp.getInt("halo_area_limit", 2);
            if (!v2) {
                final int[] mapGLvl = new int[]{0, 2, 3, 4};
                final int[] mapGSz = new int[]{1, 2, 3};
                final int[] mapHRad = new int[]{1, 2, 3};
                final int[] mapHThr = new int[]{1, 2, 3};
                gLvl = mapGLvl[clampIdx(gLvl, mapGLvl.length)];
                gSz = mapGSz[clampIdx(gSz, mapGSz.length)];
                hRad = mapHRad[clampIdx(hRad, mapHRad.length)];
                hThr = mapHThr[clampIdx(hThr, mapHThr.length)];
            }
            grainLevel = clampIdx(gLvl, GRAIN_NAMES.length);
            grainSize = clampIdx(gSz, GRAIN_SIZE_NAMES.length);
            grainTexture = clampIdx(gTex, GRAIN_TEX_NAMES.length);
            grainColor = clampIdx(gCol, GRAIN_COLOR_NAMES.length);
            halationLevel = clampIdx(hLvl, HALO_NAMES.length);
            halationRadius = clampIdx(hRad, HALO_RADIUS_NAMES.length);
            halationThresh = clampIdx(hThr, HALO_THRESH_NAMES.length);
            halationAreaLimit = clampIdx(hArea, HALO_AREA_LIMIT_NAMES.length);
        } else if (sdHasGrain) {
            src = "sd";
            savedLutTitle = sd.getProperty("lut_title", null);
            int savedMode = parsePropInt(sd, "output_mode", 0);
            outputMode = (savedMode == 1) ? 1 : 0;
            evfSimEnabled = parsePropBool(sd, "evf_sim", true);
            forceAperturePriority = parsePropBool(sd, "force_ap_mode", false);
            displayMode = clampIdx(parsePropInt(sd, "display_mode", DISP_FULL), 4);
            fastUvCache = parsePropBool(sd, "fast_uv_cache", true);

            grainLevel = clampIdx(parsePropInt(sd, "grain_level", 2), GRAIN_NAMES.length);
            grainSize = clampIdx(parsePropInt(sd, "grain_size", 2), GRAIN_SIZE_NAMES.length);
            grainTexture = clampIdx(parsePropInt(sd, "grain_tex", 1), GRAIN_TEX_NAMES.length);
            grainColor = clampIdx(parsePropInt(sd, "grain_color", 0), GRAIN_COLOR_NAMES.length);
            halationLevel = clampIdx(parsePropInt(sd, "halo_level", 1), HALO_NAMES.length);
            halationRadius = clampIdx(parsePropInt(sd, "halo_radius", 2), HALO_RADIUS_NAMES.length);
            halationThresh = clampIdx(parsePropInt(sd, "halo_thresh", 2), HALO_THRESH_NAMES.length);
            halationAreaLimit = clampIdx(parsePropInt(sd, "halo_area_limit", 2), HALO_AREA_LIMIT_NAMES.length);
        }

        logLine("PrefsLoad: src=" + src + " g=" + grainLevel + " h=" + halationLevel
                + " ha=" + halationAreaLimit + " fast=" + fastUvCache
                + " mode=" + outputMode + " lut=" + savedLutTitle);
    }

    private static final Object PREFS_LOCK = new Object();
    private long settingsSeq = 0L;
    private long lastWrittenSeq = -1L;

    private static final class SettingsSnapshot {
        final String lutTitle;
        final int outputMode;
        final boolean evfSimEnabled;
        final boolean forceAperturePriority;
        final int displayMode;
        final int grainLevel;
        final int grainSize;
        final int grainTexture;
        final int grainColor;
        final int halationLevel;
        final int halationRadius;
        final int halationThresh;
        final int halationAreaLimit;
        final boolean fastUvCache;
        final long seq;
        final long savedAt;

        SettingsSnapshot(
                String lutTitle, int outputMode, boolean evfSimEnabled,
                boolean forceAperturePriority, int displayMode,
                int grainLevel, int grainSize, int grainTexture, int grainColor,
                int halationLevel, int halationRadius, int halationThresh, int halationAreaLimit,
                boolean fastUvCache, long seq, long savedAt) {
            this.lutTitle = lutTitle;
            this.outputMode = outputMode;
            this.evfSimEnabled = evfSimEnabled;
            this.forceAperturePriority = forceAperturePriority;
            this.displayMode = displayMode;
            this.grainLevel = grainLevel;
            this.grainSize = grainSize;
            this.grainTexture = grainTexture;
            this.grainColor = grainColor;
            this.halationLevel = halationLevel;
            this.halationRadius = halationRadius;
            this.halationThresh = halationThresh;
            this.halationAreaLimit = halationAreaLimit;
            this.fastUvCache = fastUvCache;
            this.seq = seq;
            this.savedAt = savedAt;
        }
    }

    private SettingsSnapshot captureSettingsSnapshot() {
        String title = savedLutTitle;
        if (lutEntries != null && !lutEntries.isEmpty() && currentLutIndex >= 0 && currentLutIndex < lutEntries.size()) {
            title = lutEntries.get(currentLutIndex).title;
        }
        return new SettingsSnapshot(
                title, outputMode, evfSimEnabled, forceAperturePriority, displayMode,
                grainLevel, grainSize, grainTexture, grainColor,
                halationLevel, halationRadius, halationThresh, halationAreaLimit,
                fastUvCache, ++settingsSeq, System.currentTimeMillis()
        );
    }

    private void saveSettings() {
        scheduleSaveSettings();
    }

    private final Runnable saveSettingsRunnable = new Runnable() {
        @Override
        public void run() {
            final SettingsSnapshot snap = captureSettingsSnapshot();
            bgExecutor.submit(new Runnable() {
                @Override
                public void run() {
                    writeSettingsSnapshot(snap);
                }
            });
        }
    };

    private void scheduleSaveSettings() {
        uiHandler.removeCallbacks(saveSettingsRunnable);
        uiHandler.postDelayed(saveSettingsRunnable, SAVE_DEBOUNCE_MS);
    }

    private void writeSdProps(SettingsSnapshot snap) {
        FileOutputStream fos = null;
        try {
            File dir = CameraMediaStore.getFilmSimDir();
            File tmp = new File(dir, "PREFS.TMP");
            File dst = new File(dir, "PREFS.CFG");
            Properties p = new Properties();
            if (snap.lutTitle != null) p.setProperty("lut_title", snap.lutTitle);
            p.setProperty("output_mode", Integer.toString(snap.outputMode));
            p.setProperty("evf_sim", Boolean.toString(snap.evfSimEnabled));
            p.setProperty("force_ap_mode", Boolean.toString(snap.forceAperturePriority));
            p.setProperty("display_mode", Integer.toString(snap.displayMode));
            p.setProperty("fx_v2_migrated", "true");
            p.setProperty("grain_level", Integer.toString(snap.grainLevel));
            p.setProperty("grain_size", Integer.toString(snap.grainSize));
            p.setProperty("grain_tex", Integer.toString(snap.grainTexture));
            p.setProperty("grain_color", Integer.toString(snap.grainColor));
            p.setProperty("halo_level", Integer.toString(snap.halationLevel));
            p.setProperty("halo_radius", Integer.toString(snap.halationRadius));
            p.setProperty("halo_thresh", Integer.toString(snap.halationThresh));
            p.setProperty("halo_area_limit", Integer.toString(snap.halationAreaLimit));
            p.setProperty("fast_uv_cache", Boolean.toString(snap.fastUvCache));
            p.setProperty("saved_at", Long.toString(snap.savedAt));
            fos = new FileOutputStream(tmp);
            p.store(fos, "Zrno6 settings");
            fos.close();
            fos = null;
            if (dst.exists()) dst.delete();
            tmp.renameTo(dst);
        } catch (Throwable t) {
            logLine("PrefsSave: sd err=" + t);
        } finally {
            if (fos != null) {
                try { fos.close(); } catch (Throwable ignored) {}
            }
        }
    }

    private void writeSettingsSnapshot(SettingsSnapshot snap) {
        synchronized (PREFS_LOCK) {
            if (snap.seq < lastWrittenSeq) return;
            lastWrittenSeq = snap.seq;
            try {
                SharedPreferences.Editor ed = getSharedPreferences(PREFS_NAME, MODE_PRIVATE).edit();
                if (snap.lutTitle != null) {
                    ed.putString("lut_title", snap.lutTitle);
                }
                ed.putInt("output_mode", snap.outputMode);
                ed.putBoolean("evf_sim", snap.evfSimEnabled);
                ed.putBoolean("force_ap_mode", snap.forceAperturePriority);
                ed.putInt("display_mode", snap.displayMode);
                ed.putBoolean("fx_v2_migrated", true);
                ed.putInt("grain_level", snap.grainLevel);
                ed.putInt("grain_size", snap.grainSize);
                ed.putInt("grain_tex", snap.grainTexture);
                ed.putInt("grain_color", snap.grainColor);
                ed.putInt("halo_level", snap.halationLevel);
                ed.putInt("halo_radius", snap.halationRadius);
                ed.putInt("halo_thresh", snap.halationThresh);
                ed.putInt("halo_area_limit", snap.halationAreaLimit);
                ed.putBoolean("fast_uv_cache", snap.fastUvCache);
                ed.putLong("saved_at", snap.savedAt);
                boolean ok = ed.commit();
                if (!ok) {
                    logLine("PrefsSave: sp commit=false");
                }
            } catch (Throwable t) {
                logLine("PrefsSave: sp err=" + t);
            }
            writeSdProps(snap);
        }
    }

    private static int clampIdx(int v, int len) {
        if (v < 0) return 0;
        if (v >= len) return len - 1;
        return v;
    }

    private int findLutIndexByTitle(String title) {
        if (title == null || lutEntries == null) return -1;
        String mapped = title;
        if ("Classic Chrome".equals(title)) mapped = "Fuji Classic Chrome";
        else if ("Classic Neg".equals(title)) mapped = "Fuji Classic Neg";
        else if ("Fuji Provia 100F".equals(title)) mapped = "Fuji Provia (Std)";
        else if ("Velvia 50".equals(title)) mapped = "Fuji Velvia (Vivid)";
        else if ("Aerochrome IR".equals(title)) mapped = "Kodak Aerochrome IR";
        else if ("Technicolor (Snapseed)".equals(title) || "Technicolor 2-Strip".equals(title)) mapped = "Technicolor 3-Strip";
        else if ("Acros B&W".equals(title)) mapped = "Fuji Acros 100";
        else if ("Kodak Tri-X Push".equals(title)) mapped = "Kodak Tri-X 400";
        else if ("Infrared B&W R72".equals(title)) mapped = "Kodak HIE Infrared";
        for (int i = 0; i < lutEntries.size(); i++) {
            if (mapped.equals(lutEntries.get(i).title) || title.equals(lutEntries.get(i).title)) return i;
        }
        return -1;
    }

    private static int hwTargetMp(int mode) {
        return (mode == 1) ? 4 : 16;
    }
    private final HwCapturePipeline hwPipeline = new HwCapturePipeline();
    private int displayMode = DISP_FULL;
    private int activePicker = PICKER_NONE;

    private String currentModeLabel = "A";
    private int lastAppliedDialStatus = -1;
    private String curShutterStr = "--";
    private String curApertureStr = "F--";
    private int[] isoOptions = CameraControls.DEFAULT_ISO_OPTIONS;
    private int curIsoIdx = 0;
    private int curIsoDisplay = 0;
    private int curEvIndex = 0;
    private float curEvStep = 0.3333f;
    private boolean hasLens = false;
    private boolean hasAfSupport = false;
    private boolean hasFlash = false;
    private boolean flashCharging = false;
    private int curFocusMode = CameraControls.FOCUS_MF;
    private String origFocusMode = null;
    private String origAutoFocusMode = null;
    private volatile LutLoader.LutEntry activeLutEntry = null;

    private volatile boolean takingPicture = false;
    private volatile boolean awaitingRawDevelop = false;

    private LinearLayout rightSidebar;
    private LinearLayout lcdBottomBox;
    private TextView lcdLutTitleText;
    private TextView sideFlashText;
    private TextView sideFxText;
    private TextView sideOutText;
    private TextView sideLutIdxText;
    private LinearLayout evfTopBar;
    private LinearLayout evfBottomBar;
    private TextView evfLutTitleText;
    private TextView evfFlashText;
    private TextView evfMetaText;
    private TextView evfModeText;
    private TextView evfShutterText;
    private TextView evfApertureText;
    private TextView evfIsoText;
    private TextView evfEvText;
    private TextView evfFocusText;
    private TextView evfBatteryText;
    private LinearLayout lutMenuBox;
    private TextView lutMenuCatText;
    private final TextView[] lutMenuRows = new TextView[5];
    private TextView lutInfoTitleText;
    private TextView lutInfoDescText;
    private LinearLayout fxMenuBox;
    private TextView fxMenuTitleText;
    private final LinearLayout[] fxMenuRows = new LinearLayout[FX_MENU_ROWS];
    private final TextView[] fxRowNames = new TextView[FX_MENU_ROWS];
    private final TextView[] fxRowVals = new TextView[FX_MENU_ROWS];
    private TextView fxInfoTitleText;
    private TextView fxDescText;
    private LinearLayout dataDashboard;
    private LinearLayout dataIsoBox;
    private LinearLayout dataEvBox;
    private TextView dataFlashText;
    private TextView dataBatteryText;
    private TextView dataLutTitleText;
    private TextView dataLutMetaText;
    private TextView dataModeText;
    private TextView dataShutterText;
    private TextView dataApertureText;
    private TextView dataIsoText;
    private TextView dataEvText;
    private TextView dataFocusText;
    private TextView dataGrainText;
    private TextView dataHaloText;
    private TextView dataSystemText;
    private TextView dataStatusText;
    private TextView statusText;
    private ReticleOverlayView afReticle;
    private TextView modeBadgeText;
    private TextView shutterText;
    private TextView apertureText;
    private TextView isoText;
    private TextView evText;
    private TextView focusText;
    private TextView legendText;
    private TextView batteryText;
    private BatteryMonitor batteryMonitor;

    private boolean isEvfActive = false;
    private int lastReticleX = -1;
    private int lastReticleY = -1;
    private final List<String> cachedCategories = new ArrayList<String>();
    private final Map<String, List<Integer>> cachedCategoryIndices = new HashMap<String, List<Integer>>();
    private final AtomicInteger lutLoadGen = new AtomicInteger(0);
    private Runnable pendingLutLoadRunnable = null;

    private final Runnable applyPreviewRunnable = new Runnable() {
        @Override
        public void run() {
            if (cameraEx != null && !awaitingRawDevelop) {
                if (evfSimEnabled && activeLut != null) {
                    evfController.applyPreview(cameraEx, activeLut.preview);
                } else {
                    evfController.applyNeutralBaseline(cameraEx);
                }
            }
        }
    };

    private final Runnable hidePickerRunnable = new Runnable() {
        @Override
        public void run() {
            closePicker();
        }
    };

    private final Runnable clearStatusRunnable = new Runnable() {
        @Override
        public void run() {
            if (!takingPicture) {
                setStatusMessage("Ready");
            }
        }
    };

    private final Runnable fnLongPressRunnable = new Runnable() {
        @Override
        public void run() {
            if (fnKeyDown) {
                fnLongPressFired = true;
                toggleForceAperturePriority();
            }
        }
    };

    private final Runnable shutterWatchdogRunnable = new Runnable() {
        @Override
        public void run() {
            if (takingPicture) {
                takingPicture = false;
                awaitingRawDevelop = false;
                if (cameraEx != null) {
                    try { cameraEx.cancelTakePicture(); } catch (Throwable ignored) {}
                }
                schedulePreviewApply();
                setStatusMessage("Shutter timeout - ready");
            }
        }
    };

    private final CameraEx.ShutterListener shutterListener = new CameraEx.ShutterListener() {
        @Override
        public void onShutter(final int status, final CameraEx cam) {
            uiHandler.removeCallbacks(shutterWatchdogRunnable);
            final boolean hwReady = hwPipeline.isReady();
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    try { cam.cancelTakePicture(); } catch (Throwable ignored) {}
                    if (status != CameraEx.ShutterListener.STATUS_OK) {
                        takingPicture = false;
                        awaitingRawDevelop = false;
                        setStatusMessage("Shutter canceled (" + status + ")");
                        schedulePreviewApply();
                    } else if (!hwReady) {
                        takingPicture = false;
                        awaitingRawDevelop = false;
                        setStatusMessage("HW pipeline not ready");
                        schedulePreviewApply();
                    }
                }
            });
        }
    };

    private void setStatusMessage(String msg) {
        if (statusText != null) statusText.setText(msg);
        if (dataStatusText != null) dataStatusText.setText(msg);
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        installCrashHandler();
        setContentView(R.layout.activity_main);

        rightSidebar = (LinearLayout) findViewById(R.id.rightSidebar);
        lcdBottomBox = (LinearLayout) findViewById(R.id.lcdBottomBox);
        lcdLutTitleText = (TextView) findViewById(R.id.lcdLutTitleText);
        sideFlashText = (TextView) findViewById(R.id.sideFlashText);
        sideFxText = (TextView) findViewById(R.id.sideFxText);
        sideOutText = (TextView) findViewById(R.id.sideOutText);
        sideLutIdxText = (TextView) findViewById(R.id.sideLutIdxText);
        evfTopBar = (LinearLayout) findViewById(R.id.evfTopBar);
        evfBottomBar = (LinearLayout) findViewById(R.id.evfBottomBar);
        evfLutTitleText = (TextView) findViewById(R.id.evfLutTitleText);
        evfFlashText = (TextView) findViewById(R.id.evfFlashText);
        evfMetaText = (TextView) findViewById(R.id.evfMetaText);
        evfModeText = (TextView) findViewById(R.id.evfModeText);
        evfShutterText = (TextView) findViewById(R.id.evfShutterText);
        evfApertureText = (TextView) findViewById(R.id.evfApertureText);
        evfIsoText = (TextView) findViewById(R.id.evfIsoText);
        evfEvText = (TextView) findViewById(R.id.evfEvText);
        evfFocusText = (TextView) findViewById(R.id.evfFocusText);
        evfBatteryText = (TextView) findViewById(R.id.evfBatteryText);
        lutMenuBox = (LinearLayout) findViewById(R.id.lutMenuBox);
        lutMenuCatText = (TextView) findViewById(R.id.lutMenuCatText);
        lutMenuRows[0] = (TextView) findViewById(R.id.lutMenuRow0);
        lutMenuRows[1] = (TextView) findViewById(R.id.lutMenuRow1);
        lutMenuRows[2] = (TextView) findViewById(R.id.lutMenuRow2);
        lutMenuRows[3] = (TextView) findViewById(R.id.lutMenuRow3);
        lutMenuRows[4] = (TextView) findViewById(R.id.lutMenuRow4);
        lutInfoTitleText = (TextView) findViewById(R.id.lutInfoTitleText);
        lutInfoDescText = (TextView) findViewById(R.id.lutInfoDescText);
        fxMenuBox = (LinearLayout) findViewById(R.id.fxMenuBox);
        fxMenuTitleText = (TextView) findViewById(R.id.fxMenuTitleText);
        final int[] fxRowIds = new int[]{
                R.id.fxMenuRow0, R.id.fxMenuRow1, R.id.fxMenuRow2, R.id.fxMenuRow3, R.id.fxMenuRow4
        };
        final int[] fxNameIds = new int[]{
                R.id.fxRowName0, R.id.fxRowName1, R.id.fxRowName2, R.id.fxRowName3, R.id.fxRowName4
        };
        final int[] fxValIds = new int[]{
                R.id.fxRowVal0, R.id.fxRowVal1, R.id.fxRowVal2, R.id.fxRowVal3, R.id.fxRowVal4
        };
        for (int i = 0; i < FX_MENU_ROWS; i++) {
            fxMenuRows[i] = (LinearLayout) findViewById(fxRowIds[i]);
            fxRowNames[i] = (TextView) findViewById(fxNameIds[i]);
            fxRowVals[i] = (TextView) findViewById(fxValIds[i]);
        }
        fxInfoTitleText = (TextView) findViewById(R.id.fxInfoTitleText);
        fxDescText = (TextView) findViewById(R.id.fxDescText);
        dataDashboard = (LinearLayout) findViewById(R.id.dataDashboard);
        dataIsoBox = (LinearLayout) findViewById(R.id.dataIsoBox);
        dataEvBox = (LinearLayout) findViewById(R.id.dataEvBox);
        dataFlashText = (TextView) findViewById(R.id.dataFlashText);
        dataBatteryText = (TextView) findViewById(R.id.dataBatteryText);
        dataLutTitleText = (TextView) findViewById(R.id.dataLutTitleText);
        dataLutMetaText = (TextView) findViewById(R.id.dataLutMetaText);
        dataModeText = (TextView) findViewById(R.id.dataModeText);
        dataShutterText = (TextView) findViewById(R.id.dataShutterText);
        dataApertureText = (TextView) findViewById(R.id.dataApertureText);
        dataIsoText = (TextView) findViewById(R.id.dataIsoText);
        dataEvText = (TextView) findViewById(R.id.dataEvText);
        dataFocusText = (TextView) findViewById(R.id.dataFocusText);
        dataGrainText = (TextView) findViewById(R.id.dataGrainText);
        dataHaloText = (TextView) findViewById(R.id.dataHaloText);
        dataSystemText = (TextView) findViewById(R.id.dataSystemText);
        dataStatusText = (TextView) findViewById(R.id.dataStatusText);
        statusText = (TextView) findViewById(R.id.statusText);
        afReticle = (ReticleOverlayView) findViewById(R.id.afReticle);
        modeBadgeText = (TextView) findViewById(R.id.modeBadgeText);
        shutterText = (TextView) findViewById(R.id.shutterText);
        apertureText = (TextView) findViewById(R.id.apertureText);
        isoText = (TextView) findViewById(R.id.isoText);
        evText = (TextView) findViewById(R.id.evText);
        focusText = (TextView) findViewById(R.id.focusText);
        legendText = (TextView) findViewById(R.id.legendText);
        batteryText = (TextView) findViewById(R.id.batteryText);

        batteryMonitor = new BatteryMonitor(this, new BatteryMonitor.Listener() {
            @Override
            public void onBatteryChanged(int percent, boolean charging) {
                if (batteryText == null) return;
                String txt = BatteryMonitor.formatText(percent, charging);
                if (txt.length() > 0) {
                    int col = BatteryMonitor.colorFor(percent, charging);
                    batteryText.setText(txt);
                    batteryText.setTextColor(col);
                    batteryText.setVisibility(View.VISIBLE);
                    if (evfBatteryText != null) {
                        evfBatteryText.setText(txt);
                        evfBatteryText.setTextColor(col);
                    }
                    if (dataBatteryText != null) {
                        dataBatteryText.setText(txt);
                        dataBatteryText.setTextColor(col);
                    }
                } else {
                    batteryText.setVisibility(View.GONE);
                    if (evfBatteryText != null) evfBatteryText.setText("");
                    if (dataBatteryText != null) dataBatteryText.setText("");
                }
            }
        });

        SurfaceView surfaceView = (SurfaceView) findViewById(R.id.surfaceView);
        surfaceHolder = surfaceView.getHolder();
        surfaceHolder.setType(SurfaceHolder.SURFACE_TYPE_PUSH_BUFFERS);

        lutEntries = LutLoader.discoverBundledLuts();
        rebuildCategoryCache();
        loadSavedSettings();
        int matchedIdx = findLutIndexByTitle(savedLutTitle);
        if (matchedIdx >= 0) {
            currentLutIndex = matchedIdx;
        }
        updateHud("Ready");

        bgExecutor.submit(new Runnable() {
            @Override
            public void run() {
                final List<LutLoader.LutEntry> sdLuts = LutLoader.discoverSdLuts();
                final List<LovedLooksStore.LovedLook> loadedLoved = LovedLooksStore.load();
                try {
                    final int bundledMatch = currentLutIndex;
                    LutLoader.LoadedLut loaded = LutLoader.load(MainActivity.this, lutEntries.get(bundledMatch));
                    int finalIdx = bundledMatch;
                    if (savedLutTitle != null && !sdLuts.isEmpty()) {
                        for (int i = 0; i < sdLuts.size(); i++) {
                            if (savedLutTitle.equals(sdLuts.get(i).title)) {
                                loaded = LutLoader.load(MainActivity.this, sdLuts.get(i));
                                finalIdx = lutEntries.size() + i;
                                break;
                            }
                        }
                    }
                    final LutLoader.LoadedLut initial = loaded;
                    final int resolvedIdx = finalIdx;
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            if (loadedLoved != null) {
                                lovedLooks = loadedLoved;
                            }
                            if (!sdLuts.isEmpty()) {
                                lutEntries.addAll(sdLuts);
                                rebuildCategoryCache();
                            }
                            currentLutIndex = resolvedIdx;
                            activeLut = initial;
                            activeLutEntry = (lutEntries != null && resolvedIdx >= 0 && resolvedIdx < lutEntries.size())
                                    ? lutEntries.get(resolvedIdx) : null;
                            schedulePreviewApply();
                            updateHud("Ready");
                        }
                    });
                } catch (Throwable ignored) {}
            }
        });
    }

    @Override
    protected void onResume() {
        super.onResume();
        launchingChild = false;
        displayManager = DisplayManager.create(this);
        displayManager.addListener(this);
        displayManager.setColorDepth(DisplayManager.ColorDepth.LOW);
        try {
            isEvfActive = (displayManager.getActiveDisplay() == DisplayManager.Display.FINDER);
        } catch (Throwable ignored) {
            isEvfActive = false;
        }
        notifyAppInfo();

        try {
            cameraEx = CameraEx.open(0, null);
            evfController.captureDefaults(cameraEx);
            setupCameraListeners();

            int dialStatus = forceAperturePriority
                    ? ScalarInput.ISV_KEY_MODE_AEA
                    : CameraControls.readValidModeDialStatus();
            CameraControls.SessionState st = CameraControls.initSession(cameraEx, dialStatus);
            lastAppliedDialStatus = dialStatus;
            currentModeLabel = forceAperturePriority ? "A*" : st.initialModeLabel;
            hasLens = st.hasLens;
            hasAfSupport = st.hasAfSupport;
            curFocusMode = st.focusModeIdx;
            origFocusMode = st.origFocusMode;
            origAutoFocusMode = st.origAutoFocusMode;
            hasFlash = st.flashActive;
            flashCharging = false;
            logLine("FlashInit: active=" + hasFlash);
            curEvIndex = st.evIndex;
            curEvStep = st.evStep;
            curIsoDisplay = st.isoValue;
            isoOptions = st.supportedIsos;
            syncIsoIndex(curIsoDisplay);
            if (!hasLens) curApertureStr = "F--";
        } catch (Throwable t) {
            getWindow().setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            setStatusMessage("CameraEx.open error: " + t.getMessage());
            logLine("CameraEx.open error: " + t);
            return;
        }
        surfaceHolder.addCallback(this);
        if (batteryMonitor != null) batteryMonitor.start();
        applyDisplayMode();
        updateReticleVisibility();
        positionAfReticle();
        updateHud("Ready");
    }

    private boolean openHwPipeline(final int targetMp) {
        return hwPipeline.open(this, cameraEx, targetMp, new HwCapturePipeline.Callback() {
            @Override
            public LutLoader.LoadedLut getActiveLut() {
                return activeLut;
            }

            @Override
            public String getActiveLutTitle() {
                return (activeLutEntry != null) ? activeLutEntry.title : null;
            }

            @Override
            public int getFxFlags() {
                return packFxFlags();
            }

            @Override
            public void onHwRawDeveloped() {
                awaitingRawDevelop = false;
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        if (cameraEx != null && !awaitingRawDevelop && evfSimEnabled && activeLut != null) {
                            evfController.applyPreview(cameraEx, activeLut.preview);
                        }
                    }
                });
            }

            @Override
            public void onHwStatus(final String hudMsg, final String logMsg) {
                if (logMsg != null) logLine(logMsg);
                uiHandler.removeCallbacks(shutterWatchdogRunnable);
                if (hudMsg != null) {
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            setStatusMessage(hudMsg);
                        }
                    });
                }
            }

            @Override
            public void onHwFinished(final boolean ok, final String hudMsg, final String logMsg) {
                if (logMsg != null) logLine(logMsg);
                uiHandler.removeCallbacks(shutterWatchdogRunnable);
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        takingPicture = false;
                        awaitingRawDevelop = false;
                        schedulePreviewApply();
                        showInlineStatus(hudMsg, ok && displayMode == DISP_CLEAN);
                    }
                });
            }
        });
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (batteryMonitor != null) batteryMonitor.stop();
        uiHandler.removeCallbacks(saveSettingsRunnable);
        writeSettingsSnapshot(captureSettingsSnapshot());
        uiHandler.removeCallbacks(applyPreviewRunnable);
        uiHandler.removeCallbacks(clearStatusRunnable);
        if (pendingLutLoadRunnable != null) {
            uiHandler.removeCallbacks(pendingLutLoadRunnable);
            pendingLutLoadRunnable = null;
        }
        uiHandler.removeCallbacks(modeDialDebounceRunnable);
        uiHandler.removeCallbacks(fnLongPressRunnable);
        uiHandler.removeCallbacks(hidePickerRunnable);
        uiHandler.removeCallbacks(clearStatusRunnable);
        uiHandler.removeCallbacks(shutterWatchdogRunnable);
        fnKeyDown = false;
        fnLongPressFired = false;
        takingPicture = false;
        awaitingRawDevelop = false;
        hwPipeline.release();
        if (cameraEx != null) {
            CameraControls.restoreSession(cameraEx, origFocusMode, origAutoFocusMode);
            evfController.restoreOriginal(cameraEx);
            try { cameraEx.release(); } catch (Throwable ignored) {}
            cameraEx = null;
        }
        surfaceHolder.removeCallback(this);
        if (displayManager != null) {
            displayManager.release();
            displayManager = null;
        }
    }

    @Override
    protected void onStop() {
        super.onStop();
        NativeLut.releaseCache();
    }

    @Override
    public void onLowMemory() {
        super.onLowMemory();
        NativeLut.releaseCache();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        NativeLut.releaseCache();
        hwPipeline.shutdown();
        bgExecutor.shutdown();
    }

    private void setupCameraListeners() {
        cameraEx.setShutterListener(shutterListener);
        cameraEx.setApertureChangeListener(new CameraEx.ApertureChangeListener() {
            @Override
            public void onApertureChange(final CameraEx.ApertureInfo info, CameraEx cam) {
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        curApertureStr = (info != null) ? CameraControls.formatAperture(info.currentAperture) : "F--";
                        updateExposureBar();
                    }
                });
            }
        });
        cameraEx.setShutterSpeedChangeListener(new CameraEx.ShutterSpeedChangeListener() {
            @Override
            public void onShutterSpeedChange(final CameraEx.ShutterSpeedInfo info, CameraEx cam) {
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        curShutterStr = (info != null)
                                ? CameraControls.formatShutterSpeed(info.currentShutterSpeed_n, info.currentShutterSpeed_d)
                                : "--";
                        updateExposureBar();
                    }
                });
            }
        });
        cameraEx.setAutoISOSensitivityListener(new CameraEx.AutoISOSensitivityListener() {
            @Override
            public void onChanged(final int iso, CameraEx cam) {
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        curIsoDisplay = iso;
                        updateExposureBar();
                    }
                });
            }
        });
        cameraEx.setAutoFocusDoneListener(new CameraEx.AutoFocusDoneListener() {
            @Override
            public void onDone(final int status, int[] areas, CameraEx cam) {
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        if (status == CameraEx.AutoFocusDoneListener.STATUS_LOCK) {
                            afReticle.setReticleColor(COL_AF_LOCK);
                        } else if (status == CameraEx.AutoFocusDoneListener.STATUS_LOCK_WARN) {
                            afReticle.setReticleColor(COL_AF_WARN);
                        } else {
                            afReticle.setReticleColor(COL_RETICLE);
                        }
                    }
                });
            }
        });
        try {
            cameraEx.setEquipmentCallback(new CameraEx.EquipmentCallback() {
                @Override
                public void onEquipmentChange(final int deviceType, final int status, CameraEx cam) {
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            if (deviceType == CameraEx.EquipmentCallback.DEVICE_TYPE_LENS) {
                                refreshLensState();
                            } else if (deviceType == CameraEx.EquipmentCallback.DEVICE_TYPE_INTERNAL_FLASH) {
                                if (status == CameraEx.EquipmentCallback.DEVICE_UNAVAILABLE) {
                                    hasFlash = false;
                                    flashCharging = false;
                                    updateExposureBar();
                                } else {
                                    refreshFlashState();
                                }
                            }
                        }
                    });
                }
            });
        } catch (Throwable ignored) {}
        try {
            cameraEx.setFlashChargingStateListener(new CameraEx.FlashChargingStateListener() {
                @Override
                public void onChanged(final int state, CameraEx cam) {
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            flashCharging = (state == CameraEx.FlashChargingStateListener.CHARGE_ING);
                            updateExposureBar();
                        }
                    });
                }
            });
        } catch (Throwable ignored) {}
    }

    private void refreshFlashState() {
        hasFlash = CameraControls.queryInternalFlashActive(cameraEx);
        if (!hasFlash) flashCharging = false;
        updateExposureBar();
    }

    private final Runnable modeDialDebounceRunnable = new Runnable() {
        @Override
        public void run() {
            syncFromModeDial();
        }
    };

    private void scheduleModeDialSync() {
        if (forceAperturePriority) return;
        uiHandler.removeCallbacks(modeDialDebounceRunnable);
        uiHandler.postDelayed(modeDialDebounceRunnable, MODE_DIAL_DEBOUNCE_MS);
    }

    private void syncFromModeDial() {
        if (forceAperturePriority) return;
        try {
            int dialStatus = CameraControls.readValidModeDialStatus();
            if (dialStatus < 0 || dialStatus == lastAppliedDialStatus) {
                return;
            }
            lastAppliedDialStatus = dialStatus;
            currentModeLabel = CameraControls.modeLabelFromScan(dialStatus);
            CameraControls.applyModeDial(cameraEx, dialStatus);
            updateExposureBar();
            logLine("ModeDial: " + currentModeLabel + " (" + dialStatus + ")");
        } catch (Throwable ignored) {}
    }

    private void toggleForceAperturePriority() {
        forceAperturePriority = !forceAperturePriority;
        saveSettings();
        if (forceAperturePriority) {
            uiHandler.removeCallbacks(modeDialDebounceRunnable);
            CameraControls.forceAperturePriority(cameraEx);
            currentModeLabel = "A*";
            updateExposureBar();
            logLine("ModeLock: Force Aperture Priority (A*)");
            showInlineStatus("Mode Lock: Force A-Priority (A*)", true);
        } else {
            lastAppliedDialStatus = -1;
            syncFromModeDial();
            if (lastAppliedDialStatus < 0) {
                currentModeLabel = "A";
            }
            updateExposureBar();
            logLine("ModeLock: Unlocked (Dial Active)");
            showInlineStatus("Mode Lock: Off (Dial Active)", true);
        }
    }

    private void refreshLensState() {
        hasLens = CameraControls.hasElectronicLens(cameraEx);
        if (hasLens) {
            curFocusMode = CameraControls.applyFocusMode(cameraEx, CameraControls.FOCUS_AF_S);
            hasAfSupport = (curFocusMode != CameraControls.FOCUS_MF);
        } else {
            hasAfSupport = false;
            curFocusMode = CameraControls.FOCUS_MF;
            curApertureStr = "F--";
        }
        updateReticleVisibility();
        updateExposureBar();
    }

    private void updateReticleVisibility() {
        boolean hiddenByMode = (displayMode == DISP_CLEAN) || (displayMode == DISP_DATA && !isEvfActive);
        boolean menuOpen = (activePicker == PICKER_LUT || activePicker == PICKER_GRAIN);
        boolean show = hasLens && hasAfSupport && (curFocusMode != CameraControls.FOCUS_MF) && !hiddenByMode && !menuOpen;
        afReticle.setReticleShown(show);
    }

    @Override
    public void surfaceCreated(SurfaceHolder holder) {
        if (cameraEx == null) return;
        try {
            Camera normal = cameraEx.getNormalCamera();
            normal.setPreviewDisplay(holder);
            normal.startPreview();
            getWindow().setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));

            boolean ok = openHwPipeline(hwTargetMp(outputMode));
            logLine("HW pipeline init: " + hwPipeline.getInitInfo());
            updateHud(ok ? "Ready" : ("HW err: " + hwPipeline.getInitInfo()));
            schedulePreviewApply();
            positionAfReticle();
            uiHandler.postDelayed(new Runnable() {
                @Override
                public void run() {
                    positionAfReticle();
                }
            }, 300L);
        } catch (IOException e) {
            statusText.setText("Preview error: " + e.getMessage());
        }
    }

    @Override
    public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) {}

    @Override
    public void surfaceDestroyed(SurfaceHolder holder) {}

    @Override
    public void displayChanged(final DisplayManager.Display display) {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                isEvfActive = (display == DisplayManager.Display.FINDER);
                applyDisplayMode();
            }
        });
        uiHandler.postDelayed(new Runnable() {
            @Override
            public void run() {
                positionAfReticle();
            }
        }, 80L);
    }

    private boolean videoRectLogged = false;

    private void positionAfReticle() {
        if (afReticle == null) return;
        int fbW = 640;
        int fbH = 480;
        float activeAspect = 16.0f / 9.0f;
        try {
            if (displayManager != null) {
                DisplayManager.DisplayInfo fb = displayManager.getFrameBufferInfo();
                if (fb != null && fb.width > 0 && fb.height > 0) {
                    fbW = fb.width;
                    fbH = fb.height;
                }
                DisplayManager.DisplayInfo act = displayManager.getActiveDisplayInfo();
                if (act != null && act.aspectRatio > 0f) {
                    activeAspect = act.aspectRatio;
                }
            }
        } catch (Throwable ignored) {}

        int cx = fbW / 2;
        int cy = fbH / 2;
        String rectDesc = "null";

        com.sony.scalar.hardware.avio.DisplayManager sonyDm = null;
        try {
            sonyDm = new com.sony.scalar.hardware.avio.DisplayManager();
            com.sony.scalar.hardware.avio.DisplayManager.VideoRect rect = sonyDm.getDisplayedVideoRect();
            if (rect != null && rect.pxRight > rect.pxLeft && rect.pxBottom > rect.pxTop) {
                rectDesc = rect.pxLeft + "," + rect.pxTop + ".." + rect.pxRight + "," + rect.pxBottom;
                if (activeAspect > 1.55f && rect.pxLeft == 0 && rect.pxRight >= fbW - 4) {
                    int liveW = Math.round(fbW * (1.5f / activeAspect));
                    cx = liveW / 2;
                    cy = fbH / 2;
                } else {
                    cx = (rect.pxLeft + rect.pxRight) / 2;
                    cy = (rect.pxTop + rect.pxBottom) / 2;
                }
            } else if (activeAspect > 1.55f) {
                cx = Math.round(fbW * (1.5f / activeAspect) * 0.5f);
                cy = fbH / 2;
            }
        } catch (Throwable ignored) {
            if (activeAspect > 1.55f) {
                cx = Math.round(fbW * (1.5f / activeAspect) * 0.5f);
                cy = fbH / 2;
            }
        } finally {
            if (sonyDm != null) {
                try { sonyDm.finish(); } catch (Throwable ignored) {}
            }
        }

        if (cx != lastReticleX || cy != lastReticleY) {
            lastReticleX = cx;
            lastReticleY = cy;
            afReticle.setCenter(cx, cy);
        }

        if (!videoRectLogged) {
            videoRectLogged = true;
            logLine("VideoRect=" + rectDesc + " fb=" + fbW + "x" + fbH
                    + " actAsp=" + String.format(Locale.US, "%.3f", activeAspect)
                    + " center=" + cx + "," + cy);
        }
    }

    private void schedulePreviewApply() {
        uiHandler.removeCallbacks(applyPreviewRunnable);
        uiHandler.removeCallbacks(clearStatusRunnable);
        uiHandler.postDelayed(applyPreviewRunnable, PREVIEW_DEBOUNCE_MS);
    }

    private void loadSelectedLut(final boolean applyEvf) {
        if (lutEntries == null || lutEntries.isEmpty()) {
            activeLut = null;
            activeLutEntry = null;
            updateHud("No LUTs found");
            return;
        }
        final int idx = currentLutIndex;
        final LutLoader.LutEntry entry = lutEntries.get(idx);
        final int gen = lutLoadGen.incrementAndGet();
        if (pendingLutLoadRunnable != null) {
            uiHandler.removeCallbacks(pendingLutLoadRunnable);
            pendingLutLoadRunnable = null;
        }

        LutLoader.LoadedLut cached = LutLoader.getCached(entry);
        if (cached != null) {
            activeLut = cached;
            activeLutEntry = entry;
            if (applyEvf) schedulePreviewApply();
            updateHud(null);
            return;
        }

        // Update title & metadata immediately; load .BLT/.CUBE asynchronously after debounce
        updateHud(null);
        pendingLutLoadRunnable = new Runnable() {
            @Override
            public void run() {
                if (lutLoadGen.get() != gen) return;
                bgExecutor.submit(new Runnable() {
                    @Override
                    public void run() {
                        if (lutLoadGen.get() != gen) return;
                        try {
                            final LutLoader.LoadedLut loaded = LutLoader.load(MainActivity.this, entry);
                            runOnUiThread(new Runnable() {
                                @Override
                                public void run() {
                                    if (lutLoadGen.get() != gen) return;
                                    activeLut = loaded;
                                    activeLutEntry = entry;
                                    if (applyEvf) schedulePreviewApply();
                                    updateHud(null);
                                }
                            });
                        } catch (final Throwable t) {
                            runOnUiThread(new Runnable() {
                                @Override
                                public void run() {
                                    if (lutLoadGen.get() == gen) {
                                        setStatusMessage("LUT err: " + t.getMessage());
                                    }
                                }
                            });
                        }
                    }
                });
            }
        };
        uiHandler.postDelayed(pendingLutLoadRunnable, LUT_LOAD_DEBOUNCE_MS);
    }

    private void rebuildCategoryCache() {
        cachedCategories.clear();
        cachedCategoryIndices.clear();
        cachedCategories.add(CAT_LOVED);
        cachedCategoryIndices.put(CAT_LOVED, new ArrayList<Integer>());
        if (lutEntries == null) return;
        for (int i = 0; i < lutEntries.size(); i++) {
            String cat = lutEntries.get(i).category;
            if (cat == null) continue;
            List<Integer> list = cachedCategoryIndices.get(cat);
            if (list == null) {
                list = new ArrayList<Integer>();
                cachedCategoryIndices.put(cat, list);
                cachedCategories.add(cat);
            }
            list.add(i);
        }
    }

    private List<String> getCategories() {
        return cachedCategories;
    }

    private List<Integer> getCategoryIndices(String cat) {
        if (cat == null) return new ArrayList<Integer>();
        List<Integer> list = cachedCategoryIndices.get(cat);
        return (list != null) ? list : new ArrayList<Integer>();
    }

    private void stepLutCategory(int delta) {
        List<String> cats = getCategories();
        if (cats.isEmpty()) return;
        String curCat = inLovedCategory ? CAT_LOVED
                : ((lutEntries != null && currentLutIndex >= 0 && currentLutIndex < lutEntries.size())
                ? lutEntries.get(currentLutIndex).category : cats.get(0));
        int cIdx = cats.indexOf(curCat);
        if (cIdx < 0) cIdx = 0;
        cIdx = (cIdx + delta + cats.size()) % cats.size();
        String nextCat = cats.get(cIdx);
        pendingDeleteLovedIdx = -1;
        if (CAT_LOVED.equals(nextCat)) {
            inLovedCategory = true;
            lovedCursor = lovedLooks.isEmpty() ? 0 : 1;
        } else {
            inLovedCategory = false;
            List<Integer> items = getCategoryIndices(nextCat);
            if (!items.isEmpty()) {
                currentLutIndex = items.get(0);
                loadSelectedLut(true);
                saveSettings();
            }
            uiHandler.removeCallbacks(clearStatusRunnable);
            setStatusMessage("Ready");
        }
        showPicker(PICKER_LUT);
    }

    private void stepLutInCategory(int delta) {
        if (inLovedCategory) {
            int n = lovedLooks.size() + 1;
            lovedCursor = (lovedCursor + delta + n) % n;
            pendingDeleteLovedIdx = -1;
            showPicker(PICKER_LUT);
            return;
        }
        if (lutEntries == null || lutEntries.isEmpty()) return;
        String curCat = lutEntries.get(currentLutIndex).category;
        List<Integer> items = getCategoryIndices(curCat);
        if (items.isEmpty()) return;
        int pos = items.indexOf(currentLutIndex);
        if (pos < 0) pos = 0;
        pos = (pos + delta + items.size()) % items.size();
        currentLutIndex = items.get(pos);
        loadSelectedLut(true);
        saveSettings();
        uiHandler.removeCallbacks(clearStatusRunnable);
        setStatusMessage("Ready");
        showPicker(PICKER_LUT);
    }

    private void saveCurrentAsLovedLook() {
        if (lutEntries == null || lutEntries.isEmpty()) return;
        String title = lutEntries.get(currentLutIndex).title;
        String name = LovedLooksStore.makeName(title, grainLevel, halationLevel, lovedLooks);
        LovedLooksStore.LovedLook look = new LovedLooksStore.LovedLook(
                name, title,
                grainLevel, grainSize, grainTexture, grainColor,
                halationLevel, halationRadius, halationThresh, halationAreaLimit
        );
        lovedLooks.add(look);
        final List<LovedLooksStore.LovedLook> copy = new ArrayList<LovedLooksStore.LovedLook>(lovedLooks);
        bgExecutor.submit(new Runnable() {
            @Override
            public void run() {
                LovedLooksStore.save(copy);
            }
        });
        lovedCursor = lovedLooks.size();
        pendingDeleteLovedIdx = -1;
        showPicker(PICKER_LUT);
        showInlineStatus("Look saved", false);
    }

    private void applyLovedLook(int lookIdx) {
        if (lookIdx < 0 || lookIdx >= lovedLooks.size()) return;
        LovedLooksStore.LovedLook look = lovedLooks.get(lookIdx);
        int matched = findLutIndexByTitle(look.lutTitle);
        if (matched >= 0) {
            currentLutIndex = matched;
        }
        grainLevel = clampIdx(look.grainLevel, GRAIN_NAMES.length);
        grainSize = clampIdx(look.grainSize, GRAIN_SIZE_NAMES.length);
        grainTexture = clampIdx(look.grainTexture, GRAIN_TEX_NAMES.length);
        grainColor = clampIdx(look.grainColor, GRAIN_COLOR_NAMES.length);
        halationLevel = clampIdx(look.halationLevel, HALO_NAMES.length);
        halationRadius = clampIdx(look.halationRadius, HALO_RADIUS_NAMES.length);
        halationThresh = clampIdx(look.halationThresh, HALO_THRESH_NAMES.length);
        halationAreaLimit = clampIdx(look.halationAreaLimit, HALO_AREA_LIMIT_NAMES.length);
        inLovedCategory = false;
        pendingDeleteLovedIdx = -1;
        loadSelectedLut(true);
        saveSettings();
        closePicker();
        showInlineStatus("Look applied", true);
    }

    private void handleLovedDeletePress() {
        int lookIdx = lovedCursor - 1;
        if (lookIdx < 0 || lookIdx >= lovedLooks.size()) return;
        long now = System.currentTimeMillis();
        if (pendingDeleteLovedIdx == lookIdx && now <= pendingDeleteExpiresMs) {
            lovedLooks.remove(lookIdx);
            final List<LovedLooksStore.LovedLook> copy = new ArrayList<LovedLooksStore.LovedLook>(lovedLooks);
            bgExecutor.submit(new Runnable() {
                @Override
                public void run() {
                    LovedLooksStore.save(copy);
                }
            });
            pendingDeleteLovedIdx = -1;
            if (lovedCursor > lovedLooks.size()) lovedCursor = lovedLooks.size();
            showPicker(PICKER_LUT);
            showInlineStatus("Look deleted", false);
        } else {
            pendingDeleteLovedIdx = lookIdx;
            pendingDeleteExpiresMs = now + 3000L;
            renderLutMenu();
        }
    }

    private static String categoryDescription(String cat) {
        if (CAT_LOVED.equals(cat)) {
            return "Saved Film Stock + FX recipes stored on SD (/FILMSIM/LOVED.CFG).";
        } else if (LutLoader.CAT_KODAK.equals(cat)) {
            return "Classic Kodak & Agfa negative and slide emulsions with warm skin tones and rich color.";
        } else if (LutLoader.CAT_CINEMA.equals(cat)) {
            return "Cinematic color grading looks: Bleach Bypass and Teal & Orange.";
        } else if (LutLoader.CAT_ARTSY.equals(cat)) {
            return "Expressive selective color, duotones, neon, and high-impact pop looks.";
        } else if (LutLoader.CAT_WILD.equals(cat)) {
            return "Experimental infrared (Aerochrome), Redscale, cross-processed, and vintage Polaroid stocks.";
        } else if (LutLoader.CAT_BW.equals(cat)) {
            return "Classic monochrome film stocks including HP5 Plus, Tri-X, Infrared B&W, and Solarization.";
        } else if (LutLoader.CAT_SD.equals(cat)) {
            return "Custom .CUBE LUTs loaded from /LUTS/ on your SD card.";
        }
        return "Film color look profile.";
    }

    private void renderLutMenu() {
        if (lutMenuBox == null || lutEntries == null || lutEntries.isEmpty()) return;
        List<String> cats = getCategories();
        if (inLovedCategory) {
            int cIdx = Math.max(0, cats.indexOf(CAT_LOVED));
            lutMenuCatText.setText("FILM STOCK  ·  ◀  " + CAT_LOVED + " (" + (cIdx + 1) + "/" + cats.size() + ")  ▶");
            int total = lovedLooks.size() + 1;
            if (lovedCursor < 0) lovedCursor = 0;
            if (lovedCursor >= total) lovedCursor = total - 1;
            int winStart = 0;
            if (total > lutMenuRows.length) {
                winStart = Math.max(0, Math.min(lovedCursor - 2, total - lutMenuRows.length));
            }
            for (int r = 0; r < lutMenuRows.length; r++) {
                TextView tv = lutMenuRows[r];
                int idx = winStart + r;
                if (idx < total) {
                    boolean sel = (idx == lovedCursor);
                    String label = (idx == 0) ? "+ Save Current Look" : lovedLooks.get(idx - 1).name;
                    tv.setVisibility(View.VISIBLE);
                    tv.setText((sel ? "▸ " : "  ") + label);
                    tv.setTextColor(sel ? COL_AMBER : COL_CREAM);
                    tv.setBackgroundColor(sel ? COL_AMBER_BG : Color.TRANSPARENT);
                } else {
                    tv.setVisibility(View.GONE);
                }
            }
            if (lovedCursor == 0) {
                String curTitle = lutEntries.get(currentLutIndex).title;
                if (lutInfoTitleText != null) lutInfoTitleText.setText("SAVE: " + curTitle.toUpperCase(Locale.US));
                if (lutInfoDescText != null) lutInfoDescText.setText("Press OK to save current Film Stock + Grain/Halation settings.");
            } else {
                int lookIdx = lovedCursor - 1;
                LovedLooksStore.LovedLook lk = lovedLooks.get(lookIdx);
                if (lutInfoTitleText != null) {
                    lutInfoTitleText.setText(lk.name.toUpperCase(Locale.US) + "  ·  " + lovedCursor + "/" + lovedLooks.size());
                }
                if (lutInfoDescText != null) {
                    if (pendingDeleteLovedIdx == lookIdx && System.currentTimeMillis() <= pendingDeleteExpiresMs) {
                        lutInfoDescText.setText("Press DELETE again within 3s to remove '" + lk.name + "'.");
                    } else {
                        lutInfoDescText.setText("OK: Apply look  ·  DEL: Delete  ·  Left/Right: Categories");
                    }
                }
            }
            return;
        }

        String curCat = lutEntries.get(currentLutIndex).category;
        int cIdx = Math.max(0, cats.indexOf(curCat));
        List<Integer> items = getCategoryIndices(curCat);
        int pos = Math.max(0, items.indexOf(currentLutIndex));

        lutMenuCatText.setText("FILM STOCK  ·  ◀  " + curCat + " (" + (cIdx + 1) + "/" + cats.size() + ")  ▶");

        int total = items.size();
        int winStart = 0;
        if (total > lutMenuRows.length) {
            winStart = Math.max(0, Math.min(pos - 2, total - lutMenuRows.length));
        }
        for (int r = 0; r < lutMenuRows.length; r++) {
            TextView tv = lutMenuRows[r];
            int idxInCat = winStart + r;
            if (idxInCat < total) {
                LutLoader.LutEntry e = lutEntries.get(items.get(idxInCat));
                boolean sel = (idxInCat == pos);
                tv.setVisibility(View.VISIBLE);
                tv.setText((sel ? "▸ " : "  ") + e.title);
                tv.setTextColor(sel ? COL_AMBER : COL_CREAM);
                tv.setBackgroundColor(sel ? COL_AMBER_BG : Color.TRANSPARENT);
            } else {
                tv.setVisibility(View.GONE);
            }
        }
        LutLoader.LutEntry cur = lutEntries.get(currentLutIndex);
        if (lutInfoTitleText != null) {
            lutInfoTitleText.setText(cur.title.toUpperCase(Locale.US) + "  ·  " + (pos + 1) + "/" + total);
        }
        if (lutInfoDescText != null) {
            lutInfoDescText.setText(categoryDescription(curCat));
        }
    }

    private String fxValueFor(int idx) {
        switch (idx) {
            case 0: return GRAIN_NAMES[grainLevel];
            case 1: return GRAIN_SIZE_NAMES[grainSize];
            case 2: return GRAIN_TEX_NAMES[grainTexture];
            case 3: return GRAIN_COLOR_NAMES[grainColor];
            case 4: return HALO_NAMES[halationLevel];
            case 5: return HALO_RADIUS_NAMES[halationRadius];
            case 6: return HALO_THRESH_NAMES[halationThresh];
            case 7: return HALO_AREA_LIMIT_NAMES[halationAreaLimit];
            case 8: return LUT_SPEED_NAMES[fastUvCache ? 1 : 0];
            default: return "";
        }
    }

    private void renderFxMenu() {
        if (fxMenuBox == null) return;
        int winStart = Math.max(0, Math.min(fxParamIdx - 2, FX_PARAM_COUNT - FX_MENU_ROWS));
        if (fxMenuTitleText != null) {
            String arrows = (winStart > 0 ? "  ▲" : "") + (winStart + FX_MENU_ROWS < FX_PARAM_COUNT ? "  ▼" : "");
            fxMenuTitleText.setText("FILM FX  (" + (fxParamIdx + 1) + "/" + FX_PARAM_COUNT + ")" + arrows);
        }
        for (int r = 0; r < FX_MENU_ROWS; r++) {
            int i = winStart + r;
            boolean sel = (i == fxParamIdx);
            boolean dimmed = (!sel) && ((i >= 1 && i <= 3 && grainLevel == 0) || (i >= 5 && i <= 7 && halationLevel == 0));
            String val = fxValueFor(i);
            fxRowNames[r].setText((sel ? "▸ " : "  ") + FX_PARAM_LABELS[i]);
            fxRowVals[r].setText(sel ? ("◀ " + val + " ▶") : val);
            int nameColor = sel ? COL_AMBER : (dimmed ? COL_DIM : COL_CREAM);
            int valColor = sel ? COL_AMBER : (dimmed ? COL_DIM : COL_CREAM_SUB);
            fxRowNames[r].setTextColor(nameColor);
            fxRowVals[r].setTextColor(valColor);
            fxMenuRows[r].setBackgroundColor(sel ? COL_AMBER_BG : Color.TRANSPARENT);
        }
        if (fxInfoTitleText != null) {
            fxInfoTitleText.setText(FX_PARAM_LABELS[fxParamIdx].toUpperCase(Locale.US) + "  ·  " + fxValueFor(fxParamIdx));
        }
        if (fxDescText != null) {
            fxDescText.setText(FX_PARAM_DESCS[fxParamIdx]);
        }
    }

    private void stepFxParam(int delta) {
        fxParamIdx = (fxParamIdx + delta + FX_PARAM_COUNT) % FX_PARAM_COUNT;
        showPicker(PICKER_GRAIN);
    }

    private void adjustFxValue(int delta) {
        switch (fxParamIdx) {
            case 0:
                grainLevel = (grainLevel + delta + GRAIN_NAMES.length) % GRAIN_NAMES.length;
                break;
            case 1:
                grainSize = (grainSize + delta + GRAIN_SIZE_NAMES.length) % GRAIN_SIZE_NAMES.length;
                break;
            case 2:
                grainTexture = (grainTexture + delta + GRAIN_TEX_NAMES.length) % GRAIN_TEX_NAMES.length;
                break;
            case 3:
                grainColor = (grainColor + delta + GRAIN_COLOR_NAMES.length) % GRAIN_COLOR_NAMES.length;
                break;
            case 4:
                halationLevel = (halationLevel + delta + HALO_NAMES.length) % HALO_NAMES.length;
                break;
            case 5:
                halationRadius = (halationRadius + delta + HALO_RADIUS_NAMES.length) % HALO_RADIUS_NAMES.length;
                break;
            case 6:
                halationThresh = (halationThresh + delta + HALO_THRESH_NAMES.length) % HALO_THRESH_NAMES.length;
                break;
            case 7:
                halationAreaLimit = (halationAreaLimit + delta + HALO_AREA_LIMIT_NAMES.length) % HALO_AREA_LIMIT_NAMES.length;
                break;
            case 8:
                fastUvCache = !fastUvCache;
                break;
        }
        saveSettings();
        updateHud(null);
        showPicker(PICKER_GRAIN);
    }

    private void stepIso(int delta) {
        if (isoOptions == null || isoOptions.length == 0) return;
        int n = isoOptions.length;
        curIsoIdx = (curIsoIdx + delta + n) % n;
        int iso = isoOptions[curIsoIdx];
        CameraControls.setIso(cameraEx, iso);
        curIsoDisplay = iso;
        updateExposureBar();
        showPicker(PICKER_ISO);
    }

    private void syncIsoIndex(int iso) {
        for (int i = 0; i < isoOptions.length; i++) {
            if (isoOptions[i] == iso) {
                curIsoIdx = i;
                return;
            }
        }
        curIsoIdx = 0;
    }

    private void stepEv(int delta) {
        curEvIndex = CameraControls.stepExposureComp(cameraEx, delta);
        updateExposureBar();
        showPicker(PICKER_EV);
    }

    private void updateMenuBackdrop() {
        int bgRes = (displayMode == DISP_DATA && !isEvfActive)
                ? R.drawable.menu_bg_opaque
                : R.drawable.menu_bg_translucent;
        if (lutMenuBox != null) lutMenuBox.setBackgroundResource(bgRes);
        if (fxMenuBox != null) fxMenuBox.setBackgroundResource(bgRes);
    }

    private void showPicker(int mode) {
        if (mode == PICKER_LUT && activePicker != PICKER_LUT) {
            inLovedCategory = false;
            pendingDeleteLovedIdx = -1;
        }
        activePicker = mode;
        updateMenuBackdrop();
        if (mode == PICKER_LUT) {
            if (fxMenuBox != null) fxMenuBox.setVisibility(View.INVISIBLE);
            renderLutMenu();
            if (lutMenuBox != null) lutMenuBox.setVisibility(View.VISIBLE);
            updateReticleVisibility();
            uiHandler.removeCallbacks(hidePickerRunnable);
            uiHandler.postDelayed(hidePickerRunnable, LUT_MENU_TIMEOUT_MS);
            return;
        }
        if (mode == PICKER_GRAIN) {
            if (lutMenuBox != null) lutMenuBox.setVisibility(View.INVISIBLE);
            renderFxMenu();
            if (fxMenuBox != null) fxMenuBox.setVisibility(View.VISIBLE);
            updateReticleVisibility();
            uiHandler.removeCallbacks(hidePickerRunnable);
            uiHandler.postDelayed(hidePickerRunnable, FX_PICKER_TIMEOUT_MS);
            return;
        }
        // Inline ISO / EV selection without popups
        if (lutMenuBox != null) lutMenuBox.setVisibility(View.INVISIBLE);
        if (fxMenuBox != null) fxMenuBox.setVisibility(View.INVISIBLE);
        if (displayMode == DISP_CLEAN) {
            if (isEvfActive) {
                if (evfBottomBar != null) evfBottomBar.setVisibility(View.VISIBLE);
            } else {
                if (rightSidebar != null) rightSidebar.setVisibility(View.VISIBLE);
            }
        }
        updateExposureBar();
        uiHandler.removeCallbacks(hidePickerRunnable);
        uiHandler.postDelayed(hidePickerRunnable, PICKER_TIMEOUT_MS);
    }

    private void showInlineStatus(String msg, boolean peekCleanHud) {
        updateHud(msg);
        uiHandler.removeCallbacks(clearStatusRunnable);
        uiHandler.postDelayed(clearStatusRunnable, STATUS_CLEAR_MS);
        if (peekCleanHud && displayMode == DISP_CLEAN) {
            if (isEvfActive) {
                if (evfTopBar != null) evfTopBar.setVisibility(View.VISIBLE);
                if (evfBottomBar != null) evfBottomBar.setVisibility(View.VISIBLE);
            } else {
                if (rightSidebar != null) rightSidebar.setVisibility(View.VISIBLE);
                if (lcdBottomBox != null) lcdBottomBox.setVisibility(View.VISIBLE);
                if (legendText != null) legendText.setVisibility(View.GONE);
            }
            uiHandler.removeCallbacks(hidePickerRunnable);
            uiHandler.postDelayed(hidePickerRunnable, PICKER_TIMEOUT_MS);
        }
    }

    private void closePicker() {
        activePicker = PICKER_NONE;
        inLovedCategory = false;
        pendingDeleteLovedIdx = -1;
        uiHandler.removeCallbacks(hidePickerRunnable);
        if (lutMenuBox != null) lutMenuBox.setVisibility(View.INVISIBLE);
        if (fxMenuBox != null) fxMenuBox.setVisibility(View.INVISIBLE);
        updateExposureBar();
        applyDisplayMode();
    }

    private void cycleDisplayMode() {
        displayMode = (displayMode + 1) % 4;
        applyDisplayMode();
        saveSettings();
    }

    private void applyDisplayMode() {
        updateMenuBackdrop();
        if (displayMode == DISP_DATA && !isEvfActive) {
            if (rightSidebar != null) rightSidebar.setVisibility(View.GONE);
            if (lcdLutTitleText != null) lcdLutTitleText.setVisibility(View.GONE);
            if (lcdBottomBox != null) lcdBottomBox.setVisibility(View.GONE);
            if (evfTopBar != null) evfTopBar.setVisibility(View.GONE);
            if (evfBottomBar != null) evfBottomBar.setVisibility(View.GONE);
            if (dataDashboard != null) {
                dataDashboard.setVisibility(View.VISIBLE);
                updateDataDashboard();
            }
        } else if (isEvfActive) {
            if (dataDashboard != null) dataDashboard.setVisibility(View.GONE);
            if (rightSidebar != null) rightSidebar.setVisibility(View.GONE);
            if (lcdLutTitleText != null) lcdLutTitleText.setVisibility(View.GONE);
            if (lcdBottomBox != null) lcdBottomBox.setVisibility(View.GONE);
            boolean showEvf = (displayMode != DISP_CLEAN);
            if (evfTopBar != null) evfTopBar.setVisibility(showEvf ? View.VISIBLE : View.GONE);
            if (evfBottomBar != null) {
                boolean peek = (displayMode == DISP_CLEAN) && (activePicker == PICKER_ISO || activePicker == PICKER_EV);
                evfBottomBar.setVisibility((showEvf || peek) ? View.VISIBLE : View.GONE);
            }
        } else {
            if (dataDashboard != null) dataDashboard.setVisibility(View.GONE);
            if (evfTopBar != null) evfTopBar.setVisibility(View.GONE);
            if (evfBottomBar != null) evfBottomBar.setVisibility(View.GONE);
            if (displayMode == DISP_FULL) {
                if (rightSidebar != null) rightSidebar.setVisibility(View.VISIBLE);
                if (lcdLutTitleText != null) lcdLutTitleText.setVisibility(View.VISIBLE);
                if (lcdBottomBox != null) lcdBottomBox.setVisibility(View.VISIBLE);
                if (legendText != null) legendText.setVisibility(View.VISIBLE);
            } else if (displayMode == DISP_MINIMAL) {
                if (rightSidebar != null) rightSidebar.setVisibility(View.VISIBLE);
                if (lcdLutTitleText != null) lcdLutTitleText.setVisibility(View.VISIBLE);
                if (lcdBottomBox != null) lcdBottomBox.setVisibility(View.VISIBLE);
                if (legendText != null) legendText.setVisibility(View.GONE);
            } else {
                boolean peek = (activePicker == PICKER_ISO || activePicker == PICKER_EV);
                if (rightSidebar != null) rightSidebar.setVisibility(peek ? View.VISIBLE : View.GONE);
                if (lcdLutTitleText != null) lcdLutTitleText.setVisibility(View.GONE);
                if (lcdBottomBox != null) lcdBottomBox.setVisibility(View.GONE);
            }
        }
        updateReticleVisibility();
    }

    private void updateDataDashboard() {
        if (dataDashboard == null || dataDashboard.getVisibility() != View.VISIBLE) return;
        if (lutEntries != null && !lutEntries.isEmpty()) {
            LutLoader.LutEntry e = lutEntries.get(currentLutIndex);
            dataLutTitleText.setText(e.title.toUpperCase(Locale.US));
            dataLutMetaText.setText(e.category + " · " + (currentLutIndex + 1) + "/" + lutEntries.size());
        }
        dataModeText.setText(currentModeLabel);
        dataModeText.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP,
                (currentModeLabel != null && currentModeLabel.length() > 2) ? 16f : 26f);
        dataShutterText.setText(curShutterStr);
        dataApertureText.setText(curApertureStr);
        dataIsoText.setText(curIsoDisplay <= 0 ? "Auto" : String.valueOf(curIsoDisplay));
        dataEvText.setText(CameraControls.formatEv(curEvIndex, curEvStep).replace("EV", ""));
        dataFocusText.setText(CameraControls.FOCUS_LABELS[curFocusMode]);
        if (dataIsoBox != null) {
            dataIsoBox.setBackgroundColor(activePicker == PICKER_ISO ? COL_AMBER_BG : Color.TRANSPARENT);
            dataIsoText.setTextColor(activePicker == PICKER_ISO ? COL_AMBER : COL_CREAM);
        }
        if (dataEvBox != null) {
            dataEvBox.setBackgroundColor(activePicker == PICKER_EV ? COL_AMBER_BG : Color.TRANSPARENT);
            dataEvText.setTextColor(activePicker == PICKER_EV ? COL_AMBER : COL_CREAM);
        }
        if (grainLevel == 0) {
            dataGrainText.setText("GRAIN: Off");
        } else {
            dataGrainText.setText("GRAIN: " + GRAIN_NAMES[grainLevel] + " · " + GRAIN_SIZE_NAMES[grainSize]
                    + " · " + GRAIN_TEX_NAMES[grainTexture] + " · " + GRAIN_COLOR_NAMES[grainColor]);
        }
        if (halationLevel == 0) {
            dataHaloText.setText("HALATION: Off");
        } else {
            dataHaloText.setText("HALATION: " + HALO_NAMES[halationLevel] + " · " + HALO_RADIUS_NAMES[halationRadius]
                    + " · " + HALO_THRESH_NAMES[halationThresh] + " · Limit " + HALO_AREA_LIMIT_NAMES[halationAreaLimit]);
        }
        dataSystemText.setText("OUTPUT: " + OUTPUT_MODE_NAMES[outputMode]
                + " · EVF: " + (evfSimEnabled ? "Sim" : "Neutral")
                + " · MODE: " + (forceAperturePriority ? "A* Lock" : "Dial"));
        if (statusText != null) {
            dataStatusText.setText(statusText.getText());
        }
    }

    private void toggleEvfMode() {
        evfSimEnabled = !evfSimEnabled;
        schedulePreviewApply();
        saveSettings();
        showInlineStatus(evfSimEnabled ? "EVF: Sim Preview" : "EVF: Neutral (Unfiltered)", true);
    }

    private void toggleFastMode() {
        outputMode = (outputMode == 0) ? 1 : 0;
        boolean ok = true;
        if (cameraEx != null) {
            ok = openHwPipeline(hwTargetMp(outputMode));
            logLine("HW pipeline switch: " + hwPipeline.getInitInfo());
        }
        saveSettings();
        if (!ok) {
            showInlineStatus("HW err: " + hwPipeline.getInitInfo(), true);
        } else {
            showInlineStatus("Output: " + OUTPUT_MODE_NAMES[outputMode], true);
        }
    }

    private void updateHud(String statusMsg) {
        if (lutEntries != null && !lutEntries.isEmpty()) {
            String titleUpper = lutEntries.get(currentLutIndex).title.toUpperCase(Locale.US);
            String gBadge = "G" + grainLevel + (grainLevel > 0 && grainColor > 0 ? "c" : "");
            String hBadge = (halationLevel > 0) ? (" · H" + halationLevel) : "";
            String idxStr = (currentLutIndex + 1) + "/" + lutEntries.size();

            if (lcdLutTitleText != null) lcdLutTitleText.setText(titleUpper);
            if (sideFxText != null) sideFxText.setText(gBadge + hBadge);
            if (sideOutText != null) sideOutText.setText(OUTPUT_MODE_LABELS[outputMode] + "·" + (evfSimEnabled ? "SIM" : "NEU"));
            if (sideLutIdxText != null) sideLutIdxText.setText(idxStr);

            if (evfLutTitleText != null) evfLutTitleText.setText(titleUpper);
            if (evfMetaText != null) {
                evfMetaText.setText(idxStr + " · " + gBadge + hBadge
                        + " · " + OUTPUT_MODE_LABELS[outputMode]
                        + " · " + (evfSimEnabled ? "SIM" : "NEU"));
            }
        }
        if (statusMsg != null) {
            setStatusMessage(statusMsg);
        }
        updateExposureBar();
        updateDataDashboard();
    }

    private void toggleFocusMode() {
        if (!hasLens || !hasAfSupport) {
            showInlineStatus("Focus: MF (Manual Lens)", true);
            return;
        }
        curFocusMode = CameraControls.cycleFocusMode(cameraEx, curFocusMode);
        if (curFocusMode == CameraControls.FOCUS_MF) {
            afReticle.setReticleColor(COL_RETICLE);
        }
        updateReticleVisibility();
        updateExposureBar();
        showInlineStatus("Focus: " + CameraControls.FOCUS_NAMES[curFocusMode], true);
    }

    private void updateExposureBar() {
        String isoStr = (curIsoDisplay <= 0) ? "ISO Auto" : ("ISO " + curIsoDisplay);
        String sideIsoStr = (curIsoDisplay <= 0) ? "ISO Auto"
                : (curIsoDisplay >= 10000 ? ("ISO" + curIsoDisplay) : ("ISO " + curIsoDisplay));
        String evStr = CameraControls.formatEv(curEvIndex, curEvStep);
        String focusStr = CameraControls.FOCUS_LABELS[curFocusMode];

        modeBadgeText.setText(currentModeLabel);
        if (shutterText != null) shutterText.setText(curShutterStr);
        if (apertureText != null) apertureText.setText(curApertureStr);
        if (isoText != null) {
            isoText.setText(sideIsoStr);
            isoText.setTextColor(activePicker == PICKER_ISO ? COL_AMBER : COL_CREAM);
            isoText.setBackgroundColor(activePicker == PICKER_ISO ? COL_AMBER_BG : Color.TRANSPARENT);
        }
        if (evText != null) {
            evText.setText(evStr);
            evText.setTextColor(activePicker == PICKER_EV ? COL_AMBER : COL_CREAM);
            evText.setBackgroundColor(activePicker == PICKER_EV ? COL_AMBER_BG : Color.TRANSPARENT);
        }
        if (focusText != null) focusText.setText(focusStr);

        if (evfModeText != null) evfModeText.setText(currentModeLabel);
        if (evfShutterText != null) evfShutterText.setText(curShutterStr);
        if (evfApertureText != null) evfApertureText.setText(curApertureStr);
        if (evfIsoText != null) {
            evfIsoText.setText(isoStr);
            evfIsoText.setTextColor(activePicker == PICKER_ISO ? COL_AMBER : COL_CREAM);
            evfIsoText.setBackgroundColor(activePicker == PICKER_ISO ? COL_AMBER_BG : Color.TRANSPARENT);
        }
        if (evfEvText != null) {
            evfEvText.setText(evStr);
            evfEvText.setTextColor(activePicker == PICKER_EV ? COL_AMBER : COL_CREAM);
            evfEvText.setBackgroundColor(activePicker == PICKER_EV ? COL_AMBER_BG : Color.TRANSPARENT);
        }
        if (evfFocusText != null) evfFocusText.setText(focusStr);

        int flashCol = flashCharging ? COL_AF_WARN : COL_AMBER;
        if (sideFlashText != null) {
            sideFlashText.setVisibility(hasFlash ? View.VISIBLE : View.GONE);
            if (hasFlash) {
                sideFlashText.setText(flashCharging ? "CHG" : "FLS");
                sideFlashText.setTextColor(flashCol);
            }
        }
        if (evfFlashText != null) {
            evfFlashText.setVisibility(hasFlash ? View.VISIBLE : View.GONE);
            if (hasFlash) {
                evfFlashText.setText(flashCharging ? "CHG" : "FLASH");
                evfFlashText.setTextColor(flashCol);
            }
        }
        if (dataFlashText != null) {
            dataFlashText.setVisibility(hasFlash ? View.VISIBLE : View.GONE);
            if (hasFlash) {
                dataFlashText.setText(flashCharging ? "FLASH CHG" : "FLASH");
                dataFlashText.setTextColor(flashCol);
            }
        }
        updateDataDashboard();
    }

    private void adjustAperture(int delta) {
        if (cameraEx == null || !hasLens) return;
        try {
            if (delta > 0) cameraEx.incrementAperture();
            else cameraEx.decrementAperture();
        } catch (Throwable ignored) {}
    }

    private void adjustShutter(int delta) {
        if (cameraEx == null) return;
        try {
            if (delta > 0) cameraEx.incrementShutterSpeed();
            else cameraEx.decrementShutterSpeed();
        } catch (Throwable ignored) {}
    }

    private void handleTopDial(int delta) {
        if (activePicker == PICKER_GRAIN) { adjustFxValue(delta); return; }
        if (activePicker == PICKER_LUT) { stepLutInCategory(delta); return; }
        if (activePicker == PICKER_ISO) { stepIso(delta); return; }
        if (activePicker == PICKER_EV) { stepEv(delta); return; }

        if ("S".equals(currentModeLabel)) {
            adjustShutter(delta);
        } else if ("P".equals(currentModeLabel)) {
            try { if (cameraEx != null) cameraEx.adjustProgramLine(delta); } catch (Throwable ignored) {}
        } else {
            adjustAperture(delta);
        }
    }

    private void handleRearWheel(int delta) {
        if (activePicker == PICKER_GRAIN) { adjustFxValue(delta); return; }
        if (activePicker == PICKER_LUT) { stepLutInCategory(delta); return; }
        if (activePicker == PICKER_EV) { stepEv(delta); return; }
        if (activePicker == PICKER_ISO) { stepIso(delta); return; }
        if ("M".equals(currentModeLabel)) {
            adjustShutter(delta);
            return;
        }
        stepIso(delta);
    }

    private void logLine(final String msg) {
        bgExecutor.submit(new Runnable() {
            @Override
            public void run() {
                try {
                    File f = new File(CameraMediaStore.getFilmSimDir(), "LOG.TXT");
                    BufferedWriter w = new BufferedWriter(new FileWriter(f, true));
                    w.write(msg);
                    w.newLine();
                    w.close();
                } catch (Throwable ignored) {}
            }
        });
    }

    private void shootWithLut() {
        if (cameraEx == null || takingPicture || lutEntries == null || lutEntries.isEmpty()) return;
        LutLoader.LutEntry targetEntry = lutEntries.get(currentLutIndex);
        if (activeLut == null || activeLutEntry != targetEntry) {
            try {
                activeLut = LutLoader.load(this, targetEntry);
                activeLutEntry = targetEntry;
            } catch (Throwable t) {
                setStatusMessage("LUT err: " + t.getMessage());
                return;
            }
        }
        if (!hwPipeline.isReady()) {
            if (!openHwPipeline(hwTargetMp(outputMode))) {
                setStatusMessage("HW err: " + hwPipeline.getInitInfo());
                return;
            }
        }
        closePicker();
        takingPicture = true;
        awaitingRawDevelop = true;
        uiHandler.removeCallbacks(applyPreviewRunnable);
        uiHandler.removeCallbacks(clearStatusRunnable);

        setStatusMessage("Shooting...");
        uiHandler.removeCallbacks(shutterWatchdogRunnable);
        uiHandler.postDelayed(shutterWatchdogRunnable, SHUTTER_WATCHDOG_MS);

        try {
            if (evfSimEnabled) {
                evfController.applyNeutralBaseline(cameraEx);
            }
            cameraEx.burstableTakePicture();
        } catch (Throwable t) {
            uiHandler.removeCallbacks(shutterWatchdogRunnable);
            takingPicture = false;
            awaitingRawDevelop = false;
            schedulePreviewApply();
            setStatusMessage("Shoot err: " + t.getMessage());
        }
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        int scan = event.getScanCode();
        switch (scan) {
            case ScalarInput.ISV_DIAL_1_CLOCKWISE:
                handleTopDial(1);
                return true;
            case ScalarInput.ISV_DIAL_1_COUNTERCW:
                handleTopDial(-1);
                return true;
            case ScalarInput.ISV_DIAL_2_CLOCKWISE:
            case ScalarInput.ISV_DIAL_3_CLOCKWISE:
            case ScalarInput.ISV_DIAL_KURU_CLOCKWISE:
                handleRearWheel(1);
                return true;
            case ScalarInput.ISV_DIAL_2_COUNTERCW:
            case ScalarInput.ISV_DIAL_3_COUNTERCW:
            case ScalarInput.ISV_DIAL_KURU_COUNTERCW:
                handleRearWheel(-1);
                return true;
            case ScalarInput.ISV_KEY_LEFT:
                if (activePicker == PICKER_GRAIN) adjustFxValue(-1);
                else if (activePicker == PICKER_LUT) stepLutCategory(-1);
                else if (activePicker == PICKER_ISO) stepIso(-1);
                else if (activePicker == PICKER_EV) stepEv(-1);
                else showPicker(PICKER_LUT);
                return true;
            case ScalarInput.ISV_KEY_RIGHT:
                if (activePicker == PICKER_GRAIN) adjustFxValue(1);
                else if (activePicker == PICKER_LUT) stepLutCategory(1);
                else if (activePicker == PICKER_ISO) stepIso(1);
                else if (activePicker == PICKER_EV) stepEv(1);
                else showPicker(PICKER_ISO);
                return true;
            case ScalarInput.ISV_KEY_DOWN:
                if (activePicker == PICKER_GRAIN) stepFxParam(1);
                else if (activePicker == PICKER_LUT) stepLutInCategory(1);
                else if (activePicker == PICKER_ISO) stepIso(-1);
                else if (activePicker == PICKER_EV) stepEv(-1);
                else showPicker(PICKER_EV);
                return true;
            case ScalarInput.ISV_KEY_UP:
                if (activePicker == PICKER_GRAIN) stepFxParam(-1);
                else if (activePicker == PICKER_LUT) stepLutInCategory(-1);
                else if (activePicker == PICKER_ISO) stepIso(1);
                else if (activePicker == PICKER_EV) stepEv(1);
                else cycleDisplayMode();
                return true;
            case ScalarInput.ISV_KEY_ENTER:
                if (activePicker == PICKER_LUT && inLovedCategory) {
                    if (lovedCursor == 0) saveCurrentAsLovedLook();
                    else applyLovedLook(lovedCursor - 1);
                } else if (activePicker != PICKER_NONE) {
                    closePicker();
                } else {
                    toggleEvfMode();
                }
                return true;
            case ScalarInput.ISV_KEY_STASTOP:
                if (activePicker == PICKER_GRAIN) closePicker();
                else showPicker(PICKER_GRAIN);
                return true;
            case ScalarInput.ISV_KEY_AEL:
                if (launchingChild || event.getRepeatCount() > 0) return true;
                launchingChild = true;
                startActivity(new Intent(this, WifiTransferActivity.class).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP));
                return true;
            case ScalarInput.ISV_KEY_PLAY:
                if (launchingChild || event.getRepeatCount() > 0) return true;
                launchingChild = true;
                startActivity(new Intent(this, PlaybackActivity.class).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP));
                return true;
            case ScalarInput.ISV_KEY_FN:
                if (!fnKeyDown) {
                    fnKeyDown = true;
                    fnLongPressFired = false;
                    uiHandler.removeCallbacks(fnLongPressRunnable);
                    uiHandler.postDelayed(fnLongPressRunnable, FN_LONG_PRESS_MS);
                }
                return true;
            case ScalarInput.ISV_KEY_MODE_DIAL:
            case ScalarInput.ISV_KEY_MODE_CHANGE:
                scheduleModeDialSync();
                return true;
            case ScalarInput.ISV_KEY_LENS_ATTACH:
                refreshLensState();
                return true;
            case ScalarInput.ISV_KEY_S1_1:
                if (activePicker == PICKER_LUT || activePicker == PICKER_GRAIN) closePicker();
                if (cameraEx != null && !takingPicture && hasLens && curFocusMode != CameraControls.FOCUS_MF) {
                    try { cameraEx.getNormalCamera().autoFocus(null); } catch (Throwable ignored) {}
                }
                return true;
            case ScalarInput.ISV_KEY_S1_2:
                return true;
            case ScalarInput.ISV_KEY_S2:
                shootWithLut();
                return true;
            case ScalarInput.ISV_KEY_DELETE:
            case ScalarInput.ISV_KEY_SK2:
                if (activePicker == PICKER_LUT && inLovedCategory && lovedCursor >= 1) {
                    handleLovedDeletePress();
                } else if (activePicker != PICKER_NONE) {
                    closePicker();
                } else {
                    toggleFocusMode();
                }
                return true;
            case ScalarInput.ISV_KEY_MENU:
            case ScalarInput.ISV_KEY_SK1:
                if (activePicker != PICKER_NONE) {
                    closePicker();
                    return true;
                }
                finish();
                return true;
        }
        if (scan >= ScalarInput.ISV_KEY_MODE_INVALID && scan <= ScalarInput.ISV_KEY_MODE_CUSTOM3) {
            scheduleModeDialSync();
            return true;
        }

        if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT) {
            if (activePicker == PICKER_GRAIN) adjustFxValue(-1);
            else if (activePicker == PICKER_LUT) stepLutCategory(-1);
            else if (activePicker == PICKER_ISO) stepIso(-1);
            else if (activePicker == PICKER_EV) stepEv(-1);
            else showPicker(PICKER_LUT);
            return true;
        }
        if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
            if (activePicker == PICKER_GRAIN) adjustFxValue(1);
            else if (activePicker == PICKER_LUT) stepLutCategory(1);
            else if (activePicker == PICKER_ISO) stepIso(1);
            else if (activePicker == PICKER_EV) stepEv(1);
            else showPicker(PICKER_ISO);
            return true;
        }
        if (keyCode == KeyEvent.KEYCODE_DPAD_UP) {
            if (activePicker == PICKER_GRAIN) stepFxParam(-1);
            else if (activePicker == PICKER_LUT) stepLutInCategory(-1);
            else if (activePicker == PICKER_ISO) stepIso(1);
            else if (activePicker == PICKER_EV) stepEv(1);
            else cycleDisplayMode();
            return true;
        }
        if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
            if (activePicker == PICKER_GRAIN) stepFxParam(1);
            else if (activePicker == PICKER_LUT) stepLutInCategory(1);
            else if (activePicker == PICKER_ISO) stepIso(-1);
            else if (activePicker == PICKER_EV) stepEv(-1);
            else showPicker(PICKER_EV);
            return true;
        }
        if (keyCode == KeyEvent.KEYCODE_DPAD_CENTER) {
            if (activePicker == PICKER_LUT && inLovedCategory) {
                if (lovedCursor == 0) saveCurrentAsLovedLook();
                else applyLovedLook(lovedCursor - 1);
            } else if (activePicker != PICKER_NONE) {
                closePicker();
            } else {
                toggleEvfMode();
            }
            return true;
        }
        if (keyCode == KeyEvent.KEYCODE_BACK || keyCode == KeyEvent.KEYCODE_MENU) {
            if (activePicker != PICKER_NONE) { closePicker(); return true; }
            finish();
            return true;
        }
        return super.onKeyDown(keyCode, event);
    }

    @Override
    public boolean onKeyUp(int keyCode, KeyEvent event) {
        int scan = event.getScanCode();
        if (scan == ScalarInput.ISV_KEY_FN) {
            uiHandler.removeCallbacks(fnLongPressRunnable);
            if (fnKeyDown && !fnLongPressFired) {
                toggleFastMode();
            }
            fnKeyDown = false;
            return true;
        }
        if (scan == ScalarInput.ISV_KEY_AEL) {
            return true;
        }
        if (scan == ScalarInput.ISV_KEY_DELETE || scan == ScalarInput.ISV_KEY_SK2) {
            return true;
        }
        if (scan == ScalarInput.ISV_KEY_MODE_DIAL
                || scan == ScalarInput.ISV_KEY_MODE_CHANGE
                || (scan >= ScalarInput.ISV_KEY_MODE_INVALID && scan <= ScalarInput.ISV_KEY_MODE_CUSTOM3)
                || scan == ScalarInput.ISV_DIAL_1_CLOCKWISE
                || scan == ScalarInput.ISV_DIAL_1_COUNTERCW
                || scan == ScalarInput.ISV_DIAL_2_CLOCKWISE
                || scan == ScalarInput.ISV_DIAL_2_COUNTERCW
                || scan == ScalarInput.ISV_DIAL_3_CLOCKWISE
                || scan == ScalarInput.ISV_DIAL_3_COUNTERCW
                || scan == ScalarInput.ISV_DIAL_KURU_CLOCKWISE
                || scan == ScalarInput.ISV_DIAL_KURU_COUNTERCW) {
            return true;
        }
        if (scan == ScalarInput.ISV_KEY_S1_1 && cameraEx != null && !takingPicture && hasLens && curFocusMode != CameraControls.FOCUS_MF) {
            try { cameraEx.getNormalCamera().cancelAutoFocus(); } catch (Throwable ignored) {}
            afReticle.setReticleColor(COL_RETICLE);
            return true;
        }
        if (scan == ScalarInput.ISV_KEY_S2 && cameraEx != null) {
            try { cameraEx.cancelTakePicture(); } catch (Throwable ignored) {}
            return true;
        }
        if (scan == ScalarInput.ISV_KEY_LENS_ATTACH) {
            refreshLensState();
            return true;
        }
        return super.onKeyUp(keyCode, event);
    }

    private void notifyAppInfo() {
        Intent intent = new Intent("com.android.server.DAConnectionManagerService.AppInfoReceive");
        intent.putExtra("package_name", getComponentName().getPackageName());
        intent.putExtra("class_name", getComponentName().getClassName());
        sendBroadcast(intent);
    }
}
