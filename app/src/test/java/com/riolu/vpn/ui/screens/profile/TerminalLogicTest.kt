package com.riolu.vpn.ui.screens.profile

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TerminalLogicTest {

    @Test
    fun 控制序列转换符合终端协议() {
        assertEquals("\u0003", TerminalKeyLogic.controlSequence('c'))
        assertEquals("\u0004", TerminalKeyLogic.controlSequence('D'))
        assertEquals("\u001b", TerminalKeyLogic.controlSequence('['))
        assertEquals("\u0003", TerminalKeyLogic.transform("c", TerminalModifier.CTRL))
        assertEquals("\u001b", TerminalKeyLogic.transform("[", TerminalModifier.CTRL))
        assertNull(TerminalKeyLogic.transform("ls", TerminalModifier.CTRL))
        assertEquals("\u001bx", TerminalKeyLogic.transform("x", TerminalModifier.ALT))
        assertEquals("ls", TerminalKeyLogic.transform("ls", TerminalModifier.NONE))
    }

    @Test
    fun 快捷栏包含常用按键与符号() {
        val labels = TerminalKeyLogic.baseKeys.map { it.label }
        listOf("ESC", "TAB", "CTRL", "ALT", "←", "↑", "↓", "→", "CTRL-C", "CTRL-D", "-", "/", "|", "~", "粘贴", "清屏")
            .forEach { assertTrue("缺少按键 $it", it in labels) }
        val ctrlLabels = TerminalKeyLogic.modifierKeys(TerminalModifier.CTRL).map { it.label }
        assertTrue("C" in ctrlLabels)
        assertTrue("D" in ctrlLabels)
        assertEquals("\u0003", TerminalKeyLogic.modifierKeys(TerminalModifier.CTRL).first { it.label == "C" }.sequence)
        assertEquals("\u001bb", TerminalKeyLogic.modifierKeys(TerminalModifier.ALT).first { it.label == "B" }.sequence)
        assertTrue(TerminalKeyLogic.modifierKeys(TerminalModifier.NONE).isEmpty())
    }

    @Test
    fun 发送内容处理多行与修饰键() {
        assertEquals("pwd\r", TerminalKeyLogic.commandPayload("pwd"))
        assertEquals("a\rb\r", TerminalKeyLogic.commandPayload("a\r\nb"))
        assertEquals("\u0003", TerminalKeyLogic.sendPayload("c", TerminalModifier.CTRL))
        assertEquals("\u001bx", TerminalKeyLogic.sendPayload("x", TerminalModifier.ALT))
        assertEquals("ls -la\r", TerminalKeyLogic.sendPayload("ls -la", TerminalModifier.CTRL))
        assertEquals("\r", TerminalKeyLogic.sendPayload("", TerminalModifier.NONE))
    }

    @Test
    fun 命令历史支持上下回看与草稿恢复() {
        val history = TerminalCommandHistory(limit = 3)
        assertNull(history.previous(""))
        history.add("pwd")
        history.add("ls")
        history.add("uname -a")
        history.add("uname -a")
        assertEquals(3, history.size())
        assertEquals("uname -a", history.previous("ls -la"))
        assertEquals("ls", history.previous(""))
        assertEquals("pwd", history.previous(""))
        assertEquals("pwd", history.previous(""))
        assertEquals("ls", history.next())
        assertEquals("uname -a", history.next())
        assertEquals("ls -la", history.next())
        assertNull(history.next())
        history.add("echo hi")
        assertEquals("echo hi", history.previous(""))
        assertEquals("uname -a", history.previous(""))
        history.add("   ")
        assertEquals(3, history.size())
    }

    @Test
    fun 标签命名与关闭后的活动标签选择() {
        assertEquals("term-1", TerminalTabLogic.title(1))
        assertEquals("term-7", TerminalTabLogic.title(7))
        val ids = listOf("term-1", "term-2", "term-3")
        assertEquals("term-3", TerminalTabLogic.activeAfterClose(ids, "term-2", "term-3"))
        assertEquals("term-2", TerminalTabLogic.activeAfterClose(ids, "term-1", "term-1"))
        assertEquals("term-2", TerminalTabLogic.activeAfterClose(ids, "term-3", "term-3"))
        assertEquals("term-1", TerminalTabLogic.activeAfterClose(listOf("term-1", "term-2"), "term-2", "term-2"))
        assertNull(TerminalTabLogic.activeAfterClose(listOf("term-1"), "term-1", "term-1"))
        assertFalse(TerminalKeyLogic.baseKeys.any { it.label.isBlank() })
    }
}
