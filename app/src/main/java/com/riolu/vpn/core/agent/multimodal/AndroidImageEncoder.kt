package com.riolu.vpn.core.agent.multimodal

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Rect
import android.media.ExifInterface
import android.util.Base64
import com.riolu.vpn.core.agent.AttachmentRecord
import java.io.ByteArrayOutputStream
import java.io.File

/** 源图的原始边界与 EXIF 校正后的源图尺寸 */
data class ImageSourceInfo(
    val rawWidth: Int,
    val rawHeight: Int,
    val orientation: Int,
    val sourceWidth: Int,
    val sourceHeight: Int,
)

/** 区域编码结果：成功时同时返回媒体描述与 JPEG 字节，失败时给出可读原因 */
sealed class RegionEncodeResult {
    data class Success(val media: EncodedMedia, val bytes: ByteArray) : RegionEncodeResult()
    data class Failure(val reason: String) : RegionEncodeResult()
}

/**
 * 图像解码与转码：读取收件箱原件，按 EXIF 方向校正，在**源图像素坐标**上区域解码并按预算编码为 JPEG。
 *
 * 概览/首屏预览与切片彻底分离：切片不再从降采样后的预览位图裁剪，而是按源图坐标映射到
 * 原始像素矩形后用 BitmapRegionDecoder 解码该区域，再统一缩放编码；这样 1080 宽的 ROI
 * 不会因为整图降采样而变成 67 宽。格式不支持区域解码时仅在图片像素规模较小时回退整图解码，
 * 否则明确失败，绝不静默缩小。
 */
class AndroidImageEncoder {

    /** 探测源图尺寸与 EXIF 方向；文件缺失或损坏返回 null */
    fun probe(record: AttachmentRecord, inboxRoot: File): ImageSourceInfo? {
        val source = File(inboxRoot, record.relativePath)
        if (!source.isFile) return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(source.absolutePath, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        val orientation = readOrientation(source)
        val (sourceWidth, sourceHeight) = ImageEncodingPolicy.orientedDimensions(
            bounds.outWidth, bounds.outHeight, orientation,
        )
        return ImageSourceInfo(
            rawWidth = bounds.outWidth,
            rawHeight = bounds.outHeight,
            orientation = orientation,
            sourceWidth = sourceWidth,
            sourceHeight = sourceHeight,
        )
    }

    /** 探测纯文件图像尺寸（已按 EXIF 方向校正），供切片文件与诊断使用 */
    fun probeFile(file: File): Pair<Int, Int>? {
        if (!file.isFile) return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        val orientation = readOrientation(file)
        return ImageEncodingPolicy.orientedDimensions(bounds.outWidth, bounds.outHeight, orientation)
    }

    /**
     * 编码初始上下文预览：普通图使用概览层整图；长图使用可读首屏预览（带源图区域与缩放映射）。
     */
    fun encodeInitial(record: AttachmentRecord, inboxRoot: File): EncodedMedia? {
        val info = probe(record, inboxRoot) ?: return null
        val plan = ImageEncodingPolicy.initialPreviewPlan(info.sourceWidth, info.sourceHeight) ?: return null
        if (plan.partial || plan.tier == MediaTier.COVER) {
            val result = encodeRegion(
                record = record,
                inboxRoot = inboxRoot,
                rect = plan.sourceRect,
                tier = plan.tier,
                mediaId = record.id,
                sourceName = record.originalName,
                expectedOutput = plan.output,
                info = info,
            )
            return (result as? RegionEncodeResult.Success)?.media
        }
        val source = File(inboxRoot, record.relativePath)
        if (!source.isFile) return null
        val sampled = decodeSampled(source, info, ImageEncodingPolicy.longEdgeFor(plan.tier)) ?: return null
        val oriented = applyOrientation(sampled, info.orientation)
        if (oriented !== sampled) sampled.recycle()
        val encoded = encodeBitmap(
            bitmap = oriented,
            mediaId = record.id,
            sourceName = record.originalName,
            tier = plan.tier,
            output = plan.output,
            mapping = MediaMapping(
                sourceWidth = info.sourceWidth,
                sourceHeight = info.sourceHeight,
                sourceX = 0,
                sourceY = 0,
                sourceRegionWidth = info.sourceWidth,
                sourceRegionHeight = info.sourceHeight,
                scale = plan.output.scale,
                partial = false,
            ),
        )
        return encoded?.first
    }

    /** 读取已落盘的切片/派生 JPEG；输出尺寸控制在目标层预算内 */
    fun encodeStoredFile(file: File, mediaId: String, sourceName: String, tier: MediaTier): EncodedMedia? {
        if (!file.isFile) return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        val orientation = readOrientation(file)
        val (sourceWidth, sourceHeight) = ImageEncodingPolicy.orientedDimensions(
            bounds.outWidth, bounds.outHeight, orientation,
        )
        val output = ImageEncodingPolicy.planOutput(sourceWidth, sourceHeight, ImageEncodingPolicy.longEdgeFor(tier))
        val sample = ImageEncodingPolicy.sampleSize(bounds.outWidth, bounds.outHeight, ImageEncodingPolicy.longEdgeFor(tier))
        val decoded = BitmapFactory.decodeFile(
            file.absolutePath,
            BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.ARGB_8888
            },
        ) ?: return null
        val oriented = applyOrientation(decoded, orientation)
        if (oriented !== decoded) decoded.recycle()
        val encoded = encodeBitmap(
            bitmap = oriented,
            mediaId = mediaId,
            sourceName = sourceName,
            tier = tier,
            output = output,
            mapping = MediaMapping(
                sourceWidth = sourceWidth,
                sourceHeight = sourceHeight,
                sourceX = 0,
                sourceY = 0,
                sourceRegionWidth = sourceWidth,
                sourceRegionHeight = sourceHeight,
                scale = output.scale,
                partial = false,
            ),
        )
        return encoded?.first
    }

    /**
     * 按源图坐标裁剪并编码一个区域。
     *
     * 区域必须是 EXIF 校正后的源图像素坐标；内部会校验可读性并保证输出尺寸与计划一致，
     * 不会返回被静默缩小或宽高比失真的图片。
     */
    fun encodeRegion(
        record: AttachmentRecord,
        inboxRoot: File,
        rect: PixelRect,
        tier: MediaTier,
        mediaId: String,
        sourceName: String,
        expectedOutput: ImageEncodingPolicy.OutputPlan? = null,
        info: ImageSourceInfo? = null,
    ): RegionEncodeResult {
        val source = File(inboxRoot, record.relativePath)
        if (!source.isFile) return RegionEncodeResult.Failure("原图文件不存在：${record.originalName}")
        val sourceInfo = info ?: probe(record, inboxRoot)
            ?: return RegionEncodeResult.Failure("无法读取原图尺寸，文件可能损坏或格式不支持：${record.originalName}")
        if (rect.x < 0 || rect.y < 0 || rect.width <= 0 || rect.height <= 0 ||
            rect.x.toLong() + rect.width > sourceInfo.sourceWidth ||
            rect.y.toLong() + rect.height > sourceInfo.sourceHeight
        ) {
            return RegionEncodeResult.Failure(
                "裁剪区域 (${rect.x},${rect.y}) ${rect.width}x${rect.height} 超出原图范围 " +
                    "${sourceInfo.sourceWidth}x${sourceInfo.sourceHeight}",
            )
        }
        val output = expectedOutput
            ?: ImageEncodingPolicy.planOutput(rect.width, rect.height, ImageEncodingPolicy.longEdgeFor(tier))
        val readability = ImageEncodingPolicy.readabilityCheck(rect.width, rect.height, output)
        if (!readability.ok) return RegionEncodeResult.Failure(readability.issue ?: "可读性校验未通过")

        val rawRect = ImageEncodingPolicy.rawRectForSourceRect(
            rect.x, rect.y, rect.width, rect.height,
            sourceInfo.rawWidth, sourceInfo.rawHeight, sourceInfo.orientation,
        ) ?: return RegionEncodeResult.Failure(
            "源图坐标 (${rect.x},${rect.y}) ${rect.width}x${rect.height} 无法映射到原始像素矩形",
        )
        val (decoded, decodeFailure) = decodeRawRegion(source, rawRect, rect, sourceInfo)
        if (decoded == null) return RegionEncodeResult.Failure(decodeFailure ?: "区域解码失败")
        val encoded = encodeBitmap(
            bitmap = decoded,
            mediaId = mediaId,
            sourceName = sourceName,
            tier = tier,
            output = output,
            mapping = MediaMapping(
                sourceWidth = sourceInfo.sourceWidth,
                sourceHeight = sourceInfo.sourceHeight,
                sourceX = rect.x,
                sourceY = rect.y,
                sourceRegionWidth = rect.width,
                sourceRegionHeight = rect.height,
                scale = output.scale,
                partial = rect.width < sourceInfo.sourceWidth || rect.height < sourceInfo.sourceHeight,
            ),
        )
        if (encoded == null) {
            return RegionEncodeResult.Failure("JPEG 编码失败，图片可能损坏")
        }
        val (media, bytes) = encoded
        val actualScale = media.width.toFloat() / rect.width
        if (media.width != output.width || media.height != output.height) {
            return RegionEncodeResult.Failure(
                "切片输出尺寸异常：期望 ${output.width}x${output.height}，实际 ${media.width}x${media.height}",
            )
        }
        if (kotlin.math.abs(actualScale - output.scale) > 0.03f) {
            return RegionEncodeResult.Failure(
                "切片缩放比例异常：期望 ${ImageEncodingPolicy.formatScale(output.scale)}，" +
                    "实际 ${ImageEncodingPolicy.formatScale(actualScale)}",
            )
        }
        return RegionEncodeResult.Success(media, bytes)
    }

    /**
     * 解码原始像素坐标矩形并按 EXIF 方向还原为源图方向位图。
     * 优先使用 BitmapRegionDecoder 只解码目标区域；无法区域解码时仅小图允许整图回退。
     * 返回位图与失败原因；成功时失败原因为 null。
     */
    @Suppress("DEPRECATION")
    private fun decodeRawRegion(
        source: File,
        rawRect: PixelRect,
        sourceRect: PixelRect,
        info: ImageSourceInfo,
    ): Pair<Bitmap?, String?> {
        var regionFailure = "区域解码失败"
        var decoder: BitmapRegionDecoder? = null
        try {
            decoder = BitmapRegionDecoder.newInstance(source.absolutePath, false)
        } catch (t: Throwable) {
            regionFailure = "图片格式不支持区域解码：${t.message ?: t.javaClass.simpleName}"
        }
        if (decoder != null) {
            try {
                val androidRect = Rect(rawRect.x, rawRect.y, rawRect.x + rawRect.width, rawRect.y + rawRect.height)
                val options = BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.ARGB_8888 }
                val raw = decoder.decodeRegion(androidRect, options)
                if (raw != null) {
                    val oriented = applyOrientation(raw, info.orientation)
                    if (oriented !== raw) raw.recycle()
                    if (oriented.width == sourceRect.width && oriented.height == sourceRect.height) {
                        return oriented to null
                    }
                    val actual = "${oriented.width}x${oriented.height}"
                    oriented.recycle()
                    regionFailure = "区域解码尺寸不一致：期望 ${sourceRect.width}x${sourceRect.height}，实际 $actual"
                } else {
                    regionFailure = "区域解码返回空位图"
                }
            } catch (t: Throwable) {
                regionFailure = "区域解码失败：${t.message ?: t.javaClass.simpleName}"
            } finally {
                runCatching { decoder.recycle() }
            }
        }

        // 仅小图允许整图解码回退；超大长图（例如 1080x32360）必须走区域解码，避免 OOM 或静默降采样
        val pixels = info.rawWidth.toLong() * info.rawHeight
        if (pixels <= FULL_DECODE_MAX_PIXELS) {
            val full = try {
                BitmapFactory.decodeFile(source.absolutePath, BitmapFactory.Options().apply {
                    inPreferredConfig = Bitmap.Config.ARGB_8888
                })
            } catch (t: Throwable) {
                null
            }
            if (full != null) {
                val oriented = applyOrientation(full, info.orientation)
                if (oriented !== full) full.recycle()
                if (sourceRect.x + sourceRect.width <= oriented.width &&
                    sourceRect.y + sourceRect.height <= oriented.height
                ) {
                    val crop = Bitmap.createBitmap(oriented, sourceRect.x, sourceRect.y, sourceRect.width, sourceRect.height)
                    oriented.recycle()
                    return crop to null
                }
                oriented.recycle()
            }
        }
        val reason = if (pixels > FULL_DECODE_MAX_PIXELS) {
            "$regionFailure；图片像素过大，无法回退整图解码（${info.rawWidth}x${info.rawHeight}）"
        } else {
            regionFailure
        }
        return null to reason
    }

    private fun decodeSampled(source: File, info: ImageSourceInfo, maxLongEdge: Int): Bitmap? {
        val sample = ImageEncodingPolicy.sampleSize(info.rawWidth, info.rawHeight, maxLongEdge)
        val options = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        return BitmapFactory.decodeFile(source.absolutePath, options)
    }

    /**
     * 把已按源图方向校正的位图缩放到计划尺寸并压缩为 JPEG。
     * 返回媒体描述与字节；失败返回 null 并释放输入位图由调用方处理。
     */
    private fun encodeBitmap(
        bitmap: Bitmap,
        mediaId: String,
        sourceName: String,
        tier: MediaTier,
        output: ImageEncodingPolicy.OutputPlan,
        mapping: MediaMapping,
    ): Pair<EncodedMedia, ByteArray>? {
        val scaled = if (bitmap.width == output.width && bitmap.height == output.height) {
            bitmap
        } else {
            val created = Bitmap.createScaledBitmap(bitmap, output.width, output.height, true)
            if (created !== bitmap) bitmap.recycle()
            created
        }
        val flattened = flattenTransparency(scaled)
        if (flattened !== scaled) scaled.recycle()
        val width = flattened.width
        val height = flattened.height
        val bytes = compressJpeg(flattened)
        flattened.recycle()
        if (bytes == null) return null
        val media = EncodedMedia(
            id = mediaId,
            originalName = sourceName,
            mimeType = ImageEncodingPolicy.OUTPUT_MIME,
            base64 = Base64.encodeToString(bytes, Base64.NO_WRAP),
            kind = MediaKind.IMAGE,
            width = width,
            height = height,
            tier = tier,
            mapping = mapping,
        )
        return media to bytes
    }

    private fun readOrientation(source: File): Int = runCatching {
        ExifInterface(source.absolutePath).getAttributeInt(
            ExifInterface.TAG_ORIENTATION,
            ExifInterface.ORIENTATION_NORMAL,
        )
    }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)

    /** 按 EXIF 方向校正：覆盖旋转与镜像（含 FLIP_HORIZONTAL/TRANSPOSE/ANTI_TRANSPOSE） */
    private fun applyOrientation(bitmap: Bitmap, orientation: Int): Bitmap {
        val matrix = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.postScale(-1f, 1f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.postScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> {
                matrix.postScale(-1f, 1f)
                matrix.postRotate(270f)
            }
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
            // ORIENTATION_ANTI_TRANSPOSE = 7：镜像水平后顺时针 90 度
            7 -> {
                matrix.postScale(-1f, 1f)
                matrix.postRotate(90f)
            }
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
            else -> return bitmap
        }
        val rotated = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
        return rotated.takeIf { it !== bitmap } ?: bitmap
    }

    /** 带透明通道的位图先铺白底再压 JPEG，避免透明区域落成黑块 */
    private fun flattenTransparency(bitmap: Bitmap): Bitmap {
        if (!bitmap.hasAlpha()) return bitmap
        val flattened = Bitmap.createBitmap(bitmap.width, bitmap.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(flattened)
        canvas.drawColor(Color.WHITE)
        canvas.drawBitmap(bitmap, 0f, 0f, null)
        return flattened
    }

    private fun compressJpeg(bitmap: Bitmap): ByteArray? {
        var quality = 82
        while (quality >= 40) {
            val stream = ByteArrayOutputStream()
            bitmap.compress(Bitmap.CompressFormat.JPEG, quality, stream)
            val bytes = stream.toByteArray()
            if (bytes.size <= ImageEncodingPolicy.MAX_RAW_BYTES_PER_IMAGE || quality == 40) return bytes
            quality -= 14
        }
        return null
    }

    private companion object {
        /** 允许整图解码回退的最大像素数，约 48MB ARGB_8888 位图 */
        const val FULL_DECODE_MAX_PIXELS = 12_000_000L
    }
}
