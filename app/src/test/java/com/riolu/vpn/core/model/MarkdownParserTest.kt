package com.riolu.vpn.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MarkdownParserTest {

    @Test
    fun 解析标题列表引用分隔线与段落() {
        val blocks = MarkdownParser.parse(
            "# 标题\n\n第一段\n第二行\n\n- 甲\n- 乙\n\n1. 一\n2. 二\n\n> 引用一\n> 引用二\n\n---",
        )
        assertEquals(6, blocks.size)
        val heading = blocks[0] as MarkdownBlock.Heading
        assertEquals(1, heading.level)
        assertEquals("标题", heading.text)
        val paragraph = blocks[1] as MarkdownBlock.Paragraph
        assertEquals("第一段\n第二行", paragraph.text)
        val bullets = blocks[2] as MarkdownBlock.ListBlock
        assertEquals(false, bullets.ordered)
        assertEquals(listOf("甲", "乙"), bullets.items)
        val ordered = blocks[3] as MarkdownBlock.ListBlock
        assertEquals(true, ordered.ordered)
        assertEquals(listOf("一", "二"), ordered.items)
        val quote = blocks[4] as MarkdownBlock.Quote
        assertEquals("引用一\n引用二", quote.text)
        assertEquals(MarkdownBlock.Divider, blocks[5])
    }

    @Test
    fun 解析代码块公式块与未闭合的流式围栏() {
        val text = "```python\nprint(1)\n```\n\n\$\$\nx^2 = 1\n\$\$\n\n\$\$y=2\$\$\n\n```kotlin\nval a = 1"
        val blocks = MarkdownParser.parse(text)
        assertEquals(4, blocks.size)
        val code = blocks[0] as MarkdownBlock.CodeBlock
        assertEquals("python", code.language)
        assertEquals("print(1)", code.code)
        assertEquals(MarkdownBlock.Formula("x^2 = 1"), blocks[1])
        assertEquals(MarkdownBlock.Formula("y=2"), blocks[2])
        val streamingCode = blocks[3] as MarkdownBlock.CodeBlock
        assertEquals("kotlin", streamingCode.language)
        assertEquals("val a = 1", streamingCode.code)
    }

    @Test
    fun 行内解析粗体斜体代码与行内公式() {
        val tokens = MarkdownParser.parseInline("前 **粗体** 和 *斜体* 与 `代码` 以及 \$x^2\$ 结束")
        assertEquals(9, tokens.size)
        assertEquals(MarkdownInline.Text("前 "), tokens[0])
        assertEquals(MarkdownInline.Text("粗体", bold = true), tokens[1])
        assertEquals(MarkdownInline.Text(" 和 "), tokens[2])
        assertEquals(MarkdownInline.Text("斜体", italic = true), tokens[3])
        assertEquals(MarkdownInline.Text(" 与 "), tokens[4])
        assertEquals(MarkdownInline.Text("代码", code = true), tokens[5])
        assertEquals(MarkdownInline.Text(" 以及 "), tokens[6])
        assertEquals(MarkdownInline.Formula("x^2"), tokens[7])
        assertEquals(MarkdownInline.Text(" 结束"), tokens[8])
    }

    @Test
    fun 未闭合标记按普通文字保留() {
        val tokens = MarkdownParser.parseInline("**没闭合 和 \$没闭合")
        assertEquals(1, tokens.size)
        val text = tokens.single() as MarkdownInline.Text
        assertEquals(false, text.bold)
        assertEquals("**没闭合 和 \$没闭合", text.text)
    }

    @Test
    fun 转义星号不会变成粗体() {
        val tokens = MarkdownParser.parseInline("2 \\* 3 = 6")
        assertEquals(1, tokens.size)
        val text = tokens.single() as MarkdownInline.Text
        assertEquals(false, text.bold)
        assertTrue(text.text.contains("*"))
    }

    @Test
    fun 解析表格列对齐与转义竖线() {
        val html = """
            | 名称 | 数量 | 备注 |
            |:---|---:|:---:|
            | `a|b` | 12 | 第一行 \| 说明 |
            | 只有一列 |
        """.trimIndent()
        val blocks = MarkdownParser.parse(html)
        assertEquals(1, blocks.size)
        val table = blocks[0] as MarkdownBlock.Table
        assertEquals(listOf("名称", "数量", "备注"), table.headers)
        assertEquals(
            listOf(MarkdownAlign.Start, MarkdownAlign.End, MarkdownAlign.Center),
            table.alignments,
        )
        assertEquals(2, table.rows.size)
        assertEquals("`a|b`", table.rows[0][0])
        assertEquals("12", table.rows[0][1])
        assertEquals("第一行 \\| 说明", table.rows[0][2])
        assertEquals(listOf("只有一列", "", ""), table.rows[1])
    }

    @Test
    fun 解析高级公式定界符与粗斜体删除线和实体() {
        val blocks = MarkdownParser.parse("\\[\\begin{aligned}a&=1\\\\b&=2\\end{aligned}\\]")
        assertEquals(1, blocks.size)
        val formula = blocks[0] as MarkdownBlock.Formula
        assertTrue(formula.latex.contains("aligned"))
        assertTrue(formula.latex.contains("b&=2"))

        val tokens = MarkdownParser.parseInline(
            "***重点*** 和 ~~旧~~ 以及 \\(x+y\\) 与 \$\$z^2\$\$ &amp; &lt;tag&gt;",
        )
        val highlighted = tokens.filterIsInstance<MarkdownInline.Text>().first { it.text == "重点" }
        assertTrue(highlighted.bold && highlighted.italic)
        val struck = tokens.filterIsInstance<MarkdownInline.Text>().first { it.text == "旧" }
        assertTrue(struck.strike)
        assertTrue(tokens.contains(MarkdownInline.Formula("x+y")))
        assertTrue(tokens.contains(MarkdownInline.Formula("z^2", display = true)))
        val plain = tokens.filterIsInstance<MarkdownInline.Text>().joinToString("") { it.text }
        assertTrue(plain.contains("& <tag>"))
    }

    @Test
    fun 货币符号不会被误当成公式() {
        val tokens = MarkdownParser.parseInline("价格 $5 and $10")
        assertEquals(1, tokens.size)
        assertEquals("价格 $5 and $10", (tokens.single() as MarkdownInline.Text).text)
    }
}
