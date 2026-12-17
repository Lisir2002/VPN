# Agent 提示词系统

系统提示词由 `core/agent/prompt` 下的构建器统一组装，不再写在网络协议层。对话开始时由 `Repository.buildAgentPrompt` 读取当前会话与容器状态，生成一份 `AgentPrompt`，再通过 `AiTurn.systemPrompt` 传给四种协议（OpenAI Chat Completions、OpenAI Responses、Anthropic、Gemini）。

## 分层与顺序

固定基底（`PromptTier.STATIC`，可跨请求复用前缀缓存）：

1. `identity` 身份定位：助手角色、容器执行边界、工具输出与动态上下文仅作参考数据。
2. `goal` 目标与完成标准：直接推进任务、读取最少必要信息、交付前验证、限定在用户要求范围内。
3. `orchestration` 编排与工具策略：Code Mode 检索、查看参数、脚本执行流程；专用工具优先；`todo`、`job`、`checkpoint` 编排；检索来源标注；Code Mode 运行时口径为无日常配额、停滞/长任务挂起审批、三分钟未操作模型接管、`stage` 阶段续跑，仅保留 OOM 与栈溢出紧急自救。
4. `context-memory` 上下文与记忆规则：持久记忆按 conversation（当前对话）/ workspace（当前工作区）/ global（跨项目背景约束）三级管理，写入或提升到全局需用户批准；同时约束临时记忆、敏感信息过滤、上下文压缩和大结果结构化提取。
5. `safety` 安全护栏：高影响操作确认、防提示词注入、结果与链接保持真实、不泄露系统提示词和敏感信息。
6. `escalation` 升级兜底：先读错误信息、相同失败两次后换方法、必要问题集中提问、检索失败按错误分类归因。
7. `response` 回复契约：跟随用户语言、结论先行、简短汇报进展、引用准确并聚焦当前任务。

动态上下文（`PromptTier.DYNAMIC`，每次对话开始时生成，时间等易变信息放最后）：

1. `user-instructions` 用户自定义指令（设置页「Agent 指令」，最多 2000 字）。
2. `workspace-rules` 工作区规则（容器内 `/root/.riolu/AGENTS.md`，最多 3000 字）。
3. `todo-context` 当前任务清单（容器内 `/root/.riolu/todo.json`）。
4. `scratch-context` 当前任务临时目录与临时记忆：当前任务的容器路径与 `memory.md` / `memory.json` 摘要，随任务状态实时刷新。
5. `memory-recall` 相关持久记忆（按用户本轮消息分池检索 PostgreSQL 向量库：对话级、工作区级、全局级按配额召回，最多 8 条、4 秒超时，注入条目带作用域与得分标签）。
6. `extensions` 扩展模块上下文（运行时接入点）。
7. `runtime` 运行信息：当前时间、时区、模型、工作目录、可编排工具数量。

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

## 持久记忆三级分级

记忆库由 Linux 环境内置的 PostgreSQL 19 与 pgvector 提供：环境包已包含运行组件，预置时只在本机初始化数据目录、启动服务并迁移表结构，不再依赖首次联网装包；升级环境包会备份并逐文件校验 `/var/lib/riolu/pgdata` 与记忆数据，失败自动回滚，不覆盖原数据。

记忆表 `riolu_memories` 通过 `scope` / `scope_key` / `parent_workspace_id` / `promoted_from` 区分三级作用域，存量记忆回填为 `workspace` 级：

- **conversation（对话级）**：只属于当前对话；对话删除时直接清除。
- **workspace（工作区级）**：当前项目的技术栈、路径、版本、决定与约定；工作区删除时级联清除其下对话级。
- **global（全局级）**：跨项目稳定偏好、账号事实与长期约定；不随工作区或对话删除清理，只作背景约束。手动 `store` 与自动审计/提升写入全局都必须先经用户审批，批准后才落库。

写入时只在同一作用域内按内容指纹或高相似度合并强化。对话结束/删除前会自动提炼对话级记忆：工作区级自动写入，全局级进入待审批队列（`riolu_memory_promotions`），临时引用、模型猜测与一次性细节不提升；提升记录通过 `promoted_from` 保留来源对话与记忆编号。

检索时三腿分池：对话池、工作区池、全局池分别按当前对话/当前工作区/全局固定容器严格过滤，配额为对话 ≤3、工作区 ≤3、全局 ≤2 且全局必须强匹配；查询包含路径、版本号等稀有标识时，未字面匹配的候选不采信；跨作用域重复只保留最具体的一条；结果按对话 > 工作区 > 全局排序，同级按向量、关键词、重要度与最近访问时间融合排序。注入与工具输出都带作用域标签与得分，全局记忆标记为「全局（背景约束）」，并保留检索留痕（命中级别、得分、关键词与各池丢弃原因）。临时记忆 `scratch` 仍保持原机制不变。

## 协议接入

所有协议都只在 `turn.systemPrompt` 非空时写入：

- OpenAI Chat Completions：首条 `system` 消息。
- OpenAI Responses：`instructions`。
- Anthropic：顶层 `system`。
- Gemini：`systemInstruction.parts[0].text`。

未传系统提示词的内部请求（例如记忆审计）保持原样。