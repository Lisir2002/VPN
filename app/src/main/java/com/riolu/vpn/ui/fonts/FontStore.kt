package com.riolu.vpn.ui.fonts

import android.content.Context
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import com.riolu.vpn.log.RioluLogger
import com.riolu.vpn.vpn.ChunkedDownload
import com.riolu.vpn.vpn.DownloadGate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.ZipInputStream

/** 字体资源包在设备上的状态 */
sealed interface FontPackState {
    /** 没下载过 */
    data object Missing : FontPackState

    /** 正在下载，给界面画进度 */
    data class Downloading(
        val bytes: Long,
        val total: Long,
        val speedBps: Long,
        val source: String,
    ) : FontPackState

    /** 已暂停：保留已下载的部分，点继续从断点接着下 */
    data class Paused(
        val bytes: Long,
        val total: Long,
        val source: String,
    ) : FontPackState

    /** 已下载并解压，可以直接用 */
    data object Installed : FontPackState

    /** 下载或解压失败，原因给用户看 */
    data class Failed(val message: String) : FontPackState
}

/**
 * 字体资源包的下载、校验与取用。
 *
 * 走和内核、安装包一样的线路策略：先探一条能通的路，断线续传、换线重试；
 * 下完按清单里的摘要核对，再解压到应用私有目录，之后由 Compose 直接按文件取字。
 */
object FontStore {

    private const val TAG = "FontStore"

    private val _states = MutableStateFlow<Map<String, FontPackState>>(emptyMap())
    val states: StateFlow<Map<String, FontPackState>> = _states.asStateFlow()

    /** 每个字体包各自的暂停闸门；暂停一个包不影响另一个包下载 */
    private val gates = ConcurrentHashMap<String, DownloadGate>()

    fun dir(context: Context, pack: FontPack): File = File(File(context.filesDir, "fonts"), pack.id)

    fun isInstalled(context: Context, pack: FontPack): Boolean =
        pack.files.all { spec ->
            File(dir(context, pack), spec.fileName).let { it.isFile && it.length() > 0L }
        }

    fun stateOf(context: Context, pack: FontPack): FontPackState =
        _states.value[pack.id]
            ?: if (isInstalled(context, pack)) FontPackState.Installed else FontPackState.Missing

    private fun publish(pack: FontPack, state: FontPackState) {
        _states.update { it + (pack.id to state) }
    }

    /** 已安装时给出可用的字体族，没装或文件缺失时返回空 */
    fun family(context: Context, pack: FontPack): FontFamily? {
        if (!isInstalled(context, pack)) return null
        val fonts = pack.files.mapNotNull { spec ->
            val file = File(dir(context, pack), spec.fileName)
            if (file.isFile) Font(file = file, weight = FontWeight(spec.weight)) else null
        }
        return if (fonts.isEmpty()) null else FontFamily(fonts)
    }

    suspend fun install(context: Context, pack: FontPack): Result<Unit> = withContext(Dispatchers.IO) {
        val appContext = context.applicationContext
        if (isInstalled(appContext, pack)) {
            publish(pack, FontPackState.Installed)
            return@withContext Result.success(Unit)
        }
        // 同一个包已在下载或暂停中：再点一次当作继续，不重新开一条
        val running = gates[pack.id]
        if (running != null && !running.isCancelled) {
            resume(running, pack)
            return@withContext Result.success(Unit)
        }
        val gate = DownloadGate()
        gates[pack.id] = gate
        publish(
            pack,
            FontPackState.Downloading(bytes = 0L, total = pack.sizeBytes, speedBps = 0L, source = ""),
        )

        val zip = File(File(appContext.cacheDir, "fonts"), "${pack.id}.zip")
        val result = runCatching {
            zip.parentFile?.mkdirs()
            download(pack, zip, gate)
            verify(zip, pack)
            extract(zip, dir(appContext, pack), pack)
            zip.delete()
            if (!isInstalled(appContext, pack)) throw IOException("解压后没找到字体文件")
        }

        gates.remove(pack.id, gate)
        result.onSuccess {
            RioluLogger.i(TAG, "字体包就绪：${pack.label}")
            publish(pack, FontPackState.Installed)
        }.onFailure { error ->
            if (gate.isCancelled) {
                // 取消：丢弃半截压缩包，回到未下载
                runCatching { zip.delete() }
                RioluLogger.w(TAG, "字体包下载已取消：${pack.label}")
                publish(pack, FontPackState.Missing)
            } else {
                RioluLogger.w(TAG, "字体包失败：${pack.label}，${error.message}")
                publish(pack, FontPackState.Failed(error.message ?: "下载失败，请换网络重试"))
            }
        }
        result
    }

    /** 暂停：保留已下载的部分，界面显示已暂停 */
    fun pause(pack: FontPack) {
        val gate = gates[pack.id] ?: return
        val current = _states.value[pack.id]
        if (current is FontPackState.Downloading) {
            gate.pause()
            publish(pack, FontPackState.Paused(current.bytes, current.total, current.source))
        }
    }

    /** 继续：从断点接着下 */
    fun resume(pack: FontPack) {
        val gate = gates[pack.id] ?: return
        resume(gate, pack)
    }

    private fun resume(gate: DownloadGate, pack: FontPack) {
        val paused = _states.value[pack.id] as? FontPackState.Paused
        publish(
            pack,
            FontPackState.Downloading(
                bytes = paused?.bytes ?: 0L,
                total = pack.sizeBytes,
                speedBps = 0L,
                source = paused?.source ?: "",
            ),
        )
        gate.resume()
    }

    /** 删除已下载的字体包，省出占用 */
    suspend fun remove(context: Context, pack: FontPack) = withContext(Dispatchers.IO) {
        dir(context.applicationContext, pack).deleteRecursively()
        publish(pack, FontPackState.Missing)
    }

    /** 下载资源包：分块并行、断线换线续传，进度直接推给界面 */
    private suspend fun download(
        pack: FontPack,
        target: File,
        gate: DownloadGate,
    ) {
        ChunkedDownload.fetch(
            rawUrl = pack.url,
            target = target,
            expectedSize = pack.sizeBytes,
            gate = gate,
            onProgress = { progress ->
                if (!gate.isPaused) {
                    publish(
                        pack,
                        FontPackState.Downloading(
                            bytes = progress.bytes,
                            total = progress.total,
                            speedBps = progress.speedBps,
                            source = progress.source,
                        ),
                    )
                }
            },
        )
    }


    private fun verify(zip: File, pack: FontPack) {
        if (zip.length() != pack.sizeBytes) {
            throw IOException("资源包体积不符，可能是线路返回了错误页面")
        }
        val digest = MessageDigest.getInstance("SHA-256")
        FileInputStream(zip).use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        val hex = digest.digest().joinToString("") { "%02x".format(it) }
        if (!hex.equals(pack.sha256, ignoreCase = true)) {
            zip.delete()
            throw IOException("资源包校验不通过，已丢弃并重新下载")
        }
    }

    private fun extract(zip: File, targetDir: File, pack: FontPack) {
        targetDir.mkdirs()
        ZipInputStream(BufferedInputStream(FileInputStream(zip))).use { zis ->
            while (true) {
                val entry = zis.nextEntry ?: break
                if (entry.isDirectory) continue
                // 只认清单里列出的文件名，压缩包里的路径一律丢掉，避免写到目录外
                val name = entry.name.substringAfterLast('/')
                val spec = pack.files.firstOrNull { it.fileName == name } ?: continue
                val out = File(targetDir, spec.fileName)
                FileOutputStream(out).use { sink -> zis.copyTo(sink) }
            }
        }
    }
}