package com.riolu.vpn.ui

import android.content.Context
import android.content.Intent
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

/**
 * 应用类别。
 *
 * 外部是用户自己装的，内部是厂商预装且带桌面图标的，
 * 系统是没有桌面图标的系统组件。
 */
enum class AppCategory(val title: String) {
    External("外部程序"),
    Internal("内部程序"),
    System("系统程序"),
}

/** 可选的应用项：包名用于分流名单，名称用于展示 */
data class AppEntry(
    val packageName: String,
    val label: String,
    val category: AppCategory,
)

/**
 * 一次读取的结果。
 *
 * restricted 表示系统只给了很少的应用，多半是应用被放进了安全环境、
 * 工作资料，或者被系统的应用列表管控挡住，界面据此给出提示而不是干瘪的空列表。
 */
data class AppCatalogResult(
    val entries: List<AppEntry>,
    val restricted: Boolean,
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

    suspend fun load(context: Context): AppCatalogResult = withContext(Dispatchers.IO) {
        val pm = context.packageManager
        val launchers = launcherPackages(pm)
        val installed = installedApplications(pm)

        val entries = installed
            .asSequence()
            .filter { it.packageName != context.packageName }
            .map { info ->
                val label = runCatching { info.loadLabel(pm)?.toString().orEmpty() }
                    .getOrDefault("")
                    .ifBlank { info.packageName }
                val system = info.isSystemApp()
                val visible = info.packageName in launchers
                AppEntry(
                    packageName = info.packageName,
                    label = label,
                    category = when {
                        !system -> AppCategory.External
                        visible -> AppCategory.Internal
                        else -> AppCategory.System
                    },
                )
            }
            .distinctBy { it.packageName }
            .toList()

        // 一个应用都读不到，说明系统挡住了列表，界面要提示原因而不是显示空白
        AppCatalogResult(entries = entries, restricted = entries.isEmpty())
    }

    private fun installedApplications(pm: PackageManager): List<ApplicationInfo> = runCatching {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.getInstalledApplications(PackageManager.ApplicationInfoFlags.of(0L))
        } else {
            @Suppress("DEPRECATION")
            pm.getInstalledApplications(0)
        }
    }.getOrDefault(emptyList())

    /** 有桌面图标的应用：用来把预装应用和系统组件分开 */
    private fun launcherPackages(pm: PackageManager): Set<String> = runCatching {
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val resolved = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.queryIntentActivities(intent, PackageManager.ResolveInfoFlags.of(0L))
        } else {
            @Suppress("DEPRECATION")
            pm.queryIntentActivities(intent, 0)
        }
        resolved.mapNotNull { it.activityInfo?.packageName }.toSet()
    }.getOrDefault(emptySet())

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

    /**
     * 按包名查显示名，只查给定的这几个，不遍历整张表。
     *
     * 应用被卸载或读不到名字时退回包名，界面至少还能指出是哪个应用。
     */
    suspend fun labels(context: Context, packages: Collection<String>): Map<String, String> =
        withContext(Dispatchers.IO) {
            val pm = context.packageManager
            packages.associateWith { packageName ->
                runCatching {
                    pm.getApplicationInfo(packageName, 0).loadLabel(pm).toString()
                }.getOrNull()?.takeIf { it.isNotBlank() } ?: packageName
            }
        }

    private const val ICON_SIZE = 96
}