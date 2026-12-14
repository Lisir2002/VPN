package com.riolu.vpn.ui

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.os.Build
import android.util.LruCache
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.graphics.drawable.toBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** 可选的应用项：包名用于分流名单，名称用于展示 */
data class AppEntry(
    val packageName: String,
    val label: String,
)

/**
 * 可代理的应用清单。
 *
 * 只按启动图标查，能覆盖用户日常点开的应用，也不要求「读取已安装应用列表」这类敏感权限；
 * 应用图标按需加载并缓存，装了几百个应用也不会在列表里卡顿。
 */
object AppCatalog {

    private val iconCache = LruCache<String, ImageBitmap>(64)

    suspend fun entries(context: Context): List<AppEntry> = withContext(Dispatchers.IO) {
        val pm = context.packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val resolved = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.queryIntentActivities(intent, PackageManager.ResolveInfoFlags.of(0L))
            } else {
                @Suppress("DEPRECATION")
                pm.queryIntentActivities(intent, 0)
            }
        }.getOrDefault(emptyList())

        resolved.asSequence()
            .mapNotNull { info ->
                val pkg = info.activityInfo?.packageName ?: return@mapNotNull null
                val label = runCatching { info.loadLabel(pm).toString() }.getOrDefault(pkg)
                pkg to label
            }
            .filter { it.first != context.packageName }
            .distinctBy { it.first }
            .map { AppEntry(it.first, it.second) }
            .sortedBy { it.label.lowercase() }
            .toList()
    }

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
