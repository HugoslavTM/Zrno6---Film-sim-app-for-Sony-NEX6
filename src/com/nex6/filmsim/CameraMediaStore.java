package com.nex6.filmsim;

import android.content.ContentResolver;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.os.Environment;
import com.sony.scalar.graphics.AvindexGraphics;
import com.sony.scalar.media.AvindexContentInfo;
import com.sony.scalar.provider.AvindexStore;

import java.io.BufferedOutputStream;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Set;

public class CameraMediaStore {
    public static class PhotoItem {
        public final boolean isFile;
        public final boolean isFilmSim;
        public final File file;         // non-null if file-backed (DCIM or FILMSIM)
        public final long mediaId;      // non-zero if AvindexStore image
        public final String dataPath;   // AvindexStore DATA path
        public final String displayName;
        private volatile long sizeBytes;
        public final long mtime;

        public PhotoItem(File file) {
            this(file, file.lastModified());
        }

        public PhotoItem(File file, long mtime) {
            this.isFile = true;
            File parent = file.getParentFile();
            this.isFilmSim = (parent != null && "FILMSIM".equalsIgnoreCase(parent.getName()));
            this.file = file;
            this.mediaId = 0;
            this.dataPath = file.getAbsolutePath();
            this.displayName = file.getName();
            this.sizeBytes = -1L;
            this.mtime = mtime;
        }

        public PhotoItem(long mediaId, String dataPath, String displayName, long sizeBytes) {
            this.isFile = false;
            this.isFilmSim = false;
            this.file = null;
            this.mediaId = mediaId;
            this.dataPath = dataPath;
            this.displayName = displayName;
            this.sizeBytes = sizeBytes;
            this.mtime = 0L;
        }

        public long getSizeBytes() {
            long sz = sizeBytes;
            if (sz < 0L) {
                sz = (isFile && file != null) ? file.length() : 0L;
                sizeBytes = sz;
            }
            return sz;
        }
    }

    public static File getSdRoot() {
        File root = Environment.getExternalStorageDirectory();
        if (root == null || !root.exists()) root = new File("/mnt/sdcard");
        return root;
    }

    public static File getFilmSimDir() {
        File dir = new File(getSdRoot(), "FILMSIM");
        if (!dir.exists()) dir.mkdirs();
        return dir;
    }

    private static final class DatedFile {
        final File file;
        final long mtime;
        final long dcfOrder;
        DatedFile(File file, long mtime, long dcfOrder) {
            this.file = file;
            this.mtime = mtime;
            this.dcfOrder = dcfOrder;
        }
    }

    private static int extractFolderNum(String name) {
        if (name == null || name.length() < 3) return -1;
        int n = 0;
        for (int i = 0; i < 3; i++) {
            char c = name.charAt(i);
            if (c < '0' || c > '9') return -1;
            n = n * 10 + (c - '0');
        }
        return n;
    }

    private static int extractDcfFileNum(String name) {
        if (name == null) return -1;
        int dot = name.lastIndexOf('.');
        String base = (dot > 0) ? name.substring(0, dot) : name;
        if (base.length() == 8) {
            boolean ok = true;
            int n = 0;
            for (int i = 4; i < 8; i++) {
                char c = base.charAt(i);
                if (c < '0' || c > '9') {
                    ok = false;
                    break;
                }
                n = n * 10 + (c - '0');
            }
            if (ok) return n;
        }
        int end = base.length();
        int start = end;
        while (start > 0 && base.charAt(start - 1) >= '0' && base.charAt(start - 1) <= '9' && (end - start) < 8) {
            start--;
        }
        if (start < end) {
            try {
                return Integer.parseInt(base.substring(start, end));
            } catch (NumberFormatException ignored) {}
        }
        return -1;
    }

    /** Returns unified list of DCIM + FILMSIM JPEGs (newest first), falling back to AvindexStore if empty. */
    public static List<PhotoItem> listPhotos(Context ctx, int limit) {
        List<File> candidateFiles = new ArrayList<File>();
        File sd = getSdRoot();
        int maxDcimCandidates = Math.max(limit * 3, 400);

        // 1. Native DCIM/*/*.JPG (sorted by DCF folder/file number descending so _DSC and DSC0 sort together)
        File dcim = new File(sd, "DCIM");
        File[] dcimDirs = dcim.listFiles();
        if (dcimDirs != null && dcimDirs.length > 0) {
            Arrays.sort(dcimDirs, new Comparator<File>() {
                @Override
                public int compare(File a, File b) {
                    int fb = extractFolderNum(b.getName());
                    int fa = extractFolderNum(a.getName());
                    if (fb != fa) return fb - fa;
                    return b.getName().compareToIgnoreCase(a.getName());
                }
            });
            for (File sub : dcimDirs) {
                if (!sub.isDirectory() || sub.getName().startsWith(".")) continue;
                String[] names = sub.list();
                if (names == null || names.length == 0) continue;
                Arrays.sort(names, new Comparator<String>() {
                    @Override
                    public int compare(String a, String b) {
                        int nb = extractDcfFileNum(b);
                        int na = extractDcfFileNum(a);
                        if (nb != na) return nb - na;
                        return b.compareToIgnoreCase(a);
                    }
                });
                for (String name : names) {
                    if (name.startsWith(".")) continue;
                    String up = name.toUpperCase(Locale.US);
                    if (up.endsWith(".JPG") || up.endsWith(".JPEG")) {
                        candidateFiles.add(new File(sub, name));
                        if (candidateFiles.size() >= maxDcimCandidates) break;
                    }
                }
                if (candidateFiles.size() >= maxDcimCandidates) break;
            }
        }

        // 2. Graded FilmSim photos in /FILMSIM/SIM*.JPG
        File simDir = getFilmSimDir();
        File[] simFiles = simDir.listFiles();
        if (simFiles != null) {
            for (File f : simFiles) {
                if (!f.isFile()) continue;
                String up = f.getName().toUpperCase(Locale.US);
                if (up.startsWith("SIM") && (up.endsWith(".JPG") || up.endsWith(".JPEG"))) {
                    candidateFiles.add(f);
                }
            }
        }

        if (!candidateFiles.isEmpty()) {
            List<DatedFile> dated = new ArrayList<DatedFile>(candidateFiles.size());
            for (File f : candidateFiles) {
                File p = f.getParentFile();
                int fn = (p != null) ? extractFolderNum(p.getName()) : -1;
                int num = extractDcfFileNum(f.getName());
                long dcfOrder = (fn >= 0 && num >= 0) ? (fn * 100000L + num) : -1L;
                dated.add(new DatedFile(f, f.lastModified(), dcfOrder));
            }
            Collections.sort(dated, new Comparator<DatedFile>() {
                @Override
                public int compare(DatedFile a, DatedFile b) {
                    if (Math.abs(b.mtime - a.mtime) > 2000L) {
                        return (b.mtime > a.mtime) ? 1 : -1;
                    }
                    if (b.dcfOrder != a.dcfOrder) {
                        return (b.dcfOrder > a.dcfOrder) ? 1 : -1;
                    }
                    if (b.mtime != a.mtime) return (b.mtime > a.mtime) ? 1 : -1;
                    return b.file.getAbsolutePath().compareToIgnoreCase(a.file.getAbsolutePath());
                }
            });
            List<PhotoItem> result = new ArrayList<PhotoItem>(Math.min(limit, dated.size()));
            for (DatedFile df : dated) {
                if (result.size() >= limit) break;
                result.add(new PhotoItem(df.file, df.mtime));
            }
            return result;
        }

        // 3. Fallback: Native camera photos via Sony AvindexStore
        List<PhotoItem> result = new ArrayList<PhotoItem>();
        Cursor c = null;
        try {
            ContentResolver cr = ctx.getContentResolver();
            Uri uri = AvindexStore.Images.Media.EXTERNAL_CONTENT_URI;
            c = cr.query(
                    uri,
                    new String[]{AvindexStore.Images.Media._ID, AvindexStore.Images.Media.DATA},
                    null,
                    null,
                    AvindexStore.Images.Media.CONTENT_CREATED_UTC_DATE_TIME + " DESC"
            );
            if (c != null) {
                int idCol = c.getColumnIndexOrThrow(AvindexStore.Images.Media._ID);
                int dataCol = c.getColumnIndexOrThrow(AvindexStore.Images.Media.DATA);
                while (c.moveToNext() && result.size() < limit) {
                    long id = c.getLong(idCol);
                    String data = c.getString(dataCol);
                    String name = "DSC" + id + ".JPG";
                    if (data != null && data.length() > 0) {
                        int slash = data.lastIndexOf('/');
                        if (slash >= 0 && slash + 1 < data.length()) {
                            name = data.substring(slash + 1);
                        }
                    }
                    result.add(new PhotoItem(id, data, name, 0));
                }
            }
        } catch (Throwable ignored) {
        } finally {
            if (c != null) try { c.close(); } catch (Throwable ignored) {}
        }

        return result;
    }

    public static byte[] getScreennailBytesById(Context ctx, long mediaId) {
        try {
            ContentResolver cr = ctx.getContentResolver();
            return AvindexStore.Images.Media.getScreennail(
                    cr, AvindexStore.Images.Media.EXTERNAL_CONTENT_URI, mediaId);
        } catch (Throwable t) {
            return null;
        }
    }

    public static byte[] getThumbnailBytes(PhotoItem item) {
        if (item == null) return null;
        if (item.isFile && item.file != null) {
            JpegPreviews pv = readJpegPreviews(item.file, true);
            if (pv != null) {
                return (pv.mpfPreview != null) ? pv.mpfPreview : pv.exifThumb;
            }
            return null;
        }
        try {
            AvindexContentInfo info = AvindexStore.Images.Media.getImageInfo(item.dataPath);
            return info != null ? info.getThumbnail() : null;
        } catch (Throwable t) {
            return null;
        }
    }

    public static class JpegPreviews {
        public byte[] exifThumb;
        public byte[] mpfPreview;
        public int orientation = 1;
    }

    /** Extracts EXIF IFD1 thumbnail, EXIF orientation, and (optionally) Sony CIPA MPF large preview in one pass. */
    public static JpegPreviews readJpegPreviews(File file, boolean wantMpf) {
        JpegPreviews res = new JpegPreviews();
        if (file == null || !file.isFile()) return res;
        RandomAccessFile in = null;
        try {
            in = new RandomAccessFile(file, "r");
            long length = in.length();
            if (length < 4) return res;
            int firstCap = wantMpf ? (128 * 1024) : (32 * 1024);
            int headLen = (int) Math.min(firstCap, length);
            byte[] head = new byte[headLen];
            in.readFully(head);
            if ((head[0] & 0xFF) != 0xFF || (head[1] & 0xFF) != 0xD8) return res;

            long[] mpfFound = parseJpegHead(head, wantMpf, res);
            if (!wantMpf && res.exifThumb == null && length > headLen) {
                int fullCap = (int) Math.min(128 * 1024, length);
                byte[] fullHead = new byte[fullCap];
                System.arraycopy(head, 0, fullHead, 0, headLen);
                in.readFully(fullHead, headLen, fullCap - headLen);
                parseJpegHead(fullHead, false, res);
            }

            if (wantMpf && mpfFound != null) {
                long previewAt = mpfFound[0];
                int previewSize = (int) mpfFound[1];
                if (previewAt >= 0 && previewSize >= 4 && previewSize <= 4 * 1024 * 1024 && previewAt + previewSize <= length) {
                    byte[] jpeg = new byte[previewSize];
                    in.seek(previewAt);
                    in.readFully(jpeg);
                    if ((jpeg[0] & 0xFF) == 0xFF && (jpeg[1] & 0xFF) == 0xD8) {
                        res.mpfPreview = jpeg;
                    }
                }
            }
        } catch (Throwable ignored) {
        } finally {
            if (in != null) try { in.close(); } catch (IOException ignored) {}
        }
        return res;
    }

    private static long[] parseJpegHead(byte[] head, boolean wantMpf, JpegPreviews res) {
        long[] mpfFound = null;
        int at = 2;
        while (at + 4 <= head.length && (head[at] & 0xFF) == 0xFF) {
            int marker = head[at + 1] & 0xFF;
            if (marker == 0xD8 || (marker >= 0xD0 && marker <= 0xD7) || marker == 0x01) {
                at += 2;
                continue;
            }
            if (marker == 0xDA || marker == 0xD9) break;
            int size = u16(head, at + 2, false);
            if (size < 2) break;
            int data = at + 4;
            int end = at + 2 + size;
            if (end > head.length) break;
            if (marker == 0xE1 && startsWithAscii(head, data, end, "Exif\0\0")) {
                parseExifIfds(head, data + 6, end, res);
            } else if (wantMpf && marker == 0xE2 && startsWithAscii(head, data, end, "MPF\0")) {
                long[] found = parseMpfLargeThumb(head, data + 4, end);
                if (found != null) {
                    mpfFound = found;
                }
            }
            at = end;
        }
        return mpfFound;
    }

    /** Extracts Sony's embedded CIPA MPF large thumbnail (1616x1080) and EXIF orientation directly from a JPEG. */
    public static byte[] extractPreviewJpeg(File file, int[] outOrientation) {
        JpegPreviews pv = readJpegPreviews(file, true);
        if (outOrientation != null && outOrientation.length > 0) {
            outOrientation[0] = pv.orientation;
        }
        return (pv.mpfPreview != null) ? pv.mpfPreview : pv.exifThumb;
    }

    private static long[] parseMpfLargeThumb(byte[] b, int tiff, int end) {
        if (tiff + 8 > end) return null;
        boolean little;
        if (b[tiff] == 'I' && b[tiff + 1] == 'I') little = true;
        else if (b[tiff] == 'M' && b[tiff + 1] == 'M') little = false;
        else return null;

        long ifd = u32(b, tiff + 4, little);
        if (ifd < 8 || tiff + ifd + 2 > end) return null;
        int count = u16(b, tiff + (int) ifd, little);
        long best = -1;
        long bestSize = 0;
        int bestRank = 0;
        for (int i = 0; i < count; i++) {
            int entry = tiff + (int) ifd + 2 + 12 * i;
            if (entry + 12 > end) return null;
            if (u16(b, entry, little) != 0xB002) continue;
            long bytes = u32(b, entry + 4, little);
            long values = u32(b, entry + 8, little);
            if (bytes % 16 != 0 || tiff + values + bytes > end) return null;
            int nEntries = (int) (bytes / 16);
            for (int j = 0; j < nEntries; j++) {
                int e = tiff + (int) values + 16 * j;
                int type = (int) (u32(b, e, little) & 0xFFFFFFL);
                long size = u32(b, e + 4, little);
                long offset = u32(b, e + 8, little);
                int rank = (type == 0x010002) ? 3 : ((type == 0x010003) ? 2 : ((type == 0x010001) ? 1 : 0));
                if (j == 0 || offset == 0 || rank == 0 || rank <= bestRank) continue;
                best = tiff + offset;
                bestSize = size;
                bestRank = rank;
            }
        }
        return (best < 0) ? null : new long[]{best, bestSize};
    }

    private static void parseExifIfds(byte[] b, int tiff, int end, JpegPreviews out) {
        if (tiff + 8 > end) return;
        boolean little;
        if (b[tiff] == 'I' && b[tiff + 1] == 'I') little = true;
        else if (b[tiff] == 'M' && b[tiff + 1] == 'M') little = false;
        else return;

        long ifd0 = u32(b, tiff + 4, little);
        if (ifd0 < 8 || tiff + ifd0 + 2 > end) return;
        int count0 = u16(b, tiff + (int) ifd0, little);
        for (int i = 0; i < count0; i++) {
            int entry = tiff + (int) ifd0 + 2 + 12 * i;
            if (entry + 12 > end) return;
            if (u16(b, entry, little) == 0x0112 && u16(b, entry + 2, little) == 3) {
                int val = u16(b, entry + 8, little);
                if (val >= 1 && val <= 8) out.orientation = val;
            }
        }

        int nextPtr = tiff + (int) ifd0 + 2 + 12 * count0;
        if (nextPtr + 4 > end) return;
        long ifd1 = u32(b, nextPtr, little);
        if (ifd1 < 8 || tiff + ifd1 + 2 > end) return;
        int count1 = u16(b, tiff + (int) ifd1, little);
        long thumbOff = -1;
        long thumbLen = 0;
        for (int i = 0; i < count1; i++) {
            int entry = tiff + (int) ifd1 + 2 + 12 * i;
            if (entry + 12 > end) return;
            int tag = u16(b, entry, little);
            if (tag == 0x0201) thumbOff = u32(b, entry + 8, little);
            else if (tag == 0x0202) thumbLen = u32(b, entry + 8, little);
        }
        if (thumbOff > 0 && thumbLen > 128 && thumbLen < 128 * 1024 && tiff + thumbOff + thumbLen <= end) {
            int start = tiff + (int) thumbOff;
            if ((b[start] & 0xFF) == 0xFF && (b[start + 1] & 0xFF) == 0xD8) {
                byte[] thumb = new byte[(int) thumbLen];
                System.arraycopy(b, start, thumb, 0, (int) thumbLen);
                out.exifThumb = thumb;
            }
        }
    }

    private static boolean startsWithAscii(byte[] b, int at, int end, String text) {
        if (at + text.length() > end) return false;
        for (int i = 0; i < text.length(); i++) {
            if (b[at + i] != (byte) text.charAt(i)) return false;
        }
        return true;
    }

    private static int u16(byte[] b, int at, boolean little) {
        int x = b[at] & 0xFF;
        int y = b[at + 1] & 0xFF;
        return little ? ((y << 8) | x) : ((x << 8) | y);
    }

    private static long u32(byte[] b, int at, boolean little) {
        long v = 0;
        for (int i = 0; i < 4; i++) {
            v |= (long) (b[at + (little ? i : (3 - i))] & 0xFF) << (8 * i);
        }
        return v;
    }

    public static byte[] getScreenNailBytes(PhotoItem item) {
        if (item == null || item.isFile) return null;
        try {
            return AvindexGraphics.getScreenNail(item.dataPath);
        } catch (Throwable t) {
            return null;
        }
    }

    public static InputStream openFullStream(Context ctx, PhotoItem item) throws IOException {
        if (item.isFile) {
            return new FileInputStream(item.file);
        }
        ContentResolver cr = ctx.getContentResolver();
        InputStream is = AvindexStore.Images.Media.getJpegImageInputStream(
                cr, AvindexStore.Images.Media.EXTERNAL_CONTENT_URI, item.mediaId);
        if (is != null) return is;
        return AvindexStore.Images.Media.getScreennailInputStream(
                cr, AvindexStore.Images.Media.EXTERNAL_CONTENT_URI, item.mediaId);
    }
}
