package com.riolu.vpn.core.agent

import com.riolu.vpn.core.agent.multimodal.ImageEncodingPolicy
import com.riolu.vpn.core.agent.multimodal.MediaMapping
import com.riolu.vpn.core.agent.multimodal.MediaTier
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * 一张从附件原图派生的切片产物。
 *
 * 切片留在应用私有附件缓存目录，不写公共 Download；x/y/width/height 为 EXIF 校正后的
 * **源图像素坐标**，sourceWidth/sourceHeight 为源图完整尺寸；outputWidth/outputHeight 与
 * scale 记录实际输出尺寸和缩放比例，供多模态上下文与复盘换算坐标。
 */
data class SliceRecord(
    val id: String,
    val sourceAttachmentId: String,
    val sourceMessageId: String,
    val sourceOriginalName: String,
    val index: Int,
    val x: Int,
    val y: Int,
    val width: Int,
    val height: Int,
    val overlapTop: Int,
    val overlapBottom: Int,
    val sourceWidth: Int,
    val sourceHeight: Int,
    val mime: String,
    val size: Long,
    val relativePath: String,
    val createdAt: Long,
    /** 实际输出到多模态请求的宽高；旧记录为 0 时退回源区域宽高 */
    val outputWidth: Int = 0,
    val outputHeight: Int = 0,
    /** 输出宽 / 源区域宽 */
    val scale: Float = 1f,
    /** 切分计划标识；同一原图不同块高/重叠不会互相覆盖 */
    val planTag: String = "",
    /** 本计划总块数；单块 ROI 为 1 */
    val totalBlocks: Int = 0,
) {
    val effectiveOutputWidth: Int get() = if (outputWidth > 0) outputWidth else width
    val effectiveOutputHeight: Int get() = if (outputHeight > 0) outputHeight else height

    /** 把该切片映射回源图坐标，供多模态图注与 inspect 展示 */
    fun mapping(): MediaMapping {
        val safeScale = if (scale > 0f) scale else {
            if (width > 0) effectiveOutputWidth.toFloat() / width else 1f
        }
        return MediaMapping(
            sourceWidth = sourceWidth,
            sourceHeight = sourceHeight,
            sourceX = x,
            sourceY = y,
            sourceRegionWidth = width,
            sourceRegionHeight = height,
            scale = safeScale,
            partial = true,
        )
    }

    fun encode(): JSONObject = JSONObject()
        .put("id", id)
        .put("sourceAttachmentId", sourceAttachmentId)
        .put("sourceMessageId", sourceMessageId)
        .put("sourceOriginalName", sourceOriginalName)
        .put("index", index)
        .put("x", x)
        .put("y", y)
        .put("width", width)
        .put("height", height)
        .put("overlapTop", overlapTop)
        .put("overlapBottom", overlapBottom)
        .put("sourceWidth", sourceWidth)
        .put("sourceHeight", sourceHeight)
        .put("mime", mime)
        .put("size", size)
        .put("relativePath", relativePath)
        .put("createdAt", createdAt)
        .put("outputWidth", effectiveOutputWidth)
        .put("outputHeight", effectiveOutputHeight)
        .put("scale", scale.toDouble())
        .put("planTag", planTag)
        .put("totalBlocks", totalBlocks)

    companion object {
        fun decode(obj: JSONObject): SliceRecord = SliceRecord(
            id = obj.optString("id"),
            sourceAttachmentId = obj.optString("sourceAttachmentId"),
            sourceMessageId = obj.optString("sourceMessageId"),
            sourceOriginalName = obj.optString("sourceOriginalName"),
            index = obj.optInt("index", 0),
            x = obj.optInt("x", 0),
            y = obj.optInt("y", 0),
            width = obj.optInt("width", 0),
            height = obj.optInt("height", 0),
            overlapTop = obj.optInt("overlapTop", 0),
            overlapBottom = obj.optInt("overlapBottom", 0),
            sourceWidth = obj.optInt("sourceWidth", 0),
            sourceHeight = obj.optInt("sourceHeight", 0),
            mime = obj.optString("mime", ImageEncodingPolicy.OUTPUT_MIME),
            size = obj.optLong("size", 0L),
            relativePath = obj.optString("relativePath"),
            createdAt = obj.optLong("createdAt", 0L),
            outputWidth = obj.optInt("outputWidth", 0),
            outputHeight = obj.optInt("outputHeight", 0),
            scale = obj.optDouble("scale", 1.0).toFloat(),
            planTag = obj.optString("planTag"),
            totalBlocks = obj.optInt("totalBlocks", 0),
        )
    }
}

/** 把切片产物合成为图像附件记录，供多模态编码链路按切片 id 读取派生图 */
fun SliceRecord.asAttachmentRecord(conversationId: String): AttachmentRecord = AttachmentRecord(
    id = id,
    originalName = sourceOriginalName,
    storageName = "",
    relativePath = relativePath,
    mime = mime,
    mainType = AttachmentType.IMAGE,
    size = size,
    conversationId = conversationId,
    messageId = sourceMessageId,
    products = emptyMap(),
    missing = false,
    extractable = true,
)

/** 切片产物的本地 JSON 持久化；每个会话收件箱一个 slices.json */
class SliceStore(private val root: File) {

    private fun recordFile(): File = File(root, "slices.json")

    fun load(): List<SliceRecord> {
        val file = recordFile()
        if (!file.isFile) return emptyList()
        return runCatching {
            val array = JSONArray(file.readText())
            (0 until array.length()).mapNotNull { index ->
                SliceRecord.decode(array.optJSONObject(index) ?: return@mapNotNull null)
            }
        }.getOrDefault(emptyList())
    }

    fun get(id: String): SliceRecord? = load().firstOrNull { it.id == id }

    fun bySource(sourceAttachmentId: String): List<SliceRecord> =
        load().filter { it.sourceAttachmentId == sourceAttachmentId }

    fun upsertAll(records: List<SliceRecord>) {
        val current = load().toMutableList()
        records.forEach { record ->
            val index = current.indexOfFirst { it.id == record.id }
            if (index >= 0) current[index] = record else current.add(record)
        }
        persist(current)
    }

    private fun persist(records: List<SliceRecord>) {
        root.mkdirs()
        val array = JSONArray()
        records.forEach { array.put(it.encode()) }
        val tmp = File(root, "slices.json.tmp")
        tmp.writeText(array.toString())
        val target = recordFile()
        if (tmp.renameTo(target)) return
        target.writeText(array.toString())
        tmp.delete()
    }
}
