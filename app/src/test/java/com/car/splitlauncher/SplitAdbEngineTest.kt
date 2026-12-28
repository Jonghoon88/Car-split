package com.car.splitlauncher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v1.4.4 — BydAutoSplit 1.2.0 순수 ADB 분할 엔진 이식분에 대한 순수 JVM 단위 테스트.
 * - TaskState(taskId, mode) 파싱
 * - 고스트 스택/모드 스택 id 파싱
 * - `am stack list` bounds 파싱
 * - resize-docked-stack 목표 Rect 계산 + 명령 문자열
 * - ±3% 비율 검증
 */
class SplitAdbEngineTest {

    // ---------------------------------------------------------------------
    // 명령 문자열
    // ---------------------------------------------------------------------

    @Test
    fun launchWindowingCommandsUseUser0AndQuoteWithoutFlags() {
        assertEquals(
            "am start --user 0 --windowingMode 3 -n 'com.a/.A'",
            SplitCommands.launchInWindowingMode("com.a/.A", 3)
        )
        assertEquals(
            "am start --user 0 --windowingMode 4 -n 'app.revanced.android.apps.youtube.music/.MainActivity'",
            SplitCommands.launchInWindowingMode("app.revanced.android.apps.youtube.music/.MainActivity", 4)
        )
        // v1.4.4 주 경로는 -f 플래그를 붙이지 않는다
        assertFalse(SplitCommands.launchInWindowingMode("com.a/.A", 3).contains(" -f "))

        assertEquals(
            "com.car.splitlauncher/com.car.splitlauncher.SplitGhostActivity",
            SplitCommands.GHOST_ACTIVITY_COMPONENT
        )
        assertEquals(
            "am start --user 0 --windowingMode 3 -n 'com.car.splitlauncher/com.car.splitlauncher.SplitGhostActivity'",
            SplitCommands.launchGhost()
        )
        assertEquals("am stack move-task 41 9 true", SplitCommands.moveTaskToStack(41, 9))
    }

    @Test
    fun dumpsysCommandsMatchBydAutoSplitGrepPatterns() {
        assertEquals(
            "dumpsys activity activities | grep -E 'Stack #|ActivityStack|mWindowingMode=|TaskRecord\\{|Task\\{|com.nhn.android.nmap/'",
            SplitCommands.taskStateDumpCommand("com.nhn.android.nmap")
        )
        assertEquals(
            "dumpsys activity activities | grep -E 'Stack #|ActivityStack|SplitGhostActivity'",
            SplitCommands.ghostStackDumpCommand()
        )
        assertEquals(
            "dumpsys activity activities | grep -E 'Stack #|ActivityStack|mWindowingMode='",
            SplitCommands.stackModeDumpCommand()
        )
        assertEquals("am stack list", SplitCommands.AM_STACK_LIST)
        // v1.5.2 — 폴링 단축: 첫 40ms · 이후 80ms · 최대 18회(약 1.4초)
        assertEquals(18, SplitCommands.POLL_ATTEMPTS)
        assertEquals(80L, SplitCommands.POLL_MS)
        assertEquals(40L, SplitCommands.FIRST_POLL_MS)
    }

    // ---------------------------------------------------------------------
    // dumpsys activity activities → TaskState(taskId, mode) 파싱
    // ---------------------------------------------------------------------

    @Test
    fun parseTaskStateFindsTaskInSplitPrimaryStack() {
        val dump = """
            Stack #1: type=standard mode=fullscreen
              * TaskRecord{aaa #1 A=com.android.launcher3 U=0 StackId=1 sz=1}
                * Hist #0: ActivityRecord{ccc u0 com.android.launcher3/.Launcher t1}
            Stack #7: type=standard mode=split-screen-primary
            mWindowingMode=split-screen-primary mDisplayWindowingMode=fullscreen
              * TaskRecord{bbb #41 A=com.nhn.android.nmap U=0 StackId=7 sz=1}
                * Hist #0: ActivityRecord{ddd u0 com.nhn.android.nmap/.MapActivity t41}
        """.trimIndent()
        val state = SplitCommands.parseTaskState(dump, "com.nhn.android.nmap")
        assertEquals(41, state.taskId)
        assertEquals(3, state.mode)
    }

    @Test
    fun parseTaskStateReportsFullscreenTaskAsModeMinusOne() {
        val dump = """
            Stack #1: type=standard mode=fullscreen
            mWindowingMode=fullscreen mDisplayWindowingMode=fullscreen
              * TaskRecord{aaa #12 A=com.nhn.android.nmap U=0 StackId=1 sz=1}
                * Hist #0: ActivityRecord{ccc u0 com.nhn.android.nmap/.MapActivity t12}
        """.trimIndent()
        val state = SplitCommands.parseTaskState(dump, "com.nhn.android.nmap")
        assertEquals(12, state.taskId)
        assertEquals(-1, state.mode)
    }

    @Test
    fun parseTaskStateFindsSecondaryStackTaskWithMode4() {
        val dump = """
            Stack #8: type=standard mode=split-screen-secondary
            mWindowingMode=split-screen-secondary
              * TaskRecord{ddd #52 A=app.revanced.android.apps.youtube.music U=0 StackId=8 sz=1}
                * Hist #0: ActivityRecord{eee u0 app.revanced.android.apps.youtube.music/.MainActivity t52}
        """.trimIndent()
        val state = SplitCommands.parseTaskState(
            dump,
            "app.revanced.android.apps.youtube.music",
            "app.revanced.android.apps.youtube.music/.MainActivity"
        )
        assertEquals(52, state.taskId)
        assertEquals(4, state.mode)
    }

    @Test
    fun parseTaskStateUnderstandsNumericWindowingModeLine() {
        val dump = """
            Stack #9: type=standard mode=fullscreen
            mWindowingMode=3 mDisplayWindowingMode=fullscreen
              * TaskRecord{eee #7 A=com.a.b U=0 StackId=9 sz=1}
        """.trimIndent()
        val state = SplitCommands.parseTaskState(dump, "com.a.b")
        assertEquals(7, state.taskId)
        assertEquals(3, state.mode)
    }

    @Test
    fun parseTaskStateReturnsEmptyWhenTaskNotFound() {
        val dump = """
            Stack #1: type=standard mode=fullscreen
              * TaskRecord{aaa #1 A=com.android.launcher3 U=0 StackId=1 sz=1}
        """.trimIndent()
        val state = SplitCommands.parseTaskState(dump, "com.nhn.android.nmap")
        assertEquals(-1, state.taskId)
        assertEquals(-1, state.mode)

        assertEquals(SplitCommands.TaskState(-1, -1), SplitCommands.parseTaskState("", "com.nhn.android.nmap"))
        assertEquals(SplitCommands.TaskState(-1, -1), SplitCommands.parseTaskState(null, "com.nhn.android.nmap"))
    }

    @Test
    fun parseTaskStateDoesNotMatchSimilarPackagePrefix() {
        val dump = """
            Stack #1: type=standard mode=fullscreen
              * TaskRecord{aaa #3 A=com.nhn.android.nmap2 U=0 StackId=1 sz=1}
                * Hist #0: ActivityRecord{ccc u0 com.nhn.android.nmap2/.MapActivity t3}
        """.trimIndent()
        val state = SplitCommands.parseTaskState(dump, "com.nhn.android.nmap")
        assertEquals(-1, state.taskId)
    }

    @Test
    fun parseTaskStateMatchesPendingTaskByActivityRecordPackage() {
        // TaskRecord 의 affinity 가 패키지명과 달라도, 바로 뒤 ActivityRecord(pkg/) 가 맞으면 그 task 를 돌려준다
        val dump = """
            Stack #1: type=standard mode=fullscreen
              * TaskRecord{aaa #12 A=com.some.other U=0 StackId=1 sz=1}
                * Hist #0: ActivityRecord{ccc u0 com.nhn.android.nmap/.MapActivity t12}
        """.trimIndent()
        val state = SplitCommands.parseTaskState(dump, "com.nhn.android.nmap")
        assertEquals(12, state.taskId)
        assertEquals(-1, state.mode)
    }

    // ---------------------------------------------------------------------
    // 고스트 스택·모드 스택 id
    // ---------------------------------------------------------------------

    @Test
    fun findGhostStackIdReadsStackOfSplitGhostActivity() {
        val dump = """
            Stack #9: type=standard mode=split-screen-primary
            mWindowingMode=split-screen-primary
              * TaskRecord{aaa #88 A=com.car.splitlauncher U=0 StackId=9 sz=1}
                * Hist #0: ActivityRecord{bbb u0 com.car.splitlauncher/.SplitGhostActivity t88}
            Stack #1: type=standard mode=fullscreen
        """.trimIndent()
        assertEquals(9, SplitCommands.findGhostStackId(dump))
        assertEquals(-1, SplitCommands.findGhostStackId("Stack #1: type=standard mode=fullscreen\n"))
        assertEquals(-1, SplitCommands.findGhostStackId(null))
    }

    @Test
    fun findStackIdForModeFindsSplitSecondaryAndPrimary() {
        val dump = """
            Stack #1: type=standard mode=fullscreen
            mWindowingMode=fullscreen
            Stack #8: type=standard mode=split-screen-secondary
            mWindowingMode=split-screen-secondary
            Stack #7: type=standard mode=split-screen-primary
        """.trimIndent()
        assertEquals(8, SplitCommands.findStackIdForMode(dump, 4))
        assertEquals(7, SplitCommands.findStackIdForMode(dump, 3))

        // 헤더는 fullscreen 이고 아래 mWindowingMode 줄에만 모드가 있는 경우
        val numeric = """
            Stack #2: type=standard mode=fullscreen
            Stack #8: type=standard mode=fullscreen
            mWindowingMode=4
        """.trimIndent()
        assertEquals(8, SplitCommands.findStackIdForMode(numeric, 4))
        assertEquals(-1, SplitCommands.findStackIdForMode("Stack #1: type=standard mode=fullscreen", 4))
    }

    // ---------------------------------------------------------------------
    // am stack list bounds 파싱
    // ---------------------------------------------------------------------

    @Test
    fun parseStackBoundsReadsPrimaryAndSecondaryBoundsFromAmStackList() {
        // Android 10/11 `am stack list` 실제 형식 (configuration 줄 안에 winConfig{mWindowingMode=...})
        val dump = """
            Stack id=4 bounds=[0,1498][1440,2960] displayId=0 userId=0
             configuration={1.0 ?mcc?mnc [ko_KR] ldltr sw369dp w411dp h369dp 560dpi winConfig={ mBounds=Rect(0, 1498 - 1440, 2960) mAppBounds=Rect(0, 1498 - 1440, 2792) mWindowingMode=split-screen-secondary mDisplayWindowingMode=fullscreen mActivityType=undefined mRotation=ROTATION_0} s.10}
              taskId=1085: com.android.gallery3d/com.android.gallery3d.app.GalleryActivity bounds=[0,1498][1440,2960] userId=0 visible=true
            Stack id=3 bounds=[0,0][1440,1464] displayId=0 userId=0
             configuration={1.0 ?mcc?mnc [ko_KR] ldltr sw369dp w411dp h369dp 560dpi winConfig={ mBounds=Rect(0, 0 - 1440, 1464) mAppBounds=Rect(0, 171 - 1440, 1464) mWindowingMode=split-screen-primary mDisplayWindowingMode=fullscreen mActivityType=undefined mRotation=ROTATION_0} s.10}
              taskId=1086: com.android.dialer/com.android.dialer.main.impl.MainActivity bounds=[0,0][1440,1464] userId=0 visible=true
            Stack id=1 bounds=[0,0][1440,2960] displayId=0 userId=0
             configuration={1.0 ?mcc?mnc [ko_KR] winConfig={ mBounds=Rect(0, 0 - 1440, 2960) mWindowingMode=fullscreen mDisplayWindowingMode=fullscreen mActivityType=home mRotation=ROTATION_0} s.10}
        """.trimIndent()
        val pair = SplitCommands.parseStackBounds(dump)
        assertEquals(SplitCommands.Bounds(0, 0, 1440, 1464), pair.primary)
        assertEquals(SplitCommands.Bounds(0, 1498, 1440, 2960), pair.secondary)
    }

    @Test
    fun parseStackBoundsHandlesModeLinesOnSeparateLinesAndMissingBounds() {
        val dump = """
            Stack id=7 bounds=[0,0][1152,1080] displayId=0 userId=0
              mActivityType=standard
              mWindowingMode=split-screen-primary
            Stack id=8 bounds=[1152,0][1920,1080] displayId=0 userId=0
              mActivityType=standard
              mWindowingMode=split-screen-secondary
        """.trimIndent()
        val pair = SplitCommands.parseStackBounds(dump)
        assertEquals(SplitCommands.Bounds(0, 0, 1152, 1080), pair.primary)
        assertEquals(SplitCommands.Bounds(1152, 0, 1920, 1080), pair.secondary)

        val empty = SplitCommands.parseStackBounds("Stack id=1 bounds=[0,0][1080,1920]\n  mWindowingMode=fullscreen\n")
        assertNull(empty.primary)
        assertNull(empty.secondary)
        assertNull(SplitCommands.parseStackBounds(null).primary)
    }

    // ---------------------------------------------------------------------
    // resize-docked-stack 목표 Rect 계산 + 명령
    // ---------------------------------------------------------------------

    @Test
    fun planRatioHorizontalTargetRectAndCommand() {
        val primary = SplitCommands.Bounds(0, 0, 1152, 1080)
        val secondary = SplitCommands.Bounds(1152, 0, 1920, 1080)
        val plan = SplitCommands.planRatio(primary, secondary, 70)!!
        assertEquals("X", plan.axis)
        assertEquals(0, plan.dividerPx)
        // 1920 * 0.70 = 1344
        assertEquals(SplitCommands.Bounds(0, 0, 1344, 1080), plan.target)
        assertEquals(
            "am stack resize-docked-stack 0 0 1344 1080 0 0 1344 1080",
            SplitCommands.resizeDockedStack(plan.target)
        )
    }

    @Test
    fun planRatioExcludesDividerGap() {
        // 분할선(divider) 폭 16px 제외: 전체 1904 * 0.6 = 1142.4 → 1142
        val horizontal = SplitCommands.planRatio(
            SplitCommands.Bounds(0, 0, 1144, 1080),
            SplitCommands.Bounds(1160, 0, 1920, 1080),
            60
        )!!
        assertEquals("X", horizontal.axis)
        assertEquals(16, horizontal.dividerPx)
        assertEquals(SplitCommands.Bounds(0, 0, 1142, 1080), horizontal.target)

        val vertical = SplitCommands.planRatio(
            SplitCommands.Bounds(0, 0, 1080, 640),
            SplitCommands.Bounds(0, 656, 1080, 1920),
            60
        )!!
        assertEquals("Y", vertical.axis)
        assertEquals(16, vertical.dividerPx)
        assertEquals(SplitCommands.Bounds(0, 0, 1080, 1142), vertical.target)
        assertEquals(
            "am stack resize-docked-stack 0 0 1080 1142 0 0 1080 1142",
            SplitCommands.resizeDockedStack(vertical.target)
        )
    }

    @Test
    fun planRatioClampsPercentAndRejectsUnsupportedBounds() {
        val primary = SplitCommands.Bounds(0, 0, 1152, 1080)
        val secondary = SplitCommands.Bounds(1152, 0, 1920, 1080)
        assertEquals(SplitCommands.Bounds(0, 0, 192, 1080), SplitCommands.planRatio(primary, secondary, 5)!!.target)
        assertEquals(SplitCommands.Bounds(0, 0, 1728, 1080), SplitCommands.planRatio(primary, secondary, 95)!!.target)
        assertNull(SplitCommands.planRatio(null, secondary, 50))
        assertNull(SplitCommands.planRatio(primary, null, 50))
        // 좌우/상하 어느 쪽도 아닌 배치
        assertNull(SplitCommands.planRatio(SplitCommands.Bounds(100, 100, 500, 500), SplitCommands.Bounds(0, 0, 800, 800), 50))
        assertEquals("0 0 1344 1080", SplitCommands.Bounds(0, 0, 1344, 1080).rectArgs())
    }

    // ---------------------------------------------------------------------
    // ±3% 비율 검증
    // ---------------------------------------------------------------------

    @Test
    fun verifyRatioPassesWithinThreePercentOnXAxis() {
        val exact = SplitCommands.parseStackBounds(
            """
            Stack id=7 bounds=[0,0][1344,1080]
             configuration={winConfig={ mWindowingMode=split-screen-primary }}
            Stack id=8 bounds=[1344,0][1920,1080]
             configuration={winConfig={ mWindowingMode=split-screen-secondary }}
            """.trimIndent()
        )
        val check = SplitCommands.verifyRatio(exact.primary, exact.secondary, 70)
        assertTrue(check.ok)
        assertEquals(70, check.actualPercent)
        assertEquals("X", check.axis)

        // 1286 / 1920 = 66.98 → 67% (목표 70% 와 ±3% 이내 → 통과)
        val within = SplitCommands.RatioCheck(true, 70, 67, "X", "")
        val actualWithin = SplitCommands.verifyRatio(
            SplitCommands.Bounds(0, 0, 1286, 1080),
            SplitCommands.Bounds(1286, 0, 1920, 1080),
            70
        )
        assertTrue(actualWithin.ok)
        assertEquals(67, actualWithin.actualPercent)
        assertEquals(within.actualPercent, actualWithin.actualPercent)

        // 1267 / 1920 = 65.99 → 66% (목표 70% 와 4% 차이 → 실패)
        val tooFar = SplitCommands.verifyRatio(
            SplitCommands.Bounds(0, 0, 1267, 1080),
            SplitCommands.Bounds(1267, 0, 1920, 1080),
            70
        )
        assertFalse(tooFar.ok)
        assertEquals(66, tooFar.actualPercent)
    }

    @Test
    fun verifyRatioWorksOnYAxisAndMissingBounds() {
        val check = SplitCommands.verifyRatio(
            SplitCommands.Bounds(0, 0, 1080, 1142),
            SplitCommands.Bounds(0, 1158, 1080, 1920),
            60
        )
        assertTrue(check.ok)
        assertEquals(60, check.actualPercent)
        assertEquals("Y", check.axis)

        val missing = SplitCommands.verifyRatio(null, null, 60)
        assertFalse(missing.ok)
        assertEquals(-1, missing.actualPercent)
        assertNull(missing.axis)
    }
}
