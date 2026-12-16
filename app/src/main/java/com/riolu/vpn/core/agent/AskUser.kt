package com.riolu.vpn.core.agent

import org.json.JSONArray
import org.json.JSONObject

/** 用户可点选的一个选项 */
data class AskOption(
    val label: String,
    val description: String = "",
)

/** 一次向用户提出的问题 */
data class AskQuestion(
    val question: String,
    val header: String,
    val options: List<AskOption> = emptyList(),
    val multiSelect: Boolean = false,
)

/**
 * 向用户提问工具的入参校验与结果格式化。
 *
 * 模型一次最多问 4 个问题，每个问题最多 4 个选项；选项给定时要求互斥且标签不重复。
 * 没有选项时退化为自由填写，有选项时也始终允许用户填写自定义回答。
 */
object AskUser {

    const val MAX_QUESTIONS = 4
    const val MAX_OPTIONS = 4
    const val MAX_QUESTION_CHARS = 400
    const val MAX_HEADER_CHARS = 20
    const val MAX_LABEL_CHARS = 40
    const val MAX_DESCRIPTION_CHARS = 160

    fun parseQuestions(raw: JSONArray?): Pair<List<AskQuestion>?, String?> {
        if (raw == null || raw.length() == 0) return null to "questions 至少需要 1 个问题。"
        if (raw.length() > MAX_QUESTIONS) return null to "一次最多提问 $MAX_QUESTIONS 个问题。"
        val questions = mutableListOf<AskQuestion>()
        for (index in 0 until raw.length()) {
            val item = raw.optJSONObject(index)
                ?: return null to "第 ${index + 1} 个问题格式不对，应为对象。"
            val text = item.optString("question").trim()
            if (text.isEmpty()) return null to "第 ${index + 1} 个问题缺少 question 内容。"
            if (text.length > MAX_QUESTION_CHARS) {
                return null to "第 ${index + 1} 个问题过长，最多 $MAX_QUESTION_CHARS 字。"
            }
            val header = item.optString("header").trim().ifBlank { "问题 " + (index + 1) }
                .take(MAX_HEADER_CHARS)
            val multiSelect = item.optBoolean("multiSelect", false) || item.optBoolean("multi_select", false)
            val rawOptions = item.optJSONArray("options")
            val options = mutableListOf<AskOption>()
            if (rawOptions != null) {
                if (rawOptions.length() > MAX_OPTIONS) {
                    return null to "第 ${index + 1} 个问题选项过多，最多 $MAX_OPTIONS 个。"
                }
                val seen = mutableSetOf<String>()
                for (optionIndex in 0 until rawOptions.length()) {
                    val option = rawOptions.optJSONObject(optionIndex)
                        ?: return null to "第 ${index + 1} 个问题的第 ${optionIndex + 1} 个选项格式不对。"
                    val label = option.optString("label").trim()
                    if (label.isEmpty()) {
                        return null to "第 ${index + 1} 个问题的第 ${optionIndex + 1} 个选项缺少 label。"
                    }
                    if (label.length > MAX_LABEL_CHARS) {
                        return null to "选项「" + label.take(12) + "…」过长，最多 $MAX_LABEL_CHARS 字。"
                    }
                    if (!seen.add(label.lowercase())) {
                        return null to "第 ${index + 1} 个问题里选项「$label」重复了。"
                    }
                    val description = option.optString("description").trim().take(MAX_DESCRIPTION_CHARS)
                    options += AskOption(label = label, description = description)
                }
            }
            if (options.size == 1) {
                return null to "第 ${index + 1} 个问题只有一个选项；请给出 2-4 个有取舍的选项，或去掉 options 让用户自由填写。"
            }
            questions += AskQuestion(
                question = text,
                header = header,
                options = options,
                multiSelect = multiSelect && options.size > 1,
            )
        }
        return questions to null
    }

    /** 把用户的回答整理成给模型看的文本，保持问题顺序 */
    fun formatAnswers(questions: List<AskQuestion>, answers: Map<Int, String>): String {
        val builder = StringBuilder("用户已回答：")
        questions.forEachIndexed { index, question ->
            val answer = answers[index]?.trim().orEmpty().ifEmpty { "（未回答）" }
            builder.append('\n').append(index + 1).append(". ").append(question.question)
                .append("\n   回答：").append(answer)
        }
        return builder.toString()
    }
}