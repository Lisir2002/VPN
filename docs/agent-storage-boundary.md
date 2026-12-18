# Agent 产物存储边界审计

## 结论

Agent / Code Mode 可调用工具链不再具备把容器或应用内产物写入公共存储的能力。`export_file` 已从工具注册表、Code Mode 元信息、审批策略与宿主实现中彻底移除；模型侧无法经 `AgentTool` / `ToolHost` 分发到达任何公共导出路径。

本批次只固化关闭边界，不新增文件浏览器、SAF 另存为或 FileProvider 预览 UI。

## 产物落盘位置

| 产物类型 | 宿主根目录 | 位置性质 |
| --- | --- | --- |
| 容器工作区 / 编码产物 | `filesDir/env/work`（默认）、`filesDir/env/workspaces/<工作区>/root` | 应用私有目录，容器 `/root` 挂载 |
| 容器临时文件 | `filesDir/env/tmp`（默认）、`filesDir/env/workspaces/<工作区>/tmp` | 应用私有目录，容器 `/tmp` 挂载 |
| rootfs / 运行时库 / 容器数据 | `filesDir/env/rootfs`、`filesDir/env/lib`、rootfs 内 PG 与 OCR 数据目录 | 应用私有目录 |
| 附件收件箱与提取产物 | `filesDir/attachments` | 应用私有目录；导入工作区后复制到容器可访问目录 |
| 运行日志 / 崩溃记录 | `filesDir/logs` | 应用私有目录 |
| 字体包与目录 | `filesDir/fonts`，缓存 zip 在 `cacheDir/fonts` | 应用私有目录 |
| 内核与配置 | `filesDir/kernel`、`filesDir/config.yaml`、`filesDir/runtime.yaml` | 应用私有目录 |
| 应用更新安装包 | `cacheDir/updates` | 应用私有缓存 |
| 搜索大页临时副本 | 当前任务容器临时目录 `logs/` | 容器内，用完即清理 |

审计确认 Agent 工具链路不存在 `MediaStore.Downloads`、公共 Download 目录、外部存储根、`getExternalFilesDir(DIRECTORY_DOWNLOADS)` 等出口；附件收件箱为应用私有目录，未新增自动复制到公共目录的“方便查看”路径。

## 已移除的出口

- `AgentTools.registry` 不再注册 `export_file`；`ToolHost` 接口移除 `exportFile` 方法。
- `AgentToolHost` 删除写入系统下载目录的实现（Q+ 经 `MediaStore.Downloads.EXTERNAL_CONTENT_URI`，低版本回退 `getExternalFilesDir(DIRECTORY_DOWNLOADS)`），相关 `ContentValues` / `Environment` / `MediaStore` / `MimeTypeMap` / `Build` 导入一并移除。
- `CodeModeRegistry` 移除 `export_file` 元信息条目；`CodeModePolicy` 状态变更工具集合移除 `export_file`。
- `ContainerFiles` 移除导出专用大小上限与 base64 读取命令；`download_file` 仍只下载到容器工作区。

## 保留的用户主动入口

以下入口由用户在界面点击触发，不属于模型工具可达路径，予以保留：

- 日志页「分享」：`ACTION_SEND` 发送纯文本日志条目，不落公共文件，不使用 FileProvider。
- 应用更新安装：`AppDownloader.install` 经 FileProvider `ACTION_VIEW` 交给系统安装器读取 `cacheDir/updates` 内的更新包；FileProvider 配置（`res/xml/file_paths.xml`）仅暴露 `cache/updates` 子目录。
- 会话附件选择：系统选择器 / SAF 读取入口，方向是读入应用收件箱，不是导出。

## 路径策略

- 写入 / 删除 / 移动 / 复制类操作经 `ContainerFiles.resolveWorkPath` 校验，只允许 `/root` 下的路径，`..` 逃逸与区外绝对路径被拒。
- 读取类操作经 `ContainerFiles.resolveReadPath` 校验，允许读取沙箱内的系统绝对路径；相对路径逃逸同样不允许离开 `/root`。
- 模型调用未注册的工具名时，Code Mode Broker 返回明确错误，不触达任何宿主实现。

## 历史数据说明

历史版本曾提供 `export_file` 把单文件写入系统「下载」目录。历史上已写入公共下载目录的文件本批次不删除、不移动；其文件名不可由应用侧枚举，如需清理请由用户在系统下载目录中按文件名与时间范围自行确认。
