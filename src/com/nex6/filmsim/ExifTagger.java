package com.nex6.filmsim;

import java.io.File;
import java.io.RandomAccessFile;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Locale;

/**
 * Patches Sony's pre-allocated EXIF text slots (ImageDescription, Software, UserComment)
 * in-place so MakerNote and MPF preview offsets remain untouched.
 */
public final class ExifTagger {
    private static final int TAG_IMAGE_DESCRIPTION = 0x010E;
    private static final int TAG_SOFTWARE = 0x0131;
    private static final int TAG_EXIF_IFD = 0x8769;
    private static final int TAG_USER_COMMENT = 0x9286;

    private ExifTagger() {}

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
            int n = 0;
            boolean ok = true;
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

    /** Finds the newest DCF JPEG inside SD/DCIM using folder/file numbers descending. */
    public static File findNewestDcimJpeg() {
        try {
            File dcim = new File(CameraMediaStore.getSdRoot(), "DCIM");
            File[] dirs = dcim.listFiles();
            if (dirs == null || dirs.length == 0) return null;
            Arrays.sort(dirs, new Comparator<File>() {
                @Override
                public int compare(File a, File b) {
                    int fb = extractFolderNum(b.getName());
                    int fa = extractFolderNum(a.getName());
                    if (fb != fa) return fb - fa;
                    return b.getName().compareToIgnoreCase(a.getName());
                }
            });
            for (File sub : dirs) {
                if (!sub.isDirectory() || sub.getName().startsWith(".")) continue;
                String[] names = sub.list();
                if (names == null || names.length == 0) continue;
                String bestName = null;
                int bestNum = -1;
                for (String name : names) {
                    if (name.startsWith(".")) continue;
                    String up = name.toUpperCase(Locale.US);
                    if (!up.endsWith(".JPG") && !up.endsWith(".JPEG")) continue;
                    int num = extractDcfFileNum(name);
                    if (bestName == null || num > bestNum || (num == bestNum && name.compareToIgnoreCase(bestName) > 0)) {
                        bestName = name;
                        bestNum = num;
                    }
                }
                if (bestName != null) {
                    return new File(sub, bestName);
                }
            }
        } catch (Throwable ignored) {}
        return null;
    }

    private static int u16(byte[] buf, int off, boolean le) {
        if (le) return (buf[off] & 0xFF) | ((buf[off + 1] & 0xFF) << 8);
        return ((buf[off] & 0xFF) << 8) | (buf[off + 1] & 0xFF);
    }

    private static int u32(byte[] buf, int off, boolean le) {
        if (le) {
            return (buf[off] & 0xFF)
                    | ((buf[off + 1] & 0xFF) << 8)
                    | ((buf[off + 2] & 0xFF) << 16)
                    | ((buf[off + 3] & 0xFF) << 24);
        }
        return ((buf[off] & 0xFF) << 24)
                | ((buf[off + 1] & 0xFF) << 16)
                | ((buf[off + 2] & 0xFF) << 8)
                | (buf[off + 3] & 0xFF);
    }

    private static void writeAsciiSlot(RandomAccessFile raf, long filePos, int slotLen, String text) throws Exception {
        byte[] out = new byte[slotLen];
        int maxCopy = slotLen - 1;
        int n = Math.min(text.length(), maxCopy);
        for (int i = 0; i < n; i++) {
            char c = text.charAt(i);
            out[i] = (c >= 0x20 && c <= 0x7E) ? (byte) c : (byte) '?';
        }
        raf.seek(filePos);
        raf.write(out);
    }

    private static void writeUserCommentSlot(RandomAccessFile raf, long filePos, int slotLen, String text) throws Exception {
        byte[] out = new byte[slotLen];
        out[0] = 'A'; out[1] = 'S'; out[2] = 'C'; out[3] = 'I'; out[4] = 'I';
        int maxCopy = slotLen - 8;
        int n = Math.min(text.length(), maxCopy);
        for (int i = 0; i < n; i++) {
            char c = text.charAt(i);
            out[8 + i] = (c >= 0x20 && c <= 0x7E) ? (byte) c : (byte) '?';
        }
        raf.seek(filePos);
        raf.write(out);
    }

    /** Patches pre-allocated EXIF text slots in-place without shifting any file offsets. */
    public static boolean patchInPlace(File jpeg, String description, String software, String userComment) {
        if (jpeg == null || !jpeg.exists()) return false;
        RandomAccessFile raf = null;
        try {
            raf = new RandomAccessFile(jpeg, "rw");
            long fileLen = raf.length();
            int headLen = (int) Math.min(65536L, fileLen);
            if (headLen < 32) return false;
            byte[] buf = new byte[headLen];
            raf.readFully(buf);

            if ((buf[0] & 0xFF) != 0xFF || (buf[1] & 0xFF) != 0xD8) return false;
            int at = 2;
            int app1Data = -1;
            int app1End = -1;
            while (at + 4 <= headLen && (buf[at] & 0xFF) == 0xFF) {
                int marker = buf[at + 1] & 0xFF;
                if (marker == 0xD8 || (marker >= 0xD0 && marker <= 0xD7) || marker == 0x01) {
                    at += 2;
                    continue;
                }
                if (marker == 0xDA || marker == 0xD9) break;
                int segLen = ((buf[at + 2] & 0xFF) << 8) | (buf[at + 3] & 0xFF);
                if (segLen < 2) break;
                int data = at + 4;
                int end = at + 2 + segLen;
                if (end > headLen) break;
                if (marker == 0xE1 && data + 14 <= end
                        && buf[data] == 'E' && buf[data + 1] == 'x'
                        && buf[data + 2] == 'i' && buf[data + 3] == 'f'
                        && buf[data + 4] == 0 && buf[data + 5] == 0) {
                    app1Data = data;
                    app1End = end;
                    break;
                }
                at = end;
            }
            if (app1Data < 0) return false;

            int tiffBase = app1Data + 6;
            boolean le;
            if (buf[tiffBase] == 'I' && buf[tiffBase + 1] == 'I') le = true;
            else if (buf[tiffBase] == 'M' && buf[tiffBase + 1] == 'M') le = false;
            else return false;

            if (u16(buf, tiffBase + 2, le) != 0x002A) return false;
            int ifd0Off = u32(buf, tiffBase + 4, le);
            if (ifd0Off < 8 || tiffBase + ifd0Off + 2 > app1End) return false;

            int ifd0Pos = tiffBase + ifd0Off;
            int count0 = u16(buf, ifd0Pos, le);
            int exifIfdOff = -1;
            boolean patchedAny = false;

            for (int i = 0; i < count0; i++) {
                int e = ifd0Pos + 2 + i * 12;
                if (e + 12 > app1End) break;
                int tag = u16(buf, e, le);
                int type = u16(buf, e + 2, le);
                int cnt = u32(buf, e + 4, le);
                int val = u32(buf, e + 8, le);
                if (tag == TAG_EXIF_IFD && cnt == 1) {
                    exifIfdOff = val;
                } else if (tag == TAG_IMAGE_DESCRIPTION && type == 2 && cnt > 4 && description != null) {
                    int slot = tiffBase + val;
                    if (slot >= tiffBase && slot + cnt <= app1End) {
                        writeAsciiSlot(raf, slot, cnt, description);
                        patchedAny = true;
                    }
                } else if (tag == TAG_SOFTWARE && type == 2 && cnt > 4 && software != null) {
                    int slot = tiffBase + val;
                    if (slot >= tiffBase && slot + cnt <= app1End) {
                        writeAsciiSlot(raf, slot, cnt, software);
                        patchedAny = true;
                    }
                }
            }

            if (exifIfdOff > 0 && userComment != null && tiffBase + exifIfdOff + 2 <= app1End) {
                int exifPos = tiffBase + exifIfdOff;
                int countE = u16(buf, exifPos, le);
                for (int i = 0; i < countE; i++) {
                    int e = exifPos + 2 + i * 12;
                    if (e + 12 > app1End) break;
                    int tag = u16(buf, e, le);
                    int type = u16(buf, e + 2, le);
                    int cnt = u32(buf, e + 4, le);
                    int val = u32(buf, e + 8, le);
                    if (tag == TAG_USER_COMMENT && type == 7 && cnt >= 16) {
                        int slot = tiffBase + val;
                        if (slot >= tiffBase && slot + cnt <= app1End) {
                            writeUserCommentSlot(raf, slot, cnt, userComment);
                            patchedAny = true;
                        }
                        break;
                    }
                }
            }
            return patchedAny;
        } catch (Throwable ignored) {
            return false;
        } finally {
            if (raf != null) {
                try { raf.close(); } catch (Throwable ignored) {}
            }
        }
    }
}
