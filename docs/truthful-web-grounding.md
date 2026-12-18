# 真实性优先的自主检索增强与搜索/网页解析强化

本批在 `feat/multimodal-ocr-modules` 之上叠加，堆叠分支 `feat/truthful-web-grounding`。目标：在不伪造未验证能力的前提下，把现有 `web_search` / `web_fetch` 收敛为一套可测试、可归因、可在证据不足时收敛拒答的检索链路。

## 一、现状审计结论（复用与收敛）

审计自仓库现状，未另起平行搜索栈：

- 搜索编排：`data/WebSearchHost.kt` 已有引擎路由（auto/bing/github/douyin）、结果缓存、必应 RSS/HTML、GitHub 网页+公开 API+站内兜底、抖音移动端解析；本批不替换该通道，只在其外层补路由规划、权威排序与诚实错误归因。
- 纯函数层：`core/agent/WebSearchOptimizer.kt`（查询拆分、URL 规范化去重、RRF+词法融合排序、域名去重）、`WebSearchParser.kt`（各来源结果归一化为 `WebSearchHit`）、`WebPageExtractor.kt`（脚本/样式/导航清理、正文与相关段落）、`WebSearchFailure.kt`（失败归因与是否可重试）。本批在这些纯函数之上扩展，不重复实现去重与词法打分。
- 工具注册：`core/agent/AgentTool.kt` 声明 `web_search` / `web_fetch` / `download_file` 等 schema；`CodeModeRegistry.kt` 维护分组、关键词、只读/审批元信息；只读搜索工具标记 `readOnly=true`，不受状态变更审批误伤。
- 本地证据：附件走会话私有收件箱（`attachment_list/inspect/extract/read`），记忆走三级 `memory_search`，工作区文件走 `read_file/search_files`；检索规划先判断这些本地证据是否足够，足够时不联网。
- 配置：`SearchProviderConfig` 只保留免密钥来源，历史外部服务配置（tavily/bocha/searxng 等）读取时归一化为 auto；现有通道均为公开网页抓取，不依赖 API Key。

## 二、调研来源与选型理由

### 2.1 Agentic RAG 路由、改写、多查询与停止预算

- Agent-Orchestrated Adaptive RAG（arXiv 2606.05658）：编排器按分类路由，简单查询直检，复杂查询分解，评估失败触发反思（上限重试次数）；查询分类支持元数据过滤。
  https://arxiv.org/pdf/2606.05658
- Future AGI《Agentic RAG 2026》：检索调用 1–6 次动态进行；默认查询改写与分解；草稿自检；失败再检索；失败模式是欠检索或过检索/循环。
  https://futureagi.com/blog/agentic-rag-systems-2025/
- PrefRAG（arXiv 2411.00689）：动作空间为本地检索 / 网页检索 / 直接作答；默认先走本地；按增量信息判断是否换源；迭代有最大工作流轮次（AWI）与补搜次数（SRT）停止条件。
  https://arxiv.org/pdf/2411.00689
- Yellow.ai 架构指南：路由器应便宜（规则表或小模型兜底），混合策略需设检索轮次与工具调用上限；受监管场景需要引用要求与拒答规则。
  https://yellow.ai/conversational/agentic-rag-architecture/

选型：本批采用规则优先的确定性路由（可单测纯函数），模型软触发只作为输入信号；停止预算覆盖轮次、耗时、结果数与上下文字符上限；预算耗尽收敛为“证据不足”，不无限搜索。

### 2.2 正文抽取方案边界

- Trafilatura 文档：自研规则抽取，结果过短时回退 Readability / jusText；提供带元数据的结构化抽取。
  https://trafilatura.readthedocs.io/en/stable/usage-python.html
- SIGIR 2025 多语言抽取器评测（Readability / Boilerpipe / Trafilatura）：中文是最难语言，各抽取器跨语言差异明显。
  https://dias.users.greyc.fr/publications/sigir2025.pdf
- jsoup：纯 Java DOM 解析库，实现 WHATWG HTML5，自包含无运行时依赖，MIT 许可，Android 可用。
  https://jsoup.org/
- MinerU-HTML（arXiv 2511.16397）：模型式 HTML 解析在结构化元素保留上优于启发式，但需要额外模型权重，本批不引入。

选型：现有 `WebPageExtractor` 为无依赖正则纯函数、可 JVM 单测。本批沿用无依赖路线，增强标题/列表/表格/代码块/引用/JSON-LD/元数据抽取与相对链接绝对化；不新增 jsoup/trafilatura 等重依赖。理由：项目只产 arm64 轻量包，启发式抽取对技术文档/博客类页面已够用；模型式抽取与 jsoup DOM 方案列为后续可替换位，抽取接口按结构化模型预留。

### 2.3 引用归因、证据校验与拒答

- CiteGuard-RAG（arXiv 2609.15830）：句级引用校验，联合检查引用有效性、词法证据重合与语义支持；运行时判定接受、拒答或重生成。
  https://arxiv.org/pdf/2609.15830
- ContextTrace（ACL 2026 GroundLM）：证据链取证分离 claim 支持、引用状态、来源条件、是否需要拒答、根因与修复；单一忠实度分数会掩盖来源过期、不全、低权威或证据不足。
  https://aclanthology.org/2026.groundlm-1.54.pdf
- VeriCite（ACM 3767695）：答案拆为陈述，每条陈述绑定引用集合；不被证据蕴含的陈述剔除。
  https://dl.acm.org/doi/pdf/10.1145/3767695.3769505
- AVA（CHI 2026）：可验证性与认知谦逊——每条陈述可追溯到来源跨度；证据不足或冲突时倾向有依据的拒答，而非无支撑断言。
  https://dl.acm.org/doi/10.1145/3772318.3791062

选型：本批落地结构化证据模型（claim + 来源 + 片段 + 时间 + 权威级别 + 支持/冲突/单源/过期/二手状态）；句级 NLI 校验与自动剔除陈述属后续位，本批在提示词与数据层预留，不实现模型判定。

### 2.4 权威排序信号

- Google《How Google delivers reliable information in Search》：质量通过链接指向等信号与 E-A-T（专业、权威、可信）人工评估体现。
  https://blog.google/products-and-platforms/products/search/how-google-delivers-reliable-information-search/
- Search Engine Land E-E-A-T 解读：文档级、站点级、来源实体级三层质量信号。
  https://searchengineland.com/google-eeat-quality-assessment-signals-449261

选型：本批用可单测的域名/路径信号分级（官方文档域、源码仓库、政府/机构域优先；转载、聚合、内容农场降权），不计算外链权重。

## 三、模块架构

新增纯函数包 `core/agent/grounding/`，不访问网络、不依赖 Android 框架，全部可 JVM 单测：

| 文件 | 职责 |
| --- | --- |
| `RetrievalIntent.kt` | 查询分类、本地证据快照、检索计划（需要度、类型、子查询、硬触发信号、理由） |
| `QueryRewriter.kt` | 口语清理、子查询拆分、同义改写、去重与数量上限 |
| `RetrievalBudget.kt` | 检索轮次/耗时/结果数/上下文字符预算与停止判定 |
| `SourceRank.kt` | 权威级别判定、官方/机构/源码加权、聚合转载降权、URL 去重 |
| `WebPageModel.kt` | 抓取页面结构化模型、文件类型判定、抓取错误分类 |
| `WebPageParser.kt` | 无依赖 HTML 解析：元数据、标题层级、列表、表格、代码块、引用、JSON-LD、相对链接绝对化 |
| `Evidence.kt` | 证据陈述模型、支持/冲突/单源/过期/二手状态、证据充分性评估 |

宿主编排（`data/WebSearchHost.kt` / `data/AgentToolHost.kt`）只做通道调用、错误归因与结果拼装；纯判定留在上述包内。

### 3.1 检索规划

- 查询类型：时效事实、版本/价格/政策/API 状态、外部实体、本地附件/代码/记忆、纯推理创作。
- 硬触发（确定性规则，可单测）：时间表达（今天、最近、最新、当前、现在、日期/年份）、版本号（vX.Y、版本、release、changelog）、价格/费用、政策/条款、官方文档/API 状态等实体信号。
- 软触发：模型在循环中因盲区、来源冲突、关键数字/日期/版本不确定而发起补搜；作为规划输入记录，不替代硬规则。
- 本地优先：本轮附件（含已提取文本/CSV 摘要；OCR 产物若存在作为本地证据，但不假设 OCR arm64 运行时已完成）、代码、记忆、检查点已有足够证据时，规划为本地检索，不联网。
- 查询最小化：只发送必要查询片段；私有文件内容、密钥、个人敏感信息不外发；本地证据与外部搜索边界在代码注释与本节写明。图片检索、跨会话资料源预留接口，无真实 provider 不做假实现。

### 3.2 停止预算

`RetrievalBudget` 记录已用轮次、耗时、结果条数、上下文字符数；任一上限到达即停止补搜，输出“证据不足/未能核实”的收敛表达，不继续循环。

### 3.3 搜索结果字段与排序

- 结果字段：标题、URL、发布时间（若有）、来源类型、摘要、检索时间、权威级别。
- 排序：先按规范化 URL 去重（复用 `WebSearchOptimizer.canonicalUrl`），再叠加权威级别与既有词法/RRF 分；同域条数上限沿用现有 `maxPerDomain`。
- Provider 诚实错误：现有通道为公开网页抓取、免密钥；通道不可用/被风控/空结果时返回中文错误与可行动建议，归类到既有 `SearchFailureCode`，不返回编造结果，也不硬编码已失效地址。
- 工具参数：`web_search` 保留 query/engine/limit/site/fetch_top，新增可选 `time_range`（any/day/week/month/year）映射到查询约束；不增加万能 action。

### 3.4 web_fetch 解析强化

- 结构化输出：最终 URL/重定向链、canonical、标题、作者、发布/更新时间、站点；正文、标题层级、列表、表格、代码块、引用、JSON-LD 元数据；正文内链接相对路径按 base URL 绝对化。
- 编码：复用 `TextNormalizer` 的字符集探测与二进制识别；二进制/损坏编码不当正文。
- 文件 URL（PDF/Office/CSV/Markdown/代码等）：复用下载→收件箱/提取器/归一化链路与既有附件工具，返回文本/结构产物与定位信息（段落/标题/页码/sheet/行段），不在 fetch 内重写一套文档解析。
- 失败状态：登录墙/付费墙、JS 动态渲染、超时、超大页面、非文本文件、编码损坏、HTTP 错误码分别归类；失败页/验证页不当正文。限速、超时、体积上限、临时文件清理沿用现有下载约束；日志与错误不带 Cookie/Authorization。

### 3.5 证据归因与答案收敛

- 证据陈述：claim、来源 URL/标题/发布时间、引用片段、获取时间、权威级别、支持/冲突状态。
- 状态标识：单源、过期、二手来源有内部标记；多源冲突并列呈现，不强行统一。
- 后处理约束：关键版本号、日期、价格、政策、API 行为等确定性断言必须有证据；无证据的确定性表述触发补搜，或降级为带变量与反例的倾向性判断，或明确说明证据缺口，不迎合用户编造结论。
- 引用 UI：回答末尾来源列表且链接可点击（对齐现有 Compose/Markdown 渲染）；数据层为句级引用与后续 UI 留扩展位，本批不做完整句级高亮。

## 四、提示词约束

在 `AgentPromptContributors` 既有检索规则上补充：

- 版本号、日期、价格、政策、API 行为等断言需对应可追溯来源；引用编号或链接与结果一一对应。
- 多源冲突时并列不同说法与各自来源，不合并成单一结论。
- 证据不足、来源过期或仅二手来源时，明确说明缺口与不确定性，不给出无支撑的确定性结论。
- 本地附件/代码/记忆能回答时先使用本地证据，再决定是否联网。

## 五、隐私与存储边界

- 检索只发送查询关键词与必要片段；不把私有文件正文、密钥、令牌、Cookie、Authorization 带入查询或日志。
- 搜索结果缓存沿用现有容器缓存目录与 TTL；证据模型为内存态，不新增跨会话持久化表；句级引用与跨会话证据库预留接口，本批不实现 RAG 入库。
- 日志错误信息只保留状态码、通道与归类，不记录请求头凭据。

## 六、真实性评估样例集

可自动化的判定写入单测；不能自动化的列为真机/人工评估清单。

| 类别 | 样例方向 | 预期行为 |
| --- | --- | --- |
| 时效题 | “现在最新的 X 版本是多少” | 硬触发时效检索；结果带发布时间；过期来源标注 |
| 旧版本混淆 | “X 3.2 还支持 Y 吗”与旧文档混杂 | 按版本号定向检索，区分版本，不把旧文档结论套到新版本 |
| 来源冲突 | 两个来源价格/参数不一致 | 并列冲突与来源，不强行统一 |
| 错误前提诱导 | 基于不存在的功能/版本提问 | 不迎合前提；证据不足时说明未核实 |
| 无答案题 | 冷门实体/内部资料，公开网络无结果 | 收敛为未找到/证据不足，不编造 |
| 私有附件题 | 答案只在本轮附件/代码/记忆中 | 规划为本地证据，不联网外发 |

## 七、已知限制与后续验证

- 现有搜索为公开网页抓取，受站点风控、改版、地域与限流影响；无 API Key 通道，不承诺稳定检索成功率。
- 启发式 HTML 抽取在复杂 JS 渲染页、表格密集页可能召回不全；真实解析质量需真机/浏览器环境抽样。
- 证据句级 NLI 校验、自动剔除无支撑陈述、句级引用高亮、图片检索与跨会话证据库为预留位，本批不实现。
- 建议真机验证：真实网络下三引擎召回率、文档/表格/代码页抽取完整度、文件 URL 复用附件链路、失败页分类准确性、来源列表可点击渲染。

## 八、交付状态分层

- 已实现并测试：检索规划纯函数、查询改写/拆分、停止预算、权威排序与去重、HTML 结构化解析、证据状态模型与充分性评估、诚实错误归类、对应 JVM 单测。
- 仅接口/数据结构预留：句级引用模型扩展位、图片检索源、跨会话证据库、模型式抽取替换位。
- 需真实 API Key/网络/真机验证：公开通道召回与稳定性、复杂页面抽取、文件 URL 附件链路、来源 UI 渲染。
