package com.riolu.vpn.core.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class ConversationFilesTest {

    private fun tempRoot(): File =
        File(System.getProperty("java.io.tmpdir"), "conv-files-${System.nanoTime()}").apply { mkdirs() }

    @Test
    fun `对话目录位于工作区隐藏的riolu_chats下`() {
        assertEquals(".riolu/chats/conv-1", ConversationFiles.relativeDir("conv-1"))
        assertEquals("/root/.riolu/chats/conv-1", ConversationFiles.containerDir("conv-1"))
        val dir = ConversationFiles.ensure(tempRoot(), "conv-1")
        assertTrue(dir.isDirectory)
        assertTrue(dir.path.replace('\\', '/').endsWith(".riolu/chats/conv-1"))
    }

    @Test
    fun `会话标识与文件名清洗防止路径穿越`() {
        assertEquals("default", ConversationFiles.safeId("../other"))
        assertEquals("default", ConversationFiles.safeId("a/b"))
        assertEquals("conv_1", ConversationFiles.safeId("conv_1"))
        val guest = ConversationFiles.defaultImportGuestPath("conv-1", "../蓝图 副本.docx")
        assertTrue(guest.startsWith("/root/.riolu/chats/conv-1/"))
        assertFalse(guest.contains(".."))
        assertTrue(guest.contains("蓝图"))
    }

    @Test
    fun `正文副本文件名按原扩展名生成且保持单级文件名`() {
        assertEquals("note.md", ConversationFiles.textCopyName("note.md"))
        assertEquals("蓝图.txt", ConversationFiles.documentCopyName("蓝图.docx"))
        assertEquals("a_b.txt", ConversationFiles.documentCopyName("a/b.docx"))
    }
}
