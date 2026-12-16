package com.riolu.vpn.vpn

/**
 * 内核发布信息。
 *
 * 随应用内置一份当前版本，下载与校验都按这份信息走；
 * 有新版本时由仓库里的版本清单提供，地址与校验值一并更新。
 */
object KernelManifest {

    /** 内置版本：清单拉不到时按这份下载 */
    val builtin = KernelPackage(
        tag = "v0.0.1-rc1-kernel",
        url = "https://github.com/Lisir2002/VPN/releases/download/v0.0.1-rc1-kernel/libgojni-arm64-v8a.so.gz",
        gzipSize = 32_055_394L,
        gzipSha256 = "7beccb93da1fd96fc7a53ba22ca2f790fbf53eb7917860c5f912fa44c0014e32",
        soSize = 70_575_984L,
        soSha256 = "642d38808721eb41ca91d3799d2ff481b738ed338eab20a8aa63eafdc22da50c",
    )

    /** 版本清单地址，按顺序尝试，直到拿到一份可用的 */
    val manifestUrls = listOf(
        "https://raw.githubusercontent.com/Lisir2002/VPN/main/kernel.json",
        "https://github.com/Lisir2002/VPN/raw/main/kernel.json",
    )

    /**
     * GitHub 前缀代理：把原始地址整段接在后面即可。
     * 代理站由社区维护，能看到请求的地址与访问来源，可在设置里关闭；
     * 可用性会变，内容一律按清单里的校验值核对。
     */
    val mirrors = listOf(
        "https://gh-proxy.com/",
        "https://ghfast.top/",
        "https://fastgit.cc/",
        "https://ghproxy.imciel.com/",
        "https://tvv.tw/",
        "https://gh-proxy.net/",
    )

    /** 一条地址的全部候选线路：直连排第一，代理兜底；关闭公共镜像时只保留直连 */
    fun candidates(rawUrl: String): List<String> = buildList {
        add(rawUrl)
        if (DownloadMirrors.enabled) mirrors.forEach { add(it + rawUrl) }
    }

    /** 清单的全部候选线路 */
    fun manifestCandidates(): List<String> = manifestUrls.flatMap { candidates(it) }

    const val SO_NAME = "libgojni.so"
}
