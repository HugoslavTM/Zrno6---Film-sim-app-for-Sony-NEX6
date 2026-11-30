package com.nex6.filmsim;

public class NativeLut {
    static {
        System.loadLibrary("lutproc");
    }

    public static native int checkHwPipeline();

    public static native int gradeOptimizedImage(
            Object optimizedImage,
            int lutSize,
            byte[] lutRgb8,
            int lutHash,
            int fxFlags
    );

    public static native void releaseCache();

    public static native byte[] parseCubeFile(String path, int[] outSize);

    public static native short[] decodeJpegRgb565(String path, int reqW, int reqH, int[] outDims);

    public static native short[] decodePhotoPreviewRgb565(String path, int reqW, int reqH, int[] outInfo);
}
