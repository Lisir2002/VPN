package com.riolu.vpn.core.agent.multimodal

/**
 * 切片台账：根据切片存储记录汇总某一切分计划已返回的块与尚未返回的块。
 *
 * 这里只统计工具历史返回过的块，不代表这些块的图像仍留在模型当前请求的上下文里；
 * 是否仍在上下文由请求级预算清单给出。
 */
data class SliceCoverage(
    val totalBlocks: Int,
    val delivered: List<Int>,
    val missing: List<Int>,
) {
    val deliveredRanges: String get() = SliceLedger.ranges(delivered)
    val missingRanges: String get() = SliceLedger.ranges(missing)
    val complete: Boolean get() = missing.isEmpty()
}

object SliceLedger {

    /** 汇总 1..totalBlocks 中哪些块已返回；越界或非正的块号会被忽略 */
    fun coverage(totalBlocks: Int, deliveredIndices: Collection<Int>): SliceCoverage {
        if (totalBlocks <= 0) return SliceCoverage(0, emptyList(), emptyList())
        val delivered = deliveredIndices.asSequence()
            .filter { it in 1..totalBlocks }
            .distinct()
            .sorted()
            .toList()
        val deliveredSet = delivered.toSet()
        val missing = (1..totalBlocks).filter { it !in deliveredSet }
        return SliceCoverage(totalBlocks, delivered, missing)
    }

    /** 把块号压缩成人类可读区间，例如 [1,2,3,7,8] -> "1-3、7-8"；空集合返回 "无" */
    fun ranges(indices: Collection<Int>): String {
        val sorted = indices.distinct().sorted()
        if (sorted.isEmpty()) return "无"
        val parts = mutableListOf<String>()
        var start = sorted.first()
        var prev = start
        for (index in sorted.drop(1)) {
            if (index == prev + 1) {
                prev = index
            } else {
                parts += if (start == prev) "$start" else "$start-$prev"
                start = index
                prev = index
            }
        }
        parts += if (start == prev) "$start" else "$start-$prev"
        return parts.joinToString("、")
    }
}
