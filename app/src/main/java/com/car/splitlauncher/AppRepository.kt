package com.car.splitlauncher

import android.content.Context
import android.content.Intent
import android.content.pm.ResolveInfo
import android.graphics.drawable.Drawable

data class LaunchableApp(
    val label: String,
    val packageName: String,
    val icon: Drawable
)

/**
 * 설치된 런처 앱 조회 도우미.
 */
object AppRepository {

    /** 런처로 실행 가능한 앱 목록 (자기 자신 제외, 패키지당 1개, 이름순) */
    fun loadLaunchableApps(context: Context): List<LaunchableApp> {
        val pm = context.packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val resolved: List<ResolveInfo> = pm.queryIntentActivities(intent, 0)
        val selfPackage = context.packageName
        val byPackage = LinkedHashMap<String, ResolveInfo>()
        for (info in resolved) {
            val pkg = info.activityInfo?.packageName ?: continue
            if (pkg == selfPackage) continue
            if (!byPackage.containsKey(pkg)) byPackage[pkg] = info
        }
        val apps = byPackage.map { (pkg, info) ->
            val label = info.loadLabel(pm)?.toString()?.trim().orEmpty().ifEmpty { pkg }
            val icon = info.loadIcon(pm) ?: pm.defaultActivityIcon
            LaunchableApp(label = label, packageName = pkg, icon = icon)
        }
        return apps.sortedBy { it.label.lowercase() }
    }

    fun launchIntent(context: Context, packageName: String): Intent? =
        context.packageManager.getLaunchIntentForPackage(packageName)

    fun isInstalled(context: Context, packageName: String): Boolean {
        if (packageName.isBlank()) return false
        return try {
            context.packageManager.getLaunchIntentForPackage(packageName) != null
        } catch (_: Exception) {
            false
        }
    }

    /** 설치된 앱이면 표시 이름, 아니면 패키지명을 그대로 돌려준다. */
    fun appLabel(context: Context, packageName: String): String {
        return try {
            val pm = context.packageManager
            val appInfo = pm.getApplicationInfo(packageName, 0)
            pm.getApplicationLabel(appInfo).toString()
        } catch (_: Exception) {
            packageName
        }
    }

    fun appIcon(context: Context, packageName: String): Drawable? {
        return try {
            context.packageManager.getApplicationIcon(packageName)
        } catch (_: Exception) {
            null
        }
    }
}
