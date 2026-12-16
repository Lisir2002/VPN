package com.riolu.vpn.linux

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPInputStream

/** 本地 Linux 环境的状态 */
sealed interface LinuxEnvState {
    /** 还没装 rootfs */
    data object Absent : LinuxEnvState

    /** 正在下载或解包 */
    data class Installing(val progress: Int, val message: String) : LinuxEnvState

    /** 可以用了 */
    data object Ready : LinuxEnvState

    /** 出问题了 */
    data class Failed(val message: String) : LinuxEnvState
}

/** 清单里的一项资源 */
data class LinuxEnvAsset(
    val file: String,
    val sha256: String,
)

/** 环境清单：rootfs 的来源与校验，以及随包运行时的校验值 */
data class LinuxEnvManifest(
    val rootfsVersion: String,
    val rootfsUrl: String,
    val rootfsSha256: String,
    val rootfsSize: Long,
    val runtime: Map<String, LinuxEnvAsset>,
)

/**
 * 环境文件的落盘管理。
 *
 * rootfs 不随包分发，运行时从 Alpine 官方镜像下载并校验；
 * 解包后的目录要让隔离进程能读到，所以目录权限与普通应用数据不同。
 */
class LinuxEnvStore(private val context: Context) {

    private val client = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(600, TimeUnit.SECONDS)
        .build()

    val envDir: File = File(context.filesDir, "env")
    val rootfsDir: File = File(envDir, "rootfs")
    val workDir: File = File(envDir, "work")
    val libDir: File = File(envDir, "lib")
    val tmpDir: File = File(envDir, "tmp")
    private val markerFile: File = File(envDir, "rootfs.json")
    private val archiveFile: File = File(envDir, "rootfs.tar.gz")

    private val _state = MutableStateFlow<LinuxEnvState>(LinuxEnvState.Absent)
    val state: StateFlow<LinuxEnvState> = _state.asStateFlow()

    /** 读随包清单 */
    fun manifest(): LinuxEnvManifest? = runCatching {
        val text = context.assets.open("linux-env.json").use { it.readBytes().toString(Charsets.UTF_8) }
        val root = JSONObject(text)
        val rootfs = root.getJSONObject("rootfs")
        val runtime = root.getJSONObject("runtime")
        val files = mutableMapOf<String, LinuxEnvAsset>()
        runtime.keys().forEach { key ->
            val item = runtime.getJSONObject(key)
            files[item.getString("file")] = LinuxEnvAsset(
                file = item.getString("file"),
                sha256 = item.optString("sha256"),
            )
        }
        LinuxEnvManifest(
            rootfsVersion = rootfs.optString("version"),
            rootfsUrl = rootfs.getString("url"),
            rootfsSha256 = rootfs.getString("sha256"),
            rootfsSize = rootfs.optLong("size", 0L),
            runtime = files,
        )
    }.getOrNull()

    /**
     * 准备目录。
     *
     * 隔离进程与应用进程不是同一个 uid，目录要能被它穿过去：
     * filesDir 放开「可穿越」，env 目录可读，work 与 tmp 可写。
     */
    fun prepareDirs(): Boolean = runCatching {
        context.filesDir.setExecutable(true, false)
        envDir.mkdirs()
        rootfsDir.mkdirs()
        workDir.mkdirs()
        libDir.mkdirs()
        tmpDir.mkdirs()
        envDir.setReadable(true, false)
        envDir.setExecutable(true, false)
        rootfsDir.setReadable(true, false)
        rootfsDir.setExecutable(true, false)
        workDir.setReadable(true, false)
        workDir.setWritable(true, false)
        workDir.setExecutable(true, false)
        libDir.setReadable(true, false)
        libDir.setWritable(true, false)
        libDir.setExecutable(true, false)
        tmpDir.setReadable(true, false)
        tmpDir.setWritable(true, false)
        tmpDir.setExecutable(true, false)
        copyRuntimeLibs()
        true
    }.getOrElse {
        _state.value = LinuxEnvState.Failed("环境目录准备失败：" + (it.message ?: "未知原因"))
        false
    }

    /**
     * 把随包的运行时库复制到可写的库里。
     *
     * 原件在 nativeLibraryDir，动态链接器按名字找依赖，
     * 复制一份出来才能用 LD_LIBRARY_PATH 指过去。
     */
    private fun copyRuntimeLibs() {
        val nativeDir = context.applicationInfo.nativeLibraryDir
        val manifest = manifest() ?: return
        manifest.runtime.keys.forEach { name ->
            val source = File(nativeDir, name)
            val target = File(libDir, name)
            if (!source.exists() || target.exists()) return@forEach
            runCatching {
                source.copyTo(target, overwrite = true)
                target.setReadable(true, false)
                target.setExecutable(true, false)
            }
        }
    }

    /** rootfs 是否已经装好 */
    fun isInstalled(): Boolean {
        if (!rootfsDir.exists()) return false
        val marker = runCatching {
            JSONObject(markerFile.readText())
        }.getOrNull() ?: return false
        val manifest = manifest() ?: return false
        return marker.optString("sha256") == manifest.rootfsSha256
    }

    /**
     * 下载并解包 rootfs。
     *
     * 下载完先校验 SHA-256 再解包，避免损坏的包把环境写坏。
     */
    suspend fun install(progress: (Int, String) -> Unit): Boolean = withContext(Dispatchers.IO) {
        val manifest = manifest()
        if (manifest == null) {
            _state.value = LinuxEnvState.Failed("环境清单缺失")
            return@withContext false
        }
        if (!prepareDirs()) return@withContext false
        _state.value = LinuxEnvState.Installing(0, "正在下载 Linux 环境")
        val ok = runCatching {
            val request = Request.Builder().url(manifest.rootfsUrl).build()
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) error("下载失败（HTTP " + response.code + "）")
                val body = response.body ?: error("下载内容为空")
                val total = body.contentLength().takeIf { it > 0 } ?: manifest.rootfsSize
                FileOutputStream(archiveFile).use { output ->
                    body.source().use { source ->
                        val buffer = ByteArray(64 * 1024)
                        var written = 0L
                        while (true) {
                            val read = source.read(buffer)
                            if (read <= 0) break
                            output.write(buffer, 0, read)
                            written += read
                            if (total > 0) {
                                val percent = ((written * 100) / total).toInt().coerceIn(0, 99)
                                _state.value = LinuxEnvState.Installing(percent, "正在下载 Linux 环境")
                            }
                        }
                    }
                }
            }
            val digest = sha256(archiveFile)
            if (digest != manifest.rootfsSha256) {
                error("校验不通过，下载的文件已损坏")
            }
            _state.value = LinuxEnvState.Installing(99, "正在解包 Linux 环境")
            rootfsDir.deleteRecursively()
            rootfsDir.mkdirs()
            GZIPInputStream(archiveFile.inputStream().buffered()).use { gzip ->
                TarReader.extract(gzip, rootfsDir)
            }
            archiveFile.delete()
            markerFile.writeText(
                JSONObject().apply {
                    put("version", manifest.rootfsVersion)
                    put("sha256", manifest.rootfsSha256)
                }.toString(),
            )
            true
        }.getOrElse { error ->
            _state.value = LinuxEnvState.Failed("环境安装失败：" + (error.message ?: "未知原因"))
            false
        }
        if (ok) {
            progress(100, "Linux 环境已就绪")
            _state.value = LinuxEnvState.Ready
        }
        ok
    }

    /** 文件的 SHA-256 */
    fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read <= 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}
