package com.riolu.vpn.core.agent

import org.json.JSONObject
import java.security.MessageDigest
import java.util.Locale

/** Code Mode 脚本执行结束后的状态分类 */
enum class CodeExecutionState {
    /** 脚本自然执行完成 */
    COMPLETED,

    /** 停滞或长时间本地计算，已挂起等待用户或模型接管 */
    SUSPENDED,

    /** 内存即将崩溃或递归爆栈的紧急自救中止 */
    RESOURCE_CRASH,

    /** 用户主动中止或外部取消 */
    ABORTED,

    /** 脚本语法、参数或运行错误 */
    FAILED,
}

/** 一次已落账的宿主工具调用，用于阶段续跑时跳过重复副作用 */
data class CodeStageEntry(
    val index: Int,
    val tool: String,
    val args: String,
    val outcome: String,
    val isError: Boolean,
    val sideEffect: Boolean,
)

/** 阶段账本记录：同一 stage 续跑时，已成功落账的调用直接回放，不再重复执行 */
data class CodeStageRecord(
    val stageId: String,
    val scriptHash: String,
    val status: String,
    val entries: List<CodeStageEntry> = emptyList(),
    val finalOutput: String = "",
    val updatedAt: Long = 0L,
)

/** 阶段账本持久化接口；测试用内存实现，宿主侧落到会话 scratch 目录 */
interface CodeStageStore {
    fun load(stageId: String): CodeStageRecord?
    fun save(record: CodeStageRecord)
}

/** 内存版阶段账本存储，便于单测与临时会话使用 */
class InMemoryCodeStageStore : CodeStageStore {
    private val records = mutableMapOf<String, CodeStageRecord>()

    override fun load(stageId: String): CodeStageRecord? = records[stageId]

    override fun save(record: CodeStageRecord) {
        records[record.stageId] = record
    }
}

/** 最近一次工具动作的证据记录 */
data class CodeActionRecord(
    val index: Int,
    val tool: String,
    val argsSummary: String,
    val outcomeSummary: String,
    val isStateChange: Boolean,
    val repeatedCount: Int,
    val resultIsError: Boolean,
)

/** 挂起证据包：停滞/长计算/崩溃时回给审批与模型决策 */
data class CodeEvidencePack(
    val reason: String,
    val reasonCode: String,
    val elapsedMs: Long,
    val lastProgressMs: Long,
    val actions: List<CodeActionRecord>,
    val repeatedCalls: Int,
    val outputTail: String,
    val codeSnippet: String,
    val message: String,
)

/**
 * Code Mode 进展追踪器。
 *
 * 不做日常配额拦截：只记录工具调用、结果增量、状态变更与重复指纹，
 * 供看门狗判断是「无有效进展停滞」还是「纯本地计算长时间运行」。
 * 判定保守：先给宽限起步时间；参数或结果有变化视为推进；
 * 相同空结果、相同报错、相同参数重复调用不算进展。
 */
class CodeProgressTracker(
    private val stallMs: Long = 18_000L,
    private val longComputeMs: Long = 60_000L,
    private val graceMs: Long = 5_000L,
    private val maxActions: Int = 12,
    private val nowMillis: () -> Long = { System.currentTimeMillis() },
) {
    private val startedAt = nowMillis()
    private var lastProgressAt = startedAt
    private val fingerprints = mutableMapOf<String, Int>()
    private val actions = mutableListOf<CodeActionRecord>()
    private val outputTail = StringBuilder()

    var toolCalls: Int = 0
        private set

    var stateChanges: Int = 0
        private set

    /** 脚本控制台输出尾部；只用于证据包展示，不据此中止执行 */
    fun recordOutput(text: String) {
        if (text.isBlank()) return
        outputTail.append(text)
        if (outputTail.length > TAIL_CAP) {
            outputTail.delete(0, outputTail.length - TAIL_CAP)
        }
    }

    /** 记录一次宿主工具调用，返回本次调用是否带来有效进展 */
    fun recordCall(
        tool: String,
        args: JSONObject,
        outcome: ToolOutcome,
        isStateChange: Boolean,
    ): Boolean {
        toolCalls++
        val argsSummary = canonicalArgs(args)
        val outcomeSummary = outcome.output.take(OUTCOME_SUMMARY_CAP)
        val repeatKey = tool + "|" + argsSummary + "|" +
            (if (outcome.isError) "ERR:" else "OK:") + outcomeSummary
        val repeatedCount = fingerprints[repeatKey] ?: 0
        fingerprints[repeatKey] = repeatedCount + 1

        val hasNewData = !outcome.isError && outcome.output.trim().isNotEmpty()
        val progressed = repeatedCount == 0 && (hasNewData || isStateChange)
        if (progressed) {
            lastProgressAt = nowMillis()
            if (isStateChange) stateChanges++
        }
        actions.add(
            CodeActionRecord(
                index = actions.size,
                tool = tool,
                argsSummary = argsSummary,
                outcomeSummary = outcomeSummary,
                isStateChange = isStateChange,
                repeatedCount = repeatedCount,
                resultIsError = outcome.isError,
            ),
        )
        if (actions.size > maxActions) actions.removeAt(0)
        return progressed
    }

    /** 当前是否应该挂起；null 表示仍在正常推进或尚在宽限起步期 */
    fun reasonAt(): CodeProgressReason? {
        val now = nowMillis()
        val elapsed = now - startedAt
        if (toolCalls == 0 && elapsed >= longComputeMs) return CodeProgressReason.LONG_COMPUTE
        if (elapsed >= graceMs && now - lastProgressAt >= stallMs) return CodeProgressReason.STALL
        return null
    }

    fun evidence(
        reason: CodeProgressReason,
        code: String,
        message: String,
    ): CodeEvidencePack {
        val now = nowMillis()
        val repeatedCalls = fingerprints.values.filter { it > 1 }.sumOf { it - 1 }
        return CodeEvidencePack(
            reason = reason.label,
            reasonCode = reason.name,
            elapsedMs = now - startedAt,
            lastProgressMs = now - lastProgressAt,
            actions = actions.toList(),
            repeatedCalls = repeatedCalls,
            outputTail = outputTail.toString().trim(),
            codeSnippet = code.trim().take(CODE_SNIPPET_CAP),
            message = message,
        )
    }

    /** 挂起后继续执行时重置停滞计时，但保留已落账的动作证据 */
    fun resetForResume() {
        lastProgressAt = nowMillis()
    }

    companion object {
        private const val TAIL_CAP = 1_200
        private const val OUTCOME_SUMMARY_CAP = 120
        private const val CODE_SNIPPET_CAP = 1_200

        fun canonicalArgs(args: JSONObject): String {
            val keys = args.keys().asSequence().toList().sorted()
            return keys.joinToString("|") { key ->
                key + "=" + args.opt(key)?.toString().orEmpty()
            }
        }

        fun scriptHash(code: String): String {
            val digest = MessageDigest.getInstance("SHA-256")
            val bytes = digest.digest(code.toByteArray(Charsets.UTF_8))
            return bytes.joinToString("") { byte -> "%02x".format(byte) }
        }
    }
}

/** 停滞/长任务判定分类 */
enum class CodeProgressReason(val label: String) {
    STALL("停滞挂起"),
    LONG_COMPUTE("长时间本地计算"),
    RESOURCE_CRASH("资源崩溃自救"),
    ABORTED("用户中止"),
}

/**
 * 阶段账本：把已完成的工具调用、参数、结果与副作用落账；
 * 续跑时相同工具相同参数直接回放结果，避免重复写入或重复触发副作用。
 */
class CodeStageLedger(
    private val store: CodeStageStore,
    val stageId: String,
    private val scriptHash: String,
) {
    var record: CodeStageRecord = loadRecord()
        private set

    private fun loadRecord(): CodeStageRecord {
        val existing = store.load(stageId) ?: return emptyRecord()
        if (existing.scriptHash != scriptHash) return emptyRecord()
        return existing
    }

    private fun emptyRecord() = CodeStageRecord(
        stageId = stageId,
        scriptHash = scriptHash,
        status = STATUS_RUNNING,
        updatedAt = System.currentTimeMillis(),
    )

    /** 已落账且参数一致的成功调用直接回放；失败调用允许续跑时重试，未命中返回 null */
    fun replay(tool: String, args: JSONObject): ToolOutcome? {
        val argsSummary = CodeProgressTracker.canonicalArgs(args)
        val entry = record.entries.firstOrNull { it.tool == tool && it.args == argsSummary && !it.isError }
            ?: return null
        return ToolOutcome(entry.outcome, entry.isError)
    }

    fun recordEntry(tool: String, args: JSONObject, outcome: ToolOutcome, sideEffect: Boolean) {
        val entry = CodeStageEntry(
            index = record.entries.size,
            tool = tool,
            args = CodeProgressTracker.canonicalArgs(args),
            outcome = outcome.output.take(4_000),
            isError = outcome.isError,
            sideEffect = sideEffect,
        )
        record = record.copy(
            entries = record.entries + entry,
            status = STATUS_RUNNING,
            updatedAt = System.currentTimeMillis(),
        )
        persist()
    }

    fun complete(finalOutput: String) {
        record = record.copy(
            status = STATUS_COMPLETED,
            finalOutput = finalOutput,
            updatedAt = System.currentTimeMillis(),
        )
        persist()
    }

    fun suspend() {
        record = record.copy(status = STATUS_SUSPENDED, updatedAt = System.currentTimeMillis())
        persist()
    }

    fun abort() {
        record = record.copy(status = STATUS_ABORTED, updatedAt = System.currentTimeMillis())
        persist()
    }

    /** 同一阶段脚本未变化且已完成，直接复用最终结果 */
    fun completedReplayOutput(): String? =
        if (record.status == STATUS_COMPLETED && record.finalOutput.isNotBlank()) record.finalOutput else null

    private fun persist() = runCatching { store.save(record) }

    companion object {
        const val STATUS_RUNNING = "running"
        const val STATUS_SUSPENDED = "suspended"
        const val STATUS_COMPLETED = "completed"
        const val STATUS_ABORTED = "aborted"
    }
}
