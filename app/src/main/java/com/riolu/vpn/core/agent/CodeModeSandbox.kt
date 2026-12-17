package com.riolu.vpn.core.agent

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

/** 一次 Code Mode 脚本执行的结果 */
data class CodeExecutionResult(
    val output: String,
    val isError: Boolean = false,
    val toolCalls: Int = 0,
    val elapsedMs: Long = 0L,
)

/**
 * Code Mode 的 JavaScript 沙箱。
 *
 * 模型写一段同步 JavaScript，脚本里只能通过注入的 `tools.<工具名>(参数对象)`
 * 或 `tools.call(名称, 参数对象)` 回到宿主调用注册表里的工具：
 * - 不暴露任何 Java 类与宿主对象，删除了 Packages / java / importPackage 等全局入口；
 * - 没有 require / import / fetch / XMLHttpRequest / 文件系统 API，网络只能走宿主工具；
 * - 禁用增强 Java 访问与对象包装，工具调用失败以 JS Error 抛回脚本，可用 try/catch；
 * - 用解释模式配合指令观察器限制步数、超时、调用次数、代码长度、栈深与输出长度。
 *
 * 沙箱只负责语言层面的隔离与资源限制，工具审批与路径校验仍由宿主 Broker 在每次调用时执行。
 */
class CodeModeSandbox(
    private val maxCodeChars: Int = 12_000,
    private val maxInstructions: Int = 2_000_000,
    private val maxToolCalls: Int = 24,
    private val maxOutputChars: Int = 12_000,
    private val timeoutMs: Long = 30_000L,
) {

    fun execute(
        code: String,
        registry: CodeModeRegistry,
        invoke: (String, JSONObject) -> ToolOutcome,
    ): CodeExecutionResult {
        val started = System.currentTimeMillis()
        fun fail(message: String, calls: Int = 0) = CodeExecutionResult(
            output = message,
            isError = true,
            toolCalls = calls,
            elapsedMs = System.currentTimeMillis() - started,
        )

        val normalized = normalizeCodeModeScript(code)
        if (normalized.isBlank()) {
            return fail("脚本为空：请在 code 参数里提供要执行的同步 JavaScript 代码。")
        }
        if (normalized.length > maxCodeChars) {
            return fail("脚本过长（" + normalized.length + " 字符，上限 " + maxCodeChars + " 字符）：请精简逻辑或拆成多次 code_execute。")
        }

        val guard = SandboxGuard(started + timeoutMs, maxInstructions, timeoutMs)
        SandboxContextFactory.setGuard(guard)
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
                    if (toolCalls > maxToolCalls) {
                        throwScriptError(
                            cx,
                            scope,
                            "本次脚本最多允许调用 " + maxToolCalls + " 次工具，已停止；请把批量任务拆成多次 code_execute，每次只做一小部分。",
                        )
                    }
                    guard.touch()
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
                    val outcome = try {
                        invoke(name, parsed)
                    } catch (error: Throwable) {
                        ToolOutcome("工具 " + name + " 调用异常：" + (error.message ?: "未知原因"), true)
                    }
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
                if (consoleTruncated) return
                val cap = maxOutputChars * 2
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
                    "（脚本执行完成，没有输出。需要结果时请用 return 返回，或在脚本里 console.log 需要的摘要。）",
                    false,
                    toolCalls,
                    elapsed,
                )
            }
            val limited = if (combined.length > maxOutputChars) {
                combined.take(maxOutputChars) +
                    "\n…（脚本输出已截断，原长 " + combined.length + " 字符，仅显示前 " + maxOutputChars +
                    " 字符；请在脚本里只打印或返回需要的摘要）"
            } else {
                combined
            }
            return CodeExecutionResult(limited, false, toolCalls, elapsed)
        } catch (error: Throwable) {
            return fail(formatFailure(error), toolCalls)
        } finally {
            SandboxContextFactory.setGuard(null)
            Context.exit()
        }
    }

    private fun formatFailure(error: Throwable): String {
        if (error is SandboxAbort) return error.message ?: "脚本执行被中止"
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

    private class SandboxGuard(
        val deadlineMs: Long,
        val maxInstructions: Int,
        val timeoutMs: Long,
    ) {
        var instructions: Int = 0
        fun touch() {
            if (System.currentTimeMillis() > deadlineMs) {
                throw SandboxAbort("脚本执行超时（超过 " + (timeoutMs / 1000).coerceAtLeast(1) + " 秒），请缩小处理范围或拆分脚本。")
            }
        }
    }

    private class SandboxAbort(message: String) : RuntimeException(message)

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
            guard.instructions += instructionCount
            if (guard.instructions > guard.maxInstructions) {
                throw SandboxAbort(
                    "脚本执行指令数超过上限（" + guard.maxInstructions + " 步），可能存在死循环；请简化脚本或拆分执行。",
                )
            }
            if (System.currentTimeMillis() > guard.deadlineMs) {
                throw SandboxAbort(
                    "脚本执行超时（超过 " + (guard.timeoutMs / 1000).coerceAtLeast(1) + " 秒），请缩小处理范围或拆分脚本。",
                )
            }
            if (Thread.currentThread().isInterrupted) {
                throw SandboxAbort("脚本执行已取消。")
            }
        }
    }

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