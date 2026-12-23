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

    /** 사용자가 일반 앱보다 주로 쓰는 ReVanced 유튜브뮤직/유튜브 패키지 (v1.4.2) */
    const val REVANCED_YOUTUBE_MUSIC = "app.revanced.android.apps.youtube.music"
    const val REVANCED_YOUTUBE = "app.revanced.android.youtube"

    /** 일반 유튜브뮤직/유튜브 패키지 */
    const val STANDARD_YOUTUBE_MUSIC = "com.google.android.apps.youtube.music"
    const val STANDARD_YOUTUBE = "com.google.android.youtube"

    /**
     * 앱 목록 정렬 순위 (작을수록 위):
     * ReVanced 유튜브뮤직 → ReVanced 유튜브 → 그 밖의 app.revanced.* → 일반 앱
     */
    fun appPriority(packageName: String): Int = when (packageName) {
        REVANCED_YOUTUBE_MUSIC -> 0
        REVANCED_YOUTUBE -> 1
        else -> if (packageName.startsWith("app.revanced.")) 2 else 3
    }

    /**
     * ReVanced 앱이 일반 유튜브/유튜브뮤직보다 먼저 보이도록 정렬한다.
     * 같은 순위 안에서는 이름순(대소문자 무시), 같으면 패키지명순.
     */
    fun <T> sortForDisplay(items: List<T>, packageOf: (T) -> String, labelOf: (T) -> String): List<T> =
        items.sortedWith(
            compareBy(
                { appPriority(packageOf(it)) },
                { labelOf(it).lowercase() },
                { packageOf(it) }
            )
        )

    fun orderApps(apps: List<LaunchableApp>): List<LaunchableApp> =
        sortForDisplay(apps, { it.packageName }, { it.label })

    /**
     * ReVanced 버전이 설치돼 있으면 그것을, 아니면 일반 앱 패키지를 고른다.
     * (기본 프리셋 생성 등에서만 사용 — 이미 저장된 프리셋은 건드리지 않는다)
     */
    fun preferredPackage(installed: (String) -> Boolean, reVanced: String, standard: String): String =
        if (installed(reVanced)) reVanced else standard

    fun preferredPackage(context: Context, reVanced: String, standard: String): String =
        preferredPackage({ isInstalled(context, it) }, reVanced, standard)

    /** 런처로 실행 가능한 앱 목록 (자기 자신 제외, 패키지당 1개, ReVanced 우선 후 이름순) */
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
        return orderApps(apps)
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
