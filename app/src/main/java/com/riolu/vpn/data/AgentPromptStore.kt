package com.riolu.vpn.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Agent 自定义指令的本机存储。
 *
 * 指令作为动态上下文注入系统提示词，只补充用户偏好与工作习惯，
 * 不能覆盖内置安全边界；内容截断到 [MAX_CHARS]，避免把提示词撑得过大。
 */
class AgentPromptStore(context: Context) {

    private val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val _instructions = MutableStateFlow(read())
    val instructions: StateFlow<String> = _instructions.asStateFlow()

    fun current(): String = _instructions.value

    @Synchronized
    fun save(text: String) {
        val clipped = text.trim().take(MAX_CHARS)
        prefs.edit().putString(KEY_INSTRUCTIONS, clipped).apply()
        _instructions.value = clipped
    }

    private fun read(): String =
        prefs.getString(KEY_INSTRUCTIONS, "").orEmpty().trim().take(MAX_CHARS)

    companion object {
        const val MAX_CHARS = 2000
        private const val PREFS = "riolu_agent_prompt"
        private const val KEY_INSTRUCTIONS = "user_instructions"
    }
}