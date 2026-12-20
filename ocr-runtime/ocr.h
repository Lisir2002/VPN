#ifndef RIOLU_OCR_H
#define RIOLU_OCR_H

#include <stddef.h>

#ifdef __cplusplus
extern "C" {
#endif

/* 解码后的 RGB 图像，像素按 RGB 顺序每像素 3 字节 */
typedef struct {
    int w;
    int h;
    unsigned char *rgb;
} OcrImage;

int ocr_decode_image(const char *path, OcrImage *out, char *err, size_t errlen);
void ocr_free_image(OcrImage *img);

/* 文本框：四个角按左上、右上、右下、左下（顺时针）排列，坐标为原图像素 */
typedef struct {
    float x[4];
    float y[4];
    float score;
} OcrQuad;

typedef struct {
    OcrQuad *items;
    int count;
    int cap;
} OcrQuadList;

typedef struct {
    char *text;
    float confidence;
    int x;
    int y;
    int w;
    int h;
    int page;
} OcrBlock;

typedef struct {
    OcrBlock *items;
    int count;
    int cap;
} OcrBlockList;

typedef struct OcrEngine OcrEngine;

/* 加载检测/识别模型与字典，threads 约束 ONNX Runtime 推理线程数 */
OcrEngine *ocr_engine_create(
    const char *det_model,
    const char *rec_model,
    const char *dict_path,
    int threads,
    char *err,
    size_t errlen);
void ocr_engine_destroy(OcrEngine *engine);

/* 检测文本行并按阅读顺序返回（从上到下、同行从左到右） */
int ocr_detect(OcrEngine *engine, const OcrImage *img, OcrQuadList *out, char *err, size_t errlen);
void ocr_free_quads(OcrQuadList *list);

/* 对单个文本框透视裁剪并识别；text 由调用方释放 */
int ocr_recognize(
    OcrEngine *engine,
    const OcrImage *img,
    const OcrQuad *quad,
    char **text_out,
    float *conf_out,
    char *err,
    size_t errlen);

void ocr_free_blocks(OcrBlockList *list);

#ifdef __cplusplus
}
#endif

#endif
