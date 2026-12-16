package com.riolu.vpn.core.agent

import java.security.MessageDigest
import kotlin.math.sqrt

/**
 * 记忆库使用的轻量文本向量。
 *
 * 不依赖外部嵌入接口：把中文二元组、英文单词和字符三元组哈希到固定维度，
 * 再做 L2 归一化，得到可用于 pgvector 余弦距离检索的确定性向量。
 */
object MemoryVector {
    const val DIMENSIONS = 256

    fun embed(text: String): FloatArray {
        val vector = FloatArray(DIMENSIONS)
        val normalized = text.lowercase().trim()
        if (normalized.isEmpty()) return vector
        val tokens = mutableListOf<String>()
        val word = StringBuilder()
        normalized.forEach { ch ->
            if (ch.isLetterOrDigit() && ch.code < 128) {
                word.append(ch)
            } else if (word.isNotEmpty()) {
                tokens += word.toString()
                word.setLength(0)
            }
            if (ch.code in 0x4E00..0x9FFF) {
                tokens += ch.toString()
            }
        }
        if (word.isNotEmpty()) tokens += word.toString()
        for (i in 0 until normalized.length - 1) {
            val pair = normalized.substring(i, i + 2)
            if (pair.any { it.code >= 0x4E00 && it.code <= 0x9FFF } || pair.all { it.isLetterOrDigit() }) {
                tokens += pair
            }
        }
        tokens.forEach { token ->
            addToken(vector, "w:" + token, 1.0f)
        }
        for (i in 0 until normalized.length - 2) {
            val tri = normalized.substring(i, i + 3)
            if (tri.none { it.isWhitespace() }) addToken(vector, "c:" + tri, 0.35f)
        }
        var sum = 0.0
        for (value in vector) sum += value.toDouble() * value
        val length = sqrt(sum).toFloat()
        if (length > 0f) {
            for (i in vector.indices) vector[i] /= length
        }
        return vector
    }

    fun literal(text: String): String = literal(embed(text))

    fun literal(vector: FloatArray): String {
        val builder = StringBuilder(vector.size * 8 + 2)
        builder.append('[')
        vector.forEachIndexed { index, value ->
            if (index > 0) builder.append(',')
            builder.append(String.format(java.util.Locale.US, "%.6f", value))
        }
        builder.append(']')
        return builder.toString()
    }

    private fun addToken(vector: FloatArray, token: String, weight: Float) {
        val digest = MessageDigest.getInstance("SHA-256").digest(token.toByteArray(Charsets.UTF_8))
        val first = ((digest[0].toInt() and 0xFF) shl 8) or (digest[1].toInt() and 0xFF)
        val sign = if ((digest[2].toInt() and 1) == 0) 1f else -1f
        vector[first % DIMENSIONS] += sign * weight
    }
}
