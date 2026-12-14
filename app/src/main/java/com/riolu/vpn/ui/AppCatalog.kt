package com.riolu.vpn.ui

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.os.Build
import android.util.LruCache
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.graphics.drawable.toBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** 可选的应用项：包名用于分流名单，名称用于展示，系统应用单独标记 */
data class AppEntry(
    val packageName: String,
    val label: String,
    val system: Boolean = false,
)

/**
 * 可代理的应用清单。
 *
 * 列出设备上全部已装应用，含没有启动图标的系统组件；
 * 读取全部应用依赖清单里声明的读取应用列表权限，它随安装生效、不需要单独授权，
 * 这里只在打开分应用代理时调用一次，不做其它用途。
 * 图标按需加载并缓存，装了几百个应用也不会在列表里卡顿。
 */
object AppCatalog {

    private val iconCache = LruCache<String, ImageBitmap>(64)

    suspend fun entries(context: Context): List<AppEntry> = withContext(Dispatchers.IO) {
        val pm = context.packageManager
        val installed = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getInstalledApplications(PackageManager.ApplicationInfoFlags.of(0L))
            } else {
                @Suppress("DEPRECATION")
                pm.getInstalledApplications(0)
            }
        }.getOrDefault(emptyList())

        installed.asSequence()
            .filter { it.packageName != context.packageName }
            .map { info ->
                val label = runCatching { info.loadLabel(pm)?.toString().orEmpty() }
                    .getOrDefault("")
                    .ifBlank { info.packageName }
                AppEntry(
                    packageName = info.packageName,
                    label = label,
                    system = info.isSystemApp(),
                )
            }
            .distinctBy { it.packageName }
            // 用户自己装的应用排在前面，系统组件沉底
            .sortedWith(compareBy<AppEntry> { it.system }.thenBy { it.label.lowercase() })
            .toList()
    }

    private fun ApplicationInfo.isSystemApp(): Boolean =
        (flags and (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)) != 0

    /** 应用图标：先用缓存，没有就在后台解码，失败留空由界面画占位 */
    suspend fun icon(context: Context, packageName: String): ImageBitmap? {
        iconCache.get(packageName)?.let { return it }
        return withContext(Dispatchers.IO) {
            val bitmap: Bitmap? = runCatching {
                context.packageManager.getApplicationIcon(packageName)
                    .toBitmap(width = ICON_SIZE, height = ICON_SIZE)
            }.getOrNull()
            val image = bitmap?.asImageBitmap()
            if (image != null) iconCache.put(packageName, image)
            image
        }
    }

    private const val ICON_SIZE = 96
}
