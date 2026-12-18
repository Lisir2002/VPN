package com.riolu.vpn.core.agent.multimodal

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import com.riolu.vpn.core.agent.AttachmentRecord
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.math.min

/**
 * 图像解码与转码：读取收件箱原件，按 EXIF 方向校正，缩放到预算尺寸后编码为 JPEG base64。
 *
 * 该实现依赖 Android 图形框架，不在 JVM 单测里实例化；编码预算、历史退化与协议块由纯函数覆盖。
 * 解码失败或文件损坏时返回 null，由调用方记录失败状态，不伪造可读图片。
 */
class AndroidImageEncoder {

    /** 编码后单张图片的目标字节上限（base64 前的压缩字节） */
    private val targetBytes = ImageBudget.MAX_RAW_BYTES_PER_IMAGE

    /** 缩略图长边上限，超过则等比缩小 */
    private val maxLongEdge = 1536

    fun encode(record: AttachmentRecord, inboxRoot: File): EncodedMedia? {
        val source = File(inboxRoot, record.relativePath)
        if (!source.isFile) return null

        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(source.absolutePath, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

        val rotation = readRotation(source)
        val sampled = decodeSampled(source.absolutePath, bounds) ?: return null
        val oriented = applyRotation(sampled, rotation)
        if (oriented != sampled && sampled != oriented) sampled.recycle()

        val scaled = scaleToBudget(oriented)
        if (scaled != oriented) oriented.recycle()

        val bytes = compressJpeg(scaled) ?: run {
            scaled.recycle()
            return null
        }
        scaled.recycle()

        val mime = when (bounds.outMimeType) {
            "image/png" -> "image/png"
            "image/gif" -> "image/gif"
            "image/webp" -> "image/webp"
            else -> "image/jpeg"
        }
        return EncodedMedia(
            id = record.id,
            originalName = record.originalName,
            mimeType = mime,
            base64 = android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP),
            kind = MediaKind.IMAGE,
            width = scaled.width,
            height = scaled.height,
        )
    }

    private fun decodeSampled(path: String, bounds: BitmapFactory.Options): Bitmap? {
        var sample = 1
        val longEdge = maxOf(bounds.outWidth, bounds.outHeight)
        while (longEdge / sample > maxLongEdge * 2) sample *= 2
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        return BitmapFactory.decodeFile(path, opts)
    }

    private fun readRotation(source: File): Int = runCatching {
        when (ExifInterface(source.absolutePath).getAttributeInt(
            ExifInterface.TAG_ORIENTATION,
            ExifInterface.ORIENTATION_NORMAL,
        )) {
            ExifInterface.ORIENTATION_ROTATE_90 -> 90
            ExifInterface.ORIENTATION_ROTATE_180 -> 180
            ExifInterface.ORIENTATION_ROTATE_270 -> 270
            else -> 0
        }
    }.getOrDefault(0)

    private fun applyRotation(bitmap: Bitmap, rotation: Int): Bitmap {
        if (rotation == 0) return bitmap
        val matrix = Matrix().apply { postRotate(rotation.toFloat()) }
        val rotated = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
        return rotated.takeIf { it != bitmap } ?: bitmap
    }

    private fun scaleToBudget(bitmap: Bitmap): Bitmap {
        val longEdge = maxOf(bitmap.width, bitmap.height)
        if (longEdge <= maxLongEdge) return bitmap
        val ratio = maxLongEdge.toFloat() / longEdge
        val width = min(bitmap.width, (bitmap.width * ratio).toInt().coerceAtLeast(1))
        val height = min(bitmap.height, (bitmap.height * ratio).toInt().coerceAtLeast(1))
        val scaled = Bitmap.createScaledBitmap(bitmap, width, height, true)
        return scaled.takeIf { it != bitmap } ?: bitmap
    }

    private fun compressJpeg(bitmap: Bitmap): ByteArray? {
        var quality = 82
        while (quality >= 40) {
            val stream = ByteArrayOutputStream()
            bitmap.compress(Bitmap.CompressFormat.JPEG, quality, stream)
            val bytes = stream.toByteArray()
            if (bytes.size <= targetBytes || quality == 40) return bytes
            quality -= 14
        }
        return null
    }
}
