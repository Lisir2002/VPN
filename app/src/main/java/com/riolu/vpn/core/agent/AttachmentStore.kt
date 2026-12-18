package com.riolu.vpn.core.agent

import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * 附件记录的本地 JSON 持久化。
 *
 * 每个会话一个记录文件，与收件箱文件目录放在同一私有根下；记录只存元数据与产物路径，
 * 原件与产物都不进入工作区。
 */
class AttachmentStore(private val root: File) {

    private fun recordFile(): File = File(root, "attachments.json")

    fun load(): List<AttachmentRecord> {
        val file = recordFile()
        if (!file.isFile) return emptyList()
        return runCatching {
            val array = JSONArray(file.readText())
            (0 until array.length()).mapNotNull { index ->
                AttachmentRecord.decode(array.optJSONObject(index) ?: return@mapNotNull null)
            }
        }.getOrDefault(emptyList())
    }

    fun get(id: String): AttachmentRecord? = load().firstOrNull { it.id == id }

    fun upsert(record: AttachmentRecord): AttachmentRecord {
        val current = load().toMutableList()
        val index = current.indexOfFirst { it.id == record.id }
        if (index >= 0) current[index] = record else current.add(record)
        persist(current)
        return record
    }

    fun remove(id: String): Boolean {
        val current = load().filterNot { it.id == id }
        if (current.size == load().size) return false
        persist(current)
        return true
    }

    private fun persist(records: List<AttachmentRecord>) {
        root.mkdirs()
        val array = JSONArray()
        records.forEach { array.put(it.encode()) }
        val tmp = File(root, "attachments.json.tmp")
        tmp.writeText(array.toString())
        val target = recordFile()
        if (tmp.renameTo(target)) return
        target.writeText(array.toString())
        tmp.delete()
    }
}
