package com.riolu.vpn.system

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
import androidx.core.content.ContextCompat

/** 应用会用到的权限，按用途给用户解释 */
enum class PermissionKind(
    val title: String,
    val description: String,
    val actionText: String,
) {
    AllFiles(
        title = "允许写入手机存储",
        description = "开启后，运行日志和崩溃记录会保存到手机存储的 RioluVPN/logs 文件夹，方便你随时导出查看。" +
            "不开启也能正常使用，日志会改存在应用自己的目录里。",
        actionText = "去开启",
    ),
    Notification(
        title = "允许发送通知",
        description = "开启后可以在通知栏看到隧道连接状态，随时知道当前是否已连接。",
        actionText = "去开启",
    ),
}

/**
 * 权限检查与跳转。
 *
 * 权限默认都是关闭的，需要用到时由界面弹窗说明用途，
 * 用户确认后跳到系统设置里开启。
 */
object AppPermissions {

    /** 当前最需要申请的一项，没有缺失时返回 null */
    fun missing(context: Context): PermissionKind? = when {
        needsAllFilesAccess() -> PermissionKind.AllFiles
        needsNotification(context) -> PermissionKind.Notification
        else -> null
    }

    /** 写公共目录需要「所有文件访问」，Android 11 起由系统设置单独授权 */
    fun needsAllFilesAccess(): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && !Environment.isExternalStorageManager()

    fun needsNotification(context: Context): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS,
            ) != PackageManager.PERMISSION_GRANTED

    /**
     * 对应权限的系统设置页。
     * 通知设置页用 extra 传包名，其余用 package 数据；拿不到就退到应用详情页。
     */
    fun settingsIntent(context: Context, kind: PermissionKind): Intent {
        val primary = when (kind) {
            PermissionKind.AllFiles -> Intent(
                Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                Uri.parse("package:${context.packageName}"),
            )
            PermissionKind.Notification -> Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
        }
        if (primary.resolveActivity(context.packageManager) != null) return primary
        return Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.fromParts("package", context.packageName, null),
        )
    }
}
