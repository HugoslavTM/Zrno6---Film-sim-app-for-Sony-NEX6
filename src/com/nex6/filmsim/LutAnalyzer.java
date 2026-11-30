package com.nex6.filmsim;

public class LutAnalyzer {
    public static class PreviewProfile {
        public boolean monochrome;
        public int contrast;    // -3 .. +3
        public int saturation;  // -3 .. +3
        public int droLevel;    // 0 .. 3
        public int wbAB;        // Amber(+) / Blue(-) steps
        public int wbGM;        // Green(-) / Magenta(+) or Sony sign

        @Override
        public String toString() {
            if (monochrome) {
                return "B&W Con:" + contrast + " DRO:" + droLevel;
            }
            return "Con:" + contrast + " Sat:" + saturation
                    + " DRO:" + droLevel + " WB:" + wbAB + "/" + wbGM;
        }
    }

    private static float[] sampleTrilinear(int size, byte[] lut, float r, float g, float b) {
        int maxIdx = size - 1;
        float rf = r * maxIdx;
        float gf = g * maxIdx;
        float bf = b * maxIdx;
        int r0 = Math.min(maxIdx - 1, Math.max(0, (int) rf));
        int g0 = Math.min(maxIdx - 1, Math.max(0, (int) gf));
        int b0 = Math.min(maxIdx - 1, Math.max(0, (int) bf));
        float dr = rf - r0;
        float dg = gf - g0;
        float db = bf - b0;

        float[] out = new float[3];
        for (int c = 0; c < 3; c++) {
            float c000 = (lut[((b0 * size + g0) * size + r0) * 3 + c] & 0xFF) / 255f;
            float c100 = (lut[((b0 * size + g0) * size + (r0 + 1)) * 3 + c] & 0xFF) / 255f;
            float c010 = (lut[((b0 * size + (g0 + 1)) * size + r0) * 3 + c] & 0xFF) / 255f;
            float c110 = (lut[((b0 * size + (g0 + 1)) * size + (r0 + 1)) * 3 + c] & 0xFF) / 255f;
            float c001 = (lut[(((b0 + 1) * size + g0) * size + r0) * 3 + c] & 0xFF) / 255f;
            float c101 = (lut[(((b0 + 1) * size + g0) * size + (r0 + 1)) * 3 + c] & 0xFF) / 255f;
            float c011 = (lut[(((b0 + 1) * size + (g0 + 1)) * size + r0) * 3 + c] & 0xFF) / 255f;
            float c111 = (lut[(((b0 + 1) * size + (g0 + 1)) * size + (r0 + 1)) * 3 + c] & 0xFF) / 255f;

            float c00 = c000 + (c100 - c000) * dr;
            float c10 = c010 + (c110 - c010) * dr;
            float c01 = c001 + (c101 - c001) * dr;
            float c11 = c011 + (c111 - c011) * dr;

            float c0 = c00 + (c10 - c00) * dg;
            float c1 = c01 + (c11 - c01) * dg;

            out[c] = c0 + (c1 - c0) * db;
        }
        return out;
    }

    private static float luma(float[] rgb) {
        return 0.2126f * rgb[0] + 0.7152f * rgb[1] + 0.0722f * rgb[2];
    }

    public static PreviewProfile analyze(int size, byte[] lut) {
        PreviewProfile p = new PreviewProfile();

        // 1. Check monochrome vs saturation across 6 midtone hues
        float[][] testColors = new float[][]{
                {0.75f, 0.25f, 0.25f},
                {0.25f, 0.75f, 0.25f},
                {0.25f, 0.25f, 0.75f},
                {0.75f, 0.75f, 0.25f},
                {0.25f, 0.75f, 0.75f},
                {0.75f, 0.25f, 0.75f}
        };
        float sumInChroma = 0f;
        float sumOutChroma = 0f;
        for (float[] col : testColors) {
            float inC = Math.max(col[0], Math.max(col[1], col[2])) - Math.min(col[0], Math.min(col[1], col[2]));
            float[] out = sampleTrilinear(size, lut, col[0], col[1], col[2]);
            float outC = Math.max(out[0], Math.max(out[1], out[2])) - Math.min(out[0], Math.min(out[1], out[2]));
            sumInChroma += inC;
            sumOutChroma += outC;
        }
        float satRatio = sumOutChroma / Math.max(0.01f, sumInChroma);
        p.monochrome = (satRatio < 0.08f);
        if (!p.monochrome) {
            p.saturation = Math.max(-3, Math.min(3, Math.round((satRatio - 1.0f) * 8.0f)));
        }

        // 2. Contrast from midtone gray ramp slope (0.25 -> 0.75)
        float y25 = luma(sampleTrilinear(size, lut, 0.25f, 0.25f, 0.25f));
        float y75 = luma(sampleTrilinear(size, lut, 0.75f, 0.75f, 0.75f));
        float slope = (y75 - y25) / 0.50f;
        p.contrast = Math.max(-3, Math.min(3, Math.round((slope - 1.0f) * 6.0f)));

        // 3. Shadow lift -> DRO level
        float y15 = luma(sampleTrilinear(size, lut, 0.15f, 0.15f, 0.15f));
        float lift = y15 - 0.15f;
        if (lift > 0.06f) p.droLevel = 3;
        else if (lift > 0.035f) p.droLevel = 2;
        else if (lift > 0.015f) p.droLevel = 1;
        else p.droLevel = 0;

        // 4. White balance tint from neutral mid-gray (0.5, 0.5, 0.5)
        float[] mid = sampleTrilinear(size, lut, 0.5f, 0.5f, 0.5f);
        float ab = mid[0] - mid[2]; // +warm/amber, -cool/blue
        float gm = mid[1] - 0.5f * (mid[0] + mid[2]); // +green, -magenta
        p.wbAB = Math.max(-6, Math.min(6, Math.round(ab * 55f)));
        p.wbGM = Math.max(-6, Math.min(6, Math.round(gm * 55f)));

        return p;
    }
}
