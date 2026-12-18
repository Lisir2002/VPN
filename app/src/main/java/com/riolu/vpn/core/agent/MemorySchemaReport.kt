package com.riolu.vpn.core.agent

/** 一张记忆表的列定义，来自 information_schema.columns 的只读查询 */
data class MemorySchemaColumn(
    val table: String,
    val name: String,
    val type: String,
    val nullable: Boolean,
    val defaultValue: String,
    val udt: String,
)

/** 一条索引定义，来自 pg_indexes 的只读查询 */
data class MemorySchemaIndex(
    val table: String,
    val name: String,
    val definition: String,
)

/** 一个已安装扩展及版本，来自 pg_extension 的只读查询 */
data class MemorySchemaExtension(
    val name: String,
    val version: String,
)

/** 向量列与类型修饰值，用于解析向量维度 */
data class MemorySchemaVector(
    val table: String,
    val column: String,
    val typmod: Int,
)

/**
 * 把 schema 只读查询取回的行整理成人读报告。
 *
 * 这里只做解析与排版，不执行任何 SQL；查询语句由 [MemorySql] 固定生成，
 * 不接收模型传入的表名、列名或 SQL 片段。
 */
object MemorySchemaReport {

    /** 解析列查询的 tab 分隔行；字段缺失或类型不符时返回 null */
    fun parseColumn(line: String): MemorySchemaColumn? {
        val parts = line.split('\t', limit = 6)
        if (parts.size < 6) return null
        return MemorySchemaColumn(
            table = parts[0],
            name = parts[1],
            type = parts[2],
            nullable = parts[3].equals("YES", ignoreCase = true),
            defaultValue = parts[4],
            udt = parts[5],
        )
    }

    /** 解析索引查询的 tab 分隔行 */
    fun parseIndex(line: String): MemorySchemaIndex? {
        val parts = line.split('\t', limit = 3)
        if (parts.size < 3) return null
        return MemorySchemaIndex(
            table = parts[0],
            name = parts[1],
            definition = parts[2],
        )
    }

    /** 解析扩展查询的 tab 分隔行 */
    fun parseExtension(line: String): MemorySchemaExtension? {
        val parts = line.split('\t', limit = 2)
        if (parts.size < 2) return null
        return MemorySchemaExtension(name = parts[0], version = parts[1])
    }

    /** 解析向量列查询的 tab 分隔行；typmod 不是整数时返回 null */
    fun parseVector(line: String): MemorySchemaVector? {
        val parts = line.split('\t', limit = 3)
        if (parts.size < 3) return null
        val typmod = parts[2].toIntOrNull() ?: return null
        return MemorySchemaVector(table = parts[0], column = parts[1], typmod = typmod)
    }

    /** 由 typmod 计算向量维度；vector 类型的 typmod 为维度加 4，无法解析时返回 null */
    fun vectorDimension(typmod: Int): Int? = if (typmod > 4) typmod - 4 else null

    /** 汇总成最终报告文本；任一分组为空时给出明确说明，不静默省略 */
    fun format(
        columns: List<MemorySchemaColumn>,
        indexes: List<MemorySchemaIndex>,
        extensions: List<MemorySchemaExtension>,
        vectors: List<MemorySchemaVector>,
    ): String = buildString {
        append("记忆库表结构（只读，来自 PostgreSQL 系统目录）：\n")
        val tables = columns.map { it.table }.distinct().ifEmpty { MemorySql.MEMORY_TABLES }
        tables.forEach { table ->
            append("\n【表 ").append(table).append("】\n")
            val tableColumns = columns.filter { it.table == table }
            if (tableColumns.isEmpty()) {
                append("（未读取到列定义）\n")
            } else {
                tableColumns.forEach { col ->
                    append("- ").append(col.name).append("：").append(displayType(col))
                    append("，").append(if (col.nullable) "可空" else "非空")
                    if (col.defaultValue.isNotBlank()) append("，默认 ").append(col.defaultValue)
                    append('\n')
                }
            }
            val tableIndexes = indexes.filter { it.table == table }
            if (tableIndexes.isNotEmpty()) {
                append("  索引：\n")
                tableIndexes.forEach { idx ->
                    append("  - ").append(idx.name).append("：").append(idx.definition).append('\n')
                }
            }
            val tableVectors = vectors.filter { it.table == table }
            tableVectors.forEach { vec ->
                val dim = vectorDimension(vec.typmod)
                append("  向量列 ").append(vec.column).append("：")
                if (dim != null) append("维度 ").append(dim) else append("维度未知")
                append('\n')
            }
        }
        append("\n已安装扩展：\n")
        if (extensions.isEmpty()) {
            append("（未读取到扩展列表）\n")
        } else {
            extensions.forEach { ext ->
                append("- ").append(ext.name).append(" 版本 ").append(ext.version).append('\n')
            }
        }
    }.trimEnd()

    private fun displayType(col: MemorySchemaColumn): String =
        if (col.udt.isNotBlank() && col.udt != col.type) col.udt else col.type
}
