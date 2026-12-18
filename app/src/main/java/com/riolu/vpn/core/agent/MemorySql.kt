package com.riolu.vpn.core.agent

import java.util.Locale

/**
 * 记忆库 SQL 生成器。
 *
 * 把作用域过滤、作用域内合并、级联清理与全局提升审批队列的语句集中在这里，
 * 便于宿主执行与单测直接校验 SQL 的作用域条件。
 */
object MemorySql {

    /** 受管记忆表清单；schema 只读查询只覆盖这两张表 */
    val MEMORY_TABLES = listOf("riolu_memories", "riolu_memory_promotions")

    private fun lit(value: String): String = "'" + value.replace("'", "''") + "'"

    /** 两张记忆表的列定义：类型、可空性、默认值与用户自定义类型 */
    fun schemaColumns(): String {
        val tables = MEMORY_TABLES.joinToString(", ") { lit(it) }
        return "SELECT c.table_name, c.column_name, c.data_type, c.is_nullable, " +
            "COALESCE(c.column_default, ''), c.udt_name " +
            "FROM information_schema.columns c " +
            "WHERE c.table_name IN ($tables) " +
            "ORDER BY c.table_name, c.ordinal_position;"
    }

    /** 两张记忆表上的索引定义 */
    fun schemaIndexes(): String {
        val tables = MEMORY_TABLES.joinToString(", ") { lit(it) }
        return "SELECT i.tablename, i.indexname, i.indexdef FROM pg_indexes i " +
            "WHERE i.tablename IN ($tables) ORDER BY i.tablename, i.indexname;"
    }

    /** 数据库已安装扩展及版本，用于确认 pgvector 可用 */
    fun schemaExtensions(): String =
        "SELECT e.extname, e.extversion FROM pg_extension e ORDER BY e.extname;"

    /** 向量列的类型修饰值，用于解析向量维度（typmod = 维度 + 4） */
    fun schemaVectorColumns(): String {
        val tables = MEMORY_TABLES.joinToString(", ") { lit(it) }
        return "SELECT t.relname, a.attname, a.atttypmod FROM pg_attribute a " +
            "JOIN pg_class t ON t.oid = a.attrelid " +
            "WHERE t.relname IN ($tables) AND NOT a.attisdropped " +
            "AND a.atttypid = 'vector'::regtype ORDER BY t.relname, a.attname;"
    }

    private fun cleanContent(content: String): String =
        "replace(replace(replace(content, E'\\t', ' '), chr(10), ' '), chr(13), ' ')"

    /** 单条记忆写入：只在同一作用域内按指纹或高相似度合并强化，否则插入新记录 */
    fun store(
        text: String,
        kind: String,
        importance: Double,
        workspaceId: String,
        scope: MemoryScope,
        scopeKey: String,
        parentWorkspaceId: String = "",
        promotedFrom: String = "",
    ): String {
        val litText = lit(text)
        val keyLit = lit(scopeKey)
        val parentLit = lit(parentWorkspaceId)
        val promotedLit = lit(promotedFrom)
        val workspaceLit = lit(workspaceId)
        val vec = MemoryVector.literal(text)
        val hash = MemoryRanking.contentHash(text)
        val imp = String.format(Locale.US, "%.3f", importance.coerceIn(0.1, 1.0))
        val scopeLit = lit(scope.wire)
        val kindLit = lit(kind)
        return """
            WITH candidate AS (
              SELECT id, sim FROM (
                (SELECT id, (1 - (embedding <=> '$vec'::vector))::float8 AS sim
                   FROM riolu_memories
                  WHERE active AND scope = $scopeLit AND scope_key = $keyLit
                  ORDER BY embedding <=> '$vec'::vector LIMIT 3)
                UNION
                (SELECT id, 1.0::float8 AS sim FROM riolu_memories
                  WHERE active AND scope = $scopeLit AND scope_key = $keyLit AND content_hash = '$hash' LIMIT 1)
              ) c LIMIT 4
            ),
            updated AS (
              UPDATE riolu_memories m
                 SET content = CASE WHEN char_length($litText) > char_length(m.content) THEN $litText ELSE m.content END,
                     embedding = CASE WHEN char_length($litText) > char_length(m.content) THEN '$vec'::vector ELSE m.embedding END,
                     content_hash = CASE WHEN char_length($litText) > char_length(m.content) THEN '$hash' ELSE m.content_hash END,
                     kind = CASE WHEN char_length($litText) > char_length(m.content) THEN $kindLit ELSE m.kind END,
                     importance = LEAST(1.0, GREATEST(m.importance, $imp) + 0.05),
                     promoted_from = CASE WHEN $promotedLit <> '' THEN $promotedLit ELSE m.promoted_from END,
                     access_count = m.access_count + 1,
                     last_accessed = now(),
                     updated_at = now()
                FROM candidate c
               WHERE m.id = c.id AND (m.content_hash = '$hash' OR c.sim >= 0.94)
            RETURNING m.id
            ),
            inserted AS (
              INSERT INTO riolu_memories(
                content, embedding, kind, importance, content_hash, workspace_id,
                scope, scope_key, parent_workspace_id, promoted_from
              )
              SELECT $litText, '$vec'::vector, $kindLit, $imp, '$hash', $workspaceLit,
                     $scopeLit, $keyLit, NULLIF($parentLit, ''), $promotedLit
               WHERE NOT EXISTS (SELECT 1 FROM updated)
            RETURNING id
            )
            SELECT id || E'\t' || 'merged' AS info FROM updated
            UNION ALL
            SELECT id || E'\t' || 'inserted' AS info FROM inserted;
        """.trimIndent()
    }

    private fun pool(
        scope: MemoryScope,
        vectorLiteral: String,
        kindFilter: String,
        limit: Int,
        scopeWhere: String,
    ): String {
        val kindSql = if (kindFilter.isEmpty()) "" else " AND kind = ${lit(kindFilter)}"
        return """
            (SELECT '${scope.wire}', id, round((1 - (embedding <=> '$vectorLiteral'::vector))::numeric, 4), kind,
                    round(importance::numeric, 2),
                    round((extract(epoch from created_at) * 1000)::numeric)::bigint,
                    round((extract(epoch from last_accessed) * 1000)::numeric)::bigint,
                    access_count, ${cleanContent("content")}
               FROM riolu_memories
              WHERE active AND scope = '${scope.wire}' AND $scopeWhere$kindSql
              ORDER BY embedding <=> '$vectorLiteral'::vector
              LIMIT $limit)
        """.trimIndent()
    }

    /** 三腿分池检索：对话池、工作区池、全局池各自限额，硬过滤跨工作区/跨对话记忆 */
    fun search(
        vectorLiteral: String,
        kindFilter: String,
        workspaceId: String,
        conversationId: String,
    ): String {
        val wsLit = lit(workspaceId)
        val pools = mutableListOf<String>()
        if (conversationId.isNotBlank()) {
            pools += pool(
                scope = MemoryScope.CONVERSATION,
                vectorLiteral = vectorLiteral,
                kindFilter = kindFilter,
                limit = MemoryTierPolicy.candidateLimit(MemoryScope.CONVERSATION),
                scopeWhere = "scope_key = ${lit(conversationId)} AND parent_workspace_id = $wsLit",
            )
        }
        pools += pool(
            scope = MemoryScope.WORKSPACE,
            vectorLiteral = vectorLiteral,
            kindFilter = kindFilter,
            limit = MemoryTierPolicy.candidateLimit(MemoryScope.WORKSPACE),
            scopeWhere = "scope_key = $wsLit",
        )
        pools += pool(
            scope = MemoryScope.GLOBAL,
            vectorLiteral = vectorLiteral,
            kindFilter = kindFilter,
            limit = MemoryTierPolicy.candidateLimit(MemoryScope.GLOBAL),
            scopeWhere = "scope_key = ${lit(MemoryScope.GLOBAL_KEY)}",
        )
        return pools.joinToString("\nUNION ALL\n") + ";"
    }

    /** 当前上下文可见的最近记忆：当前对话级、当前工作区级与全局级 */
    fun recent(workspaceId: String, conversationId: String, count: Int): String {
        val wsLit = lit(workspaceId)
        val convPart = if (conversationId.isBlank()) {
            ""
        } else {
            " OR (scope = 'conversation' AND scope_key = ${lit(conversationId)} AND parent_workspace_id = $wsLit)"
        }
        return "SELECT scope, id, round(extract(epoch from created_at))::bigint, kind, round(importance::numeric, 2), " +
            "${cleanContent("content")} FROM riolu_memories " +
            "WHERE active AND ((scope = 'workspace' AND scope_key = $wsLit)$convPart OR scope = 'global') " +
            "ORDER BY id DESC LIMIT $count;"
    }

    /** 删除单条记忆：只能删当前工作区/当前对话/全局，不能触碰其他工作区 */
    fun delete(id: Long, workspaceId: String, conversationId: String): String {
        val wsLit = lit(workspaceId)
        val convPart = if (conversationId.isBlank()) {
            ""
        } else {
            " OR (scope = 'conversation' AND scope_key = ${lit(conversationId)} AND parent_workspace_id = $wsLit)"
        }
        return "DELETE FROM riolu_memories WHERE id = $id AND " +
            "(scope = 'global' OR (scope = 'workspace' AND scope_key = $wsLit)$convPart) RETURNING id;"
    }

    /** 状态统计：各级有效条数、当前上下文可见条数与待审批全局提升数 */
    fun status(workspaceId: String, conversationId: String): String {
        val wsLit = lit(workspaceId)
        val convLit = lit(conversationId)
        return "SELECT " +
            "(SELECT count(*) FROM riolu_memories WHERE active AND scope = 'conversation' AND scope_key = $convLit AND parent_workspace_id = $wsLit), " +
            "(SELECT count(*) FROM riolu_memories WHERE active AND scope = 'workspace' AND scope_key = $wsLit), " +
            "(SELECT count(*) FROM riolu_memories WHERE active AND scope = 'global'), " +
            "(SELECT count(*) FROM riolu_memory_promotions WHERE status = 'pending' AND target_scope = 'global'), " +
            "(SELECT count(*) FROM riolu_memories WHERE active AND ((scope = 'workspace' AND scope_key = $wsLit)" +
            (if (conversationId.isBlank()) "" else " OR (scope = 'conversation' AND scope_key = $convLit AND parent_workspace_id = $wsLit)") +
            " OR scope = 'global'));"
    }

    /** 待审批的全局提升候选列表 */
    fun pendingPromotions(count: Int): String =
        "SELECT id, kind, round(importance::numeric, 2), round(extract(epoch from created_at))::bigint, " +
            "${cleanContent("content")} FROM riolu_memory_promotions " +
            "WHERE status = 'pending' AND target_scope = 'global' ORDER BY id DESC LIMIT $count;"

    /** 全局级草稿进入待审批队列，同一内容已有待审批项时不重复入队 */
    fun queuePromotion(
        content: String,
        kind: String,
        importance: Double,
        conversationId: String,
        promotedFrom: String,
    ): String {
        val litText = lit(content)
        val kindLit = lit(kind)
        val imp = String.format(Locale.US, "%.3f", importance.coerceIn(0.1, 1.0))
        val hash = MemoryRanking.contentHash(content)
        val convLit = lit(conversationId)
        val fromLit = lit(promotedFrom.ifBlank { if (conversationId.isNotBlank()) "conversation:$conversationId" else "" })
        return """
            WITH ins AS (
              INSERT INTO riolu_memory_promotions(
                content, kind, importance, content_hash, target_scope, source_conversation_id, promoted_from
              )
              SELECT $litText, $kindLit, $imp, '$hash', 'global', $convLit, $fromLit
               WHERE NOT EXISTS (
                 SELECT 1 FROM riolu_memory_promotions
                  WHERE status = 'pending' AND target_scope = 'global' AND content_hash = '$hash'
               )
              RETURNING id
            )
            SELECT 'queued' AS info FROM ins
            UNION ALL
            SELECT 'pending_duplicate' WHERE NOT EXISTS (SELECT 1 FROM ins);
        """.trimIndent()
    }

    /** 读取一条待审批提升的完整内容 */
    fun promotionRow(id: Long): String =
        "SELECT id, kind, round(importance::numeric, 2), content_hash, promoted_from, " +
            "${cleanContent("content")} FROM riolu_memory_promotions " +
            "WHERE id = $id AND status = 'pending' AND target_scope = 'global' LIMIT 1;"

    /** 更新待审批提升的处理结果：approved / local / rejected */
    fun updatePromotionStatus(id: Long, status: String): String =
        "UPDATE riolu_memory_promotions SET status = ${lit(status)}, decided_at = now() " +
            "WHERE id = $id AND status = 'pending' RETURNING id;"

    /** 删除工作区：清理工作区级 + 其下所有对话级，不触碰全局记忆 */
    fun purgeWorkspace(workspaceId: String): String {
        val wsLit = lit(workspaceId)
        return "DELETE FROM riolu_memories WHERE " +
            "(scope = 'workspace' AND scope_key = $wsLit) " +
            "OR (scope = 'conversation' AND parent_workspace_id = $wsLit) " +
            "OR (workspace_id = $wsLit AND scope = 'workspace');"
    }

    /** 删除对话：只清除该对话的对话级记忆，不触碰工作区级与全局级 */
    fun purgeConversation(conversationId: String, workspaceId: String): String {
        val convLit = lit(conversationId)
        val wsLit = lit(workspaceId)
        return "DELETE FROM riolu_memories WHERE scope = 'conversation' " +
            "AND scope_key = $convLit AND parent_workspace_id = $wsLit;"
    }

    /** 读取当前对话的对话级记忆，供删除前提炼提升 */
    fun conversationMemories(conversationId: String, workspaceId: String, limit: Int = 40): String {
        val convLit = lit(conversationId)
        val wsLit = lit(workspaceId)
        return "SELECT id, kind, round(importance::numeric, 2), ${cleanContent("content")} " +
            "FROM riolu_memories WHERE active AND scope = 'conversation' " +
            "AND scope_key = $convLit AND parent_workspace_id = $wsLit ORDER BY id DESC LIMIT $limit;"
    }
}