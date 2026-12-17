package com.riolu.vpn.core.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GithubSearchQualityTest {

    @Test
    fun 整理GitHub查询并放宽到名称描述和README() {
        assertEquals(
            "个人主页 新拟态 in:name,description,readme",
            WebSearchOptimizer.buildGithubSearchQuery("个人主页 新拟态"),
        )
        assertEquals(
            "新拟态主页 in:name,description,readme",
            WebSearchOptimizer.buildGithubSearchQuery("找 GitHub 上开源的新拟态主页项目"),
        )
        assertEquals(
            "个人主页 新拟态 in:name,description,readme",
            WebSearchOptimizer.buildGithubSearchQuery("site:github.com 个人主页 新拟态"),
        )
        assertEquals(
            "router in:readme",
            WebSearchOptimizer.buildGithubSearchQuery("router in:readme"),
        )
        assertEquals("", WebSearchOptimizer.buildGithubSearchQuery("找 GitHub 开源项目"))
    }

    @Test
    fun 解析GitHub网页搜索内嵌结果() {
        val html = """
            <html><head><script type="application/json" id="client-env">{}</script></head>
            <body><react-app><script type="application/json" data-target="react-app.embeddedData">{
              "payload": {"blackbirdSearchRoute": {
                "results": [
                  {
                    "id": "1",
                    "followers": 17,
                    "hl_name": "2694199949/xiaobaicai_NewMimicry",
                    "hl_trunc_description": "小白菜\u003cem\u003e新\u003c/em\u003e\u003cem\u003e拟\u003c/em\u003e\u003cem\u003e态\u003c/em\u003e\u003cem\u003e个\u003c/em\u003e\u003cem\u003e人\u003c/em\u003e\u003cem\u003e主\u003c/em\u003e\u003cem\u003e页\u003c/em\u003e，基于html和css开发",
                    "language": "PHP",
                    "repo": {"repository": {"name": "xiaobaicai_NewMimicry", "owner_login": "2694199949", "updated_at": "2026-11-28T23:34:05.000Z"}}
                  }
                ],
                "result_count": 26,
                "errors": []
              }}
            }</script></react-app></body></html>
        """.trimIndent()
        val page = WebSearchParser.parseGitHubHtmlPage(html, 5)
        assertTrue(page.parsed)
        assertEquals(26, page.totalCount)
        assertEquals(1, page.hits.size)
        val hit = page.hits.first()
        assertEquals("2694199949/xiaobaicai_NewMimicry", hit.title)
        assertEquals("https://github.com/2694199949/xiaobaicai_NewMimicry", hit.url)
        assertTrue(hit.snippet.contains("★ 17"))
        assertTrue(hit.snippet.contains("PHP"))
        assertTrue(hit.snippet.contains("小白菜新拟态个人主页"))
        assertFalse(hit.snippet.contains("<em>"))
        assertEquals("2026-11-28", hit.published)
    }

    @Test
    fun 解析GitHubAPI页面并保留错误说明() {
        val ok = WebSearchParser.parseGitHubPage(
            """{"total_count":2,"items":[{"full_name":"a/b","html_url":"https://github.com/a/b","stargazers_count":12,"language":"Kotlin","description":"demo","updated_at":"2026-01-02T03:04:05Z"}]}""",
            5,
        )
        assertTrue(ok.parsed)
        assertEquals(2, ok.totalCount)
        assertEquals(1, ok.hits.size)
        assertTrue(ok.hits.first().snippet.contains("★ 12"))

        val limited = WebSearchParser.parseGitHubPage(
            """{"message":"API rate limit exceeded for 1.2.3.4","documentation_url":"https://docs.github.com"}""",
            5,
        )
        assertFalse(limited.parsed)
        assertTrue(limited.error.contains("rate limit"))
    }

    @Test
    fun 临时目录提示词包含路径和临时记忆摘要() {
        val prompt = com.riolu.vpn.core.agent.prompt.AgentPromptBuilder().build(
            com.riolu.vpn.core.agent.prompt.AgentPromptContext(
                model = "test-model",
                toolNames = setOf("scratch"),
                scratchPath = "/root/.riolu/scratch/task-1",
                scratchMemory = "目标：完成测试\n下一步：- 验证",
            ),
        )
        assertTrue(prompt.sectionIds.contains("scratch-policy"))
        assertTrue(prompt.sectionIds.contains("scratch-context"))
        assertTrue(prompt.text.contains("/root/.riolu/scratch/task-1"))
        assertTrue(prompt.text.contains("目标：完成测试"))
        assertTrue(prompt.text.contains("scratch(action=write_memory)"))
        assertTrue(prompt.text.contains("scratch(action=clear)"))
    }

    @Test
    fun GitHub站内兜底查询与失败归因() {
        assertEquals("个人主页 新拟态 site:github.com", WebSearchOptimizer.buildGithubFallbackQuery("个人主页 新拟态"))
        assertEquals(
            "新拟态主页 site:github.com",
            WebSearchOptimizer.buildGithubFallbackQuery("找 GitHub 上开源的新拟态主页项目"),
        )
        assertEquals(
            SearchFailureCode.BLOCKED_BY_FILTER,
            SearchFailureClassifier.classify(listOf("HTTP 403：The request was rejected because it was considered high risk")),
        )
        assertEquals(
            SearchFailureCode.RATE_LIMITED,
            SearchFailureClassifier.classify(listOf("HTTP 403：API rate limit exceeded for 1.2.3.4")),
        )
        assertEquals(
            SearchFailureCode.AUTH_REQUIRED,
            SearchFailureClassifier.classify(listOf("HTTP 401：Bad credentials")),
        )
        assertEquals(
            SearchFailureCode.NETWORK_ERROR,
            SearchFailureClassifier.classify(listOf("连接超时")),
        )
        assertEquals(
            SearchFailureCode.EMPTY_RESULT,
            SearchFailureClassifier.classify(listOf("没有找到匹配仓库")),
        )
        assertFalse(SearchFailureClassifier.isRetryable("HTTP 403：The request was rejected because it was considered high risk"))
        assertTrue(SearchFailureClassifier.isRetryable("连接超时"))
        assertTrue(SearchFailureClassifier.describe(SearchFailureCode.BLOCKED_BY_FILTER).contains("github.com"))
    }
}
