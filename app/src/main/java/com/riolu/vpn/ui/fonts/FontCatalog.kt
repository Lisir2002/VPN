package com.riolu.vpn.ui.fonts

import android.content.Context
import com.riolu.vpn.log.RioluLogger
import com.riolu.vpn.vpn.GithubMirror
import com.riolu.vpn.ui.theme.FONT_PACK_PREFIX
import com.riolu.vpn.vpn.KernelManifest
import com.riolu.vpn.vpn.ManifestVerifier
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.Locale
import java.util.concurrent.TimeUnit

/** 资源包里的一个字形文件：文件名与它对应的字重 */
data class FontPackFile(val fileName: String, val weight: Int)

/**
 * 一个字体资源包。
 *
 * 由发布页的字体目录下发，客户端不认识具体是哪款字体，只按清单里的地址下载、
 * 按摘要核对、按文件名取字。加字体只需要放文件与改清单，不用重新发版。
 */
data class FontPack(
    val id: String,
    val label: String,
    val note: String,
    val url: String,
    val sizeBytes: Long,
    val sha256: String,
    val files: List<FontPackFile>,
) {
    val fontId: String get() = FONT_PACK_PREFIX + id
}

/**
 * 字体目录。
 *
 * 清单放在仓库的 fonts/fonts.json，字体包放在同一个目录下；
 * 启动时拉一次并缓存到本地，拉不到就用上次的结果，离线也不会把字体列表清空。
 */
object FontCatalog {

    private const val TAG = "FontCatalog"

    /** 目录清单地址，按顺序试；代理前缀由 KernelManifest 统一提供 */
    private val manifestUrls = listOf(
        "https://raw.githubusercontent.com/Lisir2002/VPN/main/fonts/fonts.json",
        "https://github.com/Lisir2002/VPN/raw/main/fonts/fonts.json",
    )

    /** 清单里没写地址时，按仓库目录拼下载地址 */
    private const val DEFAULT_BASE = "https://raw.githubusercontent.com/Lisir2002/VPN/main/fonts/"

    private val client = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(12, TimeUnit.SECONDS)
        // 只允许 https 内部跳转，禁止被重定向降级到明文
        .followSslRedirects(false)
        .build()

    private val _packs = MutableStateFlow<List<FontPack>>(emptyList())
    val packs: StateFlow<List<FontPack>> = _packs.asStateFlow()

    private val _hint = MutableStateFlow<String?>(null)

    /** 目录读取的一句结果，界面用来提示「用的是上次的列表」 */
    val hint: StateFlow<String?> = _hint.asStateFlow()

    fun pack(id: String): FontPack? = _packs.value.firstOrNull { it.id == id }

    fun packOfFontId(fontId: String): FontPack? =
        if (fontId.startsWith(FONT_PACK_PREFIX)) pack(fontId.removePrefix(FONT_PACK_PREFIX)) else null

    /** 读本地缓存，让界面在联网前就有列表；缓存同样先验签再解析 */
    fun loadCache(context: Context) {
        val file = cacheFile(context)
        val sigFile = cacheSigFile(context)
        if (!file.isFile || !sigFile.isFile) return
        val raw = runCatching { file.readBytes() }.getOrNull() ?: return
        val sigText = runCatching { sigFile.readText() }.getOrNull() ?: return
        if (!ManifestVerifier.verify(raw, sigText)) {
            RioluLogger.w(TAG, "字体目录缓存验签失败，已忽略")
            return
        }
        val parsed = runCatching { parse(String(raw, Charsets.UTF_8)) }.getOrNull() ?: return
        _packs.value = parsed
    }

    /** 拉取最新目录；失败时保留当前列表并给出原因 */
    suspend fun refresh(context: Context): Result<Unit> = withContext(Dispatchers.IO) {
        val rules = KernelManifest.candidates(manifestUrls.first()) +
            KernelManifest.candidates(manifestUrls[1])
        var lastError: Throwable = IOException("没有可用的线路")
        for (url in GithubMirror.ordered(rules)) {
            val attempt = runCatching { fetch(url) }
            val packs = attempt.getOrNull()
            if (packs != null) {
                _packs.value = packs
                cacheFile(context).parentFile?.mkdirs()
                runCatching { cacheFile(context).writeBytes(rawManifest ?: ByteArray(0)) }
                runCatching { cacheSigFile(context).writeText(rawSignature.orEmpty()) }
                _hint.value = null
                RioluLogger.i(TAG, "字体目录就绪：${packs.size} 个资源包")
                return@withContext Result.success(Unit)
            }
            lastError = attempt.exceptionOrNull() ?: IOException("目录格式不对")
            RioluLogger.w(TAG, "目录线路失败：${GithubMirror.label(url)}，${lastError.message}")
        }
        _hint.value = "字体列表没更新成功，先显示上次的结果"
        Result.failure(lastError)
    }

    private var rawManifest: ByteArray? = null
    private var rawSignature: String? = null

    /** 同线路下载清单原文与旁路签名（<URL>.sig），验签通过才解析 */
    private fun fetch(url: String): List<FontPack> {
        val raw = download(url, "字体目录")
        val sigText = download("$url.sig", "字体目录签名").toString(Charsets.UTF_8)
        if (!ManifestVerifier.verify(raw, sigText)) {
            RioluLogger.w(TAG, "字体目录验签失败，拒绝使用：$url")
            throw IOException("字体目录验签失败，已拒绝使用")
        }
        val body = String(raw, Charsets.UTF_8)
        val packs = parse(body)
        if (packs.isEmpty()) throw IOException("目录里没有字体包")
        rawManifest = raw
        rawSignature = sigText
        return packs
    }

    /** 下载原始字节；HTTP 非 2xx 或空响应都算失败 */
    private fun download(url: String, label: String): ByteArray {
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", "RioluVPN-Fonts")
            .get()
            .build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw IOException("${label}返回 HTTP ${response.code}")
            return response.body?.bytes() ?: throw IOException("${label}为空")
        }
    }

    private fun parse(json: String): List<FontPack> {
        val root = JSONObject(json)
        val base = root.optString("base").ifBlank { DEFAULT_BASE }
        val array = root.optJSONArray("packs") ?: return emptyList()
        return (0 until array.length()).mapNotNull { index ->
            val item = array.optJSONObject(index) ?: return@mapNotNull null
            val id = item.optString("id").takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val file = item.optString("file").ifBlank { "$id.zip" }
            val url = item.optString("url").ifBlank { base + file }
            val fontsArray = item.optJSONArray("fonts") ?: return@mapNotNull null
            val files = (0 until fontsArray.length()).mapNotNull { fontIndex ->
                val font = fontsArray.optJSONObject(fontIndex) ?: return@mapNotNull null
                val name = font.optString("file").takeIf { it.isNotBlank() } ?: return@mapNotNull null
                FontPackFile(fileName = name, weight = font.optInt("weight", 400))
            }
            if (files.isEmpty()) return@mapNotNull null
            FontPack(
                id = id,
                label = item.optString("name").ifBlank { id },
                note = item.optString("note"),
                url = url,
                sizeBytes = item.optLong("size", 0L),
                sha256 = item.optString("sha256"),
                files = files,
            )
        }
    }

    private fun cacheFile(context: Context): File =
        File(File(context.filesDir, "fonts"), "catalog.json")

    private fun cacheSigFile(context: Context): File =
        File(File(context.filesDir, "fonts"), "catalog.json.sig")

    /** 体积文案，例如 19.9 MB */
    fun sizeText(bytes: Long): String =
        String.format(Locale.US, "%.1f MB", bytes / 1024.0 / 1024.0)
}