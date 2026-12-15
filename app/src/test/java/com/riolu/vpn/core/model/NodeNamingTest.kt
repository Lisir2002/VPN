package com.riolu.vpn.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized
import org.junit.runners.Parameterized.Parameters

/**
 * NodeNaming 单元测试：parseNodeDisplay / plainName / 旗帜与零宽字符处理。
 *
 * 按当前实现固化的行为（写用例前已逐条核对）：
 * - [plainName] 逐 UTF-16 code unit 判断装饰字符，装饰区间是 0x1F000 / 0x1F1E6..0x1F1FF 等
 *   补充平面码位，而旗帜 emoji（代理对）与常见表情落在区间之外，因此当前不会被剥掉；
 *   零宽字符（U+200B/200C/200D/FEFF）、变体选择符（U+FE0F）与控制符（< 0x20）会被剥掉。
 * - [leadingFlag] / [anyFlag] 同样按 code unit 匹配 U+1F1E6..U+1F1FF，真实旗帜当前识别为 null。
 * 下面的用例把这些实际行为固定下来，后续若修好旗帜剥离，用例会红，提示同步更新。
 */

/** plainName 的边界输入表：零宽、空白折叠、控制符、旗帜保留 */
@RunWith(Parameterized::class)
class PlainNameBoundaryTest(
    private val raw: String,
    private val expected: String,
) {
    companion object {
        @JvmStatic
        @Parameters(name = "{index}: plainName({0}) = {1}")
        fun data(): Array<Array<Any>> = arrayOf(
            // 纯文本原样保留
            arrayOf("新加坡01", "新加坡01"),
            arrayOf("日本东京", "日本东京"),
            // 零宽字符剥掉后相邻文本拼回成一个词
            arrayOf("新\u200B加\u200C坡\uFEFF01", "新加坡01"),
            arrayOf("新\u200B加\u200B坡\u200B01", "新加坡01"),
            // 连续空白（含全角空格）压成一个空格并去掉首尾
            arrayOf("a   b", "a b"),
            arrayOf("a\u3000\u3000b", "a b"),
            arrayOf("  新加坡  ", "新加坡"),
            // 控制字符（换行/制表符）直接丢弃，不占空格
            arrayOf("a\nb\tc", "abc"),
            // 旗帜 emoji 是代理对，当前不在装饰区间内，原样保留
            arrayOf("🇸🇬新加坡01", "🇸🇬新加坡01"),
            // 旗帜后的变体选择符与零宽空格剥掉，普通空格保留
            arrayOf("🇸🇬\uFE0F \u200B新加坡01", "🇸🇬 新加坡01"),
        )
    }

    @Test
    fun plainName按装饰与空白规则处理() {
        assertEquals(expected, raw.plainName())
    }
}

/** 旗帜识别的边界输入表：前缀旗帜与任意位置旗帜，真实 emoji 当前均识别不出 */
@RunWith(Parameterized::class)
class FlagDetectionBoundaryTest(
    private val raw: String,
    private val expectedLeading: String?,
    private val expectedAny: String?,
) {
    companion object {
        @JvmStatic
        @Parameters(name = "{index}: leadingFlag({0}) = {1}, anyFlag({0}) = {2}")
        fun data(): Array<Array<Any?>> = arrayOf(
            // 完整旗帜前缀：代理对匹配不到区域指示符区间，返回 null
            arrayOf<Any?>("🇸🇬新加坡", null, null),
            // 带变体选择符的旗帜同理
            arrayOf<Any?>("🇸🇬\uFE0F日本", null, null),
            // 中间出现的旗帜
            arrayOf<Any?>("节点 🇭🇰 测试", null, null),
            // 普通文本与空串没有旗帜
            arrayOf<Any?>("abc", null, null),
            arrayOf<Any?>("", null, null),
        )
    }

    @Test
    fun 旗帜识别按UTF16码位匹配() {
        assertEquals(expectedLeading, raw.leadingFlag())
        assertEquals(expectedAny, raw.anyFlag())
    }
}

/** parseNodeDisplay 的综合场景：地区/编号/备注拆段、推广词与网址清理、空名回退 */
class NodeNamingTest {

    @Test
    fun 地区与编号拆成标题和编号备注各自留用() {
        val display = parseNodeDisplay("新加坡 01 备注A 备注B")
        assertEquals("新加坡01", display.title)
        assertEquals("新加坡", display.region)
        assertEquals("01", display.code)
        assertEquals("备注A 备注B", display.note)
    }

    @Test
    fun 编号与地区粘连时整段当作标题不拆编号() {
        val display = parseNodeDisplay("新加坡01")
        assertEquals("新加坡01", display.title)
        assertEquals("新加坡", display.region)
        assertEquals("", display.code)
        assertEquals("", display.note)
    }

    @Test
    fun 香港台湾标题用全称并带上编号() {
        val hk = parseNodeDisplay("香港 01")
        assertEquals("中国香港01", hk.title)
        assertEquals("中国香港", hk.region)
        assertEquals("01", hk.code)

        val tw = parseNodeDisplay("台湾 02")
        assertEquals("中国台湾02", tw.title)
        assertEquals("中国台湾", tw.region)
        assertEquals("02", tw.code)
    }

    @Test
    fun 长地区词优先命中不被短词截胡() {
        val display = parseNodeDisplay("印度尼西亚 05")
        assertEquals("印度尼西亚05", display.title)
        assertEquals("印度尼西亚", display.region)
        assertEquals("05", display.code)
    }

    @Test
    fun 推广词与网址从名称里清掉() {
        val display = parseNodeDisplay("德国 01 www.example.com 测试")
        assertEquals("德国01", display.title)
        assertEquals("德国", display.region)
        assertEquals("01", display.code)
        assertEquals("测试", display.note)
    }

    @Test
    fun 首尾装饰分隔符去掉后再拆段() {
        val display = parseNodeDisplay("-日本 01-")
        assertEquals("日本01", display.title)
        assertEquals("日本", display.region)
        assertEquals("01", display.code)
        assertEquals("", display.note)
    }

    @Test
    fun 空名称回退到节点编号() {
        val display = parseNodeDisplay("", id = 7L)
        assertEquals("节点7", display.title)
        assertEquals("其他", display.region)
        assertEquals("", display.code)
        assertEquals("", display.note)
    }

    @Test
    fun 纯空白名称同样回退到节点编号() {
        val display = parseNodeDisplay("   ", id = 3L)
        assertEquals("节点3", display.title)
        assertEquals("其他", display.region)
    }

    @Test
    fun 认不出地区时整体作标题地区为其他() {
        val display = parseNodeDisplay("神秘节点")
        assertEquals("神秘节点", display.title)
        assertEquals("其他", display.region)
        assertEquals("", display.code)
        assertEquals("", display.note)
    }

    @Test
    fun 编号不在第二段时不拆编号整段留在标题() {
        val display = parseNodeDisplay("日本 东京 03")
        assertEquals("日本", display.title)
        assertEquals("日本", display.region)
        assertEquals("", display.code)
        assertEquals("东京 03", display.note)
    }

    @Test
    fun 版本号样式的片段不会被当成网址清掉() {
        // 「v2.0」顶级段是数字，不满足裸域名规则，应原样留在名称里
        val display = parseNodeDisplay("v2.0 新加坡")
        assertEquals("v2.0 新加坡", display.title)
        assertEquals("新加坡", display.region)
    }

    @Test
    fun 官方网站按交替分支残留网站字样() {
        // 推广词正则先命中「官方」，「网站」两字留到名称里 —— 固化当前行为
        val display = parseNodeDisplay("官方网站")
        assertEquals("网站", display.title)
        assertEquals("其他", display.region)
    }

    @Test
    fun 零宽字符拆开的地区词清理后仍能识别() {
        val display = parseNodeDisplay("新\u200B加\u200B坡\u200B01")
        assertEquals("新加坡01", display.title)
        assertEquals("新加坡", display.region)
    }

    @Test
    fun 带旗帜前缀的名称地区仍按关键词识别但不拆编号() {
        // 旗帜当前不被剥掉，首段是旗帜碎片，编号拆分不生效；地区靠关键词兜底
        val display = parseNodeDisplay("🇸🇬 新加坡 01")
        assertEquals("🇸🇬 新加坡 01", display.title)
        assertEquals("新加坡", display.region)
        assertEquals("", display.code)
    }

    @Test
    fun 未知旗帜不影响地区关键词识别() {
        val display = parseNodeDisplay("帕劳🇵🇼节点")
        assertEquals("帕劳🇵🇼节点", display.title)
        assertEquals("其他", display.region)
    }
}
