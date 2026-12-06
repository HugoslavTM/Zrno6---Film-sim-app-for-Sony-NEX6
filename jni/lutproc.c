#include <jni.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <setjmp.h>
#include <stdint.h>
#include <dlfcn.h>
#include <pthread.h>
#include <unistd.h>
#include <time.h>
#include <sys/mman.h>
#include "jpeglib.h"

struct my_error_mgr {
    struct jpeg_error_mgr pub;
    jmp_buf setjmp_buffer;
};

static void my_error_exit(j_common_ptr cinfo) {
    struct my_error_mgr *myerr = (struct my_error_mgr *)cinfo->err;
    longjmp(myerr->setjmp_buffer, 1);
}

static void my_output_message(j_common_ptr cinfo) {
    (void)cinfo;
}

static inline int clamp_u8(int v) {
#if defined(__ARM_ARCH_6__) || defined(__ARM_ARCH_6J__) || defined(__ARM_ARCH_6K__) \
    || defined(__ARM_ARCH_6Z__) || defined(__ARM_ARCH_6ZK__) || defined(__ARM_ARCH_6T2__) \
    || defined(__ARM_ARCH_7A__) || (defined(__ARM_ARCH) && __ARM_ARCH >= 6)
    int res;
    __asm__("usat %0, #8, %1" : "=r"(res) : "r"(v));
    return res;
#else
    if (v < 0) return 0;
    if (v > 255) return 255;
    return v;
#endif
}

/* Fast zero-division tetrahedral interpolation on L1-cached uint8 3D LUT */
static inline void eval_lut_tetra_fast(
    const uint8_t *lut8, int strideG, int strideB,
    const int *idxLut, const int *fracLut,
    int r8, int g8, int b8,
    int *outR, int *outG, int *outB
) {
    int r0 = idxLut[r8];
    int g0 = idxLut[g8];
    int b0 = idxLut[b8];
    int dr = fracLut[r8]; /* 0..256 */
    int dg = fracLut[g8];
    int db = fracLut[b8];

    const uint8_t *c000 = lut8 + b0 * strideB + g0 * strideG + r0 * 3;
    const uint8_t *c111 = c000 + strideB + strideG + 3;

    int w0, w1, w2, w3;
    const uint8_t *p1, *p2;

    if (dr >= dg) {
        if (dg >= db) {
            w0 = 256 - dr; w1 = dr - dg; w2 = dg - db; w3 = db;
            p1 = c000 + 3; p2 = c000 + 3 + strideG;
        } else if (dr >= db) {
            w0 = 256 - dr; w1 = dr - db; w2 = db - dg; w3 = dg;
            p1 = c000 + 3; p2 = c000 + 3 + strideB;
        } else {
            w0 = 256 - db; w1 = db - dr; w2 = dr - dg; w3 = dg;
            p1 = c000 + strideB; p2 = c000 + 3 + strideB;
        }
    } else {
        if (db >= dg) {
            w0 = 256 - db; w1 = db - dg; w2 = dg - dr; w3 = dr;
            p1 = c000 + strideB; p2 = c000 + strideG + strideB;
        } else if (db >= dr) {
            w0 = 256 - dg; w1 = dg - db; w2 = db - dr; w3 = dr;
            p1 = c000 + strideG; p2 = c000 + strideG + strideB;
        } else {
            w0 = 256 - dg; w1 = dg - dr; w2 = dr - db; w3 = db;
            p1 = c000 + strideG; p2 = c000 + 3 + strideG;
        }
    }

    *outR = (w0 * c000[0] + w1 * p1[0] + w2 * p2[0] + w3 * c111[0] + 128) >> 8;
    *outG = (w0 * c000[1] + w1 * p1[1] + w2 * p2[1] + w3 * c111[1] + 128) >> 8;
    *outB = (w0 * c000[2] + w1 * p1[2] + w2 * p2[2] + w3 * c111[2] + 128) >> 8;
}

static const char *skip_ws(const char *p) {
    while (*p == ' ' || *p == '\t' || *p == '\r' || *p == '\n') p++;
    return p;
}

static int parse_float_token(const char **pp, float *out) {
    const char *p = skip_ws(*pp);
    if (*p == '\0') return 0;
    int sign = 1;
    if (*p == '-') { sign = -1; p++; }
    else if (*p == '+') { p++; }

    double val = 0.0;
    int digits = 0;
    while (*p >= '0' && *p <= '9') {
        val = val * 10.0 + (*p - '0');
        p++;
        digits = 1;
    }
    if (*p == '.') {
        p++;
        double scale = 0.1;
        while (*p >= '0' && *p <= '9') {
            val += (*p - '0') * scale;
            scale *= 0.1;
            p++;
            digits = 1;
        }
    }
    if (!digits) return 0;
    if (*p == 'e' || *p == 'E') {
        p++;
        int esign = 1;
        if (*p == '-') { esign = -1; p++; }
        else if (*p == '+') { p++; }
        int exp = 0;
        while (*p >= '0' && *p <= '9') {
            exp = exp * 10 + (*p - '0');
            p++;
        }
        double pow10 = 1.0;
        for (int i = 0; i < exp && i < 20; i++) pow10 *= 10.0;
        if (esign < 0) val /= pow10;
        else val *= pow10;
    }
    *out = (float)(sign * val);
    *pp = p;
    return 1;
}

JNIEXPORT jbyteArray JNICALL
Java_com_nex6_filmsim_NativeLut_parseCubeFile(
    JNIEnv *env, jclass cls, jstring jPath, jintArray jOutSize
) {
    (void)cls;
    if (!jPath || !jOutSize) return NULL;
    const char *path = (*env)->GetStringUTFChars(env, jPath, NULL);
    if (!path) return NULL;

    FILE *f = fopen(path, "rb");
    (*env)->ReleaseStringUTFChars(env, jPath, path);
    if (!f) return NULL;

    char line[512];
    int size = 0;
    float domMin[3] = {0.0f, 0.0f, 0.0f};
    float domMax[3] = {1.0f, 1.0f, 1.0f};
    uint8_t *buf = NULL;
    int total = 0;
    int idx = 0;

    while (fgets(line, sizeof(line), f) != NULL) {
        const char *p = skip_ws(line);
        if (*p == '\0' || *p == '#') continue;

        if (strncmp(p, "LUT_3D_SIZE", 11) == 0) {
            float fsize = 0.0f;
            const char *q = p + 11;
            if (parse_float_token(&q, &fsize)) {
                size = (int)(fsize + 0.5f);
                if (size >= 2 && size <= 65 && !buf) {
                    total = size * size * size * 3;
                    buf = (uint8_t *)malloc((size_t)total);
                    if (!buf) { fclose(f); return NULL; }
                }
            }
            continue;
        }
        if (strncmp(p, "DOMAIN_MIN", 10) == 0) {
            const char *q = p + 10;
            parse_float_token(&q, &domMin[0]);
            parse_float_token(&q, &domMin[1]);
            parse_float_token(&q, &domMin[2]);
            continue;
        }
        if (strncmp(p, "DOMAIN_MAX", 10) == 0) {
            const char *q = p + 10;
            parse_float_token(&q, &domMax[0]);
            parse_float_token(&q, &domMax[1]);
            parse_float_token(&q, &domMax[2]);
            continue;
        }
        if ((*p >= 'A' && *p <= 'Z') || (*p >= 'a' && *p <= 'z')) {
            continue;
        }

        if (!buf || idx + 2 >= total) continue;
        float rgb[3];
        const char *q = p;
        if (parse_float_token(&q, &rgb[0])
                && parse_float_token(&q, &rgb[1])
                && parse_float_token(&q, &rgb[2])) {
            for (int c = 0; c < 3; c++) {
                float span = domMax[c] - domMin[c];
                float v = (span > 1e-5f) ? ((rgb[c] - domMin[c]) / span) : rgb[c];
                if (v < 0.0f) v = 0.0f;
                if (v > 1.0f) v = 1.0f;
                int q16 = (int)(v * 65535.0f + 0.5f);
                int q8 = (q16 * 255 + 32768) >> 16;
                buf[idx++] = (uint8_t)(q8 < 0 ? 0 : (q8 > 255 ? 255 : q8));
            }
        }
    }
    fclose(f);

    if (!buf || idx < total) {
        if (buf) free(buf);
        return NULL;
    }

    jint sizeVal = size;
    (*env)->SetIntArrayRegion(env, jOutSize, 0, 1, &sizeVal);
    jbyteArray jArr = (*env)->NewByteArray(env, total);
    if (jArr) {
        (*env)->SetByteArrayRegion(env, jArr, 0, total, (const jbyte *)buf);
    }
    free(buf);
    return jArr;
}

JNIEXPORT jshortArray JNICALL
Java_com_nex6_filmsim_NativeLut_decodeJpegRgb565(
    JNIEnv *env, jclass cls, jstring jPath, jint reqW, jint reqH, jintArray jOutDims
) {
    (void)cls;
    if (!jPath || !jOutDims || reqW <= 0 || reqH <= 0) return NULL;
    const char *path = (*env)->GetStringUTFChars(env, jPath, NULL);
    if (!path) return NULL;

    FILE *f = fopen(path, "rb");
    (*env)->ReleaseStringUTFChars(env, jPath, path);
    if (!f) return NULL;
    setvbuf(f, NULL, _IOFBF, 65536);

    struct jpeg_decompress_struct dinfo;
    struct my_error_mgr derr;
    uint8_t *rowBuf = NULL;
    uint16_t *rgb565 = NULL;

    dinfo.err = jpeg_std_error(&derr.pub);
    derr.pub.error_exit = my_error_exit;
    derr.pub.output_message = my_output_message;
    if (setjmp(derr.setjmp_buffer)) {
        free(rgb565);
        free(rowBuf);
        jpeg_destroy_decompress(&dinfo);
        fclose(f);
        return NULL;
    }

    jpeg_create_decompress(&dinfo);
    jpeg_stdio_src(&dinfo, f);
    if (jpeg_read_header(&dinfo, TRUE) != JPEG_HEADER_OK) {
        jpeg_destroy_decompress(&dinfo);
        fclose(f);
        return NULL;
    }

    unsigned denom = 1;
    static const unsigned kDenoms[4] = { 8u, 4u, 2u, 1u };
    for (int i = 0; i < 4; i++) {
        unsigned d = kDenoms[i];
        if (dinfo.image_width / d >= (unsigned)reqW && dinfo.image_height / d >= (unsigned)reqH) {
            denom = d;
            break;
        }
    }
    while (denom < 8u && ((uint64_t)(dinfo.image_width / denom) * (uint64_t)(dinfo.image_height / denom)) > 1920ULL * 1280ULL) {
        denom *= 2u;
    }

    dinfo.scale_num = 1;
    dinfo.scale_denom = denom;
    dinfo.out_color_space = JCS_RGB;
    dinfo.dct_method = JDCT_IFAST;
    dinfo.do_fancy_upsampling = FALSE;
    dinfo.do_block_smoothing = FALSE;

    jpeg_start_decompress(&dinfo);
    unsigned outW = dinfo.output_width;
    unsigned outH = dinfo.output_height;
    if (outW == 0 || outH == 0 || dinfo.output_components != 3) {
        jpeg_finish_decompress(&dinfo);
        jpeg_destroy_decompress(&dinfo);
        fclose(f);
        return NULL;
    }

    rowBuf = (uint8_t *)malloc((size_t)outW * 3u);
    size_t totalPixels = (size_t)outW * (size_t)outH;
    rgb565 = (uint16_t *)malloc(totalPixels * sizeof(uint16_t));
    if (!rowBuf || !rgb565) {
        free(rgb565);
        free(rowBuf);
        jpeg_destroy_decompress(&dinfo);
        fclose(f);
        return NULL;
    }

    JSAMPROW rowPtr = rowBuf;
    uint16_t *dst = rgb565;
    while (dinfo.output_scanline < outH) {
        jpeg_read_scanlines(&dinfo, &rowPtr, 1);
        const uint8_t *src = rowBuf;
        for (unsigned x = 0; x < outW; x++) {
            uint16_t r = src[0];
            uint16_t g = src[1];
            uint16_t b = src[2];
            dst[x] = (uint16_t)(((r & 0xF8u) << 8) | ((g & 0xFCu) << 3) | (b >> 3));
            src += 3;
        }
        dst += outW;
    }

    jpeg_finish_decompress(&dinfo);
    jpeg_destroy_decompress(&dinfo);
    fclose(f);
    free(rowBuf);

    jint dims[2] = { (jint)outW, (jint)outH };
    (*env)->SetIntArrayRegion(env, jOutDims, 0, 2, dims);

    jshortArray jOut = (*env)->NewShortArray(env, (jsize)totalPixels);
    if (jOut) {
        (*env)->SetShortArrayRegion(env, jOut, 0, (jsize)totalPixels, (const jshort *)rgb565);
    }
    free(rgb565);
    return jOut;
}

static uint16_t rd_u16(const uint8_t *b, int at, int little) {
    return little ? (uint16_t)(b[at] | (b[at + 1] << 8))
                  : (uint16_t)((b[at] << 8) | b[at + 1]);
}

static uint32_t rd_u32(const uint8_t *b, int at, int little) {
    if (little) {
        return (uint32_t)b[at] | ((uint32_t)b[at + 1] << 8)
             | ((uint32_t)b[at + 2] << 16) | ((uint32_t)b[at + 3] << 24);
    }
    return ((uint32_t)b[at] << 24) | ((uint32_t)b[at + 1] << 16)
         | ((uint32_t)b[at + 2] << 8) | (uint32_t)b[at + 3];
}

static int parse_exif_orientation_c(const uint8_t *b, int tiff, int end, int fallback) {
    if (tiff + 8 > end) return fallback;
    int little = -1;
    if (b[tiff] == 'I' && b[tiff + 1] == 'I') little = 1;
    else if (b[tiff] == 'M' && b[tiff + 1] == 'M') little = 0;
    else return fallback;

    uint32_t ifd0 = rd_u32(b, tiff + 4, little);
    if (ifd0 < 8u || tiff + (int)ifd0 + 2 > end) return fallback;
    int count = (int)rd_u16(b, tiff + (int)ifd0, little);
    for (int i = 0; i < count; i++) {
        int entry = tiff + (int)ifd0 + 2 + 12 * i;
        if (entry + 12 > end) return fallback;
        uint16_t tag = rd_u16(b, entry, little);
        if (tag == 0x0112u) {
            uint16_t type = rd_u16(b, entry + 2, little);
            int val = (type == 3u) ? (int)rd_u16(b, entry + 8, little)
                                   : ((type == 4u) ? (int)rd_u32(b, entry + 8, little) : 0);
            if (val >= 1 && val <= 8) return val;
        }
    }
    return fallback;
}

static int parse_mpf_preview_c(const uint8_t *b, int tiff, int end, uint32_t *outOff, uint32_t *outSize) {
    if (tiff + 8 > end) return 0;
    int little = -1;
    if (b[tiff] == 'I' && b[tiff + 1] == 'I') little = 1;
    else if (b[tiff] == 'M' && b[tiff + 1] == 'M') little = 0;
    else return 0;

    uint32_t ifd = rd_u32(b, tiff + 4, little);
    if (ifd < 8u || tiff + (int)ifd + 2 > end) return 0;
    int count = (int)rd_u16(b, tiff + (int)ifd, little);
    uint32_t bestAt = 0, bestSz = 0;
    int bestRank = 0;
    for (int i = 0; i < count; i++) {
        int entry = tiff + (int)ifd + 2 + 12 * i;
        if (entry + 12 > end) return 0;
        if (rd_u16(b, entry, little) != 0xB002u) continue;
        uint32_t bytes = rd_u32(b, entry + 4, little);
        uint32_t values = rd_u32(b, entry + 8, little);
        if ((bytes % 16u) != 0u || (uint64_t)tiff + values + bytes > (uint64_t)end) return 0;
        int nEntries = (int)(bytes / 16u);
        for (int j = 0; j < nEntries; j++) {
            int e = tiff + (int)values + 16 * j;
            uint32_t type = rd_u32(b, e, little) & 0xFFFFFFu;
            uint32_t sz = rd_u32(b, e + 4, little);
            uint32_t off = rd_u32(b, e + 8, little);
            int rank = (type == 0x010002u) ? 3 : ((type == 0x010003u) ? 2 : ((type == 0x010001u) ? 1 : 0));
            if (j == 0 || off == 0u || rank == 0 || rank <= bestRank) continue;
            bestAt = (uint32_t)tiff + off;
            bestSz = sz;
            bestRank = rank;
        }
    }
    if (bestRank == 0) return 0;
    *outOff = bestAt;
    *outSize = bestSz;
    return 1;
}

JNIEXPORT jshortArray JNICALL
Java_com_nex6_filmsim_NativeLut_decodePhotoPreviewRgb565(
    JNIEnv *env, jclass cls,
    jstring jPath, jint reqW, jint reqH, jintArray jOutInfo
) {
    (void)cls;
    if (!jPath || !jOutInfo || reqW < 16 || reqH < 16) return NULL;
    if ((*env)->GetArrayLength(env, jOutInfo) < 3) return NULL;

    const char *path = (*env)->GetStringUTFChars(env, jPath, NULL);
    if (!path) return NULL;
    FILE *f = fopen(path, "rb");
    (*env)->ReleaseStringUTFChars(env, jPath, path);
    if (!f) return NULL;
    setvbuf(f, NULL, _IOFBF, 65536);

    fseek(f, 0, SEEK_END);
    long fileLen = ftell(f);
    fseek(f, 0, SEEK_SET);
    if (fileLen < 4) {
        fclose(f);
        return NULL;
    }

    size_t headCap = (fileLen < 131072L) ? (size_t)fileLen : 131072u;
    uint8_t *head = (uint8_t *)malloc(headCap);
    uint8_t *mpfBuf = NULL;
    int orientation = 1;
    int useMpf = 0;
    uint32_t mpfSize = 0;

    if (head) {
        size_t got = fread(head, 1, headCap, f);
        if (got >= 4 && head[0] == 0xFF && head[1] == 0xD8) {
            size_t at = 2;
            uint32_t previewAt = 0, previewSz = 0;
            int hasMpf = 0;
            while (at + 4 <= got && head[at] == 0xFF) {
                uint8_t marker = head[at + 1];
                if (marker == 0xD8 || (marker >= 0xD0 && marker <= 0xD7) || marker == 0x01) {
                    at += 2;
                    continue;
                }
                if (marker == 0xDA || marker == 0xD9) break;
                uint16_t segSz = rd_u16(head, (int)at + 2, 0);
                if (segSz < 2) break;
                int data = (int)at + 4;
                int end = (int)at + 2 + (int)segSz;
                if ((size_t)end > got) break;
                if (marker == 0xE1 && data + 6 <= end && memcmp(head + data, "Exif\0\0", 6) == 0) {
                    orientation = parse_exif_orientation_c(head, data + 6, end, orientation);
                } else if (marker == 0xE2 && data + 4 <= end && memcmp(head + data, "MPF\0", 4) == 0) {
                    if (parse_mpf_preview_c(head, data + 4, end, &previewAt, &previewSz)) {
                        hasMpf = 1;
                    }
                }
                at = (size_t)end;
            }
            if (hasMpf && previewSz >= 4u && previewSz <= 4u * 1024u * 1024u
                    && (long)previewAt + (long)previewSz <= fileLen) {
                mpfBuf = (uint8_t *)malloc(previewSz);
                if (mpfBuf) {
                    if (fseek(f, (long)previewAt, SEEK_SET) == 0
                            && fread(mpfBuf, 1, previewSz, f) == previewSz
                            && mpfBuf[0] == 0xFF && mpfBuf[1] == 0xD8) {
                        useMpf = 1;
                        mpfSize = previewSz;
                    } else {
                        free(mpfBuf);
                        mpfBuf = NULL;
                    }
                }
            }
        }
        free(head);
        head = NULL;
    }

    if (!useMpf) {
        fseek(f, 0, SEEK_SET);
    }

    struct jpeg_decompress_struct dinfo;
    struct my_error_mgr derr;
    uint8_t *rowBuf = NULL;
    uint16_t *rgb565 = NULL;

    dinfo.err = jpeg_std_error(&derr.pub);
    derr.pub.error_exit = my_error_exit;
    derr.pub.output_message = my_output_message;
    if (setjmp(derr.setjmp_buffer)) {
        free(rgb565);
        free(rowBuf);
        jpeg_destroy_decompress(&dinfo);
        free(mpfBuf);
        fclose(f);
        return NULL;
    }

    jpeg_create_decompress(&dinfo);
    if (useMpf) {
        jpeg_mem_src(&dinfo, mpfBuf, (unsigned long)mpfSize);
    } else {
        jpeg_stdio_src(&dinfo, f);
    }
    if (jpeg_read_header(&dinfo, TRUE) != JPEG_HEADER_OK) {
        jpeg_destroy_decompress(&dinfo);
        free(mpfBuf);
        fclose(f);
        return NULL;
    }

    unsigned denom = 1;
    static const unsigned kDenoms[4] = { 8u, 4u, 2u, 1u };
    for (int i = 0; i < 4; i++) {
        unsigned d = kDenoms[i];
        if (dinfo.image_width / d >= (unsigned)reqW && dinfo.image_height / d >= (unsigned)reqH) {
            denom = d;
            break;
        }
    }
    while (denom < 8u && ((uint64_t)(dinfo.image_width / denom) * (uint64_t)(dinfo.image_height / denom)) > 1920ULL * 1280ULL) {
        denom *= 2u;
    }

    dinfo.scale_num = 1;
    dinfo.scale_denom = denom;
    dinfo.out_color_space = JCS_RGB;
    dinfo.dct_method = JDCT_IFAST;
    dinfo.do_fancy_upsampling = FALSE;
    dinfo.do_block_smoothing = FALSE;

    jpeg_start_decompress(&dinfo);
    unsigned outW = dinfo.output_width;
    unsigned outH = dinfo.output_height;
    if (outW == 0 || outH == 0 || dinfo.output_components != 3) {
        jpeg_finish_decompress(&dinfo);
        jpeg_destroy_decompress(&dinfo);
        free(mpfBuf);
        fclose(f);
        return NULL;
    }

    rowBuf = (uint8_t *)malloc((size_t)outW * 3u);
    size_t totalPixels = (size_t)outW * (size_t)outH;
    rgb565 = (uint16_t *)malloc(totalPixels * sizeof(uint16_t));
    if (!rowBuf || !rgb565) {
        free(rgb565);
        free(rowBuf);
        jpeg_destroy_decompress(&dinfo);
        free(mpfBuf);
        fclose(f);
        return NULL;
    }

    JSAMPROW rowPtr = rowBuf;
    uint16_t *dst = rgb565;
    while (dinfo.output_scanline < outH) {
        jpeg_read_scanlines(&dinfo, &rowPtr, 1);
        const uint8_t *src = rowBuf;
        for (unsigned x = 0; x < outW; x++) {
            uint16_t r = src[0];
            uint16_t g = src[1];
            uint16_t b = src[2];
            dst[x] = (uint16_t)(((r & 0xF8u) << 8) | ((g & 0xFCu) << 3) | (b >> 3));
            src += 3;
        }
        dst += outW;
    }

    jpeg_finish_decompress(&dinfo);
    jpeg_destroy_decompress(&dinfo);
    free(mpfBuf);
    fclose(f);
    free(rowBuf);

    jint info[3] = { (jint)outW, (jint)outH, (jint)orientation };
    (*env)->SetIntArrayRegion(env, jOutInfo, 0, 3, info);

    jshortArray jOut = (*env)->NewShortArray(env, (jsize)totalPixels);
    if (jOut) {
        (*env)->SetShortArrayRegion(env, jOut, 0, (jsize)totalPixels, (const jshort *)rgb565);
    }
    free(rgb565);
    return jOut;
}

/* ============================================================================
 * Zero-copy Sony OptimizedImage (UYVY) hardware pipeline support
 * ============================================================================ */

typedef const char *(*fn_getProperty)(void *, const char *);
typedef int (*fn_getPhysInfo)(void *, unsigned *, unsigned *);
typedef void *(*fn_getInstance)(void);
typedef int (*fn_mapShared)(void *, unsigned, unsigned, void **, void **, unsigned *, int *);
typedef int (*fn_unmapShared)(void *, void *, unsigned, int);

static void *s_camseq_lib = NULL;
static fn_getProperty s_getProperty = NULL;
static fn_getPhysInfo s_getPhysInfo = NULL;
static fn_getInstance s_getInstance = NULL;
static fn_mapShared s_mapShared = NULL;
static fn_unmapShared s_unmapShared = NULL;

static int resolve_camseq_symbols(void) {
    if (s_getProperty && s_getInstance && s_mapShared && s_unmapShared) return 0;
    if (!s_camseq_lib) {
        s_camseq_lib = dlopen("libcameraseq.so", RTLD_NOW);
        if (!s_camseq_lib) return -101;
    }
    s_getProperty = (fn_getProperty)dlsym(s_camseq_lib, "_ZN6scalar18DeviceMemoryDiadem11getPropertyEPKc");
    s_getPhysInfo = (fn_getPhysInfo)dlsym(s_camseq_lib, "_ZN6scalar18DeviceMemoryDiadem21getPhysicalMemoryInfoERjS1_");
    s_getInstance = (fn_getInstance)dlsym(s_camseq_lib, "_ZN6scalar13CameraSeqUtil11getInstanceEv");
    s_mapShared = (fn_mapShared)dlsym(s_camseq_lib, "_ZN6scalar13CameraSeqUtil15mapSharedMemoryEjjPPvS2_PjPi");
    s_unmapShared = (fn_unmapShared)dlsym(s_camseq_lib, "_ZN6scalar13CameraSeqUtil17unmapSharedMemoryEPvji");
    if (!s_getProperty || !s_getInstance || !s_mapShared || !s_unmapShared) {
        return -102;
    }
    return 0;
}

static int get_prop_uint(void *mem, const char *key, unsigned *out) {
    const char *p = s_getProperty(mem, key);
    if (!p) return -1;
    char *end = NULL;
    long long v = strtoll(p, &end, 0);
    if (!end || *end != '\0') return -2;
    *out = (unsigned)(uint32_t)v;
    return 0;
}

JNIEXPORT jint JNICALL
Java_com_nex6_filmsim_NativeLut_checkHwPipeline(JNIEnv *env, jclass cls) {
    (void)cls;
    int rc = resolve_camseq_symbols();
    if (rc != 0) return rc;
    jclass c = (*env)->FindClass(env, "com/sony/scalar/graphics/OptimizedImage");
    if (!c) { (*env)->ExceptionClear(env); return -103; }
    jfieldID fid = (*env)->GetFieldID(env, c, "mNativeMemory", "I");
    (*env)->DeleteLocalRef(env, c);
    if (!fid) { (*env)->ExceptionClear(env); return -104; }
    return 0;
}

#define UV_MAX_CAP 16384u

static uint32_t *s_uvArena = NULL;
static uint32_t s_uvArenaCap = 0;
static uint32_t *s_uvPtr[65536];
static uint16_t s_uvReady[65536];
static uint16_t s_uvSlotOwner[UV_MAX_CAP];
static uint8_t s_uvSlotValid[UV_MAX_CAP];
static uint16_t s_uvFreeSlots[UV_MAX_CAP];
static uint32_t s_uvFreeTop = 0;
static uint32_t s_uvEvictCursor = 0;
static uint32_t s_uvCacheHash = 0;
static int s_uvCacheLutSize = -1;
static uint8_t *s_cachedLut8 = NULL;
static int s_cachedIdxLut[256];
static int s_cachedFracLut[256];
static pthread_mutex_t s_uvArenaLock = PTHREAD_MUTEX_INITIALIZER;
static pthread_mutex_t s_uvLocks[64];
static pthread_once_t s_uvLocksOnce = PTHREAD_ONCE_INIT;
static uint32_t s_shotCounter = 0;

static void init_uv_locks(void) {
    for (int i = 0; i < 64; i++) {
        pthread_mutex_init(&s_uvLocks[i], NULL);
    }
}

static inline uint32_t pack_yuv_entry(int ro, int go, int bo) {
    uint32_t ny = (uint32_t)clamp_u8((77 * ro + 150 * go + 29 * bo + 128) >> 8);
    uint32_t nu = (uint32_t)clamp_u8(((-43 * ro - 85 * go + 128 * bo + 128) >> 8) + 128);
    uint32_t nv = (uint32_t)clamp_u8(((128 * ro - 107 * go - 21 * bo + 128) >> 8) + 128);
    return nu | (nv << 10) | (ny << 20);
}

static void box_blur_1d_h(const uint8_t *src, uint8_t *dst, int gw, int gh, int r) {
    if (r <= 0) {
        memcpy(dst, src, (size_t)gw * (size_t)gh);
        return;
    }
    int win = 2 * r + 1;
    uint32_t inv = (65536u + (uint32_t)(win >> 1)) / (uint32_t)win;
    for (int y = 0; y < gh; y++) {
        const uint8_t *row = src + (size_t)y * (size_t)gw;
        uint8_t *out = dst + (size_t)y * (size_t)gw;
        uint32_t sum = (uint32_t)(r + 1) * (uint32_t)row[0];
        for (int k = 1; k <= r; k++) {
            int idx = (k < gw) ? k : (gw - 1);
            sum += (uint32_t)row[idx];
        }
        if (gw > win) {
            int midEnd = gw - r - 1;
            for (int x = 0; x < r; x++) {
                out[x] = (uint8_t)((sum * inv + 32768u) >> 16);
                sum += (uint32_t)row[x + r + 1] - (uint32_t)row[0];
            }
            for (int x = r; x < midEnd; x++) {
                out[x] = (uint8_t)((sum * inv + 32768u) >> 16);
                sum += (uint32_t)row[x + r + 1] - (uint32_t)row[x - r];
            }
            for (int x = midEnd; x < gw; x++) {
                out[x] = (uint8_t)((sum * inv + 32768u) >> 16);
                sum += (uint32_t)row[gw - 1] - (uint32_t)row[x - r];
            }
        } else {
            for (int x = 0; x < gw; x++) {
                out[x] = (uint8_t)((sum * inv + 32768u) >> 16);
                int addIdx = x + r + 1;
                if (addIdx >= gw) addIdx = gw - 1;
                int subIdx = x - r;
                if (subIdx < 0) subIdx = 0;
                sum += (uint32_t)row[addIdx] - (uint32_t)row[subIdx];
            }
        }
    }
}

static void box_blur_1d_v(const uint8_t *src, uint8_t *dst, int gw, int gh, int r) {
    if (r <= 0) {
        memcpy(dst, src, (size_t)gw * (size_t)gh);
        return;
    }
    int win = 2 * r + 1;
    uint32_t inv = (65536u + (uint32_t)(win >> 1)) / (uint32_t)win;
    uint32_t *colSum = (uint32_t *)malloc((size_t)gw * sizeof(uint32_t));
    if (!colSum) {
        for (int x = 0; x < gw; x++) {
            const uint8_t *col = src + x;
            uint8_t *out = dst + x;
            uint32_t sum = (uint32_t)(r + 1) * (uint32_t)col[0];
            for (int k = 1; k <= r; k++) {
                int idx = (k < gh) ? k : (gh - 1);
                sum += (uint32_t)col[(size_t)idx * (size_t)gw];
            }
            for (int y = 0; y < gh; y++) {
                out[(size_t)y * (size_t)gw] = (uint8_t)((sum * inv + 32768u) >> 16);
                int addIdx = y + r + 1;
                if (addIdx >= gh) addIdx = gh - 1;
                int subIdx = y - r;
                if (subIdx < 0) subIdx = 0;
                sum += (uint32_t)col[(size_t)addIdx * (size_t)gw]
                     - (uint32_t)col[(size_t)subIdx * (size_t)gw];
            }
        }
        return;
    }
    for (int x = 0; x < gw; x++) {
        colSum[x] = (uint32_t)(r + 1) * (uint32_t)src[x];
    }
    for (int k = 1; k <= r; k++) {
        int idx = (k < gh) ? k : (gh - 1);
        const uint8_t *kRow = src + (size_t)idx * (size_t)gw;
        for (int x = 0; x < gw; x++) {
            colSum[x] += (uint32_t)kRow[x];
        }
    }
    if (gh > win) {
        int midEnd = gh - r - 1;
        for (int y = 0; y < r; y++) {
            uint8_t *outRow = dst + (size_t)y * (size_t)gw;
            const uint8_t *addRow = src + (size_t)(y + r + 1) * (size_t)gw;
            for (int x = 0; x < gw; x++) {
                outRow[x] = (uint8_t)((colSum[x] * inv + 32768u) >> 16);
                colSum[x] += (uint32_t)addRow[x] - (uint32_t)src[x];
            }
        }
        for (int y = r; y < midEnd; y++) {
            uint8_t *outRow = dst + (size_t)y * (size_t)gw;
            const uint8_t *addRow = src + (size_t)(y + r + 1) * (size_t)gw;
            const uint8_t *subRow = src + (size_t)(y - r) * (size_t)gw;
            for (int x = 0; x < gw; x++) {
                outRow[x] = (uint8_t)((colSum[x] * inv + 32768u) >> 16);
                colSum[x] += (uint32_t)addRow[x] - (uint32_t)subRow[x];
            }
        }
        const uint8_t *lastRow = src + (size_t)(gh - 1) * (size_t)gw;
        for (int y = midEnd; y < gh; y++) {
            uint8_t *outRow = dst + (size_t)y * (size_t)gw;
            const uint8_t *subRow = src + (size_t)(y - r) * (size_t)gw;
            for (int x = 0; x < gw; x++) {
                outRow[x] = (uint8_t)((colSum[x] * inv + 32768u) >> 16);
                colSum[x] += (uint32_t)lastRow[x] - (uint32_t)subRow[x];
            }
        }
    } else {
        for (int y = 0; y < gh; y++) {
            uint8_t *outRow = dst + (size_t)y * (size_t)gw;
            int addIdx = y + r + 1;
            if (addIdx >= gh) addIdx = gh - 1;
            int subIdx = y - r;
            if (subIdx < 0) subIdx = 0;
            const uint8_t *addRow = src + (size_t)addIdx * (size_t)gw;
            const uint8_t *subRow = src + (size_t)subIdx * (size_t)gw;
            for (int x = 0; x < gw; x++) {
                outRow[x] = (uint8_t)((colSum[x] * inv + 32768u) >> 16);
                colSum[x] += (uint32_t)addRow[x] - (uint32_t)subRow[x];
            }
        }
    }
    free(colSum);
}

static const uint8_t kHaloPostLut[256] = {
      0,   0,   0,   0,  13,  15,  17,  19,  21,  23,  25,  27,  28,  30,  32,  33,
     35,  36,  38,  39,  41,  42,  44,  45,  47,  48,  49,  51,  52,  53,  55,  56,
     57,  59,  60,  61,  62,  64,  65,  66,  67,  68,  70,  71,  72,  73,  74,  75,
     77,  78,  79,  80,  81,  82,  83,  85,  86,  87,  88,  89,  90,  91,  92,  93,
     94,  95,  96,  97,  98,  99, 101, 102, 103, 104, 105, 106, 107, 108, 109, 110,
    111, 112, 113, 114, 115, 116, 117, 118, 119, 120, 120, 121, 122, 123, 124, 125,
    126, 127, 128, 129, 130, 131, 132, 133, 134, 135, 136, 136, 137, 138, 139, 140,
    141, 142, 143, 144, 145, 146, 146, 147, 148, 149, 150, 151, 152, 153, 153, 154,
    155, 156, 157, 158, 159, 160, 160, 161, 162, 163, 164, 165, 166, 166, 167, 168,
    169, 170, 171, 172, 172, 173, 174, 175, 176, 177, 177, 178, 179, 180, 181, 181,
    182, 183, 184, 185, 186, 186, 187, 188, 189, 190, 190, 191, 192, 193, 194, 194,
    195, 196, 197, 198, 198, 199, 200, 201, 202, 202, 203, 204, 205, 206, 206, 207,
    208, 209, 209, 210, 211, 212, 213, 213, 214, 215, 216, 216, 217, 218, 219, 219,
    220, 221, 222, 222, 223, 224, 225, 226, 226, 227, 228, 229, 229, 230, 231, 232,
    232, 233, 234, 235, 235, 236, 237, 237, 238, 239, 240, 240, 241, 242, 243, 243,
    244, 245, 246, 246, 247, 248, 248, 249, 250, 251, 251, 252, 253, 254, 254, 255
};

static uint8_t *build_halation_map(
    const uint8_t *imgBase, unsigned w, unsigned h, size_t stride,
    int radiusLevel, int threshLevel, int areaLimitLevel,
    int *outGw, int *outGh, uint8_t **outRowNonZero
) {
    *outRowNonZero = NULL;
    if (w < 16 || h < 16) return NULL;
    int gw = (int)((w + 3u) >> 2);
    int gh = (int)((h + 3u) >> 2);
    size_t gridBytes = (size_t)gw * (size_t)gh;
    unsigned pairs = w >> 1;
    size_t rowBytes = (size_t)pairs * 4u;

    uint8_t *grid = (uint8_t *)calloc(gridBytes, 1);
    uint8_t *tmp = (uint8_t *)malloc(gridBytes);
    uint8_t *rowBuf = (uint8_t *)malloc(rowBytes);
    if (!grid || !tmp || !rowBuf) {
        free(rowBuf);
        free(tmp);
        free(grid);
        return NULL;
    }

    /* Smooth soft-knee nonlinear curve (~t^2.35) so intensity maps smoothly
       without patchy on/off cutoffs along light sources. */
    static const int kKnee[5] = { 148, 172, 192, 214, 232 };
    int idxTh = (threshLevel < 0) ? 0 : (threshLevel > 4 ? 4 : threshLevel);
    const int knee = kKnee[idxTh];
    int denom = 255 - knee;
    if (denom < 1) denom = 1;
    uint8_t exLut[256];
    for (int y = 0; y < 256; y++) {
        if (y <= knee) {
            exLut[y] = 0;
        } else {
            int t = ((y - knee) * 255) / denom;
            if (t > 255) t = 255;
            int t2 = (t * t + 128) >> 8;
            int t3 = (t2 * t + 128) >> 8;
            int ex = (t2 * 5 + t3 * 3 + 4) >> 3;
            exLut[y] = (uint8_t)(ex > 255 ? 255 : ex);
        }
    }

    unsigned brightCells = 0u;
    for (unsigned row = 0; row < h; row += 4u) {
        memcpy(rowBuf, imgBase + (size_t)row * stride, rowBytes);
        const uint32_t *lp = (const uint32_t *)rowBuf;
        int gy = (int)(row >> 2);
        if (gy >= gh) gy = gh - 1;
        uint8_t *grow = grid + (size_t)gy * (size_t)gw;
        for (unsigned col = 0; col < pairs; col++) {
            uint32_t px = lp[col];
            int y0 = (int)((px >> 8) & 0xFFu);
            int y1 = (int)(px >> 24);
            int ex = (int)exLut[(y0 > y1) ? y0 : y1];
            if (ex > 0) {
                int gx = (int)(col >> 1);
                if (gx >= gw) gx = gw - 1;
                if (grow[gx] < 24 && ex >= 24) brightCells++;
                if (ex > (int)grow[gx]) grow[gx] = (uint8_t)ex;
            }
        }
    }
    free(rowBuf);
    if (brightCells == 0u) {
        free(tmp);
        free(grid);
        return NULL;
    }
    if (areaLimitLevel > 0 && areaLimitLevel < 7) {
        static const unsigned kAreaDenom[7] = { 0u, 2u, 3u, 5u, 8u, 12u, 20u };
        if ((uint64_t)brightCells * (uint64_t)kAreaDenom[areaLimitLevel]
                > (uint64_t)gw * (uint64_t)gh) {
            free(tmp);
            free(grid);
            return NULL;
        }
    }

    int idxRad = (radiusLevel < 0) ? 0 : (radiusLevel > 5 ? 5 : radiusLevel);
    static const int kRad16[6] = { 2, 4, 8, 14, 22, 32 };
    static const int kRad4[6]  = { 1, 2, 4,  7, 11, 16 };
    int r = (w >= 3200u) ? kRad16[idxRad] : kRad4[idxRad];
    for (int pass = 0; pass < 3; pass++) {
        box_blur_1d_h(grid, tmp, gw, gh, r);
        box_blur_1d_v(tmp, grid, gw, gh, r);
    }
    free(tmp);

    for (size_t i = 0; i < gridBytes; i++) {
        grid[i] = kHaloPostLut[grid[i]];
    }

    uint8_t *rowNZ = (uint8_t *)calloc((size_t)gh, 1);
    if (rowNZ) {
        for (int gy = 0; gy < gh; gy++) {
            const uint8_t *grow = grid + (size_t)gy * (size_t)gw;
            for (int gx = 0; gx < gw; gx++) {
                if (grow[gx] != 0) {
                    rowNZ[gy] = 1;
                    break;
                }
            }
        }
        *outRowNonZero = rowNZ;
    }

    *outGw = gw;
    *outGh = gh;
    return grid;
}

typedef struct {
    uint8_t *imgBase;
    unsigned stride;
    unsigned pairs;
    unsigned rowStart;
    unsigned rowEnd;
    const uint8_t *lut8;
    int strideG;
    int strideB;
    const int *idxLut;
    const int *fracLut;
    const uint16_t *readySnapshot;
    int grainStrength;
    int grainSize;
    int grainTexture;
    int grainColor;
    int haloGain;
    const uint16_t *lumaScale;
    const uint16_t *chromaScale;
    const uint8_t *haloGrid;
    const uint8_t *haloRowNonZero;
    int haloGw;
    int haloGh;
    int halfRes;
    int fastUv;
    int singleThread;
    uint32_t rng;
} uyvy_worker_t;

__attribute__((noinline))
static uint64_t uyvy_eval_direct(
    const uyvy_worker_t *wkr,
    uint32_t uv, uint32_t y0, uint32_t y1
) {
    int u = (int)(uv >> 8);
    int v = (int)(uv & 0xFFu);
    int cb = u - 128;
    int cr = v - 128;
    int dR = (359 * cr) >> 8;
    int dG = (88 * cb + 183 * cr) >> 8;
    int dB = (454 * cb) >> 8;

    int ro, go, bo;
    int iy0 = (int)y0;
    eval_lut_tetra_fast(wkr->lut8, wkr->strideG, wkr->strideB, wkr->idxLut, wkr->fracLut,
                        clamp_u8(iy0 + dR), clamp_u8(iy0 - dG), clamp_u8(iy0 + dB), &ro, &go, &bo);
    uint32_t outA = pack_yuv_entry(ro, go, bo);

    int iy1 = (int)y1;
    eval_lut_tetra_fast(wkr->lut8, wkr->strideG, wkr->strideB, wkr->idxLut, wkr->fracLut,
                        clamp_u8(iy1 + dR), clamp_u8(iy1 - dG), clamp_u8(iy1 + dB), &ro, &go, &bo);
    uint32_t outB = pack_yuv_entry(ro, go, bo);
    return ((uint64_t)outB << 32) | (uint64_t)outA;
}

__attribute__((noinline))
static uint64_t uyvy_cache_miss(
    const uyvy_worker_t *wkr,
    uint16_t *localReady, uint8_t **localDeniedPtr,
    uint32_t uv, uint32_t mask, uint32_t y0, uint32_t y1
) {
    uint8_t *localDenied = localDeniedPtr ? *localDeniedPtr : NULL;
    if (!s_uvArena || !localReady || (localDenied && localDenied[uv])) {
        return uyvy_eval_direct(wkr, uv, y0, y1);
    }

    if (!wkr->singleThread) pthread_mutex_lock(&s_uvLocks[uv & 63u]);
    uint32_t *blk = s_uvPtr[uv];
    if (!blk) {
        if (!wkr->singleThread) pthread_mutex_lock(&s_uvArenaLock);
        if (s_uvFreeTop > 0u) {
            uint32_t slot = s_uvFreeSlots[--s_uvFreeTop];
            s_uvSlotOwner[slot] = (uint16_t)uv;
            s_uvSlotValid[slot] = 1;
            blk = s_uvArena + (size_t)slot * 256u;
            s_uvPtr[uv] = blk;
        }
        if (!wkr->singleThread) pthread_mutex_unlock(&s_uvArenaLock);
    }
    if (!blk) {
        if (!wkr->singleThread) pthread_mutex_unlock(&s_uvLocks[uv & 63u]);
        if (localDeniedPtr && !localDenied) {
            localDenied = (uint8_t *)calloc(65536, 1);
            *localDeniedPtr = localDenied;
        }
        if (localDenied) localDenied[uv] = 1;
        return uyvy_eval_direct(wkr, uv, y0, y1);
    }

    uint32_t missing = mask & ~(uint32_t)s_uvReady[uv];
    if (missing) {
        int u = (int)(uv >> 8);
        int v = (int)(uv & 0xFFu);
        int cb = u - 128;
        int cr = v - 128;
        int dR = (359 * cr) >> 8;
        int dG = (88 * cb + 183 * cr) >> 8;
        int dB = (454 * cb) >> 8;
        for (uint32_t bit = 0; bit < 16; bit++) {
            if (missing & (1u << bit)) {
                int baseY = (int)(bit << 4);
                for (int j = 0; j < 16; j++) {
                    int y = baseY + j;
                    int ro, go, bo;
                    eval_lut_tetra_fast(wkr->lut8, wkr->strideG, wkr->strideB, wkr->idxLut, wkr->fracLut,
                                        clamp_u8(y + dR), clamp_u8(y - dG), clamp_u8(y + dB), &ro, &go, &bo);
                    blk[y] = pack_yuv_entry(ro, go, bo);
                }
            }
        }
        s_uvReady[uv] |= (uint16_t)missing;
    }

    uint16_t rdy = s_uvReady[uv];
    if (!wkr->singleThread) pthread_mutex_unlock(&s_uvLocks[uv & 63u]);
    localReady[uv] = rdy;
    return ((uint64_t)blk[y1] << 32) | (uint64_t)blk[y0];
}

static inline uint32_t xorshift32(uint32_t *state) {
    uint32_t x = *state;
    x ^= x << 13;
    x ^= x >> 17;
    x ^= x << 5;
    *state = x;
    return x;
}

__attribute__((noinline))
static void apply_lut_row_full(
    uint32_t *lp, unsigned pairs,
    const uyvy_worker_t *wkr,
    uint16_t *localReady, uint8_t **localDeniedPtr
) {
    uint32_t * const *uvPtr = s_uvPtr;
    uint32_t *end = lp + pairs;
    const uint32_t uvMask = wkr->fastUv ? 0xFEu : 0xFFu;
    const uint32_t uvOr = wkr->fastUv ? 1u : 0u;
    if (!localReady) {
        while (lp != end) {
            uint32_t px = *lp;
            uint32_t uv = (((px & uvMask) | uvOr) << 8) | (((px >> 16) & uvMask) | uvOr);
            uint32_t y0 = (px >> 8) & 0xFFu;
            uint32_t y1 = px >> 24;
            uint64_t ab = uyvy_eval_direct(wkr, uv, y0, y1);
            uint32_t a = (uint32_t)ab;
            uint32_t b = (uint32_t)(ab >> 32);
            uint32_t uvSum = a + b + 0x00000401u;
            uint32_t nu = (uvSum >> 1) & 0xFFu;
            uint32_t nv = (uvSum >> 11) & 0xFFu;
            *lp++ = nu | ((a >> 20) << 8) | (nv << 16) | ((b >> 20) << 24);
        }
        return;
    }
    uint32_t lastUv = 0xFFFFFFFFu, prevUv = 0xFFFFFFFFu;
    uint16_t lastReady = 0, prevReady = 0;
    const uint32_t *lastBlk = NULL, *prevBlk = NULL;
    while (lp != end) {
        uint32_t px = *lp;
        uint32_t uv = (((px & uvMask) | uvOr) << 8) | (((px >> 16) & uvMask) | uvOr);
        uint32_t y0 = (px >> 8) & 0xFFu;
        uint32_t y1 = px >> 24;
        uint32_t mask = (1u << (y0 >> 4)) | (1u << (y1 >> 4));
        if (uv != lastUv) {
            if (uv == prevUv) {
                uint32_t tUv = lastUv; lastUv = prevUv; prevUv = tUv;
                uint16_t tR = lastReady; lastReady = prevReady; prevReady = tR;
                const uint32_t *tB = lastBlk; lastBlk = prevBlk; prevBlk = tB;
            } else {
                prevUv = lastUv; prevReady = lastReady; prevBlk = lastBlk;
                lastUv = uv;
                lastReady = localReady[uv];
                lastBlk = uvPtr[uv];
            }
        }
        uint32_t a, b;
        if (__builtin_expect((lastReady & mask) == mask, 1)) {
            a = lastBlk[y0];
            b = lastBlk[y1];
        } else {
            uint64_t ab = uyvy_cache_miss(wkr, localReady, localDeniedPtr, uv, mask, y0, y1);
            a = (uint32_t)ab;
            b = (uint32_t)(ab >> 32);
            lastReady = localReady[uv];
            lastBlk = uvPtr[uv];
        }
        uint32_t uvSum = a + b + 0x00000401u;
        uint32_t nu = (uvSum >> 1) & 0xFFu;
        uint32_t nv = (uvSum >> 11) & 0xFFu;
        *lp++ = nu | ((a >> 20) << 8) | (nv << 16) | ((b >> 20) << 24);
    }
}

__attribute__((noinline))
static void apply_lut_row_half(
    uint32_t *lp, unsigned pairs,
    const uyvy_worker_t *wkr,
    uint16_t *localReady, uint8_t **localDeniedPtr
) {
    uint32_t * const *uvPtr = s_uvPtr;
    uint32_t *end = lp + pairs;
    const uint32_t uvMask = wkr->fastUv ? 0xFEu : 0xFFu;
    const uint32_t uvOr = wkr->fastUv ? 1u : 0u;
    if (!localReady) {
        while (lp != end) {
            uint32_t px = *lp;
            uint32_t uv = (((px & uvMask) | uvOr) << 8) | (((px >> 16) & uvMask) | uvOr);
            uint32_t ym = (((px >> 8) & 0xFFu) + (px >> 24)) >> 1;
            uint32_t a = (uint32_t)uyvy_eval_direct(wkr, uv, ym, ym);
            uint32_t nu = a & 0xFFu;
            uint32_t nv = (a >> 10) & 0xFFu;
            uint32_t ny = a >> 20;
            *lp++ = nu | (ny << 8) | (nv << 16) | (ny << 24);
        }
        return;
    }
    uint32_t lastUv = 0xFFFFFFFFu, prevUv = 0xFFFFFFFFu;
    uint16_t lastReady = 0, prevReady = 0;
    const uint32_t *lastBlk = NULL, *prevBlk = NULL;
    while (lp != end) {
        uint32_t px = *lp;
        uint32_t uv = (((px & uvMask) | uvOr) << 8) | (((px >> 16) & uvMask) | uvOr);
        uint32_t ym = (((px >> 8) & 0xFFu) + (px >> 24)) >> 1;
        uint32_t mask = 1u << (ym >> 4);
        if (uv != lastUv) {
            if (uv == prevUv) {
                uint32_t tUv = lastUv; lastUv = prevUv; prevUv = tUv;
                uint16_t tR = lastReady; lastReady = prevReady; prevReady = tR;
                const uint32_t *tB = lastBlk; lastBlk = prevBlk; prevBlk = tB;
            } else {
                prevUv = lastUv; prevReady = lastReady; prevBlk = lastBlk;
                lastUv = uv;
                lastReady = localReady[uv];
                lastBlk = uvPtr[uv];
            }
        }
        uint32_t a;
        if (__builtin_expect((lastReady & mask) == mask, 1)) {
            a = lastBlk[ym];
        } else {
            uint64_t ab = uyvy_cache_miss(wkr, localReady, localDeniedPtr, uv, mask, ym, ym);
            a = (uint32_t)ab;
            lastReady = localReady[uv];
            lastBlk = uvPtr[uv];
        }
        uint32_t nu = a & 0xFFu;
        uint32_t nv = (a >> 10) & 0xFFu;
        uint32_t ny = a >> 20;
        *lp++ = nu | (ny << 8) | (nv << 16) | (ny << 24);
    }
}

__attribute__((noinline))
static void apply_halation_row(
    uint32_t *lp, unsigned pairs,
    const uint8_t *haloGrid, int haloGw, int haloGh,
    unsigned row, int haloGain
) {
    int gy0 = (int)(row >> 2);
    if (gy0 >= haloGh) gy0 = haloGh - 1;
    int gy1 = (gy0 + 1 < haloGh) ? (gy0 + 1) : gy0;
    int fy = (int)(row & 3u);
    int ify = 4 - fy;
    const uint8_t *hr0 = haloGrid + (size_t)gy0 * (size_t)haloGw;
    const uint8_t *hr1 = haloGrid + (size_t)gy1 * (size_t)haloGw;

    unsigned col = 0;
    for (int gx = 0; gx < haloGw && col < pairs; gx++) {
        int gx1 = (gx + 1 < haloGw) ? (gx + 1) : gx;
        uint8_t a0 = hr0[gx], b0 = hr1[gx], a1 = hr0[gx1], b1 = hr1[gx1];
        if ((a0 | b0 | a1 | b1) == 0) {
            col += 2u;
            continue;
        }
        int v0 = (int)a0 * ify + (int)b0 * fy;
        int v1 = (int)a1 * ify + (int)b1 * fy;
        for (int k = 0; k < 2 && col < pairs; k++, col++) {
            int hVal = (k == 0) ? ((v0 * 2 + 4) >> 3) : ((v0 + v1 + 4) >> 3);
            if (hVal <= 0) continue;
            uint32_t px = lp[col];
            int nu = (int)(px & 0xFFu);
            int ny0 = (int)((px >> 8) & 0xFFu);
            int nv = (int)((px >> 16) & 0xFFu);
            int ny1 = (int)(px >> 24);

            int intDamp = (hVal < 170) ? 256 : (256 - (((hVal - 170) * 289) >> 8));
            if (intDamp < 160) intDamp = 160;
            int g = (((hVal * haloGain) >> 8) * intDamp) >> 8;
            if (g <= 0) continue;
            int ym = (ny0 + ny1) >> 1;
            int edgeFade = (ym < 185) ? 256 : ((ym < 250) ? ((250 - ym) * 4) : 0);
            int dY = (g * 3) >> 3;
            ny0 = clamp_u8(ny0 + dY);
            ny1 = clamp_u8(ny1 + dY);
            int cg = (g * edgeFade) >> 8;
            nu = clamp_u8(nu - ((cg * 3) >> 3));
            nv = clamp_u8(nv + ((cg * 9) >> 4));

            lp[col] = (uint32_t)nu | ((uint32_t)ny0 << 8) | ((uint32_t)nv << 16) | ((uint32_t)ny1 << 24);
        }
    }
}

static void gen_luma_raw_row(
    int8_t *out, int8_t *coarseRow, unsigned len,
    unsigned rowIdx, int grainSize, uint32_t *rngPtr
) {
    uint32_t rng = *rngPtr;
    if (grainSize <= 0) {
        unsigned x = 0;
        for (; x + 1u < len; x += 2u) {
            uint32_t r = xorshift32(&rng);
            out[x] = (int8_t)((int)(r & 0x7Fu) + (int)((r >> 7) & 0x7Fu) - 127);
            out[x + 1u] = (int8_t)((int)((r >> 14) & 0x7Fu) + (int)((r >> 21) & 0x7Fu) - 127);
        }
        if (x < len) {
            uint32_t r = xorshift32(&rng);
            out[x] = (int8_t)((int)(r & 0x7Fu) + (int)((r >> 7) & 0x7Fu) - 127);
        }
    } else {
        /* grainSize 1..4: 1=Fine (2x2, 3/8 coarse), 2=Med (2x2, 4/8), 3=Coarse (4x4, 5/8), 4=Chunky (8x8, 6/8) */
        static const unsigned kShift[5] = { 0u, 1u, 1u, 2u, 3u };
        static const int kCoarseW[5]     = { 0,  3,  4,  5,  6 };
        int gs = (grainSize > 4) ? 4 : grainSize;
        unsigned shift = kShift[gs];
        unsigned rowMask = (1u << shift) - 1u;
        unsigned cLen = (len + rowMask) >> shift;
        int cw = kCoarseW[gs];
        int fw = 8 - cw;

        if ((rowIdx & rowMask) == 0u && coarseRow) {
            unsigned c = 0;
            for (; c + 1u < cLen; c += 2u) {
                uint32_t r = xorshift32(&rng);
                coarseRow[c] = (int8_t)((int)(r & 0x7Fu) + (int)((r >> 7) & 0x7Fu) - 127);
                coarseRow[c + 1u] = (int8_t)((int)((r >> 14) & 0x7Fu) + (int)((r >> 21) & 0x7Fu) - 127);
            }
            if (c < cLen) {
                uint32_t r = xorshift32(&rng);
                coarseRow[c] = (int8_t)((int)(r & 0x7Fu) + (int)((r >> 7) & 0x7Fu) - 127);
            }
        }
        unsigned x = 0;
        if (coarseRow) {
            for (; x + 1u < len; x += 2u) {
                uint32_t r = xorshift32(&rng);
                int f0 = (int)(r & 0x7Fu) + (int)((r >> 7) & 0x7Fu) - 127;
                int f1 = (int)((r >> 14) & 0x7Fu) + (int)((r >> 21) & 0x7Fu) - 127;
                int cv0 = (int)coarseRow[x >> shift];
                int cv1 = (int)coarseRow[(x + 1u) >> shift];
                out[x] = (int8_t)((cv0 * cw + f0 * fw) >> 3);
                out[x + 1u] = (int8_t)((cv1 * cw + f1 * fw) >> 3);
            }
            if (x < len) {
                uint32_t r = xorshift32(&rng);
                int f0 = (int)(r & 0x7Fu) + (int)((r >> 7) & 0x7Fu) - 127;
                int cv0 = (int)coarseRow[x >> shift];
                out[x] = (int8_t)((cv0 * cw + f0 * fw) >> 3);
            }
        } else {
            for (; x + 1u < len; x += 2u) {
                uint32_t r = xorshift32(&rng);
                int f0 = (int)(r & 0x7Fu) + (int)((r >> 7) & 0x7Fu) - 127;
                int f1 = (int)((r >> 14) & 0x7Fu) + (int)((r >> 21) & 0x7Fu) - 127;
                out[x] = (int8_t)((f0 * fw) >> 3);
                out[x + 1u] = (int8_t)((f1 * fw) >> 3);
            }
            if (x < len) {
                uint32_t r = xorshift32(&rng);
                int f0 = (int)(r & 0x7Fu) + (int)((r >> 7) & 0x7Fu) - 127;
                out[x] = (int8_t)((f0 * fw) >> 3);
            }
        }
    }
    if (len > 0u) {
        out[-1] = out[0];
        out[len] = out[len - 1u];
    }
    *rngPtr = rng;
}

static void gen_chroma_raw_row(int8_t *outU, int8_t *outV, unsigned pairs, uint32_t *rngPtr) {
    uint32_t rng = *rngPtr;
    for (unsigned col = 0; col < pairs; col++) {
        uint32_t r = xorshift32(&rng);
        outU[col] = (int8_t)((int)(r & 0x7Fu) + (int)((r >> 7) & 0x7Fu) - 127);
        outV[col] = (int8_t)((int)((r >> 14) & 0x7Fu) + (int)((r >> 21) & 0x7Fu) - 127);
    }
    if (pairs > 0u) {
        outU[-1] = outU[0];
        outU[pairs] = outU[pairs - 1u];
        outV[-1] = outV[0];
        outV[pairs] = outV[pairs - 1u];
    }
    *rngPtr = rng;
}

static void filter_chroma_row(
    const int8_t *uPrev, const int8_t *uCur, const int8_t *uNext,
    const int8_t *vPrev, const int8_t *vCur, const int8_t *vNext,
    int8_t *uFilt, int8_t *vFilt, unsigned pairs
) {
    for (unsigned col = 0; col < pairs; col++) {
        uFilt[col] = (int8_t)(((int)uCur[col] * 4
                + ((int)uCur[col - 1] + (int)uCur[col + 1] + (int)uPrev[col] + (int)uNext[col]) * 2
                + (int)uPrev[col - 1] + (int)uPrev[col + 1] + (int)uNext[col - 1] + (int)uNext[col + 1]) >> 4);
        vFilt[col] = (int8_t)(((int)vCur[col] * 4
                + ((int)vCur[col - 1] + (int)vCur[col + 1] + (int)vPrev[col] + (int)vNext[col]) * 2
                + (int)vPrev[col - 1] + (int)vPrev[col + 1] + (int)vNext[col - 1] + (int)vNext[col + 1]) >> 4);
    }
}

__attribute__((noinline))
static void apply_luma_grain_row_half(
    uint32_t *lp, unsigned pairs,
    const int8_t *prevR, const int8_t *curR, const int8_t *nextR,
    const uint16_t *lumaScale, int grainTexture
) {
    if (grainTexture == 0) {
        for (unsigned col = 0; col < pairs; col++) {
            int n = (int)curR[col];
            uint32_t px = lp[col];
            int ny0 = (int)((px >> 8) & 0xFFu);
            int ny1 = (int)(px >> 24);
            int d = (n * (int)lumaScale[(ny0 + ny1) >> 1]) >> 15;
            ny0 = clamp_u8(ny0 + d);
            ny1 = clamp_u8(ny1 + d);
            lp[col] = (px & 0x00FF00FFu) | ((uint32_t)ny0 << 8) | ((uint32_t)ny1 << 24);
        }
    } else if (grainTexture == 1) {
        int cPrev = (int)curR[-1];
        int cCur = (int)curR[0];
        for (unsigned col = 0; col < pairs; col++) {
            int cNext = (int)curR[col + 1u];
            int n = (cCur * 4 + cPrev + cNext + (int)prevR[col] + (int)nextR[col]) >> 3;
            cPrev = cCur;
            cCur = cNext;
            uint32_t px = lp[col];
            int ny0 = (int)((px >> 8) & 0xFFu);
            int ny1 = (int)(px >> 24);
            int d = (n * (int)lumaScale[(ny0 + ny1) >> 1]) >> 15;
            ny0 = clamp_u8(ny0 + d);
            ny1 = clamp_u8(ny1 + d);
            lp[col] = (px & 0x00FF00FFu) | ((uint32_t)ny0 << 8) | ((uint32_t)ny1 << 24);
        }
    } else {
        int cPrev = (int)curR[-1], cCur = (int)curR[0];
        int pPrev = (int)prevR[-1], pCur = (int)prevR[0];
        int nPrev = (int)nextR[-1], nCur = (int)nextR[0];
        for (unsigned col = 0; col < pairs; col++) {
            int cNext = (int)curR[col + 1u];
            int pNext = (int)prevR[col + 1u];
            int nNext = (int)nextR[col + 1u];
            int n = (cCur * 4 + (cPrev + cNext + pCur + nCur) * 2 + pPrev + pNext + nPrev + nNext) >> 4;
            cPrev = cCur; cCur = cNext;
            pPrev = pCur; pCur = pNext;
            nPrev = nCur; nCur = nNext;
            uint32_t px = lp[col];
            int ny0 = (int)((px >> 8) & 0xFFu);
            int ny1 = (int)(px >> 24);
            int d = (n * (int)lumaScale[(ny0 + ny1) >> 1]) >> 15;
            ny0 = clamp_u8(ny0 + d);
            ny1 = clamp_u8(ny1 + d);
            lp[col] = (px & 0x00FF00FFu) | ((uint32_t)ny0 << 8) | ((uint32_t)ny1 << 24);
        }
    }
}

__attribute__((noinline))
static void apply_luma_grain_row_full(
    uint32_t *lp, unsigned pairs,
    const int8_t *prevR, const int8_t *curR, const int8_t *nextR,
    const uint16_t *lumaScale, int grainTexture
) {
    if (grainTexture == 0) {
        for (unsigned col = 0; col < pairs; col++) {
            unsigned x0 = col << 1;
            int n0 = (int)curR[x0];
            int n1 = (int)curR[x0 + 1u];
            uint32_t px = lp[col];
            int ny0 = (int)((px >> 8) & 0xFFu);
            int ny1 = (int)(px >> 24);
            ny0 = clamp_u8(ny0 + ((n0 * (int)lumaScale[ny0]) >> 15));
            ny1 = clamp_u8(ny1 + ((n1 * (int)lumaScale[ny1]) >> 15));
            lp[col] = (px & 0x00FF00FFu) | ((uint32_t)ny0 << 8) | ((uint32_t)ny1 << 24);
        }
    } else if (grainTexture == 1) {
        int cPrev = (int)curR[-1];
        for (unsigned col = 0; col < pairs; col++) {
            unsigned x0 = col << 1;
            unsigned x1 = x0 + 1u;
            int c0 = (int)curR[x0];
            int c1 = (int)curR[x1];
            int c2 = (int)curR[x1 + 1u];
            int n0 = (c0 * 4 + cPrev + c1 + (int)prevR[x0] + (int)nextR[x0]) >> 3;
            int n1 = (c1 * 4 + c0 + c2 + (int)prevR[x1] + (int)nextR[x1]) >> 3;
            cPrev = c1;
            uint32_t px = lp[col];
            int ny0 = (int)((px >> 8) & 0xFFu);
            int ny1 = (int)(px >> 24);
            ny0 = clamp_u8(ny0 + ((n0 * (int)lumaScale[ny0]) >> 15));
            ny1 = clamp_u8(ny1 + ((n1 * (int)lumaScale[ny1]) >> 15));
            lp[col] = (px & 0x00FF00FFu) | ((uint32_t)ny0 << 8) | ((uint32_t)ny1 << 24);
        }
    } else {
        int cPrev = (int)curR[-1];
        int pPrev = (int)prevR[-1];
        int nPrev = (int)nextR[-1];
        for (unsigned col = 0; col < pairs; col++) {
            unsigned x0 = col << 1;
            unsigned x1 = x0 + 1u;
            int c0 = (int)curR[x0], c1 = (int)curR[x1], c2 = (int)curR[x1 + 1u];
            int p0 = (int)prevR[x0], p1 = (int)prevR[x1], p2 = (int)prevR[x1 + 1u];
            int x0n = (int)nextR[x0], x1n = (int)nextR[x1], x2n = (int)nextR[x1 + 1u];
            int n0 = (c0 * 4 + (cPrev + c1 + p0 + x0n) * 2 + pPrev + p1 + nPrev + x1n) >> 4;
            int n1 = (c1 * 4 + (c0 + c2 + p1 + x1n) * 2 + p0 + p2 + x0n + x2n) >> 4;
            cPrev = c1; pPrev = p1; nPrev = x1n;
            uint32_t px = lp[col];
            int ny0 = (int)((px >> 8) & 0xFFu);
            int ny1 = (int)(px >> 24);
            ny0 = clamp_u8(ny0 + ((n0 * (int)lumaScale[ny0]) >> 15));
            ny1 = clamp_u8(ny1 + ((n1 * (int)lumaScale[ny1]) >> 15));
            lp[col] = (px & 0x00FF00FFu) | ((uint32_t)ny0 << 8) | ((uint32_t)ny1 << 24);
        }
    }
}

__attribute__((noinline))
static void apply_luma_chroma_grain_row_half(
    uint32_t *lp, unsigned pairs,
    const int8_t *prevR, const int8_t *curR, const int8_t *nextR,
    const int8_t *uFilt, const int8_t *vFilt,
    const uint16_t *lumaScale, const uint16_t *chromaScale, int grainTexture
) {
    if (grainTexture == 0) {
        for (unsigned col = 0; col < pairs; col++) {
            int n = (int)curR[col];
            uint32_t px = lp[col];
            int ny0 = (int)((px >> 8) & 0xFFu);
            int ny1 = (int)(px >> 24);
            int d = (n * (int)lumaScale[(ny0 + ny1) >> 1]) >> 15;
            ny0 = clamp_u8(ny0 + d);
            ny1 = clamp_u8(ny1 + d);
            int cs = (int)chromaScale[ny0];
            int nu = clamp_u8((int)(px & 0xFFu) + (((int)uFilt[col] * cs) >> 15));
            int nv = clamp_u8((int)((px >> 16) & 0xFFu) + (((int)vFilt[col] * cs) >> 15));
            lp[col] = (uint32_t)nu | ((uint32_t)ny0 << 8) | ((uint32_t)nv << 16) | ((uint32_t)ny1 << 24);
        }
    } else if (grainTexture == 1) {
        int cPrev = (int)curR[-1];
        int cCur = (int)curR[0];
        for (unsigned col = 0; col < pairs; col++) {
            int cNext = (int)curR[col + 1u];
            int n = (cCur * 4 + cPrev + cNext + (int)prevR[col] + (int)nextR[col]) >> 3;
            cPrev = cCur;
            cCur = cNext;
            uint32_t px = lp[col];
            int ny0 = (int)((px >> 8) & 0xFFu);
            int ny1 = (int)(px >> 24);
            int d = (n * (int)lumaScale[(ny0 + ny1) >> 1]) >> 15;
            ny0 = clamp_u8(ny0 + d);
            ny1 = clamp_u8(ny1 + d);
            int cs = (int)chromaScale[ny0];
            int nu = clamp_u8((int)(px & 0xFFu) + (((int)uFilt[col] * cs) >> 15));
            int nv = clamp_u8((int)((px >> 16) & 0xFFu) + (((int)vFilt[col] * cs) >> 15));
            lp[col] = (uint32_t)nu | ((uint32_t)ny0 << 8) | ((uint32_t)nv << 16) | ((uint32_t)ny1 << 24);
        }
    } else {
        int cPrev = (int)curR[-1], cCur = (int)curR[0];
        int pPrev = (int)prevR[-1], pCur = (int)prevR[0];
        int nPrev = (int)nextR[-1], nCur = (int)nextR[0];
        for (unsigned col = 0; col < pairs; col++) {
            int cNext = (int)curR[col + 1u];
            int pNext = (int)prevR[col + 1u];
            int nNext = (int)nextR[col + 1u];
            int n = (cCur * 4 + (cPrev + cNext + pCur + nCur) * 2 + pPrev + pNext + nPrev + nNext) >> 4;
            cPrev = cCur; cCur = cNext;
            pPrev = pCur; pCur = pNext;
            nPrev = nCur; nCur = nNext;
            uint32_t px = lp[col];
            int ny0 = (int)((px >> 8) & 0xFFu);
            int ny1 = (int)(px >> 24);
            int d = (n * (int)lumaScale[(ny0 + ny1) >> 1]) >> 15;
            ny0 = clamp_u8(ny0 + d);
            ny1 = clamp_u8(ny1 + d);
            int cs = (int)chromaScale[ny0];
            int nu = clamp_u8((int)(px & 0xFFu) + (((int)uFilt[col] * cs) >> 15));
            int nv = clamp_u8((int)((px >> 16) & 0xFFu) + (((int)vFilt[col] * cs) >> 15));
            lp[col] = (uint32_t)nu | ((uint32_t)ny0 << 8) | ((uint32_t)nv << 16) | ((uint32_t)ny1 << 24);
        }
    }
}

__attribute__((noinline))
static void apply_luma_chroma_grain_row_full(
    uint32_t *lp, unsigned pairs,
    const int8_t *prevR, const int8_t *curR, const int8_t *nextR,
    const int8_t *uFilt, const int8_t *vFilt,
    const uint16_t *lumaScale, const uint16_t *chromaScale, int grainTexture
) {
    if (grainTexture == 0) {
        for (unsigned col = 0; col < pairs; col++) {
            unsigned x0 = col << 1;
            int n0 = (int)curR[x0];
            int n1 = (int)curR[x0 + 1u];
            uint32_t px = lp[col];
            int ny0 = (int)((px >> 8) & 0xFFu);
            int ny1 = (int)(px >> 24);
            ny0 = clamp_u8(ny0 + ((n0 * (int)lumaScale[ny0]) >> 15));
            ny1 = clamp_u8(ny1 + ((n1 * (int)lumaScale[ny1]) >> 15));
            int cs = (int)chromaScale[ny0];
            int nu = clamp_u8((int)(px & 0xFFu) + (((int)uFilt[col] * cs) >> 15));
            int nv = clamp_u8((int)((px >> 16) & 0xFFu) + (((int)vFilt[col] * cs) >> 15));
            lp[col] = (uint32_t)nu | ((uint32_t)ny0 << 8) | ((uint32_t)nv << 16) | ((uint32_t)ny1 << 24);
        }
    } else if (grainTexture == 1) {
        int cPrev = (int)curR[-1];
        for (unsigned col = 0; col < pairs; col++) {
            unsigned x0 = col << 1;
            unsigned x1 = x0 + 1u;
            int c0 = (int)curR[x0];
            int c1 = (int)curR[x1];
            int c2 = (int)curR[x1 + 1u];
            int n0 = (c0 * 4 + cPrev + c1 + (int)prevR[x0] + (int)nextR[x0]) >> 3;
            int n1 = (c1 * 4 + c0 + c2 + (int)prevR[x1] + (int)nextR[x1]) >> 3;
            cPrev = c1;
            uint32_t px = lp[col];
            int ny0 = (int)((px >> 8) & 0xFFu);
            int ny1 = (int)(px >> 24);
            ny0 = clamp_u8(ny0 + ((n0 * (int)lumaScale[ny0]) >> 15));
            ny1 = clamp_u8(ny1 + ((n1 * (int)lumaScale[ny1]) >> 15));
            int cs = (int)chromaScale[ny0];
            int nu = clamp_u8((int)(px & 0xFFu) + (((int)uFilt[col] * cs) >> 15));
            int nv = clamp_u8((int)((px >> 16) & 0xFFu) + (((int)vFilt[col] * cs) >> 15));
            lp[col] = (uint32_t)nu | ((uint32_t)ny0 << 8) | ((uint32_t)nv << 16) | ((uint32_t)ny1 << 24);
        }
    } else {
        int cPrev = (int)curR[-1];
        int pPrev = (int)prevR[-1];
        int nPrev = (int)nextR[-1];
        for (unsigned col = 0; col < pairs; col++) {
            unsigned x0 = col << 1;
            unsigned x1 = x0 + 1u;
            int c0 = (int)curR[x0], c1 = (int)curR[x1], c2 = (int)curR[x1 + 1u];
            int p0 = (int)prevR[x0], p1 = (int)prevR[x1], p2 = (int)prevR[x1 + 1u];
            int x0n = (int)nextR[x0], x1n = (int)nextR[x1], x2n = (int)nextR[x1 + 1u];
            int n0 = (c0 * 4 + (cPrev + c1 + p0 + x0n) * 2 + pPrev + p1 + nPrev + x1n) >> 4;
            int n1 = (c1 * 4 + (c0 + c2 + p1 + x1n) * 2 + p0 + p2 + x0n + x2n) >> 4;
            cPrev = c1; pPrev = p1; nPrev = x1n;
            uint32_t px = lp[col];
            int ny0 = (int)((px >> 8) & 0xFFu);
            int ny1 = (int)(px >> 24);
            ny0 = clamp_u8(ny0 + ((n0 * (int)lumaScale[ny0]) >> 15));
            ny1 = clamp_u8(ny1 + ((n1 * (int)lumaScale[ny1]) >> 15));
            int cs = (int)chromaScale[ny0];
            int nu = clamp_u8((int)(px & 0xFFu) + (((int)uFilt[col] * cs) >> 15));
            int nv = clamp_u8((int)((px >> 16) & 0xFFu) + (((int)vFilt[col] * cs) >> 15));
            lp[col] = (uint32_t)nu | ((uint32_t)ny0 << 8) | ((uint32_t)nv << 16) | ((uint32_t)ny1 << 24);
        }
    }
}

static void *uyvy_worker_entry(void *arg) {
    uyvy_worker_t *wkr = (uyvy_worker_t *)arg;
    size_t rowBytes = (size_t)wkr->pairs * 4u;
    uint8_t *rowBuf = (uint8_t *)malloc(rowBytes);
    uint16_t *localReady = wkr->singleThread ? s_uvReady : (uint16_t *)malloc(65536 * sizeof(uint16_t));
    uint8_t *localDenied = NULL;
    if (!rowBuf) {
        if (!wkr->singleThread) free(localReady);
        return NULL;
    }
    if (!wkr->singleThread && localReady && wkr->readySnapshot) {
        memcpy(localReady, wkr->readySnapshot, 65536 * sizeof(uint16_t));
    }

    unsigned pairs = wkr->pairs;
    int halfRes = wkr->halfRes;
    int grainStrength = wkr->grainStrength;
    int haloGain = wkr->haloGain;
    uint32_t rng = wkr->rng ? wkr->rng : 0x12345678u;

    int8_t *lumaRaw[3] = { NULL, NULL, NULL };
    int8_t *lumaRows[3] = { NULL, NULL, NULL };
    int8_t *coarseY = NULL;
    int8_t *uRaw[3] = { NULL, NULL, NULL };
    int8_t *vRaw[3] = { NULL, NULL, NULL };
    int8_t *uRows[3] = { NULL, NULL, NULL };
    int8_t *vRows[3] = { NULL, NULL, NULL };
    int8_t *uFilt = NULL;
    int8_t *vFilt = NULL;
    size_t yLen = halfRes ? (size_t)pairs : ((size_t)pairs * 2u);

    if (grainStrength > 0) {
        for (int k = 0; k < 3; k++) {
            lumaRaw[k] = (int8_t *)malloc(yLen + 2u);
            if (lumaRaw[k]) lumaRows[k] = lumaRaw[k] + 1;
        }
        if (wkr->grainSize > 0) {
            coarseY = (int8_t *)malloc((yLen + 1u) >> 1);
        }
        if (lumaRows[0] && lumaRows[1] && lumaRows[2]) {
            gen_luma_raw_row(lumaRows[0], coarseY, (unsigned)yLen, 0u, wkr->grainSize, &rng);
            gen_luma_raw_row(lumaRows[1], coarseY, (unsigned)yLen, 0u, wkr->grainSize, &rng);
        }
        if (wkr->grainColor > 0) {
            for (int k = 0; k < 3; k++) {
                uRaw[k] = (int8_t *)malloc((size_t)pairs + 2u);
                vRaw[k] = (int8_t *)malloc((size_t)pairs + 2u);
                if (uRaw[k]) uRows[k] = uRaw[k] + 1;
                if (vRaw[k]) vRows[k] = vRaw[k] + 1;
            }
            uFilt = (int8_t *)malloc((size_t)pairs);
            vFilt = (int8_t *)malloc((size_t)pairs);
            if (uRows[0] && uRows[1] && uRows[2] && vRows[0] && vRows[1] && vRows[2] && uFilt && vFilt) {
                gen_chroma_raw_row(uRows[0], vRows[0], pairs, &rng);
                gen_chroma_raw_row(uRows[1], vRows[1], pairs, &rng);
                gen_chroma_raw_row(uRows[2], vRows[2], pairs, &rng);
                filter_chroma_row(uRows[0], uRows[1], uRows[2],
                                  vRows[0], vRows[1], vRows[2],
                                  uFilt, vFilt, pairs);
            }
        }
    }

    int haveLuma = (grainStrength > 0 && lumaRows[0] && lumaRows[1] && lumaRows[2]);
    int haveChroma = (haveLuma && wkr->grainColor > 0
                      && uRows[0] && uRows[1] && uRows[2]
                      && vRows[0] && vRows[1] && vRows[2]
                      && uFilt && vFilt);

    if (halfRes) {
        unsigned step = 0u;
        for (unsigned row = wkr->rowStart; row < wkr->rowEnd; row += 2u, step++) {
            uint8_t *src = wkr->imgBase + (size_t)row * wkr->stride;
            memcpy(rowBuf, src, rowBytes);
            apply_lut_row_half((uint32_t *)rowBuf, pairs, wkr, localReady, &localDenied);
            if (haloGain > 0 && wkr->haloGrid) {
                int gy0 = (int)(row >> 2);
                if (gy0 >= wkr->haloGh) gy0 = wkr->haloGh - 1;
                int gy1 = (gy0 + 1 < wkr->haloGh) ? (gy0 + 1) : gy0;
                if (!wkr->haloRowNonZero || (wkr->haloRowNonZero[gy0] | wkr->haloRowNonZero[gy1])) {
                    apply_halation_row((uint32_t *)rowBuf, pairs, wkr->haloGrid, wkr->haloGw, wkr->haloGh, row, haloGain);
                }
            }
            if (haveLuma) {
                if (wkr->grainTexture > 0) {
                    gen_luma_raw_row(lumaRows[2], coarseY, (unsigned)yLen, step + 1u, wkr->grainSize, &rng);
                }
                if (haveChroma) {
                    apply_luma_chroma_grain_row_half((uint32_t *)rowBuf, pairs,
                                                     lumaRows[0], lumaRows[1], lumaRows[2],
                                                     uFilt, vFilt,
                                                     wkr->lumaScale, wkr->chromaScale, wkr->grainTexture);
                } else {
                    apply_luma_grain_row_half((uint32_t *)rowBuf, pairs,
                                              lumaRows[0], lumaRows[1], lumaRows[2],
                                              wkr->lumaScale, wkr->grainTexture);
                }
                int8_t *tmpL = lumaRows[0];
                lumaRows[0] = lumaRows[1];
                lumaRows[1] = lumaRows[2];
                lumaRows[2] = tmpL;
                if (wkr->grainTexture == 0) {
                    gen_luma_raw_row(lumaRows[1], coarseY, (unsigned)yLen, step + 1u, wkr->grainSize, &rng);
                }
                if (haveChroma) {
                    int8_t *tu = uRows[0]; uRows[0] = uRows[1]; uRows[1] = uRows[2]; uRows[2] = tu;
                    int8_t *tv = vRows[0]; vRows[0] = vRows[1]; vRows[1] = vRows[2]; vRows[2] = tv;
                    gen_chroma_raw_row(uRows[2], vRows[2], pairs, &rng);
                    filter_chroma_row(uRows[0], uRows[1], uRows[2],
                                      vRows[0], vRows[1], vRows[2],
                                      uFilt, vFilt, pairs);
                }
            }
            memcpy(src, rowBuf, rowBytes);
            if (row + 1u < wkr->rowEnd) {
                memcpy(src + wkr->stride, rowBuf, rowBytes);
            }
        }
    } else {
        unsigned step = 0u;
        for (unsigned row = wkr->rowStart; row < wkr->rowEnd; row++, step++) {
            uint8_t *src = wkr->imgBase + (size_t)row * wkr->stride;
            memcpy(rowBuf, src, rowBytes);
            apply_lut_row_full((uint32_t *)rowBuf, pairs, wkr, localReady, &localDenied);
            if (haloGain > 0 && wkr->haloGrid) {
                int gy0 = (int)(row >> 2);
                if (gy0 >= wkr->haloGh) gy0 = wkr->haloGh - 1;
                int gy1 = (gy0 + 1 < wkr->haloGh) ? (gy0 + 1) : gy0;
                if (!wkr->haloRowNonZero || (wkr->haloRowNonZero[gy0] | wkr->haloRowNonZero[gy1])) {
                    apply_halation_row((uint32_t *)rowBuf, pairs, wkr->haloGrid, wkr->haloGw, wkr->haloGh, row, haloGain);
                }
            }
            if (haveLuma) {
                if (wkr->grainTexture > 0) {
                    gen_luma_raw_row(lumaRows[2], coarseY, (unsigned)yLen, step + 1u, wkr->grainSize, &rng);
                }
                if (haveChroma) {
                    apply_luma_chroma_grain_row_full((uint32_t *)rowBuf, pairs,
                                                     lumaRows[0], lumaRows[1], lumaRows[2],
                                                     uFilt, vFilt,
                                                     wkr->lumaScale, wkr->chromaScale, wkr->grainTexture);
                } else {
                    apply_luma_grain_row_full((uint32_t *)rowBuf, pairs,
                                              lumaRows[0], lumaRows[1], lumaRows[2],
                                              wkr->lumaScale, wkr->grainTexture);
                }
                int8_t *tmpL = lumaRows[0];
                lumaRows[0] = lumaRows[1];
                lumaRows[1] = lumaRows[2];
                lumaRows[2] = tmpL;
                if (wkr->grainTexture == 0) {
                    gen_luma_raw_row(lumaRows[1], coarseY, (unsigned)yLen, step + 1u, wkr->grainSize, &rng);
                }
                if (haveChroma) {
                    if ((step & 1u) == 1u) {
                        int8_t *tu = uRows[0]; uRows[0] = uRows[1]; uRows[1] = uRows[2]; uRows[2] = tu;
                        int8_t *tv = vRows[0]; vRows[0] = vRows[1]; vRows[1] = vRows[2]; vRows[2] = tv;
                        gen_chroma_raw_row(uRows[2], vRows[2], pairs, &rng);
                        filter_chroma_row(uRows[0], uRows[1], uRows[2],
                                          vRows[0], vRows[1], vRows[2],
                                          uFilt, vFilt, pairs);
                    }
                }
            }
            memcpy(src, rowBuf, rowBytes);
        }
    }

    free(vFilt);
    free(uFilt);
    for (int k = 0; k < 3; k++) {
        free(vRaw[k]);
        free(uRaw[k]);
        free(lumaRaw[k]);
    }
    free(coarseY);
    free(localDenied);
    if (!wkr->singleThread) free(localReady);
    free(rowBuf);
    return NULL;
}

static int s_uvArenaMmap = 0;

JNIEXPORT void JNICALL
Java_com_nex6_filmsim_NativeLut_releaseCache(JNIEnv *env, jclass cls) {
    (void)env;
    (void)cls;
    pthread_once(&s_uvLocksOnce, init_uv_locks);
    pthread_mutex_lock(&s_uvArenaLock);
    if (s_uvArena) {
        if (s_uvArenaMmap) {
            madvise(s_uvArena, (size_t)s_uvArenaCap * 256u * sizeof(uint32_t), MADV_DONTNEED);
        }
        memset(s_uvPtr, 0, sizeof(s_uvPtr));
        memset(s_uvReady, 0, sizeof(s_uvReady));
        memset(s_uvSlotValid, 0, s_uvArenaCap);
        for (uint32_t i = 0; i < s_uvArenaCap; i++) {
            s_uvFreeSlots[i] = (uint16_t)(s_uvArenaCap - 1u - i);
        }
        s_uvFreeTop = s_uvArenaCap;
        s_uvEvictCursor = 0;
        s_uvCacheHash = 0;
        s_uvCacheLutSize = -1;
    }
    pthread_mutex_unlock(&s_uvArenaLock);
}

JNIEXPORT jint JNICALL
Java_com_nex6_filmsim_NativeLut_gradeOptimizedImage(
    JNIEnv *env, jclass cls,
    jobject jOptImage, jint lutSize, jbyteArray jLutRgb8, jint jLutHash, jint fxFlags
) {
    (void)cls;
    if (!jOptImage || !jLutRgb8 || lutSize < 2 || lutSize > 65) return -1;
    if (resolve_camseq_symbols() != 0) return -102;

    jclass c = (*env)->FindClass(env, "com/sony/scalar/graphics/OptimizedImage");
    if (!c) { (*env)->ExceptionClear(env); return -103; }
    jfieldID fid = (*env)->GetFieldID(env, c, "mNativeMemory", "I");
    (*env)->DeleteLocalRef(env, c);
    if (!fid) { (*env)->ExceptionClear(env); return -104; }

    uintptr_t memPtr = (uintptr_t)(uint32_t)(*env)->GetIntField(env, jOptImage, fid);
    if (!memPtr || (memPtr & 3)) return -105;
    void *m = (void *)memPtr;

    unsigned cw = 0, ch = 0, w = 0, h = 0, xoff = 0, yoff = 0, dataOff = 0;
    if (get_prop_uint(m, "image-canvas-width", &cw) != 0
            || get_prop_uint(m, "image-canvas-height", &ch) != 0
            || get_prop_uint(m, "image-target-width", &w) != 0
            || get_prop_uint(m, "image-target-height", &h) != 0
            || get_prop_uint(m, "image-target-x-offset", &xoff) != 0
            || get_prop_uint(m, "image-target-y-offset", &yoff) != 0
            || get_prop_uint(m, "image-data-offset", &dataOff) != 0) {
        return -106;
    }
    if (w < 2 || (w & 1) || h == 0 || cw > 10000 || ch > 10000 || (xoff & 1)
            || xoff + w > cw || yoff + h > ch) {
        return -107;
    }

    unsigned physAddr = 0, memSize = 0;
    if (s_getPhysInfo) {
        if (!s_getPhysInfo(m, &physAddr, &memSize)) {
            physAddr = 0;
            memSize = 0;
        }
    }
    if (physAddr == 0 || memSize == 0) {
        if (get_prop_uint(m, "memory-address", &physAddr) != 0
                || get_prop_uint(m, "memory-size", &memSize) != 0) {
            return -108;
        }
    }

    void *util = s_getInstance();
    if (!util) return -109;

    void *data = NULL, *base = NULL;
    unsigned mapped = 0;
    int fd = -1;
    if (!s_mapShared(util, physAddr, memSize, &data, &base, &mapped, &fd)) {
        return -110;
    }
    if (!data || !base || mapped < memSize) {
        if (base) s_unmapShared(util, base, mapped, fd);
        return -111;
    }

    size_t stride = (size_t)cw * 2;
    size_t first = (size_t)dataOff + (size_t)yoff * stride + (size_t)xoff * 2;
    if ((uint64_t)dataOff + (uint64_t)cw * ch * 2 > memSize
            || first + (size_t)(h - 1) * stride + (size_t)w * 2 > memSize) {
        s_unmapShared(util, base, mapped, fd);
        return -112;
    }

    int fastUv = (fxFlags >> 23) & 1;
    uint32_t hash = (uint32_t)jLutHash ^ (fastUv ? 0x55AA55AAu : 0u);
    int totalEntries = lutSize * lutSize * lutSize * 3;
    int lutChanged = (hash != s_uvCacheHash || lutSize != s_uvCacheLutSize || !s_cachedLut8);
    if (lutChanged) {
        if ((*env)->GetArrayLength(env, jLutRgb8) < totalEntries) {
            s_unmapShared(util, base, mapped, fd);
            return -2;
        }
        jbyte *lut = (*env)->GetByteArrayElements(env, jLutRgb8, NULL);
        if (!lut) {
            s_unmapShared(util, base, mapped, fd);
            return -2;
        }
        free(s_cachedLut8);
        s_cachedLut8 = (uint8_t *)malloc((size_t)totalEntries);
        if (!s_cachedLut8) {
            (*env)->ReleaseByteArrayElements(env, jLutRgb8, lut, JNI_ABORT);
            s_unmapShared(util, base, mapped, fd);
            return -6;
        }
        memcpy(s_cachedLut8, lut, (size_t)totalEntries);
        (*env)->ReleaseByteArrayElements(env, jLutRgb8, lut, JNI_ABORT);
        int maxIdx = lutSize - 1;
        for (int i = 0; i < 256; i++) {
            int x = (i * maxIdx * 256) / 255;
            int i0 = x >> 8;
            if (i0 >= maxIdx) { i0 = maxIdx - 1; x = maxIdx << 8; }
            s_cachedIdxLut[i] = i0;
            s_cachedFracLut[i] = x - (i0 << 8);
        }
    }

    uint8_t *lut8 = s_cachedLut8;
    int strideG = lutSize * 3;
    int strideB = lutSize * lutSize * 3;

    pthread_once(&s_uvLocksOnce, init_uv_locks);
    if (!s_uvArena) {
        void *mp = mmap(NULL, (size_t)UV_MAX_CAP * 256u * sizeof(uint32_t),
                        PROT_READ | PROT_WRITE, MAP_PRIVATE | MAP_ANONYMOUS, -1, 0);
        if (mp != MAP_FAILED && mp != NULL) {
            s_uvArena = (uint32_t *)mp;
            s_uvArenaCap = UV_MAX_CAP;
            s_uvArenaMmap = 1;
        } else {
            static const uint32_t kCaps[3] = { 8192u, 4096u, 2048u };
            for (int i = 0; i < 3; i++) {
                s_uvArena = (uint32_t *)malloc((size_t)kCaps[i] * 256u * sizeof(uint32_t));
                if (s_uvArena) {
                    s_uvArenaCap = kCaps[i];
                    s_uvArenaMmap = 0;
                    break;
                }
            }
        }
    }

    if (lutChanged) {
        memset(s_uvPtr, 0, sizeof(s_uvPtr));
        memset(s_uvReady, 0, sizeof(s_uvReady));
        memset(s_uvSlotValid, 0, s_uvArenaCap);
        for (uint32_t i = 0; i < s_uvArenaCap; i++) {
            s_uvFreeSlots[i] = (uint16_t)(s_uvArenaCap - 1u - i);
        }
        s_uvFreeTop = s_uvArenaCap;
        s_uvEvictCursor = 0;
        s_uvCacheHash = hash;
        s_uvCacheLutSize = lutSize;
    } else if (s_uvArenaCap >= 2048u && s_uvFreeTop < 2048u) {
        uint32_t targetFree = 2048u;
        uint32_t checked = 0;
        while (s_uvFreeTop < targetFree && checked < s_uvArenaCap) {
            uint32_t slot = s_uvEvictCursor;
            s_uvEvictCursor = (slot + 1u < s_uvArenaCap) ? (slot + 1u) : 0u;
            checked++;
            if (s_uvSlotValid[slot]) {
                uint16_t oldUv = s_uvSlotOwner[slot];
                s_uvPtr[oldUv] = NULL;
                s_uvReady[oldUv] = 0;
                s_uvSlotValid[slot] = 0;
                s_uvFreeSlots[s_uvFreeTop++] = (uint16_t)slot;
            }
        }
    }

    long nprocs = sysconf(_SC_NPROCESSORS_ONLN);
    int numWorkers = (nprocs > 1) ? (int)nprocs : 1;
    if (numWorkers > 4) numWorkers = 4;
    if ((unsigned)numWorkers > h) numWorkers = (h > 0) ? (int)h : 1;
    int singleThread = (numWorkers == 1) ? 1 : 0;

    uint16_t *readySnapshot = NULL;
    if (!singleThread) {
        readySnapshot = (uint16_t *)malloc(65536 * sizeof(uint16_t));
        if (readySnapshot) {
            memcpy(readySnapshot, s_uvReady, 65536 * sizeof(uint16_t));
        }
    }

    int grainStrength = fxFlags & 7;
    if (grainStrength > 6) grainStrength = 6;
    int grainSize = (fxFlags >> 3) & 7;
    if (grainSize > 4) grainSize = 4;
    int grainTexture = (fxFlags >> 6) & 3;
    if (grainTexture > 2) grainTexture = 2;
    int grainColor = (fxFlags >> 8) & 3;
    if (grainColor > 3) grainColor = 3;
    int halationStrength = (fxFlags >> 10) & 7;
    if (halationStrength > 5) halationStrength = 5;
    int halationRadius = (fxFlags >> 13) & 7;
    if (halationRadius > 5) halationRadius = 5;
    int halationThreshold = (fxFlags >> 16) & 7;
    if (halationThreshold > 4) halationThreshold = 4;
    int halationAreaLimit = (fxFlags >> 19) & 7;
    if (halationAreaLimit > 6) halationAreaLimit = 6;
    int halfRes = (((fxFlags >> 22) & 1) && w >= 2000u && h >= 1000u) ? 1 : 0;
    int is4Mp = (halfRes || w < 3200u) ? 1 : 0;

    int effGrainSize = is4Mp ? ((grainSize > 0) ? (grainSize - 1) : 0) : grainSize;

    uint16_t lumaScale[256];
    uint16_t chromaScale[256];
    if (grainStrength > 0) {
        static const int kBaseAmp[7] = { 0, 9, 16, 26, 40, 58, 80 };
        static const int kTexComp[3] = { 256, 340, 440 };
        static const int kSizeComp[5] = { 256, 330, 362, 352, 344 };
        static const int kChromaPct[4] = { 0, 40, 75, 120 };
        int lumaAmp = (kBaseAmp[grainStrength] * kTexComp[grainTexture]) >> 8;
        lumaAmp = (lumaAmp * kSizeComp[effGrainSize]) >> 8;
        if (is4Mp) {
            /* 4MP pixels are 2x larger linearly; scale by ~1/sqrt(2) (~0.71x, or ~0.60x on Micro)
               so full-frame perceived grain matches 16MP. */
            int scale4 = (grainSize == 0) ? 154 : 181;
            lumaAmp = (lumaAmp * scale4 + 128) >> 8;
            if (lumaAmp < 1) lumaAmp = 1;
        }
        int chromaAmp = (lumaAmp * kChromaPct[grainColor]) / 100;
        for (int y = 0; y < 256; y++) {
            int d = y - 118;
            int wval = 255 - ((d * d) / 86);
            if (wval < 36) wval = 36;
            if (wval > 255) wval = 255;
            lumaScale[y] = (uint16_t)(lumaAmp * wval);
            chromaScale[y] = (uint16_t)(chromaAmp * wval);
        }
    } else {
        memset(lumaScale, 0, sizeof(lumaScale));
        memset(chromaScale, 0, sizeof(chromaScale));
    }

    uint8_t *imgBase = (uint8_t *)data + first;
    unsigned pairs = w >> 1;

    uint8_t *haloGrid = NULL;
    uint8_t *haloRowNonZero = NULL;
    int haloGw = 0, haloGh = 0;
    int haloGain = 0;
    if (halationStrength > 0) {
        haloGrid = build_halation_map(imgBase, w, h, stride, halationRadius, halationThreshold,
                                      halationAreaLimit, &haloGw, &haloGh, &haloRowNonZero);
        if (haloGrid) {
            static const int kHaloGain[6] = { 0, 50, 100, 145, 195, 255 };
            haloGain = kHaloGain[halationStrength];
        }
    }

    uint32_t shotSeed = (uint32_t)time(NULL) ^ (++s_shotCounter * 0x9E3779B9u) ^ 0xA5A55A5Au;

    uyvy_worker_t strips[4];
    pthread_t threads[3];
    int created[3] = {0, 0, 0};
    unsigned rowsPer = (numWorkers > 0) ? (h / (unsigned)numWorkers) : h;
    if (halfRes) {
        rowsPer &= ~1u;
        if (rowsPer < 2u) rowsPer = 2u;
    }

    for (int t = 0; t < numWorkers; t++) {
        strips[t].imgBase = imgBase;
        strips[t].stride = stride;
        strips[t].pairs = pairs;
        strips[t].rowStart = (unsigned)t * rowsPer;
        strips[t].rowEnd = (t == numWorkers - 1) ? h : ((unsigned)(t + 1) * rowsPer);
        strips[t].lut8 = lut8;
        strips[t].strideG = strideG;
        strips[t].strideB = strideB;
        strips[t].idxLut = s_cachedIdxLut;
        strips[t].fracLut = s_cachedFracLut;
        strips[t].readySnapshot = readySnapshot;
        strips[t].grainStrength = grainStrength;
        strips[t].grainSize = effGrainSize;
        strips[t].grainTexture = grainTexture;
        strips[t].grainColor = grainColor;
        strips[t].haloGain = haloGain;
        strips[t].lumaScale = lumaScale;
        strips[t].chromaScale = chromaScale;
        strips[t].haloGrid = haloGrid;
        strips[t].haloRowNonZero = haloRowNonZero;
        strips[t].haloGw = haloGw;
        strips[t].haloGh = haloGh;
        strips[t].halfRes = halfRes;
        strips[t].fastUv = fastUv;
        strips[t].singleThread = singleThread;
        uint32_t rseed = shotSeed ^ ((uint32_t)(t + 1) * 0x85EBCA6Bu);
        strips[t].rng = rseed ? rseed : 0x12345678u;
    }

    for (int t = 0; t < numWorkers - 1; t++) {
        if (pthread_create(&threads[t], NULL, uyvy_worker_entry, &strips[t]) == 0) {
            created[t] = 1;
        } else {
            uyvy_worker_entry(&strips[t]);
        }
    }
    uyvy_worker_entry(&strips[numWorkers - 1]);
    for (int t = 0; t < numWorkers - 1; t++) {
        if (created[t]) pthread_join(threads[t], NULL);
    }

    free(haloRowNonZero);
    free(haloGrid);
    free(readySnapshot);
    s_unmapShared(util, base, mapped, fd);
    return 0;
}
