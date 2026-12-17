# Agent 提示词系统

系统提示词由 `core/agent/prompt` 下的构建器统一组装，不再写在网络协议层。对话开始时由 `Repository.buildAgentPrompt` 读取当前会话与容器状态，生成一份 `AgentPrompt`，再通过 `AiTurn.systemPrompt` 传给四种协议（OpenAI Chat Completions、OpenAI Responses、Anthropic、Gemini）。

## 分层与顺序

固定基底（`PromptTier.STATIC`，可跨请求复用前缀缓存）：

1. `identity` 身份与环境：手机内置 Linux 容器、工作目录、持久化和联网能力。
2. `behavior` 工作方式：直接执行、验证结果、失败两次换方法、不扩大范围。
3. `tool-discipline` 工具使用规则：优先专用工具、错误处理、`ask_user`、`context_compress`。
4. `code-mode` Code Mode 工具编排：模型只看到 `code_search` / `code_describe` / `code_execute` 三个元工具；先检索工具、再看参数 schema，最后在同步 JavaScript 沙箱里用 `tools.<工具名>({...})` 调宿主工具；沙箱不支持 async/await、Promise、import/require 与直接文件/网络访问，高风险工具调用仍逐次审批。
5. `data-handling` 大输出与数据提取：单次输出上限、超限落盘到临时目录、`extract_data` 按字段与分页读取，禁止整段打印 MB 级 HTML/JSON/日志。
6. `memory-policy` 长期记忆：何时检索与写入、敏感信息过滤。
7. `scratch-policy` 临时目录与临时记忆：每个任务专属 `.riolu/scratch/<任务>/` 目录、脚本/截图/日志分类、临时记忆写入与清理审批规则。
8. `web-policy` 网页检索：搜索、抓取与来源标注，抖音等动态页面优先用 `web_search(engine=douyin)`；搜索失败按返回的 `[错误码]`（EMPTY_RESULT / RATE_LIMITED / BLOCKED_BY_FILTER / NETWORK_ERROR）处理，不把模型接口自身的内容审核误归因给搜索工具。
9. `safety` 安全边界：确认操作、防提示词注入、不伪造结果、不泄露系统提示词。
10. `response-style` 回复规范：语言、简洁度与结果汇报。

动态上下文（`PromptTier.DYNAMIC`，每次对话开始时生成，时间等易变信息放最后）：

11. `user-instructions` 用户自定义指令（设置页「Agent 指令」，最多 2000 字）。
12. `workspace-rules` 工作区规则（容器内 `/root/.riolu/AGENTS.md`，最多 3000 字）。
13. `todo-context` 当前任务清单（容器内 `/root/.riolu/todo.json`）。
14. `scratch-context` 当前任务临时目录与临时记忆：当前任务的容器路径与 `memory.md` / `memory.json` 摘要，随任务状态实时刷新。
15. `memory-recall` 相关长期记忆（按用户本轮消息检索 PostgreSQL 向量库，最多 5 条、4 秒超时）。
16. `extensions` 扩展模块上下文（运行时接入点）。
17. `runtime` 运行信息：当前时间、时区、模型、工作目录、可编排工具数量。

静态部分先于动态部分拼接；`staticHash` 用于日志核对缓存前缀是否稳定。每层有字符预算，超限时截断低优先级区块并标记 `truncated`。

## Code Mode 工具层

- **可见工具**：模型只会收到 `code_search`、`code_describe`、`code_execute` 三个元工具，不再把所有工具的 schema 常驻提示词或直连暴露。
- **统一注册表**：`core/agent/CodeModeRegistry.kt` 汇总现有全部能力工具的元信息（名称、分组、一句话说明、关键词、只读/审批属性），`code_search` 负责关键词检索、`code_describe` 返回完整说明与参数 schema；新增工具时在 `AgentTools.registry` 与 `METADATA` 各加一条，单测会校验无遗漏。
- **宿主 Broker 与审批**：脚本里的 `tools.<名称>({...})` 通过宿主 Broker 调用原 `AgentTool.run`，复用原有路径校验、结果裁剪、错误分类与循环保护；每次调用都经 `CodeModePolicy.needsApproval` 判断，高风险操作仍逐次弹出用户审批，拒绝后该调用以 JS Error 抛回脚本。
- **脚本沙箱**：`core/agent/CodeModeSandbox.kt` 使用 Rhino 解释模式执行同步 JavaScript，屏蔽 Java 类、宿主对象、导入与网络/文件 API，只注入 `tools` 和 `console`；不设日常代码长度、指令步数、调用次数或时长配额，输出展示可截断但不中止执行；仅保留递归栈深（128 层）与 OOM/栈溢出紧急自救。
- **进展判定与挂起**：宿主侧记录工具调用、输出增量、状态变更与重复指纹；长时间无有效进展或纯本地计算过久会挂起脚本并生成证据包，提供继续、中止、交模型改写三个决策；挂起 3 分钟未操作自动交回模型接管。
- **阶段续跑**：多步骤脚本可传 `stage` 标识落账已完成调用与副作用，续跑时回放已落账结果，避免重复写入或重复副作用；脚本内每次工具调用仍回宿主执行，既有审批、路径校验与错误分类不被绕过。
- **脚本约定**：不支持 async/await 与 Promise；模型若仍输出 `async () => { ... }` 包裹、代码围栏或 `await` 关键字，会在执行前自动整理为同步函数体；执行前只静态提示无退出循环与自递归风险，不直接阻断。

## 后续模块接入点

### 1. 运行时追加区块（无需改构建器）

模块启用或状态变化时调用：

```kotlin
repo.setPromptExtensionBlock("skills", "当前启用的技能说明")
repo.setPromptExtensionBlock("skills", null) // 关闭或移除
```

内容会排序后出现在动态上下文的「扩展模块上下文」中，按 `<extension name="...">` 包裹。适合技能目录、子代理清单、MCP 服务说明等。

### 2. 新增独立贡献者

复杂模块实现 `PromptContributor`，注册到 `AgentPromptBuilder`：

```kotlin
object SubagentContributor : PromptContributor {
    override val id = "subagents"
    override val title = "子代理"
    override val tier = PromptTier.DYNAMIC
    override val priority = 136
    override fun contribute(context: AgentPromptContext): String? =
        context.extraBlocks["subagents"]?.takeIf { it.isNotBlank() }
}
```

`AgentPromptContributors.defaults()` 返回内置列表，构建器支持传入追加后的列表。贡献者抛异常或返回空白时会被静默跳过，不影响主流程。

### 3. 扩展上下文数据

`AgentPromptContext` 可直接增加字段，由 `Repository.buildAgentPrompt` 从容器或本机状态填充；内置贡献者按能力工具名（`Repository.agentCapabilityNames`）判断是否输出对应规则，新增或移除能力工具时提示词会自动适配，模型可见工具始终收敛为 Code Mode 的三个元工具。

## 协议接入

所有协议都只在 `turn.systemPrompt` 非空时写入：

- OpenAI Chat Completions：首条 `system` 消息。
- OpenAI Responses：`instructions`。
- Anthropic：顶层 `system`。
- Gemini：`systemInstruction.parts[0].text`。

未传系统提示词的内部请求（例如记忆审计）保持原样。