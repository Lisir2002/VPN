#include "ocr.h"

#include "third_party/cJSON.h"

#include <dirent.h>
#include <math.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>

static double now_ms(void) {
    struct timespec ts;
    clock_gettime(CLOCK_MONOTONIC, &ts);
    return (double)ts.tv_sec * 1000.0 + (double)ts.tv_nsec / 1000000.0;
}

static void print_json(cJSON *root) {
    char *text = cJSON_PrintUnformatted(root);
    if (text) {
        puts(text);
        free(text);
    }
}

static int ends_with(const char *value, const char *suffix) {
    size_t len = strlen(value);
    size_t slen = strlen(suffix);
    if (len < slen) return 0;
    return strcmp(value + len - slen, suffix) == 0;
}

static int has_model(const char *dir, const char *needle, char *out, size_t out_len) {
    DIR *handle = opendir(dir);
    if (!handle) return -1;
    char found[1024] = {0};
    struct dirent *entry;
    while ((entry = readdir(handle)) != NULL) {
        const char *name = entry->d_name;
        if (name[0] == '.') continue;
        if (!ends_with(name, ".onnx")) continue;
        if (!strstr(name, needle)) continue;
        if (found[0] == 0 || strcmp(name, found) < 0) snprintf(found, sizeof(found), "%s", name);
    }
    closedir(handle);
    if (found[0] == 0) return -1;
    snprintf(out, out_len, "%s/%s", dir, found);
    return 0;
}

static int find_dict(const char *dir, char *out, size_t out_len) {
    char preferred[1024];
    snprintf(preferred, sizeof(preferred), "%s/ppocr_keys_v1.txt", dir);
    FILE *fp = fopen(preferred, "rb");
    if (fp) {
        fclose(fp);
        snprintf(out, out_len, "%s", preferred);
        return 0;
    }
    DIR *handle = opendir(dir);
    if (!handle) return -1;
    char found[1024] = {0};
    struct dirent *entry;
    while ((entry = readdir(handle)) != NULL) {
        const char *name = entry->d_name;
        if (name[0] == '.') continue;
        if (!ends_with(name, ".txt")) continue;
        if (found[0] == 0 || strcmp(name, found) < 0) snprintf(found, sizeof(found), "%s", name);
    }
    closedir(handle);
    if (found[0] == 0) return -1;
    snprintf(out, out_len, "%s/%s", dir, found);
    return 0;
}

static void read_model_version(const char *workdir, char *out, size_t out_len) {
    out[0] = '\0';
    char path[1024];
    snprintf(path, sizeof(path), "%s/module.json", workdir);
    FILE *fp = fopen(path, "rb");
    if (!fp) return;
    if (fseek(fp, 0, SEEK_END) != 0) {
        fclose(fp);
        return;
    }
    long size = ftell(fp);
    if (size <= 0 || size > 256 * 1024) {
        fclose(fp);
        return;
    }
    rewind(fp);
    char *buf = (char *)malloc((size_t)size + 1);
    if (!buf) {
        fclose(fp);
        return;
    }
    size_t got = fread(buf, 1, (size_t)size, fp);
    fclose(fp);
    buf[got] = '\0';
    cJSON *root = cJSON_Parse(buf);
    free(buf);
    if (!root) return;
    cJSON *version = cJSON_GetObjectItemCaseSensitive(root, "modelVersion");
    if (cJSON_IsString(version) && version->valuestring) {
        snprintf(out, out_len, "%s", version->valuestring);
    }
    cJSON_Delete(root);
}

static void add_failure(cJSON *failures, const char *message) {
    cJSON_AddItemToArray(failures, cJSON_CreateString(message));
}

static const char *status_name(int failures, int processed, int blocks) {
    if (failures == 0) return "Ready";
    if (processed > 0 || blocks > 0) return "Partial";
    return "Failed";
}

static int resolve_path(const char *dir, const char *name, char *out, size_t out_len) {
    if (strchr(name, '/') != NULL) snprintf(out, out_len, "%s", name);
    else snprintf(out, out_len, "%s/%s", dir, name);
    FILE *fp = fopen(out, "rb");
    if (!fp) return -1;
    fclose(fp);
    return 0;
}

static int run_check(
    const char *workdir,
    const char *rec_arg,
    const char *det_arg,
    const char *dict_arg) {
    char models_dir[1024], dict_dir[1024], workdir_buf[1024];
    snprintf(workdir_buf, sizeof(workdir_buf), "%s", workdir);
    size_t wlen = strlen(workdir_buf);
    while (wlen > 1 && workdir_buf[wlen - 1] == '/') workdir_buf[--wlen] = '\0';
    snprintf(models_dir, sizeof(models_dir), "%s/models", workdir_buf);
    snprintf(dict_dir, sizeof(dict_dir), "%s/dict", workdir_buf);

    char rec_path[1024] = {0};
    char det_path[1024] = {0};
    char dict_path[1024] = {0};
    char err[512] = {0};
    if (rec_arg && rec_arg[0]) {
        if (resolve_path(models_dir, rec_arg, rec_path, sizeof(rec_path))) {
            snprintf(err, sizeof(err), "识别模型不存在：%s", rec_arg);
            goto failed;
        }
    } else if (has_model(models_dir, "rec", rec_path, sizeof(rec_path))) {
        snprintf(err, sizeof(err), "未找到识别模型文件");
        goto failed;
    }
    if (det_arg && det_arg[0]) {
        if (resolve_path(models_dir, det_arg, det_path, sizeof(det_path))) {
            snprintf(err, sizeof(err), "检测模型不存在：%s", det_arg);
            goto failed;
        }
    } else if (has_model(models_dir, "det", det_path, sizeof(det_path))) {
        snprintf(err, sizeof(err), "未找到检测模型文件");
        goto failed;
    }
    if (dict_arg && dict_arg[0]) {
        if (resolve_path(dict_dir, dict_arg, dict_path, sizeof(dict_path))) {
            snprintf(err, sizeof(err), "字符字典不存在：%s", dict_arg);
            goto failed;
        }
    } else if (find_dict(dict_dir, dict_path, sizeof(dict_path))) {
        snprintf(err, sizeof(err), "未找到字符字典文件");
        goto failed;
    }
    OcrEngine *engine = ocr_engine_create(det_path, rec_path, dict_path, 1, err, sizeof(err));
    if (!engine) goto failed;
    ocr_engine_destroy(engine);

    char version[256];
    read_model_version(workdir_buf, version, sizeof(version));
    cJSON *root = cJSON_CreateObject();
    cJSON_AddStringToObject(root, "status", "Ready");
    cJSON_AddStringToObject(root, "engine", "onnxruntime");
    cJSON_AddStringToObject(root, "modelVersion", version);
    cJSON_AddStringToObject(root, "detail", "检测与识别模型加载成功");
    print_json(root);
    cJSON_Delete(root);
    return 0;

failed:
    {
        cJSON *root = cJSON_CreateObject();
        cJSON_AddStringToObject(root, "status", "Failed");
        cJSON_AddStringToObject(root, "engine", "onnxruntime");
        cJSON *failures = cJSON_AddArrayToObject(root, "failures");
        add_failure(failures, err[0] ? err : "OCR 运行时自检失败");
        print_json(root);
        cJSON_Delete(root);
    }
    return 1;
}

static int run_task(const char *workdir_arg, const char *task_path) {
    double started = now_ms();
    char workdir[1024];
    snprintf(workdir, sizeof(workdir), "%s", workdir_arg);
    size_t wlen = strlen(workdir);
    while (wlen > 1 && workdir[wlen - 1] == '/') workdir[--wlen] = '\0';
    char models_dir[1024], dict_dir[1024];
    snprintf(models_dir, sizeof(models_dir), "%s/models", workdir);
    snprintf(dict_dir, sizeof(dict_dir), "%s/dict", workdir);
    char version[256];
    read_model_version(workdir, version, sizeof(version));

    char err[1024] = {0};
    char *task_text = NULL;
    cJSON *root = NULL;
    cJSON *out = NULL;
    cJSON *failures = NULL;
    cJSON *blocks = NULL;
    char *rec_text = NULL;
    int exit_code = 0;
    int failure_count = 0;
    int processed_pages = 0;
    int block_count = 0;

    out = cJSON_CreateObject();
    cJSON_AddStringToObject(out, "engine", "onnxruntime");
    cJSON_AddStringToObject(out, "modelVersion", version);
    cJSON_AddStringToObject(out, "language", "");
    failures = cJSON_AddArrayToObject(out, "failures");
    blocks = cJSON_AddArrayToObject(out, "blocks");

    FILE *fp = fopen(task_path, "rb");
    if (!fp) {
        snprintf(err, sizeof(err), "无法读取任务文件");
        goto emit;
    }
    if (fseek(fp, 0, SEEK_END) != 0) {
        fclose(fp);
        snprintf(err, sizeof(err), "无法读取任务文件");
        goto emit;
    }
    long task_size = ftell(fp);
    if (task_size <= 0 || task_size > 4 * 1024 * 1024) {
        fclose(fp);
        snprintf(err, sizeof(err), "任务文件为空或过大");
        goto emit;
    }
    rewind(fp);
    task_text = (char *)malloc((size_t)task_size + 1);
    if (!task_text) {
        fclose(fp);
        snprintf(err, sizeof(err), "内存不足，无法读取任务文件");
        goto emit;
    }
    size_t got = fread(task_text, 1, (size_t)task_size, fp);
    fclose(fp);
    task_text[got] = '\0';
    root = cJSON_Parse(task_text);
    if (!root) {
        snprintf(err, sizeof(err), "任务文件不是合法 JSON");
        goto emit;
    }
    cJSON *inputs = cJSON_GetObjectItemCaseSensitive(root, "inputs");
    if (!cJSON_IsArray(inputs) || cJSON_GetArraySize(inputs) == 0) {
        snprintf(err, sizeof(err), "OCR 任务至少需要一个输入图片");
        goto emit;
    }
    cJSON *cancelled = cJSON_GetObjectItemCaseSensitive(root, "cancelled");
    if (cJSON_IsTrue(cancelled)) {
        snprintf(err, sizeof(err), "OCR 任务已取消");
        goto emit;
    }
    int max_threads = 2;
    int max_pages = 20;
    cJSON *limits = cJSON_GetObjectItemCaseSensitive(root, "limits");
    if (cJSON_IsObject(limits)) {
        cJSON *threads = cJSON_GetObjectItemCaseSensitive(limits, "maxThreads");
        if (cJSON_IsNumber(threads) && threads->valueint >= 1) max_threads = threads->valueint;
        cJSON *pages = cJSON_GetObjectItemCaseSensitive(limits, "maxPages");
        if (cJSON_IsNumber(pages) && pages->valueint >= 1) max_pages = pages->valueint;
    }

    char det_path[1024] = {0};
    char rec_path[1024] = {0};
    char dict_path[1024] = {0};
    if (has_model(models_dir, "det", det_path, sizeof(det_path))) {
        snprintf(err, sizeof(err), "未找到检测模型文件");
        goto emit;
    }
    if (has_model(models_dir, "rec", rec_path, sizeof(rec_path))) {
        snprintf(err, sizeof(err), "未找到识别模型文件");
        goto emit;
    }
    if (find_dict(dict_dir, dict_path, sizeof(dict_path))) {
        snprintf(err, sizeof(err), "未找到字符字典文件");
        goto emit;
    }
    OcrEngine *engine = ocr_engine_create(det_path, rec_path, dict_path, max_threads, err, sizeof(err));
    if (!engine) goto emit;

    int total_inputs = cJSON_GetArraySize(inputs);
    if (total_inputs > max_pages) {
        char message[256];
        snprintf(message, sizeof(message), "输入页数超过上限：共 %d 页，上限 %d 页，仅处理前 %d 页",
                 total_inputs, max_pages, max_pages);
        add_failure(failures, message);
        failure_count++;
    }
    int limit = total_inputs < max_pages ? total_inputs : max_pages;
    for (int index = 0; index < limit; ++index) {
        cJSON *item = cJSON_GetArrayItem(inputs, index);
        if (!cJSON_IsString(item) || !item->valuestring) {
            char message[128];
            snprintf(message, sizeof(message), "第 %d 个输入路径无效", index + 1);
            add_failure(failures, message);
            failure_count++;
            continue;
        }
        const char *path = item->valuestring;
        OcrImage image;
        char decode_err[256] = {0};
        if (ocr_decode_image(path, &image, decode_err, sizeof(decode_err))) {
            char message[512];
            snprintf(message, sizeof(message), "第 %d 页识别失败：%s", index + 1,
                     decode_err[0] ? decode_err : "图片无法解码");
            add_failure(failures, message);
            failure_count++;
            continue;
        }
        OcrQuadList quads;
        char detect_err[256] = {0};
        if (ocr_detect(engine, &image, &quads, detect_err, sizeof(detect_err))) {
            char message[512];
            snprintf(message, sizeof(message), "第 %d 页文本检测失败：%s", index + 1,
                     detect_err[0] ? detect_err : "未知错误");
            add_failure(failures, message);
            failure_count++;
            ocr_free_image(&image);
            continue;
        }
        for (int q = 0; q < quads.count; ++q) {
            char *text = NULL;
            float conf = 0.0f;
            char rec_err[256] = {0};
            if (ocr_recognize(engine, &image, &quads.items[q], &text, &conf, rec_err, sizeof(rec_err))) {
                char message[512];
                snprintf(message, sizeof(message), "第 %d 页第 %d 行识别失败：%s", index + 1, q + 1,
                         rec_err[0] ? rec_err : "未知错误");
                add_failure(failures, message);
                failure_count++;
                free(text);
                continue;
            }
            if (text && text[0] != '\0') {
                double minx, miny, maxx, maxy;
                minx = miny = 1e300;
                maxx = maxy = -1e300;
                for (int k = 0; k < 4; ++k) {
                    double px = quads.items[q].x[k];
                    double py = quads.items[q].y[k];
                    if (px < minx) minx = px;
                    if (px > maxx) maxx = px;
                    if (py < miny) miny = py;
                    if (py > maxy) maxy = py;
                }
                int x0 = (int)floor(minx);
                int y0 = (int)floor(miny);
                int x1 = (int)ceil(maxx);
                int y1 = (int)ceil(maxy);
                if (x0 < 0) x0 = 0;
                if (y0 < 0) y0 = 0;
                if (x1 > image.w) x1 = image.w;
                if (y1 > image.h) y1 = image.h;
                if (x1 <= x0) x1 = x0 + 1;
                if (y1 <= y0) y1 = y0 + 1;
                int width = x1 - x0;
                int height = y1 - y0;
                cJSON *block = cJSON_CreateObject();
                cJSON_AddStringToObject(block, "text", text);
                cJSON_AddNumberToObject(block, "confidence", (double)conf);
                cJSON_AddNumberToObject(block, "x", x0);
                cJSON_AddNumberToObject(block, "y", y0);
                cJSON_AddNumberToObject(block, "width", width);
                cJSON_AddNumberToObject(block, "height", height);
                cJSON_AddNumberToObject(block, "page", index + 1);
                cJSON_AddItemToArray(blocks, block);
                block_count++;
            }
            free(text);
        }
        ocr_free_quads(&quads);
        ocr_free_image(&image);
        processed_pages++;
    }
    ocr_engine_destroy(engine);

emit:
    if (err[0]) {
        add_failure(failures, err);
        failure_count++;
        if (failure_count == 1 && block_count == 0) exit_code = 1;
    }
    cJSON_AddStringToObject(out, "status", status_name(failure_count, processed_pages, block_count));
    cJSON_AddNumberToObject(out, "elapsedMs", now_ms() - started);
    if (root) cJSON_Delete(root);
    free(task_text);
    print_json(out);
    cJSON_Delete(out);
    (void)rec_text;
    return exit_code;
}

int main(int argc, char **argv) {
    const char *workdir = NULL;
    const char *task_path = NULL;
    const char *model_arg = NULL;
    const char *det_arg = NULL;
    const char *dict_arg = NULL;
    int check = 0;
    int stop = 0;

    for (int i = 1; i < argc; ++i) {
        const char *arg = argv[i];
        if (strcmp(arg, "--check") == 0) {
            check = 1;
        } else if (strcmp(arg, "--stop") == 0) {
            stop = 1;
        } else if (strcmp(arg, "--task") == 0 && i + 1 < argc) {
            task_path = argv[++i];
        } else if (strcmp(arg, "--workdir") == 0 && i + 1 < argc) {
            workdir = argv[++i];
        } else if (strcmp(arg, "--model") == 0 && i + 1 < argc) {
            model_arg = argv[++i];
        } else if (strcmp(arg, "--det") == 0 && i + 1 < argc) {
            det_arg = argv[++i];
        } else if (strcmp(arg, "--dict") == 0 && i + 1 < argc) {
            dict_arg = argv[++i];
        } else if (strcmp(arg, "-h") == 0 || strcmp(arg, "--help") == 0) {
            puts("用法：ocr-runtime --check --workdir DIR [--model REC] [--dict DICT]");
            puts("      ocr-runtime --task TASK.json --workdir DIR");
            puts("      ocr-runtime --stop");
            return 0;
        }
    }
    if (stop) return 0;
    if (check) {
        if (!workdir) {
            puts("{\"status\":\"Failed\",\"failures\":[\"缺少 --workdir\"]}");
            return 1;
        }
        return run_check(workdir, model_arg, det_arg, dict_arg);
    }
    if (task_path) {
        if (!workdir) {
            puts("{\"status\":\"Failed\",\"failures\":[\"缺少 --workdir\"]}");
            return 1;
        }
        return run_task(workdir, task_path);
    }
    puts("{\"status\":\"Failed\",\"failures\":[\"缺少 --check 或 --task 参数\"]}");
    return 1;
}
