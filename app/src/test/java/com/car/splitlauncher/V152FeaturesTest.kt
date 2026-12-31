package com.car.splitlauncher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * v1.5.2 — 분할 실행 속도 최적화 + 타이밍 수치 설정 메뉴 제거 회귀 테스트.
 *
 * - 폴링 단축: 첫 40ms · 이후 80ms · 최대 18회(약 1.4초, 기존 250ms×12=3.0초)
 * - `realScreenSize()`가 유효하면 `wm size` 셸 왕복 생략 (0일 때만 폴백)
 * - 사용자가 맞추던 타이밍 수치를 최적 고정값으로 고정하고 예전 저장값은 무시
 * - 숫자 입력 타이밍 다이얼로그/사이드바 메뉴 제거, 필수 기능(업데이트 확인·오토스타트·
 *   ADB 연결/진단 복사·센트리 모드·배경화면·홈 화면 바로가기·사이드바·유튜브뮤직 자동재생) 유지
 */
class V152FeaturesTest {

    private fun repoRoot(): File {
        var dir: File? = File("").absoluteFile
        while (dir != null) {
            if (File(dir, "app/src/main/res/layout/activity_main.xml").isFile) return dir
            dir = dir.parentFile
        }
        throw AssertionError("Car-split 저장소 루트를 찾지 못했습니다: ${File("").absolutePath}")
    }

    private fun layout(name: String): String =
        File(repoRoot(), "app/src/main/res/layout/$name").readText(Charsets.UTF_8)

    private fun layoutNoComments(name: String): String =
        layout(name).replace(Regex("<!--.*?-->", RegexOption.DOT_MATCHES_ALL), "")

    private fun source(name: String): String =
        File(repoRoot(), "app/src/main/java/com/car/splitlauncher/$name").readText(Charsets.UTF_8)

    // ---------------------------------------------------------------------
    // 1. 분할 상태 폴링 단축
    // ---------------------------------------------------------------------

    @Test
    fun splitPollingIsShortenedAndBoundedUnder1500ms() {
        assertEquals(80L, SplitCommands.POLL_MS)
        assertEquals(40L, SplitCommands.FIRST_POLL_MS)
        assertEquals(18, SplitCommands.POLL_ATTEMPTS)

        // 첫 폴링은 40ms 뒤 즉시, 이후는 80ms 간격
        assertEquals(40L, SplitCommands.pollDelayMs(1))
        assertEquals(80L, SplitCommands.pollDelayMs(2))
        assertEquals(80L, SplitCommands.pollDelayMs(18))

        // 최악의 경우 40 + 80×17 = 1400ms (v1.5.1 250×12 = 3000ms 의 절반 이하)
        assertEquals(1400L, SplitCommands.maxPollWaitMs())
        assertTrue("max wait=${SplitCommands.maxPollWaitMs()}", SplitCommands.maxPollWaitMs() <= 1500L)
        assertTrue(SplitCommands.maxPollWaitMs() < 3000L)
        assertTrue(SplitCommands.POLL_MS < 250L)
        assertTrue(SplitCommands.POLL_ATTEMPTS > 12)
    }

    @Test
    fun adbConnectorUsesFastPollingInBothWaitLoops() {
        val connector = source("AdbConnector.kt")
        // hold-off 대기 없이 첫 확인을 40ms 후에 하고, 이후 80ms 간격
        assertTrue(connector.contains("sleepQuietly(SplitCommands.pollDelayMs(i))"))
        assertTrue(connector.contains("sleepQuietly(SplitCommands.pollDelayMs(ghostPolls))"))
        // v1.5.1 의 고정 250ms 대기를 더 이상 쓰지 않는다
        assertFalse(connector.contains("sleepQuietly(SplitCommands.POLL_MS)"))
    }

    // ---------------------------------------------------------------------
    // 2. `wm size` 셸 왕복 생략 (realScreenSize 우선)
    // ---------------------------------------------------------------------

    @Test
    fun wmSizeQueryIsSkippedWhenRealScreenSizeIsValid() {
        assertEquals("wm size", SplitCommands.WM_SIZE_COMMAND)
        // 유효한 realScreenSize → wm size 조회 불필요
        assertFalse(SplitCommands.shouldQueryWmSize(1920, 1080))
        assertFalse(SplitCommands.shouldQueryWmSize(1, 1))
        // 0 이하 → 폴백 조회
        assertTrue(SplitCommands.shouldQueryWmSize(0, 0))
        assertTrue(SplitCommands.shouldQueryWmSize(0, 1080))
        assertTrue(SplitCommands.shouldQueryWmSize(1920, 0))
        assertTrue(SplitCommands.shouldQueryWmSize(-1, 1080))

        // real 이 있으면 wm 출력과 상관없이 real 을 쓴다
        assertEquals(
            SplitCommands.ScreenSize(1920, 1080),
            SplitCommands.resolveScreenSize(1920, 1080, null)
        )
        assertEquals(
            SplitCommands.ScreenSize(1920, 1080),
            SplitCommands.resolveScreenSize(1920, 1080, "Physical size: 1280x720")
        )
        // real 이 0 일 때만 wm size 출력으로 폴백
        assertEquals(
            SplitCommands.ScreenSize(1920, 1080),
            SplitCommands.resolveScreenSize(0, 0, "Physical size: 1920x1080")
        )
        assertEquals(
            SplitCommands.ScreenSize(1920, 1000),
            SplitCommands.resolveScreenSize(0, 1080, "Physical size: 1920x1080\nOverride size: 1920x1000")
        )
        assertNull(SplitCommands.resolveScreenSize(0, 0, null))
        assertNull(SplitCommands.resolveScreenSize(0, 0, "Unknown command"))
    }

    @Test
    fun adbConnectorSkipsWmSizeShellRoundTripAndDuplicateDumpsys() {
        val connector = source("AdbConnector.kt")
        // realScreenSize 가 유효할 때만 wm size 를 생략하는 조건부 호출
        assertTrue(connector.contains("if (SplitCommands.shouldQueryWmSize(real.x, real.y))"))
        assertTrue(connector.contains("shellText(SplitCommands.WM_SIZE_COMMAND)"))
        assertTrue(connector.contains("SplitCommands.resolveScreenSize(real.x, real.y, wmOut)"))
        // v1.5.1 처럼 매 실행마다 무조건 shellText("wm size") 를 먼저 부르지 않는다
        assertFalse(connector.contains("val wmOut = shellText(\"wm size\")"))

        // 고스트 경로: 이미 읽은 initial.taskId 를 재사용 (dumpsys 재조회 생략)
        assertFalse(connector.contains("val before = findTask(leftComponent)"))
        assertFalse(connector.contains("primary-before-move"))
        assertTrue(connector.contains("SplitCommands.moveTaskToStack(initial.taskId, ghostStackId)"))

        // secondary 폴백: task 가 없으면 stackModeDumpCommand 조회를 건너뛴다
        assertTrue(connector.contains("val stackId = if (state.taskId >= 0) {"))

        // 안전하게 줄일 수 있는 인증 재시도 대기: 1s → 0.5s
        assertTrue(connector.contains("private const val RETRY_DELAY_MS = 500L"))

        // 안정 경로(고스트 트릭·move-task·재시도·resize-docked-stack)는 그대로 유지
        listOf(
            "SplitCommands.launchGhost()",
            "SplitCommands.moveTaskToStack(",
            "SplitCommands.resizeDockedStack(",
            "primary-cold-retry",
            "secondary-retry",
            "ratio swipe fallback"
        ).forEach { assertTrue("안정 경로가 사라짐: $it", connector.contains(it)) }
    }

    // ---------------------------------------------------------------------
    // 3. 타이밍 고정값 (예전 저장값 무시 · 마이그레이션 덮어쓰기)
    // ---------------------------------------------------------------------

    @Test
    fun timingDefaultsAreFixedFastValues() {
        val d = TimingSettings.defaults()
        assertEquals(TimingSettings.DEFAULT_DELAY_SPLIT_MS, d.delaySplitMs)
        assertEquals(TimingSettings.DEFAULT_DELAY_SECOND_APP_MS, d.delaySecondAppMs)
        assertEquals(TimingSettings.DEFAULT_DELAY_DRAG_MS, d.delayDragMs)
        assertEquals(TimingSettings.DEFAULT_DRAG_DURATION_MS, d.dragDurationMs)
        assertTrue(d.autoDragRatio)

        assertEquals(300, d.delaySplitMs)
        assertEquals(350, d.delaySecondAppMs)
        assertEquals(250, d.delayDragMs)
        assertEquals(180, d.dragDurationMs)

        // v1.5.1 기본값(900 / 1000 / 900 / 350)보다 빠르고, 유효 범위 안
        assertTrue(d.delaySplitMs in 100..900)
        assertTrue(d.delaySecondAppMs in 150..1000)
        assertTrue(d.delayDragMs in 100..900)
        assertTrue(d.dragDurationMs in TimingSettings.MIN_DRAG_DURATION..350)
        assertTrue(d.delaySplitMs < 900)
        assertTrue(d.delaySecondAppMs < 1000)
        assertTrue(d.delayDragMs < 900)
        assertTrue(d.dragDurationMs < 350)
        assertEquals(d, TimingSettings())
    }

    @Test
    fun legacySlowStoredTimingIsIgnoredAndOverwritten() {
        val slow = TimingSettings(
            delaySplitMs = 6000,
            delaySecondAppMs = 5000,
            delayDragMs = 4000,
            dragDurationMs = 2000,
            autoDragRatio = false
        )
        assertEquals(TimingSettings.defaults(), TimingSettings.resolvedFrom(slow))
        assertEquals(TimingSettings.defaults(), TimingSettings.resolvedFrom(null))
        assertEquals(TimingSettings.defaults(), TimingSettings.resolvedFrom(TimingSettings.defaults()))

        val store = source("PresetStore.kt")
        // 저장된 값은 resolvedFrom 을 거쳐 무시되고, 예전 키는 고정값으로 덮어쓴다
        assertTrue(store.contains("val fixed = TimingSettings.resolvedFrom(stored)"))
        assertTrue(store.contains("if (stored != fixed)"))
        assertTrue(store.contains("putInt(KEY_DELAY_SPLIT, fixed.delaySplitMs)"))
        assertTrue(store.contains("putBoolean(KEY_AUTO_DRAG_RATIO, fixed.autoDragRatio)"))
        // 사용자 저장 API(saveTiming)는 제거됐다
        assertFalse(store.contains("fun saveTiming"))
    }

    @Test
    fun cameraRestoreAndAutoRatioStayOnWithoutSwitch() {
        // 360 카메라 후 분할 자동 복귀 · 비율 자동 드래그는 항상 ON 고정
        assertTrue(CameraRestorePolicy.ALWAYS_ON)
        assertTrue(TimingSettings.defaults().autoDragRatio)
        val store = source("PresetStore.kt")
        assertTrue(store.contains("CameraRestorePolicy.ALWAYS_ON"))
        assertFalse("예전 카메라 복귀 저장값을 읽지 않는다", store.contains("KEY_CAMERA_RESTORE_ENABLED"))
        assertFalse(store.contains("fun setCameraRestoreEnabled"))
        // 복귀 엔진 뒤 불필요하게 길던 900ms 여유를 단축
        val camera = source("CameraRestoreService.kt")
        assertTrue(camera.contains("sleepIfEnabled(250L)"))
        assertFalse(camera.contains("sleepIfEnabled(900L)"))
    }

    // ---------------------------------------------------------------------
    // 4. 타이밍 수치 설정 메뉴 제거 · UI 계약
    // ---------------------------------------------------------------------

    @Test
    fun timingNumericSettingsMenuIsRemoved() {
        // 숫자 입력 다이얼로그 파일 제거
        assertFalse(
            "dialog_timing.xml 은 v1.5.2 에서 제거됨",
            File(repoRoot(), "app/src/main/res/layout/dialog_timing.xml").exists()
        )

        val main = layoutNoComments("activity_main.xml")
        listOf("navTiming", "navTimingGlyph", "navTimingLabel").forEach {
            assertFalse("타이밍 메뉴가 남아 있음: $it", main.contains("@+id/$it"))
        }
        assertFalse("타이밍 설정 문구가 남아 있음", main.contains("타이밍 설정"))
        assertTrue(main.contains("@+id/navSettings"))
        assertTrue(main.contains("android:text=\"v1.5.3\""))

        val activity = source("MainActivity.kt")
        listOf(
            "showTimingDialog", "dialog_timing", "R.id.navTiming", "etDelaySplit", "etDelaySecond",
            "etDelayDrag", "etDragDuration", "R.id.swAutoDrag", "R.id.swCameraRestore",
            "MaterialSwitch", "PresetStore.saveTiming", "setCameraRestoreEnabled"
        ).forEach { assertFalse("타이밍 수치 UI 잔여물: $it", activity.contains(it)) }

        // 사이드바 메뉴에서 TIMING 제거, 시스템에는 SETTINGS 하나
        val policy = source("SidebarPolicy.kt")
        assertFalse(policy.contains("TIMING"))
        assertEquals(listOf(SidebarPolicy.Menu.SETTINGS), SidebarPolicy.systemItems())
        assertEquals(
            listOf(
                SidebarPolicy.Menu.PRESETS,
                SidebarPolicy.Menu.SENTRY,
                SidebarPolicy.Menu.WALLPAPER,
                SidebarPolicy.Menu.SETTINGS
            ),
            SidebarPolicy.Menu.values().toList()
        )
    }

    // ---------------------------------------------------------------------
    // 5. 유지해야 할 필수 기능 (절대 사라지면 안 됨)
    // ---------------------------------------------------------------------

    @Test
    fun essentialSettingsFeaturesRemainAccessible() {
        val settings = layout("dialog_settings.xml")
        listOf(
            "tvCurrentVersion", "etGithubToken", "btnCheckUpdate", "tvUpdateStatus",
            "progressUpdate", "btnDownloadInstall",
            "tvAutoStartBadge", "tvAutoStartStatus", "tvAutoStartTip",
            "btnOpenBydAutostart", "btnRetryAutostart", "tvDiagLog", "tvVersionFooter"
        ).forEach { assertTrue("설정 화면에 필수 요소 없음: $it", settings.contains("@+id/$it")) }
        listOf("업데이트 확인", "오토스타트 설정 열기", "오토스타트 자동 해제 재시도", "앱 업데이트").forEach {
            assertTrue("설정 화면에 필수 문구 없음: $it", settings.contains(it))
        }
        // 설정 화면에는 타이밍 숫자 입력칸이 없다
        listOf("etDelaySplit", "etDelaySecond", "etDelayDrag", "etDragDuration", "swAutoDrag").forEach {
            assertFalse("설정에 타이밍 입력칸이 남아 있음: $it", settings.contains("@+id/$it"))
        }

        val activity = source("MainActivity.kt")
        listOf(
            // 업데이트 확인 (GitHub Releases OTA)
            "R.id.btnCheckUpdate", "R.id.btnDownloadInstall", "AppUpdater.fetchLatestRelease",
            // 오토스타트
            "R.id.btnOpenBydAutostart", "R.id.btnRetryAutostart", "AutoStartManager.attemptWithConnector",
            // ADB 연결 및 인증 · 진단 복사
            "startAdbConnect()", "sidebarAdbPill.setOnClickListener { startAdbConnect() }",
            "copyDiagnosticLog()", "R.id.tvDiagLog",
            // 센트리 모드 · 배경화면 · 조합 편집(홈 화면 바로가기 포함)
            "SentryActivity::class.java", "WallpaperActivity::class.java", "PresetEditorActivity::class.java",
            "pinShortcut(preset", "ShortcutHelper.requestPinShortcut",
            // 사이드바 · 미디어 자동재생
            "showSettingsDialog()", "R.id.navSettings", "R.id.navSentry", "R.id.navWallpaper",
            "scheduleMediaAutoPlay(", "MediaConfigPolicy.shouldAutoPlay(",
            "CameraRestoreService.armIfEnabled("
        ).forEach { assertTrue("필수 기능 배선이 사라짐: $it", activity.contains(it)) }

        val main = layoutNoComments("activity_main.xml")
        listOf(
            "sidebarRoot", "navPresets", "navSentry", "navWallpaper", "navSettings",
            "sidebarAdbPill", "btnSidebarToggle", "presetGrid"
        ).forEach { assertTrue("사이드바 요소가 사라짐: $it", main.contains("@+id/$it")) }
        assertTrue(main.contains("센트리 모드"))
        assertTrue(main.contains("배경화면"))
        assertTrue(main.contains("분할 조합"))
    }

    @Test
    fun buildVersionAndFooterAre152() {
        val gradle = File(repoRoot(), "app/build.gradle").readText(Charsets.UTF_8)
        assertTrue(gradle.contains("versionCode 18"))
        assertTrue(gradle.contains("versionName \"1.5.3\""))
        assertTrue(layout("dialog_settings.xml").contains("CarSplit v1.5.3 (build 18)"))
    }
}
