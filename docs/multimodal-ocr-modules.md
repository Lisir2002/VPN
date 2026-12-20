# 多模态、文本归一化与模块化 OCR 设计说明

更新日期：2026-12-20

## 一、范围与边界

本批在既有会话附件链路之上落地：

1. 多模态协议适配与图片预算：OpenAI Chat Completions、OpenAI Responses、Anthropic、Gemini 四类请求的图片内容块；历史图片与工具图片全部保留（不限制单轮张数）；视频元数据/抽帧/软字幕链路。
2. 文本/代码归一化：编码探测、二进制识别、语言标注、表格结构、分段截断与按需行段读取。
3. 模块外壳：`ModuleManager` 与 `PgsqlModule` 统一生命周期、目录、健康检查、备份回滚与升级边界；物理数据不搬迁。
4. OCR 独立可选组件：真实 ONNX Runtime 运行时与 PP-OCRv6 small 模型/字典、受控任务契约、错误分类、资源限制、可选组件安装与构建/冒烟脚本。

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

- 不限制单轮图片张数，也不按历史轮次裁剪：所有能编码的历史图片与工具结果图片都随请求发送；仅保留单张图片编码前的原始字节上限，编码失败或原件不可编码时写退化说明（保留附件编号）。
- 编码结果不写入消息存储；发请求时按附件 id 从会话 inbox 现读并编码。消息库只持久化附件引用。
- 历史用户轮图片全部保留；仅当某条消息的图片无法编码时退化为附件引用占位说明，仍保留附件编号供 `attachment_inspect` / `attachment_read` 读取。
- 工具结果图片预算 `ToolMediaBudget.plan` 与请求级 `planTurnImages`：保留全部可发送图像，不再按张数省略；请求构建仍生成“切片上下文清单”，标明当前请求可见/已返回但已滑出上下文/尚未返回块，供上下文压缩或外部截断后按台账缺口重取。
- rc85 起取消单轮图片张数限制（`ImageBudget.MAX_IMAGES_PER_TURN` 与 `KEEP_IMAGE_TURNS` 已删除），`image_slice` 与 `video_frames` 默认返回全部剩余切片/帧，也可用 `limit` 分段。
- `image_slice` 返回的切片图像进入 `ToolOutcome.media` → Code Mode `CodeExecutionResult.media` → `AiToolResult.media`；协议适配：OpenAI Chat / Responses 在工具结果之后追加带 `image_url` / `input_image` 的用户消息，Anthropic 写入 `tool_result` 图文内容数组，Gemini 把 `inlineData` 追加到同一 user 轮的全部 `functionResponse` 之后。
- rc83 坐标与预览策略：长图历史附件改为 `MediaTier.COVER` 首屏部分预览（1080×1536，`MediaMapping.partial=true`），`historyText` 在图注里明确“长图首屏预览说明（部分预览，不是完整原图）”并指引 `image_slice` 分页续取；工具图片图注 `toolMediaCaption` 附上源图坐标、输出尺寸、scale、原图尺寸与换算公式。
- rc84 切片可观测性：`EncodedMedia` 携带切片来源/块号/总块数/计划标识；请求构建时按实际预算生成“切片上下文清单”，标明当前请求可见块、已返回但已滑出上下文的块与尚未返回块，若外部截断导致旧图滑出可按缺口用 `cursor=首块序号-1` 重取；`image_slice` 回执与 `attachment_inspect` 展示按 `planTag` 汇总的切片台账（已返回/尚未返回区间），块数与区间均按当前图片尺寸动态计算。切片分页参数 `cursor/limit/block_height/overlap` 与 `SliceRecord` 的 `outputWidth/outputHeight/scale/planTag/totalBlocks` 字段在请求构建与存储层均有单测覆盖。
- rc85 视频附件链路：纯 JDK 的 `VideoProbe` 解析 MP4/MOV（ISO BMFF）与 MKV/WebM（EBML）元数据（时长、分辨率、旋转、帧率、编码、音轨/字幕轨摘要），并按样本提取文本型软字幕（MP4 tx3g/mov_text/wvtt、MKV SRT/ASS/SSA/WebVTT）；应用内解析失败时由 `AndroidVideoSupport` 的 MediaMetadataRetriever/MediaExtractor 兜底并标注来源，仍失败明确返回未解析与原因。`video_frames` 用 `VideoFramePlan` 按固定间隔均匀抽帧（默认 30 秒、间隔 1–600 秒、单计划上限 600 帧、采样时间点严格小于结束时间），`AndroidVideoSupport.extractFrame` 解码并按图片编码策略缩放为 JPEG，经 `ToolOutcome.media` 复用图片多模态通道；返回帧台账（单位为帧数）与内容通道状态（元数据/画面/音频/字幕以及内容可读性 0% 或部分）。`attachment_inspect`/`attachment_extract` 输出视频/音频真实元数据与软字幕文本产物（`subtitle_text`），未解析时明确写未解析；音频转写（ASR）声明依赖未就绪，不生成虚假转写。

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
- rc85 压缩包清单与单文件取件：`ArchiveExtractor` 纯 JDK 实现压缩包清单检查与单文件读取，`attachment_inspect`/`attachment_extract` 输出逐文件清单（目录/文本/二进制/未判定、大小、文本行数、编码；二进制按魔数识别并只回元信息），`document_extract` 增加 `file` 参数按条目分页取件（1 起始，正文副本写对话目录），清单 footer 以条目数计并注明“不是文本行数”，单文件 footer 用该条目文本行数；改名成 .zip 的 Office 包识别为 `office.*` 并自动转交文档解析；越界路径条目拒绝解析，单条 2 MB/总扫描 32 MB 限额。
- rc85 document_extract 正文读取：新增 `document_extract(path | id, file, format, offset, limit)`，复用 `DocumentBodyExtractor` 与 `DocumentExtractView`：OOXML/ODF 按扩展名归 DOCUMENT（历史记录按扩展名兜底，archiveListing 不再覆盖）；pptx 按 `presentation.xml` 的 `sldIdLst` 顺序解析并报告空页，xlsx 按 `workbook.xml` 保留表名与顺序并报告空表，docx 保留 tab/换行，PDF 逐页检测无文本页；输出三段式（`[正文] + --- + 行段：X–Y / 总行数 · truncated（行号从 1 起）+ 源 + 结构 + 正文副本 + 续读`），正文副本写入本对话目录供 `read_file` 续读；失败统一 `错误码 + 检测到的事实 + 建议`（ERR_ENCRYPTED / ERR_TYPE_MISMATCH / ERR_UNSUPPORTED / ERR_CORRUPT / ERR_NO_TEXT_PART，其中空文本部件附检测到的部件列表）。
- rc85 xlsx 表格读取增强：公式单元格与字面量显式区分（有缓存输出计算值；无缓存输出 `=公式` 或 `=[公式无缓存]`；结构行给 `值类型：全部字面量 / 含 N 个公式（M 个已取缓存计算值，K 个无缓存结果）`，`attachment_inspect` 记录 `formulaCells/formulaCached/formulaUncached` 与文档结构）；按单元格列引用对齐空列，单元格内换行/制表符转义避免行列错位；多工作表结构行给各表起始行号；附轻量分析摘要（表头、列类型、空值、去重上限 1000、可识别日期范围、首尾样本；最多 3 表 × 前 10 列）。
- rc85 对话文件目录与文件去留询问：工作区内新增隐藏目录 `/root/.riolu/chats/<会话id>/`，`attachment_import` 不传 `target` 时默认复制到这里（显式路径仍落项目工作区），`attachment_extract` 的文本/文档正文副本同步写入该目录并返回 `chat_copy` 路径；提示词注入本对话文件目录与规则，收尾时若目录里有用户尚未决定去留的文件，用 `ask_user` 一次性汇总询问（保留在会话目录 / 移到项目工作区 / 删除副本），未回答或取消按保留处理、不自动删除。
- rc85 完备性可当场断言：`attachment_extract` 返回尾部附加完整性标记（统一为 1 起始：`行段：1–137 / 137（行号从 1 起） · truncated: false`，截断时给出副本保留行数与原文总行数）；文档类附件内联正文首页，`attachment_inspect` 把 Office 类型细化为 `office.docx` 等并提示正文用 `document_extract`；`attachment_inspect` 同步展示文本/文档正文完整性行，能力说明按实际 `truncated` 状态条件化显示，未截断时明确写“本次未截断（truncated: false），副本即全文”，不再无条件提示“超长内容已截断”。附件工具缺 `id` 时的错误信息明确提示参数名必须是 `id`。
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

### 5.1 选型对比（未在真机跑基准样本，不编造跑分）

| 方案 | 优势 | 劣势 | 结论 |
| --- | --- | --- | --- |
| PP-OCRv6 small（ONNX Runtime） | 中文识别效果优先；实际产物检测模型 9,880,512 字节、识别模型 21,159,378 字节、字典 18,708 项 | 整包压缩后约 35.5MB | 已落地首选 |
| PP-OCRv6 tiny（ONNX Runtime） | 检测模型约 1.8MB，体积小 | 识别 ExactMatch 明显低于 small | 备选 |
| RapidOCR / ONNX Runtime | 可移植 CPU 后端，封装 Paddle 模型 | 仅作前后处理参考实现 | 已按同一前后处理契约落地 |
| Tesseract | 通用 OCR 历史久 | 中文截图、代码、表格偏弱 | 仅作对照，不入选 |

实际接入参数（与官方模型配置一致）：

- 检测模型：PaddlePaddle 官方 `PP-OCRv6_small_det_onnx/inference.onnx`（SHA-256 `d73e0058…9410e`），BGR 输入、均值 `[0.485,0.456,0.406]`、标准差 `[0.229,0.224,0.225]`，最小边放缩到 736 且长边上限 2048，概率阈值 0.2、框阈值 0.45、unclip 1.4，输出按阅读顺序（从上到下、同行从左到右）。
- 识别模型：PaddlePaddle 官方 `PP-OCRv6_small_rec_onnx/inference.onnx`（SHA-256 `5435fd74…4634`），字典取自官方 `inference.yml` 的 `character_dict`（18,708 项，另加空白符与 CTC blank 共 18,710 类），BGR 透视裁剪后缩放到高 48、`(x/255-0.5)/0.5` 归一化，CTC 贪心解码并输出行块平均置信度。
- 运行时：ONNX Runtime 1.30.0（Alpine 3.25 musl aarch64 构建），携带全部共享库闭包放在组件 `lib/` 目录；模型权重与 ONNX Runtime C API 在 x86_64 原生与 arm64 qemu 环境均完成端到端识别验证。

调研来源：

- RapidOCR 集成 PP-OCRv6 Rec：https://rapidai.github.io/RapidOCRDocs/latest/blog/2026/06/18/rapidocr-%E9%9B%86%E6%88%90-pp-ocrv6-rec-%E6%A8%A1%E5%9E%8B%E8%AE%B0%E5%BD%95/
- RapidOCR 集成 PP-OCRv6 Det：https://rapidai.github.io/RapidOCRDocs/latest/en/blog/2026/06/17/rapidocr-%E9%9B%86%E6%88%90-pp-ocrv6-det-%E6%A8%A1%E5%9E%8B%E8%AE%B0%E5%BD%95/
- PaddleOCR 检测模型尺寸/Hmean：https://www.paddleocr.ai/main/en/version3.x/module_usage/text_detection.html
- PP-OCRv6 论文：https://arxiv.org/pdf/2606.13108v1.pdf

### 5.2 运行时契约与适配链路

- 宿主接口：`OcrHost` 提供 rootfs 是否安装、宿主 rootfs 路径、容器可读的共享临时目录（对应容器 `/tmp`）与容器命令执行；`LinuxEnv` 实现该接口，`AgentToolHost` 通过 `OcrAdapterFactory.create(linux, linux.ocrArtifact())` 取得真实适配器。
- 输入：`LinuxOcrAdapter` 把图片原件复制到共享临时目录 `/tmp/ocr/ocr-<任务id>/input.<扩展名>`，写入受控任务 JSON（`inputs`、`limits`、`tempDir`、`cancelled`），再以 shell 安全转义后的 argv 调用 `/var/lib/riolu/ocr/bin/ocr-runtime --task /tmp/ocr/<任务id>/task.json --workdir /var/lib/riolu/ocr`；任务结束无论成功失败都清理宿主临时目录。禁止把外部输入拼进未转义的 shell 字符串。
- 输出 JSON：引擎与模型版本、语言、耗时、状态（Ready/Partial/Failed）、全文行块（文本、置信度、坐标、页码）与失败项；适配器解析 stdout 中的 JSON 对象，输出非 JSON、退出码非零、超时（退出码 -1）与输出被截断分别给出明确失败或 Partial 状态与原因，不编造识别文本或空块。支持 PNG/JPEG/BMP/GIF/WebP 解码，图片损坏、格式不支持、模型/字典缺失均返回带原因的空结果。
- 模块核验：`OcrRuntimeProbe` 核对 `assets/ocr/ocr-manifest.json` 回填的整包 SHA-256、`/var/lib/riolu/ocr/.riolu-module.json` 安装标记的 id 与 sha256、必需文件（`bin/ocr-runtime`、`lib/ocr-runtime-bin`、检测/识别模型、字典）是否存在可读且运行时是否可执行；`OcrModule.startCommand` 以 `ocr-runtime --check` 形式声明健康探针，真实二进制的 `--check` 会实际加载检测/识别模型与字典并输出 JSON 状态，`OcrModule.probeHealth(rootfsDir)` 复用磁盘核验。
- 错误分类：引擎缺失（模块未安装/产物未发布/校验不一致）、文件损坏、文档加密、无文本层、页数超限、已取消、未知；调用失败时 `attachment_extract` 写入 `ocr.status=Failed`、`ocr.failures` 与安装入口提示，不生成 `ocr_text`/`ocr_blocks` 产物。
- 限制：线程数取 `limits.maxThreads`（运行时限制在 1–8）、页数取 `limits.maxPages`（超出只处理前 N 页并标 Partial）、单任务串行执行（concurrency=1）；超时由宿主按 `timeoutMs` 控制；`maxMemoryMb` 当前作为预算声明并关闭 ONNX Runtime CPU 内存 arena 以降低峰值，未做操作系统级硬限制；临时目录按任务隔离并在结束时清理。默认值见 `OcrLimits.Default`（maxThreads=2、maxMemoryMb=512、timeoutMs=60000、maxPages=20、concurrency=1）。
- 当前仅对图片附件调用 OCR；扫描 PDF 页面渲染后送入 OCR 尚未接入，PDF 正文走 `document_extract` 文本层解析，无文本页按空页报告。

### 5.3 可选组件安装、打包与校验

- 独立安装目录 `/var/lib/riolu/ocr`，模型、字典、ONNX Runtime 库与可执行文件不进 rootfs 的 Alpine/musl 包链，不污染 PostgreSQL 依赖闭包；环境升级时 `RootfsUpgrade.preserveData` 会保留 `/var/lib/riolu`，已安装组件随数据目录保留。
- 可选组件清单 `assets/linux-modules.json` 声明组件 id、显示名、说明、版本、体积、下载源/镜像、SHA-256 与 `requiredFiles`；OCR 产物声明 `assets/ocr/ocr-manifest.json` 与清单 SHA-256 保持一致，产物版本 `1.0.0`、体积 35,545,272 字节、SHA-256 `9dc4430540ed89d660aa851b45f423bc1f82ee8b20b4b2eb3986ba7eb3142d57`，发布在 GitHub Release `ocr-v1.0.0`。未回填 SHA-256 时 `LinuxModuleStore` 仍会标记 `Unavailable`（界面“产物待发布”），不发下载请求、不伪造安装结果。
- 下载与安装：`LinuxModuleStore` 支持多镜像轮换、`.part` 断点续传（Range）、SHA-256 校验（不通过删除重下）、暂存目录解包、核对 `requiredFiles` 后原子替换目标目录并写入 `.riolu-module.json` 标记；取消保留已下载部分为 `Paused`，失败保留原因可重试；卸载只删除该组件安装目录与缓存，不影响环境与 `PGDATA`。安装状态通过 `LinuxEnv.moduleStates`（StateFlow）实时提供给 Linux 环境页，页面逐个展示未安装/下载中/暂停/已安装/失败/产物待发布，支持按需安装、继续、取消、重试与卸载。
- 源码与构建：`ocr-runtime/` 为 C 运行时源码（`main.c` 命令行/受控任务与 JSON、`engine.c` 检测与识别推理、`image.c` 图片解码，第三方 `stb_image.h` 与 `cJSON`），`scripts/ocr/collect-libs.py` 按 DT_NEEDED 收集依赖库。`scripts/ocr/build-ocr-runtime.sh` 使用 Android NDK clang 与 Alpine aarch64 sysroot 交叉编译，校验模型/字典 SHA-256，生成运行时目录并打包为 `riolu-ocr-<版本>-aarch64.tar.gz`（含 `bin/ocr-runtime` 入口脚本、`lib/ocr-runtime-bin` 与全部共享库、`models/`、`dict/`、`module.json`、`third-party-versions.env`），计算归档 SHA-256 与体积并写入 `ocr-manifest.json`；加 `--update-assets` 可同时回填 `assets/ocr/ocr-manifest.json` 与 `assets/linux-modules.json`（并补齐 `requiredFiles` 中的 `lib/ocr-runtime-bin`），也可用 `--runtime-dir` 对已构建目录直接打包。
- 冒烟脚本 `scripts/ocr/smoke-ocr.sh` 以 `--task` 契约执行一次受控任务并校验输出 JSON 字段；可在能执行 arm64 二进制的环境直接运行。本环境已验证：x86_64 原生二进制对合成中文/英文/代码/按钮样例、倾斜 4°、JPEG/WebP、空白页、损坏文件与 1080×1920 长截图（27 行）输出正确 JSON 结果；arm64 组件包在 qemu 10 下用真实模型完成 `--check` 自检与 800×600 图片两行中英文识别（文本与坐标正确，纯软件模拟耗时约 2 分钟，不代表真机耗时），并校验共享库闭包无缺失。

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
| `attachment_inspect` | 查看元信息与能力说明，压缩包附逐文件清单与条目完整性 | 既有 |
| `attachment_extract` | 生成文本/文档/压缩包清单产物，文档类内联正文首页 | 既有，文本副本改走归一化 |
| `attachment_read` | 按行段读取文本/代码副本（0 起始） | 新增 |
| `document_extract` | 按路径或附件编号分页读取文档正文；压缩包清单先行并用 `file` 单文件分页取件（1 起始，含结构报告与三段式错误） | rc85 新增 |
| `attachment_import` | 复制到工作区，需审批 | 既有 |

UI 侧：图片发送、压缩/降级审批弹窗、OCR 进度/失败/重试展示对齐现有 Compose 风格；本批以链路与工具契约为主，弹窗交互待真机联调。

## 八、已知限制与真机验证清单

尚未在本环境完成：

- 真机上安装 `ocr-v1.0.0` 组件包（下载/断点续传/校验/解包/空间不足/卸载）与 Linux 环境页可选组件卡片的布局、滚动、状态刷新验证。
- 真机准确率、峰值内存与耗时的基准测试（`docs/ocr-benchmark.md`）；当前只有合成样例的链路验证，不写跑分。
- 图片 EXIF 方向校正、扫描 PDF 页面渲染后送入 OCR（当前 OCR 只由图片附件触发，PDF 无文本页仍按空页报告）、ASR 均未接入。

真机验证建议：

1. 发送单张/多张图片，确认模型可见图片、历史第二轮图片仍在、更早轮退化为引用占位。
2. 构造损坏图片、加密 PDF、超页数文档，确认错误分类与提示正确，附件保留不丢失。
3. 在 Linux 环境页安装/卸载 OCR 可选组件：确认下载进度、暂停继续、校验失败重试、安装完成、环境升级后组件保留，且组件未安装时 `attachment_extract` 给出安装入口、不产出 OCR 文本。
4. 安装后对中文截图、英文、代码、表格、倾斜照片与 WebP 图片执行 `attachment_extract`，确认 `ocr_text`/`ocr_blocks` 为真实识别结果、置信度与坐标合理，并补跑 `scripts/ocr/smoke-ocr.sh` 与基准脚本。
5. 验证供应商维度降级授权的持久化、清除与审计字段不含内容/密钥。
