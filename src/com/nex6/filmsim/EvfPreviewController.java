package com.nex6.filmsim;

import android.hardware.Camera;
import com.sony.scalar.hardware.CameraEx;

import java.util.List;

public class EvfPreviewController {
    private boolean savedDefaults = false;
    private String origColorMode = null;
    private int origContrast = 0;
    private int origSaturation = 0;
    private String origDroMode = null;
    private int origDroLevel = 0;
    private int origLightBalance = 0;
    private int origColorComp = 0;
    private String origStorageFormat = null;

    private String neutralColorMode = "neutral";
    private String bwColorMode = "bw";

    public void captureDefaults(CameraEx cameraEx) {
        if (cameraEx == null || savedDefaults) return;
        try {
            Camera.Parameters params = cameraEx.getNormalCamera().getParameters();
            CameraEx.ParametersModifier mod = cameraEx.createParametersModifier(params);
            origColorMode = mod.getColorMode();
            origContrast = mod.getContrast();
            origSaturation = mod.getSaturation();
            origDroMode = mod.getDROMode();
            origDroLevel = mod.getDROLevel();
            origLightBalance = mod.getLightBalanceForWhiteBalance();
            origColorComp = mod.getColorCompensationForWhiteBalance();
            origStorageFormat = mod.getPictureStorageFormat();

            List<?> modes = mod.getSupportedColorModes();
            if (modes != null) {
                if (modes.contains("neutral")) neutralColorMode = "neutral";
                else if (modes.contains("standard")) neutralColorMode = "standard";
                else if (!modes.isEmpty()) neutralColorMode = String.valueOf(modes.get(0));

                for (Object o : modes) {
                    String s = String.valueOf(o).toLowerCase(java.util.Locale.US);
                    if (s.equals("bw") || s.contains("black") || s.contains("mono")) {
                        bwColorMode = String.valueOf(o);
                        break;
                    }
                }
            }

            // Ensure JPEG is written alongside RAW if camera was set to RAW-only
            if (origStorageFormat != null) {
                String low = origStorageFormat.toLowerCase(java.util.Locale.US);
                if (low.contains("raw") && !low.contains("jpeg") && !low.contains("jpg")) {
                    List<?> formats = mod.getSupportedPictureStorageFormats();
                    if (formats != null) {
                        String chosen = null;
                        for (Object o : formats) {
                            String f = String.valueOf(o).toLowerCase(java.util.Locale.US);
                            if (f.contains("raw") && (f.contains("jpeg") || f.contains("jpg"))) {
                                chosen = String.valueOf(o);
                                break;
                            }
                        }
                        if (chosen == null) {
                            for (Object o : formats) {
                                String f = String.valueOf(o).toLowerCase(java.util.Locale.US);
                                if (f.contains("jpeg") || f.contains("jpg")) {
                                    chosen = String.valueOf(o);
                                    break;
                                }
                            }
                        }
                        if (chosen != null) {
                            mod.setPictureStorageFormat(chosen);
                            cameraEx.getNormalCamera().setParameters(params);
                        }
                    }
                }
            }
            savedDefaults = true;
        } catch (Throwable ignored) {
        }
    }

    public void applyPreview(CameraEx cameraEx, LutAnalyzer.PreviewProfile profile) {
        if (cameraEx == null || profile == null) return;
        captureDefaults(cameraEx);
        try {
            Camera normal = cameraEx.getNormalCamera();
            Camera.Parameters params = normal.getParameters();
            CameraEx.ParametersModifier mod = cameraEx.createParametersModifier(params);

            List<?> modes = mod.getSupportedColorModes();
            if (profile.monochrome && modes != null && modes.contains(bwColorMode)) {
                mod.setColorMode(bwColorMode);
            } else {
                mod.setColorMode(neutralColorMode);
            }

            mod.setContrast(clamp(profile.contrast, mod.getMinContrast(), mod.getMaxContrast()));
            if (!profile.monochrome) {
                mod.setSaturation(clamp(profile.saturation, mod.getMinSaturation(), mod.getMaxSaturation()));
            } else {
                mod.setSaturation(0);
            }

            if (profile.droLevel > 0) {
                List<?> droModes = mod.getSupportedDROModes();
                if (droModes != null && droModes.contains("on")) {
                    mod.setDROMode("on");
                    mod.setDROLevel(clamp(profile.droLevel, 1, mod.getMaxDROLevel()));
                }
            } else if (origDroMode != null) {
                mod.setDROMode("off");
            }

            mod.setLightBalanceForWhiteBalance(clamp(
                    profile.wbAB,
                    mod.getMinLightBalanceForWhiteBalance(),
                    mod.getMaxLightBalanceForWhiteBalance()));
            mod.setColorCompensationForWhiteBalance(clamp(
                    profile.wbGM,
                    mod.getMinColorCompensationForWhiteBalance(),
                    mod.getMaxColorCompensationForWhiteBalance()));

            normal.setParameters(params);
        } catch (Throwable ignored) {
        }
    }

    public void applyNeutralBaseline(CameraEx cameraEx) {
        if (cameraEx == null) return;
        captureDefaults(cameraEx);
        try {
            Camera normal = cameraEx.getNormalCamera();
            Camera.Parameters params = normal.getParameters();
            CameraEx.ParametersModifier mod = cameraEx.createParametersModifier(params);

            mod.setColorMode(neutralColorMode);
            mod.setContrast(0);
            mod.setSaturation(0);
            mod.setDROMode("off");
            mod.setLightBalanceForWhiteBalance(0);
            mod.setColorCompensationForWhiteBalance(0);

            normal.setParameters(params);
        } catch (Throwable ignored) {
        }
    }

    public void restoreOriginal(CameraEx cameraEx) {
        if (cameraEx == null || !savedDefaults) return;
        try {
            Camera normal = cameraEx.getNormalCamera();
            Camera.Parameters params = normal.getParameters();
            CameraEx.ParametersModifier mod = cameraEx.createParametersModifier(params);

            if (origColorMode != null) mod.setColorMode(origColorMode);
            mod.setContrast(origContrast);
            mod.setSaturation(origSaturation);
            if (origDroMode != null) mod.setDROMode(origDroMode);
            mod.setDROLevel(origDroLevel);
            mod.setLightBalanceForWhiteBalance(origLightBalance);
            mod.setColorCompensationForWhiteBalance(origColorComp);
            if (origStorageFormat != null) mod.setPictureStorageFormat(origStorageFormat);

            normal.setParameters(params);
        } catch (Throwable ignored) {
        }
    }

    private static int clamp(int v, int lo, int hi) {
        if (lo > hi) return v;
        if (v < lo) return lo;
        if (v > hi) return hi;
        return v;
    }
}
