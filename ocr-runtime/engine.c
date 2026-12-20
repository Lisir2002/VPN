#include "ocr.h"

#include <onnxruntime_c_api.h>

#include <ctype.h>
#include <math.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

#define OCR_MAX_RANK 8
#define OCR_DET_LIMIT 736.0
#define OCR_DET_MAX_SIDE 2048.0
#define OCR_DET_THRESH 0.2f
#define OCR_DET_BOX_THRESH 0.45f
#define OCR_DET_UNCLIP 1.4f
#define OCR_REC_HEIGHT 48
#define OCR_REC_MAX_WIDTH 2400

typedef struct {
    double x;
    double y;
} Pt;

typedef struct {
    double cx, cy;
    double ux, uy;
    double vx, vy;
    double w, h;
} Rect;

struct OcrEngine {
    const OrtApi *api;
    OrtEnv *env;
    OrtMemoryInfo *mem;
    OrtSession *det;
    OrtSession *rec;
    char *det_in;
    char *det_out;
    char *rec_in;
    char *rec_out;
    char **chars;
    int char_count;
};

static char *dup_string(const char *value) {
    if (!value) return NULL;
    size_t len = strlen(value);
    char *copy = (char *)malloc(len + 1);
    if (!copy) return NULL;
    memcpy(copy, value, len + 1);
    return copy;
}

static int ort_error(OcrEngine *e, OrtStatus *status, char *err, size_t errlen) {
    if (!status) return 0;
    const char *message = e->api->GetErrorMessage(status);
    snprintf(err, errlen, "ONNX Runtime 错误：%s", message ? message : "未知错误");
    e->api->ReleaseStatus(status);
    return -1;
}

static int load_dict(const char *path, char ***out_chars, int *out_count, char *err, size_t errlen) {
    FILE *fp = fopen(path, "rb");
    if (!fp) {
        snprintf(err, errlen, "无法读取字符字典：%s", path);
        return -1;
    }
    if (fseek(fp, 0, SEEK_END) != 0) {
        fclose(fp);
        snprintf(err, errlen, "无法读取字符字典：%s", path);
        return -1;
    }
    long size = ftell(fp);
    if (size <= 0) {
        fclose(fp);
        snprintf(err, errlen, "字符字典为空：%s", path);
        return -1;
    }
    rewind(fp);
    char *buf = (char *)malloc((size_t)size + 1);
    if (!buf) {
        fclose(fp);
        snprintf(err, errlen, "内存不足，无法加载字符字典");
        return -1;
    }
    size_t got = fread(buf, 1, (size_t)size, fp);
    fclose(fp);
    buf[got] = '\0';

    int cap = 256;
    int count = 0;
    char **chars = (char **)malloc(sizeof(char *) * (size_t)cap);
    if (!chars) {
        free(buf);
        snprintf(err, errlen, "内存不足，无法加载字符字典");
        return -1;
    }
    char *cursor = buf;
    while (*cursor) {
        char *line = cursor;
        char *nl = strchr(cursor, '\n');
        if (nl) {
            *nl = '\0';
            cursor = nl + 1;
        } else {
            cursor = line + strlen(line);
        }
        size_t line_len = strlen(line);
        if (line_len > 0 && line[line_len - 1] == '\r') line[--line_len] = '\0';
        if (line_len == 0) continue;
        if (count == cap) {
            cap *= 2;
            char **grown = (char **)realloc(chars, sizeof(char *) * (size_t)cap);
            if (!grown) {
                for (int i = 0; i < count; ++i) free(chars[i]);
                free(chars);
                free(buf);
                snprintf(err, errlen, "内存不足，无法加载字符字典");
                return -1;
            }
            chars = grown;
        }
        chars[count] = (char *)malloc(line_len + 1);
        if (!chars[count]) {
            for (int i = 0; i < count; ++i) free(chars[i]);
            free(chars);
            free(buf);
            snprintf(err, errlen, "内存不足，无法加载字符字典");
            return -1;
        }
        memcpy(chars[count], line, line_len + 1);
        count++;
    }
    free(buf);
    if (count == 0) {
        free(chars);
        snprintf(err, errlen, "字符字典没有有效条目：%s", path);
        return -1;
    }
    *out_chars = chars;
    *out_count = count;
    return 0;
}

static char *session_name(OcrEngine *e, OrtSession *session, int is_output, char *err, size_t errlen) {
    OrtAllocator *alloc = NULL;
    if (ort_error(e, e->api->GetAllocatorWithDefaultOptions(&alloc), err, errlen)) return NULL;
    char *raw = NULL;
    OrtStatus *st = is_output
        ? e->api->SessionGetOutputName(session, 0, alloc, &raw)
        : e->api->SessionGetInputName(session, 0, alloc, &raw);
    if (ort_error(e, st, err, errlen)) return NULL;
    char *copy = dup_string(raw);
    if (raw) {
        OrtStatus *free_status = e->api->AllocatorFree(alloc, raw);
        if (free_status) e->api->ReleaseStatus(free_status);
    }
    if (!copy) snprintf(err, errlen, "无法读取模型输入输出名称");
    return copy;
}

static OrtSession *create_session(OcrEngine *e, const char *path, int threads, char *err, size_t errlen) {
    OrtSessionOptions *options = NULL;
    OrtSession *session = NULL;
    if (ort_error(e, e->api->CreateSessionOptions(&options), err, errlen)) return NULL;
    if (ort_error(e, e->api->SetIntraOpNumThreads(options, threads), err, errlen)) goto fail;
    if (ort_error(e, e->api->SetInterOpNumThreads(options, 1), err, errlen)) goto fail;
    if (ort_error(e, e->api->SetSessionGraphOptimizationLevel(options, ORT_ENABLE_ALL), err, errlen)) goto fail;
    if (ort_error(e, e->api->SetSessionLogSeverityLevel(options, ORT_LOGGING_LEVEL_ERROR), err, errlen)) goto fail;
    if (ort_error(e, e->api->DisableCpuMemArena(options), err, errlen)) goto fail;
    if (ort_error(e, e->api->CreateSession(e->env, path, options, &session), err, errlen)) goto fail;
    e->api->ReleaseSessionOptions(options);
    return session;
fail:
    if (session) e->api->ReleaseSession(session);
    if (options) e->api->ReleaseSessionOptions(options);
    return NULL;
}

OcrEngine *ocr_engine_create(
    const char *det_model,
    const char *rec_model,
    const char *dict_path,
    int threads,
    char *err,
    size_t errlen) {
    OcrEngine *e = (OcrEngine *)calloc(1, sizeof(OcrEngine));
    if (!e) {
        snprintf(err, errlen, "内存不足，无法创建 OCR 引擎");
        return NULL;
    }
    e->api = OrtGetApiBase()->GetApi(ORT_API_VERSION);
    if (!e->api) {
        snprintf(err, errlen, "ONNX Runtime API 版本不匹配");
        free(e);
        return NULL;
    }
    if (threads < 1) threads = 1;
    if (threads > 8) threads = 8;

    if (load_dict(dict_path, &e->chars, &e->char_count, err, errlen)) goto fail;
    if (ort_error(e, e->api->CreateEnv(ORT_LOGGING_LEVEL_ERROR, "riolu-ocr", &e->env), err, errlen)) goto fail;
    if (ort_error(e, e->api->CreateCpuMemoryInfo(OrtArenaAllocator, OrtMemTypeDefault, &e->mem), err, errlen)) goto fail;

    e->det = create_session(e, det_model, threads, err, errlen);
    if (!e->det) goto fail;
    e->rec = create_session(e, rec_model, threads, err, errlen);
    if (!e->rec) goto fail;
    e->det_in = session_name(e, e->det, 0, err, errlen);
    if (!e->det_in) goto fail;
    e->det_out = session_name(e, e->det, 1, err, errlen);
    if (!e->det_out) goto fail;
    e->rec_in = session_name(e, e->rec, 0, err, errlen);
    if (!e->rec_in) goto fail;
    e->rec_out = session_name(e, e->rec, 1, err, errlen);
    if (!e->rec_out) goto fail;
    return e;

fail:
    ocr_engine_destroy(e);
    return NULL;
}

void ocr_engine_destroy(OcrEngine *e) {
    if (!e) return;
    if (e->api) {
        if (e->det) e->api->ReleaseSession(e->det);
        if (e->rec) e->api->ReleaseSession(e->rec);
        if (e->mem) e->api->ReleaseMemoryInfo(e->mem);
        if (e->env) e->api->ReleaseEnv(e->env);
    }
    free(e->det_in);
    free(e->det_out);
    free(e->rec_in);
    free(e->rec_out);
    if (e->chars) {
        for (int i = 0; i < e->char_count; ++i) free(e->chars[i]);
        free(e->chars);
    }
    free(e);
}

static int run_session(
    OcrEngine *e,
    OrtSession *session,
    const char *input_name,
    const char *output_name,
    const float *input,
    const int64_t *in_shape,
    size_t in_rank,
    float **out_data,
    int64_t *out_dims,
    int *out_rank,
    char *err,
    size_t errlen) {
    OrtValue *in_value = NULL;
    OrtValue *out_value = NULL;
    OrtTensorTypeAndShapeInfo *info = NULL;
    size_t elements = 1;
    for (size_t i = 0; i < in_rank; ++i) elements *= (size_t)in_shape[i];
    size_t bytes = elements * sizeof(float);
    int rc = -1;

    if (ort_error(e, e->api->CreateTensorWithDataAsOrtValue(
            e->mem, (void *)input, bytes, in_shape, in_rank, ONNX_TENSOR_ELEMENT_DATA_TYPE_FLOAT, &in_value),
            err, errlen)) {
        goto done;
    }
    const char *in_names[1] = {input_name};
    const OrtValue *in_values[1] = {in_value};
    const char *out_names[1] = {output_name};
    if (ort_error(e, e->api->Run(session, NULL, in_names, in_values, 1, out_names, 1, &out_value), err, errlen)) {
        goto done;
    }
    if (ort_error(e, e->api->GetTensorTypeAndShape(out_value, &info), err, errlen)) goto done;
    size_t rank = 0;
    if (ort_error(e, e->api->GetDimensionsCount(info, &rank), err, errlen)) goto done;
    if (rank == 0 || rank > OCR_MAX_RANK) {
        snprintf(err, errlen, "模型输出维度异常");
        goto done;
    }
    if (ort_error(e, e->api->GetDimensions(info, out_dims, rank), err, errlen)) goto done;
    *out_rank = (int)rank;
    size_t count = 0;
    if (ort_error(e, e->api->GetTensorShapeElementCount(info, &count), err, errlen)) goto done;
    void *raw = NULL;
    if (ort_error(e, e->api->GetTensorMutableData(out_value, &raw), err, errlen)) goto done;
    float *copy = (float *)malloc(count * sizeof(float));
    if (!copy) {
        snprintf(err, errlen, "内存不足，无法保存模型输出");
        goto done;
    }
    memcpy(copy, raw, count * sizeof(float));
    *out_data = copy;
    rc = 0;

done:
    if (info) e->api->ReleaseTensorTypeAndShapeInfo(info);
    if (out_value) e->api->ReleaseValue(out_value);
    if (in_value) e->api->ReleaseValue(in_value);
    return rc;
}

static void sample_rgb(const OcrImage *img, double sx, double sy, double out[3]) {
    int w = img->w;
    int h = img->h;
    if (sx < 0) sx = 0;
    if (sy < 0) sy = 0;
    if (sx > w - 1) sx = w - 1;
    if (sy > h - 1) sy = h - 1;
    int x0 = (int)floor(sx);
    int y0 = (int)floor(sy);
    int x1 = x0 + 1 < w ? x0 + 1 : x0;
    int y1 = y0 + 1 < h ? y0 + 1 : y0;
    double fx = sx - x0;
    double fy = sy - y0;
    const unsigned char *p00 = img->rgb + ((size_t)y0 * (size_t)w + (size_t)x0) * 3;
    const unsigned char *p01 = img->rgb + ((size_t)y0 * (size_t)w + (size_t)x1) * 3;
    const unsigned char *p10 = img->rgb + ((size_t)y1 * (size_t)w + (size_t)x0) * 3;
    const unsigned char *p11 = img->rgb + ((size_t)y1 * (size_t)w + (size_t)x1) * 3;
    for (int c = 0; c < 3; ++c) {
        double top = p00[c] * (1.0 - fx) + p01[c] * fx;
        double bottom = p10[c] * (1.0 - fx) + p11[c] * fx;
        out[c] = top * (1.0 - fy) + bottom * fy;
    }
}

static int pt_cmp(const void *a, const void *b) {
    const Pt *pa = (const Pt *)a;
    const Pt *pb = (const Pt *)b;
    if (pa->x < pb->x) return -1;
    if (pa->x > pb->x) return 1;
    if (pa->y < pb->y) return -1;
    if (pa->y > pb->y) return 1;
    return 0;
}

static double cross(const Pt o, const Pt a, const Pt b) {
    return (a.x - o.x) * (b.y - o.y) - (a.y - o.y) * (b.x - o.x);
}

static int convex_hull(const Pt *pts, int n, Pt *hull) {
    if (n < 3) return 0;
    Pt *sorted = (Pt *)malloc(sizeof(Pt) * (size_t)n);
    if (!sorted) return 0;
    memcpy(sorted, pts, sizeof(Pt) * (size_t)n);
    qsort(sorted, (size_t)n, sizeof(Pt), pt_cmp);
    int m = 0;
    for (int i = 0; i < n; ++i) {
        if (m >= 1 && sorted[i].x == sorted[m - 1].x && sorted[i].y == sorted[m - 1].y) continue;
        sorted[m++] = sorted[i];
    }
    if (m < 3) {
        free(sorted);
        return 0;
    }
    int k = 0;
    for (int i = 0; i < m; ++i) {
        while (k >= 2 && cross(hull[k - 2], hull[k - 1], sorted[i]) <= 0) k--;
        hull[k++] = sorted[i];
    }
    int lower = k + 1;
    for (int i = m - 2; i >= 0; --i) {
        while (k >= lower && cross(hull[k - 2], hull[k - 1], sorted[i]) <= 0) k--;
        hull[k++] = sorted[i];
    }
    free(sorted);
    return k - 1;
}

static int min_area_rect(const Pt *hull, int n, Rect *out) {
    if (n < 3) return -1;
    double best_area = 1e300;
    int found = 0;
    for (int i = 0; i < n; ++i) {
        const Pt a = hull[i];
        const Pt b = hull[(i + 1) % n];
        double dx = b.x - a.x;
        double dy = b.y - a.y;
        double len = hypot(dx, dy);
        if (len < 1e-9) continue;
        double ux = dx / len, uy = dy / len;
        double vx = -uy, vy = ux;
        double min_u = 1e300, max_u = -1e300, min_v = 1e300, max_v = -1e300;
        for (int j = 0; j < n; ++j) {
            double rx = hull[j].x - a.x;
            double ry = hull[j].y - a.y;
            double u = rx * ux + ry * uy;
            double v = rx * vx + ry * vy;
            if (u < min_u) min_u = u;
            if (u > max_u) max_u = u;
            if (v < min_v) min_v = v;
            if (v > max_v) max_v = v;
        }
        double w = max_u - min_u;
        double h = max_v - min_v;
        double area = w * h;
        if (area < best_area) {
            best_area = area;
            double cu = (min_u + max_u) * 0.5;
            double cv = (min_v + max_v) * 0.5;
            out->ux = ux;
            out->uy = uy;
            out->vx = vx;
            out->vy = vy;
            out->cx = a.x + cu * ux + cv * vx;
            out->cy = a.y + cu * uy + cv * vy;
            out->w = w;
            out->h = h;
            found = 1;
        }
    }
    return found ? 0 : -1;
}

static void rect_corners(const Rect *r, Pt corners[4]) {
    double hw = r->w * 0.5;
    double hh = r->h * 0.5;
    corners[0].x = r->cx - hw * r->ux - hh * r->vx;
    corners[0].y = r->cy - hw * r->uy - hh * r->vy;
    corners[1].x = r->cx + hw * r->ux - hh * r->vx;
    corners[1].y = r->cy + hw * r->uy - hh * r->vy;
    corners[2].x = r->cx + hw * r->ux + hh * r->vx;
    corners[2].y = r->cy + hw * r->uy + hh * r->vy;
    corners[3].x = r->cx - hw * r->ux + hh * r->vx;
    corners[3].y = r->cy - hw * r->uy + hh * r->vy;
}

static float rect_score(const float *prob, int w, int h, const Rect *r) {
    Pt corners[4];
    rect_corners(r, corners);
    double min_x = 1e300, min_y = 1e300, max_x = -1e300, max_y = -1e300;
    for (int i = 0; i < 4; ++i) {
        if (corners[i].x < min_x) min_x = corners[i].x;
        if (corners[i].x > max_x) max_x = corners[i].x;
        if (corners[i].y < min_y) min_y = corners[i].y;
        if (corners[i].y > max_y) max_y = corners[i].y;
    }
    int x0 = (int)floor(min_x);
    int y0 = (int)floor(min_y);
    int x1 = (int)ceil(max_x);
    int y1 = (int)ceil(max_y);
    if (x0 < 0) x0 = 0;
    if (y0 < 0) y0 = 0;
    if (x1 > w - 1) x1 = w - 1;
    if (y1 > h - 1) y1 = h - 1;
    if (x1 < x0 || y1 < y0) return 0.0f;
    double hw = r->w * 0.5;
    double hh = r->h * 0.5;
    double sum = 0.0;
    long count = 0;
    for (int y = y0; y <= y1; ++y) {
        for (int x = x0; x <= x1; ++x) {
            double dx = x - r->cx;
            double dy = y - r->cy;
            double u = dx * r->ux + dy * r->uy;
            double v = dx * r->vx + dy * r->vy;
            if (fabs(u) <= hw && fabs(v) <= hh) {
                sum += prob[(size_t)y * (size_t)w + (size_t)x];
                count++;
            }
        }
    }
    return count > 0 ? (float)(sum / (double)count) : 0.0f;
}

static void order_quad(const Pt pts[4], OcrQuad *quad, float score) {
    /* 按极角顺时针排序，再把左上角（x+y 最小）放在首位 */
    Pt sorted[4];
    memcpy(sorted, pts, sizeof(Pt) * 4);
    double cx = 0, cy = 0;
    for (int i = 0; i < 4; ++i) {
        cx += sorted[i].x;
        cy += sorted[i].y;
    }
    cx *= 0.25;
    cy *= 0.25;
    double angles[4];
    for (int i = 0; i < 4; ++i) angles[i] = atan2(sorted[i].y - cy, sorted[i].x - cx);
    for (int i = 1; i < 4; ++i) {
        for (int j = i; j > 0 && angles[j] < angles[j - 1]; --j) {
            double ta = angles[j];
            angles[j] = angles[j - 1];
            angles[j - 1] = ta;
            Pt tp = sorted[j];
            sorted[j] = sorted[j - 1];
            sorted[j - 1] = tp;
        }
    }
    int start = 0;
    double best = 1e300;
    for (int i = 0; i < 4; ++i) {
        double sum = sorted[i].x + sorted[i].y;
        if (sum < best) {
            best = sum;
            start = i;
        }
    }
    quad->score = score;
    for (int i = 0; i < 4; ++i) {
        Pt p = sorted[(start + i) % 4];
        quad->x[i] = (float)p.x;
        quad->y[i] = (float)p.y;
    }
}

static void quad_bbox(const OcrQuad *q, double *min_x, double *min_y, double *max_x, double *max_y) {
    *min_x = *min_y = 1e300;
    *max_x = *max_y = -1e300;
    for (int i = 0; i < 4; ++i) {
        if (q->x[i] < *min_x) *min_x = q->x[i];
        if (q->x[i] > *max_x) *max_x = q->x[i];
        if (q->y[i] < *min_y) *min_y = q->y[i];
        if (q->y[i] > *max_y) *max_y = q->y[i];
    }
}

static void sort_reading_order(OcrQuad *quads, int count) {
    if (count <= 1) return;
    typedef struct {
        double cx, cy, min_x;
        int used;
    } Info;
    Info *info = (Info *)malloc(sizeof(Info) * (size_t)count);
    if (!info) return;
    for (int i = 0; i < count; ++i) {
        double minx, miny, maxx, maxy;
        quad_bbox(&quads[i], &minx, &miny, &maxx, &maxy);
        info[i].cx = (minx + maxx) * 0.5;
        info[i].cy = (miny + maxy) * 0.5;
        info[i].min_x = minx;
        info[i].used = 0;
    }
    OcrQuad *sorted = (OcrQuad *)malloc(sizeof(OcrQuad) * (size_t)count);
    if (!sorted) {
        free(info);
        return;
    }
    int out = 0;
    while (out < count) {
        int seed = -1;
        double seed_cy = 1e300;
        for (int i = 0; i < count; ++i) {
            if (!info[i].used && info[i].cy < seed_cy) {
                seed_cy = info[i].cy;
                seed = i;
            }
        }
        if (seed < 0) break;
        int row[512];
        int row_n = 0;
        int limit = count < 512 ? count : 512;
        (void)limit;
        info[seed].used = 1;
        row[row_n++] = seed;
        double row_cy = info[seed].cy;
        double seed_minx, seed_miny, seed_maxx, seed_maxy;
        quad_bbox(&quads[seed], &seed_minx, &seed_miny, &seed_maxx, &seed_maxy);
        double row_h = seed_maxy - seed_miny;
        for (int i = 0; i < count; ++i) {
            if (info[i].used) continue;
            double minx, miny, maxx, maxy;
            quad_bbox(&quads[i], &minx, &miny, &maxx, &maxy);
            double h = maxy - miny;
            double tol = 0.5 * (h < row_h ? h : row_h);
            if (tol < 2.0) tol = 2.0;
            if (fabs(info[i].cy - row_cy) <= tol && row_n < 512) {
                info[i].used = 1;
                row[row_n++] = i;
            }
        }
        for (int a = 1; a < row_n; ++a) {
            for (int b = a; b > 0 && info[row[b]].min_x < info[row[b - 1]].min_x; --b) {
                int t = row[b];
                row[b] = row[b - 1];
                row[b - 1] = t;
            }
        }
        for (int i = 0; i < row_n && out < count; ++i) sorted[out++] = quads[row[i]];
    }
    memcpy(quads, sorted, sizeof(OcrQuad) * (size_t)count);
    free(sorted);
    free(info);
}

void ocr_free_quads(OcrQuadList *list) {
    if (!list) return;
    free(list->items);
    list->items = NULL;
    list->count = 0;
    list->cap = 0;
}

static int quad_list_push(OcrQuadList *list, const OcrQuad *quad) {
    if (list->count == list->cap) {
        int next = list->cap < 8 ? 8 : list->cap * 2;
        OcrQuad *grown = (OcrQuad *)realloc(list->items, sizeof(OcrQuad) * (size_t)next);
        if (!grown) return -1;
        list->items = grown;
        list->cap = next;
    }
    list->items[list->count++] = *quad;
    return 0;
}

int ocr_detect(OcrEngine *engine, const OcrImage *img, OcrQuadList *out, char *err, size_t errlen) {
    memset(out, 0, sizeof(*out));
    int ow = img->w, oh = img->h;
    if (ow <= 0 || oh <= 0) {
        snprintf(err, errlen, "图片尺寸无效");
        return -1;
    }
    double pre = 1.0;
    double longest = ow > oh ? ow : oh;
    if (longest > OCR_DET_MAX_SIDE) pre = OCR_DET_MAX_SIDE / longest;
    double bw = ow * pre;
    double bh = oh * pre;
    double min_side = bw < bh ? bw : bh;
    double ratio = 1.0;
    if (min_side < OCR_DET_LIMIT && min_side > 0) ratio = OCR_DET_LIMIT / min_side;
    int rw = (int)llround(bw * ratio / 32.0) * 32;
    int rh = (int)llround(bh * ratio / 32.0) * 32;
    if (rw < 32) rw = 32;
    if (rh < 32) rh = 32;
    /* 小图按最小边放大后可能超过长边上限，这里再按长边收一次，避免极端长条张量 */
    int det_long = rw > rh ? rw : rh;
    if (det_long > (int)OCR_DET_MAX_SIDE) {
        double cap = OCR_DET_MAX_SIDE / (double)det_long;
        rw = (int)llround(rw * cap / 32.0) * 32;
        rh = (int)llround(rh * cap / 32.0) * 32;
        if (rw < 32) rw = 32;
        if (rh < 32) rh = 32;
    }

    size_t plane = (size_t)rw * (size_t)rh;
    float *input = (float *)malloc(plane * 3 * sizeof(float));
    if (!input) {
        snprintf(err, errlen, "内存不足，无法准备检测输入");
        return -1;
    }
    const float det_mean[3] = {0.485f, 0.456f, 0.406f};
    const float det_std[3] = {0.229f, 0.224f, 0.225f};
    for (int y = 0; y < rh; ++y) {
        double sy = ((double)y + 0.5) * (double)oh / (double)rh - 0.5;
        for (int x = 0; x < rw; ++x) {
            double sx = ((double)x + 0.5) * (double)ow / (double)rw - 0.5;
            double rgb[3];
            sample_rgb(img, sx, sy, rgb);
            size_t idx = (size_t)y * (size_t)rw + (size_t)x;
            input[0 * plane + idx] = ((float)rgb[2] / 255.0f - det_mean[0]) / det_std[0];
            input[1 * plane + idx] = ((float)rgb[1] / 255.0f - det_mean[1]) / det_std[1];
            input[2 * plane + idx] = ((float)rgb[0] / 255.0f - det_mean[2]) / det_std[2];
        }
    }

    int64_t in_shape[4] = {1, 3, (int64_t)rh, (int64_t)rw};
    float *output = NULL;
    int64_t out_dims[OCR_MAX_RANK];
    int out_rank = 0;
    if (run_session(engine, engine->det, engine->det_in, engine->det_out, input, in_shape, 4,
                    &output, out_dims, &out_rank, err, errlen)) {
        free(input);
        return -1;
    }
    free(input);
    if (out_rank != 4 || out_dims[2] != rh || out_dims[3] != rw) {
        snprintf(err, errlen, "检测模型输出尺寸异常");
        free(output);
        return -1;
    }

    size_t n = plane;
    unsigned char *mask = (unsigned char *)calloc(n, 1);
    int32_t *queue = (int32_t *)malloc(n * sizeof(int32_t));
    if (!mask || !queue) {
        snprintf(err, errlen, "内存不足，无法执行检测后处理");
        free(output);
        free(mask);
        free(queue);
        return -1;
    }
    for (size_t i = 0; i < n; ++i) mask[i] = output[i] > OCR_DET_THRESH ? 1 : 0;

    double fw = (double)ow / (double)rw;
    double fh = (double)oh / (double)rh;
    const int dx8[8] = {-1, 0, 1, -1, 1, -1, 0, 1};
    const int dy8[8] = {-1, -1, -1, 0, 0, 1, 1, 1};
    const int dx4[4] = {0, -1, 1, 0};
    const int dy4[4] = {-1, 0, 0, 1};

    Pt *boundary = NULL;
    int boundary_cap = 0;
    Pt *hull = NULL;
    int hull_cap = 0;
    int rc = 0;

    for (int y = 0; y < rh; ++y) {
        for (int x = 0; x < rw; ++x) {
            size_t start = (size_t)y * (size_t)rw + (size_t)x;
            if (mask[start] != 1) continue;
            int head = 0, tail = 0;
            queue[tail++] = (int32_t)start;
            mask[start] = 2;
            int minx = x, maxx = x, miny = y, maxy = y;
            int boundary_n = 0;
            while (head < tail) {
                int32_t cur = queue[head++];
                int cy = cur / rw;
                int cx = cur % rw;
                if (cx < minx) minx = cx;
                if (cx > maxx) maxx = cx;
                if (cy < miny) miny = cy;
                if (cy > maxy) maxy = cy;
                int is_boundary = 0;
                for (int k = 0; k < 4; ++k) {
                    int nx = cx + dx4[k];
                    int ny = cy + dy4[k];
                    if (nx < 0 || ny < 0 || nx >= rw || ny >= rh) {
                        is_boundary = 1;
                        continue;
                    }
                    size_t nidx = (size_t)ny * (size_t)rw + (size_t)nx;
                    if (mask[nidx] == 0) is_boundary = 1;
                }
                if (is_boundary) {
                    if (boundary_n == boundary_cap) {
                        int next = boundary_cap < 128 ? 128 : boundary_cap * 2;
                        Pt *grown = (Pt *)realloc(boundary, sizeof(Pt) * (size_t)next);
                        if (!grown) {
                            snprintf(err, errlen, "内存不足，无法保存检测轮廓");
                            rc = -1;
                            goto cleanup;
                        }
                        boundary = grown;
                        boundary_cap = next;
                    }
                    boundary[boundary_n].x = cx;
                    boundary[boundary_n].y = cy;
                    boundary_n++;
                }
                for (int k = 0; k < 8; ++k) {
                    int nx = cx + dx8[k];
                    int ny = cy + dy8[k];
                    if (nx < 0 || ny < 0 || nx >= rw || ny >= rh) continue;
                    size_t nidx = (size_t)ny * (size_t)rw + (size_t)nx;
                    if (mask[nidx] == 1) {
                        mask[nidx] = 2;
                        queue[tail++] = (int32_t)nidx;
                    }
                }
            }
            int bw_i = maxx - minx + 1;
            int bh_i = maxy - miny + 1;
            if (bw_i < 3 || bh_i < 3) continue;
            if (boundary_n < 3) continue;
            if (hull_cap < boundary_n) {
                int next = boundary_n > 128 ? boundary_n : 128;
                Pt *grown = (Pt *)realloc(hull, sizeof(Pt) * (size_t)next);
                if (!grown) {
                    snprintf(err, errlen, "内存不足，无法执行凸包计算");
                    rc = -1;
                    goto cleanup;
                }
                hull = grown;
                hull_cap = next;
            }
            int hull_n = convex_hull(boundary, boundary_n, hull);
            if (hull_n < 3) continue;
            Rect rect;
            if (min_area_rect(hull, hull_n, &rect)) continue;
            double min_side_rect = rect.w < rect.h ? rect.w : rect.h;
            if (min_side_rect < 3.0) continue;
            float score = rect_score(output, rw, rh, &rect);
            if (score < OCR_DET_BOX_THRESH) continue;

            double dist = (rect.w * rect.h * (double)OCR_DET_UNCLIP) / (2.0 * (rect.w + rect.h));
            Rect expanded = rect;
            expanded.w += 2.0 * dist;
            expanded.h += 2.0 * dist;
            Pt corners[4];
            rect_corners(&expanded, corners);
            for (int i = 0; i < 4; ++i) {
                corners[i].x *= fw;
                corners[i].y *= fh;
                if (corners[i].x < 0) corners[i].x = 0;
                if (corners[i].x > ow - 1) corners[i].x = ow - 1;
                if (corners[i].y < 0) corners[i].y = 0;
                if (corners[i].y > oh - 1) corners[i].y = oh - 1;
            }
            double scale_min = fw < fh ? fw : fh;
            if ((expanded.w * scale_min < 3.0) || (expanded.h * scale_min < 3.0)) continue;
            OcrQuad quad;
            order_quad(corners, &quad, score);
            if (quad_list_push(out, &quad)) {
                snprintf(err, errlen, "内存不足，无法保存检测结果");
                rc = -1;
                goto cleanup;
            }
        }
    }
    sort_reading_order(out->items, out->count);

cleanup:
    free(boundary);
    free(hull);
    free(mask);
    free(queue);
    free(output);
    if (rc != 0) ocr_free_quads(out);
    return rc;
}

static int solve_homography(const Pt quad[4], double cw, double ch, double hmat[3][3]) {
    /* 求解把目标矩形 (u,v) 映射到原图四点 (x,y) 的单应矩阵 */
    double a[8][9];
    memset(a, 0, sizeof(a));
    const double u[4] = {0.0, cw, cw, 0.0};
    const double v[4] = {0.0, 0.0, ch, ch};
    for (int i = 0; i < 4; ++i) {
        double x = quad[i].x;
        double y = quad[i].y;
        int r = i * 2;
        a[r][0] = u[i];
        a[r][1] = v[i];
        a[r][2] = 1.0;
        a[r][6] = -x * u[i];
        a[r][7] = -x * v[i];
        a[r][8] = x;
        a[r + 1][3] = u[i];
        a[r + 1][4] = v[i];
        a[r + 1][5] = 1.0;
        a[r + 1][6] = -y * u[i];
        a[r + 1][7] = -y * v[i];
        a[r + 1][8] = y;
    }
    for (int col = 0; col < 8; ++col) {
        int pivot = col;
        for (int r = col + 1; r < 8; ++r) {
            if (fabs(a[r][col]) > fabs(a[pivot][col])) pivot = r;
        }
        if (fabs(a[pivot][col]) < 1e-12) return -1;
        if (pivot != col) {
            for (int c = col; c < 9; ++c) {
                double t = a[col][c];
                a[col][c] = a[pivot][c];
                a[pivot][c] = t;
            }
        }
        double div = a[col][col];
        for (int c = col; c < 9; ++c) a[col][c] /= div;
        for (int r = 0; r < 8; ++r) {
            if (r == col) continue;
            double factor = a[r][col];
            if (fabs(factor) < 1e-18) continue;
            for (int c = col; c < 9; ++c) a[r][c] -= factor * a[col][c];
        }
    }
    hmat[0][0] = a[0][8];
    hmat[0][1] = a[1][8];
    hmat[0][2] = a[2][8];
    hmat[1][0] = a[3][8];
    hmat[1][1] = a[4][8];
    hmat[1][2] = a[5][8];
    hmat[2][0] = a[6][8];
    hmat[2][1] = a[7][8];
    hmat[2][2] = 1.0;
    return 0;
}

int ocr_recognize(
    OcrEngine *engine,
    const OcrImage *img,
    const OcrQuad *quad,
    char **text_out,
    float *conf_out,
    char *err,
    size_t errlen) {
    *text_out = NULL;
    *conf_out = 0.0f;

    Pt pts[4];
    for (int i = 0; i < 4; ++i) {
        pts[i].x = quad->x[i];
        pts[i].y = quad->y[i];
    }
    double top = hypot(pts[1].x - pts[0].x, pts[1].y - pts[0].y);
    double bottom = hypot(pts[2].x - pts[3].x, pts[2].y - pts[3].y);
    double left = hypot(pts[3].x - pts[0].x, pts[3].y - pts[0].y);
    double right = hypot(pts[2].x - pts[1].x, pts[2].y - pts[1].y);
    int cw = (int)llround(top > bottom ? top : bottom);
    int ch = (int)llround(left > right ? left : right);
    if (cw < 2 || ch < 2) {
        snprintf(err, errlen, "文本框尺寸过小");
        return -1;
    }
    double hmat[3][3];
    if (solve_homography(pts, (double)cw, (double)ch, hmat)) {
        snprintf(err, errlen, "文本框透视变换失败");
        return -1;
    }
    unsigned char *crop = (unsigned char *)malloc((size_t)cw * (size_t)ch * 3);
    if (!crop) {
        snprintf(err, errlen, "内存不足，无法裁剪文本框");
        return -1;
    }
    for (int y = 0; y < ch; ++y) {
        for (int x = 0; x < cw; ++x) {
            double u = (double)x;
            double v = (double)y;
            double denom = hmat[2][0] * u + hmat[2][1] * v + hmat[2][2];
            double sx = (hmat[0][0] * u + hmat[0][1] * v + hmat[0][2]) / denom;
            double sy = (hmat[1][0] * u + hmat[1][1] * v + hmat[1][2]) / denom;
            double rgb[3];
            sample_rgb(img, sx, sy, rgb);
            unsigned char *dst = crop + ((size_t)y * (size_t)cw + (size_t)x) * 3;
            dst[0] = (unsigned char)(rgb[0] + 0.5);
            dst[1] = (unsigned char)(rgb[1] + 0.5);
            dst[2] = (unsigned char)(rgb[2] + 0.5);
        }
    }
    OcrImage crop_img;
    crop_img.w = cw;
    crop_img.h = ch;
    crop_img.rgb = crop;

    int rh = OCR_REC_HEIGHT;
    int rw = (int)ceil((double)rh * (double)cw / (double)ch);
    if (rw < 1) rw = 1;
    if (rw > OCR_REC_MAX_WIDTH) rw = OCR_REC_MAX_WIDTH;
    size_t plane = (size_t)rw * (size_t)rh;
    float *input = (float *)malloc(plane * 3 * sizeof(float));
    if (!input) {
        free(crop);
        snprintf(err, errlen, "内存不足，无法准备识别输入");
        return -1;
    }
    for (int y = 0; y < rh; ++y) {
        double sy = ((double)y + 0.5) * (double)ch / (double)rh - 0.5;
        for (int x = 0; x < rw; ++x) {
            double sx = ((double)x + 0.5) * (double)cw / (double)rw - 0.5;
            double rgb[3];
            sample_rgb(&crop_img, sx, sy, rgb);
            size_t idx = (size_t)y * (size_t)rw + (size_t)x;
            input[0 * plane + idx] = (float)(rgb[2] / 127.5 - 1.0);
            input[1 * plane + idx] = (float)(rgb[1] / 127.5 - 1.0);
            input[2 * plane + idx] = (float)(rgb[0] / 127.5 - 1.0);
        }
    }
    free(crop);

    int64_t in_shape[4] = {1, 3, (int64_t)rh, (int64_t)rw};
    float *output = NULL;
    int64_t out_dims[OCR_MAX_RANK];
    int out_rank = 0;
    if (run_session(engine, engine->rec, engine->rec_in, engine->rec_out, input, in_shape, 4,
                    &output, out_dims, &out_rank, err, errlen)) {
        free(input);
        return -1;
    }
    free(input);

    int64_t steps = 0;
    int64_t classes = 0;
    if (out_rank == 3 && out_dims[0] == 1) {
        steps = out_dims[1];
        classes = out_dims[2];
    } else if (out_rank == 2) {
        steps = out_dims[0];
        classes = out_dims[1];
    } else {
        snprintf(err, errlen, "识别模型输出维度异常");
        free(output);
        return -1;
    }
    if (classes != (int64_t)engine->char_count + 2) {
        snprintf(err, errlen, "字符字典与识别模型输出不匹配（字典 %d 项，模型 %lld 类）",
                 engine->char_count, (long long)classes);
        free(output);
        return -1;
    }
    if (steps <= 0) {
        free(output);
        *text_out = dup_string("");
        return *text_out ? 0 : -1;
    }

    size_t cap = (size_t)steps * 4 + 8;
    char *text = (char *)malloc(cap);
    if (!text) {
        free(output);
        snprintf(err, errlen, "内存不足，无法保存识别文本");
        return -1;
    }
    size_t len = 0;
    double conf_sum = 0.0;
    int conf_count = 0;
    int64_t last = -1;
    for (int64_t t = 0; t < steps; ++t) {
        const float *row = output + (size_t)t * (size_t)classes;
        int64_t best = 0;
        float best_val = row[0];
        for (int64_t c = 1; c < classes; ++c) {
            if (row[c] > best_val) {
                best_val = row[c];
                best = c;
            }
        }
        if (best != 0 && best != last) {
            const char *piece = NULL;
            if (best >= 1 && best <= (int64_t)engine->char_count) {
                piece = engine->chars[best - 1];
            } else if (best == (int64_t)engine->char_count + 1) {
                piece = " ";
            }
            if (piece) {
                size_t plen = strlen(piece);
                if (len + plen + 1 > cap) {
                    cap = (len + plen + 1) * 2;
                    char *grown = (char *)realloc(text, cap);
                    if (!grown) {
                        free(text);
                        free(output);
                        snprintf(err, errlen, "内存不足，无法保存识别文本");
                        return -1;
                    }
                    text = grown;
                }
                memcpy(text + len, piece, plen);
                len += plen;
                text[len] = '\0';
            }
            conf_sum += best_val;
            conf_count++;
        }
        last = best;
    }
    free(output);
    if (len == 0) {
        text[0] = '\0';
        *conf_out = 0.0f;
    } else {
        *conf_out = (float)(conf_sum / (double)(conf_count > 0 ? conf_count : 1));
    }
    *text_out = text;
    return 0;
}

void ocr_free_blocks(OcrBlockList *list) {
    if (!list) return;
    for (int i = 0; i < list->count; ++i) free(list->items[i].text);
    free(list->items);
    list->items = NULL;
    list->count = 0;
    list->cap = 0;
}
