package com.car.splitlauncher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * v1.5.4 — 실차 진단 `primary-initial task=18 mode=4` 재현 시나리오 회귀 테스트.
 *
 * 왼쪽 앱(네이버지도)이 이전 분할의 오른쪽(`split-screen-secondary`, mode=4)에 남아 있는 상태에서
 * v1.5.3 은 `am start --windowingMode 3` 으로는 그 task 를 옮기지 못한 채(ActivityStarter 가
 * LAUNCH_ADJACENT 없이는 현재 스택만 앞으로 가져온다) 오른쪽 앱만 도킹해, 왼쪽 자리에 BYD 선택창이 남았다.
 *
 * v1.5.4 는 ① mode=4 task 를 실제 primary 스택(없으면 고스트로 생성)으로 `am stack move-task` 승격,
 * ② 그래도 안 되면 전체화면 스택으로 잠깐 뺐다가 다시 primary 재진입(force-stop 금지),
 * ③ 왼쪽이 primary 로 확인되기 전에는 오른쪽 앱을 도킹하지 않는다.
 */
class V154FeaturesTest {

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

    private fun layout(name: String): String =
        File(repoRoot(), "app/src/main/res/layout/$name").readText(Charsets.UTF_8)

    /** 주석을 뺀 실제 코드만 — 주석에 적힌 금지 구호(force-stop 등)가 아니라 실행 명령을 검사한다 */
    private fun codeOnly(src: String): String = src.lines().filterNot {
        val t = it.trim()
        t.startsWith("//") || t.startsWith("*") || t.startsWith("/*")
    }.joinToString("\n")

    // ---------------------------------------------------------------------
    // 1. 순수 판정 함수 — mode=4 고착 감지
    // ---------------------------------------------------------------------

    @Test
    fun carDiagnosisTask18Mode4IsStuckInSecondaryAndNeedsPromotion() {
        // 실차 진단: primary-initial task=18 mode=4 (네이버지도가 이전 분할의 오른쪽에 남아 있음)
        val carInitial = SplitCommands.TaskState(taskId = 18, mode = SplitCommands.WINDOWING_SPLIT_SECONDARY)
        assertEquals(4, carInitial.mode)
        assertTrue(SplitCommands.stuckInSecondary(carInitial))
        assertTrue("mode=4 는 primary 승격이 필요하다", SplitCommands.needsPrimaryPromotion(carInitial))
    }

    @Test
    fun promotionPredicatesCoverPrimaryColdAndFullscreenStates() {
        // 이미 primary(mode=3) → 승격 불필요
        val primary = SplitCommands.TaskState(41, SplitCommands.WINDOWING_SPLIT_PRIMARY)
        assertFalse(SplitCommands.stuckInSecondary(primary))
        assertFalse(SplitCommands.needsPrimaryPromotion(primary))

        // 전체화면(mode=-1) → 고착은 아니지만 primary 승격은 필요 (기존 고스트 경로)
        val fullscreen = SplitCommands.TaskState(12, -1)
        assertFalse(SplitCommands.stuckInSecondary(fullscreen))
        assertTrue(SplitCommands.needsPrimaryPromotion(fullscreen))

        // task 없음(콜드 스타트) → 승격 대상이 아니다
        val none = SplitCommands.TaskState()
        assertFalse(SplitCommands.stuckInSecondary(none))
        assertFalse(SplitCommands.needsPrimaryPromotion(none))
    }

    @Test
    fun parseTaskStateReadsCarMode4Dump() {
        // 실차 진단 재현: 왼쪽 네이버지도가 secondary 스택(task 18, mode=4)에 있고
        // primary 스택에는 BYD 선택창이 올라가 있는 상태
        val dump = """
            ACTIVITY MANAGER ACTIVITIES (dumpsys activity activities)
            Display #0 (activities from top to bottom):
              Stack #7: type=standard mode=split-screen-primary
              mWindowingMode=split-screen-primary mDisplayWindowingMode=fullscreen
                * TaskRecord{aaa #43 A=com.byd.apppicker U=0 StackId=7 sz=1}
                  * Hist #0: ActivityRecord{bbb u0 com.byd.apppicker/.SplitScreenActivity t43}
              Stack #8: type=standard mode=split-screen-secondary
              mWindowingMode=split-screen-secondary mDisplayWindowingMode=fullscreen
                * TaskRecord{ccc #18 A=com.nhn.android.nmap U=0 StackId=8 sz=1}
                  * Hist #0: ActivityRecord{ddd u0 com.nhn.android.nmap/.MapActivity t18}
        """.trimIndent()
        val state = SplitCommands.parseTaskState(dump, "com.nhn.android.nmap", "com.nhn.android.nmap/.MapActivity")
        assertEquals(18, state.taskId)
        assertEquals(4, state.mode)
        assertTrue(SplitCommands.stuckInSecondary(state))

        val stacks = SplitCommands.parseSplitStacks(dump)
        assertFalse("secondary 의 왼쪽 앱은 primary 도킹이 아니다", SplitCommands.leftPaneDocked(stacks, "com.nhn.android.nmap"))
        assertTrue(SplitCommands.leftPaneNeedsReinject(stacks, "com.nhn.android.nmap"))
        assertTrue(SplitCommands.stuckInSecondary(state))
    }

    @Test
    fun leftInSecondaryIsNotTreatedAsDockedEvenWhenChooserIsGone() {
        // primary 에 고스트만 있고 왼쪽 앱은 secondary(mode=4) 에 남아 있는 경우 — 절대 도킹으로 보면 안 된다
        val dump = """
            Stack #7: type=standard mode=split-screen-primary
              * TaskRecord{aaa #88 A=com.car.splitlauncher U=0 StackId=7 sz=1}
                * Hist #0: ActivityRecord{bbb u0 com.car.splitlauncher/.SplitGhostActivity t88}
            Stack #8: type=standard mode=split-screen-secondary
              * TaskRecord{ccc #18 A=com.nhn.android.nmap U=0 StackId=8 sz=1}
                * Hist #0: ActivityRecord{ddd u0 com.nhn.android.nmap/.MapActivity t18}
        """.trimIndent()
        val stacks = SplitCommands.parseSplitStacks(dump)
        assertFalse(SplitCommands.leftPaneDocked(stacks, "com.nhn.android.nmap"))
        assertTrue(SplitCommands.leftPaneNeedsReinject(stacks, "com.nhn.android.nmap"))
        assertFalse(SplitCommands.splitPanesOk(stacks, "com.nhn.android.nmap", "app.revanced.android.apps.youtube.music"))
    }

    @Test
    fun leftInSecondaryThenPromotedToPrimaryCountsAsDocked() {
        // move-task 승격 뒤: 왼쪽 앱이 primary 스택 맨 위, 선택창은 아래로 내려간 상태
        val dump = """
            Stack #7: type=standard mode=split-screen-primary
              * TaskRecord{aaa #18 A=com.nhn.android.nmap U=0 StackId=7 sz=1}
                * Hist #0: ActivityRecord{bbb u0 com.nhn.android.nmap/.MapActivity t18}
              * TaskRecord{ccc #43 A=com.byd.apppicker U=0 StackId=7 sz=1}
                * Hist #0: ActivityRecord{ddd u0 com.byd.apppicker/.SplitScreenActivity t43}
            Stack #8: type=standard mode=split-screen-secondary
              * TaskRecord{eee #52 A=app.revanced.android.apps.youtube.music U=0 StackId=8 sz=1}
                * Hist #0: ActivityRecord{fff u0 app.revanced.android.apps.youtube.music/.MainActivity t52}
        """.trimIndent()
        val stacks = SplitCommands.parseSplitStacks(dump)
        assertTrue(SplitCommands.leftPaneDocked(stacks, "com.nhn.android.nmap"))
        assertFalse(SplitCommands.leftPaneNeedsReinject(stacks, "com.nhn.android.nmap"))
        assertTrue(SplitCommands.rightPaneDocked(stacks, "app.revanced.android.apps.youtube.music"))
        assertTrue(SplitCommands.splitPanesOk(stacks, "com.nhn.android.nmap", "app.revanced.android.apps.youtube.music"))
        assertFalse(SplitCommands.stuckInSecondary(SplitCommands.TaskState(18, 3)))
    }

    // ---------------------------------------------------------------------
    // 2. 승격 명령 · 전체화면 스택 탐색
    // ---------------------------------------------------------------------

    @Test
    fun fullscreenAndAdjacentRelaunchCommandsAreBuiltCorrectly() {
        assertEquals(
            "am start --user 0 --windowingMode 1 -n 'com.nhn.android.nmap/.MapActivity'",
            SplitCommands.launchInFullscreen("com.nhn.android.nmap/.MapActivity")
        )
        assertFalse(SplitCommands.launchInFullscreen("com.a/.A").contains(" -f "))

        // LAUNCH_ADJACENT(0x10001000) + NEW_TASK 를 붙이면 이미 있는 task 도 분할 스택으로 reparent 된다
        assertEquals(
            "am start --user 0 --windowingMode 3 -f 0x10001000 -n 'com.nhn.android.nmap/.MapActivity'",
            SplitCommands.relaunchAdjacentInWindowingMode("com.nhn.android.nmap/.MapActivity", 3)
        )
        assertTrue(SplitCommands.relaunchAdjacentInWindowingMode("com.a/.A", 3).contains(SplitCommands.FLAG_NEW_TASK_ADJACENT))
        assertEquals(1, SplitCommands.WINDOWING_FULLSCREEN)
        assertEquals(-1, SplitCommands.WINDOWING_MODE_FULLSCREEN_STATE)
    }

    @Test
    fun findFullscreenStackIdSkipsHomeStackAndReturnsStandardFullscreenStack() {
        val dump = """
            Stack #1: type=home mode=fullscreen
            mWindowingMode=fullscreen mDisplayWindowingMode=fullscreen
            Stack #2: type=standard mode=fullscreen
            mWindowingMode=fullscreen mDisplayWindowingMode=fullscreen
              * TaskRecord{aaa #12 A=com.car.splitlauncher U=0 StackId=2 sz=1}
            Stack #7: type=standard mode=split-screen-primary
              * TaskRecord{bbb #18 A=com.nhn.android.nmap U=0 StackId=7 sz=1}
            Stack #8: type=standard mode=split-screen-secondary
              * TaskRecord{ccc #52 A=app.revanced.android.apps.youtube.music U=0 StackId=8 sz=1}
        """.trimIndent()
        assertEquals("홈 스택(type=home)은 건너뛰고 standard 전체화면 스택을 고른다", 2, SplitCommands.findFullscreenStackId(dump))
        assertEquals(-1, SplitCommands.findFullscreenStackId("Stack #1: type=home mode=fullscreen"))
        assertEquals(-1, SplitCommands.findFullscreenStackId("Stack #7: type=standard mode=split-screen-primary"))
        assertEquals(-1, SplitCommands.findFullscreenStackId(null))
        assertEquals(-1, SplitCommands.findFullscreenStackId(""))
    }

    @Test
    fun findFullscreenStackIdUnderstandsActivityStackHeaderFormat() {
        val dump = """
            ActivityStack{4f2a stackId=3 type=standard mode=fullscreen}
              mWindowingMode=fullscreen
            ActivityStack{9c1d stackId=7 type=standard mode=split-screen-secondary}
              mWindowingMode=split-screen-secondary
        """.trimIndent()
        assertEquals(3, SplitCommands.findFullscreenStackId(dump))
    }

    // ---------------------------------------------------------------------
    // 3. AdbConnector 배선 — mode=4 → 승격 → 확인 → 그래야 오른쪽 앱
    // ---------------------------------------------------------------------

    @Test
    fun connectorRoutesMode4IntoPromoteBranchAndNeverUsesWindowingMode3StartAlone() {
        val connector = source("AdbConnector.kt")

        // 초기 task 가 secondary(mode=4) 면 승격 경로를 탄다
        assertTrue(connector.contains("SplitCommands.stuckInSecondary(initial)"))
        assertTrue(connector.contains("promoteLeftFromSecondary(\"primary-promote\")"))
        assertTrue(connector.contains("\"primary-stuck-secondary"))

        // 순서: primary-initial → (mode=4) 승격 → primary-dock → 오른쪽 앱 투입
        val initial = connector.indexOf("\"primary-initial\"")
        val promote = connector.indexOf("promoteLeftFromSecondary(\"primary-promote\")")
        val dock = connector.indexOf("\"primary-dock\"")
        val right = connector.indexOf("\"right secondary\"")
        assertTrue(initial >= 0 && promote > initial)
        assertTrue("승격은 primary-dock 확인 전에 일어난다", promote < dock)
        assertTrue("오른쪽 앱은 primary-dock 확인 뒤에 넣는다", dock < right)
    }

    @Test
    fun promoteUsesRealPrimaryStackFirstThenGhostThenFullscreenDetour() {
        val connector = source("AdbConnector.kt")
        val promoteStart = connector.indexOf("fun promoteLeftFromSecondary(")
        assertTrue(promoteStart >= 0)
        val promote = connector.substring(promoteStart, (promoteStart + 8000).coerceAtMost(connector.length))

        // 1) 실제 primary 스택 id 조회 → move-task (currentPrimaryStackId 헬퍼가 findStackIdForMode 를 쓴다)
        assertTrue(promote.contains("currentPrimaryStackId()"))
        assertTrue(connector.contains("SplitCommands.findStackIdForMode("))
        assertTrue(promote.contains("SplitCommands.WINDOWING_SPLIT_PRIMARY"))
        assertTrue(promote.contains("SplitCommands.moveTaskToStack(state.taskId, primaryStackId)"))
        assertTrue(promote.contains("primary-stack=missing → ghost"))
        assertTrue(promote.contains("ensureGhostPrimaryStack(label)"))
        assertTrue(promote.contains("SplitCommands.launchGhost()"))

        // 2) move-task 재시도
        assertTrue(promote.contains("move-task retry"))

        // 3) 전체화면 경유: 전체화면 스택으로 move-task → --windowingMode 1 → 다시 primary 재진입
        assertTrue(promote.contains("SplitCommands.findFullscreenStackId("))
        assertTrue(promote.contains("SplitCommands.launchInFullscreen(leftComponent)"))
        assertTrue(promote.contains("waitForModeNot("))
        assertTrue(promote.contains("SplitCommands.WINDOWING_SPLIT_SECONDARY"))
        assertTrue(promote.contains("reenter move-task"))
        assertTrue(promote.contains("SplitCommands.relaunchAdjacentInWindowingMode("))

        // 순서: primary 스택 move-task 가 전체화면 경유보다 먼저다
        val primaryMove = promote.indexOf("SplitCommands.moveTaskToStack(state.taskId, primaryStackId)")
        val fullscreen = promote.indexOf("SplitCommands.findFullscreenStackId(")
        assertTrue(primaryMove >= 0 && fullscreen > primaryMove)
        val ghostBeforeMove = promote.indexOf("ensureGhostPrimaryStack(label)") < primaryMove
        assertTrue("primary 스택이 없을 때 고스트로 먼저 만든다", ghostBeforeMove)
    }

    @Test
    fun promoteNeverForceStopsNavigationApp() {
        val connector = codeOnly(source("AdbConnector.kt"))
        val commands = codeOnly(source("SplitCommands.kt"))
        assertFalse("force-stop 은 내비게이션 길안내를 죽인다 — 금지", connector.contains("force-stop"))
        assertFalse("force-stop 은 내비게이션 길안내를 죽인다 — 금지", commands.contains("force-stop"))
        assertFalse(connector.contains("forceStop"))
        assertFalse(connector.contains("killProcess"))
        assertFalse(connector.contains("kill " ))
    }

    @Test
    fun rightAppIsNotDockedWhileLeftIsStillStuckInMode4() {
        val connector = source("AdbConnector.kt")
        val recheck = connector.indexOf("primary-recheck")
        val unresolved = connector.indexOf("primary-unresolved")
        val right = connector.indexOf("\"right secondary\"")
        assertTrue(recheck >= 0 && unresolved > recheck)
        assertTrue("고착이 풀리지 않으면 오른쪽 앱을 넣기 전에 중단한다", unresolved < right)
        // 중단은 실패 결과로 반환된다
        val gate = connector.substring(unresolved, right)
        assertTrue(gate.contains("return SplitOutcome(false, endpoint, \"none\", steps)"))
        assertTrue(gate.contains("saveDiag()"))
        // 오른쪽 앱을 넣기 전에 왼쪽 도킹을 확인한다
        assertTrue(connector.contains("SplitCommands.leftPaneDocked(stacks, leftPackage)"))
        assertTrue(connector.contains("\"primary-recheck-dock\""))
    }

    @Test
    fun reinjectLeftUsesPromotionInsteadOfRepeatingWindowingMode3Start() {
        val connector = source("AdbConnector.kt")
        val reinject = connector.indexOf("reinject-left round=")
        assertTrue(reinject >= 0)
        val block = connector.substring(reinject, connector.indexOf("reinject-right round=", reinject).let {
            if (it < 0) connector.length else it
        })
        assertTrue("reinject-left 는 mode=4 고착을 승격 경로로 처리한다", block.contains("SplitCommands.stuckInSecondary(state)"))
        assertTrue(block.contains("promoteLeftFromSecondary(\"reinject-left-\$reinjectRound\")"))
        // 승격이 아닌 단순 `--windowingMode 3` 재실행만으로 끝나지 않는다
        assertTrue(block.contains("SplitCommands.launchInWindowingMode(leftComponent, SplitCommands.WINDOWING_SPLIT_PRIMARY)"))
        assertTrue(block.indexOf("promoteLeftFromSecondary(") < block.indexOf("launchInWindowingMode"))
    }

    @Test
    fun v153WaitBoundsAndVerificationRemainIntact() {
        // v1.5.3 대기 상한·빠른 폴링 그대로
        assertEquals(18, SplitCommands.POLL_ATTEMPTS)
        assertEquals(80L, SplitCommands.POLL_MS)
        assertEquals(40L, SplitCommands.FIRST_POLL_MS)
        assertEquals(50, SplitCommands.COLD_POLL_ATTEMPTS)
        assertEquals(30, SplitCommands.DOCK_CONFIRM_ATTEMPTS)
        assertEquals(2, SplitCommands.MAX_REINJECT_RETRIES)
        assertEquals(3960L, SplitCommands.maxColdWaitMs())
        assertEquals(2360L, SplitCommands.maxDockConfirmWaitMs())

        val connector = source("AdbConnector.kt")
        listOf(
            "SplitCommands.splitStacksDumpCommand()",
            "SplitCommands.parseSplitStacks(",
            "waitForBothDocked(",
            "waitForPaneDocked(",
            "reinject-right move-task",
            "right reinject secondary",
            "SplitCommands.WINDOW_VISIBILITY_DUMP_COMMAND",
            "val splitOk = !leftMissing && !rightMissing",
            "primary-cold-retry",
            "secondary-retry",
            "ratio swipe fallback",
            "MediaConfigPolicy.mediaPlayCommand()",
            "SplitCommands.moveTaskToStack(initial.taskId, ghostStackId)"
        ).forEach { assertTrue("기존 경로/검증이 사라짐: $it", connector.contains(it)) }
    }

    @Test
    fun uiAndSettingsSurfaceAreUnchanged() {
        val main = layout("activity_main.xml")
        assertFalse("타이밍 설정 메뉴 없음", main.contains("타이밍 설정"))
        assertFalse(main.contains("@+id/navTiming"))
        assertFalse(File(repoRoot(), "app/src/main/res/layout/dialog_timing.xml").exists())
        val settings = layout("dialog_settings.xml")
        listOf("btnCheckUpdate", "btnDownloadInstall", "btnOpenBydAutostart", "btnRetryAutostart", "tvDiagLog").forEach {
            assertTrue("설정 화면 필수 요소 누락: $it", settings.contains("@+id/$it"))
        }
        // 사이드바·홈 그대로 — 새 메뉴/다이얼로그 없음
        listOf("navPresets", "navSettings", "sidebarAdbPill", "presetGrid").forEach {
            assertTrue("메인 화면 요소 누락: $it", main.contains("@+id/$it"))
        }
    }

    @Test
    fun buildVersionIs154() {
        val gradle = File(repoRoot(), "app/build.gradle").readText(Charsets.UTF_8)
        assertTrue(gradle.contains("versionCode 19"))
        assertTrue(gradle.contains("versionName \"1.5.4\""))
        assertTrue(layout("activity_main.xml").contains("android:text=\"v1.5.4\""))
        assertTrue(layout("dialog_settings.xml").contains("CarSplit v1.5.4 (build 19)"))
    }
}
