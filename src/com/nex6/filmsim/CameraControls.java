package com.nex6.filmsim;

import android.hardware.Camera;
import com.sony.scalar.hardware.CameraEx;
import com.sony.scalar.sysutil.ScalarInput;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

public class CameraControls {
    public static final int[] DEFAULT_ISO_OPTIONS = new int[]{
            0, 100, 125, 160, 200, 250, 320, 400, 500, 640, 800, 1000, 1250,
            1600, 2000, 2500, 3200, 4000, 5000, 6400, 8000, 10000, 12800, 16000, 20000, 25600
    };

    public static final int FOCUS_AF_S = 0;
    public static final int FOCUS_AF_C = 1;
    public static final int FOCUS_DMF = 2;
    public static final int FOCUS_MF = 3;
    public static final String[] FOCUS_LABELS = new String[]{"AF-S", "AF-C", "DMF", "MF"};
    public static final String[] FOCUS_NAMES = new String[]{
            "AF-S (Single AF)", "AF-C (Continuous AF)", "DMF (Direct Manual)", "MF (Manual Focus)"
    };

    public static class SessionState {
        public boolean hasLens;
        public boolean hasAfSupport;
        public int focusModeIdx = FOCUS_MF;
        public String origFocusMode = null;
        public String origAutoFocusMode = null;
        public boolean flashActive = false;
        public String initialModeLabel = "A";
        public int evIndex;
        public float evStep;
        public int isoValue;
        public int[] supportedIsos = DEFAULT_ISO_OPTIONS;
    }

    public static boolean isValidModeDialStatus(int dialStatus) {
        switch (dialStatus) {
            case ScalarInput.ISV_KEY_MODE_MANUAL:
            case ScalarInput.ISV_KEY_MODE_AEA:
            case ScalarInput.ISV_KEY_MODE_AES:
            case ScalarInput.ISV_KEY_MODE_PROGRAM:
            case ScalarInput.ISV_KEY_MODE_AUTO:
            case ScalarInput.ISV_KEY_MODE_HQAUTO:
            case ScalarInput.ISV_KEY_MODE_SCN:
            case ScalarInput.ISV_KEY_MODE_PANORAMA:
            case ScalarInput.ISV_KEY_MODE_MOVIE:
            case ScalarInput.ISV_KEY_MODE_CUSTOM:
                return true;
            default:
                return false;
        }
    }

    public static int readValidModeDialStatus() {
        try {
            com.sony.scalar.sysutil.KeyStatus ks = ScalarInput.getKeyStatus(ScalarInput.ISV_KEY_MODE_DIAL);
            if (ks != null && ks.valid == 1 && isValidModeDialStatus(ks.status)) {
                return ks.status;
            }
        } catch (Throwable ignored) {}
        return -1;
    }

    private static String modeLabelFromSceneMode(String sceneMode) {
        if ("manual-exposure".equals(sceneMode) || "manual".equals(sceneMode)) return "M";
        if ("aperture-priority".equals(sceneMode)) return "A";
        if ("shutter-speed".equals(sceneMode) || "shutter-priority".equals(sceneMode)) return "S";
        if ("program-auto".equals(sceneMode)) return "P";
        if ("auto".equals(sceneMode)) return "AUTO";
        return "A";
    }

    /** Single-round-trip camera session initialization for fast startup. */
    public static SessionState initSession(CameraEx cameraEx, int dialStatus) {
        SessionState st = new SessionState();
        if (cameraEx == null) return st;

        try {
            st.hasLens = (cameraEx.getLensInfo() != null);
        } catch (Throwable ignored) {}

        try {
            Camera normal = cameraEx.getNormalCamera();
            Camera.Parameters params = normal.getParameters();
            CameraEx.ParametersModifier mod = cameraEx.createParametersModifier(params);

            boolean dirty = false;

            // Mode dial -> scene mode (only if dial position is valid)
            if (isValidModeDialStatus(dialStatus)) {
                List<String> supportedModes = params.getSupportedSceneModes();
                String targetMode = resolveSceneModeForDial(dialStatus, supportedModes);
                if (targetMode != null) {
                    params.setSceneMode(targetMode);
                    dirty = true;
                }
                st.initialModeLabel = modeLabelFromScan(dialStatus);
            } else {
                st.initialModeLabel = modeLabelFromSceneMode(params.getSceneMode());
            }

            // Default to AF-S + Center AF when an AF-capable lens is attached
            st.origFocusMode = params.getFocusMode();
            try {
                if (cameraEx.getFlashStatus()) {
                    String fm = params.getFlashMode();
                    st.flashActive = (fm == null || !"off".equalsIgnoreCase(fm));
                }
            } catch (Throwable ignored) {}
            try { st.origAutoFocusMode = mod.getAutoFocusMode(); } catch (Throwable ignored) {}
            List<String> fModes = params.getSupportedFocusModes();
            st.hasAfSupport = st.hasLens && fModes != null && fModes.contains(Camera.Parameters.FOCUS_MODE_AUTO);
            if (st.hasAfSupport) {
                params.setFocusMode(Camera.Parameters.FOCUS_MODE_AUTO);
                try {
                    List<?> afModes = mod.getSupportedAutoFocusModes();
                    if (afModes != null && afModes.contains(CameraEx.ParametersModifier.AUTO_FOCUS_MODE_AF_S)) {
                        mod.setAutoFocusMode(CameraEx.ParametersModifier.AUTO_FOCUS_MODE_AF_S);
                    }
                } catch (Throwable ignored) {}
                List<?> areas = mod.getSupportedFocusAreaModes();
                if (areas != null && areas.contains("center")) {
                    mod.setFocusAreaMode("center");
                }
                st.focusModeIdx = FOCUS_AF_S;
                dirty = true;
            } else {
                st.focusModeIdx = FOCUS_MF;
            }

            // Read EV + ISO + supported ISO list
            st.evIndex = params.getExposureCompensation();
            float step = params.getExposureCompensationStep();
            st.evStep = step > 0f ? step : 0.3333f;
            st.isoValue = mod.getISOSensitivity();

            List<?> supIso = mod.getSupportedISOSensitivities();
            if (supIso != null && !supIso.isEmpty()) {
                List<Integer> list = new ArrayList<Integer>(supIso.size());
                for (Object o : supIso) {
                    if (o instanceof Integer) list.add((Integer) o);
                }
                if (!list.isEmpty()) {
                    st.supportedIsos = new int[list.size()];
                    for (int i = 0; i < list.size(); i++) st.supportedIsos[i] = list.get(i);
                }
            }

            if (dirty) {
                normal.setParameters(params);
            }
        } catch (Throwable ignored) {}
        return st;
    }

    public static String modeLabelFromScan(int dialStatus) {
        switch (dialStatus) {
            case ScalarInput.ISV_KEY_MODE_MANUAL: return "M";
            case ScalarInput.ISV_KEY_MODE_AEA: return "A";
            case ScalarInput.ISV_KEY_MODE_AES: return "S";
            case ScalarInput.ISV_KEY_MODE_PROGRAM: return "P";
            case ScalarInput.ISV_KEY_MODE_AUTO:
            case ScalarInput.ISV_KEY_MODE_HQAUTO: return "AUTO";
            case ScalarInput.ISV_KEY_MODE_SCN: return "SCN";
            case ScalarInput.ISV_KEY_MODE_PANORAMA: return "PANO";
            case ScalarInput.ISV_KEY_MODE_MOVIE: return "MOV";
            case ScalarInput.ISV_KEY_MODE_CUSTOM: return "MR";
            default: return "A";
        }
    }

    private static String resolveSceneModeForDial(int dialStatus, List<String> supported) {
        if (supported == null || supported.isEmpty()) return null;
        String primary;
        String fallback = null;
        switch (dialStatus) {
            case ScalarInput.ISV_KEY_MODE_MANUAL:
                primary = "manual-exposure";
                fallback = "manual";
                break;
            case ScalarInput.ISV_KEY_MODE_AEA:
                primary = "aperture-priority";
                break;
            case ScalarInput.ISV_KEY_MODE_AES:
                primary = "shutter-speed";
                fallback = "shutter-priority";
                break;
            case ScalarInput.ISV_KEY_MODE_PROGRAM:
                primary = "program-auto";
                break;
            case ScalarInput.ISV_KEY_MODE_AUTO:
            case ScalarInput.ISV_KEY_MODE_HQAUTO:
                primary = "auto";
                break;
            default:
                primary = "program-auto";
                break;
        }
        if (supported.contains(primary)) return primary;
        if (fallback != null && supported.contains(fallback)) return fallback;
        return null;
    }

    public static void applyModeDial(CameraEx cameraEx, int dialStatus) {
        if (cameraEx == null || !isValidModeDialStatus(dialStatus)) return;
        try {
            Camera normal = cameraEx.getNormalCamera();
            Camera.Parameters params = normal.getParameters();
            String target = resolveSceneModeForDial(dialStatus, params.getSupportedSceneModes());
            if (target != null) {
                params.setSceneMode(target);
                normal.setParameters(params);
            }
        } catch (Throwable ignored) {}
    }

    public static boolean queryInternalFlashActive(CameraEx cameraEx) {
        if (cameraEx == null) return false;
        boolean hwPresent = false;
        try {
            hwPresent = cameraEx.getFlashStatus();
        } catch (Throwable ignored) {}
        if (!hwPresent) return false;
        try {
            Camera normal = cameraEx.getNormalCamera();
            Camera.Parameters params = normal.getParameters();
            String fm = params.getFlashMode();
            return (fm == null || !"off".equalsIgnoreCase(fm));
        } catch (Throwable ignored) {
            return true;
        }
    }

    public static void restoreSession(CameraEx cameraEx, String origFocusMode, String origAutoFocusMode) {
        if (cameraEx == null) return;
        restoreFocus(cameraEx, origFocusMode, origAutoFocusMode);
    }

    public static void forceAperturePriority(CameraEx cameraEx) {
        if (cameraEx == null) return;
        try {
            Camera normal = cameraEx.getNormalCamera();
            Camera.Parameters params = normal.getParameters();
            List<String> supported = params.getSupportedSceneModes();
            if (supported != null && supported.contains("aperture-priority")) {
                params.setSceneMode("aperture-priority");
                normal.setParameters(params);
            }
        } catch (Throwable ignored) {}
    }

    public static boolean hasElectronicLens(CameraEx cameraEx) {
        if (cameraEx == null) return false;
        try {
            return cameraEx.getLensInfo() != null;
        } catch (Throwable t) {
            return false;
        }
    }

    public static void configureCenterAf(CameraEx cameraEx) {
        if (cameraEx == null) return;
        try {
            Camera normal = cameraEx.getNormalCamera();
            Camera.Parameters params = normal.getParameters();
            CameraEx.ParametersModifier mod = cameraEx.createParametersModifier(params);
            List<?> areas = mod.getSupportedFocusAreaModes();
            if (areas != null && areas.contains("center")) {
                mod.setFocusAreaMode("center");
                normal.setParameters(params);
            }
        } catch (Throwable ignored) {}
    }

    private static boolean isFocusModeSupported(List<String> fModes, List<?> afModes, int idx) {
        if (fModes == null) return false;
        switch (idx) {
            case FOCUS_AF_S:
                return fModes.contains(Camera.Parameters.FOCUS_MODE_AUTO);
            case FOCUS_AF_C:
                return fModes.contains(Camera.Parameters.FOCUS_MODE_AUTO)
                        && afModes != null
                        && afModes.contains(CameraEx.ParametersModifier.AUTO_FOCUS_MODE_AF_C);
            case FOCUS_DMF:
                return fModes.contains(CameraEx.ParametersModifier.FOCUS_MODE_DMF);
            case FOCUS_MF:
                return fModes.contains(CameraEx.ParametersModifier.FOCUS_MODE_MANUAL);
            default:
                return false;
        }
    }

    private static int applyFocusWithParams(
            Camera normal, Camera.Parameters params, CameraEx.ParametersModifier mod,
            List<String> fModes, List<?> afModes, int desiredIdx) {
        if (fModes == null || !fModes.contains(Camera.Parameters.FOCUS_MODE_AUTO)) {
            return FOCUS_MF;
        }
        int chosen = desiredIdx;
        if (!isFocusModeSupported(fModes, afModes, chosen)) {
            chosen = FOCUS_AF_S;
        }
        if (chosen == FOCUS_AF_S) {
            params.setFocusMode(Camera.Parameters.FOCUS_MODE_AUTO);
            if (afModes != null && afModes.contains(CameraEx.ParametersModifier.AUTO_FOCUS_MODE_AF_S)) {
                mod.setAutoFocusMode(CameraEx.ParametersModifier.AUTO_FOCUS_MODE_AF_S);
            }
            List<?> areas = mod.getSupportedFocusAreaModes();
            if (areas != null && areas.contains("center")) {
                mod.setFocusAreaMode("center");
            }
        } else if (chosen == FOCUS_AF_C) {
            params.setFocusMode(Camera.Parameters.FOCUS_MODE_AUTO);
            mod.setAutoFocusMode(CameraEx.ParametersModifier.AUTO_FOCUS_MODE_AF_C);
        } else if (chosen == FOCUS_DMF) {
            params.setFocusMode(CameraEx.ParametersModifier.FOCUS_MODE_DMF);
            if (afModes != null && afModes.contains(CameraEx.ParametersModifier.AUTO_FOCUS_MODE_AF_S)) {
                mod.setAutoFocusMode(CameraEx.ParametersModifier.AUTO_FOCUS_MODE_AF_S);
            }
        } else {
            params.setFocusMode(CameraEx.ParametersModifier.FOCUS_MODE_MANUAL);
        }
        normal.setParameters(params);
        return chosen;
    }

    public static int applyFocusMode(CameraEx cameraEx, int desiredIdx) {
        if (cameraEx == null || !hasElectronicLens(cameraEx)) return FOCUS_MF;
        try {
            Camera normal = cameraEx.getNormalCamera();
            Camera.Parameters params = normal.getParameters();
            CameraEx.ParametersModifier mod = cameraEx.createParametersModifier(params);
            List<String> fModes = params.getSupportedFocusModes();
            List<?> afModes = null;
            try { afModes = mod.getSupportedAutoFocusModes(); } catch (Throwable ignored) {}
            return applyFocusWithParams(normal, params, mod, fModes, afModes, desiredIdx);
        } catch (Throwable ignored) {
            return FOCUS_MF;
        }
    }

    public static int cycleFocusMode(CameraEx cameraEx, int currentIdx) {
        if (cameraEx == null || !hasElectronicLens(cameraEx)) return FOCUS_MF;
        try {
            Camera normal = cameraEx.getNormalCamera();
            Camera.Parameters params = normal.getParameters();
            CameraEx.ParametersModifier mod = cameraEx.createParametersModifier(params);
            List<String> fModes = params.getSupportedFocusModes();
            List<?> afModes = null;
            try { afModes = mod.getSupportedAutoFocusModes(); } catch (Throwable ignored) {}
            if (fModes == null || !fModes.contains(Camera.Parameters.FOCUS_MODE_AUTO)) {
                return FOCUS_MF;
            }
            for (int step = 1; step <= 4; step++) {
                int cand = (currentIdx + step) % 4;
                if (isFocusModeSupported(fModes, afModes, cand)) {
                    return applyFocusWithParams(normal, params, mod, fModes, afModes, cand);
                }
            }
        } catch (Throwable ignored) {}
        return currentIdx;
    }

    public static void restoreFocus(CameraEx cameraEx, String origFocusMode, String origAutoFocusMode) {
        if (cameraEx == null || origFocusMode == null) return;
        try {
            Camera normal = cameraEx.getNormalCamera();
            Camera.Parameters params = normal.getParameters();
            CameraEx.ParametersModifier mod = cameraEx.createParametersModifier(params);
            List<String> fModes = params.getSupportedFocusModes();
            if (fModes != null && fModes.contains(origFocusMode)) {
                params.setFocusMode(origFocusMode);
            }
            if (origAutoFocusMode != null) {
                try {
                    List<?> afModes = mod.getSupportedAutoFocusModes();
                    if (afModes != null && afModes.contains(origAutoFocusMode)) {
                        mod.setAutoFocusMode(origAutoFocusMode);
                    }
                } catch (Throwable ignored) {}
            }
            normal.setParameters(params);
        } catch (Throwable ignored) {}
    }

    public static void setIso(CameraEx cameraEx, int iso) {
        if (cameraEx == null) return;
        try {
            Camera normal = cameraEx.getNormalCamera();
            Camera.Parameters params = normal.getParameters();
            CameraEx.ParametersModifier mod = cameraEx.createParametersModifier(params);
            mod.setISOSensitivity(iso);
            normal.setParameters(params);
        } catch (Throwable ignored) {}
    }

    public static int stepExposureComp(CameraEx cameraEx, int delta) {
        if (cameraEx == null) return 0;
        try {
            Camera normal = cameraEx.getNormalCamera();
            Camera.Parameters params = normal.getParameters();
            int cur = params.getExposureCompensation();
            int min = params.getMinExposureCompensation();
            int max = params.getMaxExposureCompensation();
            int next = Math.max(min, Math.min(max, cur + delta));
            if (next != cur) {
                params.setExposureCompensation(next);
                normal.setParameters(params);
            }
            return next;
        } catch (Throwable t) {
            return 0;
        }
    }

    public static String formatAperture(int apertureX100) {
        if (apertureX100 <= 0) return "F--";
        float f = apertureX100 / 100f;
        if (Math.abs(f - Math.round(f)) < 0.05f) {
            return "F" + Math.round(f);
        }
        return String.format(Locale.US, "F%.1f", f);
    }

    public static String formatShutterSpeed(int num, int den) {
        if (num <= 0 || den <= 0) return "--";
        if (den == 1) return num + "\"";
        if (num >= den) {
            float sec = (float) num / (float) den;
            return String.format(Locale.US, "%.1f\"", sec);
        }
        int reciprocal = Math.round((float) den / (float) num);
        return "1/" + reciprocal;
    }

    public static String formatEv(int index, float step) {
        float ev = index * step;
        if (Math.abs(ev) < 0.05f) return "+0.0EV";
        return String.format(Locale.US, "%+.1fEV", ev);
    }
}
