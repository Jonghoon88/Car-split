package com.car.splitlauncher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v1.4.5 — 바탕화면 바로가기 + 360 카메라 분할 복귀 순수 로직 단위 테스트.
 * - 360 카메라(`com.byd.avc/`) 감지·최상단 패키지 추출
 * - 카메라 진입/종료 상태 머신(2샘플 연속·5초 쿨다운·최대 3회 재시도 간격)
 * - `am stack list` 분할 활성 판정
 * - 바로가기 intent/extras 빌더·data URI 파싱·BYD 런처 CANCEL_PIN_SHORTCUT 요청
 */
class V145FeaturesTest {

    // ---------------------------------------------------------------------
    // 360 카메라 정책 상수 / 명령
    // ---------------------------------------------------------------------

    @Test
    fun cameraRestorePolicyMatchesBydAutoSplitContract() {
        assertEquals("com.byd.avc", CameraRestorePolicy.CAMERA_PACKAGE)
        assertEquals(1500L, CameraRestorePolicy.POLL_INTERVAL_MS)
        assertEquals(2, CameraRestorePolicy.NON_CAMERA_SAMPLES)
        assertEquals(5000L, CameraRestorePolicy.COOLDOWN_MS)
        assertEquals(3, CameraRestorePolicy.MAX_RESTORE_ATTEMPTS)
        assertEquals(listOf(1600L, 2600L), CameraRestorePolicy.RETRY_DELAYS_MS.toList())
        assertEquals(
            listOf(800L, 1200L, 2500L, 5000L),
            CameraRestorePolicy.RATIO_VERIFY_DELAYS_MS.toList()
        )
        assertEquals(
            "dumpsys activity activities | grep -E 'mResumedActivity|topResumedActivity|ResumedActivity'",
            CameraRestorePolicy.TOP_ACTIVITY_DUMP_COMMAND
        )
        assertEquals("camera_restore", CameraRestorePolicy.CHANNEL_ID)
        assertEquals("360 카메라 분할 복귀", CameraRestorePolicy.CHANNEL_NAME)
        assertEquals(360, CameraRestorePolicy.NOTIFICATION_ID)
        assertEquals(2, CameraRestorePolicy.CHANNEL_IMPORTANCE)

        assertEquals(1600L, CameraRestorePolicy.retryDelayMs(1))
        assertEquals(2600L, CameraRestorePolicy.retryDelayMs(2))
    }

    @Test
    fun cameraPackageDetectionRequiresBydAvcComponentSlash() {
        val cameraDump = "mResumedActivity: ActivityRecord{9f2a1 u0 com.byd.avc/.avcActivity t51}"
        val cameraTop = "  topResumedActivity=ActivityRecord{4b1 u0 com.byd.avc/com.byd.avc.AvcMainActivity t9}"
        val mapDump = "mResumedActivity: ActivityRecord{cc1 u0 com.nhn.android.nmap/.MapActivity t41}"

        assertTrue(CameraRestorePolicy.isCameraTop(cameraDump))
        assertTrue(CameraRestorePolicy.isCameraTop(cameraTop))
        assertFalse(CameraRestorePolicy.isCameraTop(mapDump))
        // 비슷한 이름의 다른 패키지(com.byd.avc.extra/)는 카메라가 아니다
        assertFalse(CameraRestorePolicy.isCameraTop("mResumedActivity: ActivityRecord{x u0 com.byd.avc.extra/.X t1}"))
        assertFalse(CameraRestorePolicy.isCameraTop(""))
        assertFalse(CameraRestorePolicy.isCameraTop(null))

        assertEquals("com.byd.avc", CameraRestorePolicy.extractTopPackage(cameraDump))
        assertEquals("com.nhn.android.nmap", CameraRestorePolicy.extractTopPackage(mapDump))
        assertNull(CameraRestorePolicy.extractTopPackage(""))
        assertNull(CameraRestorePolicy.extractTopPackage(null))
    }

    // ---------------------------------------------------------------------
    // 복귀 상태 머신
    // ---------------------------------------------------------------------

    @Test
    fun cameraEnterThenExitAfterTwoNonCameraSamplesTriggersRestore() {
        val machine = CameraRestoreStateMachine()

        // 카메라가 한 번도 안 떴으면 비카메라 샘플은 무시
        assertFalse(machine.onSample(false, 0L))
        assertFalse(machine.cameraVisible)
        assertFalse(machine.splitWasActive)

        // 카메라 진입 → splitWasActive 기록
        assertFalse(machine.onSample(true, 1000L))
        assertTrue(machine.cameraVisible)
        assertTrue(machine.splitWasActive)
        assertEquals(0, machine.nonCameraSamples)

        // 비카메라 1샘플째는 아직 종료 아님
        assertFalse(machine.onSample(false, 2500L))
        assertTrue(machine.cameraVisible)
        assertEquals(1, machine.nonCameraSamples)

        // 비카메라 2샘플 연속 → 복귀 시작
        assertTrue(machine.onSample(false, 4000L))
        assertFalse(machine.cameraVisible)
        assertEquals(0, machine.nonCameraSamples)

        // 이미 복귀가 시작된 뒤 비카메라 샘플은 다시 트리거하지 않는다
        assertFalse(machine.onSample(false, 5500L))
    }

    @Test
    fun cameraExitWaitsForFiveSecondCooldownAfterRestore() {
        val machine = CameraRestoreStateMachine()
        assertFalse(machine.onSample(true, 0L))
        assertFalse(machine.onSample(false, 100L))
        assertTrue(machine.onSample(false, 1600L))

        // 복귀 성공 종료 → 5초 쿨다운
        machine.onRestoreFinished(true, 1700L)
        assertEquals(6700L, machine.cooldownUntil)
        assertTrue(machine.splitWasActive)

        // 카메라가 다시 떴다가 5초 쿨다운 안에 내려가면 바로 복귀하지 않는다
        assertFalse(machine.onSample(true, 2000L))
        assertFalse(machine.onSample(false, 3500L))
        assertFalse(machine.onSample(false, 5000L))
        assertTrue(machine.cameraVisible) // 쿨다운 중이라 아직 카메라 종료 처리 안 함
        assertFalse(machine.onSample(false, 6000L))

        // 쿨다운(6700ms)이 지난 뒤 샘플에서 복귀
        assertTrue(machine.onSample(false, 6700L))
        assertFalse(machine.cameraVisible)
    }

    @Test
    fun failedRestoreStopsUntilCameraReappears() {
        val machine = CameraRestoreStateMachine()
        assertFalse(machine.onSample(true, 0L))
        assertFalse(machine.onSample(false, 100L))
        assertTrue(machine.onSample(false, 1600L))

        machine.onRestoreFinished(false, 2000L)
        assertFalse(machine.splitWasActive)
        assertEquals(7000L, machine.cooldownUntil)

        // 카메라가 다시 최상단이 되면 splitWasActive 가 다시 기록된다
        assertFalse(machine.onSample(true, 8000L))
        assertTrue(machine.splitWasActive)
        assertFalse(machine.onSample(false, 9500L))
        assertTrue(machine.onSample(false, 11000L))
    }

    @Test
    fun cameraReopenedDuringRatioVerifyResetsSamplesAndKeepsSplitFlag() {
        val machine = CameraRestoreStateMachine()
        machine.onSample(true, 0L)
        machine.onSample(false, 100L)
        machine.onSample(false, 1600L)
        assertFalse(machine.cameraVisible)

        machine.onCameraReopened()
        assertTrue(machine.cameraVisible)
        assertTrue(machine.splitWasActive)
        assertEquals(0, machine.nonCameraSamples)

        machine.onRestoreFinished(true, 2000L)
        assertEquals(7000L, machine.cooldownUntil)
        assertTrue(machine.splitWasActive)
    }

    // ---------------------------------------------------------------------
    // am stack list 분할 활성 판정
    // ---------------------------------------------------------------------

    @Test
    fun splitActiveRequiresBothSplitStacksAndBothPackages() {
        val stackList = """
            Stack id=2 bounds=[0,0][720,1280] displayId=0 userId=0
              configuration={winConfig={ mWindowingMode=split-screen-primary mDisplayWindowingMode=fullscreen }}
              taskId=5: TaskRecord{aaa #5 A=com.nhn.android.nmap U=0 StackId=2 sz=1}
            Stack id=3 bounds=[724,0][1440,1280] displayId=0 userId=0
              configuration={winConfig={ mWindowingMode=split-screen-secondary mDisplayWindowingMode=split-screen }}
              taskId=6: ActivityRecord{bbb u0 app.revanced.android.apps.youtube.music/.MainActivity t6}
        """.trimIndent()
        assertTrue(
            CameraRestorePolicy.isSplitActive(
                stackList,
                "com.nhn.android.nmap",
                "app.revanced.android.apps.youtube.music"
            )
        )

        // 두 번째 패키지가 없으면 비활성
        assertFalse(CameraRestorePolicy.isSplitActive(stackList, "com.nhn.android.nmap", "com.google.android.youtube"))
        // 비슷한 이름의 패키지 오매칭 방지
        assertFalse(CameraRestorePolicy.isSplitActive(stackList, "com.nhn.android.nmap", "app.revanced.android.apps.youtube"))
        // split 모드가 하나라도 없으면 비활성
        assertFalse(
            CameraRestorePolicy.isSplitActive(
                stackList.replace("split-screen-secondary", "fullscreen"),
                "com.nhn.android.nmap",
                "app.revanced.android.apps.youtube.music"
            )
        )
        assertFalse(CameraRestorePolicy.isSplitActive(null, "a.b", "c.d"))
        assertFalse(CameraRestorePolicy.isSplitActive("", "a.b", "c.d"))
    }

    // ---------------------------------------------------------------------
    // 홈 화면 바로가기 요청 / data URI / BYD 런처 제거 브로드캐스트
    // ---------------------------------------------------------------------

    private fun samplePreset(name: String = "지도 + 음악") = Preset(
        id = "preset-sample-1",
        name = name,
        leftPackage = "com.nhn.android.nmap",
        rightPackage = "app.revanced.android.apps.youtube.music",
        ratio = 60,
        vertical = false
    )

    @Test
    fun shortcutRequestCarriesRunProfileActionExtraAndDataUri() {
        val request = ShortcutHelper.requestFor(samplePreset(), "지도 + 음악")
        assertEquals("preset-sample-1", request.shortcutId)
        assertEquals("지도 + 음악", request.label)
        assertEquals("com.car.splitlauncher.RUN_PROFILE", request.action)
        assertEquals("preset_id", request.extraKey)
        assertEquals("preset-sample-1", request.presetId)
        assertEquals("carsplit://preset/preset-sample-1", request.dataUri)
        assertEquals("preset_id", ShortcutHelper.EXTRA_PRESET_ID)

        // 라벨이 비면 프리셋 id 로 대체
        val blankLabel = ShortcutHelper.requestFor(samplePreset(name = ""), "   ")
        assertEquals("preset-sample-1", blankLabel.label)
    }

    @Test
    fun parsePresetIdSupportsExtraAndDataUri() {
        // extra 우선
        assertEquals(
            "preset-a",
            ShortcutHelper.parsePresetId("preset-a", "carsplit://preset/preset-b")
        )
        // extra 가 없으면 data URI
        assertEquals("preset-a", ShortcutHelper.parsePresetId(null, "carsplit://preset/preset-a"))
        assertEquals(
            "sample-naver-youtube-music",
            ShortcutHelper.parsePresetId("  ", "carsplit://preset/sample-naver-youtube-music?from=home")
        )
        // 앞뒤 공백 trimmed
        assertEquals("preset-x", ShortcutHelper.parsePresetId("  preset-x  ", null))
        // 인코딩된 id
        assertEquals("id with space", ShortcutHelper.parsePresetId(null, "carsplit://preset/id%20with%20space"))
        assertEquals("id with space", ShortcutHelper.parsePresetId(null, ShortcutHelper.dataUri("id with space")))
        // 지원하지 않는 data URI / 빈 값
        assertNull(ShortcutHelper.parsePresetId(null, "https://example.com/preset-a"))
        assertNull(ShortcutHelper.parsePresetId(null, "carsplit://preset/"))
        assertNull(ShortcutHelper.parsePresetId(null, null))
        assertNull(ShortcutHelper.parsePresetId("", ""))
    }

    @Test
    fun cancelRequestTargetsBydLauncherShortcutReceiverWithPackageNameExtra() {
        val cancel = ShortcutHelper.cancelRequestFor("preset-sample-1")
        assertEquals("android.intent.action.CANCEL_PIN_SHORTCUT", cancel.action)
        assertEquals("com.android.launcher3", cancel.receiverPackage)
        assertEquals("com.android.launcher3.ShortcutReceiver", cancel.receiverClass)
        assertEquals("com.android.launcher3/com.android.launcher3.ShortcutReceiver", cancel.component)
        assertEquals(mapOf("package_name" to "preset-sample-1"), cancel.extras)
        assertEquals("package_name", ShortcutHelper.EXTRA_PACKAGE_NAME)
    }

    @Test
    fun shortcutLabelFallsBackToAppNamesOrCarSplit() {
        assertEquals("지도 + 음악", ShortcutHelper.shortcutLabel(samplePreset("지도 + 음악"), "네이버지도", "유튜브뮤직"))
        assertEquals("네이버지도 + 유튜브뮤직", ShortcutHelper.shortcutLabel(samplePreset("   "), "네이버지도", "유튜브뮤직"))
        assertEquals("CarSplit", ShortcutHelper.shortcutLabel(samplePreset(""), " ", ""))
    }

    @Test
    fun isPinnedChecksShortcutIdInPinnedList() {
        assertTrue(ShortcutHelper.isPinned("preset-a", listOf("preset-a", "preset-b")))
        assertFalse(ShortcutHelper.isPinned("preset-c", listOf("preset-a", "preset-b")))
        assertFalse(ShortcutHelper.isPinned("preset-a", emptyList()))
    }
}
