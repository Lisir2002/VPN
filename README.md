# 精灵VPN

Android VPN 客户端，包名 `com.riolu.vpn`。界面用 Kotlin + Jetpack Compose，代理内核为 mihomo。

## 功能

- 账号登录与游客模式（不登录也能进入应用，账号相关功能按需登录）
- 节点列表、节点测速与收藏
- 隧道连接、连接期热切换节点、断线状态如实回落
- 顶栏问号帮助：各页面的说明文字集中在右上角问号里，页面保持清爽
- 运行日志：按级别筛选、关键词搜索、展开堆栈、清空与分享导出
- 分应用代理（全局 / 仅选定 / 排除选定），名单变更后重建隧道生效
- 套餐余量、流量明细、签到
- 主题：深浅模式、三十余套国风配色、字体资源包、四档字号
- 内核与应用自身的在线更新：下载中都可以暂停、继续或取消，暂停保留已下载的部分，继续后接着下；大文件分块并行取回再拼装，下好没装的安装包下次进来还能直接安装，装完自动清理
- 对话列表：本机保存的 agent 对话可新建、重命名、置顶、删除、搜索与长按拖动排序；左滑时卡片不动，操作画布从右侧展开（整块不透明）
- 对话聊天：进入对话可接入已启用的 AI 供应商模型流式对话，思考过程单独成块并可折叠，回复支持 Markdown、代码块与数学公式；列表首位有只读的内置「对话流演示」
- AI 供应商设置：支持 OpenAI、Anthropic 与 Gemini 三种上游格式，可配名称、API Key、Base URL、自定义请求头、并发上限与新版接口开关，密钥加密存本机；编辑页底栏可切到「模型」一键拉取模型列表并选默认模型
- 本地 Linux 环境：应用内置一套真正的 Linux 用户态（Alpine），模型可以在里面执行命令、读写文件；环境按需下载安装，模型发起的命令只会跑在独立私有进程的服务里，服务不可用时直接拒绝，不会退回应用主进程执行
- 终端：完整可用的终端页，交互 shell 直接跑在本地 Linux 环境里，和模型共用工作目录；服务不可用时终端页会标明已切换到兼容模式
- 工具调用：模型通过 Code Mode 元工具检索并编写同步 JavaScript 脚本，在沙箱中编排运行命令、读写文件、搜索网页等全部工具，脚本内每次调用都回到宿主执行；写入、运行命令、删除等高风险操作在调用时逐次确认，只读操作直接执行；长时间无进展或纯本地计算过久会挂起等待决策，多步骤脚本可按阶段续跑；脚本、调用的参数、输出与耗时都留在时间线里

## 技术栈

| 项 | 版本 |
| --- | --- |
| 语言 | Kotlin 2.4 |
| 界面 | Jetpack Compose 1.12 |
| 构建 | AGP 9.5 / Gradle 9.9 |
| SDK | compileSdk 37 / targetSdk 35 / minSdk 26 |
| 目标架构 | arm64-v8a |

## 环境要求

- JDK 17
- Android SDK（compileSdk 37、build-tools 36.0.0）
- 本地调试需在 `local.properties` 指定 `sdk.dir`

## 构建

```bash
export JAVA_HOME=/path/to/jdk-17
./gradlew :app:assembleRelease
```

只编译校验可跑 `./gradlew :app:compileDebugKotlin`。

签名凭据从工程根目录的 `keystore.properties` 读取，该文件与 `keystore/` 均不入库：

```properties
storeFile=keystore/riolu-release.jks
storePassword=...
keyAlias=...
keyPassword=...
```

## 项目结构

| 路径 | 内容 |
| --- | --- |
| `app/src/main/java/com/riolu/vpn/ui/` | 界面：页面、组件、图标、主题 |
| `app/src/main/java/com/riolu/vpn/vpn/` | 隧道服务、内核生命周期与配置 |
| `app/src/main/java/com/riolu/vpn/net/` | 门户接口、线路探测、凭证存储 |
| `app/src/main/java/com/riolu/vpn/data/` | 数据仓库与状态流 |
| `app/src/main/java/com/riolu/vpn/log/` | 日志门面、落盘存储、崩溃捕获与日志行解析 |
| `fonts/` | 字体资源包与清单 `fonts.json` |
| `scripts/fonts-manifest.py` | 按 `fonts/` 内容重算清单 |
| `scripts/rootfs/` | Linux 环境 rootfs 的固定包清单、Dockerfile 与构建打包脚本 |
| `docs/terminal.md` | 终端页多标签、常驻快捷键栏与输入条设计说明 |
| `kernel.json` | 内核版本清单 |
| `.github/workflows/release.yml` | 打 tag 自动构建并发布 |
| `.github/workflows/rootfs.yml` | 云端构建 arm64 rootfs 并发布 `rootfs-v*` Release |

## 资源下发

内核与字体都不进安装包，按清单在运行时下载。

- 内核：`kernel.json` 给出版本、地址、大小与 SHA-256；下载把直连与公共代理线路放在一起抢答式探测，哪条先应答先用哪条并缓存几分钟，支持分段的线路分块并行取回再拼装，断线换线续传，落盘前核对摘要。
- 公共下载镜像：内核、应用更新与 Linux 用户态默认会尝试第三方公共代理下载，代理站可以看到请求地址与访问来源；可在「我的 - 应用设置 - 公共下载镜像」关闭，关闭后只直连 GitHub 与 Alpine 官方源。
- 字体：`fonts/fonts.json` 给出包名、地址、摘要与说明。新增字体只需把压缩包放进 `fonts/`、跑一次 `python3 scripts/fonts-manifest.py`、补上中文名与说明后提交，无需改代码或发版。
- Linux 用户态：rootfs 不随包分发，首次使用时从 GitHub Release 下载项目自建的 Alpine 3.25.1 arm64 环境包（`rootfs-v*` 标签发布，内置 PostgreSQL 19、pgvector、curl 与 busybox），清单 `app/src/main/assets/linux-env.json` 配置版本、地址、SHA-256、体积与代理线路，支持断点续传，校验通过后解包到暂存目录再替换正式目录。
- 环境包预置：rootfs 已带齐数据库组件时先补齐运行时用户条目与记忆库目录权限，再做本机 initdb、配置、启动、建库建表与 schema 迁移，不再默认执行 `apk add`；旧环境包缺少组件时保留镜像与官方源兜底安装，并把退出码、当前 uid、用户条目状态、缺失组件与日志尾部写入错误详情。
- 数据保护：升级环境包时先校验 PGDATA 主版本，把 `/var/lib/riolu`（含 `pgdata` 与记忆库数据）复制到新环境包目录并逐文件核对路径、体积与 SHA-256，再切换目录；初始化或迁移失败会自动回滚旧环境与原数据。
- 环境包构建：`scripts/rootfs/packages.txt` 固定全部包版本，`scripts/rootfs/Dockerfile` 校验 PostgreSQL 19 与 pgvector 文件，`scripts/rootfs/build-rootfs.sh` 支持本地 `--from-dir` 验证，也可由 `.github/workflows/rootfs.yml` 在云端构建并发布；详见 `docs/linux-rootfs.md`。
- Linux 随包运行时：proot 与 loader 取自 Termux 的 aarch64 包，依赖名改写脚本见 `scripts/patch-elf-needed.py`，取包脚本见 `scripts/fetch-linux-env.sh`。

## 发版

1. 修改 `app/build.gradle.kts` 的 `versionCode` 与 `versionName`
2. 在 `CHANGELOG.md` 中把「未发布」一节的改动整理到新的 `## v0.0.1-rcXX` 段落；版本标题行保持纯版本号，否则版本清单解析会多出异常条目
3. 提交后打 tag 并推送

```bash
git tag v0.0.1-rc30
git push origin v0.0.1-rc30
```

Actions 核对 tag 与 `versionName` 一致后构建正式签名包，并把 `CHANGELOG.md` 中对应段落写入 Release 正文。
`v*-kernel` 与 `v*-fonts` 标签不触发应用构建。

发布密钥存放在 GitHub Environment `release` 的 Environment secrets 中（该环境配置 Required reviewers，且仅允许 `v*` 标签部署）。发布工作流拆分为「构建安装包」与「生成清单并发布」两个 job，均引用该环境：

| 名称 | 内容 |
| --- | --- |
| `KEYSTORE_BASE64` | `riolu-release.jks` 的 base64 |
| `KEYSTORE_PASSWORD` | 密钥库口令 |
| `KEY_ALIAS` | 密钥别名 |
| `KEY_PASSWORD` | 密钥口令 |
| `MANIFEST_SIGNING_KEY` | 清单 Ed25519 私钥 PEM 的 base64 |

## 网络与安全

- 模型发起的网络请求只允许访问公网 http/https 地址，回环、私网、链路本地与保留地址一律拒绝，重定向逐跳重新校验。
- 应用内 HTTP 客户端关闭了 https 到明文的跨协议重定向；门户请求的重定向每一跳都要求 https 且主机在门户白名单内。
- 退出登录会删除本地订阅配置与运行配置，换账号登录后强制用新账号订阅覆盖；节点收藏与对话记录保留在本机。
- 内核、字体与 Linux 用户态资源下载均核对清单中的 SHA-256 后才使用；本地 Linux 运行时的原生库直接使用安装包内的原生库目录，由 APK 签名保护，不再复制到应用数据目录。

## 权限说明

| 权限 | 用途 |
| --- | --- |
| `INTERNET` / `ACCESS_NETWORK_STATE` | 访问门户、订阅与发布页，读取网络状态 |
| `BIND_VPN_SERVICE` | 系统绑定隧道服务 |
| `FOREGROUND_SERVICE` / `_SPECIAL_USE` | 隧道期间前台驻留 |
| `POST_NOTIFICATIONS` | 显示隧道状态通知 |
| `REQUEST_INSTALL_PACKAGES` | 应用内更新下载完成后交给系统安装器 |
| `QUERY_ALL_PACKAGES` | 分应用代理列出可代理的应用，不做其它用途 |

## 设计约定

- 顶栏统一使用 `ui/components/RioluTopBar.kt`，状态栏留白由组件负责，页面不再叠加 `statusBarsPadding`
- 顶栏标题只放文字，不放图标前缀；左右图标按钮统一 48dp 触控区 + 24dp 图标，图标边缘与 20dp 内容边距对齐
- 图标一律使用 `RioluIcons` 自绘线性图标，不使用 emoji 或字符符号（如 `↑`/`↓`、`›`）充当图标；节点名里的国旗 emoji 只作解析匹配键，不在界面显示
- 页面说明统一走顶栏的 `help` 参数（`HelpContent` / `HelpIconButton`），页面正文不再堆长段解释
- 搜索挂在顶栏：页面持有 `rememberSearchState()`，交给自己与顶栏共用
- 登录态共四种：检查中、未登录、游客与已登录；游客模式只开放本地功能，账号与订阅相关入口会引导登录
- 日志统一经 `log/RioluLogger` 写入：发布版保留 INFO 及以上到内存与文件，logcat 只保留 WARN 及以上；日志行格式变化时同步更新 `LogEntryParser`
- 对话列表与节点缓存由 `SecretStore` 加密后落盘，不写普通 SharedPreferences；旧版本明文数据首次启动时自动迁移并清理。对话 JSON 编解码集中在 `ConversationCodec` 并配单元测试；置顶在前、其余按更新时间倒序
- 对话消息由同一个仓储加密落盘，编解码集中在 `ChatCodec`；内置演示对话的消息硬编码在 `DemoConversation`，不落盘也不可修改
- 应用自身被排除在 VPN 之外：门户、订阅、内核与应用更新、AI 对话等请求由应用直接发出，不经过隧道；本地 Linux 环境里由模型执行的命令同样不经过隧道，只有被代理的应用流量走隧道
- 聊天请求在 `net/AiChatClient` 里按协议解析 SSE 流（OpenAI Chat/Responses、Anthropic、Gemini），流式事件交给 `ui/vm/ChatViewModel` 组装时间线
- 回复渲染自写轻量 Markdown 解析（`core/model/MarkdownParser`）+ 原生 Compose 组件，公式用 jlatexmath-android 画成位图并缓存
- AI 供应商配置模型在 `core/model/AiProvider.kt`，默认请求地址与鉴权头由 `AiEndpoints` 统一推导（OpenAI 走 /chat/completions 或 /responses，Anthropic 走 /v1/messages 并要求 anthropic-version，Gemini 走 generateContent 或 /v1beta/interactions），界面只展示预览不再自己拼路径
- AI 供应商整份配置（含 API Key 与自定义请求头、模型列表与默认模型）由 `AiProviderRepository` 写入 `SecretStore` 加密存储，不进普通偏好文件，日志不打印密钥
- 模型列表由 `data/AiModelCatalog` 拉取：地址复用 `AiEndpoints.modelsEndpoint`，按协议带分页参数（Anthropic 的 limit/after_id、Gemini 的 pageSize/pageToken）并合并去重；Gemini 按 `supportedGenerationMethods` 过滤不能生成内容的模型；编辑页底部切换用与主界面同一颗 `GlassBottomBar` 胶囊
- 卡片不描边，靠 `cardFill(tokens)` 的轻微竖向渐变与背景区分层次，仅在选中态加描边
- 底部导航与子页操作条共用 `GlassCapsule`，材质参数集中在 `GlassBarTokens`；胶囊外缘的柔和垫层画在 `GlassCapsule` 里，每个底部胶囊自动带上，胶囊本体不改
- 代码注释描述功能与原因，版本与阶段信息只写在 `CHANGELOG.md` 与提交信息里

## 许可

本项目自有代码采用 MIT License，见 `LICENSE`。

由于应用分发包含以 GNU GPL v3.0 许可的 mihomo 组件，应用整体的分发适用 GNU GPL v3.0 或更高版本；第三方组件与字体授权见 `THIRD_PARTY_NOTICES.md` 与 `licenses/`（含 GPL-2.0、GPL-3.0 与 OFL-1.1 全文），字体资源包遵循各自授权，逐项记录在 `fonts/LICENSES.md`。安装包内 `assets/licenses/` 同步内置上述许可全文与声明。

mihomo 内核未随本仓库源码分发，对应的上游源码与构建方式见 `docs/kernel-build.md` 与 `THIRD_PARTY_NOTICES.md`。