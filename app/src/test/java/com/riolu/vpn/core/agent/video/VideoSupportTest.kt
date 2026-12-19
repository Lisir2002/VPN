package com.riolu.vpn.core.agent.video

import com.riolu.vpn.core.agent.AgentTools
import com.riolu.vpn.core.agent.CodeModeRegistry
import com.riolu.vpn.core.agent.ToolHost
import com.riolu.vpn.core.agent.ToolOutcome
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.lang.reflect.Proxy
import java.nio.ByteBuffer
import java.nio.file.Files

class VideoSupportTest {

    // ---------- 抽帧计划 ----------

    @Test
    fun `均匀抽帧计划从起点到结束严格小于结束时间`() {
        val result = VideoFramePlan.plan(125_000L, 30, 0, 0)
        assertTrue(result is FramePlanResult.Ok)
        val plan = (result as FramePlanResult.Ok).plan
        assertEquals(listOf(0L, 30_000L, 60_000L, 90_000L, 120_000L), plan.slots.map { it.timestampMs })
        assertEquals(listOf(1, 2, 3, 4, 5), plan.slots.map { it.index })
        assertEquals(5, plan.totalFrames)
        assertEquals("i30000-s0-e125000", plan.planTag)
        assertTrue(plan.label().contains("间隔 30s"))
    }

    @Test
    fun `抽帧范围按秒生效且终点被视频时长截断`() {
        val ranged = VideoFramePlan.plan(100_000L, 20, 10, 60)
        assertTrue(ranged is FramePlanResult.Ok)
        val plan = (ranged as FramePlanResult.Ok).plan
        assertEquals(listOf(10_000L, 30_000L, 50_000L), plan.slots.map { it.timestampMs })
        assertEquals("i20000-s10000-e60000", plan.planTag)

        val clamped = VideoFramePlan.plan(50_000L, 30, 0, 999)
        assertTrue(clamped is FramePlanResult.Ok)
        val clampedPlan = (clamped as FramePlanResult.Ok).plan
        assertEquals(50_000L, clampedPlan.endMs)
        assertEquals(listOf(0L, 30_000L), clampedPlan.slots.map { it.timestampMs })
    }

    @Test
    fun `抽帧计划参数非法或超限时明确报错`() {
        assertTrue(VideoFramePlan.plan(0L, 30, 0, 0) is FramePlanResult.Error)
        assertTrue(VideoFramePlan.plan(60_000L, 0, 0, 0) is FramePlanResult.Error)
        assertTrue(VideoFramePlan.plan(60_000L, 601, 0, 0) is FramePlanResult.Error)
        assertTrue(VideoFramePlan.plan(60_000L, 30, -1, 0) is FramePlanResult.Error)
        assertTrue(VideoFramePlan.plan(60_000L, 30, 0, -5) is FramePlanResult.Error)
        assertTrue(VideoFramePlan.plan(60_000L, 30, 60, 0) is FramePlanResult.Error)
        assertTrue(VideoFramePlan.plan(60_000L, 30, 40, 30) is FramePlanResult.Error)
        val tooMany = VideoFramePlan.plan(601_000L, 1, 0, 0)
        assertTrue(tooMany is FramePlanResult.Error)
        assertTrue((tooMany as FramePlanResult.Error).message.contains("600"))
    }

    // ---------- 展示与通道 ----------

    @Test
    fun `视频时长与时间戳格式化`() {
        assertEquals("未知", VideoView.formatDuration(0L))
        assertEquals("01:05", VideoView.formatDuration(65_000L))
        assertEquals("01:05（65.0 秒）", VideoView.formatDurationWithSeconds(65_000L))
        assertEquals("1:02:03", VideoView.formatDuration(3_723_000L))
        assertEquals("00:01.500", VideoView.formatTimestamp(1500L))
        assertEquals("1:02:03.456", VideoView.formatTimestamp(3_723_456L))
    }

    @Test
    fun `未解析视频元数据不伪装为已知字段`() {
        val meta = VideoMetadata(errorCode = "ERR_UNSUPPORTED", error = "容器不受支持")
        assertFalse(meta.parsed)
        val lines = VideoView.metadataLines(meta)
        assertTrue(lines.single().contains("未解析"))
        assertTrue(lines.single().contains("容器不受支持"))
        val channels = VideoView.contentChannels(meta, 0, "✘（无软字幕轨）", false)
        assertTrue(channels.joinToString("\n").contains("元数据 ✘（未解析）"))
        assertTrue(channels.joinToString("\n").contains("内容可读性：0%"))
    }

    @Test
    fun `视频元数据摘要把字幕轨可提取状态说清楚`() {
        val meta = VideoMetadata(
            container = "mkv",
            durationMs = 65_000L,
            width = 1920,
            height = 1080,
            frameRate = 29.97,
            videoCodec = "h264",
            bitrateKbps = 1500,
            audioTracks = listOf(
                VideoTrackInfo(kind = "audio", codec = "aac", language = "eng", channels = 2, sampleRate = 48000),
            ),
            subtitleTracks = listOf(
                VideoTrackInfo(kind = "subtitle", codec = "S_TEXT/UTF8", language = "chi"),
                VideoTrackInfo(kind = "subtitle", codec = "S_VOBSUB", language = "chi"),
            ),
            source = "pure",
        )
        assertTrue(meta.parsed)
        val text = VideoView.metadataLines(meta).joinToString("\n")
        assertTrue(text.contains("容器 mkv"))
        assertTrue(text.contains("01:05"))
        assertTrue(text.contains("1920x1080"))
        assertTrue(text.contains("29.97 fps"))
        assertTrue(text.contains("h264"))
        assertTrue(text.contains("音轨：1 条"))
        assertTrue(text.contains("S_TEXT/UTF8"))
        assertTrue(text.contains("可提取文字"))
        assertTrue(text.contains("S_VOBSUB"))
        assertTrue(text.contains("当前不支持文字提取"))
        val channels = VideoView.contentChannels(meta, 3, "✔（已提取 2 行文字）", true)
        val joined = channels.joinToString("\n")
        assertTrue(joined.contains("画面 ✔（已返回 3 帧）"))
        assertTrue(joined.contains("音频 ✘（未转写，ASR 未就绪）"))
        assertTrue(joined.contains("内容可读性：部分（已提供 3 帧画面、字幕文本；其余通道未提供）"))
    }

    // ---------- 抽帧记录持久化 ----------

    @Test
    fun `抽帧记录持久化与按源附件查询`() {
        val root = Files.createTempDirectory("video-frames").toFile()
        try {
            val store = VideoFrameStore(root)
            val first = VideoFrameRecord(
                id = "att-1-vf-i30000-s0-e60000-f1",
                sourceAttachmentId = "att-1",
                sourceMessageId = "m1",
                sourceOriginalName = "演示.mp4",
                index = 1,
                timestampMs = 0L,
                totalFrames = 2,
                intervalMs = 30_000L,
                planTag = "i30000-s0-e60000",
                width = 1280,
                height = 720,
                mime = "image/jpeg",
                size = 1234L,
                relativePath = "frames/att-1/f1.jpg",
                createdAt = 111L,
            )
            val second = first.copy(id = "att-1-vf-i30000-s0-e60000-f2", index = 2, timestampMs = 30_000L, createdAt = 112L)
            store.upsertAll(listOf(first, second))
            assertEquals(2, store.load().size)
            assertEquals(2, store.bySource("att-1").size)
            assertTrue(store.bySource("other").isEmpty())
            store.upsertAll(listOf(second.copy(size = 999L)))
            assertEquals(2, store.load().size)
            assertEquals(999L, store.get(second.id)!!.size)
            assertNull(store.get("missing"))
        } finally {
            root.deleteRecursively()
        }
    }

    // ---------- 纯 JDK 容器解析 ----------

    @Test
    fun `非容器文件与损坏文件分别返回明确错误码`() {
        val dir = Files.createTempDirectory("video-probe-bad").toFile()
        try {
            val text = File(dir, "note.mp4")
            text.writeText("not a video at all")
            val unsupported = VideoProbe.inspect(text)
            assertFalse(unsupported.parsed)
            assertEquals("ERR_UNSUPPORTED", unsupported.errorCode)
            assertTrue(unsupported.error.contains("检测到"))

            val broken = File(dir, "broken.mp4")
            broken.writeBytes(byteArrayOf(0, 0, 0, 12) + "ftypisom".toByteArray() + "broken-data".toByteArray())
            val corrupt = VideoProbe.inspect(broken)
            assertFalse(corrupt.parsed)
            assertEquals("ERR_CORRUPT", corrupt.errorCode)
            assertTrue(corrupt.error.contains("解析失败"))

            val missing = VideoProbe.inspect(File(dir, "missing.mp4"))
            assertEquals("ERR_CORRUPT", missing.errorCode)
            assertTrue(missing.error.contains("文件不存在"))

            val noSubtitle = VideoProbe.extractSubtitles(
                text,
                VideoMetadata(container = "mp4", durationMs = 1000L, source = "pure"),
            )
            assertNull(noSubtitle.text)
            assertFalse(noSubtitle.supported)
            assertTrue(noSubtitle.note.contains("无软字幕轨"))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `合成 MP4 解析出时长分辨率编码与音轨字幕轨`() {
        val dir = Files.createTempDirectory("video-probe-mp4").toFile()
        try {
            val file = File(dir, "sample.mp4")
            file.writeBytes(buildMp4())
            val meta = VideoProbe.inspect(file)
            assertTrue(meta.error, meta.parsed)
            assertEquals("mp4", meta.container)
            assertEquals(120_000L, meta.durationMs)
            assertEquals(1920, meta.width)
            assertEquals(1080, meta.height)
            assertEquals("h264", meta.videoCodec)
            assertEquals(30.0, meta.frameRate, 0.01)
            assertEquals(1, meta.audioTracks.size)
            assertEquals("aac", meta.audioTracks[0].codec)
            assertEquals(2, meta.audioTracks[0].channels)
            assertEquals(48000, meta.audioTracks[0].sampleRate)
            assertEquals(1, meta.subtitleTracks.size)
            assertEquals("tx3g", meta.subtitleTracks[0].codec)
            assertEquals("chi", meta.subtitleTracks[0].language)
            assertTrue(meta.bitrateKbps > 0)
            assertEquals("pure", meta.source)
            assertTrue(VideoProbe.isSubtitleTrackSupported("mp4", "tx3g"))
            assertFalse(VideoProbe.isSubtitleTrackSupported("mp4", "S_VOBSUB"))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `合成 MKV 解析元数据并提取文本软字幕`() {
        val dir = Files.createTempDirectory("video-probe-mkv").toFile()
        try {
            val file = File(dir, "sample.mkv")
            file.writeBytes(buildMkv())
            val meta = VideoProbe.inspect(file)
            assertTrue(meta.error, meta.parsed)
            assertEquals("mkv", meta.container)
            assertEquals(120_000L, meta.durationMs)
            assertEquals(1280, meta.width)
            assertEquals(720, meta.height)
            assertEquals("h264", meta.videoCodec)
            assertEquals(30.0, meta.frameRate, 0.1)
            assertEquals(1, meta.audioTracks.size)
            assertEquals("aac", meta.audioTracks[0].codec)
            assertEquals("eng", meta.audioTracks[0].language)
            assertEquals(1, meta.subtitleTracks.size)
            assertEquals("S_TEXT/UTF8", meta.subtitleTracks[0].codec)
            assertEquals("chi", meta.subtitleTracks[0].language)
            assertEquals(3, meta.subtitleTracks[0].trackNumber)

            val subtitle = VideoProbe.extractSubtitles(file, meta)
            assertTrue(subtitle.supported)
            assertEquals(1, subtitle.tracksFound)
            assertEquals("S_TEXT/UTF8", subtitle.trackCodec)
            assertNotNull(subtitle.text)
            assertTrue(subtitle.text!!.contains("[00:01.500] 你好字幕"))
            assertEquals(1, subtitle.lineCount)
        } finally {
            dir.deleteRecursively()
        }
    }

    // ---------- 工具注册与转发 ----------

    @Test
    fun `video_frames 工具已注册并转发默认参数`() = runBlocking {
        val calls = mutableListOf<List<Any?>>()
        val host = Proxy.newProxyInstance(
            ToolHost::class.java.classLoader,
            arrayOf(ToolHost::class.java),
        ) { _, method, args ->
            if (method.name == "videoFrames") {
                calls += args.toList().dropLast(1)
                ToolOutcome("ok")
            } else {
                ToolOutcome("ok")
            }
        } as ToolHost
        val registry = CodeModeRegistry(AgentTools.registry(host))
        val tool = registry.tool("video_frames")
        assertNotNull(tool)
        val meta = registry.meta("video_frames")
        assertNotNull(meta)
        assertEquals("附件与文件", meta!!.group)
        assertTrue(meta.readOnly)
        val props = tool!!.spec.parameters.getJSONObject("properties")
        listOf("id", "interval_seconds", "start_seconds", "end_seconds", "cursor", "limit").forEach { key ->
            assertTrue("缺少参数 $key", props.has(key))
        }
        val ok = tool.run(JSONObject().put("id", "att-video"))
        assertFalse(ok.isError)
        assertEquals(1, calls.size)
        assertEquals(listOf<Any?>("att-video", 30, 0, 0, 0, 0), calls[0])

        val empty = tool.run(JSONObject())
        assertTrue(empty.isError)
        assertTrue(empty.output.contains("参数名必须是 id"))
    }

    // ---------- 合成样本构造 ----------

    private fun box(type: String, payload: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(intBytes(payload.size + 8))
        out.write(type.toByteArray(Charsets.ISO_8859_1))
        out.write(payload)
        return out.toByteArray()
    }

    private fun fullBox(type: String, version: Int, payload: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(byteArrayOf(version.toByte(), 0, 0, 0))
        out.write(payload)
        return box(type, out.toByteArray())
    }

    private fun intBytes(value: Int): ByteArray = byteArrayOf(
        (value ushr 24).toByte(), (value ushr 16).toByte(), (value ushr 8).toByte(), value.toByte(),
    )

    private fun shortBytes(value: Int): ByteArray = byteArrayOf((value ushr 8).toByte(), value.toByte())

    private fun languageBytes(code: String): ByteArray {
        val a = (code[0].code - 0x60).coerceIn(0, 31)
        val b = (code[1].code - 0x60).coerceIn(0, 31)
        val c = (code[2].code - 0x60).coerceIn(0, 31)
        val packed = (a shl 10) or (b shl 5) or c
        return shortBytes(packed)
    }

    private fun zeros(size: Int): ByteArray = ByteArray(size)

    private fun buildMp4(): ByteArray {
        val ftyp = box("ftyp", "isom".toByteArray() + zeros(4) + "isom".toByteArray())

        val mvhdPayload = ByteArrayOutputStream()
        mvhdPayload.write(zeros(8))
        mvhdPayload.write(intBytes(1000))
        mvhdPayload.write(intBytes(120_000))
        mvhdPayload.write(zeros(80))
        val mvhd = fullBox("mvhd", 0, mvhdPayload.toByteArray())

        // fullBox 会前置 4 字节 version/flags，payload 偏移比 data 偏移少 4
        val tkhdVideoData = ByteArray(80)
        putInt(tkhdVideoData, 36, 0x00010000)
        putInt(tkhdVideoData, 48, 0x00010000)
        putInt(tkhdVideoData, 72, 1920 shl 16)
        putInt(tkhdVideoData, 76, 1080 shl 16)
        val tkhdVideo = fullBox("tkhd", 0, tkhdVideoData)

        val mdhdVideoData = ByteArrayOutputStream()
        mdhdVideoData.write(zeros(8))
        mdhdVideoData.write(intBytes(90_000))
        mdhdVideoData.write(intBytes(120 * 90_000))
        mdhdVideoData.write(languageBytes("eng"))
        mdhdVideoData.write(zeros(2))
        val mdhdVideo = fullBox("mdhd", 0, mdhdVideoData.toByteArray())
        val hdlrVideo = box("hdlr", zeros(8) + "vide".toByteArray() + zeros(12))
        val stsdEntry = ByteArray(86)
        putInt(stsdEntry, 0, 86)
        System.arraycopy("avc1".toByteArray(), 0, stsdEntry, 4, 4)
        putShort(stsdEntry, 32, 1920)
        putShort(stsdEntry, 34, 1080)
        val stsdPayload = ByteArrayOutputStream()
        stsdPayload.write(intBytes(1))
        stsdPayload.write(stsdEntry)
        val stsdVideo = fullBox("stsd", 0, stsdPayload.toByteArray())
        val sttsPayload = intBytes(1) + intBytes(30) + intBytes(3000)
        val sttsVideo = fullBox("stts", 0, sttsPayload)
        val stblVideo = box("stbl", stsdVideo + sttsVideo)
        val minfVideo = box("minf", stblVideo)
        val mdiaVideo = box("mdia", mdhdVideo + hdlrVideo + minfVideo)
        val trakVideo = box("trak", tkhdVideo + mdiaVideo)

        val tkhdAudio = fullBox("tkhd", 0, ByteArray(80))
        val mdhdAudioData = ByteArrayOutputStream()
        mdhdAudioData.write(zeros(8))
        mdhdAudioData.write(intBytes(48_000))
        mdhdAudioData.write(intBytes(120 * 48_000))
        mdhdAudioData.write(languageBytes("jpn"))
        mdhdAudioData.write(zeros(2))
        val mdhdAudio = fullBox("mdhd", 0, mdhdAudioData.toByteArray())
        val hdlrAudio = box("hdlr", zeros(8) + "soun".toByteArray() + zeros(12))
        val audioEntry = ByteArray(36)
        putInt(audioEntry, 0, 36)
        System.arraycopy("mp4a".toByteArray(), 0, audioEntry, 4, 4)
        putShort(audioEntry, 24, 2)
        putInt(audioEntry, 32, 48_000 shl 16)
        val stsdAudioPayload = ByteArrayOutputStream()
        stsdAudioPayload.write(intBytes(1))
        stsdAudioPayload.write(audioEntry)
        val stsdAudio = fullBox("stsd", 0, stsdAudioPayload.toByteArray())
        val stblAudio = box("stbl", stsdAudio)
        val minfAudio = box("minf", stblAudio)
        val mdiaAudio = box("mdia", mdhdAudio + hdlrAudio + minfAudio)
        val trakAudio = box("trak", tkhdAudio + mdiaAudio)

        val tkhdSub = fullBox("tkhd", 0, ByteArray(80))
        val mdhdSubData = ByteArrayOutputStream()
        mdhdSubData.write(zeros(8))
        mdhdSubData.write(intBytes(1000))
        mdhdSubData.write(intBytes(120_000))
        mdhdSubData.write(languageBytes("chi"))
        mdhdSubData.write(zeros(2))
        val mdhdSub = fullBox("mdhd", 0, mdhdSubData.toByteArray())
        val hdlrSub = box("hdlr", zeros(8) + "sbtl".toByteArray() + zeros(12))
        val subEntry = ByteArray(8)
        putInt(subEntry, 0, 8)
        System.arraycopy("tx3g".toByteArray(), 0, subEntry, 4, 4)
        val stsdSubPayload = ByteArrayOutputStream()
        stsdSubPayload.write(intBytes(1))
        stsdSubPayload.write(subEntry)
        val stsdSub = fullBox("stsd", 0, stsdSubPayload.toByteArray())
        val stblSub = box("stbl", stsdSub)
        val minfSub = box("minf", stblSub)
        val mdiaSub = box("mdia", mdhdSub + hdlrSub + minfSub)
        val trakSub = box("trak", tkhdSub + mdiaSub)

        val moov = box("moov", mvhd + trakVideo + trakAudio + trakSub)
        // 填充 mdat 让按体积估算的总码率大于 0
        return ftyp + moov + box("mdat", zeros(200_000))
    }

    private fun putInt(data: ByteArray, offset: Int, value: Int) {
        data[offset] = (value ushr 24).toByte()
        data[offset + 1] = (value ushr 16).toByte()
        data[offset + 2] = (value ushr 8).toByte()
        data[offset + 3] = value.toByte()
    }

    private fun putShort(data: ByteArray, offset: Int, value: Int) {
        data[offset] = (value ushr 8).toByte()
        data[offset + 1] = value.toByte()
    }

    private fun buildMkv(): ByteArray {
        val ebmlHeader = mkvElem(byteArrayOf(0x1A, 0x45, 0xDF.toByte(), 0xA3.toByte()), mkvString(0x4282L, "matroska"))
        val info = mkvElem(
            byteArrayOf(0x15, 0x49, 0xA9.toByte(), 0x66),
            mkvElem(byteArrayOf(0x2A, 0xD7.toByte(), 0xB1.toByte()), mkvUInt(1_000_000L)) +
                mkvElem(byteArrayOf(0x44, 0x89.toByte()), mkvDouble(120_000.0)),
        )
        val video = mkvElem(
            byteArrayOf(0xAE.toByte()),
            mkvElem(byteArrayOf(0xD7.toByte()), mkvUInt(1L)) +
                mkvElem(byteArrayOf(0x83.toByte()), mkvUInt(1L)) +
                mkvString(0x86L, "V_MPEG4/ISO/AVC") +
                mkvString(0x22B59CL, "und") +
                mkvElem(byteArrayOf(0x23, 0xE3.toByte(), 0x83.toByte()), mkvUInt(33_333_333L)) +
                mkvElem(
                    byteArrayOf(0xE0.toByte()),
                    mkvElem(byteArrayOf(0xB0.toByte()), mkvUInt(1280L)) +
                        mkvElem(byteArrayOf(0xBA.toByte()), mkvUInt(720L)),
                ),
        )
        val audio = mkvElem(
            byteArrayOf(0xAE.toByte()),
            mkvElem(byteArrayOf(0xD7.toByte()), mkvUInt(2L)) +
                mkvElem(byteArrayOf(0x83.toByte()), mkvUInt(2L)) +
                mkvString(0x86L, "A_AAC") +
                mkvString(0x22B59CL, "eng") +
                mkvElem(
                    byteArrayOf(0xE1.toByte()),
                    mkvElem(byteArrayOf(0xB5.toByte()), mkvDouble(48000.0)) +
                        mkvElem(byteArrayOf(0x9F.toByte()), mkvUInt(2L)),
                ),
        )
        val subtitle = mkvElem(
            byteArrayOf(0xAE.toByte()),
            mkvElem(byteArrayOf(0xD7.toByte()), mkvUInt(3L)) +
                mkvElem(byteArrayOf(0x83.toByte()), mkvUInt(17L)) +
                mkvString(0x86L, "S_TEXT/UTF8") +
                mkvString(0x22B59CL, "chi"),
        )
        val tracks = mkvElem(
            byteArrayOf(0x16, 0x54, 0xAE.toByte(), 0x6B.toByte()),
            video + audio + subtitle,
        )
        val blockPayload = byteArrayOf(0x83.toByte(), 0x05, 0xDC.toByte(), 0x00) + "你好字幕".toByteArray(Charsets.UTF_8)
        val cluster = mkvElem(
            byteArrayOf(0x1F, 0x43, 0xB6.toByte(), 0x75),
            mkvElem(byteArrayOf(0xE7.toByte()), mkvUInt(0L)) +
                mkvElem(byteArrayOf(0xA3.toByte()), blockPayload),
        )
        val segment = mkvElem(byteArrayOf(0x18, 0x53, 0x80.toByte(), 0x67), info + tracks + cluster)
        return ebmlHeader + segment
    }

    private fun mkvElem(id: ByteArray, payload: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(id)
        // 固定 4 字节 EBML size vint，支持小于 2^28 的负载
        out.write(byteArrayOf((0x10 or ((payload.size ushr 24) and 0x0F)).toByte()))
        out.write(byteArrayOf((payload.size ushr 16).toByte()))
        out.write(byteArrayOf((payload.size ushr 8).toByte()))
        out.write(byteArrayOf(payload.size.toByte()))
        out.write(payload)
        return out.toByteArray()
    }

    private fun mkvUInt(value: Long): ByteArray {
        var v = value
        val bytes = mutableListOf<Byte>()
        while (v > 0L || bytes.isEmpty()) {
            bytes.add(0, (v and 0xFF).toByte())
            v = v ushr 8
        }
        return bytes.toByteArray()
    }

    private fun mkvString(id: Long, text: String): ByteArray {
        val idBytes = when {
            id <= 0xFFL -> byteArrayOf(id.toByte())
            id <= 0xFFFFL -> byteArrayOf((id ushr 8).toByte(), id.toByte())
            id <= 0xFFFFFFL -> byteArrayOf((id ushr 16).toByte(), (id ushr 8).toByte(), id.toByte())
            else -> byteArrayOf((id ushr 24).toByte(), (id ushr 16).toByte(), (id ushr 8).toByte(), id.toByte())
        }
        return mkvElem(idBytes, text.toByteArray(Charsets.UTF_8))
    }

    private fun mkvDouble(value: Double): ByteArray =
        ByteBuffer.allocate(8).putDouble(value).array()
}
