package com.riolu.vpn.core.agent

/**
 * 容器内文件路径的 glob 匹配。
 *
 * 支持 `*`、`?`、`**`、方括号字符类和 `{a,b}` 花括号展开；
 * 不含 `/` 的模式只匹配文件名（任意目录下的同名文件），含 `/` 的模式匹配相对路径。
 */
object ContainerGlob {

    class Matcher(pattern: String) {
        private val raw = pattern.trim().replace('\\', '/').removePrefix("./").removePrefix("/")
        private val hasSlash = raw.contains('/')
        private val regexes = expandBraces(raw).map { toRegex(it) }

        fun matches(path: String): Boolean {
            val normalized = path.replace('\\', '/').trimStart('/')
            val target = if (hasSlash) normalized else normalized.substringAfterLast('/')
            return regexes.any { it.matches(target) }
        }
    }

    fun matches(pattern: String, path: String): Boolean = Matcher(pattern).matches(path)

    private fun expandBraces(pattern: String): List<String> {
        val open = pattern.indexOf('{')
        if (open < 0) return listOf(pattern)
        val close = pattern.indexOf('}', open + 1)
        if (close < 0) return listOf(pattern)
        val inner = pattern.substring(open + 1, close)
        if (inner.isEmpty() || inner.contains('{') || inner.contains('}')) return listOf(pattern)
        val prefix = pattern.substring(0, open)
        val suffix = pattern.substring(close + 1)
        return inner.split(',').flatMap { option -> expandBraces(prefix + option + suffix) }.distinct()
    }

    private fun toRegex(pattern: String): Regex {
        val out = StringBuilder("^")
        var index = 0
        while (index < pattern.length) {
            val ch = pattern[index]
            when (ch) {
                '*' -> {
                    if (index + 1 < pattern.length && pattern[index + 1] == '*') {
                        while (index + 1 < pattern.length && pattern[index + 1] == '*') index++
                        if (index + 1 < pattern.length && pattern[index + 1] == '/') {
                            out.append("(?:.*/)?")
                            index++
                        } else {
                            out.append(".*")
                        }
                    } else {
                        out.append("[^/]*")
                    }
                }
                '?' -> out.append("[^/]")
                '[' -> {
                    val close = findClassEnd(pattern, index + 1)
                    if (close > index + 1) {
                        var body = pattern.substring(index + 1, close)
                        if (body.startsWith("!")) body = "^" + body.substring(1)
                        out.append('[').append(body.replace("\\", "\\\\")).append(']')
                        index = close
                    } else {
                        out.append("\\[")
                    }
                }
                else -> appendLiteral(out, ch)
            }
            index++
        }
        out.append('$')
        return Regex(out.toString())
    }

    private fun findClassEnd(pattern: String, start: Int): Int {
        var index = start
        if (index < pattern.length && (pattern[index] == '!' || pattern[index] == '^')) index++
        if (index < pattern.length && pattern[index] == ']') index++
        while (index < pattern.length) {
            if (pattern[index] == ']') return index
            index++
        }
        return -1
    }

    private fun appendLiteral(out: StringBuilder, ch: Char) {
        if (ch in "\\^$.|+(){}") out.append('\\')
        out.append(ch)
    }
}
