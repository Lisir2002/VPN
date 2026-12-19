package com.riolu.vpn.core.agent.video

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Locale

/** 单条媒体轨的元信息：视频/音频/字幕轨共用，按 [kind] 区分字段使用方式 */
data class VideoTrackInfo(
    val kind: String,
    val codec: String,
    val language: String = "",
    val title: String = "",
    val channels: Int = 0,
    val sampleRate: Int = 0,
    val width: Int = 0,
    val height: Int = 0,
    /** 原始容器内编号（如 MKV TrackNumber），供字幕提取定位轨道；MP4 为 0 */
    val trackNumber: Int = 0,
)

/** 视频/音频容器元数据；[errorCode] 非空表示未解析成功，不伪装成已知字段 */
data class VideoMetadata(
    val container: String = "",
    val durationMs: Long = 0L,
    val width: Int = 0,
    val height: Int = 0,
    val rotation: Int = 0,
    val frameRate: Double = 0.0,
    val videoCodec: String = "",
    val bitrateKbps: Int = 0,
    val audioTracks: List<VideoTrackInfo> = emptyList(),
    val subtitleTracks: List<VideoTrackInfo> = emptyList(),
    /** pure：应用内解析（MP4/MKV）；android：Android 媒体探测兜底 */
    val source: String = "",
    val note: String = "",
    val errorCode: String = "",
    val error: String = "",
) {
    val parsed: Boolean get() = errorCode.isBlank() && (durationMs > 0 || width > 0 || audioTracks.isNotEmpty())
}

/** 软字幕提取结果；[text] 为 null 时 [note] 说明原因，不把未提取说成无字幕 */
data class SubtitleExtraction(
    val text: String? = null,
    val lineCount: Int = 0,
    val trackCodec: String = "",
    val tracksFound: Int = 0,
    val supported: Boolean = false,
    val note: String = "",
)

/** 一个抽帧槽位：index 从 1 开始，timestampMs 为采样时间点 */
data class FrameSlot(val index: Int, val timestampMs: Long)

/** 均匀抽帧计划；同一视频的 interval/range 生成稳定 planTag，分页与台账按 planTag 隔离 */
data class FramePlan(
    val intervalMs: Long,
    val startMs: Long,
    val endMs: Long,
    val slots: List<FrameSlot>,
    val planTag: String,
) {
    val totalFrames: Int get() = slots.size
    fun label(): String = "间隔 " + (intervalMs / 1000) + "s，范围 " +
        VideoView.formatDuration(startMs) + "–" + VideoView.formatDuration(endMs)
}

sealed class FramePlanResult {
    data class Ok(val plan: FramePlan) : FramePlanResult()
    data class Error(val message: String) : FramePlanResult()
}

/**
 * 抽帧计划：按固定间隔均匀采样，时间点从 start 开始，严格小于 end（或视频时长）。
 * 不静默截断开头或结尾；超过单计划上限直接报错并给出调大间隔/缩小范围的建议。
 */
object VideoFramePlan {
    const val DEFAULT_INTERVAL_SECONDS = 30
    const val MIN_INTERVAL_SECONDS = 1
    const val MAX_INTERVAL_SECONDS = 600
    const val MAX_PLAN_FRAMES = 600

    fun plan(durationMs: Long, intervalSeconds: Int, startSeconds: Int, endSeconds: Int): FramePlanResult {
        if (durationMs <= 0L) {
            return FramePlanResult.Error("视频时长未知或为 0，无法制定抽帧计划；请先用 attachment_inspect 确认元数据是否解析成功。")
        }
        if (intervalSeconds !in MIN_INTERVAL_SECONDS..MAX_INTERVAL_SECONDS) {
            return FramePlanResult.Error("interval_seconds 必须在 " + MIN_INTERVAL_SECONDS + ".." + MAX_INTERVAL_SECONDS + " 之间：当前 " + intervalSeconds + "。")
        }
        if (startSeconds < 0) return FramePlanResult.Error("start_seconds 不能为负数：当前 " + startSeconds + "。")
        if (endSeconds < 0) return FramePlanResult.Error("end_seconds 不能为负数：当前 " + endSeconds + "。")
        val intervalMs = intervalSeconds * 1000L
        val startMs = startSeconds * 1000L
        if (startMs >= durationMs) {
            return FramePlanResult.Error(
                "start_seconds=" + startSeconds + " 已超出视频时长 " + VideoView.formatDuration(durationMs) + "（" + durationMs + " ms）。",
            )
        }
        val desiredEndMs = if (endSeconds > 0) endSeconds * 1000L else durationMs
        val endMs = minOf(desiredEndMs, durationMs)
        if (endMs <= startMs) {
            return FramePlanResult.Error(
                "end_seconds=" + endSeconds + " 必须大于 start_seconds=" + startSeconds + " 且不超出视频时长。",
            )
        }
        val slots = mutableListOf<FrameSlot>()
        var time = startMs
        var index = 1
        while (time < endMs) {
            slots += FrameSlot(index, time)
            index++
            time += intervalMs
        }
        if (slots.isEmpty()) slots += FrameSlot(1, startMs)
        if (slots.size > MAX_PLAN_FRAMES) {
            return FramePlanResult.Error(
                "按当前参数计划生成 " + slots.size + " 帧，超过单计划上限 " + MAX_PLAN_FRAMES +
                    "；请增大 interval_seconds 或缩小 start/end 范围。",
            )
        }
        val planTag = "i" + intervalMs + "-s" + startMs + "-e" + endMs
        return FramePlanResult.Ok(FramePlan(intervalMs, startMs, endMs, slots, planTag))
    }
}

/** 一帧已落盘的视频抽帧产物；留在会话附件缓存，不写工作区 */
data class VideoFrameRecord(
    val id: String,
    val sourceAttachmentId: String,
    val sourceMessageId: String,
    val sourceOriginalName: String,
    val index: Int,
    val timestampMs: Long,
    val totalFrames: Int,
    val intervalMs: Long,
    val planTag: String,
    val width: Int,
    val height: Int,
    val mime: String,
    val size: Long,
    val relativePath: String,
    val createdAt: Long,
) {
    fun encode(): JSONObject = JSONObject()
        .put("id", id)
        .put("sourceAttachmentId", sourceAttachmentId)
        .put("sourceMessageId", sourceMessageId)
        .put("sourceOriginalName", sourceOriginalName)
        .put("index", index)
        .put("timestampMs", timestampMs)
        .put("totalFrames", totalFrames)
        .put("intervalMs", intervalMs)
        .put("planTag", planTag)
        .put("width", width)
        .put("height", height)
        .put("mime", mime)
        .put("size", size)
        .put("relativePath", relativePath)
        .put("createdAt", createdAt)

    companion object {
        fun decode(obj: JSONObject): VideoFrameRecord = VideoFrameRecord(
            id = obj.optString("id"),
            sourceAttachmentId = obj.optString("sourceAttachmentId"),
            sourceMessageId = obj.optString("sourceMessageId"),
            sourceOriginalName = obj.optString("sourceOriginalName"),
            index = obj.optInt("index", 0),
            timestampMs = obj.optLong("timestampMs", 0L),
            totalFrames = obj.optInt("totalFrames", 0),
            intervalMs = obj.optLong("intervalMs", 0L),
            planTag = obj.optString("planTag"),
            width = obj.optInt("width", 0),
            height = obj.optInt("height", 0),
            mime = obj.optString("mime", "image/jpeg"),
            size = obj.optLong("size", 0L),
            relativePath = obj.optString("relativePath"),
            createdAt = obj.optLong("createdAt", 0L),
        )
    }
}

/** 抽帧产物持久化；每个会话收件箱一个 video_frames.json */
class VideoFrameStore(private val root: File) {

    private fun recordFile(): File = File(root, "video_frames.json")

    fun load(): List<VideoFrameRecord> {
        val file = recordFile()
        if (!file.isFile) return emptyList()
        return runCatching {
            val array = JSONArray(file.readText())
            (0 until array.length()).mapNotNull { index ->
                array.optJSONObject(index)?.let { VideoFrameRecord.decode(it) }
            }
        }.getOrDefault(emptyList())
    }

    fun get(id: String): VideoFrameRecord? = load().firstOrNull { it.id == id }

    fun bySource(sourceAttachmentId: String): List<VideoFrameRecord> =
        load().filter { it.sourceAttachmentId == sourceAttachmentId }

    fun upsertAll(records: List<VideoFrameRecord>) {
        val current = load().toMutableList()
        records.forEach { record ->
            val index = current.indexOfFirst { it.id == record.id }
            if (index >= 0) current[index] = record else current.add(record)
        }
        persist(current)
    }

    private fun persist(records: List<VideoFrameRecord>) {
        root.mkdirs()
        val array = JSONArray()
        records.forEach { array.put(it.encode()) }
        val tmp = File(root, "video_frames.json.tmp")
        tmp.writeText(array.toString())
        val target = recordFile()
        if (tmp.renameTo(target)) return
        target.writeText(array.toString())
        tmp.delete()
    }
}

/** 媒体元数据与内容通道的可读渲染；纯函数，供 inspect/extract/测试共用 */
object VideoView {

    fun formatDuration(ms: Long): String {
        if (ms <= 0L) return "未知"
        val totalSec = ms / 1000
        val hours = totalSec / 3600
        val minutes = (totalSec % 3600) / 60
        val seconds = totalSec % 60
        return if (hours > 0) {
            String.format(Locale.ROOT, "%d:%02d:%02d", hours, minutes, seconds)
        } else {
            String.format(Locale.ROOT, "%02d:%02d", minutes, seconds)
        }
    }

    fun formatDurationWithSeconds(ms: Long): String {
        if (ms <= 0L) return "未知"
        return formatDuration(ms) + "（" + String.format(Locale.ROOT, "%.1f", ms / 1000.0) + " 秒）"
    }

    fun formatTimestamp(ms: Long): String {
        val total = ms.coerceAtLeast(0L)
        val hours = total / 3_600_000
        val minutes = (total % 3_600_000) / 60_000
        val seconds = (total % 60_000) / 1000
        val millis = total % 1000
        return if (hours > 0) {
            String.format(Locale.ROOT, "%d:%02d:%02d.%03d", hours, minutes, seconds, millis)
        } else {
            String.format(Locale.ROOT, "%02d:%02d.%03d", minutes, seconds, millis)
        }
    }

    fun metadataLines(meta: VideoMetadata, label: String = "视频元数据"): List<String> {
        if (!meta.parsed) {
            val reason = meta.error.ifBlank { "未解析到时长或分辨率" }
            return listOf(label + "：未解析（" + reason + "）")
        }
        val lines = mutableListOf<String>()
        val parser = when (meta.source) {
            "pure" -> "应用内解析"
            "android" -> "Android 媒体探测"
            else -> meta.source.ifBlank { "未知" }
        }
        val resolution = if (meta.width > 0 && meta.height > 0) {
            meta.width.toString() + "x" + meta.height +
                (if (meta.rotation != 0) "（旋转 " + meta.rotation + "°）" else "")
        } else {
            "未知"
        }
        val fps = if (meta.frameRate > 0.0) String.format(Locale.ROOT, "%.2f fps", meta.frameRate) else "未知"
        val bitrate = if (meta.bitrateKbps > 0) "约 " + meta.bitrateKbps + " kbps" else "未知"
        lines += label + "：容器 " + meta.container.ifBlank { "未知" } +
            " · 时长 " + formatDurationWithSeconds(meta.durationMs) +
            " · 分辨率 " + resolution +
            " · 帧率 " + fps +
            " · 视频编码 " + meta.videoCodec.ifBlank { "未知" } +
            " · 总码率 " + bitrate +
            " · 解析方式 " + parser
        if (meta.note.isNotBlank()) lines += "元数据说明：" + meta.note
        lines += audioSummary(meta)
        lines += subtitleSummary(meta)
        return lines
    }

    private fun audioSummary(meta: VideoMetadata): String {
        if (meta.audioTracks.isEmpty()) return "音轨：无"
        val parts = meta.audioTracks.map { track ->
            val details = mutableListOf<String>()
            if (track.sampleRate > 0) details += track.sampleRate.toString() + " Hz"
            if (track.channels > 0) details += track.channels.toString() + " 声道"
            if (track.language.isNotBlank() && track.language != "und") details += "语言 " + track.language
            track.codec.ifBlank { "未知编码" } + if (details.isEmpty()) "" else "（" + details.joinToString("，") + "）"
        }
        return "音轨：" + meta.audioTracks.size + " 条（" + parts.joinToString("；") + "）"
    }

    private fun subtitleSummary(meta: VideoMetadata): String {
        if (meta.subtitleTracks.isEmpty()) return "字幕轨：无"
        val parts = meta.subtitleTracks.map { track ->
            val supported = VideoProbe.isSubtitleTrackSupported(meta.container, track.codec)
            val status = if (supported) "可提取文字" else "当前不支持文字提取（需 ASR）"
            val lang = if (track.language.isNotBlank() && track.language != "und") "，语言 " + track.language else ""
            track.codec.ifBlank { "未知格式" } + lang + "；" + status
        }
        return "字幕轨：" + meta.subtitleTracks.size + " 条（" + parts.joinToString("；") + "）"
    }

    /** 内容通道声明：固定列事实，未提供内容时必须明确写未提供，不制造已读全的假象 */
    fun contentChannels(
        meta: VideoMetadata,
        framesDelivered: Int,
        subtitleState: String,
        subtitleAvailable: Boolean,
        transcriptAvailable: Boolean = false,
    ): List<String> {
        val metaState = if (meta.parsed) "✔（已解析）" else "✘（未解析）"
        val frameState = if (framesDelivered > 0) "✔（已返回 " + framesDelivered + " 帧）" else "✘（尚未抽帧，用 video_frames）"
        val audioState = when {
            meta.audioTracks.isEmpty() -> "✘（无音轨）"
            transcriptAvailable -> "✔（已转写）"
            else -> "✘（未转写，ASR 未就绪）"
        }
        val line = "内容通道：元数据 " + metaState + "；画面 " + frameState + "；音频 " + audioState + "；字幕 " + subtitleState
        val readability = if (framesDelivered > 0 || subtitleAvailable || transcriptAvailable) {
            val provided = mutableListOf<String>()
            if (framesDelivered > 0) provided += framesDelivered.toString() + " 帧画面"
            if (subtitleAvailable) provided += "字幕文本"
            if (transcriptAvailable) provided += "音频转写"
            "内容可读性：部分（已提供 " + provided.joinToString("、") + "；其余通道未提供）"
        } else {
            "内容可读性：0%（仅元数据与文件事实，未提供画面帧、音频转写或字幕文本）"
        }
        return listOf(line, readability)
    }
}
