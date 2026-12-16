package com.riolu.vpn.vpn

import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class ChunkedDownloadTest {

    @get:Rule
    val folder = TemporaryFolder()

    private lateinit var server: MockWebServer

    /** 体积过了一兆，会真的拆成多块下载 */
    private val payload = ByteArray(3 * 1024 * 1024 + 4321) { index -> (index % 251).toByte() }

    @Before
    fun setUp() {
        GithubMirror.invalidate()
        server = MockWebServer()
        server.dispatcher = rangeDispatcher(payload)
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun 分块下载拼装后与原文件一致() = runBlocking {
        val target = File(folder.root, "chunked.bin")
        val progress = mutableListOf<ChunkedDownload.Progress>()
        fetch(server, target, progress)

        assertArrayEquals(payload, target.readBytes())
        assertFalse("分块片段应被清掉", File(folder.root, "chunked.bin.part0").exists())
        assertTrue(progress.isNotEmpty())
        assertEquals(payload.size.toLong(), progress.last().total)
        assertEquals(payload.size.toLong(), progress.last().bytes)
    }

    @Test
    fun 已有半截文件时从断点接着下() = runBlocking {
        val target = File(folder.root, "resume.bin")
        target.writeBytes(payload.copyOfRange(0, 700_000))
        val progress = mutableListOf<ChunkedDownload.Progress>()
        fetch(server, target, progress)

        assertArrayEquals(payload, target.readBytes())
        assertEquals(payload.size.toLong(), progress.last().bytes)
    }

    @Test
    fun 线路不支持分段时退回整文件下载() = runBlocking {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                MockResponse().setResponseCode(200).setBody(Buffer().write(payload))
        }
        val target = File(folder.root, "fallback.bin")
        val progress = mutableListOf<ChunkedDownload.Progress>()
        fetch(server, target, progress)

        assertArrayEquals(payload, target.readBytes())
        assertEquals(payload.size.toLong(), progress.last().total)
    }

    @Test
    fun 取消后抛出取消异常() {
        val gate = DownloadGate().apply { cancel() }
        val target = File(folder.root, "cancelled.bin")
        assertThrows(DownloadCancelledException::class.java) {
            runBlocking {
                ChunkedDownload.fetch(
                    rawUrl = server.url("/cancelled.bin").toString(),
                    target = target,
                    expectedSize = payload.size.toLong(),
                    gate = gate,
                    candidates = listOf(server.url("/cancelled.bin").toString()),
                    onProgress = { },
                )
            }
        }
        assertFalse("取消后不留半截文件", target.exists())
    }

    @Test
    fun 小文件不拆块大文件最多四条连接() {
        assertEquals(1, ChunkedDownload.connectionsFor(512 * 1024))
        assertEquals(1, ChunkedDownload.connectionsFor(1024 * 1024))
        assertEquals(2, ChunkedDownload.connectionsFor(2 * 1024 * 1024))
        assertEquals(4, ChunkedDownload.connectionsFor(32 * 1024 * 1024))
    }

    @Test
    fun 分块范围首尾相接覆盖剩余字节() {
        val total = 4L * 1024 * 1024 + 17
        val ranges = ChunkedDownload.chunkRanges(0L, total, 4)
        assertEquals(4, ranges.size)
        assertEquals(0L, ranges.first().first)
        assertEquals(total - 1, ranges.last().second)
        ranges.zipWithNext { left, right ->
            assertEquals("相邻两块应首尾相接", left.second + 1, right.first)
        }
        assertEquals(listOf(0L to 9L), ChunkedDownload.chunkRanges(0L, 10L, 4))
        assertTrue(ChunkedDownload.chunkRanges(total, total, 4).isEmpty())
    }

    @Test
    fun 解析分段范围响应头() {
        assertEquals(10L to 19L, ChunkedDownload.parseContentRange("bytes 10-19/200"))
        assertEquals(0L to 0L, ChunkedDownload.parseContentRange("bytes 0-0/32055394"))
        assertEquals(10L to 19L, ChunkedDownload.parseContentRange("bytes 10-19/*"))
        assertEquals(null, ChunkedDownload.parseContentRange(null))
        assertEquals(null, ChunkedDownload.parseContentRange("bytes */200"))
    }

    private suspend fun fetch(
        server: MockWebServer,
        target: File,
        progress: MutableList<ChunkedDownload.Progress>,
    ) {
        val url = server.url("/${target.name}").toString()
        ChunkedDownload.fetch(
            rawUrl = url,
            target = target,
            expectedSize = payload.size.toLong(),
            gate = DownloadGate(),
            candidates = listOf(url),
            onProgress = { progress.add(it) },
        )
    }

    /** 假服务端：支持 Range 就回 206，不支持就回整文件 */
    private fun rangeDispatcher(body: ByteArray): Dispatcher = object : Dispatcher() {
        override fun dispatch(request: RecordedRequest): MockResponse {
            val range = request.getHeader("Range")
            if (range.isNullOrBlank()) {
                return MockResponse().setResponseCode(200).setBody(Buffer().write(body))
            }
            val match = Regex("""bytes=(\d+)-(\d*)""").find(range)
                ?: return MockResponse().setResponseCode(416)
            val start = match.groupValues[1].toLongOrNull()?.toInt()
                ?: return MockResponse().setResponseCode(416)
            val end = match.groupValues[2].toLongOrNull()?.toInt() ?: (body.size - 1)
            val last = minOf(end, body.size - 1)
            if (start > last || start < 0) return MockResponse().setResponseCode(416)
            return MockResponse()
                .setResponseCode(206)
                .setHeader("Content-Range", "bytes $start-$last/${body.size}")
                .setBody(Buffer().write(body, start, last - start + 1))
        }
    }
}
