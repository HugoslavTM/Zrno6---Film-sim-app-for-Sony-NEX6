package com.nex6.filmsim;

import android.content.Context;
import android.hardware.Camera;
import com.sony.scalar.graphics.OptimizedImage;
import com.sony.scalar.hardware.CameraEx;
import com.sony.scalar.hardware.CameraSequence;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class HwCapturePipeline {
    public interface Callback {
        LutLoader.LoadedLut getActiveLut();
        String getActiveLutTitle();
        int getFxFlags();
        void onHwRawDeveloped();
        void onHwStatus(String hudMsg, String logMsg);
        void onHwFinished(boolean ok, String hudMsg, String logMsg);
    }

    private CameraSequence sequence;
    private CameraEx ownerCameraEx;
    private boolean ready = false;
    private String initInfo = "";
    private String origDriveMode = null;
    private String origStorageFmt = null;
    private String origPictureSize = null;
    private String origImageSize = null;
    private String origJpegQuality = null;
    private int activeTargetMp = 16;
    private static volatile String sCachedMemMapPath = null;
    private final Object seqLock = new Object();
    private final ExecutorService hwExecutor = Executors.newSingleThreadExecutor();

    public void shutdown() {
        release();
        hwExecutor.shutdownNow();
    }

    public boolean isReady() {
        return ready;
    }

    public String getInitInfo() {
        return initInfo;
    }

    public boolean open(Context ctx, CameraEx cameraEx, int targetMp, final Callback cb) {
        release();
        activeTargetMp = (targetMp == 4) ? 4 : 16;
        int nativeCheck = NativeLut.checkHwPipeline();
        if (nativeCheck != 0) {
            initInfo = "nativeCheck=" + nativeCheck;
            return false;
        }

        String mapPath = sCachedMemMapPath;
        if (mapPath == null) {
            mapPath = findFirmwareMemoryMap();
            if (mapPath == null) {
                File sdMap = new File("/mnt/sdcard/MAP6.BIN");
                if (sdMap.isFile() && sdMap.length() > 0) {
                    mapPath = "/android" + sdMap.getAbsolutePath();
                }
            }
            if (mapPath == null) {
                mapPath = extractBundledMap(ctx);
            }
            if (mapPath != null) {
                sCachedMemMapPath = mapPath;
            }
        }
        if (mapPath == null) {
            initInfo = "no PictureEffectPlus memmap found";
            return false;
        }

        ownerCameraEx = cameraEx;
        try {
            // CameraSequence requires drive-mode=single and storage-fmt=jpeg
            // (DefaultDevelopFilter.setRawFileStoreEnabled(true) still writes .ARW alongside!)
            Camera normal = cameraEx.getNormalCamera();
            Camera.Parameters p = normal.getParameters();
            CameraEx.ParametersModifier mod = cameraEx.createParametersModifier(p);
            origDriveMode = p.get("drive-mode");
            origStorageFmt = p.get("storage-fmt");
            origPictureSize = p.get("picture-size");
            origJpegQuality = p.get("jpeg-quality");
            try { origImageSize = mod.getImageSize(); } catch (Throwable ignored) { origImageSize = null; }

            boolean dirty = false;
            if (!"single".equals(origDriveMode)) {
                p.set("drive-mode", "single");
                dirty = true;
            }
            if (!"jpeg".equals(origStorageFmt)) {
                p.set("storage-fmt", "jpeg");
                dirty = true;
            }

            String bestQ = chooseBestJpegQuality(p.get("jpeg-quality-values"));
            if (bestQ != null && !bestQ.equals(origJpegQuality)) {
                p.set("jpeg-quality", bestQ);
                dirty = true;
            }

            String desiredSize = (activeTargetMp == 4)
                    ? CameraEx.ParametersModifier.IMAGE_SIZE_S
                    : CameraEx.ParametersModifier.IMAGE_SIZE_L;
            boolean usedModSize = false;
            try {
                List<?> supportedSizes = mod.getSupportedImageSizes();
                if (supportedSizes != null && supportedSizes.contains(desiredSize)) {
                    if (!desiredSize.equals(origImageSize)) {
                        mod.setImageSize(desiredSize);
                        dirty = true;
                    }
                    usedModSize = true;
                }
            } catch (Throwable ignored) {}

            String chosen = choosePictureSize(p.get("picture-size-values"), origPictureSize, activeTargetMp);
            if (!usedModSize && chosen != null && !chosen.equals(origPictureSize)) {
                p.set("picture-size", chosen);
                dirty = true;
            }
            if (dirty) {
                normal.setParameters(p);
            }
            String rbSize = chosen;
            try {
                String actual = normal.getParameters().get("picture-size");
                if (actual != null) rbSize = actual;
            } catch (Throwable ignored) {}

            sequence = CameraSequence.open(cameraEx);

            CameraSequence.ShutterSequenceCallback seqCb = new CameraSequence.ShutterSequenceCallback() {
                @Override
                public void onShutterSequence(final CameraSequence.RawData raw, final CameraSequence seq) {
                    cb.onHwStatus("Processing...", null);
                    hwExecutor.execute(new Runnable() {
                        @Override
                        public void run() {
                            synchronized (seqLock) {
                                if (sequence == null) {
                                    if (raw != null) {
                                        try { raw.release(); } catch (Throwable ignored) {}
                                    }
                                    return;
                                }
                                handleSequence(raw, seq, cb);
                            }
                        }
                    });
                }
            };

            // Stage 1: default registration + unlock
            CameraSequence.Options defaults = new CameraSequence.Options();
            defaults.setOption(CameraSequence.Options.AUTO_RELEASE_LOCK_ENABLED, true);
            sequence.setShutterSequenceCallback(seqCb, defaults);
            sequence.setReleaseLock(false);

            // Stage 2: configure with firmware MEMORY_MAP_FILE
            CameraSequence.Options opts = new CameraSequence.Options();
            opts.setOption(CameraSequence.Options.MEMORY_MAP_FILE, mapPath);
            opts.setOption(CameraSequence.Options.EXPOSURE_COUNT, 1);
            opts.setOption(CameraSequence.Options.RECORD_COUNT, 1);
            opts.setOption(CameraSequence.Options.AUTO_RELEASE_LOCK_ENABLED, true);
            sequence.setShutterSequenceCallback(seqCb, opts);
            sequence.setReleaseLock(false);

            ready = true;
            String qInfo = (bestQ != null) ? bestQ : (origJpegQuality != null ? origJpegQuality : "?");
            initInfo = "OK " + (rbSize != null ? rbSize : "default") + " (" + desiredSize + " q=" + qInfo + ") map=" + mapPath;
            return true;
        } catch (Throwable t) {
            initInfo = "openErr=" + t.toString();
            release();
            return false;
        }
    }

    private static String chooseBestJpegQuality(String values) {
        if (values == null) return null;
        String wrapped = "," + values.replace(" ", "") + ",";
        String[] tiers = new String[]{"95", "50", "25"};
        for (String tier : tiers) {
            if (wrapped.contains("," + tier + ",")) {
                return tier;
            }
        }
        return null;
    }

    private static String choosePictureSize(String values, String current, int targetMp) {
        String candidates = (values != null && values.trim().length() > 0) ? values : current;
        if (candidates == null) return current;

        String bestNative = null;
        long bestNativeMetric = (targetMp == 4) ? Long.MAX_VALUE : -1L;
        String bestAny = null;
        long bestAnyMetric = (targetMp == 4) ? Long.MAX_VALUE : -1L;

        for (String raw : candidates.split(",")) {
            String s = raw.trim();
            int x = s.indexOf('x');
            if (x <= 0) continue;
            int w, h;
            try {
                w = Integer.parseInt(s.substring(0, x).trim());
                h = Integer.parseInt(s.substring(x + 1).trim());
            } catch (NumberFormatException ignored) {
                continue;
            }
            if (w < 640 || h < 480 || (w & 1) != 0) continue;
            long area = (long) w * (long) h;
            boolean is32 = Math.abs((long) w * 2L - (long) h * 3L) * 100L <= (long) h * 3L * 3L;
            if (targetMp == 4) {
                long diff = Math.abs(area - 4000000L);
                if (is32 && diff < bestNativeMetric) {
                    bestNativeMetric = diff;
                    bestNative = s;
                }
                if (diff < bestAnyMetric) {
                    bestAnyMetric = diff;
                    bestAny = s;
                }
            } else {
                if (is32 && area > bestNativeMetric) {
                    bestNativeMetric = area;
                    bestNative = s;
                }
                if (area > bestAnyMetric) {
                    bestAnyMetric = area;
                    bestAny = s;
                }
            }
        }
        if (bestNative != null) return bestNative;
        if (bestAny != null) return bestAny;
        return current;
    }

    public void release() {
        synchronized (seqLock) {
            ready = false;
            if (sequence != null) {
                try { sequence.setReleaseLock(false); } catch (Throwable ignored) {}
                try { sequence.release(); } catch (Throwable ignored) {}
                sequence = null;
            }
        }
        if (ownerCameraEx != null && (origDriveMode != null || origStorageFmt != null || origPictureSize != null || origImageSize != null || origJpegQuality != null)) {
            try {
                Camera normal = ownerCameraEx.getNormalCamera();
                Camera.Parameters p = normal.getParameters();
                if (origDriveMode != null) p.set("drive-mode", origDriveMode);
                if (origStorageFmt != null) p.set("storage-fmt", origStorageFmt);
                if (origPictureSize != null) p.set("picture-size", origPictureSize);
                if (origJpegQuality != null) p.set("jpeg-quality", origJpegQuality);
                if (origImageSize != null) {
                    try {
                        ownerCameraEx.createParametersModifier(p).setImageSize(origImageSize);
                    } catch (Throwable ignored) {}
                }
                normal.setParameters(p);
            } catch (Throwable ignored) {}
        }
        origDriveMode = null;
        origStorageFmt = null;
        origPictureSize = null;
        origImageSize = null;
        origJpegQuality = null;
        ownerCameraEx = null;
    }

    @SuppressWarnings("deprecation")
    private static String extractBundledMap(Context ctx) {
        try {
            File outFile = new File(ctx.getFilesDir(), "MAP6.BIN");
            if (!outFile.exists() || outFile.length() != 1680) {
                InputStream is = ctx.getAssets().open("MAP6.BIN");
                FileOutputStream os = ctx.openFileOutput("MAP6.BIN", Context.MODE_WORLD_READABLE);
                byte[] buf = new byte[2048];
                int r;
                while ((r = is.read(buf)) > 0) {
                    os.write(buf, 0, r);
                }
                os.flush();
                os.close();
                is.close();
            }
            return "/android" + outFile.getAbsolutePath();
        } catch (Throwable t) {
            return null;
        }
    }

    private static String findFirmwareMemoryMap() {
        String[] dirs = new String[]{
                "/system/etc/memmap",
                "/android/system/etc/memmap",
                "/system/lib",
                "/android/system/lib"
        };
        for (String d : dirs) {
            File dir = new File(d);
            if (!dir.exists() || !dir.isDirectory()) continue;
            String[] names = dir.list();
            if (names == null) continue;
            Arrays.sort(names);
            String best = null;
            for (String n : names) {
                if (n.contains("PictureEffectPlus") && n.endsWith(".so")) {
                    best = n;
                }
            }
            if (best != null) {
                String prefix = d.startsWith("/android") ? d : ("/android" + d);
                return prefix + "/" + best;
            }
        }
        return null;
    }

    private void handleSequence(CameraSequence.RawData raw, CameraSequence seq, Callback cb) {
        if (raw == null) {
            try { seq.setReleaseLock(false); } catch (Throwable ignored) {}
            cb.onHwFinished(false, "HW err: null raw", "HW onShutterSequence null raw");
            return;
        }

        CameraSequence.DefaultDevelopFilter filter = null;
        boolean rawConsumed = false;
        try {
            long t0 = System.currentTimeMillis();
            cb.onHwStatus("Developing...", null);

            filter = new CameraSequence.DefaultDevelopFilter();
            filter.setSource(raw, true);
            rawConsumed = true;
            filter.setRawFileStoreEnabled(activeTargetMp != 4);
            if (!filter.execute()) {
                throw new IllegalStateException("DefaultDevelopFilter.execute()=false");
            }
            OptimizedImage img = filter.getOutput();
            if (img == null) {
                throw new IllegalStateException("DefaultDevelopFilter.getOutput()=null");
            }
            int outW = img.getWidth();
            int outH = img.getHeight();
            long devMs = System.currentTimeMillis() - t0;
            cb.onHwRawDeveloped();

            LutLoader.LoadedLut lut = cb.getActiveLut();
            int fxFlags = cb.getFxFlags();
            if (activeTargetMp == 4 && outW >= 3200) {
                fxFlags |= (1 << 22);
            }
            long tLut = System.currentTimeMillis();
            int rc = 0;
            if (lut != null) {
                cb.onHwStatus(activeTargetMp == 4 ? "Applying LUT (4MP fast)..." : ("Applying LUT (" + outW + "x" + outH + ")..."),
                        "HW dev=" + outW + "x" + outH + " target=" + activeTargetMp + "MP");
                rc = NativeLut.gradeOptimizedImage(img, lut.size, lut.rgb8, lut.lutHash, fxFlags);
            }
            long lutMs = System.currentTimeMillis() - tLut;

            cb.onHwStatus("Saving...", null);
            long tStore = System.currentTimeMillis();
            File prevJpg = ExifTagger.findNewestDcimJpeg();
            seq.storeImage(img, true);
            long storeMs = System.currentTimeMillis() - tStore;
            File savedJpg = ExifTagger.findNewestDcimJpeg();
            if (savedJpg != null && (prevJpg == null || !savedJpg.getAbsolutePath().equals(prevJpg.getAbsolutePath()))) {
                String lutTitle = cb.getActiveLutTitle();
                String desc = (lutTitle != null && lutTitle.length() > 0) ? ("Zrno6 - " + lutTitle) : "Zrno6";
                String comment = (lutTitle != null && lutTitle.length() > 0) ? ("Zrno6 | " + lutTitle) : "Zrno6";
                ExifTagger.patchInPlace(savedJpg, desc, "Zrno6 NEX-6", comment);
            }

            double mp = (activeTargetMp == 4) ? 4.0 : ((outW * (double) outH) / 1000000.0);
            String msg = String.format(Locale.US,
                    "HW %.0fMP Saved! (dev %.1fs + lut %.1fs + save %.1fs)",
                    mp, devMs / 1000.0, lutMs / 1000.0, storeMs / 1000.0);
            String log = "HW " + outW + "x" + outH + " rc=" + rc
                    + " dev=" + devMs + "ms lut=" + lutMs + "ms store=" + storeMs + "ms";
            cb.onHwFinished(rc == 0, msg, log);
        } catch (Throwable t) {
            if (!rawConsumed) {
                try { seq.storeImage(raw, true); } catch (Throwable ignored) {}
            }
            cb.onHwFinished(false, "HW err: " + t.getMessage(), "HW err: " + t.toString());
        } finally {
            if (filter != null) {
                try { filter.release(); } catch (Throwable ignored) {}
            }
            try { seq.setReleaseLock(false); } catch (Throwable ignored) {}
        }
    }
}
