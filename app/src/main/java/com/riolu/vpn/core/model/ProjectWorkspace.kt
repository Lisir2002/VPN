package com.riolu.vpn.core.model

/**
 * 项目工作区：一个独立的项目空间，拥有自己的文件目录、记忆、检查点与对话。
 *
 * 默认工作区承接旧版本的单工作区数据，不能删除；其他工作区可以新建、重命名和删除。
 */
data class ProjectWorkspace(
    val id: String,
    val name: String,
    val createdAt: Long,
) {
    val builtIn: Boolean get() = id == WorkspaceDefaults.DEFAULT_ID
}

object WorkspaceDefaults {
    const val DEFAULT_ID = "default"
    const val DEFAULT_NAME = "默认工作区"
    const val MAX_NAME_LENGTH = 24
}
