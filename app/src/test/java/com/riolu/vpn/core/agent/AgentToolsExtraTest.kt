package com.riolu.vpn.core.agent

import com.riolu.vpn.linux.ContainerProvision
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentToolsExtraTest {

    @Test
    fun 向量维度固定且相关文本相似度更高() {
        val query = MemoryVector.embed("我喜欢喝美式咖啡")
        val related = MemoryVector.embed("用户喜欢每天早上喝一杯美式咖啡")
        val unrelated = MemoryVector.embed("Alpine Linux 软件包管理")
        assertEquals(MemoryVector.DIMENSIONS, query.size)
        assertTrue(cosine(query, related) > cosine(query, unrelated))
        assertTrue(MemoryVector.literal(query).startsWith("["))
        assertTrue(MemoryVector.literal(query).endsWith("]"))
    }

    @Test
    fun 必应RSS解析标题链接与转义实体() {
        val xml = """
            <rss><channel><item>
              <title>Alpine &amp; Linux 指南</title>
              <link>https://www.alpinelinux.org/</link>
              <description>轻量 &lt;容器&gt; 系统</description>
            </item><item>
              <title>第二篇</title><link>https://example.com/2</link><description>摘要</description>
            </item></channel></rss>
        """.trimIndent()
        val hits = WebSearchParser.parseBingRss(xml, 5)
        assertEquals(2, hits.size)
        assertEquals("Alpine & Linux 指南", hits[0].title)
        assertEquals("https://www.alpinelinux.org/", hits[0].url)
        assertEquals("轻量 <容器> 系统", hits[0].snippet)
    }

    @Test
    fun 必应HTML解析结果块() {
        val html = """
            <ol id="b_results">
              <li class="b_algo"><h2><a href="https://example.com/a">示例 <strong>标题</strong></a></h2>
              <div class="b_caption"><p>这是摘要 &amp; 说明</p></div></li>
            </ol>
        """.trimIndent()
        val hits = WebSearchParser.parseBingHtml(html, 5)
        assertEquals(1, hits.size)
        assertEquals("示例 标题", hits[0].title)
        assertEquals("这是摘要 & 说明", hits[0].snippet)
    }

    @Test
    fun GitHub仓库解析包含星标与语言() {
        val json = """
            {"items":[{"full_name":"proot-me/proot","html_url":"https://github.com/proot-me/proot",
            "stargazers_count":2300,"language":"C","description":"chroot without root"}]}
        """.trimIndent()
        val hits = WebSearchParser.parseGitHub(json, 5)
        assertEquals(1, hits.size)
        assertEquals("proot-me/proot", hits[0].title)
        assertTrue(hits[0].snippet.contains("2.3k"))
        assertTrue(hits[0].snippet.contains("C"))
    }

    @Test
    fun 抖音混淆页不产生伪结果() {
        val html = "<html><script>var glb;(glb=\"undefined\"==typeof window?global:window)._\$jsvmprt=function(){};</script></html>"
        assertTrue(WebSearchParser.parseDouyinHtml(html, 5).isEmpty())
    }

    @Test
    fun 容器初始化脚本包含PostgreSQL与向量扩展() {
        val pkg = ContainerProvision.packageScript(10123)
        assertTrue(pkg.contains("postgresql19"))
        assertTrue(pkg.contains("postgresql-pgvector"))
        assertTrue(pkg.contains("curl"))
        assertTrue(pkg.contains(":x:10123:"))
        assertTrue(pkg.contains("set -o pipefail"))
        assertTrue(pkg.contains("--timeout 60"))
        assertTrue(pkg.contains("--cache-dir /var/lib/riolu/apk-cache"))
        assertTrue(pkg.contains("tee -a /var/lib/riolu/apk.log"))
        val mirror = ContainerProvision.mirrorScript()
        assertTrue(mirror.contains("/community/"))
        val official = ContainerProvision.officialRepositoriesScript()
        assertTrue(official.contains(ContainerProvision.OFFICIAL_REPOS))
        val init = ContainerProvision.databaseInitScript("1.0.0")
        assertTrue(init.contains("initdb"))
        assertTrue(init.contains("/usr/lib/riolu") == false)
        assertTrue(init.contains("pg_ctl -D \"/var/lib/riolu/pgdata\" status"))
        assertTrue(init.contains("/var/lib/riolu/.runtime"))
        assertTrue(init.contains("printf '%s\\n' '1.0.0'"))
        assertTrue(ContainerProvision.BUNDLED_PG_MAJOR == 19)
        assertTrue(init.contains("CREATE EXTENSION IF NOT EXISTS vector"))
        assertTrue(ContainerProvision.SCHEMA_VERSION == 4)
        assertTrue(init.contains("ADD COLUMN IF NOT EXISTS kind"))
        assertTrue(init.contains("ADD COLUMN IF NOT EXISTS workspace_id"))
        assertTrue(init.contains("ADD COLUMN IF NOT EXISTS scope"))
        assertTrue(init.contains("ADD COLUMN IF NOT EXISTS scope_key"))
        assertTrue(init.contains("ADD COLUMN IF NOT EXISTS parent_workspace_id"))
        assertTrue(init.contains("ADD COLUMN IF NOT EXISTS promoted_from"))
        assertTrue(init.contains("riolu_memory_promotions"))
        assertTrue(init.contains("scope_key = workspace_id"))
        assertTrue(init.contains("riolu_memories_scope_idx"))
        assertTrue(init.contains("content_hash"))
        assertTrue(init.contains("m = 16, ef_construction = 128"))
        val queryScript = ContainerProvision.queryScript("SELECT 1;")
        assertTrue(queryScript.contains("hnsw.ef_search=80"))
        assertTrue(queryScript.contains("-c 'SELECT 1;'"))
        assertTrue(init.contains("vector(256)"))
        assertTrue(init.contains("hnsw"))
        val query = ContainerProvision.queryScript("SELECT 1")
        assertTrue(query.contains("pg_ctl"))
        assertTrue(query.contains("SELECT 1"))
        assertTrue(query.contains("unix_socket_directories") == false)
        assertTrue(query.contains("/var/lib/riolu/pgdata"))
    }

    private fun cosine(a: FloatArray, b: FloatArray): Double {
        var dot = 0.0
        for (i in a.indices) dot += a[i] * b[i]
        return dot
    }
}
