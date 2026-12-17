package com.riolu.vpn.data

import com.riolu.vpn.core.model.ProjectWorkspace
import com.riolu.vpn.core.model.WorkspaceDefaults
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WorkspaceCodecTest {

    @Test
    fun roundTripsWorkspaceList() {
        val list = listOf(
            ProjectWorkspace(WorkspaceDefaults.DEFAULT_ID, WorkspaceDefaults.DEFAULT_NAME, 0L),
            ProjectWorkspace("ws-1", "个人主页", 123L),
        )
        assertEquals(list, WorkspaceCodec.decode(WorkspaceCodec.encode(list)))
    }

    @Test
    fun decodeSkipsBrokenRowsAndDeduplicatesIds() {
        val raw = """[
            {"id":"","name":"空"},
            {"id":"ws-1","name":"  我的   项目  ","createdAt":5},
            {"id":"ws-1","name":"重复"},
            {"id":"ws-2","name":"   "}
        ]"""
        val list = WorkspaceCodec.decode(raw)
        assertEquals(2, list.size)
        assertEquals("我的 项目", list[0].name)
        assertEquals("未命名工作区", list[1].name)
        assertTrue(WorkspaceCodec.decode(null).isEmpty())
        assertTrue(WorkspaceCodec.decode("不是数组").isEmpty())
    }

    @Test
    fun defaultWorkspaceAlwaysUsesDefaultNameAndLongNamesAreTrimmed() {
        val decoded = WorkspaceCodec.decode("""[{"id":"default","name":"被改名"},{"id":"ws","name":"一二三四五六七八九十一二三四五六七八九十一二三四五六七八九十"}]""")
        assertEquals(WorkspaceDefaults.DEFAULT_NAME, decoded[0].name)
        assertEquals(WorkspaceDefaults.MAX_NAME_LENGTH, decoded[1].name.length)
        assertNotEquals("", WorkspaceCodec.normalizeName(" "))
    }
}
