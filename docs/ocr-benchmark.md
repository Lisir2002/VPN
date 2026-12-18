# OCR 基准样本与脚本规范

更新日期：2026-12-18

本规范描述在真机或 CI arm64 环境执行 OCR 对比基准时的样本目录、指标与脚本入口。本环境未跑真实样本，不记录跑分；下列指标需在真机/CI 实测后回填。

## 一、样本目录

样本根目录约定为 `samples/ocr/`，按场景分子目录：

```
samples/ocr/
  chinese-shot/      # 中文截图、聊天/文章片段
  code/              # 代码片段截图，含缩进与符号
  receipt/           # 票据、小票
  table/             # 简单表格
  scanned-page/      # 扫描页、文档照片
```

每张样本配套同名 `.json` 标注文件，记录：

- `text`：期望识别的基准文本（按行）
- `type`：chinese-shot / code / receipt / table / scanned-page
- `note`：排版、模糊、倾斜等备注

样本只放允许分发的测试图；不含用户隐私或受版权图片。

## 二、对比方案

- PP-OCRv6 small（首选，ONNX Runtime CPU）
- PP-OCRv6 tiny（备选，ONNX Runtime CPU）
- Tesseract（仅对照，不入选）

## 三、指标

每个场景记录：

| 指标 | 说明 |
| --- | --- |
| 字符准确率 | 识别文本与基准文本的字符级匹配率 |
| 行块检出 | 行块坐标与文本的命中情况 |
| 平均耗时 | 单页识别耗时（ms），含预处理 |
| 峰值内存 | 识别过程 RSS 峰值（MB） |
| 模型体积 | 检测/识别模型与字典打包体积（arm64） |
| 失败分类 | 损坏、加密、无文本层、超页数等场景的归类是否正确 |

## 四、脚本入口

- 构建 OCR 运行时：`scripts/ocr/build-ocr-runtime.sh --version <x.y.z> --out dist/ocr`
- 冒烟校验：`scripts/ocr/smoke-ocr.sh --runtime <runtime-dir> --samples samples/ocr`
- 基准脚本在真机/CI 环境补充：遍历样本目录，调用受控任务文件，输出 JSON 汇总上述指标。

## 五、结果回填要求

- 实测后把各方案准确率、内存、耗时与体积写入设计文档对比表；未实测项标注“未实测”，不填充估计值。
- 模型、字典与产物 SHA-256 回填 `app/src/main/assets/ocr/ocr-manifest.json`；未回填前 OCR 健康检查保持未就绪。
- 若 small 与 tiny 在目标场景差距不显著，按体积与内存选择；若代码/表格场景 small 明显更优，保留 small 为首选。
