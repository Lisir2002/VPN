package com.riolu.vpn.vpn

import org.json.JSONObject

/**
 * 一份内核发布包：下载地址、压缩包与解压后文件的校验信息。
 * 版本清单与内置兜底用的都是这个结构。
 */
data class KernelPackage(
    val tag: String,
    val url: String,
    val gzipSize: Long,
    val gzipSha256: String,
    val soSize: Long,
    val soSha256: String,
) {

    fun toJson(): String = JSONObject()
        .put("tag", tag)
        .put("url", url)
        .put("gzipSize", gzipSize)
        .put("gzipSha256", gzipSha256)
        .put("soSize", soSize)
        .put("soSha256", soSha256)
        .toString()

    companion object {
        /** 清单字段缺失或格式不对时返回 null，由调用方按失败处理 */
        fun fromJson(text: String): KernelPackage? = runCatching {
            val json = JSONObject(text)
            KernelPackage(
                tag = json.getString("tag"),
                url = json.getString("url"),
                gzipSize = json.getLong("gzipSize"),
                gzipSha256 = json.getString("gzipSha256").lowercase(),
                soSize = json.getLong("soSize"),
                soSha256 = json.getString("soSha256").lowercase(),
            )
        }.getOrNull()
    }
}
