package com.riolu.vpn.core.model

/**
 * 把模型常见的 LaTeX 写法整理成 JLatexMath 稳定支持的形式。
 *
 * 只做无副作用的别名替换与元信息清理，不改变公式语义；
 * 解析失败时渲染层仍会退回原始 LaTeX，避免整段内容消失。
 */
object LatexSupport {

    private val dfrac = Regex("""\\[dt]frac(?![a-zA-Z])""")
    private val operatorname = Regex("""\\operatorname\{([^{}]*)\}""")
    private val tag = Regex("""\\tag\*?\{([^{}]*)\}""")
    private val label = Regex("""\\label\{[^{}]*\}""")
    private val nonumber = Regex("""\\(?:nonumber|notag)(?![a-zA-Z])""")

    fun normalize(source: String): String {
        var text = source.trim()
            .removePrefix("$$").removeSuffix("$$")
            .removePrefix("\\[").removeSuffix("\\]")
            .removePrefix("\\(").removeSuffix("\\)")
            .trim()
        if (text.isEmpty()) return text
        text = dfrac.replace(text) { "\\frac" }
        text = operatorname.replace(text) { match -> "\\mathrm{" + match.groupValues[1] + "}" }
        text = tag.replace(text) { match -> "\\quad (" + match.groupValues[1] + ")" }
        text = label.replace(text, "")
        text = nonumber.replace(text, "")
        return text.trim()
    }
}
