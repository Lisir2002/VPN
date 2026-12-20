#include "ocr.h"

#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

#define STB_IMAGE_IMPLEMENTATION
#define STBI_NO_STDIO
#include "third_party/stb_image.h"

#ifdef OCR_HAVE_WEBP
#include <webp/decode.h>
#endif

static unsigned char *read_file_bytes(const char *path, size_t *len) {
    FILE *fp = fopen(path, "rb");
    if (!fp) return NULL;
    if (fseek(fp, 0, SEEK_END) != 0) {
        fclose(fp);
        return NULL;
    }
    long size = ftell(fp);
    if (size <= 0) {
        fclose(fp);
        return NULL;
    }
    rewind(fp);
    unsigned char *data = (unsigned char *)malloc((size_t)size);
    if (!data) {
        fclose(fp);
        return NULL;
    }
    size_t got = fread(data, 1, (size_t)size, fp);
    fclose(fp);
    if (got != (size_t)size) {
        free(data);
        return NULL;
    }
    *len = got;
    return data;
}

static int is_webp(const unsigned char *data, size_t len) {
    return len >= 12 && memcmp(data, "RIFF", 4) == 0 && memcmp(data + 8, "WEBP", 4) == 0;
}

int ocr_decode_image(const char *path, OcrImage *out, char *err, size_t errlen) {
    memset(out, 0, sizeof(*out));
    size_t len = 0;
    unsigned char *bytes = read_file_bytes(path, &len);
    if (!bytes) {
        snprintf(err, errlen, "无法读取图片文件");
        return -1;
    }

    if (is_webp(bytes, len)) {
#ifdef OCR_HAVE_WEBP
        int w = 0, h = 0;
        if (WebPGetInfo(bytes, len, &w, &h) && w > 0 && h > 0) {
            uint8_t *rgb = WebPDecodeRGB(bytes, len, &w, &h);
            if (rgb) {
                size_t total = (size_t)w * (size_t)h * 3;
                unsigned char *copy = (unsigned char *)malloc(total);
                if (copy) {
                    memcpy(copy, rgb, total);
                    WebPFree(rgb);
                    free(bytes);
                    out->w = w;
                    out->h = h;
                    out->rgb = copy;
                    return 0;
                }
                WebPFree(rgb);
            }
        }
#else
        free(bytes);
        snprintf(err, errlen, "当前运行时未包含 WebP 解码支持");
        return -1;
#endif
        free(bytes);
        snprintf(err, errlen, "WebP 图片解码失败，文件可能已损坏");
        return -1;
    }

    int w = 0, h = 0, channels = 0;
    unsigned char *pixels = stbi_load_from_memory(bytes, (int)len, &w, &h, &channels, 3);
    free(bytes);
    if (!pixels || w <= 0 || h <= 0) {
        snprintf(err, errlen, "图片解码失败，文件可能已损坏或格式不受支持");
        return -1;
    }
    size_t total = (size_t)w * (size_t)h * 3;
    unsigned char *rgb = (unsigned char *)malloc(total);
    if (!rgb) {
        stbi_image_free(pixels);
        snprintf(err, errlen, "内存不足，无法解码图片");
        return -1;
    }
    memcpy(rgb, pixels, total);
    stbi_image_free(pixels);
    out->w = w;
    out->h = h;
    out->rgb = rgb;
    return 0;
}

void ocr_free_image(OcrImage *img) {
    if (!img) return;
    free(img->rgb);
    img->rgb = NULL;
    img->w = 0;
    img->h = 0;
}
