package com.nex6.filmsim;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.File;
import java.io.FileReader;
import java.io.FileWriter;
import java.util.ArrayList;
import java.util.List;

/** Persists user-saved Film Stock + FX recipes in SD/FILMSIM/LOVED.CFG. */
public final class LovedLooksStore {
    public static final class LovedLook {
        public final String name;
        public final String lutTitle;
        public final int grainLevel;
        public final int grainSize;
        public final int grainTexture;
        public final int grainColor;
        public final int halationLevel;
        public final int halationRadius;
        public final int halationThresh;
        public final int halationAreaLimit;

        public LovedLook(
                String name, String lutTitle,
                int grainLevel, int grainSize, int grainTexture, int grainColor,
                int halationLevel, int halationRadius, int halationThresh, int halationAreaLimit) {
            this.name = name;
            this.lutTitle = lutTitle;
            this.grainLevel = grainLevel;
            this.grainSize = grainSize;
            this.grainTexture = grainTexture;
            this.grainColor = grainColor;
            this.halationLevel = halationLevel;
            this.halationRadius = halationRadius;
            this.halationThresh = halationThresh;
            this.halationAreaLimit = halationAreaLimit;
        }
    }

    private LovedLooksStore() {}

    private static String sanitize(String s) {
        if (s == null) return "";
        return s.replace('|', '/').replace('\n', ' ').replace('\r', ' ').trim();
    }

    public static String makeName(String lutTitle, int gLvl, int hLvl, List<LovedLook> existing) {
        String base = sanitize(lutTitle);
        if (base.length() == 0) base = "Look";
        String fx = (gLvl == 0 && hLvl == 0) ? "Clean"
                : ((gLvl > 0 ? ("G" + gLvl) : "") + (gLvl > 0 && hLvl > 0 ? " " : "") + (hLvl > 0 ? ("H" + hLvl) : ""));
        String candidate = base + " · " + fx;
        if (!hasName(existing, candidate)) return candidate;
        for (int n = 2; n < 100; n++) {
            String numbered = candidate + " #" + n;
            if (!hasName(existing, numbered)) return numbered;
        }
        return candidate;
    }

    private static boolean hasName(List<LovedLook> existing, String name) {
        if (existing == null) return false;
        for (int i = 0; i < existing.size(); i++) {
            if (name.equals(existing.get(i).name)) return true;
        }
        return false;
    }

    public static List<LovedLook> load() {
        List<LovedLook> out = new ArrayList<LovedLook>();
        BufferedReader r = null;
        try {
            File f = new File(CameraMediaStore.getFilmSimDir(), "LOVED.CFG");
            if (!f.exists()) return out;
            r = new BufferedReader(new FileReader(f));
            String line;
            while ((line = r.readLine()) != null) {
                line = line.trim();
                if (line.length() == 0 || line.startsWith("#")) continue;
                String[] p = line.split("\\|", -1);
                if (p.length < 10) continue;
                try {
                    out.add(new LovedLook(
                            p[0].trim(), p[1].trim(),
                            Integer.parseInt(p[2].trim()), Integer.parseInt(p[3].trim()),
                            Integer.parseInt(p[4].trim()), Integer.parseInt(p[5].trim()),
                            Integer.parseInt(p[6].trim()), Integer.parseInt(p[7].trim()),
                            Integer.parseInt(p[8].trim()), Integer.parseInt(p[9].trim())
                    ));
                } catch (NumberFormatException ignored) {}
            }
        } catch (Throwable ignored) {
        } finally {
            if (r != null) {
                try { r.close(); } catch (Throwable ignored) {}
            }
        }
        return out;
    }

    public static void save(List<LovedLook> list) {
        BufferedWriter w = null;
        try {
            File dir = CameraMediaStore.getFilmSimDir();
            File tmp = new File(dir, "LOVED.TMP");
            File dst = new File(dir, "LOVED.CFG");
            w = new BufferedWriter(new FileWriter(tmp, false));
            w.write("# Zrno6 Loved Looks: name|lut|gL|gS|gT|gC|hL|hR|hT|hA");
            w.newLine();
            if (list != null) {
                for (int i = 0; i < list.size(); i++) {
                    LovedLook l = list.get(i);
                    w.write(sanitize(l.name) + "|" + sanitize(l.lutTitle) + "|"
                            + l.grainLevel + "|" + l.grainSize + "|" + l.grainTexture + "|" + l.grainColor + "|"
                            + l.halationLevel + "|" + l.halationRadius + "|" + l.halationThresh + "|" + l.halationAreaLimit);
                    w.newLine();
                }
            }
            w.close();
            w = null;
            if (dst.exists()) dst.delete();
            tmp.renameTo(dst);
        } catch (Throwable ignored) {
        } finally {
            if (w != null) {
                try { w.close(); } catch (Throwable ignored) {}
            }
        }
    }
}
