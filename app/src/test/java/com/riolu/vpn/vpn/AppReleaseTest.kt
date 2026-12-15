package com.riolu.vpn.vpn

import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized
import org.junit.runners.Parameterized.Parameters

/**
 * AppRelease 单元测试：compareVersions 与 parseManifest 的容错。
 *
 * 边界关注点：版本号缺段补齐、数值比较而非字典序、rc 后缀次序、
 * 清单 JSON 非法/缺字段/坏条目时不抛异常并尽量解析出可用版本。
 */

/** compareVersions 的参数化表：期望值取结果的符号（-1/0/1） */
@RunWith(Parameterized::class)
class CompareVersionsBoundaryTest(
    private val a: String,
    private val b: String,
    private val expectedSign: Int,
) {
    companion object {
        @JvmStatic
        @Parameters(name = "{index}: compare({0}, {1}) sign={2}")
        fun data(): Array<Array<Any>> = arrayOf(
            arrayOf("1.0.0", "1.0.0", 0),
            arrayOf("1.0.1", "1.0.0", 1),
            arrayOf("1.0.0", "1.0.1", -1),
            // 缺段按 0 补齐，与补全 0 等价
            arrayOf("1.0", "1.0.0", 0),
            arrayOf("1.0.0.0", "1.0.0", 0),
            // 数值比较，10 不按字典序排在 9 前面
            arrayOf("2.0.0", "1.9.9", 1),
            arrayOf("1.10.0", "1.9.0", 1),
            // v 前缀与首尾空白忽略
            arrayOf("v1.0.0", "1.0.0", 0),
            arrayOf(" 1.0 ", "1.0", 0),
            // 同数字时正式版新于预发布
            arrayOf("1.0.0", "1.0.0-rc1", 1),
            arrayOf("1.0.0-rc1", "1.0.0", -1),
            // rc 按后面的数字比大小
            arrayOf("1.0.0-rc2", "1.0.0-rc1", 1),
            arrayOf("0.0.1-rc34", "0.0.1-rc9", 1),
            arrayOf("1.0.0-rc2", "1.0.0-rc10", -1),
            // 无数字的 rc 与非 rc 后缀都按 rc0 参与比较
            arrayOf("1.0.0-rc", "1.0.0-rc1", -1),
            arrayOf("1.0.0-beta1", "1.0.0-rc1", -1),
            // 非数字段按 0 处理
            arrayOf("1.a.0", "1.0.0", 0),
        )
    }

    @Test
    fun 版本号按数字段逐段与预发布后缀比较() {
        val raw = AppRelease.compareVersions(a, b)
        val actual = if (raw > 0) 1 else if (raw < 0) -1 else 0
        assertEquals("compareVersions($a, $b) 的符号", expectedSign, actual)
    }
}

/** parseManifest 的容错与字段回退场景 */
class ParseManifestTest {

    /** 构造 {"releases":[...]} 清单，避免手写 JSON 转义出错 */
    private fun manifestOf(vararg items: Any): String {
        val array = JSONArray()
        items.forEach { array.put(it) }
        return JSONObject().put("releases", array).toString()
    }

    @Test
    fun 非法或缺releases的清单返回空列表() {
        assertTrue(AppRelease.parseManifest("").isEmpty())
        assertTrue(AppRelease.parseManifest("not json").isEmpty())
        assertTrue(AppRelease.parseManifest("{}").isEmpty())
        // releases 不是数组时同样容错返回空
        assertTrue(AppRelease.parseManifest("""{"releases": 1}""").isEmpty())
    }

    @Test
    fun 完整条目的各字段按清单解析() {
        val json = manifestOf(
            JSONObject()
                .put("tag_name", "v0.0.2")
                .put("name", "0.0.2")
                .put("body", "说明")
                .put("published_at", "2026-12-14T08:00:00Z")
                .put("apkUrl", "https://x/a.apk")
                .put("apkSize", 12345L)
                .put("apkSha256", "abcd"),
        )
        val release = AppRelease.parseManifest(json).single()
        assertEquals("v0.0.2", release.tag)
        assertEquals("0.0.2", release.version)
        assertEquals("0.0.2", release.name)
        assertEquals("说明", release.body)
        assertFalse(release.prerelease)
        assertEquals("https://x/a.apk", release.apkUrl)
        assertEquals(12345L, release.apkSize)
        assertEquals("sha256:abcd", release.apkDigest)
        // 发布时间按 UTC 解析
        val expectedTime = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US)
            .apply { timeZone = TimeZone.getTimeZone("UTC") }
            .parse("2026-12-14T08:00:00Z")!!
            .time
        assertEquals(expectedTime, release.publishedAt)
    }

    @Test
    fun 只给tag时名称与下载地址按规则回退() {
        val release = AppRelease.parseManifest(manifestOf(JSONObject().put("tag", "v1.2.3"))).single()
        assertEquals("v1.2.3", release.tag)
        assertEquals("1.2.3", release.version)
        // 没有 name 时用 tag 兜底
        assertEquals("v1.2.3", release.name)
        // 没有 apkUrl 时拼固定下载地址
        assertEquals(
            "https://github.com/Lisir2002/VPN/releases/download/v1.2.3/app-release.apk",
            release.apkUrl,
        )
        assertEquals(0L, release.apkSize)
        assertNull(release.apkDigest)
        assertEquals(0L, release.publishedAt)
        assertEquals("", release.dateText)
    }

    @Test
    fun tag_name优先于tag字段() {
        val json = manifestOf(
            JSONObject().put("tag_name", "v2.0").put("tag", "v1.0").put("apkUrl", "https://x/a.apk"),
        )
        assertEquals("v2.0", AppRelease.parseManifest(json).single().tag)
    }

    @Test
    fun 名称里带rc的版本标记为预发布() {
        val json = manifestOf(JSONObject().put("tag", "v0.0.1-rc34").put("apkUrl", "https://x/a.apk"))
        assertTrue(AppRelease.parseManifest(json).single().prerelease)
    }

    @Test
    fun 空tag的条目被剔除即使带了下载地址() {
        val json = manifestOf(
            JSONObject().put("name", "x").put("apkUrl", "https://x/a.apk"),
            JSONObject().put("tag", "v1").put("apkUrl", "https://y/b.apk"),
        )
        val list = AppRelease.parseManifest(json)
        assertEquals(1, list.size)
        assertEquals("v1", list[0].tag)
    }

    @Test
    fun 数组型notes拼成正文并分段() {
        val json = manifestOf(
            JSONObject()
                .put("tag", "v1")
                .put("notes", JSONArray().put("第一行").put("第二行"))
                .put("apkUrl", "https://x/a.apk"),
        )
        val release = AppRelease.parseManifest(json).single()
        assertEquals("第一行\n第二行", release.body)
        assertEquals(listOf("第一行", "第二行"), release.notes)
    }

    @Test
    fun 非法发布时间退化为零() {
        val json = manifestOf(
            JSONObject().put("tag", "v1").put("published_at", "not-a-date").put("apkUrl", "https://x/a.apk"),
        )
        val release = AppRelease.parseManifest(json).single()
        assertEquals(0L, release.publishedAt)
        assertEquals("", release.dateText)
    }

    @Test
    fun 说明里的Markdown标记清理掉() {
        val json = manifestOf(
            JSONObject()
                .put("tag", "v1")
                .put("body", "## 更新\n- 修复 **bug**\n\n`code`\nFull Changelog: x")
                .put("apkUrl", "https://x/a.apk"),
        )
        val notes = AppRelease.parseManifest(json).single().notes
        assertEquals(listOf("更新", "· 修复 bug", "code"), notes)
    }

    @Test
    fun 坏条目跳过且整体按版本降序() {
        val json = """
            {"releases": [
                {"tag": "v0.0.1-rc9", "apkUrl": "https://x/a.apk"},
                "garbage",
                {"tag": "v0.0.1-rc34", "apkUrl": "https://x/b.apk"},
                {"tag": "v0.0.2", "apkUrl": "https://x/c.apk"}
            ]}
        """.trimIndent()
        val list = AppRelease.parseManifest(json)
        assertEquals(listOf("v0.0.2", "v0.0.1-rc34", "v0.0.1-rc9"), list.map { it.tag })
    }
}
