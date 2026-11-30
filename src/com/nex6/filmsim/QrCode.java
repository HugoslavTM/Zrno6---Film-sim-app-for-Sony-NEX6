package com.nex6.filmsim;

import android.graphics.Bitmap;
import android.graphics.Color;

import java.io.UnsupportedEncodingException;

/**
 * Pure-Java QR Code generator (Byte mode, Error Correction Level L, Versions 1..6).
 * Supports up to 134 UTF-8 bytes (plenty for Wi-Fi credentials and local URLs).
 */
public class QrCode {
    private static final int[] DATA_CODEWORDS_L = {0, 19, 34, 55, 80, 108, 136};
    private static final int[] EC_CODEWORDS_L = {0, 7, 10, 15, 20, 26, 18};
    private static final int[] NUM_BLOCKS_L = {0, 1, 1, 1, 1, 1, 2};
    private static final int[] ALIGN_POS = {0, 0, 18, 22, 26, 30, 34};

    public static Bitmap toBitmap(String text, int targetPx) {
        byte[] utf8;
        try {
            utf8 = text.getBytes("UTF-8");
        } catch (UnsupportedEncodingException e) {
            utf8 = text.getBytes();
        }
        int ver = chooseVersion(utf8.length);
        if (ver < 0) return null;

        int size = ver * 4 + 17;
        boolean[][] modules = new boolean[size][size];
        boolean[][] isFunction = new boolean[size][size];

        drawFunctionPatterns(ver, size, modules, isFunction);
        byte[] rawCodewords = encodeData(ver, utf8);
        byte[] allCodewords = addEccAndInterleave(ver, rawCodewords);
        drawCodewords(size, modules, isFunction, allCodewords);

        int bestMask = 0;
        int bestPenalty = Integer.MAX_VALUE;
        for (int mask = 0; mask < 8; mask++) {
            applyMask(size, modules, isFunction, mask);
            drawFormatBits(size, modules, isFunction, mask);
            int p = getPenaltyScore(size, modules);
            if (p < bestPenalty) {
                bestPenalty = p;
                bestMask = mask;
            }
            applyMask(size, modules, isFunction, mask);
        }
        applyMask(size, modules, isFunction, bestMask);
        drawFormatBits(size, modules, isFunction, bestMask);

        int quiet = 3;
        int totalMods = size + quiet * 2;
        int scale = Math.max(2, targetPx / totalMods);
        int imgSize = totalMods * scale;
        Bitmap bmp = Bitmap.createBitmap(imgSize, imgSize, Bitmap.Config.RGB_565);
        int[] row = new int[imgSize];
        for (int y = 0; y < imgSize; y++) {
            int my = y / scale - quiet;
            for (int x = 0; x < imgSize; x++) {
                int mx = x / scale - quiet;
                boolean dark = (mx >= 0 && mx < size && my >= 0 && my < size) && modules[my][mx];
                row[x] = dark ? Color.BLACK : Color.WHITE;
            }
            bmp.setPixels(row, 0, imgSize, 0, y, imgSize, 1);
        }
        return bmp;
    }

    private static int chooseVersion(int byteLen) {
        for (int v = 1; v <= 6; v++) {
            int capBits = DATA_CODEWORDS_L[v] * 8;
            // 4-bit mode + 8-bit length + data*8
            if (12 + byteLen * 8 <= capBits) return v;
        }
        return -1;
    }

    private static byte[] encodeData(int ver, byte[] data) {
        int capBytes = DATA_CODEWORDS_L[ver];
        int[] bits = new int[capBytes * 8];
        int pos = 0;

        pos = appendBits(bits, pos, 0x4, 4); // Byte mode
        pos = appendBits(bits, pos, data.length, 8);
        for (byte b : data) {
            pos = appendBits(bits, pos, b & 0xFF, 8);
        }
        int rem = Math.min(4, capBytes * 8 - pos);
        pos = appendBits(bits, pos, 0, rem);
        while ((pos & 7) != 0) bits[pos++] = 0;

        byte[] out = new byte[capBytes];
        for (int i = 0; i < pos / 8; i++) {
            int val = 0;
            for (int b = 0; b < 8; b++) val = (val << 1) | bits[i * 8 + b];
            out[i] = (byte) val;
        }
        int padIdx = pos / 8;
        boolean alt = false;
        while (padIdx < capBytes) {
            out[padIdx++] = (byte) (alt ? 0x11 : 0xEC);
            alt = !alt;
        }
        return out;
    }

    private static int appendBits(int[] bits, int pos, int val, int len) {
        for (int i = len - 1; i >= 0; i--) {
            bits[pos++] = (val >>> i) & 1;
        }
        return pos;
    }

    private static byte[] addEccAndInterleave(int ver, byte[] data) {
        int numBlocks = NUM_BLOCKS_L[ver];
        int ecLen = EC_CODEWORDS_L[ver];
        int blockDataLen = data.length / numBlocks;
        byte[][] blocks = new byte[numBlocks][blockDataLen];
        byte[][] eccs = new byte[numBlocks][ecLen];
        int[] divisor = rsComputeDivisor(ecLen);

        for (int i = 0; i < numBlocks; i++) {
            System.arraycopy(data, i * blockDataLen, blocks[i], 0, blockDataLen);
            eccs[i] = rsComputeRemainder(blocks[i], divisor);
        }

        byte[] res = new byte[data.length + numBlocks * ecLen];
        int k = 0;
        for (int j = 0; j < blockDataLen; j++) {
            for (int i = 0; i < numBlocks; i++) res[k++] = blocks[i][j];
        }
        for (int j = 0; j < ecLen; j++) {
            for (int i = 0; i < numBlocks; i++) res[k++] = eccs[i][j];
        }
        return res;
    }

    private static int[] rsComputeDivisor(int degree) {
        int[] result = new int[degree];
        result[degree - 1] = 1;
        int root = 1;
        for (int i = 0; i < degree; i++) {
            for (int j = 0; j < degree; j++) {
                result[j] = rsMultiply(result[j], root);
                if (j + 1 < degree) result[j] ^= result[j + 1];
            }
            root = rsMultiply(root, 0x02);
        }
        return result;
    }

    private static byte[] rsComputeRemainder(byte[] data, int[] divisor) {
        int[] rem = new int[divisor.length];
        for (byte b : data) {
            int factor = (b & 0xFF) ^ rem[0];
            System.arraycopy(rem, 1, rem, 0, rem.length - 1);
            rem[rem.length - 1] = 0;
            for (int i = 0; i < rem.length; i++) {
                rem[i] ^= rsMultiply(divisor[i], factor);
            }
        }
        byte[] out = new byte[rem.length];
        for (int i = 0; i < rem.length; i++) out[i] = (byte) rem[i];
        return out;
    }

    private static int rsMultiply(int x, int y) {
        int z = 0;
        for (int i = 7; i >= 0; i--) {
            z = (z << 1) ^ ((z >>> 7) * 0x11D);
            z ^= ((y >>> i) & 1) * x;
        }
        return z;
    }

    private static void drawFunctionPatterns(int ver, int size, boolean[][] mod, boolean[][] fn) {
        for (int i = 0; i < size; i++) {
            setFn(mod, fn, 6, i, i % 2 == 0);
            setFn(mod, fn, i, 6, i % 2 == 0);
        }
        drawFinder(mod, fn, size, 3, 3);
        drawFinder(mod, fn, size, size - 4, 3);
        drawFinder(mod, fn, size, 3, size - 4);

        if (ver >= 2) {
            int ap = ALIGN_POS[ver];
            drawAlignment(mod, fn, ap, ap);
        }
        // Reserve format info + dark module
        for (int i = 0; i <= 8; i++) {
            if (i != 6) {
                setFn(mod, fn, 8, i, false);
                setFn(mod, fn, i, 8, false);
            }
        }
        for (int i = size - 8; i < size; i++) {
            setFn(mod, fn, 8, i, false);
            setFn(mod, fn, i, 8, false);
        }
        setFn(mod, fn, 8, size - 8, true); // Dark module
    }

    private static void drawFinder(boolean[][] mod, boolean[][] fn, int size, int cx, int cy) {
        for (int dy = -4; dy <= 4; dy++) {
            for (int dx = -4; dx <= 4; dx++) {
                int x = cx + dx, y = cy + dy;
                if (x >= 0 && x < size && y >= 0 && y < size) {
                    int dist = Math.max(Math.abs(dx), Math.abs(dy));
                    setFn(mod, fn, x, y, dist != 2 && dist != 4);
                }
            }
        }
    }

    private static void drawAlignment(boolean[][] mod, boolean[][] fn, int cx, int cy) {
        for (int dy = -2; dy <= 2; dy++) {
            for (int dx = -2; dx <= 2; dx++) {
                int dist = Math.max(Math.abs(dx), Math.abs(dy));
                setFn(mod, fn, cx + dx, cy + dy, dist != 1);
            }
        }
    }

    private static void setFn(boolean[][] mod, boolean[][] fn, int x, int y, boolean dark) {
        mod[y][x] = dark;
        fn[y][x] = true;
    }

    private static void drawCodewords(int size, boolean[][] mod, boolean[][] fn, byte[] data) {
        int bitIdx = 0;
        int totalBits = data.length * 8;
        for (int right = size - 1; right >= 1; right -= 2) {
            if (right == 6) right = 5;
            for (int vert = 0; vert < size; vert++) {
                for (int j = 0; j < 2; j++) {
                    int x = right - j;
                    boolean upward = ((right + 1) & 2) == 0;
                    int y = upward ? (size - 1 - vert) : vert;
                    if (!fn[y][x] && bitIdx < totalBits) {
                        int b = (data[bitIdx >>> 3] >>> (7 - (bitIdx & 7))) & 1;
                        mod[y][x] = (b == 1);
                        bitIdx++;
                    }
                }
            }
        }
    }

    private static void applyMask(int size, boolean[][] mod, boolean[][] fn, int mask) {
        for (int y = 0; y < size; y++) {
            for (int x = 0; x < size; x++) {
                if (fn[y][x]) continue;
                boolean inv;
                switch (mask) {
                    case 0: inv = (x + y) % 2 == 0; break;
                    case 1: inv = y % 2 == 0; break;
                    case 2: inv = x % 3 == 0; break;
                    case 3: inv = (x + y) % 3 == 0; break;
                    case 4: inv = (x / 3 + y / 2) % 2 == 0; break;
                    case 5: inv = (x * y) % 2 + (x * y) % 3 == 0; break;
                    case 6: inv = ((x * y) % 2 + (x * y) % 3) % 2 == 0; break;
                    default: inv = ((x + y) % 2 + (x * y) % 3) % 2 == 0; break;
                }
                if (inv) mod[y][x] = !mod[y][x];
            }
        }
    }

    private static void drawFormatBits(int size, boolean[][] mod, boolean[][] fn, int mask) {
        // EC Level L = 01
        int data = (1 << 3) | mask;
        int rem = data;
        for (int i = 0; i < 10; i++) rem = (rem << 1) ^ ((rem >>> 9) * 0x537);
        int bits = ((data << 10) | rem) ^ 0x5412;

        for (int i = 0; i <= 5; i++) setFn(mod, fn, 8, i, ((bits >>> i) & 1) != 0);
        setFn(mod, fn, 8, 7, ((bits >>> 6) & 1) != 0);
        setFn(mod, fn, 8, 8, ((bits >>> 7) & 1) != 0);
        setFn(mod, fn, 7, 8, ((bits >>> 8) & 1) != 0);
        for (int i = 9; i < 15; i++) setFn(mod, fn, 14 - i, 8, ((bits >>> i) & 1) != 0);

        for (int i = 0; i < 8; i++) setFn(mod, fn, size - 1 - i, 8, ((bits >>> i) & 1) != 0);
        for (int i = 8; i < 15; i++) setFn(mod, fn, 8, size - 15 + i, ((bits >>> i) & 1) != 0);
    }

    private static int getPenaltyScore(int size, boolean[][] mod) {
        int pen = 0;
        for (int y = 0; y < size; y++) {
            int run = 1;
            for (int x = 1; x < size; x++) {
                if (mod[y][x] == mod[y][x - 1]) run++;
                else { if (run >= 5) pen += run - 2; run = 1; }
            }
            if (run >= 5) pen += run - 2;
        }
        for (int x = 0; x < size; x++) {
            int run = 1;
            for (int y = 1; y < size; y++) {
                if (mod[y][x] == mod[y - 1][x]) run++;
                else { if (run >= 5) pen += run - 2; run = 1; }
            }
            if (run >= 5) pen += run - 2;
        }
        for (int y = 0; y < size - 1; y++) {
            for (int x = 0; x < size - 1; x++) {
                boolean c = mod[y][x];
                if (c == mod[y][x + 1] && c == mod[y + 1][x] && c == mod[y + 1][x + 1]) pen += 3;
            }
        }
        return pen;
    }
}
