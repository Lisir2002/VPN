package com.riolu.vpn.core.model

import java.util.Locale

/**
 * 节点命名的结构化解析。
 *
 * 门户的节点名是一整串自由文本，例如「🇸🇬 新加坡01 官网xxx」。
 * 直接按字符串截取会在边界情况上出错（只有旗帜、夹着零宽字符、后缀过长等），
 * 所以这里先把名字拆成 地区 / 编号 / 备注 三段，再交给界面各自取用。
 *
 * 任何字段都不会返回空白：解析不出内容时逐级退回地区名、节点编号。
 */
data class NodeDisplay(
    /** 标题：地区 + 编号，例如「新加坡01」 */
    val title: String,
    /** 地区名，例如「新加坡」；认不出时为「其他」 */
    val region: String,
    /** 编号，例如「01」；没有编号时为空串 */
    val code: String,
    /** 名称里附带的其他说明，例如「官网xxx」 */
    val note: String,
)

/** 名称里的推广词：出现即去掉，前后空格由后续清理收干净 */
private val PromoNoise = Regex("""官网|官方|官方网站|官网入口|官网地址""")

/** 去掉推广词后可能残留在首尾的分隔符 */
private val EdgeSeparators = Regex("""^[\-·|_/]+|[\-·|_/]+$""")

/**
 * 地区关键词 → 国家与大洲。
 *
 * code 是 ISO 3166-1 两位小写代码，界面按它取本地的旗帜图片；
 * flag 只用于从节点名里的 emoji 反查地区，不再直接显示，
 * 因为部分设备的系统字体缺国旗字形，emoji 会渲染成色块或字母。
 * 长关键词排前面，避免「印度尼西亚」被「印度」抢先命中。
 */
internal data class RegionMeta(
    val keyword: String,
    val country: String,
    val continent: String,
    val code: String,
    val flag: String,
)

internal val RegionTable: List<RegionMeta> = listOf(
    RegionMeta("香港", "中国香港", "亚洲", "hk", "🇭🇰"),
    RegionMeta("台湾", "中国台湾", "亚洲", "tw", "🇹🇼"),
    RegionMeta("日本", "日本", "亚洲", "jp", "🇯🇵"),
    RegionMeta("新加坡", "新加坡", "亚洲", "sg", "🇸🇬"),
    RegionMeta("韩国", "韩国", "亚洲", "kr", "🇰🇷"),
    RegionMeta("马来西亚", "马来西亚", "亚洲", "my", "🇲🇾"),
    RegionMeta("马来", "马来西亚", "亚洲", "my", "🇲🇾"),
    RegionMeta("大马", "马来西亚", "亚洲", "my", "🇲🇾"),
    RegionMeta("狮城", "新加坡", "亚洲", "sg", "🇸🇬"),
    RegionMeta("印度尼西亚", "印度尼西亚", "亚洲", "id", "🇮🇩"),
    RegionMeta("印尼", "印度尼西亚", "亚洲", "id", "🇮🇩"),
    RegionMeta("泰国", "泰国", "亚洲", "th", "🇹🇭"),
    RegionMeta("印度", "印度", "亚洲", "in", "🇮🇳"),
    RegionMeta("菲律宾", "菲律宾", "亚洲", "ph", "🇵🇭"),
    RegionMeta("越南", "越南", "亚洲", "vn", "🇻🇳"),
    RegionMeta("美国", "美国", "北美洲", "us", "🇺🇸"),
    RegionMeta("加拿大", "加拿大", "北美洲", "ca", "🇨🇦"),
    RegionMeta("墨西哥", "墨西哥", "北美洲", "mx", "🇲🇽"),
    RegionMeta("巴西", "巴西", "南美洲", "br", "🇧🇷"),
    RegionMeta("阿根廷", "阿根廷", "南美洲", "ar", "🇦🇷"),
    RegionMeta("英国", "英国", "欧洲", "gb", "🇬🇧"),
    RegionMeta("法国", "法国", "欧洲", "fr", "🇫🇷"),
    RegionMeta("德国", "德国", "欧洲", "de", "🇩🇪"),
    RegionMeta("荷兰", "荷兰", "欧洲", "nl", "🇳🇱"),
    RegionMeta("意大利", "意大利", "欧洲", "it", "🇮🇹"),
    RegionMeta("西班牙", "西班牙", "欧洲", "es", "🇪🇸"),
    RegionMeta("瑞士", "瑞士", "欧洲", "ch", "🇨🇭"),
    RegionMeta("瑞典", "瑞典", "欧洲", "se", "🇸🇪"),
    RegionMeta("波兰", "波兰", "欧洲", "pl", "🇵🇱"),
    RegionMeta("俄罗斯", "俄罗斯", "欧洲", "ru", "🇷🇺"),
    RegionMeta("土耳其", "土耳其", "欧洲", "tr", "🇹🇷"),
    RegionMeta("南非", "南非", "非洲", "za", "🇿🇦"),
    RegionMeta("埃及", "埃及", "非洲", "eg", "🇪🇬"),
    RegionMeta("澳大利亚", "澳大利亚", "大洋洲", "au", "🇦🇺"),
    RegionMeta("澳洲", "澳大利亚", "大洋洲", "au", "🇦🇺"),
    RegionMeta("新西兰", "新西兰", "大洋洲", "nz", "🇳🇿"),
).sortedByDescending { it.keyword.length }

/** 线路类型关键词：门户没有专门的字段，只有节点名里写了才认 */
private val LineKeywords = listOf("家宽", "原生", "专线", "数据中心", "BGP", "IEPL", "IPLC")

/**
 * 名称里附带的网址：带协议的、www 开头的、以及裸域名。
 * 裸域名要求顶级域是两位以上字母，避免把「v2.0」这类版本号误判成网址。
 */
private val UrlPattern = Regex(
    "(?i)(?:https?://|www\\.)[^\\s]+|(?<![\\w.])[a-z0-9-]+(?:\\.[a-z0-9-]+)*\\.[a-z]{2,}(?:/[^\\s]*)?",
)

/** 只含装饰字符的片段，去掉后什么都不剩 */
private fun Char.isDecoration(): Boolean {
    val c = code
    return c >= 0x1F000 ||
        c in 0x1F1E6..0x1F1FF ||
        c == 0xFE0F ||
        c == 0x200D ||
        c == 0x200B ||
        c == 0x200C ||
        c == 0xFEFF ||
        c < 0x20
}

/** 去掉旗帜、表情与零宽字符，空白压成一个空格 */
internal fun String.plainName(): String =
    buildString {
        for (ch in this@plainName) {
            if (ch.isDecoration()) continue
            append(if (ch.isWhitespace()) ' ' else ch)
        }
    }.replace(Regex(" +"), " ").trim()

/** 取节点名开头连续的国家旗帜（区域指示符对） */
internal fun String.leadingFlag(): String? {
    val flags = mutableListOf<Char>()
    var index = 0
    while (index < length) {
        val c = this[index]
        when {
            c.code in 0x1F1E6..0x1F1FF -> {
                flags += c
                index++
            }
            c.code == 0xFE0F || c.code == 0x200D -> index++
            else -> break
        }
    }
    return if (flags.size >= 2) flags.joinToString("") else null
}

/** 名称里任意位置出现的国旗，取第一个；用于开头没写旗帜的节点 */
internal fun String.anyFlag(): String? {
    var index = 0
    while (index + 1 < length) {
        val first = this[index]
        val second = this[index + 1]
        if (first.code in 0x1F1E6..0x1F1FF && second.code in 0x1F1E6..0x1F1FF) {
            return "$first$second"
        }
        index++
    }
    return null
}

/** 按旗帜反查地区；认不出时返回 null */
internal fun regionOfFlag(flag: String?): RegionMeta? =
    flag?.let { f -> RegionTable.firstOrNull { it.flag == f } }

/** 按关键词反查地区；认不出时返回 null */
internal fun regionOfKeyword(text: String): RegionMeta? =
    RegionTable.firstOrNull { text.contains(it.keyword) }

/** 从任意名称里提炼展示用的三段 */
internal fun parseNodeDisplay(rawName: String, id: Long = 0L): NodeDisplay {
    val cleaned = rawName.plainName()
        .replace(UrlPattern, " ")
        // 门户爱往名字里塞「官网」这类推广词，它们不是节点信息，先摘掉再拆段
        .replace(PromoNoise, " ")
        .replace(EdgeSeparators, " ")
        .replace(Regex(" +"), " ")
        .trim()
    val region = regionOfKeyword(cleaned) ?: regionOfFlag(rawName.leadingFlag())

    if (cleaned.isEmpty()) {
        val fallback = region?.country ?: "节点$id"
        return NodeDisplay(title = fallback, region = region?.country ?: "其他", code = "", note = "")
    }

    val parts = cleaned.split(' ').filter { it.isNotEmpty() }
    val head = parts.firstOrNull().orEmpty()
    val second = parts.getOrNull(1).orEmpty()

    // 编号紧跟在地区后面：「新加坡01」或「新加坡 01」
    val headRegion = regionOfKeyword(head)
    val code = when {
        headRegion != null && second.length in 1..3 && second.all { it.isDigit() } -> second
        headRegion != null -> ""
        else -> ""
    }
    val title = when {
        headRegion != null && second.length in 1..3 && second.all { it.isDigit() } ->
            headRegion.country + second
        headRegion != null -> head
        else -> cleaned
    }
    val note = parts.drop(if (code.isEmpty()) 1 else 2).joinToString(" ")
    return NodeDisplay(
        title = title,
        region = (headRegion ?: region)?.country ?: "其他",
        code = code,
        note = note,
    )
}

/** 线路类型：只有名称里写明时才给值 */
internal fun String.lineLabelOrNull(): String? =
    LineKeywords.firstOrNull { contains(it) }

/** 倍率文案 */
internal fun rateLabelOf(rate: String): String = "${rate.trim()} 倍"

/** 协议名统一大写 */
internal fun protocolLabelOf(type: String): String = type.uppercase(Locale.US)
