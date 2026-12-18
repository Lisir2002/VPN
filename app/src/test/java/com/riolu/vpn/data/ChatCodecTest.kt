package com.riolu.vpn.data

import com.riolu.vpn.core.model.ChatAttachment
import com.riolu.vpn.core.model.ChatBlock
import com.riolu.vpn.core.model.ChatMessage
import com.riolu.vpn.core.model.ChatOp
import com.riolu.vpn.core.model.ChatOpKind
import com.riolu.vpn.core.model.ChatOpState
import com.riolu.vpn.core.model.ChatReply
import com.riolu.vpn.core.model.ChatReplyKind
import com.riolu.vpn.core.model.ChatRole
import com.riolu.vpn.core.model.ChatThinking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatCodecTest {

    @Test
    fun 编解码往返保留思考回复与操作子组() {
        val messages = listOf(
            ChatMessage(
                id = "u1",
                role = ChatRole.User,
                createdAt = 10L,
                text = "解方程",
            ),
            ChatMessage(
                id = "a1",
                role = ChatRole.Assistant,
                createdAt = 20L,
                model = "demo-model",
                processMs = 22_000L,
                stopped = true,
                blocks = listOf(
                    ChatBlock.Segment(
                        id = "s1",
                        thinking = ChatThinking(text = "先因式分解", durationMs = 5_000L),
                        reply = ChatReply(text = "中间回复", kind = ChatReplyKind.Intermediate),
                    ),
                    ChatBlock.Operations(
                        id = "o1",
                        durationMs = 6_000L,
                        items = listOf(
                            ChatOp(
                                id = "t1",
                                kind = ChatOpKind.Tool,
                                name = "符号计算",
                                detail = "solve()",
                                state = ChatOpState.Running,
                            ),
                            ChatOp(
                                id = "k1",
                                kind = ChatOpKind.Skill,
                                name = "数学推导",
                                state = ChatOpState.Done,
                            ),
                            ChatOp(
                                id = "p1",
                                kind = ChatOpKind.Plugin,
                                name = "绘图插件",
                                state = ChatOpState.Failed,
                            ),
                        ),
                    ),
                    ChatBlock.Segment(
                        id = "s2",
                        thinking = ChatThinking(text = "整理答案", durationMs = 12_000L),
                        reply = ChatReply(text = "最终答案", kind = ChatReplyKind.Final),
                    ),
                ),
            ),
        )
        val decoded = ChatCodec.decode(ChatCodec.encode(messages))
        assertEquals(messages, decoded)
    }

    @Test
    fun 坏记录与坏节点被跳过其余照常解析() {
        val raw = """[
            {"id":"","role":"user","text":"没有 id"},
            {"id":"ok","role":"assistant","blocks":[
                {"type":"segment","id":"s1","thinking":{"text":"思考","durationMs":3},"reply":{"text":"中间","kind":"intermediate"}},
                {"type":"unknown","id":"x"},
                {"type":"operations","id":"o1","items":[{"id":"","kind":"tool","name":"工具"}]}
            ]}
        ]"""
        val list = ChatCodec.decode(raw)
        assertEquals(1, list.size)
        val message = list.single()
        assertEquals(ChatRole.Assistant, message.role)
        assertEquals(2, message.blocks.size)
        val segment = message.blocks[0] as ChatBlock.Segment
        assertEquals("思考", segment.thinking?.text)
        assertEquals(ChatReplyKind.Intermediate, segment.reply?.kind)
        val ops = message.blocks[1] as ChatBlock.Operations
        assertEquals(1, ops.items.size)
        assertEquals("工具", ops.items.single().name)
    }

    @Test
    fun 旧版取消异常记录读取时归一为已停止() {
        val raw = """[
            {"id":"a1","role":"assistant","blocks":[
                {"type":"operations","id":"o1","items":[{
                    "id":"t1","kind":"tool","name":"shell","detail":"cat index.html",
                    "state":"failed","output":"工具执行失败：pf2 was cancelled"
                }]}
            ]}
        ]"""
        val ops = ChatCodec.decode(raw).single().blocks.single() as ChatBlock.Operations
        assertEquals("已停止，没有拿到完整结果。", ops.items.single().output)
    }

    @Test
    fun 编解码保留生成中状态与实时进度() {
        val message = ChatMessage(
            id = "m-progress",
            role = ChatRole.Assistant,
            createdAt = 1L,
            blocks = listOf(
                ChatBlock.Operations(
                    id = "ops-progress",
                    items = listOf(
                        ChatOp(
                            id = "call-1",
                            name = "write_file",
                            detail = "index.html",
                            state = ChatOpState.Generating,
                            progress = "正在生成文件内容 · 已输出 1,024 字符",
                            progressPercent = 42,
                        ),
                    ),
                ),
            ),
        )
        val decoded = ChatCodec.decode(ChatCodec.encode(listOf(message))).single()
        val op = (decoded.blocks.single() as ChatBlock.Operations).items.single()
        assertEquals(ChatOpState.Generating, op.state)
        assertEquals("正在生成文件内容 · 已输出 1,024 字符", op.progress)
        assertEquals(42, op.progressPercent)
    }

    @Test
    fun 字段缺失与损坏JSON回落默认值() {
        assertTrue(ChatCodec.decode(null).isEmpty())
        assertTrue(ChatCodec.decode("不是 JSON").isEmpty())
        val list = ChatCodec.decode("""[{"id":"m1","role":"weird"}]""")
        assertEquals(1, list.size)
        assertEquals(ChatRole.User, list.single().role)
        assertTrue(list.single().blocks.isEmpty())
        assertEquals(0L, list.single().processMs)
    }

    @Test
    fun 编解码往返保留随消息持久化的附件引用() {
        val message = ChatMessage(
            id = "m-attach",
            role = ChatRole.User,
            createdAt = 5L,
            text = "这份文档怎么读",
            attachments = listOf(
                ChatAttachment(
                    id = "att-1",
                    originalName = "报告.pdf",
                    mainType = "文档",
                    mime = "application/pdf",
                    size = 2048L,
                    status = "understandable",
                ),
            ),
        )
        val decoded = ChatCodec.decode(ChatCodec.encode(listOf(message))).single()
        assertEquals(message, decoded)
        val attachment = decoded.attachments.single()
        assertEquals("att-1", attachment.id)
        assertEquals("报告.pdf", attachment.originalName)
        assertEquals("application/pdf", attachment.mime)
        assertEquals(2048L, attachment.size)
    }

    @Test
    fun 旧版消息缺少附件字段回落空列表() {
        val decoded = ChatCodec.decode("""[{"id":"m1","role":"user","text":"老消息"}]""").single()
        assertTrue(decoded.attachments.isEmpty())
    }
}
