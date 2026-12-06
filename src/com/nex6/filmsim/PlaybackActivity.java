package com.nex6.filmsim;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Matrix;
import android.media.ExifInterface;
import android.os.Bundle;
import android.view.KeyEvent;
import android.view.View;
import android.widget.ImageView;
import android.widget.TextView;
import com.github.ma1co.openmemories.framework.DisplayManager;
import com.sony.scalar.sysutil.ScalarInput;

import java.io.BufferedInputStream;
import java.io.InputStream;
import java.nio.ShortBuffer;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

public class PlaybackActivity extends Activity implements DisplayManager.Listener {
    private static final float[] ZOOM_STEPS = new float[]{1.0f, 2.0f, 3.0f, 4.5f, 6.5f};

    private ImageView imageView;
    private TextView titleText;
    private TextView countText;
    private TextView bottomBar;
    private View topBar;

    private DisplayManager displayManager;
    private float pixelAspect = 1.0f;
    private BatteryMonitor batteryMonitor;
    private String batteryStr = "";
    private final ExecutorService decodeExecutor = Executors.newSingleThreadExecutor();
    private final AtomicInteger loadGen = new AtomicInteger(0);
    private volatile boolean destroyed = false;

    private boolean submitDecode(Runnable r) {
        if (destroyed || isFinishing() || decodeExecutor.isShutdown()) return false;
        try {
            decodeExecutor.submit(r);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private List<CameraMediaStore.PhotoItem> photos = new ArrayList<CameraMediaStore.PhotoItem>();
    private int index = 0;

    private static final class PreviewEntry {
        final Bitmap bitmap;
        final int orientation;
        PreviewEntry(Bitmap bitmap, int orientation) {
            this.bitmap = bitmap;
            this.orientation = orientation;
        }
    }

    private Bitmap displayedBitmap = null;
    private int displayedOrientation = 1;
    private Bitmap zoomHiResBitmap = null;
    private boolean cleanMode = false;
    private int zoomIdx = 0;
    private float panX = 0.5f;
    private float panY = 0.5f;
    private final Matrix zoomMatrix = new Matrix();

    private final Object cacheLock = new Object();
    private final LinkedHashMap<String, PreviewEntry> previewCache = new LinkedHashMap<String, PreviewEntry>(12, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, PreviewEntry> eldest) {
            if (size() <= 5) return false;
            PreviewEntry val = eldest.getValue();
            if (val != null && val.bitmap == displayedBitmap) return false;
            if (val != null && val.bitmap != null && !val.bitmap.isRecycled()) val.bitmap.recycle();
            return true;
        }
    };

    private boolean isCachedBitmap(Bitmap bmp) {
        if (bmp == null) return false;
        synchronized (cacheLock) {
            for (PreviewEntry e : previewCache.values()) {
                if (e != null && e.bitmap == bmp) return true;
            }
        }
        return false;
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_playback);

        imageView = (ImageView) findViewById(R.id.playbackImage);
        titleText = (TextView) findViewById(R.id.playbackTitleText);
        countText = (TextView) findViewById(R.id.playbackCountText);
        topBar = findViewById(R.id.playbackTopBar);
        bottomBar = (TextView) findViewById(R.id.playbackBottomBar);

        batteryMonitor = new BatteryMonitor(this, new BatteryMonitor.Listener() {
            @Override
            public void onBatteryChanged(int percent, boolean charging) {
                batteryStr = BatteryMonitor.formatText(percent, charging);
                updateChrome();
            }
        });

        submitDecode(new Runnable() {
            @Override
            public void run() {
                if (destroyed || isFinishing()) return;
                final List<CameraMediaStore.PhotoItem> found = CameraMediaStore.listPhotos(PlaybackActivity.this, 120);
                if (destroyed || isFinishing()) return;
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        if (destroyed || isFinishing()) return;
                        photos = found;
                        index = 0;
                        showCurrentPhoto();
                    }
                });
            }
        });
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (batteryMonitor != null) batteryMonitor.start();
        displayManager = DisplayManager.create(this);
        displayManager.addListener(this);
        try { displayManager.setColorDepth(DisplayManager.ColorDepth.HIGH); } catch (Throwable ignored) {}
        refreshPixelAspect();
        applyZoomMatrix();
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (batteryMonitor != null) batteryMonitor.stop();
        if (displayManager != null) {
            try { displayManager.setColorDepth(DisplayManager.ColorDepth.LOW); } catch (Throwable ignored) {}
            displayManager.release();
            displayManager = null;
        }
        if (isFinishing()) {
            loadGen.incrementAndGet();
            releaseBitmaps();
        }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        destroyed = true;
        loadGen.incrementAndGet();
        decodeExecutor.shutdownNow();
        releaseBitmaps();
    }

    private void releaseBitmaps() {
        if (imageView != null) {
            imageView.setImageBitmap(null);
        }
        synchronized (cacheLock) {
            for (PreviewEntry e : previewCache.values()) {
                if (e != null && e.bitmap != null && !e.bitmap.isRecycled()) e.bitmap.recycle();
            }
            previewCache.clear();
        }
        if (zoomHiResBitmap != null && !zoomHiResBitmap.isRecycled()) {
            zoomHiResBitmap.recycle();
        }
        zoomHiResBitmap = null;
        if (displayedBitmap != null && !displayedBitmap.isRecycled()) {
            displayedBitmap.recycle();
        }
        displayedBitmap = null;
    }

    @Override
    public void displayChanged(DisplayManager.Display display) {
        if (destroyed || isFinishing()) return;
        refreshPixelAspect();
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                if (destroyed || isFinishing()) return;
                applyZoomMatrix();
            }
        });
    }

    private void refreshPixelAspect() {
        if (displayManager == null) return;
        try {
            DisplayManager.DisplayInfo act = displayManager.getActiveDisplayInfo();
            DisplayManager.DisplayInfo fb = displayManager.getFrameBufferInfo();
            if (act != null && fb != null && act.aspectRatio > 0f && fb.aspectRatio > 0f) {
                float pa = act.aspectRatio / fb.aspectRatio;
                if (pa > 0.5f && pa < 2.5f) {
                    pixelAspect = pa;
                    return;
                }
            }
        } catch (Throwable ignored) {}
        pixelAspect = 1.0f;
    }

    private void showCurrentPhoto() {
        if (photos == null || photos.isEmpty()) {
            titleText.setText("No photos found");
            countText.setText("0/0");
            return;
        }

        zoomIdx = 0;
        panX = 0.5f;
        panY = 0.5f;
        releaseZoomHiRes();

        final CameraMediaStore.PhotoItem item = photos.get(index);
        titleText.setText((item.isFilmSim ? "[SIM] " : "[DCIM] ")
                + item.displayName + formatSize(item.getSizeBytes()));
        updateChrome();

        final int gen = loadGen.incrementAndGet();
        PreviewEntry cached;
        synchronized (cacheLock) {
            cached = previewCache.get(item.dataPath);
        }
        if (cached != null && cached.bitmap != null && !cached.bitmap.isRecycled()) {
            setDisplayedBitmap(cached.bitmap, cached.orientation);
            scheduleNeighborPrefetch(gen, index);
            return;
        }

        submitDecode(new Runnable() {
            @Override
            public void run() {
                if (destroyed || isFinishing() || loadGen.get() != gen) return;

                PreviewEntry sharp = null;
                if (item.isFile && item.file != null) {
                    sharp = decodePreviewEntry(item.file, 640, 480);
                } else {
                    Bitmap rawBmp = decodeNonFileBitmap(item, 640, 480);
                    if (rawBmp != null) sharp = new PreviewEntry(rawBmp, 1);
                }

                if (sharp != null && sharp.bitmap != null && !destroyed && !isFinishing() && loadGen.get() == gen) {
                    final PreviewEntry ready = sharp;
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            if (destroyed || isFinishing() || loadGen.get() != gen) {
                                if (!ready.bitmap.isRecycled()) ready.bitmap.recycle();
                                return;
                            }
                            synchronized (cacheLock) {
                                previewCache.put(item.dataPath, ready);
                            }
                            setDisplayedBitmap(ready.bitmap, ready.orientation);
                        }
                    });
                    scheduleNeighborPrefetch(gen, index);
                } else if (sharp != null && sharp.bitmap != null) {
                    if (!sharp.bitmap.isRecycled()) sharp.bitmap.recycle();
                } else if (!destroyed && !isFinishing() && loadGen.get() == gen) {
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            if (!destroyed && !isFinishing() && loadGen.get() == gen) {
                                titleText.setText("Failed to load: " + item.displayName);
                            }
                        }
                    });
                }
            }
        });
    }

    private void scheduleNeighborPrefetch(final int gen, final int centerIdx) {
        if (photos == null || photos.size() <= 1) return;
        final int n = photos.size();
        final int[] offsets = new int[]{1, -1};
        for (int off : offsets) {
            final int ni = (centerIdx + off + n) % n;
            final CameraMediaStore.PhotoItem nItem = photos.get(ni);
            if (!nItem.isFile || nItem.file == null) continue;
            synchronized (cacheLock) {
                if (previewCache.get(nItem.dataPath) != null) continue;
            }

            submitDecode(new Runnable() {
                @Override
                public void run() {
                    if (destroyed || isFinishing() || loadGen.get() != gen) return;
                    synchronized (cacheLock) {
                        if (previewCache.get(nItem.dataPath) != null) return;
                    }
                    final PreviewEntry ready = decodePreviewEntry(nItem.file, 640, 480);
                    if (ready != null && ready.bitmap != null) {
                        if (destroyed || isFinishing() || loadGen.get() != gen) {
                            if (!ready.bitmap.isRecycled()) ready.bitmap.recycle();
                            return;
                        }
                        runOnUiThread(new Runnable() {
                            @Override
                            public void run() {
                                boolean stored = false;
                                if (!destroyed && !isFinishing() && loadGen.get() == gen) {
                                    synchronized (cacheLock) {
                                        if (previewCache.get(nItem.dataPath) == null) {
                                            previewCache.put(nItem.dataPath, ready);
                                            stored = true;
                                        }
                                    }
                                }
                                if (!stored && !ready.bitmap.isRecycled()) {
                                    ready.bitmap.recycle();
                                }
                            }
                        });
                    }
                }
            });
        }
    }

    private void setDisplayedBitmap(Bitmap bmp, int orientation) {
        Bitmap old = displayedBitmap;
        displayedBitmap = bmp;
        displayedOrientation = orientation;
        imageView.setImageBitmap(bmp);
        applyZoomMatrix();
        if (old != null && old != bmp && old != zoomHiResBitmap && !isCachedBitmap(old)) {
            if (!old.isRecycled()) old.recycle();
        }
    }

    private void releaseZoomHiRes() {
        Bitmap oldHi = zoomHiResBitmap;
        zoomHiResBitmap = null;
        if (oldHi != null && oldHi != displayedBitmap && !isCachedBitmap(oldHi)) {
            if (!oldHi.isRecycled()) oldHi.recycle();
        }
    }

    private void enterZoom() {
        if (photos == null || photos.isEmpty() || displayedBitmap == null) return;
        zoomIdx = 1;
        panX = 0.5f;
        panY = 0.5f;
        applyZoomMatrix();
        updateChrome();
        requestHiResForZoom();
    }

    private void exitZoom() {
        if (zoomIdx == 0) return;
        zoomIdx = 0;
        panX = 0.5f;
        panY = 0.5f;
        CameraMediaStore.PhotoItem item = photos.get(index);
        PreviewEntry cached;
        synchronized (cacheLock) {
            cached = previewCache.get(item.dataPath);
        }
        if (cached != null && cached.bitmap != null && !cached.bitmap.isRecycled() && displayedBitmap != cached.bitmap) {
            setDisplayedBitmap(cached.bitmap, cached.orientation);
        } else {
            applyZoomMatrix();
        }
        releaseZoomHiRes();
        updateChrome();
    }

    private void stepZoom(int delta) {
        if (zoomIdx == 0) {
            if (delta > 0) enterZoom();
            return;
        }
        int next = zoomIdx + delta;
        if (next <= 0) {
            exitZoom();
            return;
        }
        if (next >= ZOOM_STEPS.length) next = ZOOM_STEPS.length - 1;
        if (next != zoomIdx) {
            zoomIdx = next;
            applyZoomMatrix();
            updateChrome();
        }
    }

    private void pan(int dx, int dy) {
        if (zoomIdx == 0 || displayedBitmap == null) return;
        int vw = imageView.getWidth();
        int vh = imageView.getHeight();
        if (vw <= 0 || vh <= 0) return;
        int bw = displayedBitmap.getWidth();
        int bh = displayedBitmap.getHeight();
        if (bw <= 0 || bh <= 0) return;
        boolean swapAxes = (displayedOrientation == 6 || displayedOrientation == 8
                || displayedOrientation == 5 || displayedOrientation == 7);
        int rw = swapAxes ? bh : bw;
        int rh = swapAxes ? bw : bh;

        float pa = (pixelAspect > 0.5f && pixelAspect < 2.5f) ? pixelAspect : 1.0f;
        float baseScaleY = Math.min((vw * pa) / rw, (float) vh / rh);
        float scaleY = baseScaleY * ZOOM_STEPS[zoomIdx];
        float scaleX = scaleY / pa;
        float sw = rw * scaleX;
        float sh = rh * scaleY;
        if (sw > vw) panX += (dx * 0.25f * vw) / sw;
        if (sh > vh) panY += (dy * 0.25f * vh) / sh;
        if (panX < 0f) panX = 0f; else if (panX > 1f) panX = 1f;
        if (panY < 0f) panY = 0f; else if (panY > 1f) panY = 1f;
        applyZoomMatrix();
    }

    private void applyZoomMatrix() {
        if (displayedBitmap == null || displayedBitmap.isRecycled()) return;
        int vw = imageView.getWidth();
        int vh = imageView.getHeight();
        if (vw <= 0 || vh <= 0) {
            imageView.post(new Runnable() {
                @Override
                public void run() {
                    applyZoomMatrix();
                }
            });
            return;
        }
        int bw = displayedBitmap.getWidth();
        int bh = displayedBitmap.getHeight();
        if (bw <= 0 || bh <= 0) return;

        zoomMatrix.reset();
        int rw = bw;
        int rh = bh;
        switch (displayedOrientation) {
            case 2:
                zoomMatrix.postScale(-1f, 1f);
                zoomMatrix.postTranslate(bw, 0f);
                break;
            case 3:
                zoomMatrix.postRotate(180f);
                zoomMatrix.postTranslate(bw, bh);
                break;
            case 4:
                zoomMatrix.postScale(1f, -1f);
                zoomMatrix.postTranslate(0f, bh);
                break;
            case 5:
                zoomMatrix.postRotate(90f);
                zoomMatrix.postScale(-1f, 1f);
                zoomMatrix.postTranslate(0f, 0f);
                rw = bh;
                rh = bw;
                break;
            case 6:
                zoomMatrix.postRotate(90f);
                zoomMatrix.postTranslate(bh, 0f);
                rw = bh;
                rh = bw;
                break;
            case 7:
                zoomMatrix.postRotate(270f);
                zoomMatrix.postScale(-1f, 1f);
                zoomMatrix.postTranslate(bh, bw);
                rw = bh;
                rh = bw;
                break;
            case 8:
                zoomMatrix.postRotate(270f);
                zoomMatrix.postTranslate(0f, bw);
                rw = bh;
                rh = bw;
                break;
            default:
                break;
        }

        float pa = (pixelAspect > 0.5f && pixelAspect < 2.5f) ? pixelAspect : 1.0f;
        float baseScaleY = Math.min((vw * pa) / rw, (float) vh / rh);
        float scaleY = baseScaleY * ZOOM_STEPS[zoomIdx];
        float scaleX = scaleY / pa;
        float sw = rw * scaleX;
        float sh = rh * scaleY;

        float tx;
        if (sw <= vw) {
            tx = (vw - sw) * 0.5f;
        } else {
            tx = (vw * 0.5f) - panX * sw;
            float minTx = vw - sw;
            if (tx < minTx) tx = minTx;
            if (tx > 0f) tx = 0f;
            panX = ((vw * 0.5f) - tx) / sw;
        }

        float ty;
        if (sh <= vh) {
            ty = (vh - sh) * 0.5f;
        } else {
            ty = (vh * 0.5f) - panY * sh;
            float minTy = vh - sh;
            if (ty < minTy) ty = minTy;
            if (ty > 0f) ty = 0f;
            panY = ((vh * 0.5f) - ty) / sh;
        }

        zoomMatrix.postScale(scaleX, scaleY);
        zoomMatrix.postTranslate(tx, ty);
        imageView.setImageMatrix(zoomMatrix);
    }

    private void requestHiResForZoom() {
        if (photos == null || photos.isEmpty() || zoomHiResBitmap != null) return;
        final CameraMediaStore.PhotoItem item = photos.get(index);
        if (!item.isFile || item.file == null) return;
        final int gen = loadGen.get();

        submitDecode(new Runnable() {
            @Override
            public void run() {
                if (destroyed || isFinishing() || loadGen.get() != gen || zoomIdx == 0) return;
                final PreviewEntry ready = decodePreviewEntry(item.file, 1280, 960);
                if (ready == null || ready.bitmap == null) return;
                if (destroyed || isFinishing() || loadGen.get() != gen || zoomIdx == 0) {
                    if (!ready.bitmap.isRecycled()) ready.bitmap.recycle();
                    return;
                }
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        if (destroyed || isFinishing() || loadGen.get() != gen || zoomIdx == 0) {
                            if (!ready.bitmap.isRecycled()) ready.bitmap.recycle();
                            return;
                        }
                        zoomHiResBitmap = ready.bitmap;
                        setDisplayedBitmap(ready.bitmap, ready.orientation);
                    }
                });
            }
        });
    }

    private void updateChrome() {
        if (photos == null || photos.isEmpty()) return;
        String bat = (batteryStr != null && batteryStr.length() > 0) ? (" · " + batteryStr) : "";
        if (zoomIdx > 0) {
            countText.setText(String.format(Locale.US, "%d/%d · %.1fx%s", index + 1, photos.size(), ZOOM_STEPS[zoomIdx], bat));
            bottomBar.setText("Wheel: Zoom · Up/Dn/Lt/Rt: Pan · OK: Reset · Play: Camera");
        } else {
            countText.setText((index + 1) + "/" + photos.size() + bat);
            bottomBar.setText("Dial/Lt-Rt: Scroll · OK: Zoom · Up: Clean · Play/Menu: Back");
        }
    }

    private void toggleCleanMode() {
        cleanMode = !cleanMode;
        int vis = cleanMode ? View.GONE : View.VISIBLE;
        if (topBar != null) topBar.setVisibility(vis);
        if (bottomBar != null) bottomBar.setVisibility(vis);
    }

    private static PreviewEntry decodePreviewEntry(java.io.File file, int reqW, int reqH) {
        if (file == null) return null;
        int[] info = new int[3];
        short[] pixels = NativeLut.decodePhotoPreviewRgb565(file.getAbsolutePath(), reqW, reqH, info);
        if (pixels == null || info[0] <= 0 || info[1] <= 0) return null;
        try {
            Bitmap bmp = Bitmap.createBitmap(info[0], info[1], Bitmap.Config.RGB_565);
            bmp.copyPixelsFromBuffer(ShortBuffer.wrap(pixels));
            return new PreviewEntry(bmp, info[2]);
        } catch (Throwable t) {
            return null;
        }
    }

    private Bitmap decodeNonFileBitmap(CameraMediaStore.PhotoItem item, int reqW, int reqH) {
        try {
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inPreferredConfig = Bitmap.Config.RGB_565;
            Bitmap rawBmp = null;
            byte[] screen = CameraMediaStore.getScreennailBytesById(this, item.mediaId);
            if (screen == null || screen.length == 0) {
                screen = CameraMediaStore.getThumbnailBytes(item);
            }
            if (screen != null && screen.length > 0) {
                opts.inJustDecodeBounds = true;
                BitmapFactory.decodeByteArray(screen, 0, screen.length, opts);
                opts.inSampleSize = calcSampleSize(opts.outWidth, opts.outHeight, reqW, reqH);
                opts.inJustDecodeBounds = false;
                rawBmp = BitmapFactory.decodeByteArray(screen, 0, screen.length, opts);
            }
            if (rawBmp == null) {
                InputStream is = null;
                try {
                    is = CameraMediaStore.openFullStream(this, item);
                    if (is != null) {
                        opts.inJustDecodeBounds = false;
                        opts.inSampleSize = 8;
                        rawBmp = BitmapFactory.decodeStream(new BufferedInputStream(is, 65536), null, opts);
                    }
                } finally {
                    if (is != null) try { is.close(); } catch (Throwable ignored) {}
                }
            }
            return rawBmp;
        } catch (Throwable t) {
            return null;
        }
    }

    private static String formatSize(long bytes) {
        if (bytes <= 0) return "";
        if (bytes >= 1024 * 1024) {
            return String.format(Locale.US, " (%.1fMB)", bytes / (1024.0 * 1024.0));
        }
        return String.format(Locale.US, " (%dKB)", bytes / 1024);
    }

    private static int calcSampleSize(int w, int h, int reqW, int reqH) {
        int inSample = 1;
        while (w > 0 && h > 0 && ((w / inSample) > reqW * 2 || (h / inSample) > reqH * 2)) {
            inSample *= 2;
        }
        return Math.max(1, inSample);
    }

    private void step(int delta) {
        if (photos == null || photos.isEmpty()) return;
        int n = photos.size();
        index = (index + delta + n) % n;
        showCurrentPhoto();
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        int scan = event.getScanCode();
        if (zoomIdx > 0) {
            switch (scan) {
                case ScalarInput.ISV_DIAL_1_CLOCKWISE:
                case ScalarInput.ISV_DIAL_2_CLOCKWISE:
                case ScalarInput.ISV_DIAL_3_CLOCKWISE:
                case ScalarInput.ISV_DIAL_KURU_CLOCKWISE:
                    stepZoom(1);
                    return true;
                case ScalarInput.ISV_DIAL_1_COUNTERCW:
                case ScalarInput.ISV_DIAL_2_COUNTERCW:
                case ScalarInput.ISV_DIAL_3_COUNTERCW:
                case ScalarInput.ISV_DIAL_KURU_COUNTERCW:
                    stepZoom(-1);
                    return true;
                case ScalarInput.ISV_KEY_LEFT:
                    pan(-1, 0);
                    return true;
                case ScalarInput.ISV_KEY_RIGHT:
                    pan(1, 0);
                    return true;
                case ScalarInput.ISV_KEY_UP:
                    pan(0, -1);
                    return true;
                case ScalarInput.ISV_KEY_DOWN:
                    pan(0, 1);
                    return true;
                case ScalarInput.ISV_KEY_ENTER:
                case ScalarInput.ISV_KEY_MENU:
                case ScalarInput.ISV_KEY_SK1:
                case ScalarInput.ISV_KEY_DELETE:
                case ScalarInput.ISV_KEY_SK2:
                    exitZoom();
                    return true;
                case ScalarInput.ISV_KEY_PLAY:
                    if (event.getRepeatCount() > 0) return true;
                    finish();
                    return true;
            }
            if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT) { pan(-1, 0); return true; }
            if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) { pan(1, 0); return true; }
            if (keyCode == KeyEvent.KEYCODE_DPAD_UP) { pan(0, -1); return true; }
            if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN) { pan(0, 1); return true; }
            if (keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_BACK || keyCode == KeyEvent.KEYCODE_MENU) {
                exitZoom();
                return true;
            }
            return super.onKeyDown(keyCode, event);
        }

        switch (scan) {
            case ScalarInput.ISV_KEY_LEFT:
            case ScalarInput.ISV_DIAL_1_COUNTERCW:
            case ScalarInput.ISV_DIAL_2_COUNTERCW:
            case ScalarInput.ISV_DIAL_3_COUNTERCW:
            case ScalarInput.ISV_DIAL_KURU_COUNTERCW:
                step(1);
                return true;
            case ScalarInput.ISV_KEY_RIGHT:
            case ScalarInput.ISV_DIAL_1_CLOCKWISE:
            case ScalarInput.ISV_DIAL_2_CLOCKWISE:
            case ScalarInput.ISV_DIAL_3_CLOCKWISE:
            case ScalarInput.ISV_DIAL_KURU_CLOCKWISE:
                step(-1);
                return true;
            case ScalarInput.ISV_KEY_ENTER:
                enterZoom();
                return true;
            case ScalarInput.ISV_KEY_UP:
                toggleCleanMode();
                return true;
            case ScalarInput.ISV_KEY_PLAY:
            case ScalarInput.ISV_KEY_MENU:
            case ScalarInput.ISV_KEY_SK1:
            case ScalarInput.ISV_KEY_DELETE:
            case ScalarInput.ISV_KEY_SK2:
                if (event.getRepeatCount() > 0) return true;
                finish();
                return true;
        }
        if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT) { step(1); return true; }
        if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) { step(-1); return true; }
        if (keyCode == KeyEvent.KEYCODE_DPAD_UP) { toggleCleanMode(); return true; }
        if (keyCode == KeyEvent.KEYCODE_DPAD_CENTER) { enterZoom(); return true; }
        if (keyCode == KeyEvent.KEYCODE_BACK || keyCode == KeyEvent.KEYCODE_MENU) {
            if (event.getRepeatCount() > 0) return true;
            finish();
            return true;
        }
        return super.onKeyDown(keyCode, event);
    }

    @Override
    public boolean onKeyUp(int keyCode, KeyEvent event) {
        int scan = event.getScanCode();
        switch (scan) {
            case ScalarInput.ISV_KEY_PLAY:
            case ScalarInput.ISV_KEY_MENU:
            case ScalarInput.ISV_KEY_SK1:
            case ScalarInput.ISV_KEY_DELETE:
            case ScalarInput.ISV_KEY_SK2:
                return true;
        }
        if (keyCode == KeyEvent.KEYCODE_BACK || keyCode == KeyEvent.KEYCODE_MENU) {
            return true;
        }
        return super.onKeyUp(keyCode, event);
    }
}
