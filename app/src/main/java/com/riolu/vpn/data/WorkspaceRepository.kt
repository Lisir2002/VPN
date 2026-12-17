package com.riolu.vpn.data

import com.riolu.vpn.core.model.ProjectWorkspace
import com.riolu.vpn.core.model.WorkspaceDefaults
import com.riolu.vpn.log.RioluLogger
import com.riolu.vpn.net.SecretStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** 项目工作区列表的本地存储格式：名称等元数据加密保存，文件目录由 Linux 环境单独管理 */
internal object WorkspaceCodec {
    fun encode(list: List<ProjectWorkspace>): String {
        val array = JSONArray()
        list.forEach { item ->
            array.put(
                JSONObject().apply {
                    put("id", item.id)
                    put("name", item.name)
                    put("createdAt", item.createdAt)
                },
            )
        }
        return array.toString()
    }

    fun decode(raw: String?): List<ProjectWorkspace> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            val array = JSONArray(raw)
            val seen = mutableSetOf<String>()
            (0 until array.length()).mapNotNull { index ->
                val obj = array.optJSONObject(index) ?: return@mapNotNull null
                val id = obj.optString("id").trim()
                if (id.isEmpty() || !seen.add(id)) return@mapNotNull null
                val name = normalizeName(obj.optString("name"))
                ProjectWorkspace(
                    id = id,
                    name = if (id == WorkspaceDefaults.DEFAULT_ID) WorkspaceDefaults.DEFAULT_NAME else name,
                    createdAt = obj.optLong("createdAt", System.currentTimeMillis()),
                )
            }
        }.getOrDefault(emptyList())
    }

    fun normalizeName(raw: String): String {
        val cleaned = raw.trim().replace(Regex("\\s+"), " ")
        return cleaned.take(WorkspaceDefaults.MAX_NAME_LENGTH).ifBlank { "未命名工作区" }
    }
}

/**
 * 项目工作区仓储：保存工作区列表和当前选中的工作区。
 *
 * 首次启动自动创建默认工作区，旧版本对话会自动归入默认工作区；
 * 删除工作区时同时清理它的对话与目录，默认工作区始终保留。
 */
class WorkspaceRepository(private val store: SecretStore) {

    private val lock = Any()
    private var items: MutableList<ProjectWorkspace> = WorkspaceCodec.decode(store.get(KEY_LIST)).toMutableList()
    private val _workspaces = MutableStateFlow<List<ProjectWorkspace>>(emptyList())
    val workspaces: StateFlow<List<ProjectWorkspace>> = _workspaces.asStateFlow()

    private val _activeId = MutableStateFlow(WorkspaceDefaults.DEFAULT_ID)
    val activeWorkspaceId: StateFlow<String> = _activeId.asStateFlow()

    init {
        synchronized(lock) {
            val list = ensureDefaultLocked()
            _workspaces.value = list
            _activeId.value = loadActiveLocked()
        }
    }

    private fun ensureDefaultLocked(): List<ProjectWorkspace> {
        val changed = items.none { it.id == WorkspaceDefaults.DEFAULT_ID } ||
            items.firstOrNull()?.id != WorkspaceDefaults.DEFAULT_ID
        if (items.none { it.id == WorkspaceDefaults.DEFAULT_ID }) {
            items.add(
                0,
                ProjectWorkspace(
                    id = WorkspaceDefaults.DEFAULT_ID,
                    name = WorkspaceDefaults.DEFAULT_NAME,
                    createdAt = 0L,
                ),
            )
        } else if (items.first().id != WorkspaceDefaults.DEFAULT_ID) {
            val def = items.first { it.id == WorkspaceDefaults.DEFAULT_ID }
            items.remove(def)
            items.add(0, def)
        }
        val list = items.toList()
        if (changed || store.get(KEY_LIST) == null) {
            items = list.toMutableList()
            store.put(KEY_LIST, WorkspaceCodec.encode(list))
        }
        return list
    }

    private fun loadActiveLocked(): String {
        val saved = store.get(KEY_ACTIVE)?.trim().orEmpty()
        return if (items.any { it.id == saved }) saved else WorkspaceDefaults.DEFAULT_ID
    }

    private fun saveLocked(list: List<ProjectWorkspace>) {
        items = list.toMutableList()
        _workspaces.value = list
        store.put(KEY_LIST, WorkspaceCodec.encode(list))
    }

    fun select(id: String): Boolean = synchronized(lock) {
        if (items.none { it.id == id }) return false
        _activeId.value = id
        store.put(KEY_ACTIVE, id)
        true
    }

    fun create(name: String): ProjectWorkspace = synchronized(lock) {
        val cleaned = WorkspaceCodec.normalizeName(name)
        val taken = items.map { it.name }.toSet()
        val finalName = if (cleaned in taken) {
            val base = cleaned.take(WorkspaceDefaults.MAX_NAME_LENGTH - 3)
            var index = 2
            while (base + " " + index in taken) index += 1
            base + " " + index
        } else {
            cleaned
        }
        val item = ProjectWorkspace(
            id = UUID.randomUUID().toString(),
            name = finalName,
            createdAt = System.currentTimeMillis(),
        )
        saveLocked(items + item)
        _activeId.value = item.id
        store.put(KEY_ACTIVE, item.id)
        RioluLogger.i(TAG, "新建工作区：${item.name}")
        item
    }

    fun rename(id: String, name: String): Boolean = synchronized(lock) {
        val target = items.firstOrNull { it.id == id } ?: return false
        if (target.builtIn) return false
        val cleaned = WorkspaceCodec.normalizeName(name)
        saveLocked(items.map { if (it.id == id) it.copy(name = cleaned) else it })
        RioluLogger.i(TAG, "重命名工作区：${target.name} → $cleaned")
        true
    }

    fun delete(id: String): Boolean = synchronized(lock) {
        if (id == WorkspaceDefaults.DEFAULT_ID) return false
        if (items.none { it.id == id }) return false
        val remaining = items.filterNot { it.id == id }
        saveLocked(remaining)
        if (_activeId.value == id) {
            _activeId.value = WorkspaceDefaults.DEFAULT_ID
            store.put(KEY_ACTIVE, WorkspaceDefaults.DEFAULT_ID)
        }
        RioluLogger.i(TAG, "删除工作区：$id")
        true
    }

    fun nameOf(id: String): String = items.firstOrNull { it.id == id }?.name ?: WorkspaceDefaults.DEFAULT_NAME

    private companion object {
        const val TAG = "Workspace"
        const val KEY_LIST = "workspace_list"
        const val KEY_ACTIVE = "workspace_active"
    }
}
