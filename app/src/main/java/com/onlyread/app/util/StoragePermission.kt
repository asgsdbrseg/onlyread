package com.onlyread.app.util

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Environment
import android.provider.Settings

/**
 * 0.6.0：存储权限兼容层（最低支持 Android 8.0 / API 26）。
 *
 * - API >= 30（Android 11+）：分区存储 + MANAGE_EXTERNAL_STORAGE 特殊权限，
 *   走 [isGranted] → Environment.isExternalStorageManager()，设置页用 ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION。
 * - API <= 29（Android 8~10）：无分区存储，走的仍是传统 READ/WRITE_EXTERNAL_STORAGE
 *   运行时危险权限（API 23+ 需动态申请），Environment.getExternalStorageDirectory() 绝对路径直读可用。
 *
 * 上层 [MainActivity.hasStoragePermission] 接口保持不变，只把判定委托给 [isGranted]。
 */
object StoragePermission {

    const val REQ_RUNTIME_STORAGE = 2048

    /** 上层统一判定入口：签名与语义不变，内部按 SDK 分流。 */
    fun isGranted(context: Context): Boolean = if (Build.VERSION.SDK_INT >= 30) {
        Environment.isExternalStorageManager()
    } else {
        context.checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) ==
            PackageManager.PERMISSION_GRANTED &&
            context.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) ==
            PackageManager.PERMISSION_GRANTED
    }

    /** 发起授权：特殊权限跳设置页，传统危险权限走运行时申请。 */
    fun request(activity: Activity) {
        if (Build.VERSION.SDK_INT >= 30) {
            runCatching {
                activity.startActivity(
                    android.content.Intent(
                        Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                        android.net.Uri.parse("package:${activity.packageName}")
                    )
                )
            }.onFailure {
                runCatching {
                    activity.startActivity(android.content.Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
                }
            }
        } else {
            activity.requestPermissions(
                arrayOf(
                    Manifest.permission.READ_EXTERNAL_STORAGE,
                    Manifest.permission.WRITE_EXTERNAL_STORAGE
                ),
                REQ_RUNTIME_STORAGE
            )
        }
    }
}
