package com.riolu.vpn.vpn

import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class GithubMirrorTest {

    @Before
    fun setUp() {
        GithubMirror.invalidate()
    }

    @Test
    fun 从分段响应头读出文件总大小() {
        assertEquals(32_055_394L, GithubMirror.parseTotal("bytes 0-0/32055394"))
        assertEquals(0L, GithubMirror.parseTotal("bytes 0-0/*"))
        assertEquals(0L, GithubMirror.parseTotal(null))
        assertEquals(0L, GithubMirror.parseTotal("garbage"))
    }

    @Test
    fun 线路名按主机名区分直连与代理() {
        assertEquals(
            "GitHub 直连",
            GithubMirror.label("https://github.com/Lisir2002/VPN/releases.atom"),
        )
        assertEquals(
            "gh-proxy.com",
            GithubMirror.label("https://gh-proxy.com/https://github.com/Lisir2002/VPN/releases.atom"),
        )
    }

    @Test
    fun 探测结果按主机缓存不再重复探测() = runBlocking {
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = MockResponse()
                .setResponseCode(206)
                .setHeader("Content-Range", "bytes 0-0/100")
                .setBody("x")
        }
        server.start()
        try {
            val url = server.url("/file").toString()
            val first = GithubMirror.routes(listOf(url))
            assertEquals(1, first.size)
            assertTrue(first.first().rangeOk)
            assertEquals("首次需要探测一次", 1, server.requestCount)

            val second = GithubMirror.routes(listOf(url))
            assertEquals(1, second.size)
            assertEquals("命中缓存后不应再探测", 1, server.requestCount)

            val ordered = GithubMirror.ordered(listOf(url))
            assertEquals(listOf(url), ordered)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun 代理返回的网页不算可用线路() = runBlocking {
        val server = MockWebServer()
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "text/html; charset=utf-8")
                .setBody("<html><body>parked</body></html>"),
        )
        server.start()
        try {
            val routes = GithubMirror.routes(listOf(server.url("/file").toString()))
            assertTrue("HTML 页面不能当文件线路", routes.isEmpty())
        } finally {
            server.shutdown()
        }
    }
}
