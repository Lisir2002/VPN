package com.riolu.vpn.core.agent.video

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/**
 * 纯 JDK 的视频/音频元数据与软字幕解析（MP4/MOV ISO BMFF 与 MKV/WebM EBML）。
 *
 * 只读取容器结构与必要样本，不依赖 ffprobe/ffmpeg；解析失败返回错误码与原因，不编造字段。
 * 字幕仅支持文本型轨道（MP4 tx3g/mov_text/wvtt，MKV SRT/ASS/SSA/WebVTT）；
 * 图形字幕（PGS/VobSub）与音频转写明确标记不支持，等待 OCR/ASR 能力。
 */
object VideoProbe {

    private const val ERR_UNSUPPORTED = "ERR_UNSUPPORTED"
    private const val ERR_CORRUPT = "ERR_CORRUPT"
    private const val MAX_SUBTITLE_SAMPLES = 50_000
    private const val MAX_SUBTITLE_BYTES = 2 * 1024 * 1024
    private const val MAX_MKV_BLOCK_BYTES = 4 * 1024 * 1024

    private val MP4_SUBTITLE_HANDLERS = setOf("sbtl", "subt", "text", "subp", "clcp")
    private val MKV_SUBTITLE_CODECS = setOf("S_TEXT/UTF8", "S_TEXT/ASS", "S_TEXT/SSA", "S_TEXT/WEBVTT")
    private val MP4_SUBTITLE_CODECS = setOf("tx3g", "text", "mov_text", "wvtt")

    fun isSubtitleTrackSupported(container: String, codec: String): Boolean =
        when (container.lowercase()) {
            "mkv", "webm" -> codec.trim() in MKV_SUBTITLE_CODECS
            "mp4", "mov", "m4v", "3gp" -> codec.trim().lowercase() in MP4_SUBTITLE_CODECS
            else -> false
        }

    /** 读取容器元数据；非 MP4/MKV 返回 ERR_UNSUPPORTED，解析异常返回 ERR_CORRUPT */
    fun inspect(file: File): VideoMetadata {
        if (!file.isFile) {
            return VideoMetadata(errorCode = ERR_CORRUPT, error = "文件不存在或不可读：" + file.name)
        }
        val header = readHeader(file, 16)
        return when {
            looksMp4(header) -> runCatching { parseMp4(file) }.getOrElse { error ->
                VideoMetadata(
                    container = "mp4",
                    errorCode = ERR_CORRUPT,
                    error = "检测到：文件头像 MP4/MOV，但解析失败。原因：" + (error.message ?: error.javaClass.simpleName) +
                        "。建议：确认文件未损坏后重试；也可先用 attachment_import 导入工作区再排查。",
                )
            }
            looksMkv(header) -> runCatching { parseMkv(file) }.getOrElse { error ->
                VideoMetadata(
                    container = "mkv",
                    errorCode = ERR_CORRUPT,
                    error = "检测到：文件头像 MKV/WebM，但解析失败。原因：" + (error.message ?: error.javaClass.simpleName) +
                        "。建议：确认文件未损坏后重试；也可先用 attachment_import 导入工作区再排查。",
                )
            }
            else -> VideoMetadata(
                errorCode = ERR_UNSUPPORTED,
                error = "检测到：文件容器不是应用内可解析的 MP4/MOV 或 MKV/WebM（文件头 " + hex(header.copyOf(minOf(header.size, 8))) +
                    "）。建议：可尝试 Android 媒体探测兜底；若仍失败请转为 MP4 后重试。",
            )
        }
    }

    /** 提取软字幕文本（带时间戳标签）；没有可提取字幕轨时返回明确说明而不是空成功 */
    fun extractSubtitles(file: File, meta: VideoMetadata = inspect(file)): SubtitleExtraction {
        if (meta.subtitleTracks.isEmpty()) {
            return SubtitleExtraction(
                tracksFound = 0,
                supported = false,
                note = "无软字幕轨（外挂 srt 请作为文本附件发送；音频转写依赖 ASR，当前未就绪）",
            )
        }
        val supportedTracks = meta.subtitleTracks.filter { isSubtitleTrackSupported(meta.container, it.codec) }
        if (supportedTracks.isEmpty()) {
            val codecs = meta.subtitleTracks.map { it.codec.ifBlank { "未知" } }.distinct().joinToString("、")
            return SubtitleExtraction(
                tracksFound = meta.subtitleTracks.size,
                supported = false,
                note = "检测到 " + meta.subtitleTracks.size + " 条字幕轨（" + codecs +
                    "），当前不支持提取文字（图形字幕需 OCR、音频需 ASR，均未就绪）",
            )
        }
        val track = supportedTracks.first()
        return runCatching {
            val extracted = when (meta.container.lowercase()) {
                "mkv", "webm" -> extractMkvSubtitle(file, track.trackNumber, track.codec)
                else -> extractMp4Subtitle(file, track.codec)
            }
            if (extracted.text.isNullOrBlank()) {
                SubtitleExtraction(
                    tracksFound = meta.subtitleTracks.size,
                    supported = true,
                    trackCodec = track.codec,
                    note = "字幕轨存在（" + track.codec + "），但未提取到文本（可能为空轨或样本无法解析）",
                )
            } else {
                SubtitleExtraction(
                    text = extracted.text,
                    lineCount = extracted.lineCount,
                    trackCodec = track.codec,
                    tracksFound = meta.subtitleTracks.size,
                    supported = true,
                    note = "已从软字幕轨（" + track.codec + "）提取 " + extracted.lineCount + " 行文字。",
                )
            }
        }.getOrElse { error ->
            SubtitleExtraction(
                tracksFound = meta.subtitleTracks.size,
                supported = true,
                trackCodec = track.codec,
                note = "字幕提取失败：" + (error.message ?: "解析异常"),
            )
        }
    }

    // ---------- MP4 / MOV ----------

    private data class Box(val type: String, val start: Long, val dataStart: Long, val end: Long)

    private class Mp4Track(
        var handler: String = "",
        var codec: String = "",
        var width: Int = 0,
        var height: Int = 0,
        var rotation: Int = 0,
        var timescale: Int = 0,
        var duration: Long = 0L,
        var language: String = "und",
        var channels: Int = 0,
        var sampleRate: Int = 0,
        var sampleCount: Int = 0,
        var sttsDuration: Long = 0L,
    ) {
        var frameRate: Double = 0.0
    }

    private class Mp4Movie {
        var timescale: Int = 0
        var duration: Long = 0L
        val tracks = mutableListOf<Mp4Track>()
    }

    private fun parseMp4(file: File): VideoMetadata {
        val len = file.length()
        var container = "mp4"
        var movie: Mp4Movie? = null
        RandomAccessFile(file, "r").use { raf ->
            var pos = 0L
            while (pos + 8 <= len) {
                val box = readBox(raf, pos, len) ?: break
                if (box.type == "ftyp") {
                    val data = readBoxData(raf, box, 64)
                    if (data.size >= 4) {
                        val brand = String(data, 0, 4, Charsets.ISO_8859_1).lowercase()
                        if (brand.startsWith("qt")) container = "mov"
                    }
                } else if (box.type == "moov") {
                    movie = parseMoov(raf, box)
                    break
                }
                if (box.end <= pos) break
                pos = box.end
            }
        }
        val parsedMovie = movie ?: throw IllegalArgumentException("未找到 moov 元数据盒")
        if (parsedMovie.tracks.isEmpty()) throw IllegalArgumentException("moov 中没有媒体轨")
        val durationMs = when {
            parsedMovie.timescale > 0 && parsedMovie.duration > 0 ->
                (parsedMovie.duration * 1000.0 / parsedMovie.timescale).roundToLong()
            else -> parsedMovie.tracks.maxOfOrNull { track ->
                if (track.timescale > 0 && track.duration > 0) {
                    (track.duration * 1000.0 / track.timescale).roundToLong()
                } else {
                    0L
                }
            } ?: 0L
        }
        val videoTracks = parsedMovie.tracks.filter { it.handler == "vide" }
        val video = videoTracks.maxByOrNull { it.width.toLong() * it.height } ?: videoTracks.firstOrNull()
        val width = video?.width ?: 0
        val height = video?.height ?: 0
        val rotation = video?.rotation ?: 0
        val videoCodec = displayCodec(video?.codec.orEmpty())
        val frameRate = video?.frameRate?.takeIf { it > 0.0 } ?: 0.0
        val audioTracks = parsedMovie.tracks
            .filter { it.handler == "soun" }
            .map { track ->
                VideoTrackInfo(
                    kind = "audio",
                    codec = displayCodec(track.codec),
                    language = track.language,
                    channels = track.channels,
                    sampleRate = track.sampleRate,
                )
            }
        val subtitleTracks = mutableListOf<VideoTrackInfo>()
        parsedMovie.tracks.forEachIndexed { index, track ->
            if (track.handler in MP4_SUBTITLE_HANDLERS || track.codec.lowercase() in MP4_SUBTITLE_CODECS) {
                if (track.handler == "vide" || track.handler == "soun") return@forEachIndexed
                subtitleTracks += VideoTrackInfo(
                    kind = "subtitle",
                    codec = track.codec.lowercase(),
                    language = track.language,
                    trackNumber = index + 1,
                )
            }
        }
        val bitrate = if (durationMs > 0) {
            ((file.length() * 8.0) / (durationMs / 1000.0) / 1000.0).roundToInt()
        } else {
            0
        }
        return VideoMetadata(
            container = container,
            durationMs = durationMs,
            width = width,
            height = height,
            rotation = rotation,
            frameRate = frameRate,
            videoCodec = videoCodec,
            bitrateKbps = bitrate,
            audioTracks = audioTracks,
            subtitleTracks = subtitleTracks,
            source = "pure",
            note = "总码率按文件体积与时长估算",
        )
    }

    private fun parseMoov(raf: RandomAccessFile, box: Box): Mp4Movie {
        val movie = Mp4Movie()
        forEachChild(raf, box) { child ->
            when (child.type) {
                "mvhd" -> parseMvhd(raf, child, movie)
                "trak" -> parseTrak(raf, child)?.let { movie.tracks += it }
            }
        }
        return movie
    }

    private fun parseMvhd(raf: RandomAccessFile, box: Box, movie: Mp4Movie) {
        val data = readBoxData(raf, box, 256)
        if (data.size < 20) return
        val version = data[0].toInt() and 0xFF
        if (version == 1) {
            if (data.size < 32) return
            movie.timescale = be32(data, 20).toInt()
            movie.duration = be64(data, 24)
        } else {
            movie.timescale = be32(data, 12).toInt()
            movie.duration = be32(data, 16)
        }
    }

    private fun parseTrak(raf: RandomAccessFile, box: Box): Mp4Track? {
        val track = Mp4Track()
        forEachChild(raf, box) { child ->
            when (child.type) {
                "tkhd" -> parseTkhd(raf, child, track)
                "mdia" -> parseMdia(raf, child, track)
            }
        }
        if (track.handler.isBlank()) return null
        if (track.handler == "vide" && track.timescale > 0 && track.sttsDuration > 0 && track.sampleCount > 0) {
            track.frameRate = track.sampleCount.toDouble() * track.timescale / track.sttsDuration.toDouble()
        }
        return track
    }

    private fun parseTkhd(raf: RandomAccessFile, box: Box, track: Mp4Track) {
        val data = readBoxData(raf, box, 256)
        if (data.size < 84) return
        val version = data[0].toInt() and 0xFF
        val matrixOffset = if (version == 1) 52 else 40
        val sizeOffset = if (version == 1) 88 else 76
        if (data.size >= sizeOffset + 8) {
            val width = (be32(data, sizeOffset) ushr 16).toInt()
            val height = (be32(data, sizeOffset + 4) ushr 16).toInt()
            if (width > 0) track.width = width
            if (height > 0) track.height = height
        }
        if (data.size >= matrixOffset + 20) {
            val a = be32(data, matrixOffset).toInt()
            val b = be32(data, matrixOffset + 4).toInt()
            val angle = Math.toDegrees(kotlin.math.atan2(b.toDouble(), a.toDouble()))
            val normalized = ((angle.roundToInt() % 360) + 360) % 360
            track.rotation = ((normalized + 45) / 90 % 4) * 90
        }
    }

    private fun parseMdia(raf: RandomAccessFile, box: Box, track: Mp4Track) {
        forEachChild(raf, box) { child ->
            when (child.type) {
                "mdhd" -> parseMdhd(raf, child, track)
                "hdlr" -> parseHdlr(raf, child, track)
                "minf" -> parseMinf(raf, child, track)
            }
        }
    }

    private fun parseMdhd(raf: RandomAccessFile, box: Box, track: Mp4Track) {
        val data = readBoxData(raf, box, 128)
        if (data.size < 20) return
        val version = data[0].toInt() and 0xFF
        if (version == 1) {
            if (data.size < 34) return
            track.timescale = be32(data, 20).toInt()
            track.duration = be64(data, 24)
            track.language = decodeMp4Language(data, 32)
        } else {
            track.timescale = be32(data, 12).toInt()
            track.duration = be32(data, 16)
            track.language = decodeMp4Language(data, 20)
        }
    }

    private fun decodeMp4Language(data: ByteArray, offset: Int): String {
        if (offset + 2 > data.size) return "und"
        val code = ((data[offset].toInt() and 0xFF) shl 8) or (data[offset + 1].toInt() and 0xFF)
        if (code == 0) return "und"
        val chars = CharArray(3)
        chars[0] = (((code ushr 10) and 0x1F) + 0x60).toChar()
        chars[1] = (((code ushr 5) and 0x1F) + 0x60).toChar()
        chars[2] = ((code and 0x1F) + 0x60).toChar()
        val text = String(chars).trim()
        return if (text.length == 3 && text.all { it in 'a'..'z' }) text else "und"
    }

    private fun parseHdlr(raf: RandomAccessFile, box: Box, track: Mp4Track) {
        val data = readBoxData(raf, box, 128)
        if (data.size >= 12) {
            track.handler = String(data, 8, 4, Charsets.ISO_8859_1).trim()
        }
    }

    private fun parseMinf(raf: RandomAccessFile, box: Box, track: Mp4Track) {
        forEachChild(raf, box) { child ->
            if (child.type == "stbl") parseStbl(raf, child, track)
        }
    }

    private fun parseStbl(raf: RandomAccessFile, box: Box, track: Mp4Track) {
        forEachChild(raf, box) { child ->
            when (child.type) {
                "stsd" -> parseStsd(raf, child, track)
                "stts" -> parseSttsSummary(raf, child, track)
            }
        }
    }

    private fun parseStsd(raf: RandomAccessFile, box: Box, track: Mp4Track) {
        val data = readBoxData(raf, box, 4096)
        if (data.size < 8) return
        val count = be32(data, 4).toInt().coerceAtLeast(0)
        var pos = 8
        for (i in 0 until count) {
            if (pos + 8 > data.size) break
            val entrySize = be32(data, pos).toInt()
            if (entrySize < 8) break
            if (track.codec.isBlank()) {
                track.codec = String(data, pos + 4, 4, Charsets.ISO_8859_1).trim('\u0000', ' ')
            }
            if (track.handler == "vide" && entrySize >= 36 && pos + 36 <= data.size) {
                val width = be16(data, pos + 32)
                val height = be16(data, pos + 34)
                if (width > 0 && track.width == 0) track.width = width
                if (height > 0 && track.height == 0) track.height = height
            }
            if (track.handler == "soun" && entrySize >= 36 && pos + 36 <= data.size) {
                track.channels = be16(data, pos + 24)
                track.sampleRate = (be32(data, pos + 32) ushr 16).toInt()
            }
            if (entrySize <= 0 || pos + entrySize > data.size) break
            pos += entrySize
        }
    }

    private fun parseSttsSummary(raf: RandomAccessFile, box: Box, track: Mp4Track) {
        val data = readBoxData(raf, box, 1024 * 1024)
        if (data.size < 8) return
        val count = be32(data, 4).toInt().coerceAtLeast(0)
        var samples = 0L
        var duration = 0L
        var pos = 8
        for (i in 0 until count) {
            if (pos + 8 > data.size) break
            val sampleCount = be32(data, pos)
            val delta = be32(data, pos + 4)
            samples += sampleCount
            duration += sampleCount * delta
            pos += 8
            if (samples > Int.MAX_VALUE / 2) break
        }
        track.sampleCount = samples.toInt()
        track.sttsDuration = duration
    }

    // ---------- MP4 subtitle extraction ----------

    private data class SubtitleText(val text: String, val lineCount: Int)

    private data class Mp4SttsEntry(val count: Int, val delta: Long)

    private data class Mp4StscEntry(val firstChunk: Int, val samplesPerChunk: Int)

    private class Mp4SubtitleTable {
        var timescale: Int = 0
        val stts = mutableListOf<Mp4SttsEntry>()
        var sizes = IntArray(0)
        val stsc = mutableListOf<Mp4StscEntry>()
        var chunkOffsets = LongArray(0)
    }

    private fun extractMp4Subtitle(file: File, codecHint: String): SubtitleText {
        val len = file.length()
        RandomAccessFile(file, "r").use { raf ->
            var pos = 0L
            var moov: Box? = null
            while (pos + 8 <= len) {
                val box = readBox(raf, pos, len) ?: break
                if (box.type == "moov") {
                    moov = box
                    break
                }
                if (box.end <= pos) break
                pos = box.end
            }
            val moovBox = moov ?: throw IllegalArgumentException("未找到 moov 元数据盒")
            var chosenTable: Mp4SubtitleTable? = null
            var chosenCodec = codecHint
            forEachChild(raf, moovBox) { child ->
                if (child.type != "trak" || chosenTable != null) return@forEachChild
                var handler = ""
                var codec = ""
                var stbl: Box? = null
                var trackTimescale = 0
                forEachChild(raf, child) { trakChild ->
                    if (trakChild.type == "mdia") {
                        forEachChild(raf, trakChild) { mdiaChild ->
                            when (mdiaChild.type) {
                                "mdhd" -> {
                                    val d = readBoxData(raf, mdiaChild, 128)
                                    if (d.size >= 20) {
                                        val version = d[0].toInt() and 0xFF
                                        trackTimescale = if (version == 1 && d.size >= 24) be32(d, 20).toInt() else be32(d, 12).toInt()
                                    }
                                }
                                "hdlr" -> {
                                    val d = readBoxData(raf, mdiaChild, 128)
                                    if (d.size >= 12) handler = String(d, 8, 4, Charsets.ISO_8859_1).trim()
                                }
                                "minf" -> {
                                    forEachChild(raf, mdiaChild) { minfChild ->
                                        if (minfChild.type == "stbl") stbl = minfChild
                                    }
                                }
                            }
                        }
                    }
                }
                val stblBox = stbl ?: return@forEachChild
                if (handler !in MP4_SUBTITLE_HANDLERS) {
                    forEachChild(raf, stblBox) { stblChild ->
                        if (stblChild.type == "stsd") {
                            val d = readBoxData(raf, stblChild, 512)
                            if (d.size >= 16) codec = String(d, 12, 4, Charsets.ISO_8859_1).trim('\u0000', ' ').lowercase()
                        }
                    }
                    if (codec.lowercase() !in MP4_SUBTITLE_CODECS) return@forEachChild
                }
                val table = parseMp4SubtitleTable(raf, stblBox, codec, trackTimescale)
                if (table != null) {
                    chosenTable = table
                    chosenCodec = codec.ifBlank { codecHint }.lowercase()
                }
            }
            val table = chosenTable ?: throw IllegalArgumentException("未找到可解析的字幕轨")
            val offsets = buildMp4SampleOffsets(table.sizes, table.stsc, table.chunkOffsets)
            if (offsets.isEmpty()) return SubtitleText("", 0)
            if (offsets.size > MAX_SUBTITLE_SAMPLES) {
                throw IllegalArgumentException("字幕样本数 " + offsets.size + " 超过上限 " + MAX_SUBTITLE_SAMPLES)
            }
            val times = buildMp4SampleTimes(table, offsets.size)
            val lines = mutableListOf<String>()
            for (index in offsets.indices) {
                val size = table.sizes.getOrNull(index) ?: continue
                if (size <= 0 || size > MAX_SUBTITLE_BYTES) continue
                val offset = offsets[index]
                if (offset < 0 || offset + size > len) continue
                raf.seek(offset)
                val sample = ByteArray(size)
                raf.readFully(sample)
                val text = when (chosenCodec) {
                    "wvtt" -> decodeWvttSample(sample)
                    else -> decodeTx3gSample(sample)
                }
                if (text.isBlank()) continue
                val timestamp = times.getOrNull(index) ?: 0L
                text.split('\n').forEach { line ->
                    val trimmed = line.trim()
                    if (trimmed.isNotEmpty()) lines += "[" + VideoView.formatTimestamp(timestamp) + "] " + trimmed
                }
            }
            return SubtitleText(lines.joinToString("\n"), lines.size)
        }
    }

    private fun parseMp4SubtitleTable(raf: RandomAccessFile, stbl: Box, codec: String, timescale: Int): Mp4SubtitleTable? {
        val table = Mp4SubtitleTable()
        table.timescale = timescale
        forEachChild(raf, stbl) { child ->
            when (child.type) {
                "stts" -> {
                    val data = readBoxData(raf, child, 1024 * 1024)
                    if (data.size >= 8) {
                        val count = be32(data, 4).toInt().coerceAtLeast(0)
                        var pos = 8
                        for (i in 0 until count) {
                            if (pos + 8 > data.size) break
                            val sampleCount = be32(data, pos).toInt()
                            val delta = be32(data, pos + 4)
                            if (sampleCount > 0) table.stts += Mp4SttsEntry(sampleCount, delta)
                            pos += 8
                        }
                    }
                }
                "stsz" -> {
                    val data = readBoxData(raf, child, 1024 * 1024)
                    if (data.size >= 12) {
                        val fixedSize = be32(data, 4).toInt()
                        val sampleCount = be32(data, 8).toInt().coerceAtLeast(0)
                        if (sampleCount > MAX_SUBTITLE_SAMPLES) {
                            throw IllegalArgumentException("字幕样本数 " + sampleCount + " 超过上限 " + MAX_SUBTITLE_SAMPLES)
                        }
                        table.sizes = if (fixedSize > 0) {
                            IntArray(sampleCount) { fixedSize }
                        } else {
                            val maxByData = ((data.size - 12) / 4).coerceAtLeast(0)
                            val count = minOf(sampleCount, maxByData)
                            IntArray(count) { i -> be32(data, 12 + i * 4).toInt() }
                        }
                    }
                }
                "stsc" -> {
                    val data = readBoxData(raf, child, 1024 * 1024)
                    if (data.size >= 8) {
                        val count = be32(data, 4).toInt().coerceAtLeast(0)
                        var pos = 8
                        for (i in 0 until count) {
                            if (pos + 12 > data.size) break
                            val firstChunk = be32(data, pos).toInt()
                            val samplesPerChunk = be32(data, pos + 4).toInt()
                            if (firstChunk > 0 && samplesPerChunk > 0) {
                                table.stsc += Mp4StscEntry(firstChunk, samplesPerChunk)
                            }
                            pos += 12
                        }
                    }
                }
                "stco" -> {
                    val data = readBoxData(raf, child, 1024 * 1024)
                    if (data.size >= 8) {
                        val count = be32(data, 4).toInt().coerceAtLeast(0)
                        val maxByData = ((data.size - 8) / 4).coerceAtLeast(0)
                        val n = minOf(count, maxByData)
                        table.chunkOffsets = LongArray(n) { i -> be32(data, 8 + i * 4) }
                    }
                }
                "co64" -> {
                    val data = readBoxData(raf, child, 1024 * 1024)
                    if (data.size >= 8) {
                        val count = be32(data, 4).toInt().coerceAtLeast(0)
                        val maxByData = ((data.size - 8) / 8).coerceAtLeast(0)
                        val n = minOf(count, maxByData)
                        table.chunkOffsets = LongArray(n) { i -> be64(data, 8 + i * 8) }
                    }
                }
            }
        }
        if (table.timescale <= 0) table.timescale = 1000
        if (table.sizes.isEmpty() || table.chunkOffsets.isEmpty()) return null
        return table
    }

    private fun buildMp4SampleOffsets(sizes: IntArray, stsc: List<Mp4StscEntry>, chunks: LongArray): List<Long> {
        if (sizes.isEmpty() || chunks.isEmpty()) return emptyList()
        val offsets = mutableListOf<Long>()
        var sampleIndex = 0
        for (chunkIndex in chunks.indices) {
            val chunkNumber = chunkIndex + 1
            var samplesPerChunk = 1
            for (entry in stsc) {
                if (entry.firstChunk <= chunkNumber) samplesPerChunk = entry.samplesPerChunk else break
            }
            var offset = chunks[chunkIndex]
            for (i in 0 until samplesPerChunk) {
                if (sampleIndex >= sizes.size) break
                offsets += offset
                offset += sizes[sampleIndex].coerceAtLeast(0)
                sampleIndex++
            }
            if (sampleIndex >= sizes.size) break
        }
        return offsets
    }

    private fun buildMp4SampleTimes(table: Mp4SubtitleTable, sampleCount: Int): List<Long> {
        val times = mutableListOf<Long>()
        val timescale = if (table.timescale > 0) table.timescale else 1000
        var current = 0.0
        for (entry in table.stts) {
            val step = entry.delta * 1000.0 / timescale
            for (i in 0 until entry.count) {
                if (times.size >= sampleCount) break
                times += current.roundToLong()
                current += step
            }
            if (times.size >= sampleCount) break
        }
        while (times.size < sampleCount) {
            times += if (times.isEmpty()) 0L else times.last()
        }
        return times
    }

    private fun decodeTx3gSample(bytes: ByteArray): String {
        if (bytes.isEmpty()) return ""
        var payload = bytes
        if (bytes.size >= 2) {
            val declared = ((bytes[0].toInt() and 0xFF) shl 8) or (bytes[1].toInt() and 0xFF)
            if (declared > 0 && 2 + declared <= bytes.size) {
                payload = bytes.copyOfRange(2, 2 + declared)
            } else if (bytes.size > 2) {
                payload = bytes.copyOfRange(2, bytes.size)
            }
        }
        val text = when {
            payload.size >= 2 && payload[0] == 0xFF.toByte() && payload[1] == 0xFE.toByte() ->
                String(payload, 2, payload.size - 2, Charsets.UTF_16LE)
            payload.size >= 2 && payload[0] == 0xFE.toByte() && payload[1] == 0xFF.toByte() ->
                String(payload, 2, payload.size - 2, Charsets.UTF_16BE)
            else -> String(payload, Charsets.UTF_8)
        }
        return text.replace("\u0000", "").trim()
    }

    private fun decodeWvttSample(bytes: ByteArray): String {
        val out = mutableListOf<String>()
        collectWvttPayl(bytes, 0, bytes.size, out)
        return out.joinToString("\n").replace("\u0000", "").trim()
    }

    private fun collectWvttPayl(bytes: ByteArray, start: Int, end: Int, out: MutableList<String>, depth: Int = 0) {
        if (depth > 4) return
        var pos = start
        while (pos + 8 <= end) {
            val size = be32(bytes, pos).toInt()
            if (size < 8) break
            val type = String(bytes, pos + 4, 4, Charsets.ISO_8859_1)
            val boxEnd = minOf(pos + size, end)
            if (type == "payl") {
                val text = String(bytes, pos + 8, boxEnd - pos - 8, Charsets.UTF_8)
                if (text.isNotBlank()) out += text
            } else if (type == "vttc" || type == "vtte") {
                collectWvttPayl(bytes, pos + 8, boxEnd, out, depth + 1)
            }
            if (size <= 0) break
            pos = boxEnd
        }
    }

    // ---------- MKV / WebM ----------

    private data class MkvElem(val id: Long, val start: Long, val dataStart: Long, val end: Long, val unknownSize: Boolean)

    private class MkvTrack(
        var number: Int = 0,
        var type: Int = 0,
        var codec: String = "",
        var language: String = "und",
        var title: String = "",
        var width: Int = 0,
        var height: Int = 0,
        var channels: Int = 0,
        var sampleRate: Int = 0,
        var defaultDurationNs: Long = 0L,
    )

    private fun parseMkv(file: File): VideoMetadata {
        val len = file.length()
        var docType = "matroska"
        var segment: MkvElem? = null
        RandomAccessFile(file, "r").use { raf ->
            var pos = 0L
            while (pos + 4 <= len) {
                raf.seek(pos)
                val elem = readMkvElem(raf, len) ?: break
                if (elem.id == 0x1A45DFA3L) {
                    forEachMkvChild(raf, elem) { child ->
                        if (child.id == 0x4282L) {
                            val text = readMkvString(raf, child)
                            if (text.isNotBlank()) docType = text
                        }
                    }
                } else if (elem.id == 0x18538067L) {
                    segment = elem
                    break
                }
                if (elem.end <= pos) break
                pos = elem.end
            }
            val seg = segment ?: throw IllegalArgumentException("未找到 EBML Segment")
            var timecodeScale = 1_000_000L
            var durationTicks = 0.0
            val tracks = mutableListOf<MkvTrack>()
            forEachMkvChild(raf, seg) { child ->
                when (child.id) {
                    0x1549A966L -> parseMkvInfo(raf, child) { scale, duration ->
                        if (scale > 0) timecodeScale = scale
                        if (duration > 0.0) durationTicks = duration
                    }
                    0x1654AE6BL -> parseMkvTracks(raf, child) { track -> tracks += track }
                }
            }
            if (tracks.isEmpty()) throw IllegalArgumentException("Segment 中没有媒体轨")
            val video = tracks.firstOrNull { it.type == 1 }
            val durationMs = if (durationTicks > 0.0) {
                (durationTicks * timecodeScale / 1_000_000.0).roundToLong()
            } else {
                0L
            }
            val frameRate = video?.defaultDurationNs?.takeIf { it > 0L }?.let { 1_000_000_000.0 / it.toDouble() } ?: 0.0
            val audio = tracks.filter { it.type == 2 }.map { track ->
                VideoTrackInfo(
                    kind = "audio",
                    codec = displayCodec(track.codec),
                    language = track.language,
                    title = track.title,
                    channels = track.channels,
                    sampleRate = track.sampleRate,
                    trackNumber = track.number,
                )
            }
            val subtitles = tracks.filter { it.type == 17 }.map { track ->
                VideoTrackInfo(
                    kind = "subtitle",
                    codec = track.codec,
                    language = track.language,
                    title = track.title,
                    trackNumber = track.number,
                )
            }
            val bitrate = if (durationMs > 0) {
                ((file.length() * 8.0) / (durationMs / 1000.0) / 1000.0).roundToInt()
            } else {
                0
            }
            val container = if (docType.lowercase().contains("webm")) "webm" else "mkv"
            return VideoMetadata(
                container = container,
                durationMs = durationMs,
                width = video?.width ?: 0,
                height = video?.height ?: 0,
                rotation = 0,
                frameRate = frameRate,
                videoCodec = displayCodec(video?.codec.orEmpty()),
                bitrateKbps = bitrate,
                audioTracks = audio,
                subtitleTracks = subtitles,
                source = "pure",
                note = "总码率按文件体积与时长估算",
            )
        }
    }

    private fun parseMkvInfo(raf: RandomAccessFile, box: MkvElem, onValue: (Long, Double) -> Unit) {
        var scale = 0L
        var duration = 0.0
        forEachMkvChild(raf, box) { child ->
            when (child.id) {
                0x2AD7B1L -> scale = readMkvUInt(raf, child)
                0x4489L -> duration = readMkvFloat(raf, child)
            }
        }
        onValue(scale, duration)
    }

    private fun parseMkvTracks(raf: RandomAccessFile, box: MkvElem, onTrack: (MkvTrack) -> Unit) {
        forEachMkvChild(raf, box) { child ->
            if (child.id == 0xAEL) {
                val track = MkvTrack()
                forEachMkvChild(raf, child) { field ->
                    when (field.id) {
                        0xD7L -> track.number = readMkvUInt(raf, field).toInt()
                        0x83L -> track.type = readMkvUInt(raf, field).toInt()
                        0x86L -> track.codec = readMkvString(raf, field)
                        0x22B59CL -> track.language = readMkvString(raf, field)
                        0x22B59DL -> if (track.language.isBlank() || track.language == "und") track.language = readMkvString(raf, field)
                        0x536EL -> track.title = readMkvString(raf, field)
                        0x23E383L -> track.defaultDurationNs = readMkvUInt(raf, field)
                        0xE0L -> forEachMkvChild(raf, field) { video ->
                            when (video.id) {
                                0xB0L -> track.width = readMkvUInt(raf, video).toInt()
                                0xBAL -> track.height = readMkvUInt(raf, video).toInt()
                            }
                        }
                        0xE1L -> forEachMkvChild(raf, field) { audio ->
                            when (audio.id) {
                                0xB5L -> track.sampleRate = readMkvFloat(raf, audio).toInt()
                                0x9FL -> track.channels = readMkvUInt(raf, audio).toInt()
                            }
                        }
                    }
                }
                onTrack(track)
            }
        }
    }

    private fun extractMkvSubtitle(file: File, trackNumber: Int, codec: String): SubtitleText {
        val len = file.length()
        RandomAccessFile(file, "r").use { raf ->
            var segment: MkvElem? = null
            var pos = 0L
            while (pos + 4 <= len) {
                raf.seek(pos)
                val elem = readMkvElem(raf, len) ?: break
                if (elem.id == 0x18538067L) {
                    segment = elem
                    break
                }
                if (elem.end <= pos) break
                pos = elem.end
            }
            val seg = segment ?: throw IllegalArgumentException("未找到 EBML Segment")
            var timecodeScale = 1_000_000L
            val entries = mutableListOf<Pair<Long, String>>()
            forEachMkvChild(raf, seg) { child ->
                when (child.id) {
                    0x1549A966L -> parseMkvInfo(raf, child) { scale, _ ->
                        if (scale > 0) timecodeScale = scale
                    }
                    0x1F43B675L -> parseMkvCluster(raf, child, trackNumber, codec, timecodeScale) { timestamp, text ->
                        entries += timestamp to text
                    }
                }
            }
            val lines = mutableListOf<String>()
            entries.sortedBy { it.first }.forEach { (timestamp, text) ->
                val cleaned = cleanMkvSubtitle(text, codec)
                cleaned.split('\n').forEach { line ->
                    val trimmed = line.trim()
                    if (trimmed.isNotEmpty()) lines += "[" + VideoView.formatTimestamp(timestamp) + "] " + trimmed
                }
            }
            return SubtitleText(lines.joinToString("\n"), lines.size)
        }
    }

    private fun parseMkvCluster(
        raf: RandomAccessFile,
        cluster: MkvElem,
        targetTrack: Int,
        codec: String,
        timecodeScale: Long,
        onBlock: (Long, String) -> Unit,
    ) {
        var clusterTime = 0L
        var pos = cluster.dataStart
        while (pos < cluster.end) {
            raf.seek(pos)
            val child = readMkvElem(raf, cluster.end) ?: break
            when (child.id) {
                0xE7L -> clusterTime = readMkvUInt(raf, child)
                0xA3L -> handleMkvBlock(raf, child, targetTrack, codec, clusterTime, timecodeScale, onBlock)
                0xA0L -> {
                    var innerPos = child.dataStart
                    while (innerPos < child.end) {
                        raf.seek(innerPos)
                        val inner = readMkvElem(raf, child.end) ?: break
                        if (inner.id == 0xA1L) {
                            handleMkvBlock(raf, inner, targetTrack, codec, clusterTime, timecodeScale, onBlock)
                        }
                        if (inner.end <= innerPos) break
                        innerPos = inner.end
                    }
                }
            }
            if (child.end <= pos) break
            pos = child.end
        }
    }

    private fun handleMkvBlock(
        raf: RandomAccessFile,
        block: MkvElem,
        targetTrack: Int,
        codec: String,
        clusterTime: Long,
        timecodeScale: Long,
        onBlock: (Long, String) -> Unit,
    ) {
        val length = block.end - block.dataStart
        if (length <= 4 || length > MAX_MKV_BLOCK_BYTES) return
        raf.seek(block.dataStart)
        val bytes = ByteArray(length.toInt())
        raf.readFully(bytes)
        val trackResult = readVintFromBytes(bytes, 0)
        val trackNumber = trackResult.first.toInt()
        val headerOffset = trackResult.second
        if (trackNumber != targetTrack || headerOffset + 3 > bytes.size) return
        val signedRelative = (((bytes[headerOffset].toInt() and 0xFF) shl 8) or (bytes[headerOffset + 1].toInt() and 0xFF)).toShort().toInt()
        val flags = bytes[headerOffset + 2].toInt() and 0xFF
        if ((flags and 0x06) != 0) return
        val payload = bytes.copyOfRange(headerOffset + 3, bytes.size)
        val timestampMs = ((clusterTime + signedRelative.toLong()) * timecodeScale / 1_000_000.0)
        val text = when (codec) {
            "S_TEXT/UTF8", "S_TEXT/WEBVTT" -> String(payload, Charsets.UTF_8)
            "S_TEXT/ASS", "S_TEXT/SSA" -> {
                val raw = String(payload, Charsets.UTF_8)
                val parts = raw.split(',', limit = 9)
                if (parts.size >= 9) parts[8] else raw
            }
            else -> ""
        }.replace("\u0000", "").trim()
        if (text.isNotEmpty()) onBlock(timestampMs.roundToLong(), text)
    }

    private fun cleanMkvSubtitle(text: String, codec: String): String {
        if (codec != "S_TEXT/ASS" && codec != "S_TEXT/SSA") return text
        return text.replace(Regex("\\{[^}]*\\}"), "").trim()
    }

    private fun readVintFromBytes(bytes: ByteArray, offset: Int): Pair<Long, Int> {
        if (offset >= bytes.size) return 0L to bytes.size
        val first = bytes[offset].toInt() and 0xFF
        var mask = 0x80
        var length = 1
        while (length <= 8 && (first and mask) == 0) {
            mask = mask shr 1
            length++
        }
        var value = (first and (mask - 1)).toLong()
        var pos = offset + 1
        for (i in 1 until length) {
            if (pos >= bytes.size) return value to pos
            value = (value shl 8) or (bytes[pos].toLong() and 0xFF)
            pos++
        }
        return value to pos
    }

    // ---------- 通用辅助 ----------

    private fun readMkvElem(raf: RandomAccessFile, limit: Long): MkvElem? {
        if (raf.filePointer >= limit) return null
        val start = raf.filePointer
        val id = readVintId(raf) ?: return null
        val size = readVintSize(raf) ?: return null
        val dataStart = raf.filePointer
        val unknown = size < 0
        val end = if (unknown) limit else minOf(limit, dataStart + size)
        if (dataStart > limit) return null
        return MkvElem(id, start, dataStart, end, unknown)
    }

    private fun readVintId(raf: RandomAccessFile): Long? {
        val first = raf.read()
        if (first < 0) return null
        var mask = 0x80
        var length = 1
        while (length <= 4 && (first and mask) == 0) {
            mask = mask shr 1
            length++
        }
        if (length > 4) return null
        var value = (first and 0xFF).toLong()
        for (i in 1 until length) {
            val next = raf.read()
            if (next < 0) return null
            value = (value shl 8) or next.toLong()
        }
        return value
    }

    private fun readVintSize(raf: RandomAccessFile): Long? {
        val first = raf.read()
        if (first < 0) return null
        var mask = 0x80
        var length = 1
        while (length <= 8 && (first and mask) == 0) {
            mask = mask shr 1
            length++
        }
        if (length > 8) return null
        var value = (first and (mask - 1)).toLong()
        var allOnes = value == (mask - 1).toLong()
        for (i in 1 until length) {
            val next = raf.read()
            if (next < 0) return null
            value = (value shl 8) or next.toLong()
            allOnes = allOnes && next == 0xFF
        }
        return if (allOnes) -1L else value
    }

    private fun forEachMkvChild(raf: RandomAccessFile, parent: MkvElem, action: (MkvElem) -> Unit) {
        var pos = parent.dataStart
        while (pos < parent.end) {
            raf.seek(pos)
            val child = readMkvElem(raf, parent.end) ?: break
            action(child)
            if (child.end <= pos) break
            pos = child.end
        }
    }

    private fun readMkvBytes(raf: RandomAccessFile, elem: MkvElem, max: Int): ByteArray {
        val length = (elem.end - elem.dataStart).coerceAtLeast(0L)
        if (length <= 0 || length > max) return ByteArray(0)
        raf.seek(elem.dataStart)
        val bytes = ByteArray(length.toInt())
        raf.readFully(bytes)
        return bytes
    }

    private fun readMkvString(raf: RandomAccessFile, elem: MkvElem): String =
        String(readMkvBytes(raf, elem, 4096), Charsets.UTF_8).replace("\u0000", "").trim()

    private fun readMkvUInt(raf: RandomAccessFile, elem: MkvElem): Long {
        val bytes = readMkvBytes(raf, elem, 8)
        var value = 0L
        for (byte in bytes) value = (value shl 8) or (byte.toLong() and 0xFF)
        return value
    }

    private fun readMkvFloat(raf: RandomAccessFile, elem: MkvElem): Double {
        val bytes = readMkvBytes(raf, elem, 8)
        return when (bytes.size) {
            4 -> ByteBuffer.wrap(bytes).float.toDouble()
            8 -> ByteBuffer.wrap(bytes).double
            else -> 0.0
        }
    }

    private fun forEachChild(raf: RandomAccessFile, parent: Box, action: (Box) -> Unit) {
        var pos = parent.dataStart
        while (pos + 8 <= parent.end) {
            val child = readBox(raf, pos, parent.end) ?: break
            action(child)
            if (child.end <= pos) break
            pos = child.end
        }
    }

    private fun readBox(raf: RandomAccessFile, pos: Long, limit: Long): Box? {
        if (pos + 8 > limit) return null
        raf.seek(pos)
        val size32 = raf.readInt().toLong() and 0xFFFFFFFFL
        val typeBytes = ByteArray(4)
        raf.readFully(typeBytes)
        val type = String(typeBytes, Charsets.ISO_8859_1)
        var size = size32
        var header = 8L
        if (size == 1L) {
            if (pos + 16 > limit) return null
            size = raf.readLong()
            header = 16L
        } else if (size == 0L) {
            size = limit - pos
        }
        if (size < header) return null
        val end = minOf(limit, pos + size)
        val dataStart = pos + header
        if (dataStart > end) return null
        return Box(type, pos, dataStart, end)
    }

    private fun readBoxData(raf: RandomAccessFile, box: Box, max: Int): ByteArray {
        val length = (box.end - box.dataStart).coerceAtLeast(0L)
        if (length <= 0 || length > max) return ByteArray(0)
        raf.seek(box.dataStart)
        val data = ByteArray(length.toInt())
        raf.readFully(data)
        return data
    }

    private fun readHeader(file: File, count: Int): ByteArray {
        return runCatching {
            file.inputStream().use { input ->
                val buffer = ByteArray(count)
                val read = input.read(buffer)
                if (read <= 0) ByteArray(0) else buffer.copyOf(read)
            }
        }.getOrDefault(ByteArray(0))
    }

    private fun looksMp4(header: ByteArray): Boolean {
        if (header.size < 8) return false
        val type = String(header, 4, 4, Charsets.ISO_8859_1)
        return type == "ftyp" || type == "moov" || type == "wide" || type == "mdat"
    }

    private fun looksMkv(header: ByteArray): Boolean {
        if (header.size < 4) return false
        return (header[0].toInt() and 0xFF) == 0x1A && (header[1].toInt() and 0xFF) == 0x45 &&
            (header[2].toInt() and 0xFF) == 0xDF && (header[3].toInt() and 0xFF) == 0xA3
    }

    private fun displayCodec(raw: String): String {
        return when (raw.trim()) {
            "avc1", "avc3", "V_MPEG4/ISO/AVC" -> "h264"
            "hvc1", "hev1", "V_MPEGH/ISO/HEVC" -> "hevc"
            "vp09", "V_VP9" -> "vp9"
            "V_VP8" -> "vp8"
            "av01", "V_AV1" -> "av1"
            "mp4v" -> "mpeg4"
            "mp4a", "A_AAC", "A_AAC/MPEG4/LC" -> "aac"
            "ac-3", "A_AC3" -> "ac3"
            "ec-3", "A_EAC3" -> "eac3"
            "Opus", "A_OPUS" -> "opus"
            "alac" -> "alac"
            "A_VORBIS" -> "vorbis"
            "A_MPEG/L3" -> "mp3"
            else -> raw.trim()
        }
    }

    private fun hex(bytes: ByteArray): String =
        if (bytes.isEmpty()) "空" else bytes.joinToString(" ") { String.format("%02X", it.toInt() and 0xFF) }

    private fun u16(data: ByteArray, offset: Int): Int =
        ((data[offset].toInt() and 0xFF) shl 8) or (data[offset + 1].toInt() and 0xFF)

    private fun be16(data: ByteArray, offset: Int): Int = u16(data, offset)

    private fun be32(data: ByteArray, offset: Int): Long {
        return ((data[offset].toLong() and 0xFF) shl 24) or
            ((data[offset + 1].toLong() and 0xFF) shl 16) or
            ((data[offset + 2].toLong() and 0xFF) shl 8) or
            (data[offset + 3].toLong() and 0xFF)
    }

    private fun be64(data: ByteArray, offset: Int): Long {
        var value = 0L
        for (i in 0 until 8) value = (value shl 8) or (data[offset + i].toLong() and 0xFF)
        return value
    }
}
