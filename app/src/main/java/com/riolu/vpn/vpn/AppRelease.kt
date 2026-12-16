package com.riolu.vpn.vpn

import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 一个应用版本：来自仓库的发布页。
 *
 * 只有挂了安装包的版本才算候选；版本号、更新说明与发布时间都按发布页原样取，
 * 说明里的 Markdown 在展示前统一清理。
 */
data class AppRelease(
    val tag: String,
    val name: String,
    val body: String,
    val publishedAt: Long,
    val prerelease: Boolean,
    val apkUrl: String,
    val apkSize: Long,
    val apkDigest: String?,
) {

    /** 去掉前缀 v 的版本号，用于比较与展示 */
    val version: String get() = tag.removePrefix("v")

    /** 发布日期，例如 2026-12-14 */
    val dateText: String
        get() = if (publishedAt <= 0L) "" else SimpleDateFormat("MM-dd", Locale.US).format(Date(publishedAt))

    /** 说明段落：去掉 Markdown 标记，空行分段，便于直接排版 */
    val notes: List<String>
        get() = body
            .replace("\r\n", "\n")
            .replace(Regex("""\n{2,}"""), "\n")
            .replace(Regex("""^#+\s*""", RegexOption.MULTILINE), "")
            .replace(Regex("""^\s*[-*]\s+""", RegexOption.MULTILINE), "· ")
            .replace("**", "")
            .replace("`", "")
            .split("\n")
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("Full Changelog") }

    /** 存成 JSON：随安装包记下版本信息，下次启动离线也能找回已下载的安装包 */
    fun toJson(): String = JSONObject()
        .put("tag", tag)
        .put("name", name)
        .put("body", body)
        .put("publishedAt", publishedAt)
        .put("prerelease", prerelease)
        .put("apkUrl", apkUrl)
        .put("apkSize", apkSize)
        .put("apkDigest", apkDigest.orEmpty())
        .toString()

    companion object {

        /** 从随安装包记下的版本信息还原；字段不全时返回 null */
        fun fromJson(text: String): AppRelease? = runCatching {
            val json = JSONObject(text)
            val tag = json.getString("tag")
            AppRelease(
                tag = tag,
                name = json.optString("name").ifBlank { tag },
                body = json.optString("body"),
                publishedAt = json.optLong("publishedAt"),
                prerelease = json.optBoolean("prerelease", tag.contains("-rc")),
                apkUrl = json.getString("apkUrl"),
                apkSize = json.optLong("apkSize"),
                apkDigest = json.optString("apkDigest").takeIf { it.isNotBlank() },
            )
        }.getOrNull()

        /**
         * 解析发版清单。
         *
         * 清单由发布流程生成，带版本号、说明、安装包地址与校验值，
         * 一次请求就能拿到全部信息，不依赖接口配额。
         */
        fun parseManifest(json: String): List<AppRelease> {
            val root = runCatching { JSONObject(json) }.getOrNull() ?: return emptyList()
            val array = root.optJSONArray("releases") ?: return emptyList()
            val list = (0 until array.length()).mapNotNull { index ->
                runCatching { fromManifest(array.getJSONObject(index)) }.getOrNull()
            }
            return list
                .filter { it.tag.isNotBlank() && it.apkUrl.isNotBlank() }
                .sortedWith { a, b -> compareVersions(b.version, a.version) }
        }

        private fun fromManifest(item: JSONObject): AppRelease {
            val tag = item.optString("tag_name").ifBlank { item.optString("tag") }
            val notes = item.optJSONArray("notes")
            val body = if (notes == null) {
                item.optString("body")
            } else {
                (0 until notes.length()).joinToString("\n") { notes.optString(it) }
            }
            val fallbackUrl = if (tag.isBlank()) {
                ""
            } else {
                "https://github.com/Lisir2002/VPN/releases/download/$tag/app-release.apk"
            }
            return AppRelease(
                tag = tag,
                name = item.optString("name").ifBlank { tag },
                body = body,
                publishedAt = parseTime(item.optString("published_at")),
                prerelease = tag.contains("-rc"),
                apkUrl = item.optString("apkUrl").ifBlank { fallbackUrl },
                apkSize = item.optLong("apkSize"),
                apkDigest = item.optString("apkSha256")
                    .takeIf { it.isNotBlank() }
                    ?.let { "sha256:$it" },
            )
        }

        private fun parseTime(raw: String): Long = runCatching {
            SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply {
                timeZone = java.util.TimeZone.getTimeZone("UTC")
            }.parse(raw)?.time ?: 0L
        }.getOrDefault(0L)

        /**
         * 版本号比较：数字段逐个比大小，预发布后缀单独比。
         * 同一数字时，正式版比 rc 新，rc2 比 rc1 新。
         */
        fun compareVersions(a: String, b: String): Int {
            val (aNumbers, aSuffix) = split(a)
            val (bNumbers, bSuffix) = split(b)
            for (i in 0 until maxOf(aNumbers.size, bNumbers.size)) {
                val left = aNumbers.getOrElse(i) { 0 }
                val right = bNumbers.getOrElse(i) { 0 }
                if (left != right) return left.compareTo(right)
            }
            // 数字相同：正式版（无后缀）大于任何预发布
            if (aSuffix.isEmpty() && bSuffix.isEmpty()) return 0
            if (aSuffix.isEmpty()) return 1
            if (bSuffix.isEmpty()) return -1
            val aMatch = Regex("""rc(\d+)""").find(aSuffix)
            val bMatch = Regex("""rc(\d+)""").find(bSuffix)
            val aRc = aMatch?.groupValues?.get(1)?.toIntOrNull() ?: 0
            val bRc = bMatch?.groupValues?.get(1)?.toIntOrNull() ?: 0
            return aRc.compareTo(bRc)
        }

        private fun split(version: String): Pair<List<Int>, String> {
            val cleaned = version.removePrefix("v").trim()
            val core = cleaned.substringBefore("-")
            val suffix = cleaned.substringAfter("-", "")
            val numbers = core.split(".").map { it.takeWhile { ch -> ch.isDigit() }.toIntOrNull() ?: 0 }
            return numbers to suffix
        }
    }
}
