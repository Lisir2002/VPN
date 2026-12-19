# 多模态、文本归一化与模块化 OCR 设计说明

更新日期：2026-12-19

## 一、范围与边界

本批在既有会话附件链路之上落地：

1. 多模态协议适配与图片预算：OpenAI Chat Completions、OpenAI Responses、Anthropic、Gemini 四类请求的图片内容块；历史图片保留与退化。
2. 文本/代码归一化：编码探测、二进制识别、语言标注、表格结构、分段截断与按需行段读取。
3. 模块外壳：`ModuleManager` 与 `PgsqlModule` 统一生命周期、目录、健康检查、备份回滚与升级边界；物理数据不搬迁。
4. OCR 独立模块骨架：受控任务契约、错误分类、资源限制、独立 sysroot 清单与构建/冒烟脚本。

附件仅当前会话使用，不做跨会话文件库或 RAG；存储布局与工具接口为未来索引扩展预留，但不在本批提前实现 RAG。

## 二、多模态协议与调研来源

### 2.1 各协议内容块形态

| 协议 | 文本块 | 图片块 | 来源 |
| --- | --- | --- | --- |
| OpenAI Chat Completions | `{"type":"text","text":...}` | `{"type":"image_url","image_url":{"url":"data:image/jpeg;base64,…","detail":"auto"}}` | OpenAI Images and vision；openapi.yaml |
| OpenAI Responses | `{"type":"input_text","text":...}` | `{"type":"input_image","image_url":"data:…"}` | openapi.yaml |
| Anthropic | `{"type":"text","text":...}` | `{"type":"image","source":{"type":"base64","media_type":...,"data":...}}`；仅接受 jpeg/png/gif/webp | Anthropic Messages Reference；Vision |
| Gemini | `{"text":...}` | `{"inlineData":{"mimeType":...,"data":...}}` | Gemini 图片理解 |

调研来源 URL：

- OpenAI Images and vision：http://www.shturl.cc/37487979fe3cd8987182682718bff7df
- OpenAI openapi.yaml（image_url / input_image 结构）：http://raw.githubusercontent.com/openai/openai-openapi/f990f1d36ccea1e0da552db05469a58e51f592ee/openapi.yaml
- Anthropic Messages Reference：https://docs.anthropic.com/claude/reference/messages_post
- Anthropic Vision：https://docs.anthropic.com/en/docs/vision
- Gemini 图片理解：https://ai.google.dev/gemini-api/docs/vision?hl=zh-cn&lang=go

### 2.2 错误分类原则

不按模型名限制能力，默认所有模型都尝试原生图片多模态；只有错误能明确判定为“供应商/模型缺少图片/多模态能力”时才降级。

- 401/403 → 鉴权失败；429 → 限流；5xx → 服务异常；网络/超时/解析失败 → 网络错误；其余无法归类的 4xx → 未知。这些一律不得误判为图片不支持。
- 判为能力缺失（UnsupportedMedia）需同时满足：错误码属于 400/404/415/422；错误体同时命中媒体词（image/vision/visual/media/multimodal/picture/photo 或对应中文）与“无能力”表述（not support/unsupported/cannot process/does not accept/vision not enabled 或 不支持图片/无法处理图片/未开通视觉等）。
- 合规性拒绝优先排除：尺寸超限、格式或 MIME 非法、分辨率/画幅超限、额度计费、内容审核与安全拦截，即使包含图片词也归为 InvalidRequest，不弹出 OCR 降级审批。

各协议错误体结构与状态码来源：
- OpenAI：`{"error":{"message","type","code"}}`，400 BadRequest / 404 NotFound / 422 UnprocessableEntity，https://platform.openai.com/docs/guides/error-codes
- Anthropic：`{"type":"error","error":{"type":"invalid_request_error","message"}}`，400 invalid_request_error / 404 not_found_error / 413 request_too_large，https://docs.anthropic.com/claude/reference/errors
- Gemini：`{"error":{"code","message","status"}}`，400 INVALID_ARGUMENT，https://ai.google.dev/gemini-api/docs/generate-content/api-errors

三家官方规范均未为“模型缺少视觉能力”预留专用错误码或类型，能力判断结合错误消息措辞；分类纯函数在 `core/agent/multimodal/MultimodalError.kt`，单测覆盖尺寸/格式/审核合规拒绝与三协议能力缺失形态。

### 2.3 图片预算与历史退化

纯函数 `ImageBudget.plan`：

- 单轮最多 8 张图片；最近 2 个用户轮保留原图，更早用户轮退化为附件引用占位说明。
- 编码结果不写入消息存储；发请求时按附件 id 从会话 inbox 现读并编码。消息库只持久化附件引用。
- 工具调用轮与历史压缩路径不丢当前用户图片；历史图片在退化占位中保留附件编号，可经 `attachment_inspect` / `attachment_read` 读取。工具结果图片占满单轮预算时，原图概览让位给同一附件的切片，切片图像仍保留来源信息。
- 工具结果图片预算 `ToolMediaBudget.plan` 与请求级 `planTurnImages`：工具切片和历史附件共用单轮 8 张上限，按最新工具结果优先保留；被挤出的图片在对应工具结果文本里说明省略张数。
- `image_slice` 返回的切片图像进入 `ToolOutcome.media` → Code Mode `CodeExecutionResult.media` → `AiToolResult.media`；协议适配：OpenAI Chat / Responses 在工具结果之后追加带 `image_url` / `input_image` 的用户消息，Anthropic 写入 `tool_result` 图文内容数组，Gemini 把 `inlineData` 追加到同一 user 轮的全部 `functionResponse` 之后。
- rc83 坐标与预览策略：长图历史附件改为 `MediaTier.COVER` 首屏部分预览（1080×1536，`MediaMapping.partial=true`），`historyText` 在图注里明确“长图首屏预览说明（部分预览，不是完整原图）”并指引 `image_slice` 分页续取；工具图片图注 `toolMediaCaption` 附上源图坐标、输出尺寸、scale、原图尺寸与换算公式。
- rc84 切片可观测性：`EncodedMedia` 携带切片来源/块号/总块数/计划标识；请求构建时按实际预算生成“切片上下文清单”，标明当前请求可见块、已返回但已滑出上下文的块与尚未返回块，被省略的工具结果文本列出缺失块区间并给出 `cursor=首块序号-1` 重取指引；`image_slice` 回执与 `attachment_inspect` 展示按 `planTag` 汇总的切片台账（已返回/尚未返回区间），块数与区间均按当前图片尺寸动态计算。切片分页参数 `cursor/limit/block_height/overlap` 与 `SliceRecord` 的 `outputWidth/outputHeight/scale/planTag/totalBlocks` 字段在请求构建与存储层均有单测覆盖。

### 2.4 图片解码实现位置

Android 侧解码、EXIF 方向校正、缩放与转码在 `AndroidImageEncoder.kt`（依赖 Android 图形框架）；长图按源图坐标使用 `BitmapRegionDecoder.decodeRegion` 区域解码（仅 ≤12,000,000 像素小图允许整图解码回退），编码后做可读性自检；预算、退化、协议块与错误分类为 JVM 纯函数，可本地单测。真实图片解码、压缩体积与 EXIF 行为需 CI 编译与真机验证，本环境未跑真机样本。图片切片工具结果注入链路由 `ToolMediaBudget` 与四协议构建器单测覆盖，真实供应商 API 对工具结果图片块的接受度仍需真机验证。

## 三、文本/代码归一化

### 3.1 选型

编码探测采用自实现保守方案，未引入 juniversalchardet：

- 先识别 BOM（UTF-8、UTF-16LE/BE）；再按严格 UTF-8 校验解码；校验失败回退 GBK。
- 二进制识别：出现 NUL 字节，或不可打印控制字符占比超过 30%，直接标记为不可读文本，不强行解码成乱码正文。
- 语言标注按扩展名映射（Kotlin/Java/Python/JS/TS/C/C++/Shell/SQL/Go/Rust/Lua/CSS/HTML/XML/JSON/YAML/Markdown/CSV/TSV）。
- 表格结构：CSV/TSV 按扩展名或行内最常见分隔符判定，记录表头、列数、行数与异常行列数。
- 分段：默认 800 行上限截断；`attachment_read` 工具按行段读取，越界范围裁剪。

理由：自实现方案无额外依赖、可在 JVM 单测覆盖 BOM/UTF-8/GBK/二进制/表格分支；juniversalchardet 作为后续可替换选项，当前中文常见编码（UTF-8/GBK）已能覆盖。若后续遇到更多乱码编码族，再评估接入 chardet 并补充样本回归。

### 3.2 产物与工具

- 归一化副本写在附件缓存 sidecar（`<attachmentId>-text.txt`），不写入工作区。
- 既有 `attachment_extract` 生成文本副本并标注语言；新增 `attachment_read` 职责单一的行段读取工具（`start_line` / `end_line`），不做万能 action。
- 工具清单、CodeMode 分组与关键词、提示词说明同步更新。

## 四、模块外壳与隔离边界

### 4.1 结构

- `ModuleManifest`：模块 id、版本、显示名、数据目录、日志目录、socket、资源限制、说明。
- `ModuleLifecycle`：启停命令、健康检查、备份/回滚命令、升级钩子。
- `ModuleManager`：注册表、状态汇总、隔离说明。
- `PgsqlModule`：沿用现有 `ContainerProvision` 事实源——数据目录 `/var/lib/riolu/pgdata`、socket 目录 `/tmp`、端口 54329、库名 `riolu_memory`、用户 `postgres`；复用既有初始化、共享内存 shim、schema 迁移与备份逻辑。

### 4.2 数据不搬迁

本阶段不迁移 PGDATA：旧用户升级不触发新的 initdb，不改变现有数据目录。模块外壳只改管理边界，命令拼装、健康检查与清单解析均有单测覆盖。

### 4.3 隔离边界说明（必须如实告知用户）

proot 不是强安全沙箱。模块隔离目标是生命周期、依赖、数据边界与故障域，而不是虚拟机级安全边界；不可信代码仍需在宿主侧做权限与审批管控。模块间除宿主适配器和显式声明的 Unix socket 外，不得直接访问对方数据目录或内部二进制。

## 五、OCR 独立模块

### 5.1 选型对比（未在本环境跑 arm64 真机样本，不编造跑分）

| 方案 | 优势 | 劣势 | 结论 |
| --- | --- | --- | --- |
| PP-OCRv6 small（ONNX Runtime） | 中文识别效果优先，检测模型约 9.6MB，识别 CharMatch 较高 | 体积大于 tiny | 首选适配位 |
| PP-OCRv6 tiny（ONNX Runtime） | 检测模型约 1.9MB，体积小 | 识别 ExactMatch 明显低于 small | 备选 |
| RapidOCR / ONNX Runtime | 可移植 CPU 后端，封装 Paddle 模型 | 作为运行时后端选项 | 与 ONNX Runtime 后端一并预留 |
| Tesseract | 通用 OCR 历史久 | 中文截图、代码、表格偏弱 | 仅作对照，不入选 |

调研来源：

- RapidOCR 集成 PP-OCRv6 Rec：https://rapidai.github.io/RapidOCRDocs/latest/blog/2026/06/18/rapidocr-%E9%9B%86%E6%88%90-pp-ocrv6-rec-%E6%A8%A1%E5%9E%8B%E8%AE%B0%E5%BD%95/
- RapidOCR 集成 PP-OCRv6 Det：https://rapidai.github.io/RapidOCRDocs/latest/en/blog/2026/06/17/rapidocr-%E9%9B%86%E6%88%90-pp-ocrv6-det-%E6%A8%A1%E5%9E%8B%E8%AE%B0%E5%BD%95/
- PaddleOCR 检测模型尺寸/Hmean：https://www.paddleocr.ai/main/en/version3.x/module_usage/text_detection.html
- PP-OCRv6 论文：https://arxiv.org/pdf/2606.13108v1.pdf

### 5.2 运行时契约

- 输入：任务目录、图片或渲染页；参数走 argv 数组或受控任务文件，禁止拼接 shell 字符串。
- 输出 JSON：全文、行块（文本、置信度、坐标、页码）、引擎/模型版本、耗时、失败项。
- 错误分类：引擎缺失、文件损坏、文档加密、无文本层、页数超限、已取消、未知。
- 限制：线程/内存上限、超时、临时目录隔离与清理、并发上限、取消信号。
- 扫描 PDF 先由 PDF 能力渲染页面图片，再送入 OCR。

### 5.3 打包与校验

- 独立 sysroot 目录 `/var/lib/riolu/ocr`，模型、字典、ONNX Runtime 库与可执行文件不进 rootfs 的 Alpine/musl 包链，不污染 PostgreSQL 依赖闭包。
- 固定 arm64 产物版本、模型版本、字典、SHA-256、许可证与第三方声明（NOTICE）。当前模型/字典 SHA-256 标记 `pending-build`，真实 CI 构建后回填；未回填时健康检查为未就绪，不伪造识别结果。
- 构建脚本 `scripts/ocr/build-ocr-runtime.sh`，冒烟脚本 `scripts/ocr/smoke-ocr.sh`；本环境仅做 `bash -n` 结构校验与 JVM 单测，未做 arm64 镜像/真机验证。

### 5.4 基准脚本与样本规范

见 `docs/ocr-benchmark.md`：样本目录规范、对比指标（中文截图、代码、票据、简单表格、扫描页的准确率、内存、耗时、arm64 体积）与可在真机/CI 执行的基准脚本入口。

## 六、授权与审计存储

- 降级授权按供应商维度持久化，存储在应用私有偏好 `riolu_media_consent`（键 `consent:<supplierId>`）；审计记录存同一份偏好的 `audit` 数组，上限 200 条。
- 审计字段：供应商、模型、协议、错误码、错误分类、附件 id 列表、附件 SHA-256 列表、用户决定、时间戳。
- 禁止记录图片正文、base64、密钥、Authorization 头。
- 授权可清除：清除全部供应商 `consent:` 键；审计元信息保留以便排查。用户选择为「本次允许 / 当前供应商始终允许 / 拒绝」；拒绝后保留附件并标记未识别。OCR 未就绪时明确提示“OCR 模块未安装/未就绪”。

## 七、新增/修改工具与入口

| 工具 | 职责 | 状态 |
| --- | --- | --- |
| `attachment_list` | 列出会话附件与产物 | 既有，接入新归一化产物 |
| `attachment_inspect` | 查看元信息与能力说明 | 既有 |
| `attachment_extract` | 生成文本/文档/清单产物 | 既有，文本副本改走归一化 |
| `attachment_read` | 按行段读取文本/代码副本 | 新增 |
| `attachment_import` | 复制到工作区，需审批 | 既有 |

UI 侧：图片发送、压缩/降级审批弹窗、OCR 进度/失败/重试展示对齐现有 Compose 风格；本批以链路与工具契约为主，弹窗交互待真机联调。

## 八、已知限制与真机验证清单

未在本环境完成：

- 真实图片解码、EXIF 方向校正、压缩体积与多轮历史图片往返的真机/CI 验证。
- OCR 引擎二进制、模型/字典产物与 SHA-256 回填；arm64 镜像构建与准确率/内存/耗时基准。
- 降级审批弹窗与 OCR 进度/重试的界面联调。

真机验证建议：

1. 发送单张/多张图片，确认模型可见图片、历史第二轮图片仍在、更早轮退化为引用占位。
2. 构造损坏图片、加密 PDF、超页数文档，确认错误分类与提示正确，附件保留不丢失。
3. 接入真实 OCR 运行时后，跑 `scripts/ocr/smoke-ocr.sh` 与基准脚本，回填 SHA-256 与实测数据。
4. 验证供应商维度降级授权的持久化、清除与审计字段不含内容/密钥。
