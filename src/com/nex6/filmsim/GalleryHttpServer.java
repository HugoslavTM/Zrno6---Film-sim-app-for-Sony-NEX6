package com.nex6.filmsim;

import android.content.Context;
import android.graphics.Bitmap;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.UnsupportedEncodingException;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.ShortBuffer;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class GalleryHttpServer {
    public static final int PORT = 8080;
    private static final int PAGE_SIZE = 24;
    private static final int KEEP_ALIVE_MAX = 32;
    private static final int KEEP_ALIVE_TIMEOUT_MS = 8000;

    private static final ThreadLocal<byte[]> TRANSFER_BUF = new ThreadLocal<byte[]>() {
        @Override
        protected byte[] initialValue() {
            return new byte[32768];
        }
    };

    private final Context appContext;
    private ServerSocket serverSocket;
    private volatile boolean running = false;
    private Thread acceptThread;
    private ExecutorService pool;
    private volatile List<CameraMediaStore.PhotoItem> cachedPhotos;
    private volatile long lastRescanMs = 0L;

    private final LinkedHashMap<String, byte[]> thumbCache = new LinkedHashMap<String, byte[]>(64, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, byte[]> eldest) {
            return size() > 48;
        }
    };

    public GalleryHttpServer(Context context) {
        this.appContext = context.getApplicationContext();
    }

    public void start() throws IOException {
        if (running) return;
        serverSocket = new ServerSocket(PORT);
        pool = Executors.newFixedThreadPool(4);
        running = true;
        acceptThread = new Thread(new Runnable() {
            @Override
            public void run() {
                while (running) {
                    try {
                        final Socket client = serverSocket.accept();
                        ExecutorService p = pool;
                        if (p != null && !p.isShutdown()) {
                            p.execute(new Runnable() {
                                @Override
                                public void run() {
                                    handleClient(client);
                                }
                            });
                        } else {
                            try { client.close(); } catch (IOException ignored) {}
                        }
                    } catch (IOException e) {
                        if (running) {
                            try { Thread.sleep(100); } catch (InterruptedException ignored) {}
                        }
                    }
                }
            }
        });
        acceptThread.start();
    }

    public void stop() {
        running = false;
        cachedPhotos = null;
        if (serverSocket != null) {
            try { serverSocket.close(); } catch (IOException ignored) {}
            serverSocket = null;
        }
        if (pool != null) {
            pool.shutdownNow();
            pool = null;
        }
        synchronized (thumbCache) {
            thumbCache.clear();
        }
    }

    private void handleClient(Socket client) {
        try {
            client.setTcpNoDelay(true);
            client.setSendBufferSize(131072);
            client.setSoTimeout(KEEP_ALIVE_TIMEOUT_MS);
            BufferedReader br = new BufferedReader(new InputStreamReader(client.getInputStream()));
            OutputStream out = client.getOutputStream();

            for (int req = 0; req < KEEP_ALIVE_MAX && running; req++) {
                String requestLine = br.readLine();
                if (requestLine == null || requestLine.length() == 0) {
                    break;
                }
                boolean clientClose = false;
                String line;
                while ((line = br.readLine()) != null && line.length() > 0) {
                    int colon = line.indexOf(':');
                    if (colon > 0 && "connection".equalsIgnoreCase(line.substring(0, colon).trim())) {
                        if ("close".equalsIgnoreCase(line.substring(colon + 1).trim())) {
                            clientClose = true;
                        }
                    }
                }
                boolean keepAlive = !clientClose && (req + 1 < KEEP_ALIVE_MAX);

                String[] parts = requestLine.split(" ");
                String path = parts.length >= 2 ? parts[1] : "/";

                boolean keptOpen;
                if (path.equals("/") || path.startsWith("/?") || path.startsWith("/index")) {
                    int page = parseQueryInt(path, "p", 0);
                    boolean refresh = parseQueryInt(path, "refresh", 0) == 1;
                    if (cachedPhotos == null || page == 0 || refresh) {
                        cachedPhotos = CameraMediaStore.listPhotos(appContext, 200);
                        lastRescanMs = System.currentTimeMillis();
                    }
                    keptOpen = sendHtml(out, buildGalleryHtml(cachedPhotos, page), keepAlive);
                } else if (path.equals("/favicon.ico")) {
                    keptOpen = sendText(out, "404 Not Found", "Not Found", keepAlive);
                } else if (path.startsWith("/thumb?")) {
                    keptOpen = sendThumb(out, resolveItem(path), keepAlive);
                } else if (path.startsWith("/preview?")) {
                    keptOpen = sendPreview(out, resolveItem(path), keepAlive);
                } else if (path.startsWith("/download?")) {
                    keptOpen = sendFile(out, resolveItem(path), true, keepAlive);
                } else if (path.startsWith("/file?")) {
                    keptOpen = sendFile(out, resolveItem(path), false, keepAlive);
                } else {
                    keptOpen = sendText(out, "404 Not Found", "Not Found", keepAlive);
                }
                out.flush();
                if (!keptOpen) break;
            }
            client.close();
        } catch (Throwable ignored) {
            try { client.close(); } catch (IOException ignored2) {}
        }
    }

    private int parseQueryInt(String path, String key, int defVal) {
        int q = path.indexOf('?');
        if (q < 0) return defVal;
        String query = path.substring(q + 1);
        for (String param : query.split("&")) {
            int eq = param.indexOf('=');
            if (eq > 0 && param.substring(0, eq).equals(key)) {
                return parseIntSafe(param.substring(eq + 1));
            }
        }
        return defVal;
    }

    private String parseQueryStr(String path, String key) {
        int q = path.indexOf('?');
        if (q < 0) return null;
        String query = path.substring(q + 1);
        for (String param : query.split("&")) {
            int eq = param.indexOf('=');
            if (eq > 0 && param.substring(0, eq).equals(key)) {
                try {
                    return URLDecoder.decode(param.substring(eq + 1), "UTF-8");
                } catch (UnsupportedEncodingException e) {
                    return param.substring(eq + 1);
                }
            }
        }
        return null;
    }

    private static String urlEnc(String s) {
        if (s == null) return "";
        try {
            return URLEncoder.encode(s, "UTF-8");
        } catch (UnsupportedEncodingException e) {
            return s;
        }
    }

    private int parseIntSafe(String s) {
        try {
            int amp = s.indexOf('&');
            if (amp >= 0) s = s.substring(0, amp);
            return Integer.parseInt(s.trim());
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    private CameraMediaStore.PhotoItem resolveItem(String path) {
        List<CameraMediaStore.PhotoItem> list = cachedPhotos;
        if (list == null) {
            list = CameraMediaStore.listPhotos(appContext, 200);
            cachedPhotos = list;
            lastRescanMs = System.currentTimeMillis();
        }
        String key = parseQueryStr(path, "k");
        if (key != null && key.length() > 0) {
            for (int i = 0; i < list.size(); i++) {
                if (key.equals(list.get(i).dataPath)) return list.get(i);
            }
            long now = System.currentTimeMillis();
            if (now - lastRescanMs > 2000L) {
                list = CameraMediaStore.listPhotos(appContext, 200);
                cachedPhotos = list;
                lastRescanMs = now;
                for (int i = 0; i < list.size(); i++) {
                    if (key.equals(list.get(i).dataPath)) return list.get(i);
                }
            }
            return null;
        }
        int idx = parseQueryInt(path, "i", -1);
        if (idx < 0 || idx >= list.size()) return null;
        return list.get(idx);
    }

    private static String escapeHtml(String s) {
        if (s == null) return "";
        StringBuilder out = new StringBuilder(s.length() + 8);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '&': out.append("&amp;"); break;
                case '<': out.append("&lt;"); break;
                case '>': out.append("&gt;"); break;
                case '"': out.append("&quot;"); break;
                case '\'': out.append("&#39;"); break;
                default: out.append(c); break;
            }
        }
        return out.toString();
    }

    private String buildGalleryHtml(List<CameraMediaStore.PhotoItem> items, int page) {
        int total = items.size();
        int totalPages = Math.max(1, (total + PAGE_SIZE - 1) / PAGE_SIZE);
        if (page < 0) page = 0;
        if (page >= totalPages) page = totalPages - 1;
        int start = page * PAGE_SIZE;
        int end = Math.min(total, start + PAGE_SIZE);

        StringBuilder sb = new StringBuilder();
        String nowTag = String.valueOf(System.currentTimeMillis());
        sb.append("<!doctype html><html><head><meta charset='utf-8'>")
          .append("<meta name='viewport' content='width=device-width,initial-scale=1'>")
          .append("<title>Zrno6 Gallery</title>")
          .append("<style>")
          .append("body{margin:0;padding:12px;background:#181411;color:#f3e9d2;font-family:sans-serif}")
          .append(".hdr{display:flex;justify-content:space-between;align-items:center;margin-bottom:12px;gap:8px}")
          .append("h2{margin:0;font-size:17px;color:#e09f5a}")
          .append(".nav{display:flex;gap:8px;align-items:center;margin:12px 0}")
          .append(".grid{display:grid;grid-template-columns:repeat(auto-fill,minmax(160px,1fr));gap:10px}")
          .append(".card{background:#231d18;border-radius:8px;overflow:hidden;border:1px solid #3a3028}")
          .append(".card img{width:100%;height:120px;object-fit:cover;display:block;background:#000}")
          .append(".meta{padding:8px;font-size:12px;display:flex;justify-content:space-between;align-items:center}")
          .append(".tag{color:#b8a99a;font-size:10px}")
          .append(".btn{background:#e09f5a;color:#181411;text-decoration:none;padding:5px 10px;border-radius:4px;font-weight:bold;font-size:12px}")
          .append(".btn2{background:#3a3028;color:#f3e9d2;text-decoration:none;padding:5px 10px;border-radius:4px;font-size:12px}")
          .append("</style></head><body>")
          .append("<div class='hdr'><h2>Zrno6 Photos (").append(total).append(")</h2>")
          .append("<a class='btn2' href='/?p=0&refresh=1&t=").append(nowTag).append("'>Refresh</a></div>")
          .append("<div class='grid'>");

        for (int i = start; i < end; i++) {
            CameraMediaStore.PhotoItem item = items.get(i);
            String tag = item.isFilmSim ? "SIM" : (item.isFile ? "DCIM" : "CAM");
            long sz = item.getSizeBytes();
            String sizeStr = formatSize(sz);
            String safeName = escapeHtml(item.displayName);
            String q = "i=" + i + "&k=" + urlEnc(item.dataPath) + "&v=" + item.mtime + "_" + sz;
            sb.append("<div class='card'>")
              .append("<a href='/preview?").append(q).append("'>")
              .append("<img loading='lazy' src='/thumb?").append(q).append("' alt='").append(safeName).append("'></a>")
              .append("<div class='meta'><div><div>").append(safeName).append("</div><div class='tag'>").append(tag).append(sizeStr).append("</div></div>")
              .append("<a class='btn' download='").append(safeName).append("' href='/download?").append(q).append("'>Save</a>")
              .append("</div></div>");
        }

        sb.append("</div><div class='nav'>");
        if (page > 0) {
            sb.append("<a class='btn2' href='/?p=").append(page - 1).append("&t=").append(nowTag).append("'>&larr; Prev</a>");
        }
        sb.append("<span class='tag'>Page ").append(page + 1).append("/").append(totalPages).append("</span>");
        if (page + 1 < totalPages) {
            sb.append("<a class='btn' href='/?p=").append(page + 1).append("&t=").append(nowTag).append("'>Next &rarr;</a>");
        }
        sb.append("</div></body></html>");
        return sb.toString();
    }

    private static String formatSize(long bytes) {
        if (bytes <= 0) return "";
        if (bytes >= 1024 * 1024) {
            return String.format(Locale.US, " · %.1f MB", bytes / (1024.0 * 1024.0));
        }
        return String.format(Locale.US, " · %d KB", bytes / 1024);
    }

    private static String connectionHeader(boolean keepAlive) {
        return keepAlive
                ? "Connection: keep-alive\r\nKeep-Alive: timeout=8, max=32\r\n\r\n"
                : "Connection: close\r\n\r\n";
    }

    private boolean sendThumb(OutputStream out, CameraMediaStore.PhotoItem item, boolean keepAlive) throws IOException {
        if (item == null) {
            return sendText(out, "404 Not Found", "Not Found", keepAlive);
        }

        String cacheKey = item.dataPath + "|" + item.mtime + "|" + item.getSizeBytes();
        byte[] tb = null;
        synchronized (thumbCache) {
            tb = thumbCache.get(cacheKey);
        }

        if (tb == null) {
            if (item.isFile && item.file != null) {
                CameraMediaStore.JpegPreviews pv = CameraMediaStore.readJpegPreviews(item.file, false);
                if (pv != null && pv.exifThumb != null && pv.exifThumb.length > 0) {
                    tb = pv.exifThumb;
                } else {
                    tb = buildSmallThumb(item.file.getAbsolutePath());
                }
            } else {
                tb = CameraMediaStore.getThumbnailBytes(item);
            }
            if (tb != null && tb.length > 0) {
                synchronized (thumbCache) {
                    thumbCache.put(cacheKey, tb);
                }
            }
        }

        if (tb != null && tb.length > 0) {
            String hdr = "HTTP/1.1 200 OK\r\nContent-Type: image/jpeg\r\nContent-Length: "
                    + tb.length + "\r\nCache-Control: public, max-age=3600\r\n" + connectionHeader(keepAlive);
            out.write(hdr.getBytes("US-ASCII"));
            out.write(tb);
            return keepAlive;
        }
        return sendFile(out, item, false, keepAlive);
    }

    private static byte[] buildSmallThumb(String path) {
        int[] dims = new int[2];
        short[] px = NativeLut.decodeJpegRgb565(path, 240, 160, dims);
        if (px == null || dims[0] <= 0 || dims[1] <= 0) return null;
        Bitmap bmp = null;
        try {
            bmp = Bitmap.createBitmap(dims[0], dims[1], Bitmap.Config.RGB_565);
            bmp.copyPixelsFromBuffer(ShortBuffer.wrap(px));
            ByteArrayOutputStream baos = new ByteArrayOutputStream(16384);
            bmp.compress(Bitmap.CompressFormat.JPEG, 75, baos);
            return baos.toByteArray();
        } catch (Throwable t) {
            return null;
        } finally {
            if (bmp != null && !bmp.isRecycled()) bmp.recycle();
        }
    }

    private boolean sendPreview(OutputStream out, CameraMediaStore.PhotoItem item, boolean keepAlive) throws IOException {
        if (item == null) {
            return sendText(out, "404 Not Found", "Not Found", keepAlive);
        }
        if (item.isFile && item.file != null) {
            CameraMediaStore.JpegPreviews pv = CameraMediaStore.readJpegPreviews(item.file, true);
            if (pv != null && pv.mpfPreview != null && pv.mpfPreview.length > 0) {
                String hdr = "HTTP/1.1 200 OK\r\nContent-Type: image/jpeg\r\nContent-Length: "
                        + pv.mpfPreview.length + "\r\nCache-Control: public, max-age=3600\r\n" + connectionHeader(keepAlive);
                out.write(hdr.getBytes("US-ASCII"));
                out.write(pv.mpfPreview);
                return keepAlive;
            }
        }
        return sendFile(out, item, false, keepAlive);
    }

    private boolean sendFile(OutputStream out, CameraMediaStore.PhotoItem item, boolean attachment, boolean keepAlive) throws IOException {
        if (item == null) {
            return sendText(out, "404 Not Found", "Not Found", keepAlive);
        }
        InputStream rawIs = CameraMediaStore.openFullStream(appContext, item);
        if (rawIs == null) {
            return sendText(out, "404 Not Found", "Stream unavailable", keepAlive);
        }
        long fileSize = item.getSizeBytes();
        boolean canKeepAlive = keepAlive && (fileSize > 0);
        String disp = attachment ? "attachment" : "inline";
        try {
            StringBuilder hdr = new StringBuilder();
            hdr.append("HTTP/1.1 200 OK\r\nContent-Type: image/jpeg\r\n");
            if (fileSize > 0) {
                hdr.append("Content-Length: ").append(fileSize).append("\r\n");
            }
            hdr.append("Content-Disposition: ").append(disp).append("; filename=\"")
               .append(item.displayName.replace("\"", "_")).append("\"\r\n")
               .append(connectionHeader(canKeepAlive));
            out.write(hdr.toString().getBytes("US-ASCII"));

            byte[] buf = TRANSFER_BUF.get();
            int r;
            while ((r = rawIs.read(buf)) > 0) {
                out.write(buf, 0, r);
            }
            return canKeepAlive;
        } finally {
            rawIs.close();
        }
    }

    private boolean sendHtml(OutputStream out, String html, boolean keepAlive) throws IOException {
        byte[] bytes = html.getBytes("UTF-8");
        String hdr = "HTTP/1.1 200 OK\r\n"
                + "Content-Type: text/html; charset=utf-8\r\n"
                + "Cache-Control: no-store, no-cache, must-revalidate, max-age=0\r\n"
                + "Pragma: no-cache\r\n"
                + "Expires: 0\r\n"
                + "Content-Length: " + bytes.length + "\r\n"
                + connectionHeader(keepAlive);
        out.write(hdr.getBytes("US-ASCII"));
        out.write(bytes);
        return keepAlive;
    }

    private boolean sendText(OutputStream out, String status, String body, boolean keepAlive) throws IOException {
        byte[] bytes = body.getBytes("UTF-8");
        String hdr = "HTTP/1.1 " + status + "\r\nContent-Type: text/plain\r\nContent-Length: "
                + bytes.length + "\r\n" + connectionHeader(keepAlive);
        out.write(hdr.getBytes("US-ASCII"));
        out.write(bytes);
        return keepAlive;
    }
}
