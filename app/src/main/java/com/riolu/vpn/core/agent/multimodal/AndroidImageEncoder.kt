package com.riolu.vpn.core.agent.multimodal

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.media.ExifInterface
import com.riolu.vpn.core.agent.AttachmentRecord
import java.io.ByteArrayOutputStream
import java.io.File

/** 已解码并完成 EXIF 方向校正的位图；[bitmap] 由调用方在使用后通过 [release] 回收 */
class LoadedImage(
    val bitmap: Bitmap,
    val width: Int,
    val height: Int,
)

/**
 * 图像解码与转码：读取收件箱原件，按 EXIF 方向校正，缩放到预算尺寸后编码为 JPEG base64。
 *
 * 该实现依赖 Android 图形框架，不在 JVM 单测里实例化；尺寸与采样率策略由 [ImageEncodingPolicy]
 * 抽成纯函数覆盖。解码失败或文件损坏时返回 null，由调用方记录失败状态，不伪造可读图片。
 */
class AndroidImageEncoder {

    fun encode(record: AttachmentRecord, inboxRoot: File, tier: MediaTier = MediaTier.OVERVIEW): EncodedMedia? {
        val loaded = load(record, inboxRoot) ?: return null
        val rect = PixelRect(0, 0, loaded.width, loaded.height)
        val result = encodeCrop(loaded, rect, record.id, record.originalName, tier)
        release(loaded)
        return result?.first
    }

    /** 解码原件并校正方向；文件不存在、损坏或尺寸非法时返回 null */
    fun load(record: AttachmentRecord, inboxRoot: File): LoadedImage? {
        val source = File(inboxRoot, record.relativePath)
        if (!source.isFile) return null

        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(source.absolutePath, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

        val orientation = readOrientation(source)
        val sampled = decodeSampled(source.absolutePath, bounds.outWidth, bounds.outHeight) ?: return null
        val oriented = applyOrientation(sampled, orientation)
        if (orientedChanged(sampled, oriented)) sampled.recycle()

        return LoadedImage(oriented, oriented.width, oriented.height)
    }

    /** 从已加载位图裁出一块矩形并编码；返回媒体描述与压缩后的 JPEG 字节 */
    fun encodeCrop(
        loaded: LoadedImage,
        rect: PixelRect,
        mediaId: String,
        sourceName: String,
        tier: MediaTier = MediaTier.OVERVIEW,
    ): Pair<EncodedMedia, ByteArray>? {
        val cropped = Bitmap.createBitmap(loaded.bitmap, rect.x, rect.y, rect.width, rect.height)
        val (targetWidth, targetHeight) = ImageEncodingPolicy.scaleDimensions(cropped.width, cropped.height, tier)
        val scaled = if (cropped.width != targetWidth || cropped.height != targetHeight) {
            Bitmap.createScaledBitmap(cropped, targetWidth, targetHeight, true)
        } else {
            cropped
        }
        if (scaled != cropped) cropped.recycle()

        val flattened = flattenTransparency(scaled)
        val bytes = compressJpeg(flattened) ?: run {
            flattened.recycle()
            return null
        }
        val width = flattened.width
        val height = flattened.height
        flattened.recycle()

        val media = EncodedMedia(
            id = mediaId,
            originalName = sourceName,
            mimeType = ImageEncodingPolicy.OUTPUT_MIME,
            base64 = android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP),
            kind = MediaKind.IMAGE,
            width = width,
            height = height,
            tier = tier,
        )
        return media to bytes
    }

    fun release(loaded: LoadedImage) {
        if (!loaded.bitmap.isRecycled) loaded.bitmap.recycle()
    }

    private fun decodeSampled(path: String, boundsWidth: Int, boundsHeight: Int): Bitmap? {
        val sample = ImageEncodingPolicy.sampleSize(boundsWidth, boundsHeight)
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        return BitmapFactory.decodeFile(path, opts)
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
        return rotated.takeIf { it != bitmap } ?: bitmap
    }

    private fun orientedChanged(source: Bitmap, result: Bitmap): Boolean =
        result != source && !result.isRecycled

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
}
