package com.car.splitlauncher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AppPriorityTest {

    data class Stub(val label: String, val pkg: String)

    @Test
    fun revancedAppsComeBeforeStandardYoutubeApps() {
        val apps = listOf(
            Stub("YouTube", AppRepository.STANDARD_YOUTUBE),
            Stub("YT Music", AppRepository.STANDARD_YOUTUBE_MUSIC),
            Stub("카카오내비", "com.kakao.navi"),
            Stub("YouTube ReVanced", AppRepository.REVANCED_YOUTUBE),
            Stub("YT Music ReVanced", AppRepository.REVANCED_YOUTUBE_MUSIC)
        )
        val ordered = AppRepository.sortForDisplay(apps, { it.pkg }, { it.label })

        assertEquals(AppRepository.REVANCED_YOUTUBE_MUSIC, ordered[0].pkg)
        assertEquals(AppRepository.REVANCED_YOUTUBE, ordered[1].pkg)
        // 그 다음은 일반 앱들(이름순): YouTube, YT Music, 카카오내비
        assertEquals(AppRepository.STANDARD_YOUTUBE, ordered[2].pkg)
        assertEquals(AppRepository.STANDARD_YOUTUBE_MUSIC, ordered[3].pkg)
        assertEquals("com.kakao.navi", ordered[4].pkg)
    }

    @Test
    fun priorityRanksAreStable() {
        assertTrue(
            AppRepository.appPriority(AppRepository.REVANCED_YOUTUBE_MUSIC) <
                AppRepository.appPriority(AppRepository.REVANCED_YOUTUBE)
        )
        assertTrue(
            AppRepository.appPriority(AppRepository.REVANCED_YOUTUBE) <
                AppRepository.appPriority(AppRepository.STANDARD_YOUTUBE_MUSIC)
        )
        assertEquals(3, AppRepository.appPriority("com.nhn.android.nmap"))
        assertEquals(2, AppRepository.appPriority("app.revanced.other"))
    }

    @Test
    fun preferredPackageUsesRevancedOnlyWhenInstalled() {
        val installed = setOf(AppRepository.REVANCED_YOUTUBE_MUSIC, AppRepository.STANDARD_YOUTUBE_MUSIC)
        assertEquals(
            AppRepository.REVANCED_YOUTUBE_MUSIC,
            AppRepository.preferredPackage(
                { it in installed },
                AppRepository.REVANCED_YOUTUBE_MUSIC,
                AppRepository.STANDARD_YOUTUBE_MUSIC
            )
        )
        assertEquals(
            AppRepository.STANDARD_YOUTUBE_MUSIC,
            AppRepository.preferredPackage(
                { it == AppRepository.STANDARD_YOUTUBE_MUSIC },
                AppRepository.REVANCED_YOUTUBE_MUSIC,
                AppRepository.STANDARD_YOUTUBE_MUSIC
            )
        )
    }
}
