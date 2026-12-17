# 项目结构审查

审查日期：2026-12-17

## 结论

项目按职责分为 `ui`、`vpn`、`net`、`data`、`linux`、`core/agent` 等目录，数据仓库已拆成多个领域仓储，纯解析与规则逻辑集中在 `core/agent`，整体边界清晰。本轮重点处理了最明显的热点：`AgentToolHost.kt` 同时承担工具宿主与网页搜索编排，职责过重。

## 本轮调整

- `data/WebSearchHost.kt`：从 `AgentToolHost.kt` 拆出网页搜索编排（引擎路由、缓存、必应 / GitHub / 抖音搜索、结果摘要整理、搜索页落盘读取），通过构造参数注入容器与通用 HTTP 能力。
- `data/AgentToolHost.kt`：保留工具宿主与通用容器操作，通过 `webSearchHost.webSearch(...)` 委托搜索调用。

## 分级评估

### 职责偏重、继续观察

| 文件 | 现状 | 判断 |
| --- | --- | --- |
| `data/AgentToolHost.kt` | 约 2500 行，包含 shell、文件、记忆库、后台任务、检查点等工具实现 | 仍是最大热点；这些工具共享容器会话与工作区，强行拆成多个实例会增加状态同步成本，后续新增工具时优先拆成独立服务 |
| `core/agent/AgentTool.kt` | 约 1500 行，集中维护工具参数清单与 `ToolHost` 接口 | 内容单一（工具协议定义），拆散反而降低可读性，保留 |
| `ui/vm/ChatViewModel.kt` | 约 1300 行，聊天状态与发送流程编排 | 单一入口便于状态一致性，暂不拆 |
| `net/AiChatClient.kt` | 约 1400 行，多协议流式适配 | 协议解析有独立内部函数，边界尚清，保留 |

### 体量偏小但职责明确，保持独立

- `core/agent/ToolProgress.kt`、`log/Diagnostics.kt`、`log/Level.kt` 等小文件只承载一个数据模型或枚举，语义单一，合并不利于检索和维护。
- `core/agent/WebSearchParser.kt`、`WebSearchOptimizer.kt`、`StructuredDataInspector.kt`、`ScratchWorkspace.kt` 均为可单测的纯逻辑模块，文件大小适中，不拆分。
- `core/agent/TodoResolver.kt` 与 `TodoUi.kt` 分别负责解析和渲染，职责不重叠，保留。

## 后续建议

新增工具或网络数据源时，优先新建同目录下的 `XxxHost` / `XxxParser`，避免继续把实现堆入 `AgentToolHost.kt`；当一个文件出现两种可直接命名的职责且改动经常互不相关时再拆分。
