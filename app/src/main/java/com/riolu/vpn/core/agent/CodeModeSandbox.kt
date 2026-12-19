package com.riolu.vpn.core.agent

import com.riolu.vpn.core.agent.multimodal.EncodedMedia
import com.riolu.vpn.core.agent.multimodal.ImageBudget
import org.json.JSONObject
import org.mozilla.javascript.BaseFunction
import org.mozilla.javascript.ClassShutter
import org.mozilla.javascript.Context
import org.mozilla.javascript.ContextFactory
import org.mozilla.javascript.Function
import org.mozilla.javascript.JavaScriptException
import org.mozilla.javascript.RhinoException
import org.mozilla.javascript.Scriptable
import org.mozilla.javascript.ScriptableObject
import org.mozilla.javascript.Undefined
import org.mozilla.javascript.WrapFactory
import org.mozilla.javascript.Wrapper
import java.util.concurrent.atomic.AtomicBoolean

/** 一次 Code Mode 脚本执行的结果 */
data class CodeExecutionResult(
    val output: String,
    val isError: Boolean = false,
    val toolCalls: Int = 0,
    val elapsedMs: Long = 0L,
    val state: CodeExecutionState = CodeExecutionState.COMPLETED,
    val evidence: CodeEvidencePack? = null,
    val warnings: List<String> = emptyList(),
    /** 脚本内工具调用返回的图片，随外层 code_execute 结果进入下一轮多模态请求 */
    val media: List<EncodedMedia> = emptyList(),
)

/**
 * Code Mode 的 JavaScript 沙箱。
 *
 * 模型写一段同步 JavaScript，脚本里只能通过注入的 `tools.<工具名>(参数对象)`
 * 或 `tools.call(名称, 参数对象)` 回到宿主调用注册表里的工具：
 * - 不暴露任何 Java 类与宿主对象，删除了 Packages / java / importPackage 等全局入口；
 * - 没有 require / import / fetch / XMLHttpRequest / 文件系统 API，网络只能走宿主工具；
 * - 工具调用失败以 JS Error 抛回脚本，可用 try/catch；
 * - 看门狗只做停滞与长计算采样，不设日常步数、调用次数或时长配额；
 *   仅内存即将崩溃、递归爆栈或外部取消时才紧急中止。
 *
 * 沙箱只负责语言层面的隔离与进展采样，工具审批与路径校验仍由宿主 Broker 在每次调用时执行。
 */
class CodeModeSandbox(
    private val stallMs: Long = 18_000L,
    private val longComputeMs: Long = 60_000L,
    private val graceMs: Long = 5_000L,
    private val outputCap: Int = 12_000,
    private val maxStackDepth: Int = 128,
) {

    fun execute(
        code: String,
        registry: CodeModeRegistry,
        tracker: CodeProgressTracker = CodeProgressTracker(stallMs, longComputeMs, graceMs),
        ledger: CodeStageLedger? = null,
        invoke: (String, JSONObject) -> ToolOutcome,
    ): CodeExecutionResult {
        val started = System.currentTimeMillis()
        val warnings = CodeModePolicy.staticHints(code)
        val collectedMedia = mutableListOf<EncodedMedia>()
        var droppedMedia = 0

        fun mediaSummary(): String = buildString {
            if (collectedMedia.isNotEmpty()) {
                append("工具本轮返回 ${collectedMedia.size} 张图片，已随本次结果附上多模态图像内容。")
            }
            if (droppedMedia > 0) {
                if (isNotEmpty()) append('\n')
                append(
                    "工具返回的图片共 ${collectedMedia.size + droppedMedia} 张，单次请求最多随附 " +
                        "${ImageBudget.MAX_IMAGES_PER_TURN} 张，本次已附 ${collectedMedia.size} 张、未附 $droppedMedia 张；" +
                        "未附图片请缩小 ROI 或增大 block_height 后重新裁剪查看。",
                )
            }
        }

        fun withMediaSummary(text: String): String {
            val summary = mediaSummary()
            return if (summary.isEmpty()) text else text + "\n" + summary
        }

        fun fail(message: String, calls: Int = 0, state: CodeExecutionState = CodeExecutionState.FAILED) =
            CodeExecutionResult(
                output = message,
                isError = true,
                toolCalls = calls,
                elapsedMs = System.currentTimeMillis() - started,
                state = state,
                warnings = warnings,
            )

        val normalized = normalizeCodeModeScript(code)
        if (normalized.isBlank()) {
            return fail("脚本为空：请在 code 参数里提供要执行的同步 JavaScript 代码。")
        }

        val guard = SandboxGuard(tracker)
        SandboxContextFactory.setGuard(guard)
        val watchdog = startWatchdog(guard, tracker)
        val cx = SandboxContextFactory.enterContext()
        var toolCalls = 0
        try {
            cx.setLanguageVersion(Context.VERSION_ES6)
            cx.setClassShutter(ClassShutter { false })
            cx.setWrapFactory(SafeWrapFactory)
            val scope = cx.initStandardObjects()
            deleteJavaGlobals(scope)

            val argJsonFn = cx.evaluateString(
                scope,
                "(function(v){ return JSON.stringify(v === undefined || v === null ? {} : v); })",
                "prelude",
                1,
                null,
            ) as Function
            val displayFn = cx.evaluateString(
                scope,
                "(function(v){ if (typeof v === 'string') return v; try { var s = JSON.stringify(v); return s === undefined ? String(v) : s; } catch (e) { return String(v); } })",
                "prelude",
                1,
                null,
            ) as Function

            fun toDisplay(cx: Context, scope: Scriptable, value: Any?): String =
                Context.toString(displayFn.call(cx, scope, scope, arrayOf(value)))

            fun toArgJson(cx: Context, scope: Scriptable, value: Any?): String {
                if (value == null || value is Undefined) return "{}"
                return Context.toString(argJsonFn.call(cx, scope, scope, arrayOf(value)))
            }

            fun throwScriptError(cx: Context, scope: Scriptable, message: String): Nothing {
                val err = cx.newObject(scope, "Error", arrayOf<Any?>(message))
                throw JavaScriptException(err, "codemode.js", 0)
            }

            fun runTool(name: String, rawArgs: JSONObject): ToolOutcome {
                val replay = ledger?.replay(name, rawArgs)
                if (replay != null) return replay
                val outcome = try {
                    invoke(name, rawArgs)
                } catch (error: Throwable) {
                    ToolOutcome("工具 " + name + " 调用异常：" + (error.message ?: "未知原因"), true)
                }
                val images = outcome.media.filter { it.sendableAsImage }
                if (images.isNotEmpty()) {
                    val room = (ImageBudget.MAX_IMAGES_PER_TURN - collectedMedia.size).coerceAtLeast(0)
                    val accepted: List<EncodedMedia> = if (room > 0) images.take(room) else emptyList()
                    collectedMedia += accepted
                    droppedMedia += images.size - accepted.size
                }
                ledger?.recordEntry(name, rawArgs, outcome, CodeModePolicy.isStateChange(name))
                tracker.recordCall(name, rawArgs, outcome, CodeModePolicy.isStateChange(name))
                return outcome
            }

            val nativeInvoke = object : BaseFunction() {
                override fun call(
                    cx: Context,
                    scope: Scriptable,
                    thisObj: Scriptable?,
                    args: Array<out Any?>?,
                ): Any? {
                    val name = Context.toString(args?.getOrNull(0)).trim()
                    if (name.isEmpty()) throwScriptError(cx, scope, "工具名不能为空。")
                    if (registry.tool(name) == null) {
                        throwScriptError(cx, scope, "没有名为 " + name + " 的工具；请先在宿主侧用 code_search 查找，并用 code_describe 查看参数。")
                    }
                    toolCalls++
                    val rawArgs = Context.toString(args?.getOrNull(1)).ifBlank { "{}" }
                    val parsed = try {
                        JSONObject(rawArgs)
                    } catch (_: Throwable) {
                        null
                    } ?: throwScriptError(
                        cx,
                        scope,
                        "工具 " + name + " 的参数必须是一个对象，例如 tools." + name + "({...})。",
                    )
                    val outcome = runTool(name, parsed)
                    if (outcome.isError) {
                        throwScriptError(cx, scope, outcome.output.ifBlank { "工具 " + name + " 执行失败" })
                    }
                    return outcome.output
                }
            }

            val toolsObj = cx.newObject(scope)
            registry.tools.forEach { tool ->
                val toolName = tool.spec.name
                val fn = object : BaseFunction() {
                    override fun call(
                        cx: Context,
                        scope: Scriptable,
                        thisObj: Scriptable?,
                        args: Array<out Any?>?,
                    ): Any? {
                        val jsonArgs = toArgJson(cx, scope, args?.getOrNull(0))
                        return nativeInvoke.call(cx, scope, scope, arrayOf<Any?>(toolName, jsonArgs))
                    }
                }
                ScriptableObject.putProperty(toolsObj, toolName, fn)
            }
            val genericCall = object : BaseFunction() {
                override fun call(
                    cx: Context,
                    scope: Scriptable,
                    thisObj: Scriptable?,
                    args: Array<out Any?>?,
                ): Any? {
                    val toolName = Context.toString(args?.getOrNull(0)).trim()
                    val jsonArgs = toArgJson(cx, scope, args?.getOrNull(1))
                    return nativeInvoke.call(cx, scope, scope, arrayOf<Any?>(toolName, jsonArgs))
                }
            }
            ScriptableObject.putProperty(toolsObj, "call", genericCall)
            ScriptableObject.putProperty(scope, "tools", toolsObj)

            val consoleBuilder = StringBuilder()
            var consoleTruncated = false
            fun appendConsole(text: String) {
                tracker.recordOutput(text)
                if (consoleTruncated) return
                val cap = outputCap * 2
                if (consoleBuilder.length + text.length > cap) {
                    val room = (cap - consoleBuilder.length).coerceAtLeast(0)
                    if (room > 0) consoleBuilder.append(text.take(room))
                    consoleTruncated = true
                } else {
                    consoleBuilder.append(text)
                }
            }
            val consoleObj = cx.newObject(scope)
            val consoleFn = object : BaseFunction() {
                override fun call(
                    cx: Context,
                    scope: Scriptable,
                    thisObj: Scriptable?,
                    args: Array<out Any?>?,
                ): Any? {
                    if (args != null && args.isNotEmpty()) {
                        val line = args.joinToString(" ") { arg ->
                            if (arg == null || arg is Undefined) "undefined" else toDisplay(cx, scope, arg)
                        }
                        appendConsole(line + "\n")
                    } else {
                        appendConsole("\n")
                    }
                    return Undefined.instance
                }
            }
            listOf("log", "info", "warn", "error").forEach { name ->
                ScriptableObject.putProperty(consoleObj, name, consoleFn)
            }
            ScriptableObject.putProperty(scope, "console", consoleObj)

            val wrapped = "(function(){\n" + normalized + "\n})()"
            val result = cx.evaluateString(scope, wrapped, "codemode.js", 1, null)
            val returned = when {
                result == null || result is Undefined -> ""
                result is CharSequence -> result.toString()
                else -> runCatching { toDisplay(cx, scope, result) }.getOrDefault("")
            }
            val consoleText = consoleBuilder.toString().trimEnd('\n')
            val combined = buildString {
                if (consoleText.isNotEmpty()) append(consoleText)
                if (returned.isNotBlank()) {
                    if (isNotEmpty()) append('\n')
                    append(returned)
                }
            }
            val elapsed = System.currentTimeMillis() - started
            if (combined.isBlank()) {
                return CodeExecutionResult(
                    withMediaSummary("（脚本执行完成，没有输出。需要结果时请用 return 返回，或在脚本里 console.log 需要的摘要。）"),
                    false,
                    toolCalls,
                    elapsed,
                    warnings = warnings,
                    media = collectedMedia.toList(),
                )
            }
            val limited = if (combined.length > outputCap) {
                combined.take(outputCap) +
                    "\n…（脚本输出已截断展示，原长 " + combined.length + " 字符，仅显示前 " + outputCap +
                    " 字符；请在脚本里只打印或返回需要的摘要）"
            } else {
                combined
            }
            return CodeExecutionResult(
                withMediaSummary(limited),
                false,
                toolCalls,
                elapsed,
                warnings = warnings,
                media = collectedMedia.toList(),
            )
        } catch (suspended: CodeSuspended) {
            val reason = suspended.reason
            val message = when (reason) {
                CodeProgressReason.STALL -> "脚本长时间没有有效进展，已挂起等待决策。"
                CodeProgressReason.LONG_COMPUTE -> "脚本在做长时间本地计算，已挂起等待决策。"
                CodeProgressReason.ABORTED -> "脚本执行已取消。"
                CodeProgressReason.RESOURCE_CRASH -> "内存或栈空间不足，已紧急中止。"
            }
            val evidence = tracker.evidence(reason, code, message)
            val state = when (reason) {
                CodeProgressReason.ABORTED -> CodeExecutionState.ABORTED
                CodeProgressReason.RESOURCE_CRASH -> CodeExecutionState.RESOURCE_CRASH
                else -> CodeExecutionState.SUSPENDED
            }
            return CodeExecutionResult(
                output = message,
                isError = state != CodeExecutionState.SUSPENDED,
                toolCalls = toolCalls,
                elapsedMs = System.currentTimeMillis() - started,
                state = state,
                evidence = evidence,
                warnings = warnings,
            )
        } catch (error: StackOverflowError) {
            tracker.recordCall("__emergency_stack__", JSONObject(), ToolOutcome("递归爆栈", true), false)
            val evidence = tracker.evidence(CodeProgressReason.RESOURCE_CRASH, code, "递归栈深度超限，已紧急中止。")
            return fail("递归栈深度超限，已紧急中止；请缩小递归规模或改为迭代。", toolCalls, CodeExecutionState.RESOURCE_CRASH)
                .copy(evidence = evidence)
        } catch (error: OutOfMemoryError) {
            val evidence = tracker.evidence(CodeProgressReason.RESOURCE_CRASH, code, "内存不足，已紧急中止。")
            return fail("内存不足，已紧急中止；请缩小处理范围或拆分脚本。", toolCalls, CodeExecutionState.RESOURCE_CRASH)
                .copy(evidence = evidence)
        } catch (error: Throwable) {
            return fail(formatFailure(error), toolCalls)
        } finally {
            watchdog.stop()
            SandboxContextFactory.setGuard(null)
            Context.exit()
        }
    }

    private fun startWatchdog(guard: SandboxGuard, tracker: CodeProgressTracker): Watchdog {
        val stopped = AtomicBoolean(false)
        val thread = Thread {
            while (!stopped.get()) {
                runCatching {
                    tracker.reasonAt()?.let { guard.suspendedReason = it }
                }
                Thread.sleep(WATCHDOG_INTERVAL_MS)
            }
        }.apply {
            isDaemon = true
            name = "code-mode-watchdog"
        }
        thread.start()
        return Watchdog(stopped, thread)
    }

    private fun formatFailure(error: Throwable): String {
        if (error is JavaScriptException) {
            val message = runCatching { Context.toString(error.value) }.getOrNull().orEmpty()
                .ifBlank { error.message.orEmpty() }
                .ifBlank { "未知错误" }
            return "脚本执行失败：" + message.take(1_200)
        }
        if (error is RhinoException) {
            val message = (error.message ?: error.details()).orEmpty().trim().lineSequence().firstOrNull().orEmpty()
            return "脚本执行失败：" + message.ifBlank { "语法或运行错误" }.take(1_200)
        }
        return "脚本执行失败：" + (error.message ?: error.javaClass.simpleName).take(1_200)
    }

    private fun deleteJavaGlobals(scope: Scriptable) {
        listOf(
            "Packages", "java", "javax", "org", "com", "net", "edu",
            "JavaAdapter", "importPackage", "importClass", "load", "loadClass",
            "defineClass", "print", "readFile", "readFully", "quit", "gc",
            "spawn", "sync", "version", "help",
        ).forEach { name -> ScriptableObject.deleteProperty(scope, name) }
    }

    private class SandboxGuard(val tracker: CodeProgressTracker) {
        @Volatile var suspendedReason: CodeProgressReason? = null
    }

    private class Watchdog(
        private val stopped: AtomicBoolean,
        private val thread: Thread,
    ) {
        fun stop() {
            stopped.set(true)
            runCatching { thread.join(500) }
        }
    }

    private object SandboxContextFactory : ContextFactory() {
        private val guards = ThreadLocal<SandboxGuard?>()

        fun setGuard(guard: SandboxGuard?) {
            guards.set(guard)
        }

        override fun makeContext(): Context {
            val cx = super.makeContext()
            cx.setOptimizationLevel(-1)
            cx.setInstructionObserverThreshold(10_000)
            cx.setMaximumInterpreterStackDepth(128)
            return cx
        }

        override fun hasFeature(cx: Context, featureIndex: Int): Boolean =
            if (featureIndex == Context.FEATURE_ENHANCED_JAVA_ACCESS) false else super.hasFeature(cx, featureIndex)

        override fun observeInstructionCount(cx: Context, instructionCount: Int) {
            val guard = guards.get() ?: return
            if (Thread.currentThread().isInterrupted) {
                throw CodeSuspended(CodeProgressReason.ABORTED)
            }
            val reason = guard.suspendedReason ?: guard.tracker.reasonAt() ?: return
            throw CodeSuspended(reason)
        }
    }

    private class CodeSuspended(val reason: CodeProgressReason) : RuntimeException(reason.label)

    /** 不允许脚本拿到任何 Java 对象引用；基本类型与 JS 原生对象保持原样 */
    private object SafeWrapFactory : WrapFactory() {
        override fun wrap(cx: Context?, scope: Scriptable?, obj: Any?, staticType: Class<*>?): Any? {
            return when (obj) {
                null -> null
                is String, is Number, is Boolean -> obj
                is Scriptable -> obj
                is Wrapper -> wrap(cx, scope, obj.unwrap(), staticType)
                else -> null
            }
        }
    }

    private companion object {
        const val WATCHDOG_INTERVAL_MS = 200L
    }
}

/**
 * 把模型生成的代码整理成可执行的同步脚本体：
 * - 去掉 Markdown 代码围栏；
 * - 如果外层包裹了 `async () => { ... }` / `async function(){...}` / `(function(){...})()`
 *   等形式，只保留函数体（本沙箱是同步执行，不支持 async/await）；
 * - 去掉字符串与注释之外的 `await` 关键字。
 */
internal fun normalizeCodeModeScript(raw: String): String {
    var code = raw.trim()
    if (code.startsWith("```")) {
        val firstLineEnd = code.indexOf('\n')
        if (firstLineEnd >= 0) code = code.substring(firstLineEnd + 1)
        code = code.trimEnd()
        if (code.endsWith("```")) code = code.removeSuffix("```").trimEnd()
    }
    code = stripFunctionWrapper(code)
    code = stripAwaitKeyword(code)
    return code.trim()
}

private fun stripFunctionWrapper(raw: String): String {
    val code = raw.trim()
    val patterns = listOf(
        Regex("^\\(?\\s*async\\s*\\([^)]*\\)\\s*=>\\s*\\{"),
        Regex("^\\(?\\s*async\\s+function\\b[^{]*\\{"),
        Regex("^\\(?\\s*async\\s+[A-Za-z_$][A-Za-z0-9_$]*\\s*=>\\s*\\{"),
        Regex("^\\(?\\s*\\([^)]*\\)\\s*=>\\s*\\{"),
        Regex("^\\(?\\s*function\\b[^{]*\\{"),
    )
    val tailPattern = Regex("^\\s*\\)?\\s*(?:\\(\\s*\\))?\\s*;?\\s*$")
    for (pattern in patterns) {
        val match = pattern.find(code) ?: continue
        val open = match.range.last
        val close = code.lastIndexOf('}')
        if (close <= open) continue
        val tail = code.substring(close + 1)
        if (tailPattern.matches(tail)) {
            return code.substring(open + 1, close)
        }
    }
    return code
}

private fun stripAwaitKeyword(code: String): String {
    val out = StringBuilder(code.length)
    var i = 0
    var state = 0
    while (i < code.length) {
        val c = code[i]
        when {
            state == 0 && (c == '\'' || c == '"' || c == '`') -> {
                state = c.code
                out.append(c)
                i++
            }

            state == 0 && c == '/' && i + 1 < code.length && code[i + 1] == '/' -> {
                state = -1
                out.append("//")
                i += 2
            }

            state == 0 && c == '/' && i + 1 < code.length && code[i + 1] == '*' -> {
                state = -2
                out.append("/*")
                i += 2
            }

            state == 0 && (c.isLetter() || c == '_' || c == '$') -> {
                var j = i
                while (j < code.length && (code[j].isLetterOrDigit() || code[j] == '_' || code[j] == '$')) j++
                val word = code.substring(i, j)
                if (word == "await") {
                    var k = j
                    while (k < code.length && code[k].isWhitespace()) k++
                    i = k
                } else {
                    out.append(word)
                    i = j
                }
            }

            state == -1 -> {
                out.append(c)
                i++
                if (c == '\n') state = 0
            }

            state == -2 -> {
                out.append(c)
                i++
                if (c == '*' && i < code.length && code[i] == '/') {
                    out.append('/')
                    i++
                    state = 0
                }
            }

            state != 0 -> {
                out.append(c)
                i++
                if (c == '\\' && i < code.length) {
                    out.append(code[i])
                    i++
                } else if (c == state.toChar()) {
                    state = 0
                }
            }

            else -> {
                out.append(c)
                i++
            }
        }
    }
    return out.toString()
}
