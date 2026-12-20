# OCR 基准样本与脚本规范

更新日期：2026-12-20

本规范描述在真机或 CI arm64 环境执行 OCR 对比基准时的样本目录、指标与脚本入口。当前已完成真实运行时与模型打包（PP-OCRv6 small + ONNX Runtime 1.30.0，产物版本 1.0.0），并在 x86_64 原生与 arm64 qemu 上用合成样例验证识别链路；尚未跑真机/CI 基准样本，不记录跑分，下列指标需在真机/CI 实测后回填。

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

- 构建 OCR 运行时：`scripts/ocr/build-ocr-runtime.sh --version <x.y.z> --out dist/ocr --models-dir <模型目录> --sysroot <Alpine aarch64 sysroot> --ndk <Android NDK> [--update-assets]`；模型目录需要 `ch_PP-OCRv6_det_small.onnx`（SHA-256 `d73e0058b7a8086bbd57f3d10b8bcd4ff95363f67e06e2762b5e814fe9c9410e`）、`ch_PP-OCRv6_rec_small.onnx`（`5435fd747c9e0efe15a96d0b378d5bd157e9492ed8fd80edf08f30d02fa24634`）与 `ppocr_keys_v1.txt`（`b5f2bfe2bdd9448429e3e82b51c789775d9b42f2403d082b00662eb77e401c5d`），脚本会强制校验。源码在 `ocr-runtime/`。
- 冒烟校验：`scripts/ocr/smoke-ocr.sh --runtime <runtime-dir> --samples samples/ocr`（需能执行 arm64 二进制，例如真机或 qemu）。
- 基准脚本在真机/CI 环境补充：遍历样本目录，调用受控任务文件，输出 JSON 汇总上述指标。

## 五、结果回填要求

- 实测后把各方案准确率、内存、耗时与体积写入设计文档对比表；未实测项标注“未实测”，不填充估计值。
- 模型、字典与产物 SHA-256 已回填 `app/src/main/assets/ocr/ocr-manifest.json` 与 `assets/linux-modules.json`；替换产物时重新执行构建脚本并加 `--update-assets`。
- 若 small 与 tiny 在目标场景差距不显著，按体积与内存选择；若代码/表格场景 small 明显更优，保留 small 为首选。
