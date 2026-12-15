package com.riolu.vpn.net

import com.riolu.vpn.core.model.FlowRecord
import com.riolu.vpn.core.model.UserSummary
import org.json.JSONObject

/**
 * 门户页面的解析：站点没有给 JSON 的地方，都从服务端渲染的 HTML 里取。
 */
object PortalParser {

    private val csrfRegex = Regex("""<meta\s+name="csrf-token"\s+content="([^"]+)"""")
    private val userRegex = Regex("""var\s+user\s*=\s*(\{[^;]*\})""")
    private val subUrlRegex = Regex("""currentSubUrl\s*=\s*"([^"]+)"""")
    private val rowRegex = Regex("""<tr[^>]*>(.*?)</tr>""", RegexOption.DOT_MATCHES_ALL)
    private val cellRegex = Regex("""<t[dh][^>]*>(.*?)</t[dh]>""", RegexOption.DOT_MATCHES_ALL)
    private val tagRegex = Regex("""<[^>]+>""")

    fun csrf(html: String): String? = csrfRegex.find(html)?.groupValues?.get(1)

    /** 每个已登录页面都内嵌同一份用户摘要 */
    fun userSummary(html: String): UserSummary? {
        val json = userRegex.find(html)?.groupValues?.get(1) ?: return null
        return runCatching {
            val obj = JSONObject(json)
            UserSummary(
                email = obj.optString("email"),
                balance = obj.opt("balance")?.toString().orEmpty(),
                plan = obj.optString("plan"),
                expiredAt = obj.optString("expired_at"),
                usedGb = obj.optString("used_gb"),
                totalGb = obj.optString("total_gb"),
            )
        }.getOrNull()
    }

    /** 订阅地址内嵌在首页脚本里，斜杠是转义过的 */
    fun subscriptionUrl(html: String): String? =
        subUrlRegex.find(html)?.groupValues?.get(1)?.replace("\\/", "/")

    /** 流量明细表格：记录时间 / 实际上行 / 实际下行 / 扣费倍率 / 合计 */
    fun flowRecords(html: String): List<FlowRecord> =
        rowRegex.findAll(html).mapNotNull { row ->
            val inner = row.groupValues[1]
            if (inner.contains("<th", ignoreCase = true)) return@mapNotNull null
            val cells = cellRegex.findAll(inner).map { clean(it.groupValues[1]) }.toList()
            if (cells.size < 5) return@mapNotNull null
            FlowRecord(
                date = cells[0],
                upload = cells[1],
                download = cells[2],
                rate = cells[3],
                total = cells[4],
            )
        }.toList()

    private fun clean(raw: String): String =
        tagRegex.replace(raw, "")
            .replace("&nbsp;", " ")
            .replace("&amp;", "&")
            .trim()
}
