package com.riolu.vpn.vpn

import com.riolu.vpn.log.RioluLogger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * 从仓库拉取内核版本清单。
 *
 * 清单是仓库里的一个静态文件，不走接口，没有调用频率限制；
 * 每次检查都带时间戳，避免拿到缓存里的旧清单。
 */
object KernelUpdater {

    private const val TAG = "KernelUpdater"

    private val client = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(12, TimeUnit.SECONDS)
        .build()

    /** 最新发布包；全部线路都拿不到时返回失败原因 */
    suspend fun latest(): Result<KernelPackage> = withContext(Dispatchers.IO) {
        val sources = GithubMirror.ordered(KernelManifest.manifestCandidates())
        var failure: Throwable = IOException("无法连接内核仓库")
        for (base in sources) {
            val result = runCatching {
                val request = Request.Builder()
                    .url("$base?t=${System.currentTimeMillis()}")
                    .get()
                    .build()
                client.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) throw IOException("清单返回 HTTP ${response.code}")
                    val body = response.body?.string().orEmpty()
                    KernelPackage.fromJson(body) ?: throw IOException("清单内容不完整")
                }
            }
            result.onSuccess { pkg ->
                RioluLogger.i(TAG, "清单可用：${pkg.tag}（${GithubMirror.label(base)}）")
                return@withContext Result.success(pkg)
            }
            failure = result.exceptionOrNull() ?: failure
        }
        RioluLogger.w(TAG, "清单获取失败：${failure.message}")
        Result.failure(IOException("连不上内核仓库，已试过 ${sources.size} 条线路"))
    }
}
