package com.riolu.vpn.core.agent.multimodal

import android.graphics.Bitmap
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import com.riolu.vpn.core.agent.video.VideoMetadata
import com.riolu.vpn.core.agent.video.VideoTrackInfo
import com.riolu.vpn.core.agent.video.VideoView
import java.io.ByteArrayOutputStream
import java.io.File

/** Android 侧抽帧结果：成功返回 JPEG 字节与输出尺寸，失败给出可读原因 */
sealed class AndroidFrameResult {
    data class Success(val bytes: ByteArray, val width: Int, val height: Int) : AndroidFrameResult()
    data class Failure(val reason: String) : AndroidFrameResult()
}

/**
 * Android 平台媒体能力兜底：MediaMetadataRetriever/MediaExtractor 读取非 MP4/MKV 容器元数据，
 * 以及按时间点解码视频帧并编码为统一 JPEG。纯 JDK 解析失败时才走这里，结果标注来源为 android。
 */
class AndroidVideoSupport {

    /** 平台探测元数据；完全读不到信息时返回 null，不伪造时长/分辨率 */
    fun probe(source: File): VideoMetadata? {
        if (!source.isFile) return null
        var durationMs = 0L
        var width = 0
        var height = 0
        var rotation = 0
        var bitrate = 0
        var frameRate = 0.0
        var mime = ""
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(source.absolutePath)
            durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            width = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
            height = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
            rotation = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
            bitrate = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_BITRATE)?.toIntOrNull() ?: 0
            frameRate = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_CAPTURE_FRAMERATE)?.toDoubleOrNull() ?: 0.0
            mime = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_MIMETYPE).orEmpty()
        } catch (t: Throwable) {
            return null
        } finally {
            runCatching { retriever.release() }
        }
        val audioTracks = mutableListOf<VideoTrackInfo>()
        val subtitleTracks = mutableListOf<VideoTrackInfo>()
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(source.absolutePath)
            for (index in 0 until extractor.trackCount) {
                val format = extractor.getTrackFormat(index)
                val trackMime = format.getString(MediaFormat.KEY_MIME).orEmpty()
                val language = format.getString(MediaFormat.KEY_LANGUAGE).orEmpty().ifBlank { "und" }
                when {
                    trackMime.startsWith("audio/") -> {
                        audioTracks += VideoTrackInfo(
                            kind = "audio",
                            codec = trackMime.removePrefix("audio/"),
                            language = language,
                            channels = format.intOrZero(MediaFormat.KEY_CHANNEL_COUNT),
                            sampleRate = format.intOrZero(MediaFormat.KEY_SAMPLE_RATE),
                            trackNumber = index,
                        )
                    }
                    trackMime.startsWith("text/") || trackMime.contains("subtitle") ||
                        trackMime.contains("ttml") || trackMime.contains("subrip") -> {
                        subtitleTracks += VideoTrackInfo(
                            kind = "subtitle",
                            codec = trackMime,
                            language = language,
                            trackNumber = index,
                        )
                    }
                }
            }
        } catch (_: Throwable) {
            // 轨道枚举失败不影响已拿到的时长与分辨率
        } finally {
            runCatching { extractor.release() }
        }
        if (durationMs <= 0L && width <= 0 && height <= 0 && audioTracks.isEmpty()) return null
        val container = when {
            mime.contains("mp4", ignoreCase = true) -> "mp4"
            mime.contains("matroska", ignoreCase = true) -> "mkv"
            mime.contains("webm", ignoreCase = true) -> "webm"
            else -> source.extension.lowercase().ifBlank { "media" }
        }
        return VideoMetadata(
            container = container,
            durationMs = durationMs,
            width = width,
            height = height,
            rotation = rotation,
            frameRate = frameRate,
            videoCodec = mime,
            bitrateKbps = if (bitrate > 0) bitrate / 1000 else 0,
            audioTracks = audioTracks,
            subtitleTracks = subtitleTracks,
            source = "android",
            note = "Android 媒体探测（容器/编码信息来自平台元数据）",
        )
    }

    /** 按时间点解码一帧并缩放编码为 JPEG；失败时明确返回原因，不返回空成功 */
    fun extractFrame(
        source: File,
        timestampMs: Long,
        maxLongEdge: Int = ImageEncodingPolicy.MAX_LONG_EDGE,
    ): AndroidFrameResult {
        if (!source.isFile) return AndroidFrameResult.Failure("视频原件不存在：" + source.name)
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(source.absolutePath)
            val timeUs = timestampMs.coerceAtLeast(0L) * 1000L
            var bitmap = retriever.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST)
            if (bitmap == null) bitmap = retriever.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
            if (bitmap == null) {
                val durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
                val fallbackMs = if (durationMs > 1000L) durationMs - 1000L else 0L
                bitmap = retriever.getFrameAtTime(fallbackMs * 1000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
            }
            if (bitmap == null) {
                return AndroidFrameResult.Failure(
                    "无法在 " + VideoView.formatTimestamp(timestampMs) + " 解码画面帧（编码可能不受支持或时间点超出范围）",
                )
            }
            val plan = ImageEncodingPolicy.planOutput(bitmap.width, bitmap.height, maxLongEdge)
            val scaled = if (bitmap.width == plan.width && bitmap.height == plan.height) {
                bitmap
            } else {
                val created = Bitmap.createScaledBitmap(bitmap, plan.width, plan.height, true)
                if (created !== bitmap) bitmap.recycle()
                created
            }
            val width = scaled.width
            val height = scaled.height
            var quality = 82
            var bytes: ByteArray? = null
            while (quality >= 40) {
                val stream = ByteArrayOutputStream()
                scaled.compress(Bitmap.CompressFormat.JPEG, quality, stream)
                val candidate = stream.toByteArray()
                if (candidate.size <= ImageEncodingPolicy.MAX_RAW_BYTES_PER_IMAGE || quality == 40) {
                    bytes = candidate
                    break
                }
                quality -= 14
            }
            scaled.recycle()
            if (bytes == null || bytes.isEmpty()) return AndroidFrameResult.Failure("画面帧 JPEG 编码失败")
            return AndroidFrameResult.Success(bytes, width, height)
        } catch (t: Throwable) {
            return AndroidFrameResult.Failure("抽帧失败：" + (t.message ?: t.javaClass.simpleName))
        } finally {
            runCatching { retriever.release() }
        }
    }

    private fun MediaFormat.intOrZero(key: String): Int = runCatching {
        if (containsKey(key)) getInteger(key) else 0
    }.getOrDefault(0)
}
