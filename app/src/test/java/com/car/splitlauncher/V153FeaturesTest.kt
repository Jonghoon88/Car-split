package com.car.splitlauncher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * v1.5.3 — 분할 자동진입 누락(왼쪽 앱이 빠지고 BYD 기본 분할 선택창이 뜨는 버그) 수정 회귀 테스트.
 *
 * - v1.5.2 빠른 폴링(40ms → 80ms)은 유지하면서 콜드 스타트 대기 상한(약 4.0초)과
 *   첫 앱 도킹 확인 상한(약 2.4초)을 넉넉하게 보강
 * - 두 앱 투입 뒤 `dumpsys activity activities` 로 양쪽 도킹 스택(primary/secondary)을 검증
 * - 왼쪽 자리에 BYD 분할 선택창(앱 선택/런처 화면)이 남아 있으면 왼쪽 앱이 빠진 것으로 판정
 * - 빠진 쪽만 최대 2회 move-task / am start 로 재투입
 * - `dumpsys window` 표시 창 파싱은 보조 진단용
 */
class V153FeaturesTest {

    private fun repoRoot(): File {
        var dir: File? = File("").absoluteFile
        while (dir != null) {
            if (File(dir, "app/src/main/res/layout/activity_main.xml").isFile) return dir
            dir = dir.parentFile
        }
        throw AssertionError("Car-split 저장소 루트를 찾지 못했습니다: ${File("").absolutePath}")
    }

    private fun source(name: String): String =
        File(repoRoot(), "app/src/main/java/com/car/splitlauncher/$name").readText(Charsets.UTF_8)

    private fun testSource(name: String): String =
        File(repoRoot(), "app/src/test/java/com/car/splitlauncher/$name").readText(Charsets.UTF_8)

    private fun layout(name: String): String =
        File(repoRoot(), "app/src/main/res/layout/$name").readText(Charsets.UTF_8)

    // ---------------------------------------------------------------------
    // 1. 대기 상한 보강 (빠른 폴링은 유지)
    // ---------------------------------------------------------------------

    @Test
    fun coldStartAndDockConfirmWaitBoundsAreGenerousWhilePollingStaysFast() {
        // v1.5.2 빠른 폴링은 그대로
        assertEquals(40L, SplitCommands.FIRST_POLL_MS)
        assertEquals(80L, SplitCommands.POLL_MS)
        assertEquals(18, SplitCommands.POLL_ATTEMPTS)
        assertEquals(1400L, SplitCommands.maxPollWaitMs())
        assertEquals(40L, SplitCommands.pollDelayMs(1))
        assertEquals(80L, SplitCommands.pollDelayMs(2))

        // v1.5.3 — 콜드 스타트 첫 진입 대기 상한 약 4.0초 (v1.5.2 1.4초의 2.8배 이상)
        assertEquals(50, SplitCommands.COLD_POLL_ATTEMPTS)
        assertEquals(3960L, SplitCommands.maxColdWaitMs())
        assertTrue(SplitCommands.maxColdWaitMs() >= 3000L)
        assertTrue(SplitCommands.maxColdWaitMs() < 6000L)
        assertEquals(3960L, SplitCommands.waitUpperBoundMs(SplitCommands.COLD_POLL_ATTEMPTS))

        // 도킹 확인 상한 약 2.4초 (1.4초보다 길고 4초보다 짧다)
        assertEquals(30, SplitCommands.DOCK_CONFIRM_ATTEMPTS)
        assertEquals(2360L, SplitCommands.maxDockConfirmWaitMs())
        assertTrue(SplitCommands.maxDockConfirmWaitMs() > SplitCommands.maxPollWaitMs())
        assertTrue(SplitCommands.maxDockConfirmWaitMs() < SplitCommands.maxColdWaitMs())

        // 빠진 쪽 재투입 최대 2회
        assertEquals(2, SplitCommands.MAX_REINJECT_RETRIES)

        // 대기 상한 계산은 첫 시도 40ms · 이후 80ms 간격 그대로다
        assertEquals(40L, SplitCommands.waitUpperBoundMs(1))
        assertEquals(120L, SplitCommands.waitUpperBoundMs(2))
    }

    // ---------------------------------------------------------------------
    // 2. 도킹 스택 검증 dumpsys 명령
    // ---------------------------------------------------------------------

    @Test
    fun splitStacksDumpCommandReadsBothSplitStacks() {
        val cmd = SplitCommands.splitStacksDumpCommand()
        assertTrue(cmd.startsWith("dumpsys activity activities | grep -E '"))
        listOf("Stack #", "ActivityStack", "mWindowingMode=", "TaskRecord\\{", "Task\\{", "Hist #", "ActivityRecord\\{").forEach {
            assertTrue("검증 덤프 패턴 누락: $it", cmd.contains(it))
        }
        assertTrue(SplitCommands.WINDOW_VISIBILITY_DUMP_COMMAND.startsWith("dumpsys window windows | grep -E '"))
        assertTrue(SplitCommands.WINDOW_VISIBILITY_DUMP_COMMAND.contains("mHasSurface"))
        assertTrue(SplitCommands.WINDOW_VISIBILITY_DUMP_COMMAND.contains("mViewVisibility"))
    }

    // ---------------------------------------------------------------------
    // 3. BYD 분할 선택창 감지 · 왼쪽/오른쪽 도킹 판정
    // ---------------------------------------------------------------------

    /** 2026-12-31 실차 스크린샷 재현: 왼쪽은 BYD 분할 선택창, 오른쪽은 YT Music 이 도킹된 덤프 */
    private val chooserInPrimaryDump = """
        ACTIVITY MANAGER ACTIVITIES (dumpsys activity activities)
        Display #0 (activities from top to bottom):
          Stack #7: type=standard mode=split-screen-primary
          mWindowingMode=split-screen-primary mDisplayWindowingMode=fullscreen
            * TaskRecord{aaa #43 A=com.byd.apppicker U=0 StackId=7 sz=1}
              * Hist #0: ActivityRecord{bbb u0 com.byd.apppicker/.SplitScreenActivity t43}
          Stack #8: type=standard mode=split-screen-secondary
          mWindowingMode=split-screen-secondary mDisplayWindowingMode=fullscreen
            * TaskRecord{ddd #52 A=app.revanced.android.apps.youtube.music U=0 StackId=8 sz=1}
              * Hist #0: ActivityRecord{eee u0 app.revanced.android.apps.youtube.music/.MainActivity t52}
          Stack #1: type=standard mode=fullscreen
            * TaskRecord{fff #12 A=com.skt.tmap.ku U=0 StackId=1 sz=1}
              * Hist #0: ActivityRecord{ggg u0 com.skt.tmap.ku/.TMapMainActivity t12}
    """.trimIndent()

    @Test
    fun bydSplitChooserInPrimaryMarksLeftMissingAndRightDocked() {
        val stacks = SplitCommands.parseSplitStacks(chooserInPrimaryDump)
        assertTrue(stacks.primaryChooser)
        assertTrue(stacks.primaryChooserOnTop)
        assertTrue(stacks.primary.contains("com.byd.apppicker"))
        assertFalse("선택창이 왼쪽 자리를 차지하면 왼쪽 앱은 빠진 것", stacks.primary.contains("com.skt.tmap.ku"))
        assertEquals("com.byd.apppicker", stacks.primaryTop)
        assertTrue(stacks.secondary.contains("app.revanced.android.apps.youtube.music"))

        assertFalse(SplitCommands.leftPaneDocked(stacks, "com.skt.tmap.ku"))
        assertTrue(SplitCommands.leftPaneNeedsReinject(stacks, "com.skt.tmap.ku"))
        assertTrue(SplitCommands.rightPaneDocked(stacks, "app.revanced.android.apps.youtube.music"))
        assertFalse(SplitCommands.rightPaneNeedsReinject(stacks, "app.revanced.android.apps.youtube.music"))
        assertFalse(SplitCommands.splitPanesOk(stacks, "com.skt.tmap.ku", "app.revanced.android.apps.youtube.music"))
    }

    @Test
    fun chooserBelowLeftAppDoesNotCountAsMissing() {
        // 왼쪽 앱이 primary 스택 맨 위(task), 그 아래에 선택창 기록이 남아 있는 경우
        val dump = """
            Stack #7: type=standard mode=split-screen-primary
              * TaskRecord{aaa #41 A=com.skt.tmap.ku U=0 StackId=7 sz=1}
                * Hist #0: ActivityRecord{bbb u0 com.skt.tmap.ku/.TMapMainActivity t41}
              * TaskRecord{ccc #43 A=com.byd.apppicker U=0 StackId=7 sz=1}
                * Hist #0: ActivityRecord{ddd u0 com.byd.launcher/.SplitScreenActivity t43}
            Stack #8: type=standard mode=split-screen-secondary
              * TaskRecord{eee #52 A=app.revanced.android.apps.youtube.music U=0 StackId=8 sz=1}
        """.trimIndent()
        val stacks = SplitCommands.parseSplitStacks(dump)
        assertTrue(stacks.primaryChooser)
        assertFalse("맨 위가 왼쪽 앱이면 선택창은 가려진 상태", stacks.primaryChooserOnTop)
        assertTrue(SplitCommands.leftPaneDocked(stacks, "com.skt.tmap.ku"))
        assertFalse(SplitCommands.leftPaneNeedsReinject(stacks, "com.skt.tmap.ku"))
        assertTrue(SplitCommands.splitPanesOk(stacks, "com.skt.tmap.ku", "app.revanced.android.apps.youtube.music"))
    }

    @Test
    fun launcherAppAsLeftIsStillDockedWhenItIsOnTop() {
        // 왼쪽 앱 자체가 런처 패키지인 경우 — 맨 위 패키지가 왼쪽 앱이면 도킹된 것으로 본다
        val dump = """
            Stack #7: type=standard mode=split-screen-primary
              * TaskRecord{aaa #41 A=com.android.launcher3 U=0 StackId=7 sz=1}
                * Hist #0: ActivityRecord{bbb u0 com.android.launcher3/.Launcher t41}
            Stack #8: type=standard mode=split-screen-secondary
              * TaskRecord{ccc #52 A=app.revanced.android.apps.youtube.music U=0 StackId=8 sz=1}
        """.trimIndent()
        val stacks = SplitCommands.parseSplitStacks(dump)
        assertTrue(stacks.primaryChooserOnTop)
        assertEquals("com.android.launcher3", stacks.primaryTop)
        assertTrue(SplitCommands.leftPaneDocked(stacks, "com.android.launcher3"))
        assertFalse(SplitCommands.leftPaneDocked(stacks, "com.skt.tmap.ku"))
    }

    @Test
    fun ghostActivityIsNotTreatedAsChooser() {
        val dump = """
            Stack #7: type=standard mode=split-screen-primary
              * TaskRecord{aaa #88 A=com.car.splitlauncher U=0 StackId=7 sz=1}
                * Hist #0: ActivityRecord{bbb u0 com.car.splitlauncher/.SplitGhostActivity t88}
              * TaskRecord{ccc #41 A=com.skt.tmap.ku U=0 StackId=7 sz=1}
                * Hist #0: ActivityRecord{ddd u0 com.skt.tmap.ku/.TMapMainActivity t41}
            Stack #8: type=standard mode=split-screen-secondary
              * TaskRecord{eee #52 A=app.revanced.android.apps.youtube.music U=0 StackId=8 sz=1}
        """.trimIndent()
        val stacks = SplitCommands.parseSplitStacks(dump)
        assertFalse("우리 투명 고스트는 선택창이 아니다", stacks.primaryChooser)
        assertFalse(stacks.primaryChooserOnTop)
        assertTrue(SplitCommands.leftPaneDocked(stacks, "com.skt.tmap.ku"))
        assertFalse(SplitCommands.isSplitChooserRecord("  * TaskRecord{bbb #88 A=com.car.splitlauncher U=0 StackId=9 sz=1}"))
        assertFalse(SplitCommands.isSplitChooserRecord("  * Hist #0: ActivityRecord{ccc u0 com.car.splitlauncher/.SplitGhostActivity t88}"))
        // Stack 헤더의 mode=split-screen-primary 는 기록 줄이 아니므로 선택창으로 보지 않는다
        assertFalse(SplitCommands.isSplitChooserRecord("  Stack #7: type=standard mode=split-screen-primary"))
    }

    @Test
    fun chooserRecordPatternsAreRecognised() {
        listOf(
            "  * TaskRecord{aaa #43 A=com.byd.apppicker U=0 StackId=7 sz=1}",
            "  * Hist #0: ActivityRecord{bbb u0 com.byd.launcher/.SplitScreenActivity t43}",
            "  * TaskRecord{ccc #44 A=com.android.launcher3 U=0 StackId=7 sz=1}",
            "  * Hist #1: ActivityRecord{ddd u0 com.byd.split/.DividerActivity t44}",
            "  * Hist #2: ActivityRecord{eee u0 com.byd.sys/.AppChooserActivity t45}"
        ).forEach { assertTrue("선택창으로 감지돼야 함: $it", SplitCommands.isSplitChooserRecord(it)) }

        listOf(
            "  * TaskRecord{bbb #41 A=com.skt.tmap.ku U=0 StackId=7 sz=1}",
            "  * Hist #0: ActivityRecord{ddd u0 com.skt.tmap.ku/.TMapMainActivity t41}",
            "  * TaskRecord{eee #52 A=app.revanced.android.apps.youtube.music U=0 StackId=8 sz=1}",
            "  mWindowingMode=split-screen-primary mDisplayWindowingMode=fullscreen"
        ).forEach { assertFalse("일반 앱 기록은 선택창이 아니다: $it", SplitCommands.isSplitChooserRecord(it)) }
    }

    @Test
    fun normalSplitAndActivityStackHeaderFormatAreParsed() {
        val dump = """
            ACTIVITY MANAGER ACTIVITIES (dumpsys activity activities)
            Display #0 (activities from top to bottom):
              ActivityStack{1234 stackId=7 type=standard mode=split-screen-primary}
              mWindowingMode=split-screen-primary
                * TaskRecord{aaa #41 A=com.skt.tmap.ku U=0 StackId=7 sz=1}
                  * Hist #0: ActivityRecord{bbb u0 com.skt.tmap.ku/.TMapMainActivity t41}
              ActivityStack{5678 stackId=8 type=standard mode=split-screen-secondary}
              mWindowingMode=split-screen-secondary
                * TaskRecord{ccc #52 A=app.revanced.android.apps.youtube.music U=0 StackId=8 sz=1}
        """.trimIndent()
        val stacks = SplitCommands.parseSplitStacks(dump)
        assertEquals(setOf("com.skt.tmap.ku"), stacks.primary)
        assertEquals(setOf("app.revanced.android.apps.youtube.music"), stacks.secondary)
        assertFalse(stacks.primaryChooser)
        assertTrue(SplitCommands.splitPanesOk(stacks, "com.skt.tmap.ku", "app.revanced.android.apps.youtube.music"))
    }

    @Test
    fun rightMissingIsDetectedWhenSecondaryIsEmptyOrHoldsWrongApp() {
        val dump = """
            Stack #7: type=standard mode=split-screen-primary
              * TaskRecord{aaa #41 A=com.skt.tmap.ku U=0 StackId=7 sz=1}
            Stack #8: type=standard mode=split-screen-secondary
              * TaskRecord{bbb #43 A=com.byd.apppicker U=0 StackId=8 sz=1}
        """.trimIndent()
        val stacks = SplitCommands.parseSplitStacks(dump)
        assertTrue(SplitCommands.leftPaneDocked(stacks, "com.skt.tmap.ku"))
        assertFalse(SplitCommands.rightPaneDocked(stacks, "app.revanced.android.apps.youtube.music"))
        assertTrue(SplitCommands.rightPaneNeedsReinject(stacks, "app.revanced.android.apps.youtube.music"))

        val empty = SplitCommands.parseSplitStacks(null)
        assertTrue(SplitCommands.leftPaneNeedsReinject(empty, "com.skt.tmap.ku"))
        assertTrue(SplitCommands.rightPaneNeedsReinject(empty, "app.revanced.android.apps.youtube.music"))
        assertFalse(SplitCommands.leftPaneDocked(empty, ""))
        assertFalse(SplitCommands.rightPaneDocked(empty, "  "))
    }

    // ---------------------------------------------------------------------
    // 4. dumpsys window 표시 창 파싱 (보조 진단)
    // ---------------------------------------------------------------------

    @Test
    fun parseVisibleWindowPackagesRequiresSurfaceAndVisibleView() {
        val dump = """
            Window #3 Window{111 u0 com.skt.tmap.ku/com.skt.tmap.ku.TMapMainActivity}:
              mHasSurface=true isReadyForDisplay()=true mFrame=[0,0][1152,1080]
              mViewVisibility=0x0 mHaveFrame=true
            Window #4 Window{222 u0 app.revanced.android.apps.youtube.music/app.revanced.android.apps.youtube.music.MainActivity}:
              mHasSurface=true isReadyForDisplay()=true
              mViewVisibility=0x0
            Window #5 Window{333 u0 com.byd.apppicker/com.byd.apppicker.SplitScreenActivity}:
              mHasSurface=true
              mViewVisibility=0x8
            Window #6 Window{444 u0 StatusBar}:
              mHasSurface=true
              mViewVisibility=0x0
            Window #7 Window{555 u0 com.other.app/com.other.app.Main}:
              mHasSurface=false
              mViewVisibility=0x0
        """.trimIndent()
        val visible = SplitCommands.parseVisibleWindowPackages(dump)
        assertTrue(visible.contains("com.skt.tmap.ku"))
        assertTrue(visible.contains("app.revanced.android.apps.youtube.music"))
        assertFalse(visible.contains("com.byd.apppicker"))
        assertFalse(visible.contains("com.other.app"))
        assertFalse(visible.contains("StatusBar"))
        assertTrue(SplitCommands.parseVisibleWindowPackages(null).isEmpty())
        assertTrue(SplitCommands.parseVisibleWindowPackages("").isEmpty())
    }

    // ---------------------------------------------------------------------
    // 5. AdbConnector 배선 — 대기 상한 · 도킹 검증 · 빠진 쪽만 재투입
    // ---------------------------------------------------------------------

    @Test
    fun adbConnectorVerifiesBothPanesAndReinjectsOnlyMissingSide() {
        val connector = source("AdbConnector.kt")

        // 콜드 스타트 대기 · 도킹 확인 상한이 폴링에 반영된다
        assertTrue(connector.contains("SplitCommands.COLD_POLL_ATTEMPTS"))
        assertTrue(connector.contains("SplitCommands.DOCK_CONFIRM_ATTEMPTS"))
        assertTrue(connector.contains("SplitCommands.MAX_REINJECT_RETRIES"))
        assertTrue(connector.contains("attempts: Int = SplitCommands.POLL_ATTEMPTS"))

        // 빠른 폴링 루프(40ms → 80ms)는 그대로
        assertTrue(connector.contains("sleepQuietly(SplitCommands.pollDelayMs(i))"))
        assertTrue(connector.contains("sleepQuietly(SplitCommands.pollDelayMs(ghostPolls))"))
        assertFalse(connector.contains("sleepQuietly(SplitCommands.POLL_MS)"))

        // 양쪽 도킹 스택 검증
        assertTrue(connector.contains("SplitCommands.splitStacksDumpCommand()"))
        assertTrue(connector.contains("SplitCommands.parseSplitStacks("))
        assertTrue(connector.contains("SplitCommands.leftPaneDocked("))
        assertTrue(connector.contains("SplitCommands.rightPaneDocked("))
        assertTrue(connector.contains("SplitCommands.leftPaneNeedsReinject("))
        assertTrue(connector.contains("SplitCommands.rightPaneNeedsReinject("))
        assertTrue(connector.contains("SplitCommands.splitPanesOk("))
        assertTrue(connector.contains("waitForBothDocked("))
        assertTrue(connector.contains("waitForPaneDocked("))

        // 빠진 쪽만 move-task / am start 로 재투입 (양쪽 모두)
        // v1.5.4 — 왼쪽 재투입은 mode=4 고착까지 처리하는 승격 함수(promoteLeftFromSecondary)를 탄다
        listOf(
            "promoteLeftFromSecondary(",
            "left reinject primary",
            "reinject-right move-task",
            "right reinject secondary",
            "SplitCommands.moveTaskToStack(state.taskId, primaryStackId)",
            "SplitCommands.moveTaskToStack(state.taskId, secondaryStackId)"
        ).forEach { assertTrue("재투입 경로 누락: $it", connector.contains(it)) }

        // 창 표시 여부 진단 + 최종 판정은 도킹 스택 검증 결과
        assertTrue(connector.contains("SplitCommands.WINDOW_VISIBILITY_DUMP_COMMAND"))
        assertTrue(connector.contains("SplitCommands.parseVisibleWindowPackages("))
        assertTrue(connector.contains("val splitOk = !leftMissing && !rightMissing"))

        // 순서: 첫 앱 도킹 확인(primary-dock) → 두 번째 앱 실행(right secondary) → 검증/재투입
        val primaryDock = connector.indexOf("\"primary-dock\"")
        val rightLaunch = connector.indexOf("\"right secondary\"")
        val verify = connector.indexOf("\"verify\"")
        val reinject = connector.indexOf("reinject-left round=")
        assertTrue("primary-dock 확인이 있어야 함", primaryDock >= 0)
        assertTrue("primary-dock 확인은 두 번째 앱 투입 전이어야 함", primaryDock < rightLaunch)
        assertTrue("양쪽 검증은 두 번째 앱 투입 뒤여야 함", rightLaunch < verify)
        assertTrue("재투입은 검증 뒤여야 함", verify < reinject)

        // 실패로 판정하기 전에 검증·재투입을 거친다
        val splitFailReturn = connector.indexOf("if (!splitOk) {")
        assertTrue(splitFailReturn > reinject)
    }

    @Test
    fun existingSplitPathsAndFeaturesRemainIntact() {
        val connector = source("AdbConnector.kt")
        // v1.5.2 이전부터의 안정 경로가 그대로 남아 있다
        listOf(
            "SplitCommands.launchGhost()",
            "SplitCommands.moveTaskToStack(initial.taskId, ghostStackId)",
            "SplitCommands.moveTaskToStack(state.taskId, stackId)",
            "SplitCommands.resizeDockedStack(",
            "primary-cold-retry",
            "secondary-retry",
            "ratio swipe fallback",
            "MediaConfigPolicy.mediaPlayCommand()"
        ).forEach { assertTrue("기존 분할 경로가 사라짐: $it", connector.contains(it)) }

        // UI 변경 금지 — 타이밍 설정 메뉴·다이얼로그가 다시 생기지 않았다
        val main = layout("activity_main.xml")
        assertFalse(main.contains("타이밍 설정"))
        assertFalse(main.contains("@+id/navTiming"))
        assertFalse(File(repoRoot(), "app/src/main/res/layout/dialog_timing.xml").exists())
        val settings = layout("dialog_settings.xml")
        listOf("btnCheckUpdate", "btnDownloadInstall", "btnOpenBydAutostart", "btnRetryAutostart", "tvDiagLog").forEach {
            assertTrue("설정 화면 필수 요소 누락: $it", settings.contains("@+id/$it"))
        }
        val activity = source("MainActivity.kt")
        listOf(
            "startAdbConnect()", "copyDiagnosticLog()", "SentryActivity::class.java", "WallpaperActivity::class.java",
            "pinShortcut(preset", "scheduleMediaAutoPlay(", "CameraRestoreService.armIfEnabled("
        ).forEach { assertTrue("기존 기능 배선이 사라짐: $it", activity.contains(it)) }
    }

    @Test
    fun buildVersionIs153() {
        val gradle = File(repoRoot(), "app/build.gradle").readText(Charsets.UTF_8)
        assertTrue(gradle.contains("versionCode 19"))
        assertTrue(gradle.contains("versionName \"1.5.4\""))
        assertTrue(layout("activity_main.xml").contains("android:text=\"v1.5.4\""))
        assertTrue(layout("dialog_settings.xml").contains("CarSplit v1.5.4 (build 19)"))
    }
}
