# 附件与图像质量：切片、OCR 选型与分级加载策略

更新日期：2026-12-19

本批针对长截图压缩后文字低于可读阈值、附件丢失、退化为引用后 `attachment_list` 查不到三类现象落地。调研结论与来源如下，实现以本文档为准；未就绪能力明确报错，不用占位文本或规则猜测伪造结果。

## 一、长图切片（tiling）

### 1.1 外部实践

- 长截图先按宽度归一化（≤1200px），再按块高切分并保留纵向重叠；重叠区作为重复证据，按准备画布坐标去重。每个切片同时记录准备空间与原图空间矩形，便于把测量结果映射回原图。来源：Secret MCP 截图证据规范（arXiv:2608.24944），https://arxiv.org/html/2608.24944v1
- 截图工具按视觉模型可读高度切分，默认 50px 重叠，单图最多 8 片，避免边界切断对象。来源：viewcap（npm），https://www.npmjs.com/package/@icjia/viewcap
- 高分辨率通用做法是“全局低分辨率概览 + 局部高分辨率切片”：概览层建立整体结构，切片层读细节；纯非重叠切片会切断跨边界对象与上下文。来源：LLaVA-HR/InternVL 综述，https://mbrenndoerfer.com/writing/vision-encoders-vlms-siglip-resolution-architecture

### 1.2 本批策略

- **原图坐标系（rc83 起唯一契约）**：所有工具、记录、图注与回执统一使用 EXIF 方向校正后的源图像素坐标。`attachment_inspect` 给出原图尺寸、长宽比与推荐切分参数；`image_slice` 的 `region`、切片记录与 `MediaMapping` 均按源图坐标解释，换回输出坐标的公式 `source_x = x / scale + sourceX, source_y = y / scale + sourceY` 会随切片回执与多模态图注一并给出。
- **长图初始上下文改为可读首屏预览**：长宽比 ≥5 的长截图不再把整图压成 26×768 细条；概览层改为 `MediaTier.COVER` 的顶部可读首屏（1080×32360 场景输出 1080×1536，`mapping.partial=true`），图注明确标注“部分预览，不是完整原图”并指引 `image_slice` 分页续取或先 `attachment_inspect`。普通图片仍输出 768 长边概览。
- **长图按源图宽度规划分页**：目标长边 1536 统一两轴缩放；`block_height` 留空时自动取 `SlicePlan.recommendedBlockHeight`（默认 1536），支持 `block_height`、`overlap`、`cursor`、`limit` 分页，回执给出 `total_blocks`、`next_cursor` 与剩余块数，单图上限 128 块；切片 id 带 `planTag`（切分参数 SHA-256 前 6 位），不同参数不会互相覆盖，同参数命中缓存复用。
- **切片台账与上下文清单（rc84）**：`image_slice` 每次返回附切片台账（按 `planTag` 汇总的累计已返回块区间、尚未返回块区间）与“本次请求实际附带图像”的块区间；`attachment_inspect` 展示各切分计划的已返回/未返回台账。rc85 起取消单轮图片张数限制，所有能编码的历史与工具结果图像都随请求发送；若上下文压缩或外部截断导致旧图像滑出，工具仍区分“工具已返回记录”与“当前请求可见/已读”，请求构建时生成切片上下文清单（当前可见、已滑出、尚未返回），按缺口用 `cursor=起始块序号-1` 重取。所有块数、区间与尺寸均按当前原图与切分参数动态计算，不写死分辨率。默认不承诺按文字行边界精确切分（可靠行边界检测依赖 OCR 检测框，引擎未就绪时以重叠 + 保守块高兜底，并在输出中说明限制）。
- **严格 ROI 校验与可读性自检**：`region {x, y, w, h}` 负坐标、零宽高或越界直接报错并返回原图尺寸与合法范围，不再静默裁剪到边界（`clampRegion` 仅保留兼容单测）；源图按区域解码，仅 ≤12,000,000 像素的小图允许整图解码回退，长图必须 `BitmapRegionDecoder` 解码。编码后按 `ImageEncodingPolicy.readabilityCheck` 校验：输出宽高比偏差 >0.03、宽度 <400，或源宽 ≥400 时 scale <0.5 直接失败并说明原因，源宽 <400 仅提示，避免“成功返回一张读不了的图”。
- 限制：单图最大切片数（128）、单切片尺寸、切片总字节数；超限拒绝并说明。
- 切片产物留在应用私有附件缓存目录，不写公共 Download；记录保留原图、源附件 id、源图坐标与区域宽高、原图尺寸、MIME、切片序号与重叠信息，并新增 `outputWidth/outputHeight/scale/planTag/totalBlocks`（旧记录缺省字段时退回源区域尺寸）。
- 切片图像必须真正进入多模态上下文，不只返回路径文本：`image_slice` 以切片层（长边 1536）编码，把切片放进 `ToolOutcome.media`，经 Code Mode 沙箱汇总到 `AiToolResult.media`，再由四种协议构建器附到下一次请求（rc85 起不限制单轮图片张数，默认返回全部剩余切片/帧，也可用 `limit` 分段）。
- **视频元数据、抽帧与软字幕（rc85）**：纯 JDK `VideoProbe` 解析 MP4/MOV 与 MKV/WebM 元数据与文本软字幕，失败时用 Android 媒体探测兜底并标注来源；`video_frames` 按固定间隔均匀抽帧为 JPEG 并复用工具图片多模态通道，返回帧台账（单位为帧数）与内容通道/内容可读性；`attachment_inspect`/`attachment_extract` 输出真实元数据与 `subtitle_text` 产物；未解析、无字幕、图形字幕与 ASR 未就绪均明确说明，不编造字段或转写。
- OCR 是可选文字通道，不是读图前置条件；图片与切片已直接作为多模态图像发送时，提示词与工具输出不得把模型导向容器内寻找 OCR。

## 二、端侧轻量 OCR 选型

### 2.1 候选对比

| 方案 | 离线能力 | 包体积（公开数据） | 中文/代码/日志 | 许可证 | 维护状态 |
| --- | --- | --- | --- | --- | --- |
| PP-OCRv6 small/tiny（ONNX Runtime） | 完全离线，模型随包或按需下发 | v5 mobile 检测+识别约 20MB 量级；v6 small 识别 ONNX ExactMatch 0.8419 / CharMatch 0.9515，tiny 0.6968 / 0.8897；ONNX Runtime arm64 原生库完整包约 12.2MB、mobile 裁剪包约 3.2MB | 中文截图/文档友好；代码与表格依赖检测框 | 模型 Apache-2.0（PaddleOCR 衍生）；ONNX Runtime MIT | RapidOCR 2026-06/10 已集成 v6 det/rec |
| Google ML Kit 文字识别 | 非捆绑包需 Google Play 动态下载；捆绑包静态链接 | 非捆绑约 260KB/架构；捆绑中文约 4MB/架构 | 拉丁字母实时较好，中文等其他脚本较慢 | 见 Google ML Kit 条款 | 随 Google 服务更新 |
| Tesseract | 离线 | 依赖 native 库与语言包 | 中文截图、代码、表格偏弱，仅作对照不入选 | Apache-2.0 | 维护放缓 |

来源：

- RapidOCR 模型许可证与归因：https://rapidai.github.io/RapidOCRDocs/main/en/model_licenses/
- PP-OCRv6 det 集成记录（精度/耗时）：https://rapidai.github.io/RapidOCRDocs/latest/en/blog/2026/06/17/rapidocr-%E9%9B%86%E6%88%90-pp-ocrv6-det-%E6%A8%A1%E5%9E%8B%E8%AE%B0%E5%BD%95/
- PP-OCRv6 rec 集成记录：https://rapidai.github.io/RapidOCRDocs/latest/en/blog/2026/06/18/rapidocr-%E9%9B%86%E6%88%90-pp-ocrv6-rec-%E6%A8%A1%E5%9E%8B%E8%AE%B0%E5%BD%95/
- PaddleOCR 识别模型规格（体积/准确率）：http://www.paddleocr.ai/v3.1.0/en/version3.x/module_usage/text_recognition.html
- ONNX Runtime Android 安装与包体积：https://onnxruntime.ai/docs/install/ ；移动端裁剪包体积：https://fs-eire.github.io/onnxruntime/docs/tutorials/mobile/
- ML Kit Android 捆绑/非捆绑体积与语言：https://developers.google.cn/ml-kit/vision/text-recognition/v2/android

### 2.2 本批落地边界

- OCR 运行时与模型已落地（rc86）：`linux/ocr` + 可选组件 `ocr-v1.0.0`，模型版本 PP-OCRv6-small（PaddlePaddle 官方 ONNX），后端 ONNX Runtime 1.30.0（Alpine musl aarch64），产物 SHA-256 为 `9dc4430540ed89d660aa851b45f423bc1f82ee8b20b4b2eb3986ba7eb3142d57`，安装到 `/var/lib/riolu/ocr`。
- OCR adapter 与产物 schema：纯文本、语言、块/行坐标、置信度、来源页号、OCR 状态与失败原因；产物作为省 token 文本通道。
- 引擎/模型包未安装或未就绪时，`attachment_extract` 明确返回“OCR 运行时未就绪”与安装入口，不生成占位文本、不做规则猜测、不把图片描述伪装成识别结果；低置信度或失败区域退回原图/切片。
- 真机准确率、峰值内存与耗时基准尚未测量，不写跑分；扫描 PDF 页面渲染后送入 OCR 尚未接入。

## 三、分级加载：概览 → 按需原图/切片

### 3.1 外部经验

- 单图视觉 token 预算通常 1500–2000；文档 Q&A 按页/切片串行传入，不塞一张巨型图；4K 截图先降到 2K 以内，OCR 关键内容再局部放大。来源：VLM 分辨率与 token 策略综述，https://linhtruong.com/research/Vision-Language_Model(VLM).html
- 两阶段配方：低分辨率概览用于规划与定位，高分辨率裁剪用于读按钮/数字/文字；概览层丢失的细节由切片或原图按需补回。来源：同上，https://linhtruong.com/research/Vision-Language_Model(VLM).html

### 3.2 本批策略

- 预算分四层：长图首屏预览（`COVER`，部分预览）、概览图（低分辨率缩略图 + 元信息 + OCR/文本摘要）、原图、切片；初始上下文优先概览/首屏层，细读时由模型或用户请求原图、ROI、分页切片。
- 不把 3.5–4.3MB 原图默认全量注入；历史长图不因概览策略变成完全不可读，降级备注必须说明还能用 `image_slice`、`attachment_extract`、`attachment_read` 取局部。
- 数据模型预留跨会话附件库/RAG 扩展位，本批不做跨会话检索；历史 default 目录附件不自动迁移，列表标注“历史引用/记录缺失”，提示重新选择。
